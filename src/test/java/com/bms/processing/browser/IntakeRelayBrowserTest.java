package com.bms.processing.browser;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.support.StubHttpServer;
import com.bms.processing.support.StubHttpServer.Response;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 10202026 The BMS_CACHE study-arrival relay through the real application: the authenticated HTTP door (a simulated agent posts events), the
 * administrator's page, and the whole path from a reported study to a notification and an intake candidate a person reviews and can turn down.
 * The archive is a loopback stub; nothing leaves this machine and no real PACS is involved.
 */
class IntakeRelayBrowserTest extends AbstractBrowserTest {

    static final String TOKEN = "e2e-relay-token";
    static final String STUDY = "1.2.826.0.1.3680043.8.498.555";

    private static StubHttpServer archive;

    @Autowired DicomDiscoveryEndpointRepository endpoints;

    private final HttpClient http = HttpClient.newHttpClient();
    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeAll
    static void startArchive() throws Exception {
        archive = new StubHttpServer();
    }

    @AfterAll
    static void stopArchive() {
        archive.close();
    }

    @BeforeEach
    void setUp() {
        wipe();
        archive.respond(request -> Response.status(404));

        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("BMS_CACHE (e2e stub)");
        endpoint.setSiteName("BMS_CACHE");
        endpoint.setMethod(DiscoveryMethod.QIDO_ONLY);
        endpoint.setQidoBaseUrl(archive.baseUrl() + "/rs");
        endpoint.setCreatedAt(Instant.now());
        endpoint = endpoints.save(endpoint);
    }

    @AfterEach
    void cleanUp() {
        wipe();
    }

    private void wipe() {
        jdbc.update("delete from user_notification where notification_id in (select id from notification where category = 'STUDY_RECEIVED')");
        jdbc.update("delete from notification where category = 'STUDY_RECEIVED'");
        jdbc.update("delete from intake_relay_arrival_series");
        jdbc.update("delete from intake_relay_arrival");
        jdbc.update("delete from intake_relay_event");
        jdbc.update("delete from intake_relay_config");
        jdbc.update("delete from discovered_study");
        jdbc.update("delete from dicom_discovery_endpoint where name like 'BMS_CACHE%'");
        jdbc.update("delete from audit_event where event_type like 'INTAKE_RELAY_%'");
    }

    // ------------------------------------------------------------ helpers

