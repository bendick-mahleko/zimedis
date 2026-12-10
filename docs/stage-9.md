# Stage 9 pilot measurement and iteration

Open **Pilot measurement and iteration** from the [pilot release console](stage-8.md). Operators can review evidence, collect external monitoring counts, and record improvements. Auditors can read the dashboard. Patients can submit structured feedback from the booking portal. Staff for an approved facility can use provider feedback after MFA. The feedback process concerns the experience of using ZIMEDIS. It does not publish provider ratings or collect clinical narratives.

## Review a pilot cycle

1. Select the dates to review in Zimbabwe time. Cross-check the directory counts with manual registration, price, medical aid and location evidence. Create assigned work for stale or missing information.
2. Review zero results and profile opens alongside appointment requests, first provider response time, confirmation, cancellation and no-show outcomes. Compare the selected booking cohort with the preceding interval of the same length for patient retention.
3. Use feedback categories and recorded support workload to choose improvements in onboarding, relevance, listings, access on constrained networks, accessibility and provider routines. Keep personal information out of internal summaries and link to approved restricted evidence where substantiation is needed.
4. Verify each improvement with evidence from a follow-up check. Retain manual verification and internal scheduling as the pilot defaults. The initial search refinements include a clear way to broaden a search to the selected province and an explicit text result path.

## Metric definitions

| Metric | Definition |
|---|---|
| Current registration checks | Approved pilot offerings with a check within the prior calendar month. Directory completeness is current even when reviewing a historical activity window. |
| Zero-result rate | Empty measured searches divided by measured searches. The UI measures explicit search submissions on their first result page during Preview or Open. |
| Search-to-profile conversion | Measured searches that led to a first-page offering profile within 30 minutes. A search can count once. Unshown offerings, pagination, and opening staff profiles do not count as conversions. This measures search flows, not unique visitors. |
| Booking outcomes | Requests created during the review window after the pilot opened. Confirmation counts reflect at least one confirmation by the end of the window. Cancellation, completed and no-show counts use the last recorded state by then. |
| Provider response time | Mean time from request creation to a first confirmation, decline or alternative offer for responded requests. |
| Patient retention | Patients with at least one booking request in the preceding, same-length pilot window who also requested an appointment in the selected window, divided by patients in that preceding window. |
| Availability and support | Record daily successful and total samples from the independent availability monitor and the approved support contact and workload counts. The dashboard shows observed days. A missing sample denominator remains unavailable. |

Search observations do not store query text, network identifiers or accounts. The random result identifier links a search to only its own displayed offering IDs. Structured feedback uses the verified subject to deduplicate one response per audience, topic and Zimbabwe day. Reports expose aggregate counts without subjects or search identifiers. A scheduled cleanup removes search and feedback rows older than 90 days. Confirm that these purposes and retention are reflected in the reviewed privacy material before live use.

## Ranking changes

An authorised release operator can activate a price bound only for a service, currency and fee type with a matching approved pilot price and a verified ranking improvement. Provide a reference to the sample, method and review. A new numbered revision copies all unchanged bounds, keeps the prior revision available, and appears in public comparison results. To reverse a change, reactivate the prior version and record the reason. Missing or stale quotes remain disclosed and receive no price credit. Ranking neither represents clinical quality nor accepts paid placement.

## Assurance and continuation decision

Each quarter, record evidence of the security/privacy review and a restore drill. Reference the refreshed risk register, DPIA, threat model and operating procedures. The [operating runbooks](stage-7-runbooks.md) contain the incident and recovery steps. The console records evidence. It does not execute backups or certify their outcome.

Propose **Scale**, **Remediate**, **Pause** or **Narrow** using a dated measurement snapshot and evidence. Provision a verified active operations subject in `pilot_learning_reviewer` for each of the separate `BUSINESS` and `PRODUCT` roles, with an expiry. Both roles must sign using different accounts. A scale decision additionally requires an open pilot with recorded searches and requests, readiness, no blocking incident, this quarter's assurance evidence, and verified data quality and provider operations checks.

After launch continuation has been approved, adding a facility requires the latest signed decision to support scaling with a current review period. The release authority still approves the facility and its listings through Stage 8. Recording a decision alone does not open or pause production, change bookings or approve Stage 10 capabilities. Use the existing release controls to apply the authorised action.

## Verify

Run `mvn -B verify` in `backend` with `ZIMEDIS_TEST_POSTGIS=true` and Docker running. The pilot scenario exercises synthetic searches and bookings, distinct feedback audiences, deduplicated conversion, measurement windows, reviewed price revisions, and independent sign-offs. Run the frontend type check and production build. Real pilot outreach, quarterly assurance and the scale decision require operational evidence.
