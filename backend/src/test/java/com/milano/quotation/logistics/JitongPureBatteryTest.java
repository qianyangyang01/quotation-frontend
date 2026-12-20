package com.milano.quotation.logistics;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import java.nio.file.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class JitongPureBatteryTest {
    final ObjectMapper mapper=new ObjectMapper();
    final LogisticsSourceParser parser=new LogisticsSourceParser(mapper,new LogisticsWorkbookService(mapper));
    CompanyChannelScope directory() throws Exception {
        var config=(ObjectNode)mapper.readTree(Files.readString(Path.of("../scripts/logistics/jitong-pure-battery-company-channel.json")));
        CompanyChannelService.validate(config.path("entries"));return new CompanyChannelScope(config.put("enabled",true).put("revision",23));
    }
    byte[] fixture(double rate,String code) throws Exception {
        try(var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook()) {
            var s=book.createSheet("九月更新");LogisticsSourceParserTest.row(s,1,JitongPureBatteryRules.NAME);
            LogisticsSourceParserTest.row(s,4,"产品代码","服务国家","重量区间","运费(CNY/KG)","挂号费(CNY/ITEM)","参考时效");
            LogisticsSourceParserTest.row(s,5,code,"美国","0.05<W≤0.1",rate,28,"10-16工作日");
            LogisticsSourceParserTest.row(s,6,code,"日本","重量KG","首0.5KG","续0.5KG","5-7工作日");
            LogisticsSourceParserTest.row(s,7,code,"日本","0.1-30kg",55,18,"5-7工作日");
            LogisticsSourceParserTest.row(s,8,code,"以色列","0.1<W≤2",90,68,"15-20工作日");
            LogisticsSourceParserTest.row(s,9,code,"加拿大","0.05≤W≤0.15",82,28,"8-15工作日");
            LogisticsSourceParserTest.row(s,11,"包裹50G起收，不足50G按照50G计费。");
            return LogisticsSourceParserTest.bytes(book);
        }
    }
    @Test void retainsFollowingCountriesAfterFirstNextBlockAndUpdatesPriceWithoutChangingIdentity() throws Exception {
        var old=parser.parse(fixture(95,"JT-HQ-MDCD"),"极通环球旧价.xlsx",directory()).path("channels").get(0);
        var next=parser.parse(fixture(96,"JT-HQ-MDCD"),"极通环球更新.xlsx",directory()).path("channels").get(0);
        assertTrue(old.path("quoteReady").asBoolean(),old.toPrettyString());assertTrue(next.path("quoteReady").asBoolean(),next.toPrettyString());
        assertEquals(3,next.path("rows").size());assertEquals(old.path("companyChannelId"),next.path("companyChannelId"));assertNotEquals(old.path("contentHash"),next.path("contentHash"));
        var result=new LogisticsBillingEngine(mapper).calculate(next.path("rows"),mapper.createObjectNode().put("country","IL").put("weightKg",.01));
        assertEquals(.1,result.path("chargeWeightKg").asDouble());assertEquals(77,result.path("total").asDouble());
        var bad=parser.parse(fixture(95,"JT-HQ-CD"),"极通环球.xlsx",directory()).path("channels").get(0);
        assertTrue(bad.path("errors").asInt()>0);assertFalse(bad.path("quoteReady").asBoolean());
    }
    @Test void missingOperatorRequiresAdjacentMatchingBandsAndPreservesOriginalEvidence() throws Exception {
        for (String middle : List.of("4W≤5","4.0 W <= 5","4W≤6","3W≤5","4W≤4","4W≤5kg?","4W≤5 other","W5")) {
            boolean valid = middle.equals("4W≤5") || middle.equals("4.0 W <= 5");
            checkBatteryBand(middle, "哥伦比亚", valid);
        }
        checkBatteryBand("4W≤5","以色列",false);
        assertThrows(IllegalArgumentException.class, () -> LogisticsSourceParser.parseRange("4W≤5"));
    }
    private void checkBatteryBand(String middle,String lastCountry,boolean valid) throws Exception {
        String code=JitongPureBatteryRules.CODE;
        try(var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(fixture(95,code)))) {
            var sheet=book.getSheetAt(0);
            LogisticsSourceParserTest.row(sheet,12,code,"哥伦比亚","3<W≤4",103,30,"15-20工作日");
            LogisticsSourceParserTest.row(sheet,13,code,"哥伦比亚",middle,103,32,"15-20工作日");
            LogisticsSourceParserTest.row(sheet,14,code,lastCountry,"5<W≤10",103,35,"15-20工作日");
            var c=parser.parse(LogisticsSourceParserTest.bytes(book),"极通环球.xlsx",directory()).path("channels").get(0);
            assertEquals(valid,c.path("errors").asInt()==0,c.path("issues").toString());
            if(!valid)return;
            var row=c.path("rows").valueStream().filter(x->x.path("sourceRow").asInt()==14).findFirst().orElseThrow();
            assertEquals(middle,row.path("sourceWeightRange").asText());
            assertEquals(middle,row.path("rawValues").path("C14").asText());
            assertEquals("C14",row.path("sourceWeightCell").asText());
            assertTrue(row.path("normalizationNote").asText().contains("<W≤5"));
            assertEquals(4,row.path("weightFromKg").asDouble());
            assertFalse(row.path("weightFromInclusive").asBoolean());
            assertEquals(5,row.path("weightToKg").asDouble());
            assertTrue(row.path("weightToInclusive").asBoolean());
            assertEquals(103,row.path("pricePerKg").asDouble());
            assertEquals(32,row.path("registrationFee").asDouble());
        }
    }
    @Test @EnabledIfSystemProperty(named="weight.samples",matches=".+")
    void verifyDecemberWeightSamples() throws Exception {
        Path dir=Path.of(System.getProperty("weight.samples"));
        for (String key : List.of("jt","hh")) {
            var cfg=(ObjectNode)mapper.readTree(Files.readAllBytes(dir.resolve(key+".json")));
            var result=parser.parseForReview(Files.readAllBytes(dir.resolve(key+".xlsx")),
                    key.equals("jt")?"极通环球.xlsx":"花海.xlsx",new CompanyChannelScope(cfg));
            Files.writeString(dir.resolve(key+"-parsed.json"),result.toString());
            assertEquals(1,result.path("channels").size());
            var c=result.path("channels").get(0);
            assertTrue(c.path("pricingReady").asBoolean(),c.path("blockingReasons")+" "+c.path("issues").toString().substring(0,Math.min(400,c.path("issues").toString().length())));
            assertEquals(0,c.path("errors").asInt());
            var rows=c.path("rows");
            assertEquals(key.equals("jt")?106:121,rows.size());
            if (key.equals("jt")) {
                for (double[] sample : new double[][]{{4,442},{4.001,444.10},{5,547},{5.001,547.10}}) {
                    var calc=new LogisticsBillingEngine(mapper).calculate(rows,mapper.createObjectNode().put("country","CO").put("weightKg",sample[0]));
                    assertEquals(sample[1],calc.path("total").asDouble(),.0051,calc.toString());
                }
            } else {
                var affected=rows.valueStream().filter(r->r.path("sourceRow").asInt()>=152 && r.path("sourceRow").asInt()<=162).toList();
                assertEquals(11,affected.size());
                for (var row:affected) {
                    assertEquals(.05,row.path("minChargeWeightKg").asDouble());
                    var calc=new LogisticsBillingEngine(mapper).calculate(rows,mapper.createObjectNode().put("country",row.path("countryCode").asText()).put("weightKg",.01));
                    assertEquals(.05,calc.path("chargeWeightKg").asDouble(),calc.toString());
                }
            }
        }
    }
    @Test void blocksMissingMinimumEvidence() throws Exception {
        try(var book=new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(fixture(95,"JT-HQ-MDCD")))) {
            book.getSheetAt(0).removeRow(book.getSheetAt(0).getRow(11));
            var c=parser.parse(LogisticsSourceParserTest.bytes(book),"极通环球.xlsx",directory()).path("channels").get(0);
            assertTrue(c.path("errors").asInt()>0);assertFalse(c.path("quoteReady").asBoolean());
        }
    }
    @Test @EnabledIfSystemProperty(named="jitong.source",matches=".+")
    void reconcilesRealSource() throws Exception {
        var path=Path.of(System.getProperty("jitong.source"));var result=parser.parse(Files.readAllBytes(path),path.getFileName().toString(),directory());
        Files.createDirectories(Path.of("target/jitong-battery"));Files.writeString(Path.of("target/jitong-battery/parsed.json"),result.toPrettyString());
        assertEquals(1,result.path("channels").size());var c=result.path("channels").get(0);
        assertEquals(99,c.path("rows").size(),c.path("issues").toString());
        assertEquals(0,c.path("errors").asInt(),c.path("issues").toString());assertTrue(c.path("quoteReady").asBoolean(),c.path("blockingReasons").toString());
        assertEquals(33,c.path("rows").valueStream().map(r->r.path("countryCode").asText()).distinct().count());
        assertEquals(198,result.path("priceCellsParsed").asInt());
        assertFalse(c.path("rows").valueStream().anyMatch(r->r.path("countryCode").asText().equals("JP")));
        var cases=mapper.createArrayNode();var firsts=new HashSet<String>();
        try(var reader=new LogisticsSheetReader(Files.readAllBytes(path),path.getFileName().toString(),name->!name.equals("极通环球专线-定制纯电"))) {
            while(reader.hasNext()) {
                var sheet=reader.next();if(!sheet.getSheetName().equals("极通环球专线-定制纯电"))continue;
                var format=new org.apache.poi.ss.usermodel.DataFormatter(Locale.ROOT);
                for(var row:c.path("rows")) {
                    var original=sheet.getRow(row.path("sourceRow").asInt()-1);int col=row.path("countryCode").asText().equals("AU")?new org.apache.poi.ss.util.CellReference(row.path("sourceZoneCell").asText()).getCol():5;
                    var rate=new BigDecimal(format.formatCellValue(original.getCell(col)));var fee=new BigDecimal(format.formatCellValue(original.getCell(col+1)));
                    assertEquals(rate.doubleValue(),row.path("pricePerKg").asDouble());assertEquals(fee.doubleValue(),row.path("registrationFee").asDouble());assertEquals("JT-HQ-MDCD",row.path("sourceProductCode").asText());
                    var text=java.text.Normalizer.normalize(format.formatCellValue(original.getCell(4)),java.text.Normalizer.Form.NFKC).split("\\(")[0];
                    var matcher=java.util.regex.Pattern.compile("[0-9]+(?:\\.[0-9]+)?").matcher(text);assertTrue(matcher.find());var lo=new BigDecimal(matcher.group());assertTrue(matcher.find());var hi=new BigDecimal(matcher.group());
                    assertEquals(lo.doubleValue(),row.path("weightFromKg").asDouble());assertEquals(hi.doubleValue(),row.path("weightToKg").asDouble());
                    var minimum=new BigDecimal(row.path("countryCode").asText().equals("IL")?"0.1":"0.05");assertEquals(minimum.doubleValue(),row.path("minChargeWeightKg").asDouble());
                    var weights=new ArrayList<BigDecimal>(List.of(hi,lo.add(hi).divide(BigDecimal.valueOf(2))));
                    if(firsts.add(row.path("countryCode").asText()+"|"+row.path("zoneName").asText()))weights.addAll(List.of(new BigDecimal("0.001"),minimum.subtract(new BigDecimal("0.000001")),minimum,minimum.add(new BigDecimal("0.000001"))));
                    for(var weight:weights) {
                        var input=mapper.createObjectNode().put("country",row.path("countryCode").asText()).put("zoneName",row.path("zoneName").asText()).put("weightKg",weight);
                        var computed=new LogisticsBillingEngine(mapper).calculate(c.path("rows"),input);var charged=weight.max(minimum);
                        assertEquals(charged.doubleValue(),computed.path("chargeWeightKg").asDouble());assertEquals(charged.multiply(rate).add(fee).setScale(2,RoundingMode.HALF_UP).doubleValue(),computed.path("total").asDouble());
                        cases.addObject().put("country",row.path("countryCode").asText()).put("zoneName",row.path("zoneName").asText()).put("weightKg",weight).set("expected",computed);
                    }
                }
            }
        }
        assertEquals(342,cases.size());var evidence=mapper.createObjectNode();evidence.set("channel",c);evidence.set("cases",cases);Files.writeString(Path.of("target/jitong-battery/billing-cases.json"),evidence.toPrettyString());
    }
}
