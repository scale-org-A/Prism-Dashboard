# Phase 2.1 post-verification changes

Seven changes made after the Phase 2.1 delivery was checked by hand. Nothing here was run against `prism_dash`, production PACS
or SMTP; everything was tested on disposable PostgreSQL and H2. Nothing was pushed or merged. Read with
`PHASE_2_1_MIGRATION_REVIEW.md` (section 8, V12) and `PHASE_2_1_DEPLOYMENT.md`.

## 1. What changed

### 1.1 CD order fulfilment (bug)

**Cause.** The shipment form (carrier, tracking number, date, notes) only reached the database through the separate **Save
shipment** button. **Send to BMS** read the *stored* shipment, so values that were typed but not saved were reported as missing.
The refusal then rebuilt the dialog (`render()`), which created empty fields: that is why the form "cleared".

**Fix.**
- `PatientOrderService.submitToBms(id, version, Shipment)` takes the form as it is, validates it, stores it and hands the order over
  in **one transaction**. A refusal rolls everything back, so nothing half-saved is left. The two-argument method still exists and
  behaves as before.
- `OrderDialog` passes the form on Submit and, whenever an action is refused, rebuilds the form with what was typed (`shipmentDraft`),
  for **Submit to BMS** and **Save shipment** alike.
- A successful submit moves the order to `READY_FOR_BMS`, completes Prism's fulfilment task, creates BMS's review task
  (`order:<id>:review`, team BMS), publishes `READY_FOR_BMS` once (BMS is notified, the submitter is not) and writes the history
  (`SHIPMENT_RECORDED`, `READY_FOR_BMS`) and audit lines. The tracking number is not copied into audit text.

### 1.2 Order actions

| Before | Now | Service call (unchanged) |
|---|---|---|
| Claim order | **Assign to Me** | `claim` |
| Block… (reason dialog) | **Report Issue** (issue-entry dialog) | `block` |
| Unblock | **Resolve Issue** (not requested: the natural counterpart; say if you want it reverted) | `unblock` |
| Send to BMS | **Submit to BMS** | `submitToBms` |
| Cancel order… | unchanged | `cancel` |
| Release | unchanged (not mentioned, so kept) | `release` |

The order status is still `BLOCKED` ("Blocked" in the status badge and in notifications); only the actions and the banner
("Issue reported: ...") and history labels were reworded. Reporting an issue on an order does **not** create a patient issue.

### 1.3 Patient dialog: Tasks removed

The "Issues & Tasks" tab is now **Issues**; the patient-level Tasks section (`CaseWorkPanel`, deleted) is gone, and so is the way to add
a task from a patient. Order fulfilment is not shown as an issue. The task infrastructure (`TaskService`, `TaskDialog`, order
tasks, the global **Tasks** page, notifications) is untouched; tasks that were linked to a patient still exist and are listed on Tasks.

### 1.4 Case ownership

**Organization (never stored; follows the status).**

