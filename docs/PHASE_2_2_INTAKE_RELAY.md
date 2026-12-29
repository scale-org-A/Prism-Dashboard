# BMS_CACHE study-arrival relay (Phase 2.2, option A)

**Decision recorded by the product owner:** every newly received study at BMS_CACHE produces an intake notification for Prism Dashboard,
whatever its source AE or site. No archive-wide polling, no manual full-PACS discovery, no historical sweep.

This document describes what was built in Prism (verified in this repository against a simulated event source and a stub archive) and what
has to be configured on the production side (**not verified: no real BMS_CACHE or dcm4chee instance was contacted**).

## 1. Architecture

```
BMS_CACHE receives DICOM objects
   -> (production side, NOT built here) a small relay agent reports "this series of this study arrived"
   -> POST /api/intake/events          authenticated, PHI-free, idempotent        [Prism: IntakeRelayFilter + IntakeRelayController]
   -> intake_relay_arrival             grouped by Study Instance UID, settling window [IntakeRelayService]
   -> one-study QIDO-RS lookup         GET {base}/studies?StudyInstanceUID=...     [IntakeRelayProcessor + QidoRsDiscoveryClient.findStudy]
   -> discovered_study (intake candidate in Upcoming)  existing matching/intake path [StudyIngestService.ingestForReview]
   -> notification STUDY_RECEIVED (NORMAL) through the Alerts engine -> Prism team   [NotificationPublisher]
   -> click -> /upcoming?study=<id> -> the Incoming study dialog (confirm / dismiss)
```

Why the event carries no patient data: the agent only says *which study* arrived. Prism looks the one study up itself once it has settled, through
the endpoint an administrator chose, so the patient details come from the archive over the existing QIDO-RS path and never travel in an event, a
log line or an audit message.

## 2. The event contract

`POST /api/intake/events`, `Content-Type: application/json`, header `Authorization: Bearer <token>`.

```json
{"events":[{"eventId":"1.2.840.113619.2.55.3.604688119.971.1234567890.123",
            "sourceAe":"CT_MOCK",
            "studyInstanceUid":"1.2.826.0.1.3680043.8.498.100",
            "seriesInstanceUid":"1.2.826.0.1.3680043.8.498.100.1",
            "instanceCount":12,
            "eventAt":"2026-10-20T14:00:00Z"}]}
```

A single report may be sent as the bare object. Up to 100 reports per request, at most 64 KiB.

| Field | Rule |
| --- | --- |
| `eventId` | required, 1-100 of `A-Z a-z 0-9 . _ : -`. The sender's own id. **Recommended: the SOP Instance UID**, so a retry has the same id. A report seen before changes nothing. |
| `studyInstanceUid` | required, a DICOM UID (digits and dots, at most 64 characters). |
| `seriesInstanceUid` | optional, a DICOM UID. A series not seen before makes a later report an *additional* arrival. |
| `sourceAe` | optional, 1-16 of letters, digits, `. _ -` and spaces. Recorded, never used to filter. |
| `instanceCount` | optional, 1 to 1,000,000 (default 1). Informational. |
| `eventAt` | required ISO-8601 instant; at most 10 minutes in the future. |

Anything else in the JSON is **never read, stored, echoed or logged** (a test posts a patient name, ID and birth date and checks the table).

Answers: `202 {"accepted":n,"duplicates":n,"historical":n}` (take it as delivered), `400 {"error","problems":[..]}` (the whole request is refused, nothing is
taken), `401` (no or wrong token), `403` (address not allowed), `413`, `429` (rate limit, `Retry-After`), `503` (the relay is switched off, or no
credential is configured: **keep the reports and retry later**; `Retry-After: 60`), `500` (try again; every report has an event id so a retry is harmless).
`GET /api/intake/status` (same authentication) answers `{"enabled":true,"settleSeconds":120}` so an agent can check its configuration.

## 3. What Prism does with the reports

* **New studies only.** The first time the relay is switched on its *activation time* is stored and never moved. Reports with `eventAt` older than that
  (minus 5 minutes of clock tolerance) are history: recorded, otherwise ignored. A sender that kept its reports while the relay was switched off
  and delivers them afterwards is *not* history, because the activation time is the first one.
* **Grouped, not per image.** One arrival per Study Instance UID (unique key), counting distinct series once. Reports of one study are applied one
  after another (row lock); two deliveries of the same report or of the first two reports of one new study at once leave one arrival (tested with 12
  concurrent senders on PostgreSQL).
* **Settling window** (default 120 s, 10 s to 1 h, set on the relay page): measured from the last report as Prism received it. Another report starts
  the window over. **Settled never means complete**: it only means reports stopped. The study still goes through the existing completeness
  verification by staff before a case can be marked received.
