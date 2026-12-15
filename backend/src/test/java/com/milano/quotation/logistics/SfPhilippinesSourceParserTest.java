package com.milano.quotation.logistics;

import com.milano.quotation.common.AppException;
import org.apache.poi.ss.usermodel.FormulaError;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Consumer;

import static com.milano.quotation.logistics.LogisticsSourceParserTest.bytes;
import static com.milano.quotation.logistics.LogisticsSourceParserTest.row;
import static org.junit.jupiter.api.Assertions.*;

class SfPhilippinesSourceParserTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final LogisticsSourceParser parser=new LogisticsSourceParser(mapper,new LogisticsWorkbookService(mapper));
    private static final String LIMIT="<=30KG(首重0.1KG,续重0.1KG)";
    private static final List<String> ZIPS=List.of("1006","2818","5610","8604");

    byte[] workbook(boolean discountedNext, Consumer<XSSFWorkbook> edit) throws Exception {
        try(var book=new XSSFWorkbook()) {
            var sheet=book.createSheet(SfPhilippinesTariff.CHANNEL);
            var postal=book.createSheet(SfPhilippinesTariff.COVERAGE);
            row(postal,0,"","","","送货上门","ZIP CODE","price zone");
            row(sheet,112,"","序号","Country","国家名称","Code","参考时效","首重0.1kg","折扣","折扣后运费","续重0.1kg");
            int limit=discountedNext?12:10;
            var header=sheet.getRow(112);
            if(discountedNext) {
                header.createCell(10).setCellValue("折扣");
                header.createCell(11).setCellValue("折扣后运费");
            }
            header.createCell(limit).setCellValue("计费重量限制（kg）");
            header.createCell(limit+1).setCellValue("偏远附加费/票");
            row(sheet,115,"",39,"Singapore","新加坡","SG","3-5",23,.92,21.16,2);
            var style=book.createCellStyle();
            style.setDataFormat(book.createDataFormat().getFormat("0.0"));
            double[] first={15,15,17,19}, next={5,5.5,7.5,8};
            double[] firstNet={13.8,13.8,15.64,17.48}, nextNet={4.6,5.06,6.9,7.36};
            for(int i=0;i<4;i++) {
                String zone="PH-"+(i+1);
                row(postal,i+1,"","","","yes",ZIPS.get(i),zone);
                int n=120+i;
                row(sheet,n-1,"","","","",zone,"",first[i],.92,firstNet[i],next[i]);
                var price=sheet.getRow(n-1);
                price.getCell(8).setCellFormula("H"+n+"*G"+n);
                price.getCell(8).setCellValue(firstNet[i]);
                if(discountedNext) {
                    price.createCell(10).setCellValue(.92);
                    price.createCell(11).setCellFormula("K"+n+"*J"+n);
                    price.getCell(11).setCellValue(nextNet[i]);
                }
                for(int c=6;c<limit;c++)price.getCell(c).setCellStyle(style);
            }
            var firstRow=sheet.getRow(119);
            firstRow.getCell(3).setCellValue("菲律宾");
            firstRow.getCell(5).setCellValue("6-10");
            firstRow.createCell(limit).setCellValue(LIMIT);
            firstRow.createCell(limit+1).setCellValue("偏远附加费取消，根据菲律宾邮编分区派送");
            for(int col:List.of(3,5,limit,limit+1))sheet.addMergedRegion(new CellRangeAddress(119,122,col,col));
            edit.accept(book);
            return bytes(book);
        }
    }

    @Test void oldAndNewLayoutsRetainPostalZonesAndUsePh4RatesAtFullPrecision() throws Exception {
        for(boolean discounted:List.of(false,true)) {
            var result=parser.parse(workbook(discounted,b->{}),"顺丰国际电商产品价格表.xlsx");
            assertEquals(1,result.path("channels").size());
            var channel=result.path("channels").get(0);
            assertEquals(0,channel.path("errors").asInt());
            var prices=channel.path("rows");
            assertEquals(4,prices.size(),"other first/next destinations must stay excluded");
            for(int i=0;i<4;i++) {
                JsonNode price=prices.get(i);
                assertTrue(SfPhilippinesTariff.valid(price));
                assertEquals("PH-"+(i+1),price.path("zoneName").asText());
                assertEquals(ZIPS.get(i),price.path("zonePostalCode").asText());
                assertEquals("PH-4",price.path("priceSourceZone").asText());
                assertEquals(123,price.path("priceSourceRow").asInt());
                assertEquals(LIMIT,price.path("sourceWeightRange").asText());
                assertTrue(price.path("notes").asText().contains("偏远附加费取消"));
                assertEquals(17.48,price.path("firstWeightPrice").asDouble());
                assertEquals(discounted?7.36:8,price.path("nextWeightPrice").asDouble());
                var input=mapper.createObjectNode().put("country","PH").put("postalCode",ZIPS.get(i))
                        .put("weightKg",new BigDecimal("0.100001"));
                var quote=new LogisticsBillingEngine(mapper).calculate(prices,input);
                assertEquals(discounted?24.84:25.48,quote.path("total").asDouble());
            }
        }
    }

    private void rejects(Consumer<XSSFWorkbook> edit,String reason) throws Exception {
        var input=workbook(true,edit);
        var error=assertThrows(AppException.class,()->parser.parse(input,"顺丰.xlsx"));
        assertTrue(error.getMessage().contains(reason),error.getMessage());
    }

    static void shifted(XSSFWorkbook book) {
        var sheet=book.getSheetAt(0);
        // Reorder both price groups and identifying columns, leaving a gap and an explanation.
        row(sheet,112,"分区代码","说明","限重(kg)","续重100g","","折扣率","折后金额",
                "国家/地区","偏远附加费(元/票)","参考时效（工作日）","首重(0.1kg)","折扣","折扣后金额");
        while(sheet.getNumMergedRegions()>0)sheet.removeMergedRegion(0);
        row(sheet,115,"SG","新加坡",LIMIT,2,"",.92,1.84,"新加坡","105","3-5",23,.92,21.16);
        for(int i=0;i<4;i++) {
            var price=sheet.getRow(119+i);
            row(sheet,119+i,"PH-"+(i+1),"按邮编分区",LIMIT,price.getCell(9).getNumericCellValue(),"",
                    .92,price.getCell(11).getNumericCellValue(),"菲律宾","偏远附加费取消","6-10",
                    price.getCell(6).getNumericCellValue(),.92,price.getCell(8).getNumericCellValue());
        }
    }

    @Test void movedGroupsBlankColumnAndNamedFieldsStillSelectOnlyPhilippines() throws Exception {
        var parsed=parser.parse(workbook(true,SfPhilippinesSourceParserTest::shifted),"顺丰.xlsx");
        var prices=parsed.path("channels").get(0).path("rows");
        assertEquals(4,prices.size());
        for(int i=0;i<4;i++) {
            var price=prices.get(i);
            assertEquals("PH-"+(i+1),price.path("zoneName").asText());
            assertEquals(ZIPS.get(i),price.path("zonePostalCode").asText());
            assertEquals(6,price.path("etaMinDays").asInt());
            assertEquals(10,price.path("etaMaxDays").asInt());
            assertEquals(17.48,price.path("firstWeightPrice").asDouble());
            assertEquals(7.36,price.path("nextWeightPrice").asDouble());
            assertEquals("PH-4",price.path("priceSourceZone").asText());
        }
    }

    @Test void independent100gSectionCanFollowOrdinaryRatesWithoutGenericHeaderAliases() throws Exception {
        var parsed=parser.parse(workbook(true,b->{
            shifted(b);
            var sheet=b.getSheetAt(0);
            row(sheet,0,"国家名称","Code","运费/kg","结算运费","专递操作费/票","计费重量限制（kg）","备注");
            row(sheet,1,"新西兰","NZ",77,70.84,30.5,"1.001-5KG","PH-1");
            var header=sheet.getRow(112);
            header.getCell(2).setCellValue("重量上限(KG)");
            header.getCell(7).setCellValue("中文名称");
            header.getCell(10).setCellValue("首重100g");
        }),"顺丰.xlsx");
        var prices=parsed.path("channels").get(0).path("rows");
        assertEquals(5,prices.size());
        assertEquals("NZ",prices.get(0).path("countryCode").asText());
        assertEquals(70.84,prices.get(0).path("pricePerKg").asDouble());
        assertEquals(4,prices.valueStream().filter(SfPhilippinesTariff::applies).count());
        assertEquals(7.36,prices.get(4).path("nextWeightPrice").asDouble());
    }

    @Test void expresslyNamedNetPricesCanBeOutsideTheirRateGroups() throws Exception {
        var parsed=parser.parse(workbook(true,b->{
            var sheet=b.getSheetAt(0);
            sheet.getRow(112).getCell(8).setCellValue("续重折扣后运费");
            sheet.getRow(112).getCell(11).setCellValue("首重折后运费");
            for(int r=119;r<=122;r++) {
                var price=sheet.getRow(r);
                double first=price.getCell(8).getNumericCellValue(), next=price.getCell(11).getNumericCellValue();
                price.createCell(8).setCellValue(next);
                price.createCell(11).setCellValue(first);
            }
        }),"顺丰.xlsx");
        var price=parsed.path("channels").get(0).path("rows").get(0);
        assertEquals(17.48,price.path("firstWeightPrice").asDouble());
        assertEquals(7.36,price.path("nextWeightPrice").asDouble());
    }

    @Test void uncertainDiscountOwnershipAndHiddenPriceColumnsBlockFallback() throws Exception {
        rejects(b->b.getSheetAt(0).getRow(112).getCell(11).setCellValue("首重折后运费"),"归属冲突");
        rejects(b->b.getSheetAt(0).getRow(112).getCell(10).setCellValue("首重折扣"),"归属冲突");
        rejects(b->b.getSheetAt(0).getRow(112).getCell(9).setCellValue("续重0.2kg"),"表头");
        rejects(b->b.getSheetAt(0).getRow(112).getCell(6).setCellValue("首重0.5kg"),"表头");
        rejects(b->b.getSheetAt(0).getRow(119).getCell(7).setCellValue(.8),"首重原价、折扣和折后运费不一致");
        rejects(b->b.getSheetAt(0).getRow(119).getCell(4).setCellValue("PH-5"),"分区无效");
        rejects(b->{
            var sheet=b.getSheetAt(0);
            for(int r:List.of(112,119,120,121,122))sheet.getRow(r).getCell(11).setBlank();
        },"不成对");
        rejects(b->{
            var header=b.getSheetAt(0).getRow(112);
            header.getCell(10).setBlank();
            header.getCell(11).setBlank();
        },"K113");
        var input=workbook(true,b->b.getSheetAt(0).getRow(112).getCell(11).setCellValue("未知价格标记"));
        var error=assertThrows(AppException.class,()->parser.parse(input,"顺丰.xlsx"));
        assertTrue(error.getMessage().startsWith("顺丰菲律宾"));
        assertTrue(error.getMessage().contains("L113"));
        assertTrue(error.getMessage().contains("请核对"));
        assertFalse(error.getMessage().contains("未知价格标记"));
    }

    @Test void missingInvalidOrStaleNetPricesNeverFallBackToListPrice() throws Exception {
        for(int c:List.of(8,9,10,11))rejects(b->b.getSheetAt(0).getRow(122).getCell(c).setBlank(),"123");
        rejects(b->b.getSheetAt(0).getRow(119).getCell(10).setCellValue(0),"K120");
        rejects(b->b.getSheetAt(0).getRow(122).getCell(10).setCellValue(1.2),"不一致");
        rejects(b->b.getSheetAt(0).getRow(122).getCell(11).setCellValue(8),"不一致");
        rejects(b->b.getSheetAt(0).getRow(121).getCell(11).setCellErrorValue(FormulaError.REF.getCode()),"L122");
        rejects(b->b.getSheetAt(0).getRow(122).getCell(11).getCTCell().unsetV(),"L123");
    }

    @Test void changedTermsHeadersOrCoverageStillBlockTheImport() throws Exception {
        for(int col:List.of(10,11,12,13))
            rejects(b->b.getSheetAt(0).getRow(112).getCell(col).setCellValue("不明列"),"表头");
        rejects(b->b.getSheetAt(0).getRow(119).getCell(12).setCellValue("<=20KG"),"限重");
        rejects(b->b.getSheetAt(0).getRow(119).getCell(13).setCellValue("偏远附加费20元"),"服务条件");
        rejects(b->b.getSheetAt(0).getRow(122).createCell(14).setCellValue("菲律宾\n暂停收寄"),"服务条件");
        rejects(b->b.getSheetAt(0).getRow(122).getCell(4).setCellValue("PH-2"),"分区价重复");
        rejects(b->b.getSheetAt(1).getRow(1).getCell(3).setCellValue("no"),"缺少可达邮编分区");
    }
}