| Status | Responsible |
|---|---|
| UPCOMING, ACQUIRED, PROCESSING (as specified) | Prism |
| PROCESSED, COMPLETED (as specified) | BMS |
| VERIFYING | Prism (decision: it sits between Upcoming and Acquired) |
| ON_HOLD, MISSING_DATA, RESCAN_REQUIRED, REPORT_CORRECTION_REQUIRED | Prism (decision: the problem is Prism's to fix) |
| CANCELLED | nobody (decision) |

`model/OwningTeam`; the workflow itself was not changed.

**Operator (individual).** Starts unassigned. A Prism user (`GROUP_PRISM` or `ROLE_PRISM`, with edit rights) becomes the operator
when they **mark images received** or move a case **into Processing** (also from a blocked status or by rollback). Someone who
is not a Prism user is never made the operator. When responsibility passes to the other organization (for example PROCESSING to
PROCESSED) the operator row is **removed** and the hand-over is recorded: a `TEAM_TRANSFER` row in `case_assignment_event`
(with the departing operator's id and name) and a `CASE_TEAM_TRANSFERRED` audit event naming them. BMS starts with no operator until
someone assigns one. Moving back (rollback, a block after PROCESSED) hands responsibility back the same way.

**How it is enforced.** `CaseStatusEventListener` (which already sees every status change) now also publishes
`DomainEvents.CaseStatusChanged`; `CaseTeamOwnership` handles it after commit, in its own transaction. Because it listens at the
persistence layer, no service method, correction or override can move a case without ownership following. Readers also ignore an
assignment whose team no longer owns the case, so a clean-up that failed (it is logged by type and never undoes the status change)
cannot show the wrong person.

**Manual assignment** (`CaseOwnershipService.assign`, Overview > Ownership): only the responsible organization's staff (Prism staff
who edit cases; BMS) or an ADMIN; only to active members of that organization (for Prism also someone who may work cases); never on
a pending-deletion or cancelled case. As before, a case that has an operator can be reassigned or released only by that operator or an
ADMIN (**decision to confirm**: it means a colleague cannot take over from an absent operator without an ADMIN).

**UI.** `CaseOwnershipPanel` on the Overview: responsible organization (badge), assigned operator and since when, Assign/Reassign
button (only when allowed), and an expandable **Ownership history** (assignments, automatic assignments, releases, hand-overs).

**Migration V12** (additive, columns only): `case_assignment.team`, `case_assignment_event.event_type/from_team/to_team`.

### 1.5 Operational Queues removed from Summary

The section, its Customize control and the `QUEUES` preference value are gone; `QueueSnapshotPanel` is deleted. A layout saved earlier
(with `QUEUES` hidden or in the order) still loads: the unknown name is read as null and dropped, everything else is kept, and the next
save writes it without the name. The Summary has the five count cards, the three top widgets (Needs Attention, Processing, Recent
Activity) and the four lower sections. `OperationalQueueService`, its providers and the SLA/turnaround services are untouched
(**no page shows the queue cards any more**; see 4).

### 1.6 Patient dialog footer

Legal Hold button and its dialog removed. Footer: **Delete Patient | Move Case | Cancel | Save** (no Save for a completed case; Delete
only for administrators and not for a patient pending deletion, as before; **Restore Patient** still appears first, only for a patient
pending deletion). `PatientDeletionService.setLegalHold`, the legal-hold check before permanent deletion and the 30-day
soft-delete / order-ZIP retention are unchanged. **Consequence to know:** with no button, a legal hold can no longer be placed or
released from the application; only the existing service method can do it.

## 2. Migration requirements

- **V12__case_team_ownership.sql** is new. Flyway is still disabled; apply it the way V9-V11 are applied (`PHASE_2_1_DEPLOYMENT.md`
  section 3). Run order: V9, V10, V11, V12 on a database built through V8.
- No data is read or changed. Existing assignments become `PRISM`; one that sits on a case BMS owns is ignored until replaced.
- Rollback is documented in the script header (drop the four columns).

## 3. Decisions to confirm

1. Blocked statuses (ON_HOLD, MISSING_DATA, RESCAN_REQUIRED, REPORT_CORRECTION_REQUIRED) and VERIFYING belong to **Prism**; CANCELLED to nobody.
2. A colleague cannot take over a held case; only the operator or an ADMIN reassigns (existing rule, kept).
3. An ADMIN who is not in `GROUP_PRISM` is never made the operator automatically (and cannot be assigned as a Prism operator).
4. **Resolve Issue** replaces the **Unblock** label; **Release** is kept.
5. Without a Legal Hold button, holds can only be placed through the service.
6. Removing Operational Queues removes the only screen that listed overdue processing cases, SLA at risk, blocking issues, vendor
   failures, incoming-study queues and protocol failures together. The Errors page still lists every case with an active issue, and
   the Tasks and Analytics pages are unchanged. Say if a replacement view is wanted.

## 4. Tests

See section 5 for the numbers. New or changed coverage:

- **Order fix:** `PatientOrderServiceTest` (4 new: submit with the typed shipment, refusals store nothing and leave the version alone, holder/version/type/role
  rules, blocked order); `OrdersBrowserTest` (labels, one-click CD submit with the BMS handoff and notification, refused submit keeps the typed
  values, refused Save keeps them, Report Issue flow, dark mode of the order dialog and the issue dialog).
- **Ownership:** `OwningTeamTest`, `CaseTeamOwnershipTest` (18: team per status, automatic assignment, replacement, non-Prism users, hand-over with
  history and audit, BMS assignment, cross-team refusals, admin, rollback, block after PROCESSED, stale rows, cancelled), `CaseOwnershipServiceTest`
  (adapted), `OwnershipBrowserTest` (organization per status, Mark Received through the UI, non-Prism click, who is offered, who may assign, BMS
  assigns, history rendering), `Phase21MigrationTest` (V12).
- **Summary:** `DashboardPreferenceServiceTest` (no QUEUES widget; old layouts with QUEUES load; saving drops it), `SummaryPreferencesBrowserTest`
  (five cards, widgets present, Customize has no queues control, hide/restore follows the person, old stored layout, unreadable layout).
- **Dialog:** `PatientDialogBrowserTest` (no Tasks tab or section; order problems are not patient issues; blocking issue is listed on Errors and
  leaves when resolved; footer order for administrator, Prism, completed; no Legal Hold text; delete confirmation; a hold set earlier is kept).
- **Retargeted** (they used the removed queue cards as sample cards): `ResponsiveLayoutBrowserTest`, `UnifiedThemeBrowserTest`,
  `UiRedesignBrowserTest`, `WorkManagementBrowserTest`, `TurnaroundAndTasksBrowserTest` (one browser test of the removed overdue card was
  dropped; the rules stay covered by `CaseTurnaroundServiceTest` and `SlaDashboardServiceTest`).

## 5. Results

Final run on the committed tree (`mvn clean verify` with the disposable PostgreSQL on 127.0.0.1:55432 and the browser tests on, Edge via
Playwright): **1291 tests, 0 failures, 0 errors, 0 skipped**, of which 125 are browser tests. The Phase 2.1 delivery ended at 1243.

- **Mutation checks** (rule broken on a committed tree, a test must fail, file restored and compared): 16 of 16 caught for the order
  submit, team mapping, hand-over, operator selection, assignment permissions and old-layout loading; 2 of 2 caught for the dialog
  (does not pass the form on Submit; does not keep typed values after a refusal).
- **Dark mode:** `OrdersBrowserTest.theOrderDialogAndTheReportIssueDialogAreReadableInDarkMode` reads the real surface and text colours of
  the order dialog and the Report Issue dialog (contrast 4.5:1 or better), next to the existing blocked-banner test.
- **Defects the new tests found in the tests themselves, not in the product:** a wait that only re-checks on page events, selectors that read
  grid cells before they render, and a recycled grid cell that stays attached but hidden. One product finding: saving an unchanged
  Summary layout is a no-op by design, so an old stored layout that names the removed widget is only rewritten by the next real change
  (it loads correctly either way).

## 6. Manual verification needed

- Sign in with one real Keycloak account per organization and role (Prism USER, Prism ADMIN, BMS, VIEWER) and confirm on a real patient:
  the Ownership card, who is offered **Assign…**, and that Mark Received and Start Processing pick the right person. The browser tests use a
  test-only identity provider.
- A real run of **Mark Received** on an existing case in the development copy of the database (not `prism_dash`).
- Dark mode of the Overview ownership card and its history by eye (the order dialogs are checked automatically; this card is not).
- Not verified at all: production-mode build, screen readers, non-Edge browsers, real PACS and SMTP (unchanged from the Phase 2.1 report).
