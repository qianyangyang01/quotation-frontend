package com.milano.quotation.logistics;

import tools.jackson.databind.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class SfDiscountImportTest {
    final ObjectMapper mapper=new ObjectMapper();
    final LogisticsSourceParser parser=new LogisticsSourceParser(mapper,new LogisticsWorkbookService(mapper));
    byte[] workbook(String settlement,Object discount,Object price,Object net) throws Exception {
        try(var book=new XSSFWorkbook();var bytes=new ByteArrayOutputStream()) {
            var sheet=book.createSheet("服装专线");
            Object[] headers=settlement==null?new Object[]{"国家名称","Code","运费/kg","折扣","操作费/票","重量段"}:new Object[]{"国家名称","Code","运费/kg","折扣",settlement,"操作费/票","重量段"};
            Object[] values=settlement==null?new Object[]{"法国","FR",price,discount,20,"0.201-0.4KG"}:new Object[]{"法国","FR",price,discount,net,20,"0.201-0.4KG"};
            for(int r=0;r<2;r++){var row=sheet.createRow(r);var valuesAt=r==0?headers:values;for(int c=0;c<valuesAt.length;c++){var cell=row.createCell(c);var v=valuesAt[c];if(v instanceof Number n)cell.setCellValue(n.doubleValue());else cell.setCellValue(String.valueOf(v));}}
            book.write(bytes);return bytes.toByteArray();
        }
    }
    JsonNode channel(byte[] bytes,String provider){var channels=parser.parse(bytes,provider+".xlsx").path("channels"); assertFalse(channels.isEmpty(),provider); return channels.get(0);}
    @Test void oneDecimalDisplayCannotRoundAwayTheOriginalRateEvidence() throws Exception {
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(workbook("折扣后运费",.65,99,64.35)));
            var bytes=new ByteArrayOutputStream()) {
            var row=book.getSheetAt(0).getRow(1);
            var style=book.createCellStyle();style.setDataFormat(book.createDataFormat().getFormat("0.0"));
            for(int col=2;col<=4;col++)row.getCell(col).setCellStyle(style);
            row.getCell(4).setCellFormula("C2*D2");row.getCell(4).setCellValue(64.35);
            book.write(bytes);
            var result=parser.parse(bytes.toByteArray(),"顺丰.xlsx");
            var rate=result.at("/channels/0/rows/0");
            assertEquals("0.65",rate.path("sourceDiscount").asText());
            assertEquals("64.35",rate.path("sourceSettlementRate").asText());
            assertEquals("64.35",rate.at("/rawValues/E2").asText());
            assertTrue(result.at("/sheets/0/sourceCells").valueStream().anyMatch(r->"0.65".equals(r.path("D2").asText())));
            assertFalse(rate.has("sourceRateWarning"));
            assertEquals("99",result.at("/sfRateChecks/0/rows/0/sourceOriginalRate").asText());
        }
    }
    @Test void discrepancyIsAdvisoryEvenWhenChannelWouldBeReused() throws Exception {
        var old=parser.parse(workbook("折后运费","65%",108,64.35),"顺丰.xlsx");
        var current=parser.parse(workbook("折后运费",.65,99,64.35),"顺丰.xlsx");
        var row=old.at("/channels/0/rows/0");
        assertEquals(64.35,row.path("pricePerKg").asDouble());
        assertEquals(20,row.path("registrationFee").asInt());
        assertEquals("70.2",row.path("sourceExpectedRate").asText());
        assertTrue(row.path("sourceRateWarning").asText().contains("64.35"));
        assertEquals(row.path("sourceRateWarning"),old.at("/sfRateChecks/0/rows/0/sourceRateWarning"));
        assertTrue(old.at("/channels/0/quoteReady").asBoolean());
        assertEquals(old.at("/channels/0/contentHash"),current.at("/channels/0/contentHash"));
        assertFalse(current.at("/channels/0/rows/0").has("sourceRateWarning"));
        assertFalse(channel(workbook("折后运费","6.5折",10.01,6.51),"顺丰").at("/rows/0").has("sourceRateWarning"));
        assertFalse(channel(workbook("折后运费","",99,64.35),"顺丰").at("/rows/0").has("sourceRateWarning"));
        var invalid=channel(workbook("折后运费","-",99,64.35),"顺丰").at("/rows/0");
        assertTrue(invalid.has("sourceRateWarning"));
        assertEquals(64.35,invalid.path("pricePerKg").asDouble());
        assertFalse(parser.parse(workbook("折后运费",.65,99,64.35),"通邮.xlsx").has("sfRateChecks"));
    }
    @Test void settlementAliasesOverrideOriginalAndDiscountWithoutDiscountingOperationFee() throws Exception {
        for(var header:new String[]{"折后运费","结算运费","SF折后","折扣后运费"}) {
            var c=channel(workbook(header,1,97,51),"顺丰");var row=c.path("rows").get(0);
            assertEquals(51,row.path("pricePerKg").asDouble());assertEquals(20,row.path("registrationFee").asDouble());
            assertEquals("E2",row.path("sourceSettlementRateCell").asText());assertEquals("97",row.path("sourceOriginalRate").asText());
            assertEquals(35.3,new LogisticsBillingEngine(mapper).calculate(c.path("rows"),mapper.createObjectNode().put("country","FR").put("weightKg",0.3)).path("total").asDouble());
        }
        assertEquals(70.6,channel(workbook("折后运费",0.7,98,70.6),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
    }
    @Test void explicitInvalidSettlementNeverFallsBackToOriginalOrDiscount() throws Exception {
        for(var bad:new Object[]{0,-1,"#VALUE!","待定"}) {
            var c=channel(workbook("折后运费",0.7,100,bad),"顺丰");assertTrue(c.path("errors").asInt()>0);assertFalse(c.path("rows").get(0).path("quoteReady").asBoolean());
        }
    }
    @Test void discountOnlySupportsUnambiguousCoefficientsPercentagesAndChineseNotation() throws Exception {
        for(var discount:new Object[]{0.7,"70%","70％","7折"})assertEquals(70,channel(workbook(null,discount,100,0),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
        assertEquals(100,channel(workbook(null,1,100,0),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
        for(var bad:new Object[]{0,-0.1,7,70,1.1,"七折","#REF!"})assertFalse(channel(workbook(null,bad,100,0),"顺丰").path("rows").get(0).path("quoteReady").asBoolean());
    }
    @Test void emptyCellsFollowConfirmedRowPricingPrecedence()throws Exception {
        assertEquals(100,channel(workbook(null,"",100,0),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
        assertEquals(100,channel(workbook("折后运费","",100,""),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
        assertEquals(70,channel(workbook("折后运费",.7,100,""),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
        assertEquals(33,channel(workbook("折扣后运费","-",82,33),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
    }
    @Test void otherProvidersIgnoreSfSettlementAndDiscountColumns() throws Exception {
        for(var provider:LogisticsSourceParser.PROVIDERS)if(!provider.equals("顺丰")) {
            var input=workbook("折后运费",0.7,97,51);
            if(provider.equals("无忧物流")) {
                assertTrue(parser.parse(input,"无忧物流.xlsx").path("channels").isEmpty(),"Wuyou rejects unrelated sheets instead of generic/SF fallback");
                try(var book=new XSSFWorkbook(new ByteArrayInputStream(new WuyouBrazilSourceTest().fixture()))) {
                    var sheet=book.getSheetAt(0);
                    sheet.getRow(222).getCell(3).setCellValue(97);
                    sheet.getRow(221).createCell(23).setCellValue("折扣");sheet.getRow(222).createCell(23).setCellValue(.7);
                    sheet.getRow(221).createCell(24).setCellValue("折后运费");sheet.getRow(222).createCell(24).setCellValue(51);
                    assertEquals(97,channel(LogisticsSourceParserTest.bytes(book),provider).path("rows").get(0).path("pricePerKg").asDouble());
                }
                continue;
            }
            if(provider.equals("帆之润"))try(var book=new org.apache.poi.hssf.usermodel.HSSFWorkbook(new ByteArrayInputStream(new FanzhirunSourceTest().fixture()))) {
                var sheet=book.getSheetAt(0);
                sheet.getRow(3).getCell(4).setCellValue(97);
                sheet.getRow(1).createCell(8).setCellValue("折扣");sheet.getRow(3).createCell(8).setCellValue(.7);
                sheet.getRow(1).createCell(9).setCellValue("折后运费");sheet.getRow(3).createCell(9).setCellValue(51);
                var result=parser.parse(LogisticsSourceParserTest.bytes(book),"帆之润.xls").path("channels").get(0);
                assertFalse(result.path("quoteReady").asBoolean(),"Fanzhirun unknown discount columns require review");
                assertEquals(97,result.path("rows").get(0).path("pricePerKg").asDouble());continue;
            }
            if(provider.equals("顺友"))try(var book=new XSSFWorkbook()) {
                var sheet=book.createSheet("顺邮宝挂");
                LogisticsSourceParserTest.row(sheet,0,"顺邮宝挂号价目表");
                LogisticsSourceParserTest.row(sheet,2,"代码","中文","单价(元/KG)","处理费(元/件)","限重(KG)","折扣","折后运费");
                LogisticsSourceParserTest.row(sheet,3,"FR","法国",97,20,2,.7,51);
                input=LogisticsSourceParserTest.bytes(book);
                assertFalse(channel(input,provider).path("quoteReady").asBoolean(),"Unknown extra freight columns require review, never SF discount fallback");
            }
            if(provider.equals("快驴"))try(var book=new XSSFWorkbook(new ByteArrayInputStream(new KuailvSourceTest().fixture(false)))) {
                var sheet=book.getSheetAt(0);
                sheet.getRow(2).getCell(2).setCellValue(97);
                sheet.getRow(1).createCell(6).setCellValue("折扣");sheet.getRow(2).createCell(6).setCellValue(.7);
                sheet.getRow(1).createCell(7).setCellValue("折后运费");sheet.getRow(2).createCell(7).setCellValue(51);
                input=LogisticsSourceParserTest.bytes(book);
                assertFalse(channel(input,provider).path("quoteReady").asBoolean(),"Unknown extra freight columns require review, never SF discount fallback");
            }
            // Shandianhou only accepts approved US channels; keep the same pricing assertion.
            if(provider.equals("闪电猴"))try(var book=new XSSFWorkbook(new ByteArrayInputStream(input));var bytes=new ByteArrayOutputStream()) {
                var sheet=book.getSheetAt(0);
                sheet.getRow(1).getCell(0).setCellValue("美国");sheet.getRow(1).getCell(1).setCellValue("US");
                sheet.getRow(0).createCell(7).setCellValue("渠道名称");sheet.getRow(1).createCell(7).setCellValue("美猴专线普货");
                book.write(bytes);input=bytes.toByteArray();
            }
            if(provider.equals("急速国际"))try(var book=new XSSFWorkbook(new ByteArrayInputStream(input));var bytes=new ByteArrayOutputStream()) {
                var sheet=book.getSheetAt(0);
                sheet.getRow(1).getCell(0).setCellValue("美国");sheet.getRow(1).getCell(1).setCellValue("US");
                sheet.getRow(0).createCell(7).setCellValue("渠道代码");sheet.getRow(1).createCell(7).setCellValue(JisuSourceRules.CODE);
                sheet.getRow(1).getCell(6).setCellValue("0.05<W≤0.4");
                book.write(bytes);input=bytes.toByteArray();
            }
            assertEquals(97,channel(input,provider).path("rows").get(0).path("pricePerKg").asDouble(),provider);
        }
    }
    @Test void handlesCachedFormulasPercentFormatsMergedDiscountsAndMissingBaseColumn() throws Exception {
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(workbook(null,0.7,100,0)));var bytes=new ByteArrayOutputStream()) {
            var sheet=book.getSheetAt(0);var style=book.createCellStyle();style.setDataFormat(book.createDataFormat().getFormat("0%"));
            sheet.getRow(1).getCell(3).setCellStyle(style);
            sheet.getRow(1).getCell(3).setCellFormula("7/10");book.getCreationHelper().createFormulaEvaluator().evaluateAll();
            book.write(bytes);assertEquals(70,channel(bytes.toByteArray(),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
            sheet.getRow(1).getCell(3).setCellFormula("1/0");book.getCreationHelper().createFormulaEvaluator().evaluateAll();bytes.reset();book.write(bytes);
            assertFalse(channel(bytes.toByteArray(),"顺丰").path("quoteReady").asBoolean());
        }
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(workbook("折后运费",0.7,100,70)));var bytes=new ByteArrayOutputStream()) {
            var sheet=book.getSheetAt(0);sheet.getRow(0).getCell(2).setCellValue("原价参考");
            sheet.getRow(1).getCell(4).setCellFormula("100*0.7");book.getCreationHelper().createFormulaEvaluator().evaluateAll();book.write(bytes);
            assertEquals(70,channel(bytes.toByteArray(),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
            sheet.getRow(0).getCell(3).setCellValue("结算运费");bytes.reset();book.write(bytes);
            assertFalse(channel(bytes.toByteArray(),"顺丰").path("quoteReady").asBoolean());
        }
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(workbook(null,0.7,100,0)));var bytes=new ByteArrayOutputStream()) {
            var sheet=book.getSheetAt(0);var second=sheet.createRow(2);
            second.createCell(0).setCellValue("法国");second.createCell(1).setCellValue("FR");second.createCell(2).setCellValue(120);second.createCell(4).setCellValue(20);second.createCell(5).setCellValue("0.401-1KG");
            sheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(1,2,3,3));book.write(bytes);
            assertEquals(84,channel(bytes.toByteArray(),"顺丰").path("rows").get(1).path("pricePerKg").asDouble());
            sheet.getRow(0).getCell(3).setCellValue("备注");bytes.reset();book.write(bytes);
            assertEquals(100,channel(bytes.toByteArray(),"顺丰").path("rows").get(0).path("pricePerKg").asDouble());
        }
    }
    @Test @EnabledIfSystemProperty(named="sf.workbook",matches=".+")
    void realWorkbookEveryParsedSettlementMatchesItsSource() throws Exception {
        var parsed=parser.parse(Files.readAllBytes(Path.of(System.getProperty("sf.workbook"))),"顺丰.xlsx");int rows=0,changed=0;
        var expected=new java.util.HashMap<String,Double>();var priceSheets=new java.util.HashSet<String>();
        for(var c:parsed.path("channels"))for(var row:c.path("rows"))priceSheets.add(row.path("sourceSheet").asText());
        try(var pkg=org.apache.poi.openxml4j.opc.OPCPackage.open(System.getProperty("sf.workbook"),org.apache.poi.openxml4j.opc.PackageAccess.READ)) {
            var reader=new org.apache.poi.xssf.eventusermodel.XSSFReader(pkg);var strings=reader.getSharedStringsTable();
            var sheets=(org.apache.poi.xssf.eventusermodel.XSSFReader.SheetIterator)reader.getSheetsData();
            while(sheets.hasNext())try(var stream=sheets.next()) {
                if(!priceSheets.contains(sheets.getSheetName()))continue;
                var factory=javax.xml.parsers.DocumentBuilderFactory.newInstance();factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
                var cells=factory.newDocumentBuilder().parse(stream).getElementsByTagName("c");
                for(int i=0;i<cells.getLength();i++) {
                    var cell=(org.w3c.dom.Element)cells.item(i);var values=cell.getElementsByTagName("v");
                    if(values.getLength()>0||cell.getElementsByTagName("t").getLength()>0)try {var raw=values.getLength()>0?values.item(0).getTextContent():cell.getElementsByTagName("t").item(0).getTextContent();if(cell.getAttribute("t").equals("s"))raw=strings.getItemAt(Integer.parseInt(raw)).getString();expected.put(sheets.getSheetName()+"!"+cell.getAttribute("r"),Double.parseDouble(raw));}catch(NumberFormatException ignored){}
                }
            }
        }
        for(var c:parsed.path("channels"))for(var row:c.path("rows")) {
            if(!row.path("sourcePricingBasis").asText().equals("settlement"))continue;
            rows++;
            if(row.path("pricePerKg").asDouble()>0) {
                var value=expected.get(row.path("sourceSheet").asText()+"!"+row.path("sourceSettlementRateCell").asText());
                assertNotNull(value,row.path("sourceSheet")+":"+row.path("sourceSettlementRateCell"));assertEquals(value,row.path("pricePerKg").asDouble(),row.path("sourceSheet")+":"+row.path("sourceRow"));
                var original=expected.get(row.path("sourceSheet").asText()+"!"+row.path("sourceOriginalRateCell").asText());
                if(original!=null&&Double.compare(original,value)!=0)changed++;
            } else assertFalse(row.path("quoteReady").asBoolean());
        }
        assertTrue(rows>0);Files.createDirectories(Path.of("target/sf-discount"));
        Files.writeString(Path.of("target/sf-discount/real-workbook.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(parsed));
        System.out.println("SF_DISCOUNT_REAL_ROWS="+rows+" CHANGED="+changed);
    }
}
