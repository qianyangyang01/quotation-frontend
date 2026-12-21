package com.milano.quotation.logistics;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JitongStandardMinimumTest {
    final ObjectMapper mapper=new ObjectMapper();
    final LogisticsSourceParser parser=new LogisticsSourceParser(mapper,new LogisticsWorkbookService(mapper));

    JsonNode rows(String title) throws Exception {
        try(var book=new XSSFWorkbook()) {
            var s=book.createSheet(title);
            LogisticsSourceParserTest.row(s,4,"产品代码","服务国家","重量区间","运费(CNY/KG)","挂号费(CNY/ITEM)","参考时效");
            LogisticsSourceParserTest.row(s,5,"","德国","0.05<W≤0.3",80,20,"7-10工作日");
            LogisticsSourceParserTest.row(s,6,"","德国","0.3<W≤2",70,22,"7-10工作日");
            LogisticsSourceParserTest.row(s,7,"","英国","0.1<W≤0.3(首重100G)",58,16,"7-10工作日");
            LogisticsSourceParserTest.row(s,8,"","以色列","0.1＜W≤2",78,55,"7-10工作日");
            LogisticsSourceParserTest.row(s,9,"","芬兰","0.01<W≤2(首重10g)",65,25,"7-10工作日");
            LogisticsSourceParserTest.row(s,10,"","法国","0.1<W≤2",78,25,"7-10工作日");
            LogisticsSourceParserTest.row(s,12,"包裹50G起收，不足50G按照50G计费。");
            var data=parser.parse(LogisticsSourceParserTest.bytes(book),"极通环球新价.xlsx");
            var c=data.path("channels").get(0);
            assertEquals(6,c.path("rows").size(),c.path("issues").toString());
            return c.path("rows");
        }
    }
    JsonNode quote(JsonNode rows,String country,double weight) {
        return new LogisticsBillingEngine(mapper).calculate(rows,mapper.createObjectNode().put("country",country).put("weightKg",weight));
    }
    @Test void honorsExplicitFirstBandAndConfirmedIsraelOnlyForStandardProducts() throws Exception {
        for(var name:List.of("极通环球专线-标准定制敏感","极通环球专线-标准定制特货")) {
            var data=rows(name);
            for(var country:List.of("DE","GB","IL","FI")) {
                double min=switch(country){case "DE" -> .05; case "FI" -> .01; default -> .1;};
                for(double weight:new double[]{.001,min-.001,min,min+.001}) {
                    var hit=quote(data,country,weight);
                    assertEquals(Math.max(weight,min),hit.path("chargeWeightKg").asDouble(),1e-9);
                }
            }
            assertEquals(62.8,quote(data,"IL",.025).path("total").asDouble());
            assertEquals(44,quote(data,"DE",.3).path("total").asDouble());
            assertEquals(43.07,quote(data,"DE",.301).path("total").asDouble());
            assertThrows(RuntimeException.class,()->quote(data,"FR",.1));
            assertEquals("0.1＜W≤2",data.get(quote(data,"IL",.1).path("rowIndex").asInt()).path("sourceWeightRange").asText());
        }
    }
    @Test void leavesUnrelatedProductsAlone() throws Exception {
        var data=rows("极通环球专线-其他");
        assertThrows(RuntimeException.class,()->quote(data,"IL",.099));
        assertThrows(RuntimeException.class,()->quote(data,"DE",.05));
    }
}
