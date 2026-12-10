# Stage 7 notifications and operations

The patient portal links to notification preferences at `/booking/notifications`. Operators sign in with MFA at `/booking/operations`. Provision their verified Keycloak subject in `operations_membership` with role `OPERATOR` or `AUDITOR` and an expiry. Auditors can view record summaries and export aggregate counts. Operators can review records, change flags, and close or requeue delivery reviews. Operations changes and exports are audited.

The console manages booking account access, directory suspensions, registration decisions, district and locality names, catalogue retirement, aid-plan names, correction decisions, draft plan names, and feature flags. A correction approval records the review decision. The separate publication process applies the approved change to the directory. Geography edits do not rewrite already published snapshots. Draft plans do not enable billing. Approved-source acquisition and provider onboarding still depend on their earlier workflows.

## Notification setup

- Delivery is off by default. In development set `ZIMEDIS_NOTIFICATIONS_ENABLED=true` before starting Compose. The configured SMTP service is the local Mailpit inbox. Patients have to agree to booking and opt in to email separately.
- For a staging SMTP service configure `SPRING_MAIL_HOST`, `SPRING_MAIL_PORT`, secrets-backed `SPRING_MAIL_USERNAME` and `SPRING_MAIL_PASSWORD`, `ZIMEDIS_SMTP_AUTH=true`, `ZIMEDIS_SMTP_STARTTLS=true`, `ZIMEDIS_NOTIFICATIONS_EMAIL_ENABLED=true`, and the approved sender in `ZIMEDIS_NOTIFICATIONS_EMAIL_FROM`. Use the HTTPS booking URL in `ZIMEDIS_NOTIFICATIONS_BOOKING_URL`.
- SMS requires an approved gateway adapter, `ZIMEDIS_NOTIFICATIONS_SMS_URL`, `ZIMEDIS_NOTIFICATIONS_SMS_TOKEN`, and trusted identity claims `phone_number` and `phone_number_verified`. The development realm supports email verification. An SMS adapter receives `{"to":"+263…","text":"…"}` and must durably deduplicate by the `Idempotency-Key` header. On acceptance it returns `{"reference":"…"}`. Keep the channel disabled until that contract and phone verification have been tested.
- For SMS receipts configure `ZIMEDIS_NOTIFICATIONS_SMS_RECEIPT_SECRET` and the callback `POST /api/v1/notifications/sms-receipts`. Send an epoch second in `X-Zimedis-Timestamp` and a lowercase hex HMAC-SHA256 of the timestamp, a dot, and the raw body in `X-Zimedis-Signature`. The JSON has `eventId`, `reference` and `outcome` (either `DELIVERED` or `FAILED`). The API deduplicates receipts and distinguishes gateway acceptance from delivery. SMTP reports acceptance only.

Booking changes and their initial notification events share one database transaction. Dispatch happens afterward. A message contains a generic update or reminder and a link to the patient portal. It excludes names, clinic names, appointment references, dates and health information. Opt-out removes the stored destination and suppresses queued sends. A send already handed to a provider may still arrive. Requests older than a day are not replayed after an outage. A provider confirmation can schedule a reminder up to 24 hours before the appointment. An expired or replaced appointment time suppresses the obsolete reminder.

Retries back off and stop after five automated attempts. SMS retries reuse the same delivery key. Use **Delivery review** to defer to the gateway record before requeueing an uncertain SMS. Resolve uncertain SMTP acceptance with the SMTP operator. The worker leaves it in review instead of automatically sending a duplicate. The operations flag `NOTIFICATION_DELIVERY` pauses delivery. It works alongside the environment switch.

## Monitoring and support

See [deployment, incident and recovery runbooks](stage-7-runbooks.md) for staging configuration, Prometheus, launch checks, backup and recovery. The [pilot handoff](stage-7-pilot.md) contains release notes, draft privacy copy, and operator training.

CI runs the PostGIS acceptance scenarios, including failure isolation, opt-out, signed receipt deduplication, and a synthetic database dump/restore. It publishes JaCoCo coverage, an SBOM, and blocks application images with high or critical vulnerability findings using [Trivy](https://github.com/aquasecurity/trivy-action). From a running local or authorised staging instance use `node infra/checks/smoke.mjs http://localhost:8080` for a bounded readiness and search check.

Production sign-off still requires the agreed critical-logic coverage target, scanning and remediation evidence, staging performance and accessibility tests, provider and patient UAT, monitoring and incident drills, encrypted backup and recovery evidence, and privacy/security approval. The synthetic restore test does not measure production recovery objectives.
