package com.milano.quotation.logistics;

import com.milano.quotation.common.AppException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static com.milano.quotation.logistics.LogisticsSourceParserTest.row;
import static org.junit.jupiter.api.Assertions.*;

class SfImportReviewTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final LogisticsSourceParser parser=new LogisticsSourceParser(mapper,new LogisticsWorkbookService(mapper));
    private final SfPhilippinesSourceParserTest fixtures=new SfPhilippinesSourceParserTest();
    private final CompanyChannelScope scope=new CompanyChannelScope(mapper.createObjectNode().put("enabled",false));

    @Test void invalidNetAmountBlocksAllCdRoutesButPreservesOtherSheetsAndEvidence() throws Exception {
        var input=fixtures.workbook(true,book->{
            var cd=book.getSheetAt(0);
            row(cd,0,"国家名称","Code","运费/kg","结算运费","专递操作费/票","计费重量限制（kg）","备注");
            row(cd,1,"新西兰","NZ",77,70.84,30.5,"1.001-5KG","");
            cd.getRow(122).getCell(11).setBlank();
            var other=book.createSheet("服装专线");
            row(other,0,"国家","国家代码","重量段(KG)","公斤运费(元/KG)","处理费(元/件)");
            row(other,1,"美国","US","0.001-1KG",60,20);
        });
        var parsed=parser.parseForReview(input,"顺丰.xlsx",scope);
        assertEquals(2,parsed.path("channels").size());
        JsonNode cd=parsed.path("channels").get(0);
        assertEquals(SfPhilippinesTariff.CHANNEL,cd.path("channelName").asText());
        assertEquals("adapter-required",cd.path("templateStatus").asText());
        assertTrue(cd.path("rows").isEmpty());
        assertTrue(cd.path("errors").asInt()>0);
        assertFalse(cd.path("pricingReady").asBoolean(true));
        var report=parsed.path("sheets").get(0);
        assertEquals("blocked",report.path("status").asText());
        assertEquals("L123",report.path("errorLocation").asText());
        assertTrue(report.path("errorAction").asText().contains("重新"));
        assertTrue(report.path("message").asText().contains("续重折后运费"));
        assertFalse(report.path("sourceCells").isEmpty());
        assertEquals(0,report.path("priceRows").asInt(-1));
        var other=parsed.path("channels").get(1);
        assertEquals("服装专线",other.path("channelName").asText());
        assertEquals(1,other.path("rows").size());
        assertTrue(other.path("pricingReady").asBoolean());
    }

    @Test void addedNotesMustNotHideAdditionalFees() throws Exception {
        var input=fixtures.workbook(true,b->{
            SfPhilippinesSourceParserTest.shifted(b);
            b.getSheetAt(0).getRow(119).getCell(1).setCellValue("每票另收5元");
        });
        var parsed=parser.parseForReview(input,"顺丰.xlsx",scope);
        assertEquals("B120",parsed.path("sheets").get(0).path("errorLocation").asText());
        assertFalse(parsed.path("channels").get(0).path("pricingReady").asBoolean(true));
    }

    @Test void postalErrorsAreAttachedToTheirOwnSheetAndNoPartialPriceCanBePublished() throws Exception {
        var input=fixtures.workbook(true,b->b.getSheetAt(1).getRow(1).getCell(4).setCellValue("bad"));
        var out=parser.parseForReview(input,"顺丰.xlsx",scope);
        var report=out.path("sheets").get(1);
        assertEquals("adapter-required",report.path("templateStatus").asText());
        assertEquals("第2行",report.path("errorLocation").asText());
        assertEquals(SfPhilippinesTariff.COVERAGE,report.path("name").asText());
        var cd=out.path("channels").get(0);
        assertTrue(cd.path("rows").isEmpty());
        assertFalse(cd.path("pricingReady").asBoolean(true));
        assertEquals(SfPhilippinesTariff.COVERAGE,cd.path("issues").get(0).path("sourceSheet").asText());
    }

    @Test void validLayoutsMatchStrictParsingWhileUnrelatedFailuresRemainFatal() throws Exception {
        for(boolean discounted:new boolean[]{true,false}) {
            var input=fixtures.workbook(discounted,b->{});
            assertEquals(parser.parse(input,"顺丰.xlsx",scope),parser.parseForReview(input,"顺丰.xlsx",scope));
        }
        assertThrows(AppException.class,()->parser.parseForReview(new byte[0],"顺丰.xlsx",scope));
    }
}
