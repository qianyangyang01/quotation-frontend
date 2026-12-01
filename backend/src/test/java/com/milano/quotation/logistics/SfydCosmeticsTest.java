package com.milano.quotation.logistics;

import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static com.milano.quotation.logistics.LogisticsSourceParserTest.*;
import static org.junit.jupiter.api.Assertions.*;

class SfydCosmeticsTest {
    final ObjectMapper mapper=new ObjectMapper();
    final LogisticsSourceParser parser=new LogisticsSourceParser(mapper,new LogisticsWorkbookService(mapper));
    final String name="全球专线化妆品";

    CompanyChannelScope scope() {
        var config=mapper.createObjectNode().put("enabled",true);
        config.putArray("entries").addObject().put("providerName","云速递").put("channelName",name)
                .put("logisticsAttribute","化妆品").put("id","cosmetics").putArray("productCodes").add("SFYD-HZP");
        return new CompanyChannelScope(config);
    }

    Sheet sheet(XSSFWorkbook book) {
        var s=book.createSheet(name);
        row(s,0,name+"-SFYD-HZP");
        row(s,2,"国家/地区","参考时效","分区","重量(KG)","最低计费重","运费(RMB/KG)","挂号费(RMB/票)","是否含税");
        row(s,3,"美国","7-15工作日","","0<W≤0.1","0.05KG",50,11,"","运输代码:SFYD-FP");
        row(s,4,"美国","7-15工作日","","0.1<W≤0.2","",40,12);
        row(s,5,"捷克共和国","8-15工作日","","0<W≤2","",60,13,"欧盟/含税");
        row(s,6,"渠道说明");
        row(s,7,"1、以G为单位进位，美国最低50G计费；加拿大最低100G计费；");
        row(s,8,"2、包裹实际重量和体积重量相比，取较大者计算；材积/8000；");
        return s;
    }

    @Test void usesOnlySelectedSheetAndChargesByActualGram() throws Exception {
        try(var book=new XSSFWorkbook()) {
            var sibling=book.createSheet("全球专线敏感");
            row(sibling,0,name+"-SFYD-HZP");
            row(sibling,2,"国家","重量段","运费/KG","挂号费/票");row(sibling,3,"美国","0-1",9,1);
            sheet(book);
            var result=parser.parse(bytes(book),"云速递测试.xlsx",scope());
            assertEquals("filtered",result.path("sheets").get(0).path("status").asText());
            assertEquals(1,result.path("channels").size());
            var ch=result.path("channels").get(0);
            assertTrue(ch.path("pricingReady").asBoolean(),ch.path("issues").toString());
            var rows=ch.path("rows");
            assertEquals(3,rows.size());
            for(var r:rows){
                assertEquals(name,r.path("sourceSheet").asText());
                assertEquals("SFYD-HZP",r.path("sourceProductCode").asText());
                assertEquals("化妆品",r.path("allowedMarks").asText());
                assertFalse(r.path("volumetric").asBoolean());
                assertEquals("",r.path("zoneName").asText());
            }
            var billing=new LogisticsBillingEngine(mapper);
            var input=mapper.createObjectNode().put("country","US");
            assertEquals(13.50,billing.calculate(rows,input.put("weightKg",.019)).path("total").asDouble());
            assertEquals(16.00,billing.calculate(rows,input.put("weightKg",.1)).path("total").asDouble());
            assertEquals(16.04,billing.calculate(rows,input.put("weightKg",.10001)).path("total").asDouble());
        }
    }

    @Test void sourceIdentityAndBothNumericFieldsAreRequired() throws Exception {
        for(int col:new int[]{0,5,6})try(var book=new XSSFWorkbook()) {
            var s=sheet(book);
            if(col==0)s.getRow(0).getCell(0).setCellValue("全球专线敏感-SFYD-FP");
            else s.getRow(3).getCell(col).setBlank();
            var ch=parser.parse(bytes(book),"云速递.xlsx",scope()).path("channels").get(0);
            assertTrue(ch.path("errors").asInt()>0);
            assertFalse(ch.path("pricingReady").asBoolean());
        }
    }
}
