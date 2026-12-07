package com.milano.quotation.logistics;
import tools.jackson.databind.*;
import tools.jackson.databind.node.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.milano.quotation.common.AppException;
import java.math.BigDecimal;
class SfPhilippinesTariffTest {
    final ObjectMapper mapper=new ObjectMapper();
    final LogisticsBillingEngine engine=new LogisticsBillingEngine(mapper);
    final ArrayNode prices=mapper.createArrayNode();
    void zone(String name,String postal,String first,String next){
        prices.addObject().put("pricingModel",SfPhilippinesTariff.MODEL).put("countryCode","PH").put("areaName","菲律宾")
              .put("sourceSheet",SfPhilippinesTariff.CHANNEL).put("zoneName",name).put("zonePostalCode",postal)
              .put("weightFromKg",0).put("weightToKg",30).put("weightToInclusive",true).put("weightFromInclusive",false)
              .put("intervalPrice",0).put("registrationFee",0).put("pricePerKg",0).put("surcharge",0)
              .put("billingStepKg",.1).put("minChargeWeightKg",.1).put("firstWeightKg",.1).put("nextWeightKg",.1)
              .put("firstWeightPrice",new BigDecimal(first)).put("nextWeightPrice",new BigDecimal(next));
    }
    BigDecimal quote(String postal,String weight){
        return engine.calculate(prices,mapper.createObjectNode().put("country","PH").put("postalCode",postal).put("weightKg",new BigDecimal(weight))).path("total").decimalValue();
    }
    @Test void fourZonesUseTheirOwnFirstAndNextAndRejectUnknownPostcodes(){
        zone("PH-1","1006","13.80","5");zone("PH-2","2818","13.80","5.5");zone("PH-3","5610","15.64","7.5");zone("PH-4","8604","17.48","8");
        assertEquals(0,quote("1006","0.1").compareTo(new BigDecimal("13.80")));
        assertEquals(0,quote("2818","0.100001").compareTo(new BigDecimal("19.30")));
        assertEquals(0,quote("5610","0.2").compareTo(new BigDecimal("23.14")));
        assertEquals(0,quote("8604","30").compareTo(new BigDecimal("2409.48")));
        assertThrows(AppException.class,()->quote("0000","0.1"));
        assertThrows(AppException.class,()->quote("1006","30.001"));
        assertThrows(AppException.class,()->quote("","0.1"));
        assertThrows(AppException.class,()->engine.calculate(prices, mapper.createObjectNode().put("country","PH")
                .put("postalCode","2818").put("zoneName","PH-4").put("weightKg",0.1)));
    }
}
