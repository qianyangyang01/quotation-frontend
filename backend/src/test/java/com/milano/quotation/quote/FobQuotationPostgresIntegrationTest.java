package com.milano.quotation.quote;

import com.milano.quotation.security.*;
import com.milano.quotation.fob.FobPurchaseService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import tools.jackson.databind.*;
import tools.jackson.databind.node.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest @ActiveProfiles("test") @Testcontainers(disabledWithoutDocker=true)
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class FobQuotationPostgresIntegrationTest {
    @Autowired com.milano.quotation.purchase.PurchaseProductService standardPurchases;
    @Test void zeroPointWithMissingInvoiceTypeKeepsVerificationAndDoesNotMisleadAnOldPage() throws Exception {
        var sku = "FOB-PENDING-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        standardPurchases.upsert(mapper.createObjectNode().put("sku",sku).put("dataSource","standard").put("skuOrigin","manual")
            .put("weightG",60).put("minOrderQty",1).put("purchasePriceCny",10).put("freeShipping","是")
            .put("invoiceType","待确认").put("taxPoint",0).put("taxIncludedPriceCny",10));
        for (var kind : List.of("rebate-fob","rebate-cfr-cif")) {
            mvc.perform(get("/api/v1/fob-pricing/{sku}",sku).session(sessions.get("employee"))
                .param("source","standard").param("classification",kind)).andExpect(status().isConflict());
            mvc.perform(get("/api/v1/fob-pricing/{sku}",sku).session(sessions.get("employee"))
                .param("source","standard").param("classification",kind).param("zeroPointAware","true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.invoicePricing.verificationRequired").value(true))
                .andExpect(jsonPath("$.data.invoicePricing.effectiveTaxPoint").value(.01))
                .andExpect(jsonPath("$.data.pricing.rows[0].taxIncludedCny").value(10.1));
        }
    }
    @Test void explicitZeroAddsOnePercentOnceAcrossClassifiedLookupsSavesAndBatchSplits() throws Exception {
        var sku = "FOB-ZERO-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        standardPurchases.upsert(mapper.createObjectNode().put("sku", sku).put("dataSource", "standard").put("skuOrigin", "manual")
            .put("weightG", 60).put("minOrderQty", 1).put("purchasePriceCny", 15.5).put("freight100Cny", 31.5)
            .put("invoiceType", "普票").put("taxPoint", 0).put("taxIncludedPriceCny", 15.5)
            .put("specialInvoiceType", "专票13").put("specialTaxPoint", 0).put("specialTaxIncludedPriceCny", 15.5));
        var beforePurchase = standardPurchases.get(sku).deepCopy();
        var history = new LinkedHashMap<String, JsonNode>();
        // Test finance settings use 6.7 CNY/USD and coefficients 1.20, 1.08 and 1.11.
        var prices = Map.of("ordinary-fob", "2.86", "rebate-fob", "2.57", "rebate-cfr-cif", "2.65");
        for (var kind : List.of("ordinary-fob", "rebate-fob", "rebate-cfr-cif")) {
            var selected = mapper.readTree(mvc.perform(get("/api/v1/fob-pricing/{sku}", sku).session(sessions.get("employee"))
                .param("source", "auto").param("classification", kind)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray()).path("data");
            var policy = selected.path("invoicePricing");
            assertEquals(5, selected.at("/pricing/policyVersion").asInt());
            assertEquals("zero-tax-point", policy.path("mode").asText());
            assertEquals(0d, policy.path("sourceTaxPoint").asDouble(-1));
            assertEquals(.01, policy.path("effectiveTaxPoint").asDouble());
            assertEquals(kind.equals("ordinary-fob") ? "original-invoice-columns" : "special-invoice-columns",
                policy.path("invoiceFieldSource").asText());
            assertEquals(15.655, selected.at("/pricing/rows/0/taxIncludedCny").asDouble());
            assertEquals(15.97, selected.at("/pricing/rows/0/costCny").asDouble());
            assertEquals(prices.get(kind), selected.at("/pricing/rows/0/declaredUsd").asText());

            var request = input.deepCopy();
            var snapshot = (ObjectNode) request.path("fob");
            snapshot.put("quantity", 50).put("displayMode", "quantity").set("product", selected);
            var sheet = (ObjectNode) snapshot.path("sheet");
            sheet.putArray("rows").addObject().put("key", sku + "-0").putArray("prices").add(new java.math.BigDecimal(prices.get(kind)));
            // Keep the sheet price current to prove that the stale rule alone blocks the save.
            var stale = request.deepCopy();
            ((ObjectNode) stale.at("/fob/product/invoicePricing"))
                .put("mode", kind.equals("ordinary-fob") ? "ordinary-invoice-tax-point" : "actual-tax-point").put("effectiveTaxPoint", 0);
            mvc.perform(post("/api/v1/quotations").session(sessions.get("employee")).with(csrf())
                .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json").content(stale.toString()))
                .andExpect(status().isConflict());

            var id = save("employee", UUID.randomUUID().toString(), request).path("id").asText();
            var loaded = read("employee", id);
            history.put(id, loaded);
            assertEquals(policy, loaded.at("/fob/product/invoicePricing"));
            assertEquals(15.5, loaded.at("/fob/sourceSnapshot/taxIncludedPriceCny").asDouble());
            assertEquals(15.5, loaded.at("/fob/sourceSnapshot/specialTaxIncludedPriceCny").asDouble());
            assertEquals(15.655, loaded.at("/fob/tiers/0/taxIncludedCny").asDouble());
            assertEquals(15.97, loaded.path("totalCostCny").asDouble());
            assertEquals(prices.get(kind), loaded.at("/fob/current/declaredUsd").asText());
            assertSheetPrices(sheet.path("rows"), loaded.at("/fob/sheet/rows"));
            if (kind.equals("ordinary-fob")) assertZeroPointBatchSplit(snapshot, sku);
        }
        assertEquals(beforePurchase, standardPurchases.get(sku));
        assertEquals(4L, jdbc.sql("select count(*) from quotation_record where payload->>'primarySku' = :sku")
            .param("sku", sku).query(Long.class).single());
        for (var prior : history.entrySet()) assertEquals(prior.getValue(), read("employee", prior.getKey()));
    }

    private void assertZeroPointBatchSplit(ObjectNode snapshot, String sku) throws Exception {
        var small = snapshot.deepCopy().put("quantity", 1);
        ((ObjectNode) small.at("/sheet/rows/0")).putArray("prices").add(3.04);
        var batch = snapshot.deepCopy().put("schemaVersion", 2);
        batch.putArray("items").add(snapshot).add(small);
        var rows = ((ObjectNode) batch.path("sheet")).putArray("rows");
        rows.addObject().put("key", "0:" + sku + "-0").putArray("prices").add(2.86);
        rows.addObject().put("key", "1:" + sku + "-0").putArray("prices").add(3.04);
        var body = mapper.createObjectNode().put("kind", "fob").put("customerName", "FOB零点批量测试");
        body.set("fob", batch);
        var records = mapper.readTree(mvc.perform(post("/api/v1/quotations/batch").session(sessions.get("employee")).with(csrf())
            .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json").content(body.toString()))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).at("/data/records");
        assertEquals(1, records.size());
        var saved = read("employee", records.get(0).path("id").asText()).path("fob");
        assertEquals(15.655, saved.at("/tiers/0/taxIncludedCny").asDouble());
        assertEquals(0, saved.at("/ranges/0/extraCny").asInt(-1));
        assertEquals(1, saved.at("/ranges/1/extraCny").asInt());
        assertSheetPrices(rows, saved.at("/sheet/rows"));
    }

    @Test void legacyIncludedPurchaseSavesAndReadsBackWithoutRepricingHistoryOrChangingSource() throws Exception {
        var sku = "LEGACY-FOB-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        var source = FobLegacyPurchaseTest.source().put("sku", sku);
        var procurement = standardPurchases.upsert(source);
        var beforePurchase = standardPurchases.get(sku).deepCopy();
        var selected = fobQuotation.classifiedProduct(sku, "auto", "ordinary-fob");
        assertEquals("standard", selected.path("source").asText());
        assertEquals(4.04, selected.at("/pricing/rows/0/taxIncludedCny").asDouble());
        assertEquals(.21, selected.at("/pricing/rows/0/freightCny").asDouble());
        var request = input.deepCopy(); var snapshot = (ObjectNode) request.path("fob");
        snapshot.set("product", selected); snapshot.put("quantity", 1000).put("displayMode", "quantity");
        var sheet = (ObjectNode) snapshot.path("sheet"); sheet.putArray("quantityLabels").add("Unit Price");
        sheet.putArray("rows").addObject().put("key", sku + "-0").putArray("prices").add(.76);
        var key = UUID.randomUUID().toString(); var quote = save("employee", key, request);
        var id = quote.path("id").asText(); assertEquals(id, save("employee", key, request).path("id").asText());
        var loaded = read("employee", id);
        assertEquals("legacy_2026", loaded.at("/fob/sourceSnapshot/dataSource").asText());
        assertEquals("tax_included", loaded.at("/fob/sourceSnapshot/purchasePriceBasis").asText());
        assertEquals(4.04, loaded.at("/fob/sourceSnapshot/purchasePriceCny").asDouble());
        assertEquals(beforePurchase, standardPurchases.get(sku));
        var changed = ((ObjectNode) procurement.deepCopy()).put("taxIncludedPriceCny", 5.05);
        standardPurchases.upsert(changed);
        assertEquals(5.05, fobQuotation.classifiedProduct(sku, "auto", "ordinary-fob").at("/pricing/rows/0/taxIncludedCny").asDouble());
        assertEquals(loaded, read("employee", id));
        mvc.perform(post("/api/v1/quotations").session(sessions.get("employee")).with(csrf())
            .header("Idempotency-Key", UUID.randomUUID().toString()).contentType("application/json").content(request.toString()))
            .andExpect(status().isConflict());
    }
    @Test void newSpecialFieldsDriveAutoLookupAndSaveWhileHistoryRemainsAnExactSnapshot() throws Exception {
        var source=mapper.createObjectNode().put("sku","FOB-SAVE").put("dataSource","standard").put("skuOrigin","manual")
            .put("weightG",60).put("minOrderQty",1).put("purchasePriceCny",7.2).put("freeShipping","是")
            .put("taxIncludedPriceCny",7.416).put("taxPoint",.03).put("invoiceType","普票")
            .put("specialTaxIncludedPriceCny",8.136).put("specialTaxPoint",.13).put("specialInvoiceType","专票13");
        var saved=standardPurchases.upsert(source);
        var selected=fobQuotation.classifiedProduct("FOB-SAVE","auto","rebate-fob");
        assertEquals("standard",selected.path("source").asText());assertEquals("专票13",selected.path("invoiceType").asText());
        assertEquals(8.136,selected.at("/pricing/rows/0/taxIncludedCny").asDouble());
        assertEquals(7.416,fobQuotation.classifiedProduct("FOB-SAVE","standard","ordinary-fob").at("/pricing/rows/0/taxIncludedCny").asDouble());
        assertEquals("fob",fobQuotation.classifiedProduct("FOB-SAVE","fob","rebate-fob").path("source").asText());
        var request=input.deepCopy();var snapshot=(ObjectNode)request.path("fob");snapshot.set("product",selected);
        snapshot.put("quantity",1000).put("displayMode","quantity");
        var sheet=(ObjectNode)snapshot.path("sheet");sheet.putArray("quantityLabels").add("Unit Price");
        sheet.putArray("rows").addObject().put("key","FOB-SAVE-0").putArray("prices").add(1.31);
        var quote=save("employee",UUID.randomUUID().toString(),request);
        var quoteId=quote.path("id").asText();
        var before=jdbc.sql("select payload::text from quotation_record where id=cast(:id as uuid)").param("id",quoteId).query(String.class).single();
        var changed=((ObjectNode)saved.deepCopy()).put("specialTaxPoint",.10).put("specialTaxIncludedPriceCny",7.92);
        standardPurchases.upsert(changed);
        assertEquals(7.92,fobQuotation.classifiedProduct("FOB-SAVE","auto","rebate-fob").at("/pricing/rows/0/taxIncludedCny").asDouble());
        assertEquals(before,jdbc.sql("select payload::text from quotation_record where id=cast(:id as uuid)").param("id",quoteId).query(String.class).single());
        mvc.perform(post("/api/v1/quotations").session(sessions.get("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(request.toString())).andExpect(status().isConflict());
        // Avoid affecting fixtures in other methods which share this test container.
        jdbc.sql("delete from purchase_product where sku='FOB-SAVE'").update();
    }
    static void assertSheetPrices(JsonNode expected,JsonNode actual) {
        assertEquals(expected.size(),actual.size());
        for(int row=0;row<expected.size();row++) {
            var left=expected.get(row).path("prices");var right=actual.get(row).path("prices");
            assertEquals(left.size(),right.size());
            for(int column=0;column<left.size();column++) assertEquals(0,left.get(column).decimalValue().compareTo(right.get(column).decimalValue()));
        }
    }
    static void applyDiscount(ObjectNode snapshot) {
        snapshot.put("discount",new java.math.BigDecimal("0.95"));
        for(var row:snapshot.at("/sheet/rows")) {
            var prices=(ArrayNode)row.path("prices");
            for(int i=0;i<prices.size();i++) prices.set(i,DecimalNode.valueOf(prices.get(i).decimalValue().multiply(new java.math.BigDecimal("0.95")).setScale(2,java.math.RoundingMode.HALF_UP)));
        }
        for(var item:snapshot.path("items")) applyDiscount((ObjectNode)item);
    }
    @Test void discountRoundTripsThroughDatabaseWithoutTouchingPriorPriceOrReview() throws Exception {
        var original=save("employee",UUID.randomUUID().toString(),input);var originalId=original.path("id").asText();
        var before=read("employee",originalId).deepCopy();
        var request=input.deepCopy();applyDiscount((ObjectNode)request.path("fob"));
        var key=UUID.randomUUID().toString();var saved=save("employee",key,request);var id=saved.path("id").asText();
        assertNotEquals(originalId,id);assertEquals(id,save("employee",key,request).path("id").asText());
        for(var role:List.of("employee","finance","super_admin")) {
            var loaded=read(role,id);assertEquals(.95,loaded.at("/fob/discount").asDouble());
            assertSheetPrices(request.at("/fob/sheet/rows"),loaded.at("/fob/sheet/rows"));
        }
        assertEquals(before,read("employee",originalId));
        var count=jdbc.sql("select count(*) from quotation_record").query(Long.class).single();
        ((ObjectNode)request.path("fob")).put("discount",0);
        mvc.perform(post("/api/v1/quotations").session(sessions.get("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(request.toString())).andExpect(status().isUnprocessableEntity());
        assertEquals(count,jdbc.sql("select count(*) from quotation_record").query(Long.class).single());
        assertEquals(before,read("employee",originalId));
    }
    @Test void discountedBatchSavesEachSkuWithTheSameCanonicalPriceAndDiscount() throws Exception {
        var batch=FobClassifiedTestData.request(FobBatchQuotationTest.input(2));
        for(var item:batch.at("/fob/items")) {
            var p=(ObjectNode)item.path("product").deepCopy();p.put("weightRaw","60 g");
            jdbc.sql("insert into fob_purchase_product(sku,payload,version,created_at,updated_at) values(:sku,cast(:p as jsonb),0,now(),'2026-10-09T00:00:00Z') on conflict(sku) do update set payload=excluded.payload,updated_at=excluded.updated_at")
                .param("sku",p.path("sku").asText()).param("p",p.toString()).update();
        }
        applyDiscount((ObjectNode)batch.path("fob"));
        var body=mapper.createObjectNode().put("kind","fob").put("customerName","折扣批量测试");body.set("fob",batch.path("fob"));
        var result=mapper.readTree(mvc.perform(post("/api/v1/quotations/batch").session(sessions.get("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(body.toString())).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");
        assertEquals(2,result.path("records").size());
        int index=0;for(var record:result.path("records")) {
            var loaded=read("employee",record.path("id").asText());assertEquals(.95,loaded.at("/fob/discount").asDouble());
            assertSheetPrices(batch.at("/fob/items/"+(index++)+"/sheet/rows"),loaded.at("/fob/sheet/rows"));
        }
    }
    @Container static final PostgreSQLContainer<?> postgres=new PostgreSQLContainer<>("postgres:16.4-alpine");
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",postgres::getJdbcUrl);r.add("spring.datasource.username",postgres::getUsername);r.add("spring.datasource.password",postgres::getPassword);
        r.add("spring.sql.init.mode",()->"never");r.add("spring.jpa.hibernate.ddl-auto",()->"validate");r.add("spring.jpa.defer-datasource-initialization",()->"false");r.add("spring.flyway.enabled",()->"true");
    }
    @Autowired WebApplicationContext context;@Autowired UserAccountRepository users;@Autowired PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;@Autowired JdbcClient jdbc;@Autowired FobPurchaseService purchases;@Autowired FobQuotation fobQuotation;
    MockMvc mvc;Map<String,MockHttpSession> sessions;ObjectNode input;
    @BeforeEach void setup() throws Exception {
        mvc=webAppContextSetup(context).apply(springSecurity()).build();sessions=new HashMap<>();
        String suffix=UUID.randomUUID().toString().substring(0,8).toUpperCase();
        for(String role:List.of("super_admin","finance","employee","employee2","purchase")) {
            var account=role.toUpperCase()+suffix;users.saveAndFlush(UserAccount.create(account,role,encoder.encode("FobSaveTest123"),role.equals("employee2")?"employee":role,false));
            var login=mvc.perform(post("/api/v1/auth/login").with(csrf()).contentType("application/json").content(mapper.createObjectNode().put("account",account).put("password","FobSaveTest123").toString())).andExpect(status().isOk()).andReturn();
            sessions.put(role,(MockHttpSession)login.getRequest().getSession(false));
        }
        input=FobQuotationTest.input();
        jdbc.sql("insert into finance_setting(setting_key,payload,version,updated_at) values('exchange-rate',cast(:p as jsonb),0,now()) on conflict(setting_key) do update set payload=excluded.payload,version=finance_setting.version+1").param("p","{\"usdCny\":6.7}").update();
        var source=mapper.createObjectNode().put("sku","FOB-SAVE").put("category","内裤").put("weightRaw","60 g");source.set("parsed",input.at("/fob/product/parsed"));
        jdbc.sql("insert into fob_purchase_product(sku,payload,version,created_at,updated_at) values('FOB-SAVE',cast(:p as jsonb),0,now(),'2026-10-09T00:00:00Z') on conflict(sku) do update set payload=excluded.payload,version=fob_purchase_product.version+1,updated_at=excluded.updated_at").param("p",source.toString()).update();
        input=FobClassifiedTestData.request(input);
    }
    JsonNode save(String role,String key,ObjectNode body) throws Exception {
        return mapper.readTree(mvc.perform(post("/api/v1/quotations").session(sessions.get(role)).with(csrf()).header("Idempotency-Key",key).contentType("application/json").content(body.toString())).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");
    }
    JsonNode read(String role,String id) throws Exception {
        var result=mapper.readTree(mvc.perform(get("/api/v1/quotations/"+id).session(sessions.get(role))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");
        // Compare common snapshot fields across roles; admin-only coefficient visibility is checked separately.
        FobCoefficientVisibility.redact(result);return result;
    }
    @Test void savesSnapshotWithIdempotencyOwnerIsolationAndAdminInspectionRoundTrip() throws Exception {
        var key=UUID.randomUUID().toString();var row=save("employee",key,input);String id=row.path("id").asText();var snapshot=row.path("fob");
        assertEquals("fob",row.path("quoteMode").asText());assertEquals(id,save("employee",key,input).path("id").asText());
        for(String role:List.of("employee","super_admin","finance"))assertEquals(snapshot,read(role,id).path("fob"));
        mvc.perform(get("/api/v1/quotations/"+id).session(sessions.get("super_admin"))).andExpect(status().isOk()).andExpect(jsonPath("$.data.fob.product.pricing.fobCoefficient").value(1.08));
        mvc.perform(get("/api/v1/quotations/"+id).session(sessions.get("employee"))).andExpect(status().isOk()).andExpect(jsonPath("$.data.fob.product.pricing.fobCoefficient").doesNotExist());
        mvc.perform(get("/api/v1/quotations/"+id).session(sessions.get("employee2"))).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/quotations").session(sessions.get("purchase")).with(csrf()).header("Idempotency-Key","denied").contentType("application/json").content(input.toString())).andExpect(status().isForbidden());
        var mark=mapper.createObjectNode().put("_version",row.path("_version").asLong()).put("_reviewVersion",0).put("spotChecked",true);
        for(String role:List.of("employee","finance"))mvc.perform(patch("/api/v1/quotations/"+id+"/spot-check").session(sessions.get(role)).with(csrf()).contentType("application/json").content(mark.toString())).andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/quotations/"+id+"/spot-check").session(sessions.get("super_admin")).with(csrf()).contentType("application/json").content(mark.toString())).andExpect(status().isOk());
        var checked=read("employee",id);assertTrue(checked.path("spotChecked").asBoolean());assertEquals(snapshot,checked.path("fob"));
        mark.put("spotChecked",false).put("_reviewVersion",checked.path("_reviewVersion").asLong());
        mvc.perform(patch("/api/v1/quotations/"+id+"/spot-check").session(sessions.get("super_admin")).with(csrf()).contentType("application/json").content(mark.toString())).andExpect(status().isOk());
        assertFalse(read("employee",id).path("spotChecked").asBoolean());
        var search=mvc.perform(get("/api/v1/quotations/search").param("scope","mine").param("q",row.path("no").asText()).param("quoteMode","fob").session(sessions.get("employee"))).andExpect(status().isOk()).andReturn();
        assertEquals("fob",mapper.readTree(search.getResponse().getContentAsByteArray()).at("/data/items/0/quoteMode").asText());
        jdbc.sql("update finance_setting set payload='{"+'"'+"usdCny"+'"'+":7}',version=version+1 where setting_key='exchange-rate'").update();
        jdbc.sql("update fob_purchase_product set updated_at=now(),version=version+1 where sku='FOB-SAVE'").update();
        assertEquals(snapshot,read("employee",id).path("fob"));assertEquals(id,save("employee",key,input).path("id").asText());
        mvc.perform(post("/api/v1/quotations").session(sessions.get("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(input.toString())).andExpect(status().isConflict());
    }
    @Test void staleSourceAndTamperedPricesNeverPersistOrLeakIntoOtherModes() throws Exception {
        long before=jdbc.sql("select count(*) from quotation_record").query(Long.class).single();
        var forged=input.deepCopy();((ArrayNode)forged.at("/fob/sheet/rows/0/prices")).set(0,DoubleNode.valueOf(.01));
        mvc.perform(post("/api/v1/quotations").session(sessions.get("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(forged.toString())).andExpect(status().isConflict());
        var stale=input.deepCopy();((ObjectNode)stale.at("/fob/product")).put("updatedAt","2000-01-01T00:00:00Z");
        mvc.perform(post("/api/v1/quotations").session(sessions.get("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(stale.toString())).andExpect(status().isConflict());
        forged.put("quoteMode","single");mvc.perform(post("/api/v1/quotations").session(sessions.get("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(forged.toString())).andExpect(status().isUnprocessableEntity());
        assertEquals(before,jdbc.sql("select count(*) from quotation_record").query(Long.class).single());
    }
    @Test void batchPreviewSaveSearchOwnershipDealAndSnapshotRoundTrip() throws Exception {
        var batch=FobClassifiedTestData.request(FobBatchQuotationTest.input(20));
        for(var item:batch.at("/fob/items")) {
            var p=(ObjectNode)item.path("product").deepCopy();p.put("weightRaw","60 g");
            jdbc.sql("insert into fob_purchase_product(sku,payload,version,created_at,updated_at) values(:sku,cast(:p as jsonb),0,now(),'2026-10-09T00:00:00Z') on conflict(sku) do update set payload=excluded.payload,updated_at=excluded.updated_at")
                .param("sku",p.path("sku").asText()).param("p",p.toString()).update();
        }
        long before=jdbc.sql("select count(*) from quotation_record").query(Long.class).single();
        mvc.perform(post("/api/v1/quotations/fob/preview").session(sessions.get("employee")).with(csrf()).contentType("application/json").content(batch.toString())).andExpect(status().isOk());
        assertEquals(before,jdbc.sql("select count(*) from quotation_record").query(Long.class).single());
        mvc.perform(post("/api/v1/quotations/fob/preview").session(sessions.get("purchase")).with(csrf()).contentType("application/json").content(batch.toString())).andExpect(status().isForbidden());
        var key=UUID.randomUUID().toString();var saved=save("employee",key,batch);var id=saved.path("id").asText();var snapshot=saved.path("fob");
        assertEquals(20,snapshot.path("items").size());assertEquals(id,save("employee",key,batch).path("id").asText());
        assertEquals(before+1,jdbc.sql("select count(*) from quotation_record").query(Long.class).single());
        assertEquals(snapshot,read("finance",id).path("fob"));
        mvc.perform(get("/api/v1/quotations/"+id).session(sessions.get("employee2"))).andExpect(status().isForbidden());
        var search=mvc.perform(get("/api/v1/quotations/search").param("q","SKU19").param("quoteMode","fob").session(sessions.get("employee"))).andExpect(status().isOk()).andReturn();
        assertEquals(id,mapper.readTree(search.getResponse().getContentAsByteArray()).at("/data/items/0/id").asText());
        var deal=mapper.createObjectNode().put("_version",saved.path("_version").asLong()).put("status","won").put("closedAt","2026-10-11").put("actualQuoteUsd",3.04).put("actualQuoteCny",20.368).put("dealQuantity",2);
        deal.putArray("dealLines").addObject().put("id","batch-deal").put("optionId","fob:19:declared").put("unitPriceUsd",1.52).put("quantity",2).put("amountUsd",3.04);
        mvc.perform(patch("/api/v1/quotations/"+id).session(sessions.get("employee")).with(csrf()).contentType("application/json").content(deal.toString())).andExpect(status().isOk());
        var updated=read("employee",id);assertEquals(snapshot,updated.path("fob"));assertEquals("SKU19 · 报关",updated.at("/dealLines/0/optionLabel").asText());
        jdbc.sql("update fob_purchase_product set updated_at=now(),version=version+1 where sku='SKU19'").update();
        mvc.perform(post("/api/v1/quotations").session(sessions.get("employee")).with(csrf()).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(batch.toString())).andExpect(status().isConflict());
        assertEquals(before+1,jdbc.sql("select count(*) from quotation_record").query(Long.class).single());assertEquals(snapshot,read("employee",id).path("fob"));
    }

    @Test void concurrentRetriesProduceOneRecordAndOneAuditEntry() throws Exception {
        String key=UUID.randomUUID().toString();
        var executor=java.util.concurrent.Executors.newFixedThreadPool(6);
        try {
            var start=new java.util.concurrent.CountDownLatch(1);
            var jobs=new ArrayList<java.util.concurrent.Future<String>>();
            for(int i=0;i<6;i++)jobs.add(executor.submit(()->{start.await();return save("employee",key,input.deepCopy()).path("id").asText();}));
            start.countDown();var ids=new HashSet<String>();for(var job:jobs)ids.add(job.get(30,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1,ids.size());
            assertEquals(1L,jdbc.sql("select count(*) from audit_log where action='quotation.create' and resource_id=:id").param("id",ids.iterator().next()).query(Long.class).single());
        } finally {executor.shutdownNow();}
    }


    ObjectNode batchRecord() throws Exception {
        var batch=FobBatchQuotationTest.input(3);
        for(var item:batch.at("/fob/items")) {
            var p=(ObjectNode)item.path("product").deepCopy();p.put("weightRaw","60 g");
            jdbc.sql("insert into fob_purchase_product(sku,payload,version,created_at,updated_at) values(:sku,cast(:p as jsonb),0,now(),'2026-10-09T00:00:00Z') on conflict(sku) do update set payload=excluded.payload,updated_at=excluded.updated_at")
                .param("sku",p.path("sku").asText()).param("p",p.toString()).update();
        }
        // Seed a previously saved dual-price legacy record. New HTTP submissions require classification.
        var payload=fobQuotation.prepare(batch);var id=UUID.randomUUID();var now=java.time.Instant.now();
        var principal=((org.springframework.security.core.context.SecurityContext)sessions.get("employee").getAttribute("SPRING_SECURITY_CONTEXT")).getAuthentication();
        var no="LEGACY-"+id.toString().replace("-","");
        payload.put("id",id.toString()).put("no",no).put("salespersonName","employee").put("salespersonAccount",principal.getName()).put("status","pending").put("createdAt",now.toString()).put("updatedAt",now.toString()).put("quoteConfirmed",false);
        payload.putArray("revisions");QuotationFinanceReview.initialize(payload);
        jdbc.sql("insert into quotation_record(id,quote_no,owner_account,status,payload,version,created_at,updated_at) values(:id,:no,:owner,'pending',cast(:payload as jsonb),0,:now,:now)")
            .param("id",id).param("no",no).param("owner",principal.getName()).param("payload",payload.toString()).param("now",java.sql.Timestamp.from(now)).update();
        return (ObjectNode)read("employee",id.toString());
    }
    ObjectNode versions(JsonNode row) {return mapper.createObjectNode().put("_version",row.path("_version").asLong()).put("_reviewVersion",row.path("_reviewVersion").asLong());}
    JsonNode claim(JsonNode row) throws Exception {
        var body=versions(row).put("action","claim");
        return mapper.readTree(mvc.perform(patch("/api/v1/quotations/"+row.path("id").asText()+"/finance-review").session(sessions.get("super_admin")).with(csrf()).contentType("application/json").content(body.toString())).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");
    }
    org.springframework.test.web.servlet.ResultActions correction(String role,JsonNode row,String action,ObjectNode body,String key) throws Exception {
        return mvc.perform(post("/api/v1/quotations/"+row.path("id").asText()+"/fob-corrections/"+action).session(sessions.get(role)).with(csrf()).header("Idempotency-Key","test-key-"+key).contentType("application/json").content(body.toString()));
    }
    JsonNode returned(JsonNode row) throws Exception {
        var claimed=claim(row);var approval=versions(claimed).put("action","approve");
        approval.putArray("items").addObject().put("index",2);
        correction("super_admin",row,"review",approval,"selected-approval").andExpect(status().isOk());
        claimed=claim(read("employee",row.path("id").asText()));
        var body=versions(claimed).put("action","return").put("approveOthers",false);
        body.putArray("items").addObject().put("index",0).put("reason","采购克重不对，请核实").put("exceptionType","other");
        body.withArray("items").addObject().put("index",1).put("exceptionType","purchase-price");
        correction("super_admin",row,"review",body,"unused").andExpect(status().isOk());return read("employee",row.path("id").asText());
    }
    ObjectNode fresh(JsonNode row,int index) throws Exception {
        String sku=row.at("/fob/items/"+index+"/product/sku").asText();
        jdbc.sql("update fob_purchase_product set updated_at='2026-10-11T12:00:00Z',version=version+1 where sku=:sku").param("sku",sku).update();
        var item=(ObjectNode)row.at("/fob/items/"+index).deepCopy();((ObjectNode)item.path("product")).put("updatedAt","2026-10-11T12:00:00Z");return item;
    }
    String originalPayload(JsonNode row) {return jdbc.sql("select payload::text from quotation_record where id=cast(:id as uuid)").param("id",row.path("id").asText()).query(String.class).single();}
    @Test void itemReturnPartialCorrectionAndReapprovalPreserveOriginalAndOtherAccountsAgree() throws Exception {
        var original=batchRecord();var raw=originalPayload(original);var row=returned(original);var approved=row.at("/fobItemReviews/2").deepCopy();
        assertEquals("approved",approved.path("status").asText());assertEquals("采购克重不对，请核实",row.at("/fobItemReviews/0/reason").asText());
        var inbox=mapper.readTree(mvc.perform(get("/api/v1/review-notifications").session(sessions.get("employee"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertEquals("fob-return",inbox.at("/data/items/0/kind").asText());
        var body=versions(row);body.putArray("items").addObject().put("index",0).set("snapshot",fresh(row,0));var key=UUID.randomUUID().toString();
        correction("employee",row,"submit",body,key).andExpect(status().isOk());
        correction("employee",row,"submit",body,key).andExpect(status().isOk());
        var updated=read("employee",row.path("id").asText());
        assertEquals(1,updated.path("fobRevision").asInt());assertEquals("pending",updated.path("financeReviewStatus").asText());
        assertEquals("pending",updated.at("/fobItemReviews/0/status").asText());assertEquals("rejected",updated.at("/fobItemReviews/1/status").asText());
        var queue=mapper.readTree(mvc.perform(get("/api/v1/quotations/search").param("scope","company").param("q",row.path("no").asText()).param("reviewStatus","pending").session(sessions.get("super_admin"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertEquals(row.path("id").asText(),queue.at("/data/items/0/id").asText());assertEquals(updated.path("fob"),queue.at("/data/items/0/fob"));
        assertEquals(approved,updated.at("/fobItemReviews/2"));assertEquals(original.at("/fob/items/2"),updated.at("/fob/items/2"));assertEquals(raw,originalPayload(original));
        var deal=mapper.createObjectNode().put("_version",updated.path("_version").asLong()).put("status","won").put("closedAt","2026-10-11").put("actualQuoteUsd",3.04).put("dealQuantity",2);
        deal.putArray("dealLines").addObject().put("id","deal").put("optionId","fob:0:declared").put("unitPriceUsd",1.52).put("quantity",2).put("amountUsd",3.04);
        mvc.perform(patch("/api/v1/quotations/"+row.path("id").asText()).session(sessions.get("employee")).with(csrf()).contentType("application/json").content(deal.toString())).andExpect(status().isConflict());
        for(String role:List.of("super_admin","finance"))assertEquals(updated.path("fob"),read(role,row.path("id").asText()).path("fob"));
        var oldVersion=mapper.readTree(mvc.perform(get("/api/v1/quotations/"+row.path("id").asText()+"/fob-corrections/revisions/0").session(sessions.get("employee"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");
        assertEquals(original.path("fob"),oldVersion);
        var revision=mapper.readTree(mvc.perform(get("/api/v1/quotations/"+row.path("id").asText()+"/fob-corrections/revisions/1").session(sessions.get("finance"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray()).path("data");assertEquals(updated.path("fob"),revision);
        var claimed=claim(updated);var approval=versions(claimed).put("action","approve");approval.putArray("items").addObject().put("index",1);
        correction("super_admin",row,"review",approval,"x").andExpect(status().isConflict());
        ((ObjectNode)approval.at("/items/0")).put("index",0);correction("super_admin",row,"review",approval,"x").andExpect(status().isOk());
        var finalRow=read("employee",row.path("id").asText());assertEquals("approved",finalRow.at("/fobItemReviews/0/status").asText());assertEquals(approved,finalRow.at("/fobItemReviews/2"));assertEquals(raw,originalPayload(original));
        assertEquals(1L,jdbc.sql("select count(*) from audit_log where action='quotation.review.fob-resubmit' and resource_id=:id").param("id",row.path("id").asText()).query(Long.class).single());
    }
    @Test void confirmedUnchangedReturnCanReenterReviewWithoutChangingPricesOrLosingHistory() throws Exception {
        var original=batchRecord();var raw=originalPayload(original);var row=returned(original);var body=versions(row);
        var entry=body.putArray("items").addObject().put("index",0);entry.set("snapshot",row.at("/fob/items/0"));
        correction("employee",row,"submit",body,"unconfirmed").andExpect(status().isConflict());
        entry.put("confirmUnchanged","true");correction("employee",row,"submit",body,"malformed").andExpect(status().isUnprocessableEntity());
        entry.put("confirmUnchanged",true);
        var forged=body.deepCopy();((ArrayNode)forged.at("/items/0/snapshot/sheet/rows/0/prices")).set(0,DoubleNode.valueOf(.01));
        correction("employee",row,"submit",forged,"confirmed-tamper").andExpect(status().isConflict());
        correction("employee2",row,"submit",body,"confirmed-foreign").andExpect(status().isForbidden());
        correction("employee",row,"submit",body,"confirmed").andExpect(status().isOk());
        correction("employee",row,"submit",body,"confirmed").andExpect(status().isOk());
        var updated=read("employee",row.path("id").asText());
        assertEquals(1,updated.path("fobRevision").asInt());assertEquals("pending",updated.at("/fobItemReviews/0/status").asText());
        assertEquals(row.at("/fobItemReviews/0/reason"),updated.at("/fobItemReviews/0/reason"));
        assertEquals(row.at("/fob/items/0/current"),updated.at("/fob/items/0/current"));assertEquals(row.at("/fob/items/0/ranges"),updated.at("/fob/items/0/ranges"));
        assertEquals(row.at("/fobItemReviews/1"),updated.at("/fobItemReviews/1"));assertEquals(row.at("/fobItemReviews/2"),updated.at("/fobItemReviews/2"));assertEquals(raw,originalPayload(original));
        var history=jdbc.sql("select state::text from quotation_review where id=cast(:id as uuid)").param("id",row.path("id").asText()).query(String.class).single();
        assertTrue(history.contains("confirmedUnchanged"));assertTrue(history.contains("按原价重新提交审核"));assertTrue(history.contains("fob-return"));
        var search=mapper.readTree(mvc.perform(get("/api/v1/quotations/search").param("q",row.path("no").asText()).param("reviewStatus","returned").session(sessions.get("employee"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray());
        assertEquals(row.path("id").asText(),search.at("/data/items/0/id").asText());
        assertEquals("pending",search.at("/data/items/0/financeReviewStatus").asText());
        correction("employee",row,"submit",body,"stale-confirmed").andExpect(status().isConflict());
        var claimed=claim(updated);var approval=versions(claimed).put("action","approve");approval.putArray("items").addObject().put("index",0);
        correction("super_admin",row,"review",approval,"confirmed-approve").andExpect(status().isOk());
        assertEquals("approved",read("employee",row.path("id").asText()).at("/fobItemReviews/0/status").asText());
    }
    @Test void correctionRejectsUnchangedTamperedMissingStaleAndForeignRequestsAtomically() throws Exception {
        var original=batchRecord();var raw=originalPayload(original);var row=returned(original);var body=versions(row);
        body.putArray("items").addObject().put("index",0).set("snapshot",row.at("/fob/items/0"));
        correction("employee",row,"submit",body,"unchanged").andExpect(status().isConflict());
        correction("employee2",row,"submit",body,"foreign").andExpect(status().isForbidden());
        correction("purchase",row,"submit",body,"purchase").andExpect(status().isForbidden());
        var newer=fresh(row,0);((ObjectNode)body.at("/items/0")).set("snapshot",newer);
        var tampered=body.deepCopy();((ArrayNode)tampered.at("/items/0/snapshot/sheet/rows/0/prices")).set(0,DoubleNode.valueOf(.01));
        correction("employee",row,"submit",tampered,"tamper").andExpect(status().isConflict());
        var changedSku=body.deepCopy();((ObjectNode)changedSku.at("/items/0/snapshot/product")).put("sku","SKU2");
        correction("employee",row,"submit",changedSku,"sku").andExpect(status().isUnprocessableEntity());
        // A good first item followed by a deleted SKU must not persist a partial revision.
        body.withArray("items").addObject().put("index",1).set("snapshot",row.at("/fob/items/1"));
        jdbc.sql("delete from fob_purchase_product where sku='SKU1'").update();
        correction("employee",row,"submit",body,"missing").andExpect(status().isNotFound());
        var unchanged=read("employee",row.path("id").asText());assertFalse(unchanged.has("fobRevision"));assertEquals(row.path("fobItemReviews"),unchanged.path("fobItemReviews"));assertEquals(raw,originalPayload(original));
        ((ArrayNode)body.path("items")).remove(1);
        jdbc.sql("update fob_purchase_product set updated_at='2026-10-11T13:00:00Z',version=version+1 where sku='SKU0'").update();
        correction("employee",row,"submit",body,"stale-source").andExpect(status().isConflict());
        body.put("_reviewVersion",999);correction("employee",row,"submit",body,"stale-review").andExpect(status().isConflict());
    }
    @Test void itemReviewNeedsClaimAndReasonAndCannotFallBackToGlobalCompletion() throws Exception {
        var row=batchRecord();var body=versions(row).put("action","return");body.putArray("items").addObject().put("index",0).put("reason","原因");
        correction("super_admin",row,"review",body,"x").andExpect(status().isConflict());
        var claimed=claim(row);body=versions(claimed).put("action","return");body.putArray("items").addObject().put("index",0).put("reason","  ");
        correction("super_admin",row,"review",body,"x").andExpect(status().isUnprocessableEntity());
        correction("finance",row,"review",body,"x").andExpect(status().isConflict());
        correction("employee",row,"review",body,"x").andExpect(status().isForbidden());
        var global=versions(claimed).put("action","complete").put("financeReviewStatus","approved");
        mvc.perform(patch("/api/v1/quotations/"+row.path("id").asText()+"/finance-review").session(sessions.get("super_admin")).with(csrf()).contentType("application/json").content(global.toString())).andExpect(status().isUnprocessableEntity());
    }

    @Test void perItemConclusionsRoundTripWithoutChangingUnselectedOrHistoricalPrices() throws Exception {
        var original=batchRecord();var raw=originalPayload(original);var claimed=claim(original);
        var untouched=claimed.at("/fobItemReviews/1").deepCopy();
        var body=versions(claimed).put("action","approve").put("reviewResult","logistics-exempt").put("note","采购资料已核实");
        body.putArray("items").addObject().put("index",0);
        correction("super_admin",original,"review",body,"exempt").andExpect(status().isOk());
        var saved=read("employee",original.path("id").asText());
        assertEquals("approved",saved.at("/fobItemReviews/0/status").asText());
        assertEquals("logistics-exempt",saved.at("/fobItemReviews/0/reviewResult").asText());
        assertEquals("采购资料已核实",saved.at("/fobItemReviews/0/note").asText());
        assertEquals(untouched,saved.at("/fobItemReviews/1"));assertEquals("pending",saved.path("financeReviewStatus").asText());
        assertEquals(saved.path("fobItemReviews"),read("finance",original.path("id").asText()).path("fobItemReviews"));
        correction("super_admin",original,"review",body,"stale").andExpect(status().isConflict());
        claimed=claim(saved);body=versions(claimed).put("action","approve").put("reviewResult","channel-exempt");
        body.putArray("items").addObject().put("index",1);
        correction("super_admin",original,"review",body,"invalid-channel").andExpect(status().isUnprocessableEntity());
        body.put("reviewResult","logistics-exempt").put("approveOthers",true);
        correction("super_admin",original,"review",body,"no-implicit-approval").andExpect(status().isUnprocessableEntity());
        String longNote="审核意见".repeat(125);
        body.put("approveOthers",false).put("note",longNote);body.withArray("items").addObject().put("index",2);
        correction("super_admin",original,"review",body,"remaining").andExpect(status().isOk());
        saved=read("employee",original.path("id").asText());assertEquals("logistics-exempt",saved.path("financeReviewStatus").asText());
        assertEquals(longNote,saved.at("/fobItemReviews/1/note").asText());
        assertEquals(raw,originalPayload(original));
        var history=jdbc.sql("select state::text from quotation_review where id=cast(:id as uuid)").param("id",original.path("id").asText()).query(String.class).single();
        assertTrue(history.contains("采购资料已核实"));assertTrue(history.contains("logistics-exempt"));
    }


    @Test void concurrentCorrectionRetriesProduceOneRevisionAndSourceFinanceChangesBlockCommit() throws Exception {
        var row=returned(batchRecord());var body=versions(row);body.putArray("items").addObject().put("index",0).set("snapshot",fresh(row,0));
        jdbc.sql("update finance_setting set payload=cast(:p as jsonb),version=version+1 where setting_key='exchange-rate'").param("p","{\"usdCny\":7}").update();
        correction("employee",row,"submit",body,"rate-changed").andExpect(status().isConflict());
        jdbc.sql("update finance_setting set payload=cast(:p as jsonb),version=version+1 where setting_key='exchange-rate'").param("p","{\"usdCny\":6.7}").update();
        var executor=java.util.concurrent.Executors.newFixedThreadPool(3);String key=UUID.randomUUID().toString();
        try {
            var start=new java.util.concurrent.CountDownLatch(1);var jobs=new ArrayList<java.util.concurrent.Future<Integer>>();
            for(int i=0;i<3;i++)jobs.add(executor.submit(()->{start.await();return correction("employee",row,"submit",body.deepCopy(),key).andReturn().getResponse().getStatus();}));
            start.countDown();for(var job:jobs)assertEquals(200,job.get(30,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(1,read("employee",row.path("id").asText()).path("fobRevision").asInt());
        } finally {executor.shutdownNow();}
    }


    @Test void revisedProcurementPriceRecalculatesSurchargeBoundaryWithoutChangingOtherSkus() throws Exception {
        var row=returned(batchRecord());var item=fresh(row,0);
        jdbc.sql("update fob_purchase_product set payload=jsonb_set(payload,'{parsed,priceTiers,0,unitPriceCny}','8'),version=version+1 where sku='SKU0'").update();
        ((ObjectNode)item.at("/sheet/rows/0")).putArray("prices").add(1.67).add(1.70);
        ((ObjectNode)item.at("/sheet/rows/1")).putArray("prices").add(1.50).add(1.53);
        var body=versions(row);body.putArray("items").addObject().put("index",0).set("snapshot",item);
        correction("employee",row,"submit",body,"price-update").andExpect(status().isOk());
        var saved=read("employee",row.path("id").asText());
        assertEquals("1.50",saved.at("/fob/items/0/current/declaredUsd").asText());
        assertEquals(23,saved.at("/fob/items/0/ranges/1/minQty").asInt());
        assertEquals("23+ pcs",saved.at("/fob/sheet/rows/1/quantityRange").asText());
        assertEquals(row.at("/fob/items/1"),saved.at("/fob/items/1"));assertEquals(row.at("/fob/items/2"),saved.at("/fob/items/2"));
    }

}