* **Initial arrival vs additional series.** The first settle is announced as "A new study was received". A series that arrives after the study settled
  is announced once more as "More images arrived for a study" (a distinct key, so a retry never announces it twice). A late image of a series already
  known puts the study back to be judged (counts are refreshed, the study's earlier verification is invalidated by the existing rule) but is not
  announced again.
* **Lookup, retry, visibility.** The one-study QIDO-RS lookup runs after settling. If the archive cannot be asked (or does not know the UID yet) the
  study is **still made an intake candidate and announced, with what is known** (UID only, counts unknown, nothing invented) and the lookup is retried
  with growing delays (30 s, 1, 2, 4, 8, 16 minutes, then every 30 minutes) until it works or the configured number of attempts (default 8) is used; it
  is then shown as *failed* on the relay page and in the health summary, and an administrator can retry it. A later failed lookup never overwrites details an
  earlier one stored.
* **The relay never creates a patient record.** Studies are ingested through `ingestForReview`, which does the existing matching (an ambiguous match is
  left to a person) but never creates a case, whatever the endpoint's "create cases" flag says. It never links a case by itself, never moves a case to
  Acquired or Processing, never retrieves, moves or modifies anything in the archive (the only request Prism makes is the one-study GET).
* **One announcement per study.** Studies the relay reported are not also announced by the generic "needs review / no matching case / awaiting
  verification" notices; a demographic mismatch and an incomplete transfer are different problems and are still announced.
* **Rejecting a study.** The study dialog's *Dismiss* takes the study out of intake with a reason and an audit record; it changes nothing in the archive.
  A dismissed study is kept up to date but not announced again when more images arrive.

## 4. Security

* Machine-to-machine only: a separate, stateless security chain for `/api/intake/**` (no session, no CSRF token); `IntakeRelayFilter` authenticates.
* **Credential:** a bearer token. The server holds only its SHA-256 digest(s) in `prism.intake.relay.token-sha256` (comma or space separated, so a new
  token can be introduced before the old one is retired). Generate the token on the machine that runs the agent and configure only the digest:

  ```
  openssl rand -hex 32                      # the token: keep it with the agent only
  printf %s '<token>' | sha256sum           # the value for PRISM_INTAKE_RELAY_TOKEN_SHA256 / prism.intake.relay.token-sha256
  ```
  Compared in constant time. With no digest configured every request is refused (503) and the page shows the relay as *Down*. Never put a token or a
  digest in `application.properties` under version control.
* `prism.intake.relay.allowed-addresses` (exact client addresses; empty = any), `prism.intake.relay.requests-per-minute` (600),
  `prism.intake.relay.failed-auth-per-minute` (20), `prism.intake.relay.max-body-bytes` (65536), `prism.intake.relay.job-seconds` (15). Behind a reverse
  proxy configure `server.forward-headers-strategy` so the real client address is seen. **Terminate TLS in front of Prism: the token is a bearer secret.**
* The body is never read before the caller is authenticated; failures answer with a fixed short JSON and no detail. Log lines carry counts and exception
  types only, never a UID or a body. The administrator page and the audit trail show studies by a short form of their UID and never a patient detail.
* The relay page and every service behind it are **SYSTEM_ADMIN only** (tested: ADMIN, USER and VIEWER are refused).

## 5. Operating it

Administration > **Intake Relay** (system administrators): health (Healthy / Degraded / Down / Off with a sentence), reports in 24 h, studies waiting to
settle, settled, lookups retrying and failed, the switch, the lookup endpoint, the settling window, the number of lookup attempts, and the list of studies
with a link to each candidate and *Retry lookup*. The job (`intake-relay`, every 15 s) is recorded like every other job, so a stopped job appears in System
Health. Notification routing: by default the Prism team (`GROUP PRISM`) receives `STUDY_RECEIVED`; Alerts > Automation Rules has a trigger "Study received at
BMS_CACHE" (group *Imaging intake*) to add people or emails, with its own email and in-app wording like every rule. Severity is NORMAL by default.

To switch on: (1) create or choose a **QIDO-RS** discovery endpoint for BMS_CACHE (Administration > Study Discovery; it can stay disabled: the relay only uses
it for one-study lookups and never polls), (2) configure the token digest, (3) Intake Relay > choose the endpoint > *Switch the relay on*.

## 6. Production-side configuration (NOT verified)

The agent is not part of this repository and **was not run against a real BMS_CACHE**. What follows is what has to be established and tested on a
non-production archive first. Do not point anything at production BMS_CACHE until it has been.

1. **Find out which mechanism the installed archive supports.** Candidates, to be confirmed against the installed version's documentation and
   configuration, not assumed:
   * the archive's **audit logging** (DICOM/IHE audit messages sent to a syslog receiver when objects are stored); an agent can listen, keep only the study
     UID, series UID, AE title and counts, and post them;
   * an **export rule / exporter or message queue** that fires on study or series receipt, if the installed version offers one;
   * a **bounded incremental QIDO-RS query** by receive time from the agent's own high-water mark (this is not archive-wide polling, but confirm the
     archive supports a receive-time filter and that the query load is acceptable).
2. **Make the agent deliver at least once and in any order:** event id = SOP Instance UID; batch up to 100; on `5xx`, `429`, `503` or a network error keep
   the reports and retry with backoff; on `202` discard; on `400` log the problems (not the reports) and drop only the offending report.
3. **Create the QIDO-RS endpoint credential** as a server environment variable (the existing `PRISM_DISCOVERY_...` convention) so Prism can perform the
   one-study lookup; confirm on the non-production archive that `GET {base}/studies?StudyInstanceUID=<uid>` returns the study with the patient and count
   attributes Prism asks for (`includefield` 00080061, 00201206, 00201208, 00100021, 00081030, 00100030, 00100040).
4. **Validate end to end on the non-production archive:** store a study, store a second series after the window, store a duplicate, store a study from another
   source AE, stop the agent mid-batch and restart it, switch the relay off and on, restart Prism, make the archive unreachable for a while. Compare with
   section 3.

## 7. What is verified here

`IntakeEventTest`, `IntakeRelayAuthTest` (pure), `IntakeRelayPostgresTest` (real PostgreSQL, stub archive, simulated source: grouping, idempotency, history,
disabled, 12-way concurrency, settling, one-study lookup only, no case creation, additional series vs late image, dismissed study, retry with backoff, failure
visibility and admin retry, no data loss, authorization, health), `IntakeRelayBrowserTest` (real application: 401/202/503/400, PHI never stored, the admin page,
and the whole path to a notification and a reviewed and dismissed candidate), `Phase22MigrationTest` (V17).
Not verified: a real archive, a real agent, TLS and proxy behaviour, the archive's own query load.
