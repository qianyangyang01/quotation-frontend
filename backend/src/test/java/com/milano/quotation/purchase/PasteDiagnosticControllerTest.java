package com.milano.quotation.purchase;

import com.milano.quotation.common.AppException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertThrows;

class PasteDiagnosticControllerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private static final long NOW = 1797846311087L;
    private static final String REPORT = """
            {"traceId":"879d156a-c8f6-4550-8841-93563c35913c","result":"timeout","mode":"shared",
             "online":false,"startedAt":1797846311087,"elapsed":15000,"phase":"sending","status":0,
             "times":{"preparing":0,"csrf":2,"version":30,"sending":31}}
            """;

    @Test void allowsOnlyBoundedTechnicalFields() {
        PasteDiagnosticController.validate(mapper.readTree(REPORT), NOW);
        for (String input : new String[]{
                REPORT.replace("timeout", "raw supplier message"), REPORT.replace("shared", "other"),
                REPORT.replace("15000", "99999999999999999999999999"), REPORT.replace("1797846311087", "0"),
                REPORT.replace("31}", "15}"), REPORT.replace("31}", "31,\"sku\":123}"),
                REPORT.replace("false", "\"yes\""), REPORT.replace("\"online\"", "\"price\""),
                REPORT.replace("\"elapsed\"", "\"untrusted\":1,\"elapsed\""),
                REPORT.replace("879d156a", "bad-trace"), REPORT.replace("sending", "extra")
        }) assertThrows(AppException.class, () -> PasteDiagnosticController.validate(mapper.readTree(input), NOW));
    }
}