    private HttpResponse<String> post(String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url("/api/intake/events")))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));

        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }

        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String event(String id, String series) {
        return "{\"eventId\":\"" + id + "\",\"sourceAe\":\"CT_MOCK\",\"studyInstanceUid\":\"" + STUDY + "\",\"seriesInstanceUid\":\"" + series
                + "\",\"instanceCount\":12,\"eventAt\":\"" + Instant.now() + "\"}";
    }

    private void switchOn(int settleSeconds) {
        jdbc.update("insert into intake_relay_config (id, enabled, activated_at, endpoint_id, settle_seconds, max_lookup_attempts, updated_at, version) "
                + "values (1, true, now() - interval '1 hour', ?, ?, 8, now(), 0) on conflict (id) do update set enabled = true, activated_at = now() - interval '1 hour', "
                + "endpoint_id = excluded.endpoint_id, settle_seconds = excluded.settle_seconds, max_lookup_attempts = 8", endpoint.getId(), settleSeconds);
    }

    private static String studyJson() {
        return "[{\"0020000D\":{\"vr\":\"UI\",\"Value\":[\"" + STUDY + "\"]},\"00100020\":{\"vr\":\"LO\",\"Value\":[\"TEST-RELAY-E2E\"]},"
                + "\"00100010\":{\"vr\":\"PN\",\"Value\":[{\"Alphabetic\":\"TESTPATIENT^SYNTHETIC\"}]},\"00080050\":{\"vr\":\"SH\",\"Value\":[\"ACC-E2E\"]},"
                + "\"00080061\":{\"vr\":\"CS\",\"Value\":[\"MR\"]},\"00201206\":{\"vr\":\"IS\",\"Value\":[2]},\"00201208\":{\"vr\":\"IS\",\"Value\":[24]}}]";
    }

    private static Locator dialog(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    // ------------------------------------------------------------ the authenticated door

    @Test
    void nothingGetsInWithoutTheCredentialAndAReportedStudyIsAcceptedWithIt() throws Exception {
        switchOn(60);

        assertEquals(401, post(null, event("a1", STUDY + ".1")).statusCode(), "no credential");
        assertEquals(401, post("not-the-token", event("a2", STUDY + ".1")).statusCode(), "a wrong credential");
        assertEquals(0, jdbc.queryForObject("select count(*) from intake_relay_event", Integer.class), "a refused request stores nothing");

        HttpResponse<String> ok = post(TOKEN, event("a3", STUDY + ".1"));

        assertEquals(202, ok.statusCode());
        assertTrue(ok.body().contains("\"accepted\":1"), ok.body());
        assertEquals(1, jdbc.queryForObject("select count(*) from intake_relay_arrival where study_instance_uid = ?", Integer.class, STUDY));

        // the same report again: accepted as a duplicate, nothing changes
        HttpResponse<String> again = post(TOKEN, event("a3", STUDY + ".1"));

        assertEquals(202, again.statusCode());
        assertTrue(again.body().contains("\"duplicates\":1"), again.body());
        assertEquals(1, jdbc.queryForObject("select event_count from intake_relay_arrival", Integer.class));

        // the status call is authenticated too
        HttpResponse<String> status = http.send(HttpRequest.newBuilder(URI.create(url("/api/intake/status"))).header("Authorization", "Bearer " + TOKEN).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(200, status.statusCode());
        assertTrue(status.body().contains("\"enabled\":true"));
        assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(url("/api/intake/status"))).GET().build(), HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void aSwitchedOffRelayAnswersTryAgainLaterAndInvalidReportsAreRefusedWholeWithTheReasons() throws Exception {
        HttpResponse<String> off = post(TOKEN, event("b1", STUDY + ".1"));

        assertEquals(503, off.statusCode(), "off: the agent keeps its reports and retries");
        assertEquals("60", off.headers().firstValue("Retry-After").orElse(""));

        switchOn(60);

        HttpResponse<String> bad = post(TOKEN, "{\"events\":[" + event("b2", STUDY + ".1") + ",{\"eventId\":\"b3\",\"studyInstanceUid\":\"nope\",\"eventAt\":\"" + Instant.now() + "\"}]}");

        assertEquals(400, bad.statusCode());
        assertTrue(bad.body().contains("events[1]") && bad.body().contains("studyInstanceUid"), bad.body());
        assertEquals(0, jdbc.queryForObject("select count(*) from intake_relay_event", Integer.class), "refused whole: the good report in the same request is not taken either");

        assertEquals(400, post(TOKEN, "not json").statusCode());
        assertEquals(400, post(TOKEN, "{\"events\":[]}").statusCode());
    }

    @Test
    void whateverElseASenderAddsIsNeverReadStoredOrEchoed() throws Exception {
        switchOn(60);

        String withPatient = "{\"eventId\":\"p1\",\"studyInstanceUid\":\"" + STUDY + "\",\"eventAt\":\"" + Instant.now() + "\",\"patientName\":\"DOE^JANE\","
                + "\"patientId\":\"MRN-123456\",\"patientBirthDate\":\"19800101\",\"note\":\"free text about a person\"}";

        HttpResponse<String> response = post(TOKEN, withPatient);

        assertEquals(202, response.statusCode(), response.headers() + " " + response.body());
        assertFalse(response.body().contains("DOE") || response.body().contains("MRN"), "never echoed");

        String stored = jdbc.queryForList("select event_id || study_instance_uid || coalesce(source_ae, '') || coalesce(series_instance_uid, '') from intake_relay_event", String.class).toString();

        assertFalse(stored.contains("DOE") || stored.contains("MRN") || stored.contains("1980") || stored.contains("free text"), stored);
        assertEquals(java.util.List.of("id", "event_id", "study_instance_uid", "series_instance_uid", "source_ae", "instance_count", "event_at", "received_at", "outcome"),
                jdbc.queryForList("select column_name from information_schema.columns where table_name = 'intake_relay_event' order by ordinal_position", String.class),
                "the table has no column that could hold a patient detail");
    }

    // ------------------------------------------------------------ the administrator's page

    @Test
    void onlySystemAdministratorsOpenTheRelayPageAndItShowsHealthAndASwitch() {
        for (String who : new String[] {"e2e-admin", "e2e-user", "e2e-viewer"}) {
            Page page = loginAs(who);
            page.navigate(url("/manage/intake-relay"));
            page.waitForTimeout(1500);

            assertEquals(0, page.locator("#relay-settings").count(), who + " must not reach the relay page");
        }

        Page page = loginAs("e2e-sysonly");
        page.navigate(url("/manage/intake-relay"));
        page.locator("#relay-settings").waitFor();

        assertEquals("Intake Relay", page.locator("h2.prism-page-title").innerText().trim());
        assertEquals("false", page.locator("#relay-health").getAttribute("data-enabled"));
        assertTrue(page.locator("#relay-facts").innerText().contains("credential configured on the server"));

        // switching on without an archive endpoint is refused in words
        button(page.locator("#relay-settings"), "Switch the relay on").click();
        button(page.locator("vaadin-confirm-dialog-overlay[opened]"), "Switch on").click();
        page.getByText("Choose the archive endpoint").first().waitFor();
        assertEquals(0, jdbc.queryForObject("select count(*) from intake_relay_config where enabled = true", Integer.class));

        // choose the endpoint, switch on
        page.locator("#relay-endpoint input").click();
        page.locator("vaadin-combo-box-item").filter(new Locator.FilterOptions().setHasText("BMS_CACHE (e2e stub)")).first().click();
        page.locator("#relay-toggle").click();
        button(page.locator("vaadin-confirm-dialog-overlay[opened]"), "Switch on").click();
        page.getByText("The relay is on.").first().waitFor();

        assertEquals(1, jdbc.queryForObject("select count(*) from intake_relay_config where enabled = true and activated_at is not null and endpoint_id = ?", Integer.class, endpoint.getId()));
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where event_type = 'INTAKE_RELAY_ENABLED'", Integer.class));
        page.locator("#relay-toggle").filter(new Locator.FilterOptions().setHasText("Switch the relay off")).waitFor();
    }

    // ------------------------------------------------------------ the whole path

    @Test
    void aReportedStudyBecomesANoticeAndACandidateAPersonReviewsAndCanTurnDownWithoutTouchingTheArchive() throws Exception {
        loginAs("e2e-prism"); // the Prism team member exists in the directory, so the default route can tell them
        archive.respond(request -> request.query() != null && request.query().contains("StudyInstanceUID=" + STUDY) ? Response.json(studyJson()) : Response.status(204));
        switchOn(10);

        assertEquals(202, post(TOKEN, event("w1", STUDY + ".1")).statusCode());
        assertEquals(202, post(TOKEN, event("w2", STUDY + ".1")).statusCode()); // another image of the same series: still one study

        // within the settling window nothing has been announced
        assertEquals(0, jdbc.queryForObject("select count(*) from notification where category = 'STUDY_RECEIVED'", Integer.class));

        // once it settles (job every 5 s in these tests) the Prism team is told, once, with a normal severity and no patient detail
        long deadline = System.currentTimeMillis() + 90_000;

        while (System.currentTimeMillis() < deadline
                && jdbc.queryForObject("select count(*) from notification where category = 'STUDY_RECEIVED'", Integer.class) == 0) {
            Thread.sleep(1000);
        }

        var notice = jdbc.queryForMap("select id, severity, title, body, study_id, dedupe_key from notification where category = 'STUDY_RECEIVED'");

        assertEquals("NORMAL", notice.get("severity"));
        assertEquals("A new study was received", notice.get("title"));
        assertFalse((notice.get("title") + " " + notice.get("body")).toUpperCase().contains("TEST"), "no patient detail");
        assertTrue(notice.get("dedupe_key").toString().endsWith(":INITIAL"));
        assertEquals(1, jdbc.queryForObject("select count(*) from user_notification where notification_id = ? and recipient_user_id = ?", Integer.class, notice.get("id"),
                E2eSecurityConfiguration.subjectOf("e2e-prism")));
        assertEquals(1, jdbc.queryForObject("select count(*) from notification where category = 'STUDY_RECEIVED'", Integer.class), "one notice, not one per image");

        // no second, generic notice about the same study (needs review / no matching case)
        assertEquals(0, jdbc.queryForObject("select count(*) from notification where category = 'INCOMING_STUDY_REVIEW' and study_id = ?", Integer.class, notice.get("study_id")));

        // clicking it opens the intake candidate in Upcoming, with how it arrived
        Page page = loginAs("e2e-prism");
        page.navigate(url("/notifications"));
        page.locator(".notification-cell[data-notification-id='" + notice.get("id") + "']").click();
        page.waitForURL(Pattern.compile(".*/upcoming\\?study=.*"));
        Locator d = dialog(page);
        d.locator("#relay-arrival").waitFor();

        String text = d.innerText();

        assertTrue(text.contains("BMS_CACHE relay") && text.contains("CT_MOCK"), text);
        assertTrue(text.contains("does not mean every image arrived"), "settled is not complete");
        assertTrue(text.contains("TEST-RELAY-E2E"), "the details came from the archive lookup");
        assertEquals("UNMATCHED", jdbc.queryForObject("select review_status from discovered_study where study_instance_uid = ?", String.class, STUDY));
        assertEquals(0, jdbc.queryForObject("select count(*) from case_record where study_instance_uid = ?", Integer.class, STUDY), "no patient record was made");

        // turn it down: it leaves intake, nothing is changed in the archive, it is audited
        button(d, "Dismiss…").click();
        Locator reason = page.locator("vaadin-dialog-overlay[opened]").filter(new Locator.FilterOptions().setHasText("Dismiss study"));
        reason.locator("textarea").fill("Not a Prism study");
        button(reason, "Confirm").click();
        page.getByText("Study dismissed.").first().waitFor();

        assertEquals("DISMISSED", jdbc.queryForObject("select review_status from discovered_study where study_instance_uid = ?", String.class, STUDY));
        assertTrue(archive.requests().stream().allMatch(r -> r.method().equals("GET")), "the archive only ever received queries: " + archive.requests());
        assertTrue(archive.requests().stream().noneMatch(r -> r.path().contains("/retrieve") || r.path().contains("/move") || r.method().equals("DELETE")));

        // a late image of the same series does not announce the dismissed study again
        assertEquals(202, post(TOKEN, event("w3", STUDY + ".1")).statusCode());
    }
}
