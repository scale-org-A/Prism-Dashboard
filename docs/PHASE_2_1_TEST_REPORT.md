# Phase 2.1 test and validation report

What was tested, how, with what result, and (just as important) what was **not** tested. Companion to
`PHASE_2_1_IMPLEMENTATION_REPORT.md`. All data in every test is synthetic (`SyntheticData`); no test used real patient data.

## 1. Final run

`mvn -B clean verify` on commit "Stage F" (the last commit of the branch), with the disposable PostgreSQL 18.4 server and the browser
suite enabled:

```
PRISM_TEST_PG_ADMIN_URL=jdbc:postgresql://127.0.0.1:55432/postgres  PRISM_TEST_PG_USER=scratch  PRISM_E2E=true  mvn -B clean verify
Tests run: 1243, Failures: 0, Errors: 0, Skipped: 0      BUILD SUCCESS
```

- 1,139 service, policy, migration and unit tests; **104 browser tests** (headless Microsoft Edge driven by Playwright against the
  real Spring Boot application, a stub identity provider and a stub archive).
- **0 skipped.** Tests that need PostgreSQL skip themselves without `PRISM_TEST_PG_ADMIN_URL`; here none did, so the migration tests, the
  PostgreSQL query tests and every browser test ran. Each PostgreSQL test makes and drops its own database. The scratch server holds
  nothing else, and **no test, migration or experiment touched `prism_dash` or `prism_dash_phase2`.**

Growth by stage (each figure is a full run, 0 failures, 0 skipped): baseline (Phase 2) 821; A 880; B 962; C 1,089; D 1,201; E 1,232;
F 1,243 (+422).

## 2. Environment

Java 17, Maven, Spring Boot 3.5, Vaadin 24.9, PostgreSQL 18.4 (scratch, port 55432, trust authentication, loopback only), H2 for
`@DataJpaTest` slices, Playwright for Java with the installed Edge (headless, viewport 1440x900 unless a test sets another).
Mail is a mock bean (`EmailService`); the identity provider is `E2eSecurityConfiguration` (OIDC principals with the same
`ROLE_*`/`GROUP_*` authorities the real mapper produces); the archive is an in-process stub.

## 3. Coverage by area (counts are tests in the class; a few classes pre-date Phase 2.1 and were extended)

| Area | Tests |
|---|---|
| Navigation and permissions | `NavigationAccessTest` 15, `AdministrationPolicyTest` 8, `SystemAdminLandingTest` 3, `LegacyRedirectsTest` 4, `OrderPolicyTest` 5 |
| Responsive, theme, preferences | `ResponsiveLayoutBrowserTest` 5 (1366x768, 1920x1080, 2560x1440, 3440x1440, tablet, phone), `UnifiedThemeBrowserTest` 5, `UiRedesignBrowserTest` 18, `DashboardPreferenceServiceTest` 17, `SummaryPreferencesBrowserTest` 1 |
| Analytics | `AnalyticsServiceTest` 11 |
| Discovery in Upcoming | `IntakeStatesTest` 18, `StudyAutoCreationTest` 16, `StudyCaseFactoryTest` 7, `IntakeVerificationServiceTest` 26, `UpcomingDiscoveryBrowserTest` 14 |
| Business time and turnaround | `PrismBusinessCalendarTest` 24, `UsFederalHolidaysTest` 10, `BusinessTimeTest` 15, `CaseTurnaroundTest` 25, `BlockedIntervalsTest` 11, `CaseIssueBlockListenerTest` 10, `CaseTurnaroundServiceTest` 11 |
| Tasks | `TaskClaimTest` 23, `TurnaroundAndTasksBrowserTest` 9 |
| Orders | `PatientOrderServiceTest` 33, `OrderZipInspectorTest` 11, `OrderFileServiceTest` 17, `OrderShareAccessTest` 12, `OrderFileRetentionTest` 9, `OrdersBrowserTest` 12 |
| Notifications and escalation | `OrderNotificationTriggersTest` 11, `OrderDeadlineJobTest` 13, `TurnaroundNotificationJobTest` 6, `NotificationTriggersTest` 22, `CaseIssueEventsTest` 3, `DefaultRoutesTest` 5, `NotificationPostgresTest` 6 |
| Migrations | `Phase21MigrationTest` 14, `Phase2MigrationTest` 7, `EntitiesMatchMigratedSchemaTest` 1 (+ `MigrationCompatibilityTest`, `ApplicationContextWiringTest`) |
| Authorization (real interceptors) | `AuthorizationMatrixTest`, `ServiceAuthorizationCoverageTest` (fails on any unprotected public service method), `AuditReadAuthorizationTest`, the order and share tests above |

