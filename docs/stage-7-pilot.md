# Stage 7 pilot handoff

## Release notes

Patients can opt into generic booking messages and reminders using a verified contact. Booking confirmation still comes from the provider. Staff can view operations counts, review corrections and delivery failures, and suspend a directory entry when evidence warrants it. The web session requests MFA for provider and operations work. Booking requests continue when a notification attempt fails.

## Draft privacy and consent copy for review

> ZIMEDIS uses your verified account and booking details to send your request to the selected provider and show its status to you and the authorised staff handling it. A caregiver you authorise can manage the requests they submit for you while that grant remains active. Booking and review activity is recorded for support and security.
>
> Optional email or SMS messages use the contact verified by your sign-in provider. They contain a link to the portal and omit appointment details. You can turn either channel off under Booking notifications. Turning off messages does not cancel an appointment. To withdraw booking consent or revoke caregiver access, open the patient portal.

Before publication, the DPO and product owner must approve controller identity and contact information, purposes and authority, disclosure and processor details, retention, rights and complaint routes, and the wording of the separate opt-in notice.

## Support and training

- **Patient cannot find a confirmation:** ask for their appointment reference through the approved support channel. Have the patient sign into the portal and check the recorded status. A notification alone is not confirmation.
- **Patient received no message:** ask them to check the opted-in channel and verified contact in the portal. If the appointment exists, the provider can still handle it. Staff should check the delivery review queue before retrying.
- **Provider training:** practice confirming, declining, and offering an alternative on synthetic requests. Verify that staff only see their own tenant, that accepting an alternative still requires provider confirmation, and that cancelled or expired requests cannot be confirmed.
- **Operations training:** practice evidence-driven registration revocation, correction review, flag changes, CSV export as an auditor, notification review and the outage and restore drills. Invite the release authority to observe.

Collect the reviewer, date, evidence link and decision for each P0 test group, agreed critical-logic coverage, accessibility and constrained-network checks, actual restore exercise, high and critical findings, privacy and security sign-off, provider UAT, and alert and rollback verification. Stage 8 uses that record to decide whether to launch.
