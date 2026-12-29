package com.bms.processing.service.order;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.model.OrderFileKind;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.model.OrderType;
import com.bms.processing.model.TaskPriority;
import com.bms.processing.model.TaskScope;
import com.bms.processing.model.TaskSource;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseTaskRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.order.OrderEvents.Kind;
import com.bms.processing.service.order.OrderEvents.OrderChanged;
import com.bms.processing.service.order.PatientOrderService.NewOrder;
import com.bms.processing.service.order.PatientOrderService.Shipment;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The order lifecycle and who may do what, through the real method-security interceptors. Times are Central: October 2026 is
 * daylight time (UTC-5), and Columbus Day (12 October) is a federal holiday, so the examples use the following weeks.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@RecordApplicationEvents
@Import({PatientOrderService.class, OrderTasks.class, OrderShareRevoker.class, CaseRecordService.class, CaseIssueService.class,
        AuditEventService.class, CurrentUserService.class, AccessPolicy.class, PatientOrderServiceTest.Config.class})
class PatientOrderServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-19T15:00:00Z"));
        }
    }

    /** Monday 19 October 2026, 10:00 Central. */
    private static final Instant MONDAY_10AM = Instant.parse("2026-10-19T15:00:00Z");

    private static final String DETAIL = "SENTINEL-REQUEST-DETAIL";
    private static final String DELIVERY = "SENTINEL-DELIVERY-ADDRESS";
    private static final String REASON = "SENTINEL-REASON-TEXT";

    @Autowired PatientOrderService service;
    @Autowired OrderTasks orderTasks;
    @Autowired PatientOrderRepository orders;
    @Autowired PatientOrderFileRepository orderFiles;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseTaskRepository tasks;
    @Autowired AuditEventRepository audit;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;
    @Autowired ApplicationEvents events;
    @Autowired PlatformTransactionManager transactionManager;

    @MockitoBean NotificationService notificationService;

    private Long caseId;

    @BeforeEach
    void setUp() {
        clock.set(MONDAY_10AM);
        caseId = cases.save(SyntheticData.adultCase("ORD1")).getId();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        jdbc.update("delete from patient_order_event");
        jdbc.update("delete from patient_order_file");
        jdbc.update("delete from patient_order");
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");
    }

    // ------------------------------------------------------------ people

    private static void as(String name, String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(name, "n/a", authorities));
    }

    private static void bms() {
        as("bms-one", "GROUP_BMS");
    }

    private static void prism() {
        as("prism-one", "ROLE_USER", "GROUP_PRISM");
    }

    private static void otherPrism() {
        as("prism-two", "ROLE_USER", "GROUP_PRISM");
    }

    private static void admin() {
        as("boss", "ROLE_ADMIN", "ROLE_USER");
    }

    private PatientOrderEntity placeCd() {
        bms();

        return service.create(new NewOrder(caseId, OrderType.CD, DETAIL, DELIVERY));
    }

    private PatientOrderEntity placeLinks() {
        bms();

        return service.create(new NewOrder(caseId, OrderType.LINKS, DETAIL, null));
    }

    private PatientOrderEntity fresh(PatientOrderEntity order) {
        return orders.findById(order.getId()).orElseThrow();
    }

    private PatientOrderEntity claimed(PatientOrderEntity order) {
        prism();

        return service.claim(order.getId(), fresh(order).getVersion());
    }

    private void addFile(PatientOrderEntity order, OrderFileKind kind, Long patientFileId, boolean purged) {
        PatientOrderFileEntity f = new PatientOrderFileEntity();
        f.setOrderId(order.getId());
        f.setPatientFileId(patientFileId);
        f.setKind(kind);
        f.setUploadedAt(Instant.parse("2026-10-19T15:00:00Z"));
        f.setPurgedAt(purged ? Instant.parse("2026-10-20T15:00:00Z") : null);
        orderFiles.save(f);
    }

    // ------------------------------------------------------------ placing an order

    @Test
    void anOrderPlacedMondayMorningIsDueTuesdayAtSixInTheEvening() {
        PatientOrderEntity order = placeCd();

        assertEquals(OrderStatus.REQUESTED, order.getStatus());
        assertEquals(MONDAY_10AM, order.getEligibleAt());
        assertEquals(Instant.parse("2026-10-20T23:00:00Z"), order.getDueAt(), "Tuesday 6 PM Central");
        assertEquals("bms-one", order.getRequestedByUserId());
        assertEquals("Test Site", order.getSiteName());
    }

    @Test
    void anOrderPlacedFridayEveningIsDueTuesdayBecauseItBecomesEligibleMonday() {
        clock.set(Instant.parse("2026-10-24T00:00:00Z")); // Friday 23 October, 7 PM Central

        PatientOrderEntity order = placeLinks();

        assertEquals(Instant.parse("2026-10-26T13:00:00Z"), order.getEligibleAt(), "Monday 8 AM Central");
        assertEquals(Instant.parse("2026-10-27T23:00:00Z"), order.getDueAt(), "Tuesday 6 PM Central");
    }

    @Test
    void creatingAnOrderMakesExactlyOneUrgentFulfilmentTaskForPrism() {
        PatientOrderEntity order = placeCd();

        List<CaseTaskEntity> all = tasks.findAll();

        assertEquals(1, all.size());

        CaseTaskEntity task = all.get(0);

        assertEquals(TaskSource.ORDER, task.getSourceType());
        assertEquals("order:" + order.getId() + ":fulfil", task.getSourceRef());
        assertEquals(TaskScope.TEAM, task.getScope());
        assertEquals("PRISM", task.getAssignedTeam());
        assertEquals(TaskPriority.URGENT, task.getPriority());
        assertEquals(order.getDueAt(), task.getDueAt());
        assertEquals(caseId, task.getCaseRecordId());
        assertEquals(task.getId(), fresh(order).getFulfilmentTaskId());
        assertNull(task.getAssigneeUserId(), "nobody holds it until somebody claims the order");
    }

    @Test
    void creatingAnOrderIsRecordedInTheHistoryTheAuditAndAsAnEventWithoutItsDetails() {
        PatientOrderEntity order = placeCd();

        assertEquals(List.of("CREATED"), service.history(order.getId()).stream().map(e -> e.getEventType()).toList());

        String audited = audit.findAll().stream().map(e -> e.getEventType() + " " + e.getMessage()).reduce("", (a, b) -> a + "\n" + b);

        assertTrue(audited.contains("ORDER_CREATED"));
        assertTrue(audited.contains("Order #" + order.getId()));
        assertFalse(audited.contains(DETAIL) || audited.contains(DELIVERY), "free text never goes into the audit");
        assertFalse(audited.contains("Testpatient"), "no patient name in the order audit line");

        List<OrderChanged> published = events.stream(OrderChanged.class).toList();

        assertEquals(1, published.size());
        assertEquals(Kind.CREATED, published.get(0).kind());
        assertEquals(order.getId(), published.get(0).orderId());
    }

    @Test
    void aCdNeedsADeliveryDestinationButLinksDoNot() {
        bms();

        assertThrows(InvalidWorkflowTransitionException.class, () -> service.create(new NewOrder(caseId, OrderType.CD, DETAIL, "  ")));
        assertEquals(OrderStatus.REQUESTED, service.create(new NewOrder(caseId, OrderType.LINKS, null, null)).getStatus());
        assertNull(orders.findAll().stream().filter(o -> o.getOrderType() == OrderType.LINKS).findFirst().orElseThrow().getDeliveryInfo());
    }

    @Test
    void anOrderForAMissingOrPendingDeletionPatientIsRefused() {
        bms();

        assertThrows(InvalidWorkflowTransitionException.class, () -> service.create(new NewOrder(99_999L, OrderType.LINKS, null, null)));
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.create(new NewOrder(caseId, null, null, null)));

        CaseRecordEntity record = cases.findById(caseId).orElseThrow();
        record.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        cases.save(record);

        assertThrows(InvalidWorkflowTransitionException.class, () -> service.create(new NewOrder(caseId, OrderType.LINKS, null, null)));
    }

    @Test
    void textThatIsTooLongIsRefusedNotCutOff() {
        bms();

        String tooLong = "x".repeat(PatientOrderService.MAX_TEXT + 1);

        assertThrows(InvalidWorkflowTransitionException.class, () -> service.create(new NewOrder(caseId, OrderType.LINKS, tooLong, null)));
    }

    // ------------------------------------------------------------ who may place, claim, complete

    @Test
    void onlyBmsOrAnAdministratorCanPlaceAnOrder() {
        NewOrder request = new NewOrder(caseId, OrderType.LINKS, null, null);

        prism();
        assertThrows(AccessDeniedException.class, () -> service.create(request));

        as("viewer", "ROLE_VIEWER");
        assertThrows(AccessDeniedException.class, () -> service.create(request));

        as("sysadmin", "ROLE_SYSTEM_ADMIN");
        assertThrows(AccessDeniedException.class, () -> service.create(request), "SYSTEM_ADMIN does not imply anything about orders");

        admin();
        assertNotNull(service.create(request));

        bms();
        assertNotNull(service.create(request));
    }

    @Test
    void anAccountWithBothAdminAndSystemAdminKeepsTheAdministratorsRights() {
        as("both", "ROLE_ADMIN", "ROLE_SYSTEM_ADMIN");

        assertNotNull(service.create(new NewOrder(caseId, OrderType.LINKS, null, null)));
    }

    @Test
    void onlyReadersSeeOrdersAndTheirHistory() {
        PatientOrderEntity order = placeCd();

        as("viewer", "ROLE_VIEWER");
        assertEquals(1, service.forCase(caseId).size());
        assertEquals(1, service.history(order.getId()).size());

        as("sysadmin", "ROLE_SYSTEM_ADMIN");
        assertThrows(AccessDeniedException.class, () -> service.forCase(caseId));
        assertThrows(AccessDeniedException.class, () -> service.get(order.getId()));
    }

    @Test
    void bmsAndViewersCannotFulfilAnOrder() {
        PatientOrderEntity order = placeCd();
        long version = fresh(order).getVersion();

        bms();
        assertThrows(AccessDeniedException.class, () -> service.claim(order.getId(), version));
        assertThrows(AccessDeniedException.class, () -> service.block(order.getId(), version, REASON));
        assertThrows(AccessDeniedException.class, () -> service.submitToBms(order.getId(), version));

        as("viewer", "ROLE_VIEWER", "GROUP_PRISM");
        assertThrows(AccessDeniedException.class, () -> service.claim(order.getId(), version));

        as("user-without-org", "ROLE_USER");
        assertThrows(AccessDeniedException.class, () -> service.claim(order.getId(), version), "a USER outside Prism does not fulfil");
    }

    // ------------------------------------------------------------ claiming

    @Test
    void claimingMovesTheOrderToInProgressAndAssignsItsTask() {
        PatientOrderEntity order = claimed(placeCd());

        assertEquals(OrderStatus.IN_PROGRESS, order.getStatus());
        assertEquals("prism-one", order.getClaimedByUserId());
        assertEquals(MONDAY_10AM, order.getClaimedAt());

        CaseTaskEntity task = tasks.findById(order.getFulfilmentTaskId()).orElseThrow();

        assertEquals("prism-one", task.getAssigneeUserId());
        assertEquals(TaskStatus.IN_PROGRESS, task.getStatus());
        assertEquals(Kind.CLAIMED, events.stream(OrderChanged.class).reduce((a, b) -> b).orElseThrow().kind());
    }

    @Test
    void anOrderHeldBySomeoneElseCannotBeClaimedAndAStaleScreenIsRefused() {
        PatientOrderEntity placed = placeCd();
        long original = fresh(placed).getVersion();

        claimed(placed);

        otherPrism();
        InvalidWorkflowTransitionException held = assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.claim(placed.getId(), fresh(placed).getVersion()));

        assertTrue(held.getMessage().contains("prism-one"), held.getMessage());
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.claim(placed.getId(), original), "stale version");
    }

    @Test
    void onlyTheHolderOrAnAdministratorCanReleaseAnOrder() {
        PatientOrderEntity order = claimed(placeCd());

        otherPrism();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.release(order.getId(), fresh(order).getVersion()));

        prism();
        PatientOrderEntity released = service.release(order.getId(), fresh(order).getVersion());

        assertEquals(OrderStatus.REQUESTED, released.getStatus());
        assertNull(released.getClaimedByUserId());
        assertNull(tasks.findById(released.getFulfilmentTaskId()).orElseThrow().getAssigneeUserId());
        assertEquals(TaskStatus.OPEN, tasks.findById(released.getFulfilmentTaskId()).orElseThrow().getStatus());

        otherPrism();
        PatientOrderEntity again = service.claim(order.getId(), fresh(order).getVersion());

        admin();
        assertEquals(OrderStatus.REQUESTED, service.release(again.getId(), fresh(again).getVersion()).getStatus(), "an administrator may release anyone's");
    }

    // ------------------------------------------------------------ blocking

    @Test
    void blockingNeedsAReasonAndStopsTheOrderBeingOverdue() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.block(order.getId(), fresh(order).getVersion(), " "));

        PatientOrderEntity blocked = service.block(order.getId(), fresh(order).getVersion(), REASON);

        assertEquals(OrderStatus.BLOCKED, blocked.getStatus());
        assertEquals(REASON, blocked.getBlockedReason());
        assertEquals(TaskStatus.BLOCKED, tasks.findById(blocked.getFulfilmentTaskId()).orElseThrow().getStatus());

        Instant pastDue = blocked.getDueAt().plusSeconds(60);

        assertFalse(blocked.isOverdue(pastDue), "a blocked order is not overdue");
        assertTrue(fresh(placeCd()).isOverdue(pastDue), "a requested order past its deadline is");
    }

    @Test
    void unblockingGoesBackToWhereTheOrderWas() {
        PatientOrderEntity held = claimed(placeCd());

        prism();
        service.block(held.getId(), fresh(held).getVersion(), REASON);

        PatientOrderEntity back = service.unblock(held.getId(), fresh(held).getVersion());

        assertEquals(OrderStatus.IN_PROGRESS, back.getStatus());
        assertNull(back.getBlockedReason());
        assertEquals(TaskStatus.IN_PROGRESS, tasks.findById(back.getFulfilmentTaskId()).orElseThrow().getStatus());

        PatientOrderEntity unclaimed = placeLinks();

        prism();
        service.block(unclaimed.getId(), fresh(unclaimed).getVersion(), REASON);

        assertEquals(OrderStatus.REQUESTED, service.unblock(unclaimed.getId(), fresh(unclaimed).getVersion()).getStatus());
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.unblock(unclaimed.getId(), fresh(unclaimed).getVersion()), "not blocked any more");
    }

    @Test
    void aBlockedOrderCannotBeSentToBmsUntilItIsUnblocked() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        service.block(order.getId(), fresh(order).getVersion(), REASON);

        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(order.getId(), fresh(order).getVersion()));
    }

    // ------------------------------------------------------------ CD

    @Test
    void aCdCannotGoToBmsWithoutACarrierAndATrackingNumber() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(order.getId(), fresh(order).getVersion()));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.saveShipment(order.getId(), fresh(order).getVersion(), new Shipment("FedEx", " ", null, null)));
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.saveShipment(order.getId(), fresh(order).getVersion(), new Shipment(null, "123", null, null)));
    }

    @Test
    void theShipmentIsRecordedOnTheOrderButNotRepeatedInHistoryOrAudit() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        PatientOrderEntity shipped = service.saveShipment(order.getId(), fresh(order).getVersion(),
                new Shipment(" FedEx ", "TRACK-0001", LocalDate.of(2026, 10, 19), "left at front desk"));

        assertEquals("FedEx", shipped.getCarrier());
        assertEquals("TRACK-0001", shipped.getTrackingNumber());
        assertEquals(LocalDate.of(2026, 10, 19), shipped.getShippedOn());
        assertEquals(OrderStatus.IN_PROGRESS, shipped.getStatus(), "recording the shipment does not hand the order over");

        String everywhere = audit.findAll().stream().map(e -> e.getMessage()).reduce("", (a, b) -> a + b)
                + service.history(order.getId()).stream().map(e -> e.getEventType() + e.getNote()).reduce("", (a, b) -> a + b);

        assertFalse(everywhere.contains("TRACK-0001") || everywhere.contains("FedEx"));
    }

    @Test
    void aShipmentNeedsTheOrderToBeClaimedByTheCallerAndIsOnlyForACd() {
        PatientOrderEntity cd = placeCd();
        PatientOrderEntity links = claimed(placeLinks());

        prism();
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.saveShipment(cd.getId(), fresh(cd).getVersion(), new Shipment("UPS", "1Z", null, null)), "not claimed");

        claimed(cd);

        otherPrism();
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.saveShipment(cd.getId(), fresh(cd).getVersion(), new Shipment("UPS", "1Z", null, null)), "someone else's");

        prism();
        assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.saveShipment(links.getId(), fresh(links).getVersion(), new Shipment("UPS", "1Z", null, null)), "links have no shipment");
    }

    @Test
    void sendingACdToBmsStopsPrismsClockCompletesItsTaskAndCreatesBmsTask() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        service.saveShipment(order.getId(), fresh(order).getVersion(), new Shipment("FedEx", "TRACK-0001", null, null));

        clock.set(Instant.parse("2026-10-20T20:00:00Z")); // Tuesday 3 PM, before the 6 PM deadline

        PatientOrderEntity ready = service.submitToBms(order.getId(), fresh(order).getVersion());

        assertEquals(OrderStatus.READY_FOR_BMS, ready.getStatus());
        assertEquals(Instant.parse("2026-10-20T20:00:00Z"), ready.getReadyAt());
        assertEquals("prism-one", ready.getReadyByUserId());
        assertEquals(Boolean.TRUE, ready.prismMetDeadline());
        assertFalse(ready.isOverdue(Instant.parse("2026-10-30T00:00:00Z")), "Prism's clock stopped when it handed the order over");

        CaseTaskEntity fulfil = tasks.findById(ready.getFulfilmentTaskId()).orElseThrow();
        CaseTaskEntity review = tasks.findById(ready.getReviewTaskId()).orElseThrow();

        assertEquals(TaskStatus.COMPLETED, fulfil.getStatus());
        assertEquals("order:" + order.getId() + ":review", review.getSourceRef());
        assertEquals("BMS", review.getAssignedTeam());
        assertEquals(TaskScope.TEAM, review.getScope());
        assertEquals(TaskStatus.OPEN, review.getStatus());
        assertEquals(Kind.READY_FOR_BMS, events.stream(OrderChanged.class).reduce((a, b) -> b).orElseThrow().kind());
    }

    // ------------------------------------------------------------ 10162026: submitting a CD straight from the form

    @Test
    void aCdCanBeSubmittedWithTheShipmentThatWasJustTypedWithoutSavingItFirst() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        clock.set(Instant.parse("2026-10-20T20:00:00Z"));

        PatientOrderEntity ready = service.submitToBms(order.getId(), fresh(order).getVersion(),
                new Shipment("  FedEx ", "TRACK-777", LocalDate.of(2026, 10, 20), "left at the front desk"));

        assertEquals(OrderStatus.READY_FOR_BMS, ready.getStatus());
        assertEquals("FedEx", ready.getCarrier(), "trimmed");
        assertEquals("TRACK-777", ready.getTrackingNumber());
        assertEquals(LocalDate.of(2026, 10, 20), ready.getShippedOn());
        assertEquals("left at the front desk", ready.getShipmentNotes());
        assertEquals("prism-one", ready.getReadyByUserId());
        assertEquals(Boolean.TRUE, ready.prismMetDeadline());

        // the handoff to BMS: Prism's task is closed, BMS has its own, and the change is announced as "ready for BMS"
        assertEquals(TaskStatus.COMPLETED, tasks.findById(ready.getFulfilmentTaskId()).orElseThrow().getStatus());
        CaseTaskEntity review = tasks.findById(ready.getReviewTaskId()).orElseThrow();
        assertEquals("BMS", review.getAssignedTeam());
        assertEquals(TaskStatus.OPEN, review.getStatus());
        assertEquals(Kind.READY_FOR_BMS, events.stream(OrderChanged.class).reduce((a, b) -> b).orElseThrow().kind());
        assertEquals(1, events.stream(OrderChanged.class).filter(e -> e.kind() == Kind.READY_FOR_BMS).count(), "announced once");

        List<String> trail = service.history(order.getId()).stream().map(e -> e.getEventType()).toList();
        assertEquals(List.of("CREATED", "CLAIMED", "SHIPMENT_RECORDED", "READY_FOR_BMS"), trail);
        assertTrue(audit.findAll().stream().anyMatch(a -> "ORDER_SHIPMENT".equals(a.getEventType())));
        assertFalse(audit.findAll().stream().anyMatch(a -> a.getMessage() != null && a.getMessage().contains("TRACK-777")),
                "the tracking number stays on the order, not in the audit text");
    }

    @Test
    void aRefusedSubmitSavesNothingAndLeavesTheOrderWhereItWas() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        long version = fresh(order).getVersion();

        for (Shipment incomplete : new Shipment[] {new Shipment("FedEx", "", null, null), new Shipment("", "TRACK-1", null, null),
                new Shipment("   ", "   ", null, null), new Shipment(null, null, null, null)}) {
            var ex = assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(order.getId(), version, incomplete));
            assertEquals("Enter the carrier and the tracking number.", ex.getMessage());
        }

        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(order.getId(), version, null),
                "no shipment at all is the old behaviour: nothing stored, nothing to send");

        PatientOrderEntity after = fresh(order);
        assertEquals(OrderStatus.IN_PROGRESS, after.getStatus());
        assertNull(after.getCarrier(), "the half-typed form was not stored");
        assertNull(after.getTrackingNumber());
        assertEquals(version, after.getVersion(), "nothing was written");
        assertEquals(List.of("CREATED", "CLAIMED"), service.history(order.getId()).stream().map(e -> e.getEventType()).toList());
    }

    @Test
    void submittingWithAShipmentStillNeedsTheHolderAnOpenVersionAndACdOrder() {
        PatientOrderEntity cd = claimed(placeCd());
        Shipment shipment = new Shipment("FedEx", "TRACK-9", null, null);

        otherPrism();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(cd.getId(), fresh(cd).getVersion(), shipment), "someone else's order");
        assertNull(fresh(cd).getCarrier(), "and their form was not stored either");

        prism();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(cd.getId(), fresh(cd).getVersion() + 5, shipment), "stale version");

        bms();
        assertThrows(AccessDeniedException.class, () -> service.submitToBms(cd.getId(), fresh(cd).getVersion(), shipment), "BMS does not fulfil");

        PatientOrderEntity links = claimed(placeLinks());
        prism();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(links.getId(), fresh(links).getVersion(), shipment),
                "download links have no shipment");
        assertEquals(OrderStatus.IN_PROGRESS, fresh(links).getStatus());
    }

    @Test
    void anOrderThatIsBlockedCannotBeSubmittedEvenWithACompleteShipment() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        service.block(order.getId(), fresh(order).getVersion(), "waiting for the address");

        var ex = assertThrows(InvalidWorkflowTransitionException.class,
                () -> service.submitToBms(order.getId(), fresh(order).getVersion(), new Shipment("FedEx", "TRACK-3", null, null)));

        assertTrue(ex.getMessage().contains("Resolve the issue"), ex.getMessage());
        assertNull(fresh(order).getTrackingNumber(), "the shipment was not stored on a blocked order");
    }

    @Test
    void handingOverAfterTheDeadlineIsRecordedAsMissed() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        service.saveShipment(order.getId(), fresh(order).getVersion(), new Shipment("FedEx", "T-1", null, null));
        clock.set(Instant.parse("2026-10-21T15:00:00Z")); // Wednesday 10 AM: a day late

        assertEquals(Boolean.FALSE, service.submitToBms(order.getId(), fresh(order).getVersion()).prismMetDeadline());
    }

    // ------------------------------------------------------------ LINKS

    @Test
    void linksNeedARawAndAProcessedZipThatStillExists() {
        PatientOrderEntity order = claimed(placeLinks());

        prism();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(order.getId(), fresh(order).getVersion()), "no files");

        addFile(order, OrderFileKind.RAW, 101L, false);
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(order.getId(), fresh(order).getVersion()), "raw only");

        addFile(order, OrderFileKind.PROCESSED, 102L, true);
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(order.getId(), fresh(order).getVersion()),
                "a processed file that was already purged does not count");

        addFile(order, OrderFileKind.PROCESSED, 103L, false);

        assertEquals(OrderStatus.READY_FOR_BMS, service.submitToBms(order.getId(), fresh(order).getVersion()).getStatus());
    }

    @Test
    void onlyTheHolderCanSendAnOrderToBms() {
        PatientOrderEntity order = claimed(placeLinks());

        addFile(order, OrderFileKind.RAW, 101L, false);
        addFile(order, OrderFileKind.PROCESSED, 102L, false);

        otherPrism();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.submitToBms(order.getId(), fresh(order).getVersion()));

        admin();
        assertEquals(OrderStatus.READY_FOR_BMS, service.submitToBms(order.getId(), fresh(order).getVersion()).getStatus());
    }

    // ------------------------------------------------------------ completing

    private PatientOrderEntity ready() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        service.saveShipment(order.getId(), fresh(order).getVersion(), new Shipment("FedEx", "T-1", null, null));

        return service.submitToBms(order.getId(), fresh(order).getVersion());
    }

    @Test
    void bmsCompletesAReadyOrderAndItsReviewTaskIsClosed() {
        PatientOrderEntity ready = ready();

        bms();
        PatientOrderEntity done = service.complete(ready.getId(), fresh(ready).getVersion());

        assertEquals(OrderStatus.COMPLETED, done.getStatus());
        assertEquals("bms-one", done.getCompletedByUserId());
        assertNotNull(done.getCompletedAt());
        assertEquals(TaskStatus.COMPLETED, tasks.findById(done.getReviewTaskId()).orElseThrow().getStatus());
        assertEquals(Kind.COMPLETED, events.stream(OrderChanged.class).reduce((a, b) -> b).orElseThrow().kind());
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.complete(done.getId(), fresh(done).getVersion()), "only once");
    }

    @Test
    void prismCannotCompleteAnOrderAndNobodyCanCompleteOneThatIsNotReady() {
        PatientOrderEntity placed = placeCd();

        bms();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.complete(placed.getId(), fresh(placed).getVersion()), "still requested");

        PatientOrderEntity ready = ready();

        prism();
        assertThrows(AccessDeniedException.class, () -> service.complete(ready.getId(), fresh(ready).getVersion()));
    }

    // ------------------------------------------------------------ cancelling

    @Test
    void cancellingNeedsAReasonAndIsLimitedToTheRequesterOrAnAdministrator() {
        PatientOrderEntity order = placeCd();

        bms();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.cancel(order.getId(), fresh(order).getVersion(), "no"));

        as("bms-two", "GROUP_BMS");
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.cancel(order.getId(), fresh(order).getVersion(), REASON),
                "another BMS user did not place it");

        prism();
        assertThrows(AccessDeniedException.class, () -> service.cancel(order.getId(), fresh(order).getVersion(), REASON));

        bms();
        PatientOrderEntity cancelled = service.cancel(order.getId(), fresh(order).getVersion(), REASON);

        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertEquals(REASON, cancelled.getCancelReason());
        assertEquals("bms-one", cancelled.getCancelledByUserId());
        assertEquals(TaskStatus.CANCELED, tasks.findById(cancelled.getFulfilmentTaskId()).orElseThrow().getStatus());
        assertEquals(Kind.CANCELLED, events.stream(OrderChanged.class).reduce((a, b) -> b).orElseThrow().kind());
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.cancel(order.getId(), fresh(order).getVersion(), REASON), "already cancelled");
    }

    @Test
    void anAdministratorCanCancelAnyOrderUntilItIsCompleted() {
        PatientOrderEntity ready = ready();

        admin();
        PatientOrderEntity cancelled = service.cancel(ready.getId(), fresh(ready).getVersion(), REASON);

        assertEquals(OrderStatus.CANCELLED, cancelled.getStatus());
        assertEquals(TaskStatus.CANCELED, tasks.findById(cancelled.getReviewTaskId()).orElseThrow().getStatus(), "the BMS review task is closed too");

        PatientOrderEntity another = ready();

        bms();
        service.complete(another.getId(), fresh(another).getVersion());

        admin();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.cancel(another.getId(), fresh(another).getVersion(), REASON), "completed is final");
    }

    // ------------------------------------------------------------ patients pending deletion

    @Test
    void aPatientPendingDeletionFreezesItsOrders() {
        PatientOrderEntity order = placeCd();
        long version = fresh(order).getVersion();

        CaseRecordEntity record = cases.findById(caseId).orElseThrow();
        record.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        cases.save(record);

        prism();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.claim(order.getId(), version));

        bms();
        assertThrows(InvalidWorkflowTransitionException.class, () -> service.cancel(order.getId(), version, REASON));
        assertEquals(OrderStatus.REQUESTED, fresh(order).getStatus());
    }

    // ------------------------------------------------------------ tasks are never duplicated

    @Test
    void askingForTheFulfilmentOrReviewTaskAgainReturnsTheSameTask() {
        PatientOrderEntity order = placeCd();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        Long first = tx.execute(s -> orderTasks.ensureFulfilment(orders.findById(order.getId()).orElseThrow()).getId());
        Long second = tx.execute(s -> orderTasks.ensureFulfilment(orders.findById(order.getId()).orElseThrow()).getId());
        Long review1 = tx.execute(s -> orderTasks.ensureReview(orders.findById(order.getId()).orElseThrow()).getId());
        Long review2 = tx.execute(s -> orderTasks.ensureReview(orders.findById(order.getId()).orElseThrow()).getId());

        assertEquals(first, second);
        assertEquals(review1, review2);
        assertEquals(fresh(order).getFulfilmentTaskId(), first);
        assertEquals(2, tasks.count(), "one fulfilment and one review task, however often they were asked for");
    }

    @Test
    void theTaskEngineRefusesToRunOutsideATransaction() {
        PatientOrderEntity order = placeCd();

        assertThrows(org.springframework.transaction.IllegalTransactionStateException.class,
                () -> orderTasks.ensureReview(orders.findById(order.getId()).orElseThrow()),
                "tasks may only change together with their order");
    }

    @Test
    void closedOrderTasksAreNotReopenedByASync() {
        PatientOrderEntity order = ready();
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        tx.executeWithoutResult(s -> orderTasks.syncFulfilment(orders.findById(order.getId()).orElseThrow()));

        assertEquals(TaskStatus.COMPLETED, tasks.findById(fresh(order).getFulfilmentTaskId()).orElseThrow().getStatus());
    }

    // ------------------------------------------------------------ the audit trail names steps, not details

    @Test
    void noOrderStepPutsFreeTextOrPatientDetailsIntoTheAudit() {
        PatientOrderEntity order = claimed(placeCd());

        prism();
        service.block(order.getId(), fresh(order).getVersion(), REASON);
        service.unblock(order.getId(), fresh(order).getVersion());
        service.saveShipment(order.getId(), fresh(order).getVersion(), new Shipment("FedEx", "T-1", null, "SENTINEL-NOTE"));
        service.submitToBms(order.getId(), fresh(order).getVersion());

        bms();
        service.complete(order.getId(), fresh(order).getVersion());

        String audited = audit.findAll().stream().map(e -> e.getEventType() + " " + e.getMessage() + " " + e.getOldValue() + " " + e.getNewValue())
                .reduce("", (a, b) -> a + "\n" + b);

        for (String secret : List.of(DETAIL, DELIVERY, REASON, "SENTINEL-NOTE", "Testpatient", "TEST-ORD1", "T-1")) {
            assertFalse(audited.contains(secret), "audit must not contain " + secret);
        }

        for (String step : List.of("ORDER_CREATED", "ORDER_CLAIMED", "ORDER_BLOCKED", "ORDER_UNBLOCKED", "ORDER_SHIPMENT", "ORDER_READY", "ORDER_COMPLETED")) {
            assertTrue(audited.contains(step), step + " is audited");
        }
    }
}