Examples of what is pinned, in the specification's own words: Mon 10 AM order due Tue 6 PM; Thu 4 PM to Fri 6 PM; Fri 3 PM to Mon
6 PM; Fri 7 PM and Saturday to Tue 6 PM; Saturday and Sunday federal holidays move to Friday and Monday (including 31 December);
turnaround pauses for a blocking issue and is never overdue while blocked; a discovered study never produces an ACQUIRED case;
retries cannot create a second order task or notification; a ZIP entry named `..` is refused and never echoed; BMS cannot download
files Prism is still preparing; cancelling an order revokes the shares already sent; blocked orders are never escalated.

## 4. Mutation checks (do the tests notice when a rule is broken?)

One rule at a time was deliberately broken with a scripted edit (lock, private backup, proof that the file changed, byte comparison of
every touched file afterwards, committed clean tree required) and the relevant tests had to fail.

| Stage | Mutants | Result |
|---|---|---|
| B discovery and verification | 9 | 2 survived at first (a weak same-person candidate in auto-create; a verification assertion too loose); both tests tightened, all 9 caught |
| C calendar, turnaround, tasks | 16 | 1 real gap (a case already overdue and then blocked) and 1 equivalent mutant (a dead year in the holiday span, removed from the code); all caught afterwards |
| D orders | 38 | all caught on the first run |
| E notifications | 18 | all caught on the first run |
| F dark-mode readability | 1 | the contrast test fails when the old light fallback colour is put back and passes with the fix |

Stage A (layout and theme) has no mutation script; its rules are covered by computed-style assertions in a real browser.

## 5. Problems the tests found

- Two public service methods without `@PreAuthorize` (caught by `ServiceAuthorizationCoverageTest`) and a test slice that failed
  closed because it lacked the new share rule bean.
- A reason dialog that closed on an empty reason; an upload-size test that would have passed without the limit; dark-mode banners
  using a colour token that does not exist (see implementation report, section 6).
- One browser test that raced the address bar after a redirect (flaky once in a full run); fixed by waiting for the URL.
- During browser runs the Vaadin log shows occasional `Unexpected message id from the client` errors when a page is closed while a
  request is in flight. No test failed because of them and they were not investigated further.

## 6. Not tested (do not rely on these without supervised testing)

- **Real Keycloak**, **real dcm4chee/PACS**, **real SMTP**: not available, not contacted. Behaviour was tested against stubs and mocks.
- **The real `prism_dash` database**, any restored copy of it, and a schema built by Hibernate instead of the scripts.
- **Production-mode build** (`-Pproduction`, frontend bundle): never built or run.
- **Assistive technology** (screen reader, keyboard-only audit), any browser other than Edge, and real devices.
- **Scale and timing:** very large (multi-GB) uploads through a real proxy, many concurrent users, thousands of active cases for the
  turnaround job, two application nodes running the same job, real daylight-saving transitions on a live clock (they are covered by
  unit tests with a controllable clock).
- **Content security:** no malware scanning of ZIPs (not implemented); no penetration test.
- **Business policy:** the 30-day ZIP retention, the definition of "Prism lead", the notification routing defaults and auto-create per
  archive are unconfirmed decisions (implementation report, section 4).
- The manual verification list in `PHASE_2_1_DEPLOYMENT.md` (section 9) is the minimum to do before go-live.

## 7. Reproducing

1. Start a scratch PostgreSQL (empty data directory, `initdb`, then `pg_ctl -o "-p 55432 -c listen_addresses=127.0.0.1" start`); the role
   needs `CREATEDB`. **Never point the variables at a database with real data.**
2. `PRISM_TEST_PG_ADMIN_URL=jdbc:postgresql://127.0.0.1:55432/postgres PRISM_TEST_PG_USER=scratch PRISM_E2E=true mvn -B clean verify`
   (add `PRISM_TEST_PG_PASSWORD` if the role has one). One test: `mvn test -Dtest=PatientOrderServiceTest#<name>`.
3. Failed browser tests leave a screenshot in `target/e2e-screenshots/`.
