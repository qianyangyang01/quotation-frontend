package com.milano.quotation.logistics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.jupiter.api.Assertions.*;

class Postal9610SourceTest {
    final ObjectMapper mapper=new ObjectMapper();
    final LogisticsSourceParser parser=new LogisticsSourceParser(mapper,new LogisticsWorkbookService(mapper));
    static final String NAME="安徽邮政专线VIP报价2026.11.24(2).xlsx";

    private static Cell cell(Sheet sheet,String address) {
        var ref=new CellReference(address);
        var row=sheet.getRow(ref.getRow());
        if(row==null)row=sheet.createRow(ref.getRow());
        var cell=row.getCell(ref.getCol());
        return cell==null?row.createCell(ref.getCol()):cell;
    }

    private XSSFWorkbook workbook() {
        var book=new XSSFWorkbook();
        cell(book.createSheet("皖美专线标准"),"A1").setCellValue(999);
        var sheet=book.createSheet("9610直发");
        Postal9610Layout.REQUIRED.forEach((address,value)->cell(sheet,address).setCellValue(value));
        for(int r=3;r<=6;r++) {
            cell(sheet,"D"+r).setCellValue(r<=4?22:r==5?20:13);
            cell(sheet,"E"+r).setCellValue(r<=4?100:99);
        }
        cell(book.createSheet("皖美专线服装"),"A1").setCellValue(777);
        return book;
    }

    private void check(ObjectNode result) {
        assertEquals(1,result.path("channels").size());
        assertEquals(2,result.path("sheets").valueStream().filter(s->s.path("status").asText().equals("filtered")).count());
        var channel=result.path("channels").get(0);
        assertEquals(0,channel.path("errors").asInt(),channel.path("issues").toString());
        assertEquals("邮政",channel.path("providerName").asText());
        assertEquals("9610直发",channel.path("channelName").asText());
        assertEquals("普货",channel.path("logisticsAttribute").asText());
        assertTrue(channel.path("quoteReady").asBoolean());
        var rows=channel.path("rows");
        assertEquals(4,rows.size());
        int i=0;
        for(var row:rows) {
            assertEquals("US",row.path("countryCode").asText());
            assertEquals("PK0036",row.path("sourceProductCode").asText());
            assertEquals("E"+(3+i),row.path("sourcePriceCell").asText());
            assertEquals("D"+(3+i),row.path("sourceFeeCell").asText());
            assertEquals(i<2?22:i==2?20:13,row.path("registrationFee").asDouble());
            assertEquals(i<2?100:99,row.path("pricePerKg").asDouble());
            assertEquals(.05,row.path("minChargeWeightKg").asDouble());
            assertEquals(0,row.path("volumeDivisor").asInt());
            assertEquals(8000,row.path("sourceVolumeDivisor").asInt());
            assertFalse(row.path("volumetric").asBoolean());
            assertEquals("普货",row.path("allowedMarks").asText());
            assertTrue(row.path("reviewWarning").asText().contains("尺寸加费"));
            assertTrue(row.path("quoteReady").asBoolean());
            i++;
        }
        // The generic evaluator accepts a weight only. Verify the base tariff on known billable weights.
        var engine=new LogisticsBillingEngine(mapper);
        for(int g:new int[]{50,51,99,100,101,199,200,201,699,700,701,999,1000,4999,5000}) {
            var w=BigDecimal.valueOf(g,3);
            var expected=w.multiply(BigDecimal.valueOf(g<=200?100:99)).add(BigDecimal.valueOf(g<=200?22:g<=700?20:13));
            var input=mapper.createObjectNode().put("country","US").put("weightKg",w);
            assertEquals(0,expected.setScale(2,RoundingMode.HALF_UP).compareTo(engine.calculate(rows,input).path("total").decimalValue()));
        }
        assertThrows(RuntimeException.class,()->engine.calculate(rows,mapper.createObjectNode().put("country","US").put("weightKg",5.0001)));
        assertThrows(RuntimeException.class,()->engine.calculate(rows,mapper.createObjectNode().put("country","CA").put("weightKg",1)));
    }

    @Test void matchesRegisteredGeneralCargoOnlyAndReadsRevisedAmounts()throws Exception {
        try(var book=workbook()) {
            var bytes=LogisticsSourceParserTest.bytes(book);
            check(parser.parse(bytes,NAME));
            var config=(ObjectNode)mapper.readTree(Files.readString(Path.of("../scripts/logistics/postal-9610-company-channel.json")));
            CompanyChannelService.validate(config.path("entries"));
            config.put("enabled",true);
            check(parser.parse(bytes,NAME,new CompanyChannelScope(config)));
            ((ObjectNode)config.path("entries").get(0)).put("logisticsAttribute","带电");
            assertTrue(parser.parse(bytes,NAME,new CompanyChannelScope(config)).path("channels").get(0).path("rows").isEmpty());
            config.withArray("entries").removeAll();
            assertTrue(parser.parse(bytes,NAME,new CompanyChannelScope(config)).path("channels").isEmpty());
            cell(book.getSheetAt(1),"E5").setCellValue(93.75);
            var refreshed=parser.parse(LogisticsSourceParserTest.bytes(book),NAME);
            assertEquals(93.75,refreshed.path("channels").get(0).path("rows").get(2).path("pricePerKg").asDouble());
        }
    }

    @Test void rejectsUnverifiedLayoutsAndInvalidAmounts()throws Exception {
        for(String address:List.of("A1","E2","A4","B11","B17","B21","F2","A7","D3","E6"))try(var book=workbook()) {
            cell(book.getSheetAt(1),address).setCellValue("未适配");
            assertBlocked(book);
        }
        try(var book=workbook()) {
            var amount=cell(book.getSheetAt(1),"D4");
            amount.setBlank();assertBlocked(book);
            amount.setCellValue(-1);assertBlocked(book);
            amount.setCellFormula("11+11");book.getCreationHelper().createFormulaEvaluator().evaluateFormulaCell(amount);
            assertBlocked(book);
        }
    }

    private void assertBlocked(XSSFWorkbook book)throws Exception {
        JsonNode channel=parser.parse(LogisticsSourceParserTest.bytes(book),NAME).path("channels").get(0);
        assertTrue(channel.path("errors").asInt()>0,channel.path("issues").toString());
        assertFalse(channel.path("quoteReady").asBoolean());
    }

    @Test @EnabledIfSystemProperty(named="postal.source",matches=".+")
    void actualWorkbook()throws Exception {
        byte[] bytes=Files.readAllBytes(Path.of(System.getProperty("postal.source")));
        var parsed=parser.parse(bytes,NAME);
        check(parsed);
        assertEquals(parsed,parser.parse(bytes,NAME));
        var path=Path.of("target/postal-9610/parsed.json");
        Files.createDirectories(path.getParent());
        Files.writeString(path,parsed.toPrettyString());
    }
}
