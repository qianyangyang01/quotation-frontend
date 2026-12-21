package com.milano.quotation.logistics;

import com.milano.quotation.common.AppException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.security.NoSuchAlgorithmException;

/** Read the published display projection without assembling the whole history in PostgreSQL. */
@Service
public class LogisticsPriceHistoryReader {
    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public LogisticsPriceHistoryReader(DataSource source, ObjectMapper mapper) {
        var template = new JdbcTemplate(source);
        template.setQueryTimeout(3);
        this.jdbc = JdbcClient.create(template);
        this.mapper = mapper;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ObjectNode snapshot() {
        var dataset = jdbc.sql("select logistics_active_dataset()").query(UUID.class).single();
        var snapshot = mapper.createObjectNode().put("dataset", dataset.toString()).put("pendingVersions", 0);
        var revision = newDigest();
        revision.update(dataset.toString().getBytes(StandardCharsets.UTF_8));
        readRows(jdbc.sql("""
                select json_build_object('id', id, 'importedAt', created_at, 'operator', requested_by)::text
                from logistics_import_batch where dataset_id = :dataset order by created_at, id
                """).param("dataset", dataset), snapshot.putArray("importBatches"), revision);
        readRows(jdbc.sql("""
                with channels as (
                    select c.*, p.payload->>'name' provider,
                        coalesce((p.payload->>'enabled')::boolean, true)
                        and coalesce((c.payload->>'enabled')::boolean, true)
                        and not (select paused from logistics_company_state where singleton)
                        and (not (select enabled from logistics_company_state where singleton) or exists (
                            select 1 from logistics_company_binding b join logistics_company_channel d
                            on d.id = b.company_channel_id where b.channel_id = c.id and d.enabled)) visible
                    from logistics_channel c join logistics_provider p on p.id = c.provider_id
                    where c.dataset_id = :dataset and c.archived_at is null
                )
                select json_build_object('id', c.id, 'ruleId', c.rule_id, 'provider', c.provider,
                    'code', c.code, 'current', c.current_version_id, 'name', c.payload->>'name',
                    'attribute', c.payload->>'logisticsAttribute', 'enabled', c.visible,
                    'quoteReady', case when c.visible and c.current_version_id is not null
                        then logistics_version_quote_ready(c.current_version_id) else false end,
                    'eligibilityRevision', concat_ws(':', c.dataset_id, c.current_version_id,
                        (select concat_ws(':', v.status, v.rows_fingerprint) from logistics_version v where v.id=c.current_version_id),
                        (select md5(string_agg(concat_ws(':', a.id, a.kind, a.engine_version, a.rows_fingerprint, a.reviewed_at),
                            ',' order by a.id)) from logistics_billing_acceptance a where a.version_id=c.current_version_id)))::text
                from channels c order by c.id
                """).param("dataset", dataset), snapshot.putArray("channels"), revision);
        readRows(jdbc.sql("""
                with confirmed as materialized (
                    select distinct b.id, item #>> '{}' version_id
                    from logistics_import_batch b
                    cross join lateral jsonb_path_query(b.payload, 'strict $.results[*] ? (exists(@.versionId)).versionId ? (@.type() == "string")',
                        '{}'::jsonb, true) item
                    where b.dataset_id = :dataset
                )
                select case when h.version_id is not null then json_build_object(
                    'id', v.id, 'channel', v.channel_id, 'number', v.version_number, 'status', v.status,
                    'publishedAt', v.published_at, 'fileName', meta."fileName", 'rollbackFromVersionId', meta."rollbackFromVersionId",
                    'baseVersionId', meta."basePublishedVersionId", 'importBatchId', b.id,
                    'rows', '[]'::json, 'preparedPrices', h.prices)::text end
                from logistics_version v join logistics_channel c on c.id = v.channel_id
                cross join lateral jsonb_to_record(v.workspace_payload) as meta(
                    "fileName" text, "rollbackFromVersionId" text, "basePublishedVersionId" text, "batchId" text)
                left join confirmed b on b.version_id = v.id::text and b.id::text = lower(meta."batchId")
                    and coalesce(meta."rollbackFromVersionId", '') = ''
                left join logistics_price_history_projection h on h.version_id = v.id
                    and h.rows_fingerprint = v.rows_fingerprint and h.engine_version = :engine
                where c.dataset_id = :dataset and c.archived_at is null
                    and v.status in ('published','superseded') and v.published_at is not null
                order by v.id
                """).param("dataset", dataset).param("engine", LogisticsPriceHistoryCalculator.VERSION),
                snapshot.putArray("versions"), revision);
        // A corrective release may span several channels without a matching import result.
        // Only attach the opaque operation key when one successful audit record proves the
        // exact version, channel and transaction timestamp. Never expose audit details.
        var releases = jdbc.sql("""
                select v.id::text, min(md5(jsonb_build_array(a.actor_account, a.action, a.request_id,
                    extract(epoch from a.created_at))::text))
                from audit_log a
                join logistics_version v on v.id::text = a.detail->>'afterVersionId'
                    and v.channel_id::text = a.resource_id and v.published_at = a.created_at
                join logistics_channel c on c.id = v.channel_id
                where a.actor_account = 'codex-maintenance' and a.action like 'logistics.%'
                    and a.resource_type = 'logistics-channel' and a.outcome = 'success'
                    and nullif(btrim(a.request_id),'') is not null
                    and c.dataset_id = :dataset and c.archived_at is null
                    and v.status in ('published','superseded')
                group by v.id having count(*) = 1
                """).param("dataset", dataset).query(rs -> {
                    var ids = new java.util.HashMap<String, String>();
                    while (rs.next()) ids.put(rs.getString(1), rs.getString(2));
                    return ids;
                });
        for (var version : snapshot.path("versions")) {
            var id = version.path("id").asText();
            var release = releases.get(id);
            if (release != null && version.path("importBatchId").isNull()
                    && version.path("rollbackFromVersionId").asText("").isBlank()) {
                ((ObjectNode) version).put("publicationBatchId", release);
                revision.update((id + release).getBytes(StandardCharsets.UTF_8));
            }
        }
        return snapshot.put("sourceRevision", HexFormat.of().formatHex(revision.digest()))
                .put("capturedAt", Instant.now().toString());
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private void readRows(JdbcClient.StatementSpec query, ArrayNode target, MessageDigest revision) {
        query.query(rs -> {
            while (rs.next()) {
                var row = rs.getString(1);
                if (row == null) {
                    throw new AppException(HttpStatus.SERVICE_UNAVAILABLE, "PRICE_DISPLAY_UNAVAILABLE",
                            "价格展示暂不可用或正在更新，请稍后手动刷新；不影响价格发布和正常报价");
                }
                revision.update(row.getBytes(StandardCharsets.UTF_8));
                target.add(mapper.readTree(row));
            }
            return target;
        });
    }
}
