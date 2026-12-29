package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * Phase 2.1 stage D in a real browser: orders are placed from Patient Details, fulfilled by Prism (a CD with its tracking, or
 * raw and processed ZIP uploads), shared and completed by BMS, and restricted by role.
 */
class OrdersBrowserTest extends AbstractBrowserTest {

    @BeforeEach
    void clean() {
        jdbc.update("delete from case_secure_share_file");
        jdbc.update("delete from case_secure_share");
        jdbc.update("delete from patient_order_event");
        jdbc.update("delete from patient_order_file");
        jdbc.update("delete from patient_order");
        jdbc.update("delete from patient_file where source = 'Order Upload'");
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
        jdbc.update("delete from audit_event where event_type like 'ORDER_%'");
        jdbc.update("delete from user_notification where notification_id in (select id from notification where category like 'ORDER_%')");
        jdbc.update("delete from notification where category like 'ORDER_%'");
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    /** Opens the patient from Management > Patients and shows its Orders tab. */
    private Page ordersOf(String user, CaseRecordEntity record) {
        Page page = loginAs(user);
        page.navigate(url("/manage/patients"));
        page.getByText(record.getPatientLastName()).first().click();
        page.locator("#orders-tab").waitFor();
        page.locator("#orders-tab").click();
        page.locator("#orders-panel").waitFor();

        return page;
    }

    private void openOrder(Page page, long orderId) {
        page.locator("#orders-grid").waitFor();
        page.locator("#orders-grid").getByText("#" + orderId).first().click();
        page.locator("#order-dialog").waitFor();
    }

    private long seedOrder(CaseRecordEntity record, String type, String status, String claimedBy) {
        Instant now = Instant.now();
        Instant due = now.plusSeconds(86_400);

        jdbc.update("insert into patient_order (version, case_record_id, site_name, order_type, status, requested_by_user_id, requested_by_name, "
                        + "requested_at, request_details, delivery_info, due_at, eligible_at, claimed_by_user_id, claimed_by_name, claimed_at) "
                        + "values (0, ?, 'E2E Site', ?, ?, ?, 'E2E bms', ?, 'Synthetic request', ?, ?, ?, ?, ?, ?)",
                record.getId(), type, status, E2eSecurityConfiguration.subjectOf("e2e-bms"), Timestamp.from(now),
                type.equals("CD") ? "Synthetic delivery destination" : null, Timestamp.from(due), Timestamp.from(now),
                claimedBy == null ? null : E2eSecurityConfiguration.subjectOf(claimedBy), claimedBy == null ? null : "E2E " + claimedBy.substring(4),
                claimedBy == null ? null : Timestamp.from(now));

        long orderId = jdbc.queryForObject("select max(id) from patient_order", Long.class);

        jdbc.update("insert into case_task (version, title, case_record_id, site_name, created_by_name, priority, status, due_at, created_at, updated_at, "
                        + "source_type, source_ref, scope, assigned_team) values (0, ?, ?, 'E2E Site', 'E2E bms', 'URGENT', 'OPEN', ?, now(), now(), 'ORDER', ?, 'TEAM', 'PRISM')",
                "Prepare " + type + " order #" + orderId, record.getId(), Timestamp.from(due), "order:" + orderId + ":fulfil");
        jdbc.update("update patient_order set fulfilment_task_id = (select id from case_task where source_ref = ?) where id = ?",
                "order:" + orderId + ":fulfil", orderId);

        return orderId;
    }

    private static Path zip(Path folder, String name) throws IOException {
        Path file = folder.resolve(name);

        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("scan/001.dcm"));
            zip.write("synthetic image data".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        return file;
    }

    /** Both organizations sign in once so that they exist in the user directory and can be notified. */
    private void registerPeople() {
        loginAs("e2e-bms");
        loginAs("e2e-prism");
    }

    private List<String> recipientsOf(String category) {
        return jdbc.queryForList("select u.recipient_user_id from user_notification u join notification n on n.id = u.notification_id "
                + "where n.category = ? order by 1", String.class, category);
    }

    private String status(long orderId) {
        return jdbc.queryForObject("select status from patient_order where id = ?", String.class, orderId);
    }

    // ------------------------------------------------------------ placing

    @Test
    void bmsPlacesADownloadLinksOrderFromTheOrdersTabOfPatientDetails() {
        CaseRecordEntity record = seedCase("ORD1", PatientStatus.PROCESSED);
        registerPeople();
        Page page = ordersOf("e2e-bms", record);

        page.locator("#add-order").click();
        page.locator("#add-order-dialog").waitFor();

        assertTrue(page.locator("#order-due-preview").innerText().contains("Prism will have it ready by"), "the deadline is shown before the order is placed");

        page.locator("#order-details textarea").fill("Synthetic request for raw and processed data");
        page.locator("#place-order").click();
        page.getByText("placed. Prism will have it ready by").first().waitFor();

        assertEquals(1, jdbc.queryForObject("select count(*) from patient_order where case_record_id = ? and order_type = 'LINKS' and status = 'REQUESTED'",
                Integer.class, record.getId()));
        assertEquals(E2eSecurityConfiguration.subjectOf("e2e-bms"),
                jdbc.queryForObject("select requested_by_user_id from patient_order where case_record_id = ?", String.class, record.getId()));
        assertEquals(1, jdbc.queryForObject("select count(*) from case_task where source_type = 'ORDER' and assigned_team = 'PRISM' and priority = 'URGENT'", Integer.class),
                "Prism gets exactly one urgent team task");

        page.waitForCondition(() -> "1".equals(page.locator("#orders-grid").getAttribute("data-rows")));
        assertTrue(page.locator("#orders-grid").innerText().contains("Requested"));

        // notification failures are logged and swallowed by design, so check on the real database that Prism was told, generically
        assertTrue(recipientsOf("ORDER_CREATED").contains(E2eSecurityConfiguration.subjectOf("e2e-prism")), "the Prism team is told");
        assertFalse(recipientsOf("ORDER_CREATED").contains(E2eSecurityConfiguration.subjectOf("e2e-bms")), "the person who placed it is not told of their own action");
        assertEquals("NORMAL", jdbc.queryForObject("select severity from notification where category = 'ORDER_CREATED'", String.class), "a routine new order is not critical");
        assertFalse(jdbc.queryForObject("select title || ' ' || body from notification where category = 'ORDER_CREATED'", String.class).contains("ORD1"),
                "no patient data in the text");
    }

    @Test
    void aCdOrderNeedsADeliveryDestination() {
        CaseRecordEntity record = seedCase("ORD2", PatientStatus.PROCESSED);
        Page page = ordersOf("e2e-bms", record);

        page.locator("#add-order").click();
        page.locator("#order-type").getByText("A CD").click();
        page.locator("#order-delivery").waitFor();
        page.locator("#place-order").click();

        page.getByText("Say where the CD should be sent.").first().waitFor();
        assertEquals(0, jdbc.queryForObject("select count(*) from patient_order where case_record_id = ?", Integer.class, record.getId()));

        page.locator("#order-delivery textarea").fill("Synthetic address, Synthetic City");
        page.locator("#place-order").click();
        page.getByText("placed. Prism will have it ready by").first().waitFor();

        assertEquals("CD", jdbc.queryForObject("select order_type from patient_order where case_record_id = ?", String.class, record.getId()));
    }

    // ------------------------------------------------------------ Prism fulfils a LINKS order

    @Test
    void prismClaimsUploadsARawAndAProcessedZipAndSendsTheOrderToBms(@org.junit.jupiter.api.io.TempDir Path temp) throws IOException {
        CaseRecordEntity record = seedCase("ORD3", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "LINKS", "REQUESTED", null);

        Page page = ordersOf("e2e-prism", record);
        assertEquals(0, page.locator("#add-order:visible").count(), "Prism does not place orders");

        openOrder(page, orderId);
        page.locator("#order-claim").click();
        page.getByText("The order is assigned to you.").first().waitFor();
        page.locator("#order-submit").waitFor();

        assertEquals("IN_PROGRESS", status(orderId));
        assertEquals(E2eSecurityConfiguration.subjectOf("e2e-prism"),
                jdbc.queryForObject("select assignee_user_id from case_task where source_ref = ?", String.class, "order:" + orderId + ":fulfil"),
                "the task is held by whoever claimed the order");

        // sending without files is refused with the reason
        page.locator("#order-submit").click();
        page.getByText("Upload the raw and the processed ZIP before sending the order to BMS.").first().waitFor();
        assertEquals("IN_PROGRESS", status(orderId));

        page.locator("#upload-raw input[type=file]").setInputFiles(zip(temp, "raw.zip"));
        page.getByText("Raw data ZIP added.").first().waitFor();
        page.locator("#upload-processed input[type=file]").setInputFiles(zip(temp, "processed.zip"));
        page.getByText("Processed data ZIP added.").first().waitFor();

        assertEquals(2, jdbc.queryForObject("select count(*) from patient_order_file where order_id = ? and purged_at is null", Integer.class, orderId));

        List<String> stored = jdbc.queryForList("select pf.storage_path from patient_file pf join patient_order_file f on f.patient_file_id = pf.id "
                + "where f.order_id = ?", String.class, orderId);

        assertEquals(2, stored.size());
        stored.forEach(p -> assertTrue(Files.isRegularFile(Path.of(p)), "the ZIP is in the secure storage folder"));
        assertEquals(2, jdbc.queryForObject("select count(*) from patient_file where source = 'Order Upload' and content_type = 'application/zip'", Integer.class));

        page.locator("#order-submit").click();
        page.getByText("The order was sent to BMS.").first().waitFor();

        assertEquals("READY_FOR_BMS", status(orderId));
        assertEquals("COMPLETED", jdbc.queryForObject("select status from case_task where source_ref = ?", String.class, "order:" + orderId + ":fulfil"));
        assertEquals(1, jdbc.queryForObject("select count(*) from case_task where source_ref = ? and assigned_team = 'BMS' and status = 'OPEN'",
                Integer.class, "order:" + orderId + ":review"), "BMS now has its own task");
        assertNotNull(jdbc.queryForObject("select ready_at from patient_order where id = ?", Timestamp.class, orderId));
    }

    @Test
    void aZipThatIsNotAZipIsRefusedInTheBrowserToo(@org.junit.jupiter.api.io.TempDir Path temp) throws IOException {
        CaseRecordEntity record = seedCase("ORD4", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "LINKS", "IN_PROGRESS", "e2e-prism");

        Page page = ordersOf("e2e-prism", record);
        openOrder(page, orderId);

        Path fake = temp.resolve("fake.zip");
        Files.writeString(fake, "this is not an archive");
        page.locator("#upload-raw input[type=file]").setInputFiles(fake);
        page.getByText("The file is not a ZIP archive.").first().waitFor();

        assertEquals(0, jdbc.queryForObject("select count(*) from patient_order_file where order_id = ?", Integer.class, orderId));
    }

    // ------------------------------------------------------------ a CD

    @Test
    void aCdNeedsItsTrackingBeforeItGoesToBmsAndBmsThenCompletesIt() {
        CaseRecordEntity record = seedCase("ORD5", PatientStatus.PROCESSED);
        registerPeople();
        long orderId = seedOrder(record, "CD", "IN_PROGRESS", "e2e-prism");

        Page prism = ordersOf("e2e-prism", record);
        openOrder(prism, orderId);

        prism.locator("#order-submit").click();
        prism.getByText("Enter the carrier and the tracking number.").first().waitFor();
        assertEquals("IN_PROGRESS", status(orderId));

        prism.locator("#shipment-carrier input").fill("Synthetic Carrier");
        prism.locator("#shipment-tracking input").fill("TRACK-0001");
        prism.locator("#order-save-shipment").click();
        prism.getByText("Shipment saved.").first().waitFor();

        assertEquals("TRACK-0001", jdbc.queryForObject("select tracking_number from patient_order where id = ?", String.class, orderId));

        prism.locator("#order-submit").click();
        prism.getByText("The order was sent to BMS.").first().waitFor();
        assertEquals("READY_FOR_BMS", status(orderId));

        Page bms = ordersOf("e2e-bms", record);
        openOrder(bms, orderId);
        assertTrue(bms.locator("#order-dialog").innerText().contains("TRACK-0001"), "BMS sees the tracking number");
        assertEquals(0, bms.locator("#order-claim").count(), "BMS does not fulfil");

        bms.locator("#order-complete").click();
        bms.getByText("Order completed.").first().waitFor();

        assertEquals("COMPLETED", status(orderId));
        assertEquals("e2e-bms", jdbc.queryForObject("select completed_by_name from patient_order where id = ?", String.class, orderId));
        assertEquals("COMPLETED", jdbc.queryForObject("select status from case_task where source_ref = ?", String.class, "order:" + orderId + ":review"));
        assertEquals(0, bms.locator("#order-complete").count(), "nothing is left to do");

        assertTrue(recipientsOf("ORDER_READY_FOR_BMS").contains(E2eSecurityConfiguration.subjectOf("e2e-bms")), "BMS is told when Prism hands the order over");
        assertFalse(recipientsOf("ORDER_READY_FOR_BMS").contains(E2eSecurityConfiguration.subjectOf("e2e-prism")), "not the person who handed it over");
        assertTrue(recipientsOf("ORDER_COMPLETED").contains(E2eSecurityConfiguration.subjectOf("e2e-prism")), "and Prism when BMS completes it");
        assertFalse(recipientsOf("ORDER_COMPLETED").contains(E2eSecurityConfiguration.subjectOf("e2e-bms")), "not the person who completed it");
    }

    // ------------------------------------------------------------ BMS shares

    private void readyLinksOrderWithFiles(CaseRecordEntity record, long orderId, Path folder) throws IOException {
        for (String kind : List.of("RAW", "PROCESSED")) {
            Path file = zip(folder, kind.toLowerCase() + ".zip");

            jdbc.update("insert into patient_file (case_record_id, file_name, original_file_name, file_type, source, content_type, file_size, storage_path, "
                            + "file_date, created_at) values (?, ?, ?, 'Archive', 'Order Upload', 'application/zip', ?, ?, current_date, now())",
                    record.getId(), file.getFileName().toString(), kind.toLowerCase() + ".zip", Files.size(file), file.toString());
            jdbc.update("insert into patient_order_file (order_id, patient_file_id, kind, uploaded_by, uploaded_at) values (?, "
                            + "(select max(id) from patient_file where case_record_id = ?), ?, 'E2E prism', now())", orderId, record.getId(), kind);
        }

        jdbc.update("update patient_order set status = 'READY_FOR_BMS', ready_at = now(), ready_by_user_id = ?, ready_by_name = 'E2E prism' where id = ?",
                E2eSecurityConfiguration.subjectOf("e2e-prism"), orderId);
    }

    @Test
    void bmsSharesTheFilesOfAHandedOverOrderThroughTheExistingSecureShare(@org.junit.jupiter.api.io.TempDir Path temp) throws IOException {
        CaseRecordEntity record = seedCase("ORD6", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "LINKS", "IN_PROGRESS", "e2e-prism");
        readyLinksOrderWithFiles(record, orderId, temp);

        Page page = ordersOf("e2e-bms", record);
        openOrder(page, orderId);

        assertEquals(2, page.locator("#order-dialog .order-file-download").count(), "BMS can download both files now");

        page.locator("#order-share").click();
        page.locator("#order-share-dialog").waitFor();
        page.locator("#share-recipient-name input").fill("Synthetic Recipient");
        page.locator("#share-recipient-email input").fill("recipient@example.invalid");
        page.locator("#share-create").click();
        page.getByText("The secure link was emailed to the recipient.").first().waitFor();

        assertEquals(1, jdbc.queryForObject("select count(*) from case_secure_share where created_by = 'e2e-bms' and revoked_at is null", Integer.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from case_secure_share_file", Integer.class));
        verify(emailService, atLeastOnce()).sendSecureShareLink(anyString(), anyString(), anyString(), any());

        // the share is listed with the order and can be revoked by the person who made it
        page.locator("#order-shares").waitFor();
        button(page.locator("#order-shares"), "Revoke").click();
        page.getByText("Secure share revoked.").first().waitFor();

        assertEquals(1, jdbc.queryForObject("select count(*) from case_secure_share where revoked_at is not null", Integer.class));
    }

    // ------------------------------------------------------------ files are not public

    @Test
    void theZipFilesFollowTheOrdersRulesAndEveryDownloadIsAudited(@org.junit.jupiter.api.io.TempDir Path temp) throws IOException {
        CaseRecordEntity record = seedCase("ORD7", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "LINKS", "IN_PROGRESS", "e2e-prism");
        readyLinksOrderWithFiles(record, orderId, temp);
        jdbc.update("update patient_order set status = 'IN_PROGRESS', ready_at = null where id = ?", orderId);

        long fileId = jdbc.queryForObject("select patient_file_id from patient_order_file where order_id = ? and kind = 'RAW'", Long.class, orderId);
        String download = url("/patient-files/" + fileId + "/download");

        Page bms = loginAs("e2e-bms");
        assertEquals(403, bms.context().request().get(download).status(), "BMS does not get files Prism is still preparing");

        Page prism = loginAs("e2e-prism");
        assertEquals(200, prism.context().request().get(download).status());
        assertEquals(404, prism.context().request().get(url("/patient-files/" + fileId + "/view")).status(), "never shown inline");

        jdbc.update("update patient_order set status = 'READY_FOR_BMS', ready_at = now() where id = ?", orderId);
        assertEquals(200, bms.context().request().get(download).status(), "BMS gets them once the order is handed over");

        Page nobody = loginAs("e2e-norole");
        assertEquals(403, nobody.context().request().get(download).status());

        assertEquals(2, jdbc.queryForObject("select count(*) from audit_event where event_type = 'ORDER_FILE_DOWNLOADED'", Integer.class),
                "the two allowed downloads are in the audit, the refused ones are not downloads");
        assertFalse(jdbc.queryForList("select message from audit_event where event_type = 'ORDER_FILE_DOWNLOADED'", String.class).stream()
                .anyMatch(m -> m.contains("raw.zip")), "no file name in the audit line");
    }

    // ------------------------------------------------------------ roles

    @Test
    void aViewerSeesOrdersButIsOfferedNoAction() {
        CaseRecordEntity record = seedCase("ORD8", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "LINKS", "REQUESTED", null);

        Page page = ordersOf("e2e-viewer", record);

        assertEquals(0, page.locator("#add-order:visible").count());

        openOrder(page, orderId);

        assertEquals(0, page.locator("#order-claim").count());
        assertEquals(0, page.locator("#order-cancel").count());
        assertTrue(page.locator("#order-dialog").innerText().contains("Synthetic request"));
    }

    @Test
    void onlyThePersonWhoPlacedAnOrderOrAnAdministratorIsOfferedCancel() {
        CaseRecordEntity record = seedCase("ORD9", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "LINKS", "REQUESTED", null);

        Page prism = ordersOf("e2e-prism", record);
        openOrder(prism, orderId);
        assertEquals(0, prism.locator("#order-cancel").count(), "Prism does not cancel BMS's orders");

        Page bms = ordersOf("e2e-bms", record);
        openOrder(bms, orderId);
        bms.locator("#order-cancel").click();
        bms.locator("#order-reason textarea").fill("ordered by mistake");
        bms.locator("#order-reason-confirm").click();
        bms.getByText("Order cancelled.").first().waitFor();

        assertEquals("CANCELLED", status(orderId));
        assertEquals("CANCELED", jdbc.queryForObject("select status from case_task where source_ref = ?", String.class, "order:" + orderId + ":fulfil"));
    }

    @Test
    void blockingAnOrderNeedsAReasonAndShowsItAndUnblockingContinues() {
        CaseRecordEntity record = seedCase("ORD10", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "LINKS", "IN_PROGRESS", "e2e-prism");

        Page page = ordersOf("e2e-prism", record);
        openOrder(page, orderId);

        page.locator("#order-block").click();
        page.locator("#order-issue-confirm").click();
        page.getByText("Describe the issue.").first().waitFor();
        assertEquals("IN_PROGRESS", status(orderId));

        page.locator("#order-issue textarea").fill("waiting for the study to finish transferring");
        page.locator("#order-issue-confirm").click();
        page.getByText("The issue was reported.").first().waitFor();

        assertEquals("BLOCKED", status(orderId));
        assertTrue(page.locator("#order-blocked-reason").innerText().contains("waiting for the study to finish transferring"));
        assertEquals("BLOCKED", jdbc.queryForObject("select status from case_task where source_ref = ?", String.class, "order:" + orderId + ":fulfil"));

        page.locator("#order-unblock").click();
        page.getByText("The issue is resolved.").first().waitFor();
        assertEquals("IN_PROGRESS", status(orderId));
    }

    // ------------------------------------------------------------ 10162026 post-verification: the action bar and the CD form

    private static List<String> actionLabels(Page page) {
        return page.locator("#order-actions vaadin-button").allInnerTexts().stream().map(String::trim).toList();
    }

    @Test
    void theActionsAreNamedForWhatPeopleDoAndTheOldNamesAreGone() {
        CaseRecordEntity record = seedCase("ORD13", PatientStatus.PROCESSED);
        long requested = seedOrder(record, "LINKS", "REQUESTED", null);
        long working = seedOrder(record, "CD", "IN_PROGRESS", "e2e-prism");

        Page prism = ordersOf("e2e-prism", record);
        openOrder(prism, requested);
        assertEquals(List.of("Assign to Me", "Report Issue"), actionLabels(prism));

        Page again = ordersOf("e2e-prism", record);
        openOrder(again, working);
        assertEquals(List.of("Submit to BMS", "Release", "Report Issue"), actionLabels(again));

        for (String gone : new String[] {"Claim order", "Block…", "Send to BMS", "Unblock"}) {
            assertFalse(actionLabels(again).contains(gone), gone + " was renamed");
        }

        Page admin = ordersOf("e2e-admin", record);
        openOrder(admin, working);
        assertTrue(actionLabels(admin).containsAll(List.of("Submit to BMS", "Report Issue", "Cancel order…")),
                "cancelling is still there for an administrator: " + actionLabels(admin));
    }

    @Test
    void aCdTypedIntoTheFormIsSubmittedWithOneClickAndBmsGetsTheHandoff() {
        CaseRecordEntity record = seedCase("ORD14", PatientStatus.PROCESSED);
        registerPeople();
        long orderId = seedOrder(record, "CD", "IN_PROGRESS", "e2e-prism");

        Page prism = ordersOf("e2e-prism", record);
        openOrder(prism, orderId);

        prism.locator("#shipment-carrier input").fill("Synthetic Carrier");
        prism.locator("#shipment-tracking input").fill("TRACK-4242");
        prism.locator("#order-submit").click();
        prism.getByText("The order was sent to BMS.").first().waitFor();

        assertEquals("READY_FOR_BMS", status(orderId));
        assertEquals("Synthetic Carrier", jdbc.queryForObject("select carrier from patient_order where id = ?", String.class, orderId));
        assertEquals("TRACK-4242", jdbc.queryForObject("select tracking_number from patient_order where id = ?", String.class, orderId));
        assertNotNull(jdbc.queryForObject("select shipped_on from patient_order where id = ?", java.sql.Date.class, orderId));
        assertEquals("COMPLETED", jdbc.queryForObject("select status from case_task where source_ref = ?", String.class, "order:" + orderId + ":fulfil"));
        assertEquals(1, jdbc.queryForObject("select count(*) from case_task where source_ref = ? and assigned_team = 'BMS' and status = 'OPEN'",
                Integer.class, "order:" + orderId + ":review"), "BMS has its own task");
        assertTrue(recipientsOf("ORDER_READY_FOR_BMS").contains(E2eSecurityConfiguration.subjectOf("e2e-bms")), "and is told");

        Page bms = ordersOf("e2e-bms", record);
        openOrder(bms, orderId);
        assertTrue(bms.locator("#order-dialog").innerText().contains("TRACK-4242"));
    }

    @Test
    void aRefusedSubmitKeepsEverythingThatWasTyped() {
        CaseRecordEntity record = seedCase("ORD15", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "CD", "IN_PROGRESS", "e2e-prism");

        Page prism = ordersOf("e2e-prism", record);
        openOrder(prism, orderId);

        prism.locator("#shipment-carrier input").fill("Synthetic Carrier");
        prism.locator("#shipment-notes textarea").fill("handle with care");
        prism.locator("#order-submit").click();
        prism.getByText("Enter the carrier and the tracking number.").first().waitFor();

        assertEquals("IN_PROGRESS", status(orderId));
        assertNull(jdbc.queryForObject("select carrier from patient_order where id = ?", String.class, orderId), "a refused submit stores nothing");
        assertEquals("Synthetic Carrier", prism.locator("#shipment-carrier input").inputValue(), "the carrier is still in the form");
        assertEquals("handle with care", prism.locator("#shipment-notes textarea").inputValue(), "so are the notes");
        assertEquals("", prism.locator("#shipment-tracking input").inputValue());

        // completing the form and trying again goes through
        prism.locator("#shipment-tracking input").fill("TRACK-5");
        prism.locator("#order-submit").click();
        prism.getByText("The order was sent to BMS.").first().waitFor();

        assertEquals("READY_FOR_BMS", status(orderId));
        assertEquals("Synthetic Carrier", jdbc.queryForObject("select carrier from patient_order where id = ?", String.class, orderId));
    }

    @Test
    void savingTheShipmentFirstStillWorksAndItsRefusalAlsoKeepsTheForm() {
        CaseRecordEntity record = seedCase("ORD16", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "CD", "IN_PROGRESS", "e2e-prism");

        Page prism = ordersOf("e2e-prism", record);
        openOrder(prism, orderId);

        prism.locator("#shipment-tracking input").fill("TRACK-ONLY");
        prism.locator("#order-save-shipment").click();
        prism.getByText("Enter the carrier and the tracking number.").first().waitFor();
        assertEquals("TRACK-ONLY", prism.locator("#shipment-tracking input").inputValue());

        prism.locator("#shipment-carrier input").fill("Synthetic Carrier");
        prism.locator("#order-save-shipment").click();
        prism.getByText("Shipment saved.").first().waitFor();
        assertEquals("TRACK-ONLY", jdbc.queryForObject("select tracking_number from patient_order where id = ?", String.class, orderId));
        assertEquals("IN_PROGRESS", status(orderId));
    }

    // ------------------------------------------------------------ the generated task

    @Test
    void theGeneratedTaskAppearsInTasksButIsOnlyWorkedFromItsOrder() {
        CaseRecordEntity record = seedCase("ORD11", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "LINKS", "REQUESTED", null);

        Page page = loginAs("e2e-prism");
        page.navigate(url("/tasks?scope=team"));
        page.locator("#tasks-scope").waitFor();
        page.getByText("Prepare LINKS order #" + orderId).first().waitFor();
        // the row opens the order itself now (see DeepLinkBrowserTest); the task's own page is behind Details
        page.locator(".task-details[aria-label='Task details: Prepare LINKS order #" + orderId + "']").click();

        page.locator("#task-follows-order").waitFor();
        assertTrue(overlay(page).innerText().contains("open the patient"), "it says where to work on it");
        assertTrue(button(overlay(page), "Save changes").isDisabled(), "no changing it from here");
        assertTrue(button(overlay(page), "Claim").isDisabled(), "and no claiming it from here");
    }

    // ------------------------------------------------------------ dark mode

    /** WCAG contrast ratio between an element's text colour and its own background, read from the browser. */
    private static double contrast(Page page, String selector) {
        return ((Number) page.evaluate("""
                (selector) => {
                  const cs = getComputedStyle(document.querySelector(selector));
                  const parse = c => c.match(/[\\d.]+/g).map(Number);
                  const channel = v => { v /= 255; return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); };
                  const lum = ([r, g, b]) => 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
                  const a = lum(parse(cs.color)), b = lum(parse(cs.backgroundColor));
                  return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
                }
                """, selector)).doubleValue();
    }

    private static double backgroundLuminance(Page page, String selector) {
        return ((Number) page.evaluate("""
                (selector) => {
                  const [r, g, b] = getComputedStyle(document.querySelector(selector)).backgroundColor.match(/[\\d.]+/g).map(Number);
                  return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
                }
                """, selector)).doubleValue();
    }

    /** Luminance (0 to 1) of the surface of the open dialog, read from the overlay part the browser really paints. */
    private static double dialogSurfaceLuminance(Page page) {
        return ((Number) page.evaluate("""
                () => {
                  const overlay = [...document.querySelectorAll('vaadin-dialog-overlay[opened]')].pop();
                  const [r, g, b] = getComputedStyle(overlay.shadowRoot.querySelector('[part=overlay]')).backgroundColor.match(/[\\d.]+/g).map(Number);
                  return (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255;
                }
                """)).doubleValue();
    }

    /** Contrast ratio of an element's text colour against the surface of the open dialog it is in. */
    private static double contrastOnDialog(Page page, String selector) {
        return ((Number) page.evaluate("""
                (selector) => {
                  const overlay = [...document.querySelectorAll('vaadin-dialog-overlay[opened]')].pop();
                  const parse = c => c.match(/[\\d.]+/g).map(Number);
                  const channel = v => { v /= 255; return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); };
                  const lum = ([r, g, b]) => 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b);
                  const a = lum(parse(getComputedStyle(document.querySelector(selector)).color));
                  const b = lum(parse(getComputedStyle(overlay.shadowRoot.querySelector('[part=overlay]')).backgroundColor));
                  return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
                }
                """, selector)).doubleValue();
    }

    @Test
    void theOrderDialogAndTheReportIssueDialogAreReadableInDarkMode() {
        CaseRecordEntity record = seedCase("ORD17", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "CD", "IN_PROGRESS", "e2e-prism");

        Page page = loginAs("e2e-prism");
        page.evaluate("localStorage.setItem('prism-theme','dark')");
        page.navigate(url("/manage/patients"));
        page.waitForCondition(() -> "dark".equals(page.evaluate("document.documentElement.getAttribute('theme')")));
        page.getByText(record.getPatientLastName()).first().click();
        page.locator("#orders-tab").click();
        openOrder(page, orderId);

        assertTrue(dialogSurfaceLuminance(page) < 0.25, "the order dialog is dark: " + dialogSurfaceLuminance(page));
        assertTrue(contrastOnDialog(page, "#order-dialog") >= 4.5, "its text is readable: " + contrastOnDialog(page, "#order-dialog"));
        assertTrue(contrast(page, "#order-submit") >= 4.5, "the primary action is readable: " + contrast(page, "#order-submit"));

        page.locator("#order-block").click();
        page.locator("#order-issue").waitFor();

        assertTrue(dialogSurfaceLuminance(page) < 0.25, "so is the issue dialog: " + dialogSurfaceLuminance(page));
        assertTrue(contrastOnDialog(page, "#order-issue-note") >= 4.5, "and its explanation: " + contrastOnDialog(page, "#order-issue-note"));
        assertTrue(contrast(page, "#order-issue-confirm") >= 4.5, "and its action: " + contrast(page, "#order-issue-confirm"));
    }

    @Test
    void theBlockedBannerAndTheTaskNoteAreReadableInDarkMode() {
        CaseRecordEntity record = seedCase("ORD12", PatientStatus.PROCESSED);
        long orderId = seedOrder(record, "LINKS", "IN_PROGRESS", "e2e-prism");
        jdbc.update("update patient_order set status = 'BLOCKED', blocked_reason = 'waiting for the study', blocked_at = now() where id = ?", orderId);

        Page page = loginAs("e2e-prism");
        page.evaluate("localStorage.setItem('prism-theme','dark')");
        page.navigate(url("/manage/patients"));
        page.waitForCondition(() -> "dark".equals(page.evaluate("document.documentElement.getAttribute('theme')")));
        page.getByText(record.getPatientLastName()).first().click();
        page.locator("#orders-tab").click();
        openOrder(page, orderId);

        page.locator("#order-blocked-reason").waitFor();

        assertTrue(backgroundLuminance(page, "#order-blocked-reason") < 0.25, "the banner uses the dark card surface, not a light fallback colour");
        assertTrue(contrast(page, "#order-blocked-reason") >= 4.5, "its text is readable on it: " + contrast(page, "#order-blocked-reason"));

        page.navigate(url("/tasks?scope=team"));
        page.locator("#tasks-scope").waitFor();
        page.locator(".task-details[aria-label='Task details: Prepare LINKS order #" + orderId + "']").click();
        page.locator("#task-follows-order").waitFor();

        assertTrue(backgroundLuminance(page, "#task-follows-order") < 0.25, "the note uses the dark card surface");
        assertTrue(contrast(page, "#task-follows-order") >= 4.5, "its text is readable on it: " + contrast(page, "#task-follows-order"));
    }
}
