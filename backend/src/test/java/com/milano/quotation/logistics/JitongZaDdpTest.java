package com.milano.quotation.logistics;

import com.milano.quotation.common.AppException;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class JitongZaDdpTest {
    final ObjectMapper mapper=new ObjectMapper();
    final LogisticsSourceParser parser=new LogisticsSourceParser(mapper,new LogisticsWorkbookService(mapper));
    final String file="极通环球供应链（小包）报价表 2026-12-12 MLN更新.xlsx";
    final String sheet="南非专线(DDP)";
    ObjectNode config() throws Exception {
        var obj=(ObjectNode)mapper.readTree(Files.readString(Path.of("../scripts/logistics/jitong-za-ddp-company-channels.json")));
        CompanyChannelService.validate(obj.path("entries"));
        return obj.put("enabled",true).put("revision",1);
    }
    byte[] fixture(String error,double price) throws Exception {
        try(var book=new XSSFWorkbook()) {
            var s=book.createSheet(error.equals("other")?"南非专线":"南非专线（DDP）");
            LogisticsSourceParserTest.row(s,1,"南非专线(DDP)");
            LogisticsSourceParserTest.row(s,2,"渠道代码","重量区间","运费(CNY/KG)","挂号费(CNY/ITEM)");
            LogisticsSourceParserTest.row(s,3,"极通环球-南非专线-普货 JT-HQ-MDPH","0<W≤15",1,1);
            LogisticsSourceParserTest.row(s,4,"极通环球-南非专线-敏感\nJT-HQ-MDZM","0<W≤0.3",130,32);
            LogisticsSourceParserTest.row(s,5,"",error.equals("gap")?"0.31<W≤15":"0.3<W≤15",133,27);
            s.addMergedRegion(new CellRangeAddress(4,5,0,0));
            LogisticsSourceParserTest.row(s,6,"极通环球-南非专线-特货 "+(error.equals("code")?"JT-HQ-MDZM":"JT-HQ-MDTH"),"0<W≤15",price,28);
            if(error.equals("fee"))s.getRow(6).removeCell(s.getRow(6).getCell(3));
            if(error.equals("formula"))s.getRow(6).getCell(2).setCellFormula("1+1");
            if(error.equals("partial"))s.removeRow(s.getRow(6));
            LogisticsSourceParserTest.row(s,8,1,"参考时效","7-13工作日");
            LogisticsSourceParserTest.row(s,9,2,"尺寸要求","三边之和不超过120cm");
            LogisticsSourceParserTest.row(s,10,3,"记泡方式","体积重和实重取大值，记泡系数6000");
            LogisticsSourceParserTest.row(s,11,4,"重量要求",error.equals("minimum")?"":"最小计费重量0.1kg，最大重量不超过15kg；");
            if(error.equals("hidden")){book.createSheet("目录");book.setSheetHidden(0,true);}
            return LogisticsSourceParserTest.bytes(book);
        }
    }
    @Test void blocksUnverifiedChanges() throws Exception {
        var scope=new CompanyChannelScope(config());
        for(var key:List.of("gap","fee","partial","minimum","other","code","hidden","formula")){
            var bytes=fixture(key,128);
            assertThrows(AppException.class,()->parser.parseForReview(bytes,file,scope),key);
        }
    }
    @Test void updatesShiftedBlocksAndRespectsSelection() throws Exception {
        var cfg=config();
        var scope=new CompanyChannelScope(cfg);
        var a=parser.parse(fixture("",123),file,scope).path("channels");
        var b=parser.parse(fixture("",125.33),file,scope).path("channels");
        assertEquals(2,b.size());
        for(int i=0;i<2;i++){
            assertEquals(a.get(i).path("companyChannelId"),b.get(i).path("companyChannelId"));
            assertTrue(b.get(i).path("quoteReady").asBoolean(),b.get(i).path("issues").toString());
            boolean special=b.get(i).path("channelName").asText().endsWith("特货");
            assertEquals(special,!a.get(i).path("contentHash").equals(b.get(i).path("contentHash")));
            if(special)assertEquals(125.33,b.get(i).path("rows").get(0).path("pricePerKg").asDouble());
        }
        cfg.withArray("entries").remove(0);
        var one=parser.parse(fixture("",128),file,new CompanyChannelScope(cfg)).path("channels");
        assertEquals(1,one.size());assertEquals("保健品",one.get(0).path("logisticsAttribute").asText());
    }
    @Test @EnabledIfSystemProperty(named="jitong.za",matches=".+")
    void originalSource() throws Exception {
        var cfg=config();
        var bytes=Files.readAllBytes(Path.of(System.getProperty("jitong.za")));
        var result=parser.parseForReview(bytes,file,new CompanyChannelScope(cfg));
        Files.writeString(Path.of("target/za-parsed.json"),result.toPrettyString());
        assertEquals(2,result.path("channels").size());
        var engine=new LogisticsBillingEngine(mapper);
        int[] limits={0,200,500,1000,5000,10000,15000};
        for(var c:result.path("channels")) {
            assertEquals(6,c.path("rows").size());
            assertTrue(c.path("quoteReady").asBoolean(),c.path("issues").toString());
            boolean special=c.path("channelName").asText().endsWith("特货");
            int[] rates=special?new int[]{125,123,120,120,120,120}:new int[]{135,133,130,130,130,130};
            int[] fees=special?new int[]{36,30,30,28,28,28}:new int[]{38,32,32,28,28,28};
            for(int i=0;i<6;i++){
                var r=c.path("rows").get(i);
                assertEquals(sheet,r.path("sourceSheet").asText());
                assertEquals((special?9:15)+i,r.path("sourceRow").asInt());
                assertEquals("ZA",r.path("countryCode").asText());assertEquals("南非",r.path("areaName").asText());
                assertEquals(special?"化妆品、带电":"保健品",r.path("allowedMarks").asText());
                assertEquals(special?"JT-HQ-MDTH":"JT-HQ-MDZM",r.path("sourceProductCode").asText());
                assertEquals(7,r.path("etaMinDays").asInt());assertEquals(13,r.path("etaMaxDays").asInt());
                assertEquals(rates[i],r.path("pricePerKg").asDouble());assertEquals(fees[i],r.path("registrationFee").asDouble());
                for(int grams:new int[]{limits[i]+1,(limits[i]+limits[i+1])/2,limits[i+1]-1,limits[i+1]}){
                    var actual=engine.calculate(c.path("rows"),mapper.createObjectNode().put("country","ZA").put("weightKg",grams/1000.0));
                    assertEquals(i,actual.path("rowIndex").asInt());
                    assertEquals(BigDecimal.valueOf(Math.max(100,grams)*rates[i],3).add(BigDecimal.valueOf(fees[i])).setScale(2,RoundingMode.HALF_UP).doubleValue(),actual.path("total").asDouble());
                }
            }
            for(String country:List.of("MX","CA","US","NA"))assertThrows(AppException.class,()->engine.calculate(c.path("rows"),mapper.createObjectNode().put("country",country).put("weightKg",1)));
            for(double w:new double[]{0,-1,15.000001})assertThrows(AppException.class,()->engine.calculate(c.path("rows"),mapper.createObjectNode().put("country","南非").put("weightKg",w)));
        }
    }
}
