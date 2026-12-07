package com.milano.quotation.logistics;

import com.milano.quotation.common.AppException;
import com.milano.quotation.common.CountryIdentity;
import com.milano.quotation.common.PageResponse;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class LogisticsQueryService {
    private static final int MAX_PAGE_SIZE = 200;
    private static final int MAX_COUNTRIES = 100;
    private static final int MAX_CHANNEL_CODES = 100;
    private static final Set<String> QUOTE_PRICE_FIELDS = Set.of(
            "areaName", "countryCode", "etaMinDays", "etaMaxDays", "etaStatus",
            "prohibitedMarks", "allowedMarks", "maxPerimeterCm", "maxSideCm",
            "volumeDivisor", "weightFromKg", "weightToKg", "startWeightKg",
            "pricePerKg", "minChargeWeightKg", "firstWeightKg", "firstWeightPrice",
            "nextWeightKg", "nextWeightPrice", "intervalPrice", "registrationFee", "pricingModel",
            "surcharge", "fuelSurchargeRate", "prohibitGeneralCargo", "volumetric",
            "phoneRequired", "zoneName", "zoneExclude", "weightFromInclusive",
            "weightToInclusive", "billingStepKg", "sourceSheet", "billingStepBands", "zonePostalCode", "financeFreightDiscount"
    );
    private record RuleCacheKey(String revision, String attribute, List<String> countries, List<String> channels) {}
    private final RevisionQueryCache<PublishedRules> ruleCache = new RevisionQueryCache<>(16, 32L * 1024 * 1024,
            value -> value.rules().stream().mapToLong(rule -> 4096L + rule.path("prices").size() * 4096L).sum());
    private final RevisionQueryCache<PublishedManifest> manifestCache = new RevisionQueryCache<>(4, 1024 * 1024, value -> 65536);
    private final RevisionQueryCache<PublishedRules> catalogCache = new RevisionQueryCache<>(4, 16L * 1024 * 1024,
            value -> value.rules().stream().mapToLong(rule -> 2048L + rule.path("prices").size() * 512L).sum());
    private final RevisionQueryCache<Long> publishedCountCache = new RevisionQueryCache<>(16, 128, value -> 8);
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public LogisticsQueryService(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public PageResponse<JsonNode> providers(int page, int size, String query, Boolean enabled) {
        var params = new LinkedHashMap<String, Object>();
        var where = new StringBuilder(" where dataset_id=(select logistics_active_dataset())");
        if (query != null && !query.isBlank()) {
            where.append(" and (lower(payload->>'name') like :query or lower(code) like :query)");
            params.put("query", "%" + query.trim().toLowerCase(Locale.ROOT) + "%");
        }
        if (enabled != null) {
            where.append(" and coalesce((payload->>'enabled')::boolean, true) = :enabled");
            params.put("enabled", enabled);
        }
        return jsonPage("logistics_provider" + where, "payload::text as payload, version", "updated_at desc", page, size, params, true);
    }

    @Transactional(readOnly = true)
    public PageResponse<JsonNode> channels(int page, int size, String query, UUID providerId, Boolean enabled, Boolean archived) {
        var params = new LinkedHashMap<String, Object>();
        var where = new StringBuilder(" where dataset_id=(select logistics_active_dataset())");
        if (query != null && !query.isBlank()) {
            where.append(" and (lower(payload->>'name') like :query or lower(code) like :query)");
            params.put("query", "%" + query.trim().toLowerCase(Locale.ROOT) + "%");
        }
        if (providerId != null) {
            where.append(" and provider_id = :providerId");
            params.put("providerId", providerId);
        }
        if (enabled != null) {
            where.append(" and coalesce((payload->>'enabled')::boolean, true) = :enabled");
            params.put("enabled", enabled);
        }
        if (archived != null) where.append(archived ? " and archived_at is not null" : " and archived_at is null");
        var select = "(payload || jsonb_build_object('archived', archived_at is not null, 'archivedAt', coalesce(archived_at::text,''), 'archivedBy', coalesce(archived_by,''), 'archiveReason', coalesce(archive_reason,'')))::text as payload, version";
        return jsonPage("logistics_channel" + where, select, "updated_at desc", page, size, params, true);
    }

    @Transactional(readOnly = true)
    public PageResponse<JsonNode> versions(int page, int size, UUID channelId, String status) {
        var params = new LinkedHashMap<String, Object>();
        var where = new StringBuilder(" where channel_id in (select id from logistics_channel where dataset_id=(select logistics_active_dataset()))");
        if (channelId != null) {
            where.append(" and channel_id = :channelId");
            params.put("channelId", channelId);
        }
        if (status != null && !status.isBlank()) {
            if (!Set.of("draft", "published", "superseded", "rejected").contains(status)) {
                throw AppException.unprocessable("物流版本状态不合法");
            }
            where.append(" and status = :status");
            params.put("status", status);
        }
        var select = "(workspace_payload || jsonb_build_object('issues',coalesce(payload->'issues','[]'::jsonb)))::text as payload, row_count, issue_count, " +
                "jsonb_array_length(case when jsonb_typeof(payload->'diffRows')='array' then payload->'diffRows' else '[]'::jsonb end) as diff_count, " +
                "country_count";
        return jsonPage("logistics_version" + where, select, "created_at desc", page, size, params, false);
    }

    @Transactional(readOnly = true)
    public PageResponse<JsonNode> versionRows(UUID versionId, int page, int size, String countryCode, String query) {
        return versionArrayPage(versionId, "rows", page, size, countryCode, query);
    }

    @Transactional(readOnly = true)
    public PageResponse<JsonNode> versionIssues(UUID versionId, int page, int size) {
        return versionArrayPage(versionId, "issues", page, size, null, null);
    }

    @Transactional(readOnly = true)
    public PageResponse<JsonNode> versionDiff(UUID versionId, int page, int size) {
        return versionArrayPage(versionId, "diffRows", page, size, null, null);
    }

    @Transactional(readOnly = true)
    public ManifestRevision manifestRevision() {
        var revisionParts = jdbc.sql("""
                select concat_ws('|', p.id::text, p.version::text, p.payload->>'enabled',
                  c.id::text, c.version::text, c.code, c.payload->>'enabled', c.payload->>'name', c.payload->>'type', c.payload->>'logisticsAttribute',
                  v.id::text, v.source_hash, coalesce(v.published_at::text,''),v.rows_fingerprint,
                  (select md5(string_agg(concat_ws(':',a.id::text,a.kind,a.engine_version,a.rows_fingerprint,a.reviewed_at::text),',' order by a.id))
                   from logistics_billing_acceptance a where a.version_id=v.id)) as part
                from logistics_channel c
                join logistics_provider p on p.id=c.provider_id
                join logistics_version v on v.id=c.current_version_id and v.status='published'
                where coalesce((p.payload->>'enabled')::boolean,true)=true
                  and coalesce((c.payload->>'enabled')::boolean,true)=true
                  and c.archived_at is null
                  and not (select paused from logistics_company_state where singleton)
                  and (not (select enabled from logistics_company_state where singleton)
                    or c.id in (select b.channel_id from logistics_company_binding b
                      join logistics_company_channel d on d.id=b.company_channel_id where d.enabled))
                  and c.dataset_id=(select logistics_active_dataset())
                order by c.id
                """).query(String.class).list();
        var dataset = jdbc.sql("select logistics_active_dataset()::text").query(String.class).single();
        // Fingerprint all active published candidates, including currently unready ones.
        // Eligibility is expensive and only needs reevaluation when these inputs change.
        var companyRevision=jdbc.sql("select concat(revision,':',paused,':',enabled) from logistics_company_state where singleton=true").query(String.class).single();
        var discountRevision = jdbc.sql("select coalesce(payload->'rules','[]'::jsonb)::text from finance_setting where setting_key='freight-discount-settings'")
                .query(String.class).optional().orElse("{}");
        var revision = sha256("all-channel-rounding-v1\ncountry-aliases-v1\n" + discountRevision + companyRevision + dataset + "\n" + String.join("\n", revisionParts));
        var publishedChannels = publishedCountCache.get(revision, () -> jdbc.sql("""
                select count(*) from logistics_channel c
                join logistics_provider p on p.id=c.provider_id
                join logistics_version v on v.id=c.current_version_id and v.status='published'
                where coalesce((p.payload->>'enabled')::boolean,true)=true
                  and coalesce((c.payload->>'enabled')::boolean,true)=true
                  and c.archived_at is null
                  and not (select paused from logistics_company_state where singleton)
                  and (not (select enabled from logistics_company_state where singleton)
                    or c.id in (select b.channel_id from logistics_company_binding b
                      join logistics_company_channel d on d.id=b.company_channel_id where d.enabled))
                  and c.dataset_id=(select logistics_active_dataset())
                  and logistics_version_quote_ready(v.id)
                """).query(Long.class).single());
        return new ManifestRevision(revision, publishedChannels);
    }

    @Transactional(readOnly = true)
    public PublishedManifest manifest() {
        return manifest(manifestRevision());
    }

    @Transactional(readOnly = true)
    public PublishedManifest manifest(ManifestRevision revisionState) {
        return manifestCache.get(revisionState.revision(), () -> {
            var result = readManifest(revisionState);
            requireCurrentRevision(revisionState.revision());
            return result;
        });
    }

    private void requireCurrentRevision(String revision) {
        if (!revision.equals(manifestRevision().revision())) {
            throw new AppException(HttpStatus.CONFLICT, "LOGISTICS_REVISION_CHANGED", "物流正式版本已更新，请重新加载规则");
        }
    }

    private PublishedManifest readManifest(ManifestRevision revisionState) {
        var countries = jdbc.sql("""
                select distinct coalesce(item->>'countryCode','') as code, coalesce(item->>'areaName','') as name
                from logistics_channel c
                join logistics_provider p on p.id=c.provider_id
                join logistics_version v on v.id=c.current_version_id and v.status='published'
                cross join lateral jsonb_array_elements(v.quote_rows) item
                where coalesce((p.payload->>'enabled')::boolean,true)=true
                  and coalesce((c.payload->>'enabled')::boolean,true)=true
                  and c.archived_at is null
                  and not (select paused from logistics_company_state where singleton)
                  and (not (select enabled from logistics_company_state where singleton)
                    or c.id in (select b.channel_id from logistics_company_binding b
                      join logistics_company_channel d on d.id=b.company_channel_id where d.enabled))
                  and c.dataset_id=(select logistics_active_dataset())
                  and logistics_version_quote_ready(v.id)
                  and coalesce(item->>'areaName','')<>'' and logistics_price_row_quote_supported(item)
                order by name, code
                """).query((rs, rowNum) -> new PublishedCountry(rs.getString("code"), CountryIdentity.name(rs.getString("code"), rs.getString("name")))).list().stream().distinct().toList();
        var attributes = jdbc.sql("""
                select distinct coalesce(nullif(c.payload->>'logisticsAttribute',''),'普货') as attribute
                from logistics_channel c
                join logistics_provider p on p.id=c.provider_id
                join logistics_version v on v.id=c.current_version_id and v.status='published'
                where coalesce((p.payload->>'enabled')::boolean,true)=true
                  and coalesce((c.payload->>'enabled')::boolean,true)=true
                  and c.archived_at is null
                  and not (select paused from logistics_company_state where singleton)
                  and (not (select enabled from logistics_company_state where singleton)
                    or c.id in (select b.channel_id from logistics_company_binding b
                      join logistics_company_channel d on d.id=b.company_channel_id where d.enabled))
                  and c.dataset_id=(select logistics_active_dataset())
                  and logistics_version_quote_ready(v.id)
                order by attribute
                """).query(String.class).list();
        return new PublishedManifest(revisionState.revision(), Instant.now(), revisionState.publishedChannels(), countries, attributes, jdbc.sql("select paused from logistics_company_state where singleton").query(Boolean.class).single());
    }

    @Transactional(readOnly = true)
    public PublishedRules publishedCatalog(String expectedRevision) {
        var revision = manifestRevision().revision();
        if (expectedRevision != null && !expectedRevision.isBlank() && !expectedRevision.equals(revision)) {
            throw new AppException(HttpStatus.CONFLICT, "LOGISTICS_REVISION_CHANGED", "物流正式版本已更新，请重新加载规则");
        }
        return catalogCache.get(revision, () -> {
            var result = readPublishedCatalog(revision);
            requireCurrentRevision(revision);
            return result;
        });
    }

    private PublishedRules readPublishedCatalog(String revision) {
        var sql = """
                with ready_ids as materialized (
                  select c.id as channel_id, c.rule_id, c.code as channel_code,
                    c.payload::text as channel_payload, p.payload::text as provider_payload, v.id as version_id
                  from logistics_channel c
                  join logistics_provider p on p.id=c.provider_id
                  join logistics_version v on v.id=c.current_version_id and v.status='published'
                  where coalesce((p.payload->>'enabled')::boolean,true)=true
                    and coalesce((c.payload->>'enabled')::boolean,true)=true
                    and c.archived_at is null
                    and not (select paused from logistics_company_state where singleton)
                    and (not (select enabled from logistics_company_state where singleton)
                      or c.id in (select b.channel_id from logistics_company_binding b
                        join logistics_company_channel d on d.id=b.company_channel_id where d.enabled))
                    and c.dataset_id=(select logistics_active_dataset())
                    and logistics_version_quote_ready(v.id)
                )
                select distinct ready.channel_id::text as channel_id, ready.rule_id, ready.channel_code,
                  ready.channel_payload, ready.provider_payload,
                  coalesce(item->>'countryCode','') as country_code, coalesce(item->>'areaName','') as area_name,
                  coalesce(item->>'zoneName','') as zone_name, coalesce((item->>'zoneExclude')::boolean,false) as zone_exclude
                from ready_ids ready
                join logistics_version v on v.id=ready.version_id
                cross join lateral jsonb_array_elements(v.quote_rows) item
                where (coalesce(item->>'countryCode','')<>'' or coalesce(item->>'areaName','')<>'') and logistics_price_row_quote_supported(item)
                order by ready.rule_id, country_code, area_name, zone_name, zone_exclude
                """;
        var grouped = new LinkedHashMap<String, ObjectNode>();
        var coverageKeys = new LinkedHashMap<String, Set<String>>();
        jdbc.sql(sql).query((rs, rowNum) -> {
            var channelId = rs.getString("channel_id");
            var rule = grouped.computeIfAbsent(channelId, ignored -> {
                var channel = json(rsString(rs, "channel_payload"));
                var provider = json(rsString(rs, "provider_payload"));
                var value = mapper.createObjectNode();
                value.put("id", rsInt(rs, "rule_id"));
                value.put("logisticsChannelId", channelId);
                value.put("billingVerified", true);
                value.put("name", channel.path("name").asText(rsString(rs, "channel_code")));
                value.put("englishName", rsString(rs, "channel_code").toLowerCase(Locale.ROOT));
                value.put("type", channel.path("type").asText("专线"));
                value.put("currency", "CNY");
                value.put("published", "发布");
                value.put("status", "启用");
                value.putArray("relations").addObject()
                        .put("carrier", provider.path("name").asText(""))
                        .put("channel", channel.path("name").asText(""))
                        .put("channelCode", rsString(rs, "channel_code"))
                        .put("discounts", "-\n-");
                value.put("phoneRequired", false);
                value.put("areaCount", 0);
                value.put("priceRowCount", 0);
                value.putArray("prices");
                coverageKeys.put(channelId, new java.util.HashSet<>());
                return value;
            });
            var countryCode = rs.getString("country_code");
            var areaName = CountryIdentity.name(countryCode, rs.getString("area_name"));
            var zoneName = rs.getString("zone_name");
            var zoneExclude = rs.getBoolean("zone_exclude");
            var key = countryCode + "|" + areaName + "|" + zoneName + "|" + zoneExclude;
            if (coverageKeys.get(channelId).add(key)) {
                ((ArrayNode) rule.path("prices")).addObject()
                        .put("countryCode", countryCode).put("areaName", areaName)
                        .put("zoneName", zoneName).put("zoneExclude", zoneExclude).put("quoteReady", true);
            }
            return channelId;
        }).list();
        grouped.forEach((channelId, rule) -> {
            var prices = (ArrayNode) rule.path("prices");
            rule.put("priceRowCount", prices.size());
            var countries = new java.util.HashSet<String>();
            prices.forEach(price -> countries.add(price.path("countryCode").asText(price.path("areaName").asText(""))));
            rule.put("areaCount", countries.size());
        });
        return new PublishedRules(revision, new ArrayList<>(grouped.values()));
    }

    @Transactional(readOnly = true)
    public PublishedRules publishedRules(String expectedRevision, String attribute, List<String> countries, List<String> channelCodes) {
        var revision = manifestRevision().revision();
        if (expectedRevision != null && !expectedRevision.isBlank() && !expectedRevision.equals(revision)) {
            throw new AppException(HttpStatus.CONFLICT, "LOGISTICS_REVISION_CHANGED", "物流正式版本已更新，请重新加载规则");
        }
        var normalizedCountries = normalized(countries, MAX_COUNTRIES, "报价国家不能为空", "报价国家一次最多查询100个");
        var normalizedChannels = normalizedOptional(channelCodes, MAX_CHANNEL_CODES, "渠道一次最多查询100个");
        var key = new RuleCacheKey(revision, attribute == null ? "" : attribute,
                normalizedCountries.stream().sorted().toList(), normalizedChannels.stream().sorted().toList());
        return ruleCache.get(key, () -> {
            var result = readPublishedRules(revision, attribute, normalizedCountries, normalizedChannels);
            requireCurrentRevision(revision);
            return result;
        });
    }

    private PublishedRules readPublishedRules(String revision, String attribute, List<String> normalizedCountries, List<String> normalizedChannels) {
        var discounts = json(jdbc.sql("select payload::text from finance_setting where setting_key='freight-discount-settings'").query(String.class).optional().orElse("{}"));
        var params = new LinkedHashMap<String, Object>();
        var countryVariants = normalizedCountries.stream().flatMap(value -> CountryIdentity.variants(value).stream())
                .flatMap(value -> java.util.stream.Stream.of(value, value.toLowerCase(Locale.ROOT), value.toUpperCase(Locale.ROOT)))
                .distinct()
                .toList();
        params.put("countries", mapper.valueToTree(countryVariants).toString());
        params.put("discountSourceChannels", mapper.valueToTree(com.milano.quotation.finance.ChannelFreightDiscounts.sourceChannels(discounts)).toString());
        var metadataSql = new StringBuilder("""
                select c.id::text as channel_id, c.rule_id, c.code as channel_code,
                  c.payload::text as channel_payload, p.payload::text as provider_payload,
                  jsonb_build_object(
                    'id',v.id,
                    'importedBy',coalesce(v.workspace_payload->>'importedBy',v.payload->>'importedBy'),
                    'publishedBy',coalesce(v.workspace_payload->>'publishedBy',v.payload->>'publishedBy'),
                    'legacyBillingCompatible',exists(select 1 from logistics_billing_acceptance legacy
                      where legacy.version_id=v.id and legacy.kind='legacy'
                      and legacy.rows_fingerprint=v.rows_fingerprint))::text as version_payload
                from logistics_channel c
                join logistics_provider p on p.id=c.provider_id
                join logistics_version v on v.id=c.current_version_id and v.status='published'
                where coalesce((p.payload->>'enabled')::boolean,true)=true
                  and coalesce((c.payload->>'enabled')::boolean,true)=true
                  and c.archived_at is null
                  and not (select paused from logistics_company_state where singleton)
                  and (not (select enabled from logistics_company_state where singleton)
                    or c.id in (select b.channel_id from logistics_company_binding b
                      join logistics_company_channel d on d.id=b.company_channel_id where d.enabled))
                  and c.dataset_id=(select logistics_active_dataset())
                  and logistics_version_quote_ready(v.id)
                """);
        var rowSql = new StringBuilder("""
                select c.id::text as channel_id,
                  (item - array['notes','rawValues','normalizationNote','sourceFile','sourceRow',
                    'sourceCountry','sourceCountryCode','sourceWeightRange','sourceCode','sourceOriginRegion',
                    'originRegion','rowKey'])::text as row_payload
                from logistics_channel c
                join logistics_provider p on p.id=c.provider_id
                join logistics_version v on v.id=c.current_version_id and v.status='published'
                cross join lateral jsonb_path_query(
                  case when c.id::text in (select jsonb_array_elements_text(cast(:discountSourceChannels as jsonb)))
                    then v.payload->'rows' else v.quote_rows end,
                  '$[*] ? (@.countryCode == $countries[*] || @.areaName == $countries[*])',
                  jsonb_build_object('countries',cast(:countries as jsonb))) item
                where coalesce((p.payload->>'enabled')::boolean,true)=true
                  and coalesce((c.payload->>'enabled')::boolean,true)=true
                  and c.archived_at is null
                  and not (select paused from logistics_company_state where singleton)
                  and (not (select enabled from logistics_company_state where singleton)
                    or c.id in (select b.channel_id from logistics_company_binding b
                      join logistics_company_channel d on d.id=b.company_channel_id where d.enabled))
                  and c.dataset_id=(select logistics_active_dataset())
                  and logistics_version_quote_ready(v.id)
                """);
        if (!normalizedChannels.isEmpty()) {
            params.put("channels", mapper.valueToTree(normalizedChannels.stream().map(value -> value.toLowerCase(Locale.ROOT)).toList()).toString());
            var channelFilter = " and lower(c.code) in (select value from jsonb_array_elements_text(cast(:channels as jsonb)) requested(value))";
            metadataSql.append(channelFilter);
            rowSql.append(channelFilter);
        }
        rowSql.append(" and logistics_price_row_quote_supported(item)");
        metadataSql.append(" order by c.rule_id");
        rowSql.append(" order by c.rule_id, coalesce(item->>'countryCode',''), coalesce((item->>'weightFromKg')::numeric,0)");

        var grouped = new LinkedHashMap<String, ObjectNode>();
        var metadataParams = new LinkedHashMap<>(params);
        metadataParams.remove("countries"); metadataParams.remove("discountSourceChannels");
        jdbc.sql(metadataSql.toString()).params(metadataParams).query((rs, rowNum) -> {
            var channelId = rs.getString("channel_id");
            var channel = json(rsString(rs, "channel_payload"));
            var provider = json(rsString(rs, "provider_payload"));
            var version = json(rsString(rs, "version_payload"));
            var value = mapper.createObjectNode();
            value.put("id", rsInt(rs, "rule_id"));
            value.put("logisticsChannelId",channelId);
            value.put("logisticsVersionId",version.path("id").asText());
            value.put("billingVerified",!version.path("legacyBillingCompatible").asBoolean());
            value.put("name", channel.path("name").asText(rsString(rs, "channel_code")));
            value.put("englishName", rsString(rs, "channel_code").toLowerCase(Locale.ROOT));
            value.put("type", channel.path("type").asText("专线"));
            value.put("currency", "CNY");
            value.put("published", "发布");
            value.put("status", "启用");
            value.put("dates", channel.path("createdAt").asText("") + "|" + channel.path("updatedAt").asText(""));
            value.put("users", version.path("importedBy").asText("") + "|" + version.path("publishedBy").asText(""));
            value.putArray("relations").addObject()
                    .put("carrier", provider.path("name").asText(""))
                    .put("channel", channel.path("name").asText(""))
                    .put("channelCode", rsString(rs, "channel_code"))
                    .put("discounts", "-\n-");
            value.put("phoneRequired", false);
            value.put("areaCount", 0);
            value.put("priceRowCount", 0);
            value.putArray("prices");
            grouped.put(channelId, value);
            return channelId;
        }).list();
        jdbc.sql(rowSql.toString()).params(params).query((rs, rowNum) -> {
            var row = json(rs.getString("row_payload"));
            if (!LogisticsBillingEngine.available(row)) return null;
            if (!eligible(row, attribute)) return null;
            var channelId = rs.getString("channel_id");
            var rule = grouped.get(channelId);
            if (rule == null) return null;

            row = com.milano.quotation.finance.ChannelFreightDiscounts.apply(row,
                    channelId, discounts);
            if (!LogisticsBillingEngine.available(row)) return null;
            row = quotePriceRow(row);
            ((ArrayNode) rule.path("prices")).add(row);
            if (row.path("phoneRequired").asBoolean(false)) rule.put("phoneRequired", true);
            return channelId;
        }).list();
        grouped.values().removeIf(rule -> rule.path("prices").isEmpty());
        grouped.values().forEach(rule -> {
            var prices = (ArrayNode) rule.path("prices");
            var areas = new java.util.HashSet<String>();
            prices.forEach(row -> areas.add(row.path("countryCode").asText(row.path("areaName").asText())));
            rule.put("areaCount", areas.size());
            rule.put("priceRowCount", prices.size());
        });
        return new PublishedRules(revision, new ArrayList<>(grouped.values()));
    }

    private PageResponse<JsonNode> versionArrayPage(UUID versionId, String field, int page, int size, String countryCode, String query) {
        validatePage(page, size);
        if (!Set.of("rows", "issues", "diffRows").contains(field)) throw new IllegalArgumentException("Unsupported logistics array");
        if (!jdbc.sql("select count(*) from logistics_version where id=:id").param("id", versionId).query(Long.class).single().equals(1L)) {
            throw AppException.notFound("物流版本不存在");
        }
        var params = new LinkedHashMap<String, Object>();
        params.put("id", versionId);
        var where = new StringBuilder(" where 1=1");
        if (countryCode != null && !countryCode.isBlank()) {
            where.append(" and (lower(item->>'countryCode')=:country or lower(item->>'areaName')=:country)");
            params.put("country", countryCode.trim().toLowerCase(Locale.ROOT));
        }
        if (query != null && !query.isBlank()) {
            where.append(" and lower(item::text) like :query");
            params.put("query", "%" + query.trim().toLowerCase(Locale.ROOT) + "%");
        }
        var from = "logistics_version v cross join lateral jsonb_array_elements(case when jsonb_typeof(v.payload->'" + field + "')='array' then v.payload->'" + field + "' else '[]'::jsonb end) with ordinality as array_items(item, ordinal)" + where + " and v.id=:id";
        var total = jdbc.sql("select count(*) from " + from).params(params).query(Long.class).single();
        List<JsonNode> items = jdbc.sql("select item::text as payload from " + from + " order by ordinal limit :limit offset :offset")
                .params(withPage(params, page, size)).query((rs, rowNum) -> (JsonNode) json(rs.getString("payload"))).list();
        if(field.equals("issues"))for(var item:items)if(LogisticsEffectiveDate.isDateIssue(item)&&item.path("level").asText().equals("error"))
            ((ObjectNode)item).put("level","warning").put("originalLevel","error");
        return new PageResponse<>(items, page, size, total, pages(total, size));
    }

    private PageResponse<JsonNode> jsonPage(String from, String select, String order, int page, int size, Map<String, Object> params, boolean includeVersion) {
        validatePage(page, size);
        var total = jdbc.sql("select count(*) from " + from).params(params).query(Long.class).single();
        // PostgreSQL can evaluate JSON projection below the sort, decompressing
        // every historical workbook before LIMIT. Materialize the page first.
        List<JsonNode> items = jdbc.sql("with selected as materialized (select * from " + from + " order by " + order +
                        " limit :limit offset :offset) select " + select + " from selected order by " + order)
                .params(withPage(params, page, size)).query((rs, rowNum) -> {
                    var body = json(rs.getString("payload"));
                    if (includeVersion) body.put("_version", rs.getLong("version"));
                    if (!includeVersion && hasColumn(rs, "row_count")) {
                        body.put("rowCount", rs.getLong("row_count"));
                        body.put("issueCount", rs.getLong("issue_count"));
                        body.put("diffCount", rs.getLong("diff_count"));
                        body.put("countryCount", rs.getLong("country_count"));
                        LogisticsEffectiveDate.project(body);
                        body.remove("issues");
                    }
                    return (JsonNode) body;
                }).list();
        return new PageResponse<>(items, page, size, total, pages(total, size));
    }

    private static boolean hasColumn(java.sql.ResultSet rs, String name) {
        try { rs.findColumn(name); return true; } catch (java.sql.SQLException ignored) { return false; }
    }

    private ObjectNode json(String value) {
        try { return (ObjectNode) mapper.readTree(value); }
        catch (Exception exception) { throw new IllegalStateException("物流JSON数据无法解析", exception); }
    }

    private ObjectNode quotePriceRow(ObjectNode source) {
        var result = mapper.createObjectNode();
        QUOTE_PRICE_FIELDS.forEach(field -> {
            if (source.has(field)) result.set(field, source.path(field).deepCopy());
        });
        result.put("areaName",CountryIdentity.name(source.path("countryCode").asText(),source.path("areaName").asText()));
        result.put("quoteReady", true);
        return result;
    }

    static boolean eligible(JsonNode row, String attribute) {
        if ("以色列".equals(attribute)) return CountryIdentity.matches(row.path("countryCode").asText(), row.path("areaName").asText(), "IL")
            && (eligible(row, "以色列自提") || eligible(row, "以色列到门"));
        var mark = attribute == null || attribute.isBlank() ? "普货" : com.milano.quotation.common.LogisticsAttributes.normalize(attribute);
        // Keep cosmetics, non-liquid cosmetics and supplements as distinct shipment attributes.
        var prohibited = splitMarks(row.path("prohibitedMarks").asText(""));
        if (prohibited.contains(mark)) return false;
        if (row.path("prohibitGeneralCargo").asBoolean(false) && "普货".equals(mark)) return false;
        var allowed = splitMarks(row.path("allowedMarks").asText(""));
        return allowed.isEmpty() || "普货".equals(mark) || allowed.contains(mark);
    }

    private static Set<String> splitMarks(String value) {
        var result = new java.util.HashSet<String>();
        for (var item : value.split("[,，、;；|]")) if (!item.isBlank()) result.add(com.milano.quotation.common.LogisticsAttributes.normalize(item));
        return result;
    }

    private static List<String> normalized(List<String> values, int limit, String emptyMessage, String limitMessage) {
        var normalized = normalizedOptional(values, limit, limitMessage);
        if (normalized.isEmpty()) throw AppException.unprocessable(emptyMessage);
        return normalized;
    }

    private static List<String> normalizedOptional(List<String> values, int limit, String limitMessage) {
        if (values == null) return List.of();
        var normalized = values.stream().filter(Objects::nonNull).map(String::trim).filter(value -> !value.isBlank()).distinct().toList();
        if (normalized.size() > limit) throw AppException.unprocessable(limitMessage);
        return normalized;
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) throw AppException.unprocessable("分页参数不合法，size范围为1到200");
    }

    private static Map<String, Object> withPage(Map<String, Object> source, int page, int size) {
        var params = new LinkedHashMap<>(source);
        params.put("limit", size);
        params.put("offset", (long) page * size);
        return params;
    }

    private static int pages(long total, int size) { return total == 0 ? 0 : (int) Math.ceil((double) total / size); }

    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception exception) { throw new IllegalStateException("无法生成物流版本号", exception); }
    }

    private static int rsInt(java.sql.ResultSet rs, String column) {
        try { return rs.getInt(column); } catch (java.sql.SQLException exception) { throw new IllegalStateException(exception); }
    }

    private static String rsString(java.sql.ResultSet rs, String column) {
        try { return rs.getString(column); } catch (java.sql.SQLException exception) { throw new IllegalStateException(exception); }
    }

    public record PublishedCountry(String code, String name) {}
    public record ManifestRevision(String revision, long publishedChannels) {}
    public record PublishedManifest(String revision, Instant generatedAt, long publishedChannels, List<PublishedCountry> countries, List<String> attributes, boolean rebuilding) {
        public PublishedManifest(String revision,Instant generatedAt,long publishedChannels,List<PublishedCountry> countries,List<String> attributes){this(revision,generatedAt,publishedChannels,countries,attributes,false);}
    }
    public record PublishedRules(String revision, List<ObjectNode> rules) {}
}
