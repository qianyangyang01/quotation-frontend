package com.milano.quotation.purchase;

import com.milano.quotation.common.ApiResponse;
import com.milano.quotation.common.AppException;
import com.milano.quotation.security.QuotationPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** A client observation, never a purchase mutation or proof of an outage. */
@RestController
public class PasteDiagnosticController {
    private static final List<String> PHASES = List.of("preparing", "csrf", "version", "sending", "reading", "received");
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    public PasteDiagnosticController(JdbcTemplate db, ObjectMapper mapper) {
        this.db = db;
        this.mapper = mapper;
    }

    @PostMapping(value = "/api/v1/diagnostics/purchase-paste", consumes = "application/json")
    @PreAuthorize("hasAuthority('PERM_purchase')")
    public ApiResponse<String> report(@AuthenticationPrincipal QuotationPrincipal user, HttpServletRequest request) throws IOException {
        var bytes = request.getInputStream().readNBytes(1025);
        if (bytes.length > 1024) throw invalid();
        JsonNode data;
        try { data = mapper.readTree(bytes); }
        catch (RuntimeException ignored) { throw invalid(); }
        validate(data, Instant.now().toEpochMilli());
        var trace = data.path("traceId").asText();
        var id = UUID.nameUUIDFromBytes(("purchase-paste:" + user.id() + ":" + trace).getBytes(StandardCharsets.UTF_8));
        // The same report may arrive from several tabs, or after the response was lost.
        int inserted = db.update("""
                insert into audit_log(id,request_id,actor_account,action,resource_type,resource_id,outcome,detail,created_at)
                select ?,?,?,'diagnostic.purchase-paste','paste-preview',?,'reported',?::jsonb,now()
                where (select count(*) from audit_log where actor_account=? and action='diagnostic.purchase-paste'
                       and created_at >= now() - interval '1 minute') < 30
                on conflict (id) do nothing
                """, id, trace, user.account(), trace, data.toString(), user.account());
        if (inserted == 0 && !Boolean.TRUE.equals(db.queryForObject(
                "select exists(select 1 from audit_log where id=?)", Boolean.class, id))) {
            throw new AppException(HttpStatus.TOO_MANY_REQUESTS, "REPORT_LIMIT", "请稍后再上报");
        }
        return ApiResponse.ok(trace);
    }

    static void validate(JsonNode data, long now) {
        if (data == null || !data.isObject() || data.size() != 9
                || !data.path("traceId").asText("").matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                || !Set.of("timeout", "failed", "slow", "cancelled").contains(data.path("result").asText(""))
                || !Set.of("standard", "shared").contains(data.path("mode").asText(""))
                || !data.path("online").isBoolean() || !PHASES.contains(data.path("phase").asText(""))) throw invalid();
        number(data.path("startedAt"), now - 172800000L, now + 86400000L);
        long elapsed = number(data.path("elapsed"), 0, 86400000L);
        long status = number(data.path("status"), 0, 599);
        if (status > 0 && status < 100) throw invalid();
        var times = data.path("times");
        if (!times.isObject() || times.isEmpty() || times.size() > PHASES.size()) throw invalid();
        long last = 0;
        int count = 0;
        String current = "";
        for (var phase : PHASES) {
            if (times.has(phase)) {
                last = number(times.get(phase), last, elapsed);
                count++;
                current = phase;
            }
        }
        if (count != times.size() || !current.equals(data.path("phase").asText())) throw invalid();
    }

    private static long number(JsonNode value, long min, long max) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < min || value.asLong() > max) throw invalid();
        return value.asLong();
    }

    private static AppException invalid() {
        return AppException.unprocessable("故障记录格式无效");
    }
}
