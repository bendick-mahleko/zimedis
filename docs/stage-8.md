# Stage 8 controlled pilot

The pilot starts in **Preparation** with public listings and new booking requests closed. It has no seeded provider approvals, release authority, or accepted readiness checks. The release console is at `/booking/operations/pilot` and the public service status is at `/status`. Use the console to record verified evidence before opening any phase.

## Prepare the deployment

- On the production deployment select Spring's `production` profile and keep `ZIMEDIS_PILOT_ENFORCED=true`. Enforcement defaults to on. The production profile rejects a disabled pilot gate. The development Compose file defaults to the unrestricted development directory for existing workflows. Set `ZIMEDIS_PILOT_ENFORCED=true` to rehearse the pilot with completely synthetic data.
- Provision authorised staff through the [booking and operations setup](stage-7.md). An active operator also needs a time-limited `pilot_release_authority` row for their verified Keycloak subject to approve readiness, approve cohort entries, and make release decisions. Keep this assignment under the deployment owner's access controls. Operators can review and pause the pilot. Auditors can read the records.
- Prepare approved geography, facilities, registration and public listings through the controlled directory workflow in [Stage 5](stage-5.md). The pilot accepts Harare and Bulawayo, plus Mutare, Chipinge and Checheche in Manicaland. Facility geography must resolve to an approved locality and province and match the public snapshot. The application form accepts submissions only from active staff for eligible facilities while onboarding is enabled. Applications do not grant publication or booking access.
- Approve facilities and individual listing snapshots with evidence references. A new snapshot, different booking mode, changed provider affiliation, changed geography, suspension, or withdrawal can take a listing out of scope until it has current approval. Add approved facilities and listings in small batches. Live booking remains disabled in enforced pilot mode. Publish an approved booking policy for request-mode offerings.

## Go or no-go

1. Attach evidence for each readiness check. Cover P0 acceptance, critical-logic coverage and scan findings, privacy and data rights, performance and accessibility, provider UAT, backup/restore and rollback, and monitoring/support. Keep the pilot in preparation if evidence is missing. The Stage 7 local results alone do not satisfy these checks.
2. Set the intended capabilities. Enable only functionality ready for the cohort. Map availability controls both map data and radius search. Message attempts are capped per Zimbabwe calendar day across workers. An attempt can include a retry or a send suppressed after claiming. Also confirm that the environment-level messaging toggle and approved transport settings are correct.
3. Use **Start read-only preview** after readiness and a first approved cohort are recorded. Validate public listing visibility and status, verify excluded listings are inaccessible through direct URLs and comparisons, and collect provider and patient feedback. New appointment requests remain closed in Preview.
4. Use **Open pilot requests** after Preview. This requires accepted evidence, a request-ready offering, an enabled booking flag, a current approved cohort, and disposition of open or overdue incidents. Reconcile booked requests and notifications with staff before increasing the cohort or limits.
5. To contain a release problem, use **Pause pilot**. Public discovery, provider applications, new requests and new dispatch stop. Existing authorised users retain access to appointment history and cancellation. A notification already handed off may arrive. Return through Preview and the evidence gate to reopen. Recording a failed readiness check also pauses a visible pilot.

## Daily launch review and continuation

Use the console's daily review to record listing accuracy and stale checks, search failures and zero results, new requests and confirmations, deliverability and review backlog, provider support and usability feedback, and incidents. The review saves the database counters as evidence. Note the dashboard time range and cohort in the review. The confirmation count is the number of today's new requests with a recorded confirmation, and can be compared with today's request count.

Cross-check search errors and empty results in Prometheus using the [monitoring setup](stage-7-runbooks.md). Use aggregated observations in the journal and keep patient details in approved support systems.

```promql
sum(increase(http_server_requests_seconds_count{uri="/api/v1/search",status=~"5.."}[24h]))
sum(increase(zimedis_discovery_search_total{result="empty"}[24h]))
```

Give each incident an owner, due date, and evidence reference. Resolve it or obtain release-authority acceptance with a current due date. Use **Approve pilot continuation** only after today's review has been saved, release evidence remains accepted, and no open or overdue accepted incidents remain. Record the decision reference and keep reviewing daily during launch. This approval is an explicit decision, not an automatic consequence of opening requests.

## Verification

Run `mvn -B verify` in `backend` with `ZIMEDIS_TEST_POSTGIS=true` and Docker running. The pilot integration test uses synthetic facilities and evidence to exercise the decision gate, geographic restrictions, snapshot reapproval, preview, booking, concurrent message caps, incident review, continuation and pause. Run the frontend type check and production build. Production telemetry, provider feedback, staging sign-offs and a real continuation decision remain outside this repository's automated evidence.
