# Stage 12 continuous operations and assurance

Open [Continuous assurance](../frontend/app/booking/operations/assurance/page.tsx) from Operations. The database schedules dated checks using Zimbabwe calendar days. Due work is queued once per control and date even when several application replicas run. Assign named owners before relying on the queue for production operations.

| Cadence | Work and evidence |
|---|---|
| Daily | Verify encrypted backup completion, WAL coverage, and backup alert routing |
| Weekly | Review corrections, outreach, privacy requests and retention, dependency inventories, patches, and vulnerability findings |
| Monthly | Review registration and price freshness, audit access, incident readiness, actual commercial results, public status, support and documentation |
| Quarterly | Check published contact details, repeat the restore and failover exercise on the target topology, and review the authorised security assessment |
| Every 182 days | Recheck geography and the scope and currency of data-source permissions |

Recording a failed check requires a corrective owner, deadline and evidence reference. A different operator verifies the corrective work before closing it. The Operations summary and Prometheus surface overdue assurance, privacy and incident-review work, plus releases awaiting rollback. Use the existing [pilot measurement console](stage-9.md) for user outcomes and availability and the [national rollout console](stage-11.md) for current provincial coverage. Record new corrective work against the affected control when trends fall outside the approved service levels.

## Directory and public information

Patients can report a correction from a published offering. The existing Operations correction queue records the decision. Verify the proposed information with its source and apply it through the reviewed directory publication workflow. A correction decision is recorded separately from changing the published listing. Freshness counts flag stale registrations and prices, missing or unverified contacts, geography due for review, upcoming outreach and open corrections. Record contact evidence against the current listing snapshot in the assurance queue. A republished snapshot requires a fresh contact review. Reconfirm future outreach events from commercial operations and record weekly evidence.

The public [service status page](../frontend/app/status/page.tsx) shows the original pilot scope, any open province expansions, approved public incident updates, recent promoted release notes and the active comparison policy version. [Support](../frontend/app/support/page.tsx) points to listing corrections, booking history and privacy requests. Review the existing [ranking policy](stage-9.md#ranking-changes) and sources on each published listing. Use the existing versioned ranking workflow for approved changes and rollback, and verify displayed missing values and provenance with the proposed revision.

## Privacy and audit

Verified users open and track their own cases at `/booking/privacy`. Operations provisions privacy officers by granting an expiring `assurance_privacy_officer` entry to an existing MFA operator. The officer claims a case before deciding it. Access approval opens a seven-day, authenticated export for the subject's booking account, their own appointments and their own payments. Record the request and its outcome in the approved evidence system. Any wider identity or processor export, manual correction or deletion uses the authorised process for that case and records fulfilment evidence before completion.

An approved restriction clears booking consent, revokes caregiver grants in both directions and clears message contacts and opt-ins. Authorised appointment history stays accessible. Lifting a restriction allows the user to give fresh consent and choose new opt-ins. The response target defaults to 30 days through `zimedis.assurance.privacy-response-days`. Configure it to the approved operating policy. The optional `zimedis.assurance.privacy-detail-retention-days` setting redacts submitted free text on completed, declined and cancelled cases in bounded batches. Zero disables redaction. Select a retention policy and account for preservation obligations before enabling it. The audit trail retains the case decision and redaction event.

Only a current MFA `AUDITOR` can read audit history. Each read is limited to a 31-day range, paginates at 100 events and records the investigation reference in the append-only audit log. Provide the application role with only the required query and insert privileges for that table. Handle archive and retention changes through controlled database administration.

## Change and incident decisions

1. Prepare a release record with the immutable artifact reference, scope, tested rollback plan, readiness evidence and the allowed p95 and error rate. Attach CI tests, relevant scans and SBOMs, privacy and acceptance evidence, and the previous compatible artifact.
2. Obtain independent MFA release authority. Use the approved deployment platform to apply a 1–25% canary and record its evidence in the console. Collect request, error and p95 measurements for that canary at the minimum sample specified by the draft.
3. Use the assessed result to control promotion. An assessment that passes the configured limits publishes the approved note. A failed assessment enters `ROLLBACK_REQUIRED` and disables the linked live-booking or notification-delivery flag if configured. The linked flag stays off while rollback evidence is pending. Restore routing or deploy the previous compatible image on the deployment platform and record the completed rollback evidence. The console records evidence and changes the linked runtime flag. Traffic splitting and image replacement run on the authorised deployment platform.
4. Open an incident with a named owner and evidence reference. Release authority publishes reviewed status text. Record containment, recovery and a post-incident deadline. An independent release authority verifies corrective work and records the post-incident review. Follow the [outage and restore runbooks](stage-7-runbooks.md) for the operational actions.

## Commercial and roadmap decisions

Finance operators with existing commercial finance grants review completed Zimbabwe calendar days. The report groups subscription settlements, signed PSP settlements and signed refunds by currency. Use separate bank, PSP and manual ledger records to reconcile the period. Save the verified ledger and finding references with the aggregate snapshot. Forecasts remain a planning input. The assurance report uses recorded financial events and avoids merging currencies or treating gross PSP payments as platform revenue.

Keep future topics in the roadmap review queue. Record discovery and risk evidence, then have a different release authority approve planning or defer the proposal. Plan approval changes the roadmap record only. Subsequent implementation requires its approved scope and release decision.

## Verification and scheduled CI

CI is configured to run weekly on the default branch and supports manual dispatch. The current pipeline verifies the application, builds runtime images, generates per-image CycloneDX inventories and gates images on high and critical vulnerabilities. The scheduled job also runs the Stage 11 disposable PostgreSQL recovery rehearsal and retains the result in CI. Review scan failures, prioritise remediation and attach evidence to the corresponding recurring check. Independent security assessments follow separately authorised scope and are recorded as evidence. [GitHub workflow schedule syntax](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-syntax#onschedule)

Run `mvn -B -ntp verify` in `backend` with `ZIMEDIS_TEST_POSTGIS=true`, and `npm run typecheck` and `npm run build` in `frontend`. Use `pwsh -File infra/checks/recovery-drill.ps1` for the synthetic recovery rehearsal. Endpoint contracts are in the [assurance API guide](assurance-api.md) and the existing authenticated generated OpenAPI document at `/v3/api-docs`.

The continuing release criteria are actual service reliability, data quality, privacy response, security and user-outcome evidence over time, plus verified closure of corrective work. Target-environment backup, security assessment, real incident response and deployment routing remain operational activities.
