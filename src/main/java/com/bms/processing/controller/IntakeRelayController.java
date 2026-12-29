package com.bms.processing.controller;

import com.bms.processing.entity.IntakeRelayConfigEntity;
import com.bms.processing.service.intake.IntakeEvent;
import com.bms.processing.service.intake.IntakeRelayConfigs;
import com.bms.processing.service.intake.IntakeRelayService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 10202026 The receiving end of the BMS_CACHE study-arrival relay. Reached only through {@link IntakeRelayFilter}, which has already
 * authenticated the caller; this class refuses anything that did not pass it.
 *
 * <p>The report is read field by field from the JSON, never bound to an object, so anything the sender adds beyond the documented identifiers and
 * counts (a patient name, an ID, free text) is never read, stored or logged. The body is never written to a log; the log lines name counts and
 * exception types only. All reports of one request are checked before any is taken, so a request is accepted whole or refused whole, and a
 * request that was accepted can be sent again safely (every report has an event id).
 *
 * <pre>
 * POST /api/intake/events   {"events":[{"eventId":"...","sourceAe":"CT1","studyInstanceUid":"1.2.3","seriesInstanceUid":"1.2.3.4","instanceCount":12,"eventAt":"2026-10-20T14:00:00Z"}]}
 *                           (a single report may be sent as the bare object)
 *   202 {"accepted":n,"duplicates":n,"historical":n}   400 problems   401   403   413   429   503 (switched off: keep the reports and retry)
 * GET  /api/intake/status   200 {"enabled":true,"settleSeconds":120}
 * </pre>
 */
@RestController
@RequestMapping("/api/intake")
public class IntakeRelayController {

    private static final Logger log = LoggerFactory.getLogger(IntakeRelayController.class);

    static final int MAX_EVENTS = 100;
    private static final int MAX_BODY_CHARS = 262_144;
    private static final Duration MAX_FUTURE = Duration.ofMinutes(10);

    private final IntakeRelayService relay;
    private final IntakeRelayConfigs configs;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();

    public IntakeRelayController(IntakeRelayService relay, IntakeRelayConfigs configs, Clock clock) {
        this.relay = relay;
        this.configs = configs;
        this.clock = clock;
    }

    @PostMapping(value = "/events", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> events(HttpServletRequest request, @RequestBody String body) {
        if (!Boolean.TRUE.equals(request.getAttribute(IntakeRelayFilter.AUTHENTICATED))) {
            return reply(HttpStatus.UNAUTHORIZED, "unauthorized");
        }

        IntakeRelayConfigEntity config = configs.get();

        if (!config.isEnabled()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "60").body(Map.of("error", "the relay is switched off"));
        }

        if (body.length() > MAX_BODY_CHARS) {
            return reply(HttpStatus.PAYLOAD_TOO_LARGE, "too large");
        }

        JsonNode root;

        try {
            root = mapper.readTree(body);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return reply(HttpStatus.BAD_REQUEST, "the body is not valid JSON");
        }

        JsonNode list = root != null && root.has("events") ? root.get("events") : root;
        List<JsonNode> nodes = new ArrayList<>();

        if (list != null && list.isArray()) {
            list.forEach(nodes::add);
        } else if (list != null && list.isObject()) {
            nodes.add(list);
        }

        if (nodes.isEmpty() || nodes.size() > MAX_EVENTS) {
            return reply(HttpStatus.BAD_REQUEST, "send between 1 and " + MAX_EVENTS + " events");
        }

        Instant now = clock.instant();
        List<IntakeEvent> reports = new ArrayList<>();
        List<String> problems = new ArrayList<>();

        for (int i = 0; i < nodes.size(); i++) {
            IntakeEvent report = read(nodes.get(i));
            int index = i;

            report.problems(now, MAX_FUTURE).forEach(p -> problems.add("events[" + index + "]: " + p));
            reports.add(report);
        }

        if (!problems.isEmpty()) {
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("error", "invalid events");
            answer.put("problems", problems.size() > 20 ? problems.subList(0, 20) : problems);

            return ResponseEntity.badRequest().body(answer);
        }

        try {
            IntakeRelayService.Result result = relay.accept(reports, now);
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("accepted", result.accepted());
            answer.put("duplicates", result.duplicates());
            answer.put("historical", result.historical());

            return ResponseEntity.accepted().body(answer);
        } catch (IntakeRelayService.RelayDisabledException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "60").body(Map.of("error", "the relay is switched off"));
        } catch (RuntimeException ex) {
            // identifiers and details stay out of the log; the sender retries (every report has an event id, so a retry is harmless)
            log.warn("The relay could not take {} report(s) ({})", reports.size(), ex.getClass().getSimpleName());

            return reply(HttpStatus.INTERNAL_SERVER_ERROR, "try again");
        }
    }

    @GetMapping(value = "/status", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> status(HttpServletRequest request) {
        if (!Boolean.TRUE.equals(request.getAttribute(IntakeRelayFilter.AUTHENTICATED))) {
            return reply(HttpStatus.UNAUTHORIZED, "unauthorized");
        }

        IntakeRelayConfigEntity config = configs.get();
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("enabled", config.isEnabled());
        answer.put("settleSeconds", config.getSettleSeconds());

        return ResponseEntity.ok(answer);
    }

    /** Reads only the documented fields; anything else in the JSON is never looked at. */
    private static IntakeEvent read(JsonNode node) {
        return new IntakeEvent(
                text(node, "eventId"),
                text(node, "sourceAe"),
                text(node, "studyInstanceUid"),
                text(node, "seriesInstanceUid"),
                integer(node, "instanceCount"),
                instant(node, "eventAt"));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);

        return value != null && value.isTextual() && !value.asText().isBlank() ? value.asText().trim() : null;
    }

    private static Integer integer(JsonNode node, String field) {
        JsonNode value = node.get(field);

        if (value == null || value.isNull()) {
            return null;
        }

        // 10202026: not a ternary: mixing int and null in one would unbox the null. An unusable value becomes one the validator refuses.
        return value.isIntegralNumber() && value.canConvertToInt() ? Integer.valueOf(value.asInt()) : Integer.valueOf(Integer.MIN_VALUE);
    }

    private static Instant instant(JsonNode node, String field) {
        String text = text(node, field);

        try {
            return text == null ? null : Instant.parse(text);
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private static ResponseEntity<Map<String, Object>> reply(HttpStatus status, String error) {
        return ResponseEntity.status(status).body(Map.of("error", error));
    }
}
