package com.milano.quotation.logistics;

import com.milano.quotation.common.AppException;
import org.apache.poi.ss.usermodel.*;
import tools.jackson.databind.JsonNode;
import java.util.*;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** SF CD's published first 100 grams and additional started 100 grams for the Philippines. */
final class SfPhilippinesTariff {
    static final String MODEL="sf-ph-first-next-100g", CHANNEL="国际电商专递-CD", COVERAGE="国际电商专递CD菲律宾邮编及分区";
    static final BigDecimal STEP=new BigDecimal("0.1");
    static final Set<String> ZONES=Set.of("PH-1","PH-2","PH-3","PH-4");
    private SfPhilippinesTariff() {}
    static boolean applies(JsonNode row){return MODEL.equals(row.path("pricingModel").asText());}
    static boolean valid(JsonNode row){
        return applies(row)&&"PH".equals(row.path("countryCode").asText())&&ZONES.contains(row.path("zoneName").asText())
            &&CHANNEL.equals(row.path("sourceSheet").asText())&&"CNY".equals(row.path("currency").asText("CNY"))
            &&List.of("firstWeightKg","nextWeightKg","billingStepKg","minChargeWeightKg").stream().allMatch(k->row.path(k).isNumber()&&row.path(k).decimalValue().compareTo(STEP)==0)
            &&List.of("firstWeightPrice","nextWeightPrice").stream().allMatch(k->row.path(k).isNumber()&&row.path(k).decimalValue().signum()>0)
            &&List.of("pricePerKg","registrationFee","intervalPrice","surcharge","weightFromKg").stream().allMatch(k->row.path(k).isNumber() && row.path(k).decimalValue().signum()==0)
            &&row.path("weightToKg").asDouble()==30&&row.path("weightToInclusive").asBoolean(true)&&!row.path("weightFromInclusive").asBoolean()
            &&row.path("zonePostalCode").asText().matches("[0-9]{4}(?:,[0-9]{4})*+");
    }
    static BigDecimal base(JsonNode row,BigDecimal weight){
        var units=weight.divide(STEP,0,RoundingMode.CEILING).max(BigDecimal.ONE);
        return row.path("firstWeightPrice").decimalValue().add(units.subtract(BigDecimal.ONE).multiply(row.path("nextWeightPrice").decimalValue()));
    }
    static Map<String,String> deliveryZones(Sheet sheet){
        var format=new DataFormatter(Locale.ROOT);
        var postal=new TreeMap<String,String>();boolean header=false;
        for(var row:sheet){
            String deliver=format.formatCellValue(row.getCell(3)).trim();
            String zip=format.formatCellValue(row.getCell(4)).trim(),zone=format.formatCellValue(row.getCell(5)).trim();
            if("ZIP CODE".equalsIgnoreCase(zip)&&"price zone".equalsIgnoreCase(zone)&&deliver.contains("送货上门")){header=true;continue;}
            if(zip.isBlank()&&zone.isBlank()&&deliver.isBlank())continue;
            if(!header||!zip.matches("[0-9]{4}")||!ZONES.contains(zone)||!Set.of("yes","no").contains(deliver.toLowerCase(Locale.ROOT)))
                throw AppException.unprocessable("顺丰菲律宾邮编及分区表内容无效，第"+(row.getRowNum()+1)+"行");
            String value=deliver.equalsIgnoreCase("yes")?zone:"不可达";
            String prior=postal.putIfAbsent(zip,value);
            if(prior!=null&&!prior.equals(value))throw AppException.unprocessable("顺丰菲律宾同一邮编的可达性或分区冲突："+zip);
        }
        postal.values().removeIf("不可达"::equals);
        if(!new HashSet<>(postal.values()).equals(ZONES))throw AppException.unprocessable("顺丰菲律宾缺少可达邮编分区");
        return postal;
    }
}
