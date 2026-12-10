# Stage 10 commercial and P1 workstreams

The migration creates six disabled release records. Set `ZIMEDIS_COMMERCIAL_ENABLED=true` only in an environment where release decisions are authorised. Each workstream also requires an open pilot with passing readiness checks, no open or overdue accepted incidents, a `SCALE` decision with both Stage 9 sign-offs and a measurement period ending within the last 90 days. An MFA operator with current pilot release authority records separate agreement or policy, privacy, acceptance-test and operational evidence for each approval. MFA operators can close workstreams from the commercial operations screen. Pause the pilot to close all six at once. Transaction and decision records are retained for authorised follow-up.

| Surface | Route |
|---|---|
| Patient payment, outreach, referral, review and directory help | `/booking/commercial` |
| Provider billing, outreach proposals, referrals and disputes | `/booking/provider/commercial` |
| Release authority, finance, moderation and partner configuration | `/booking/operations/commercial` |
| Public availability and aggregate patient experience | `/offerings/{offeringId}` |

## Subscriptions

Create a draft plan in Stage 7 Operations, then have an MFA finance operator record the current monthly price, currency and policy reference. Terms are versioned, and invoices retain the amount, currency and version at creation. Finance records a unique bank or ledger reference after matching the amount and currency against independent settlement evidence. A paid invoice activates the entitlement. Same-plan renewal extends the current term. A paid plan change starts a new term. The organisation can cancel and allow a free listing, with its published directory information and ranking continuing under the existing directory policies.

Provision a time-limited `commercial_finance_member` record for an existing operator through the controlled database administration process. Record the grant and expiry in the access register. Finance membership is separate from release authority. Reconcile open and paid invoices against the approved finance ledger before each reporting close. Validate local invoicing, tax, proration and term policies before using real funds.

## Payments and diaspora

The patient or an existing authorised caregiver who made the request can initiate checkout for a confirmed eligible appointment with a current published fixed fee. Receipts show payment reference, amount, currency and state. Booking confirmation and status stay under the appointment workflow. The payer requests a full refund and finance approves it against the settlement record.

Configure `ZIMEDIS_COMMERCIAL_PSP_URL`, `ZIMEDIS_COMMERCIAL_PSP_TOKEN`, `ZIMEDIS_COMMERCIAL_CHECKOUT_ORIGIN` and `ZIMEDIS_COMMERCIAL_PSP_RECEIPT_SECRET` with the approved payment adapter. The checkout hostname and port come from the approved HTTPS origin. The integration contract exposes `POST /checkouts` and `POST /refunds` over HTTPS. Both requests include the ZIMEDIS payment UUID, amount as a decimal string and currency. Refunds include the PSP transaction reference. A successful checkout returns JSON with `reference` and `checkoutUrl`. The adapter must honour the `Idempotency-Key` on retries. Card entry occurs at the PSP.

For `POST /api/v1/commercial/payment-receipt`, send `eventId`, `paymentId`, `reference`, `outcome`, `amount`, `currency` and, for `SETTLED` or `REFUNDED`, `reconciliationReference`. The third supported outcome is `EXPIRED`. Sign the exact UTF-8 body with HMAC-SHA256 using the integration secret and a prefix of Unix seconds followed by a period. Send the Unix seconds in `X-Zimedis-Timestamp` and lowercase hex in `X-Zimedis-Signature`. The receiver accepts a five-minute clock skew and processes a valid event once. Deliver conflicting or out-of-order events to finance for review. Retry ambiguous checkout or refund dispatch with the existing payment reference and keep signed receipts enabled during pauses to settle in-flight payments. Compare ledger, PSP and bank records when resolving discrepancies. When checkout is unavailable, the patient can contact the provider for payment options.

## Directory navigation

Use the optional Compose `commercial` profile for the internal FastAPI/LangGraph sidecar. Set `ZIMEDIS_COMMERCIAL_NAVIGATION_URL=http://navigation:8000/classify`, a shared `ZIMEDIS_COMMERCIAL_NAVIGATION_TOKEN` of at least 32 bytes and a daily `ZIMEDIS_COMMERCIAL_NAVIGATION_DAILY_BUDGET`. The sidecar has no host port or external network route in this profile. It classifies a limited set of English directory questions and returns an allowlisted topic or fallback. Spring returns text, citation title and a safe relative link from an approved, expiring corpus entry. No LLM vendor, patient identity, appointment access or clinical tool is used. Questions are neither retained nor included in access logs by the application.

Release authority must approve and maintain each guidance excerpt against an approved registry source. The directory is available on an unknown question or sidecar failure, exhausted budget, missing source or expired content. Generic emergency redirection, language coverage, accessibility and staffed escalation need local clinical and operational acceptance before release.

## Outreach and referrals

Providers can propose an event for an eligible offering. A different MFA operator approves it, and consented patients can register interest up to its capacity. Interest and cancellation produce in-app notices. Providers confirm attendance through their partner process. Patients can authorise a specific cross-provider referral for up to 30 days and withdraw it from the portal. The source provider sends the request and only the authorised destination can accept or decline it. The exchange carries coordination references and status. Deliver separate clinical materials only through the partners’ approved channels and use existing local emergency channels for urgent care.

## External scheduling

Configure `ZIMEDIS_COMMERCIAL_SCHEDULE_ORIGIN` as the exact approved HTTPS booking origin and `ZIMEDIS_COMMERCIAL_SCHEDULE_SECRET` as a separate signing secret. An MFA release authority provisions an eligible offering with its approved booking URL and executed contract reference. The adapter sends a signed snapshot to `POST /api/v1/commercial/schedule-receipt` using the same HMAC header format with the scheduling secret. Send `connectionId`, an immutable `eventId`, an increasing non-negative `revision` and up to 250 `slots` with `reference`, `startsAt` and `endsAt` in ISO 8601. Submit a higher revision for every refresh, including empty availability. The inbox deduplicates replayed IDs, ignores older revisions and atomically replaces an accepted snapshot. Invalid snapshots roll back and can be retried after correction.

Availability expires after ten minutes without a fresh snapshot. The partner booking page is the reservation authority. ZIMEDIS displays availability and hands off to the partner, with the existing manual request or provider contact route available during outages. Provider staff must check for external conflicts before confirming a manual request. Use the contract’s reconciliation and compensation procedure for partner-side disputes, and close or revoke the connection when safe handoff cannot be assured. Vendor-side reservation, cancellation and compensation are pending a contracted write-through integration and its double-booking tests.

## Experience feedback

Patients can submit one structured review per eligible completed appointment. Provider staff cannot review their own organisation’s appointment. Staff screens use an independent review reference and omit the appointment and patient identifiers. Reviews enter an MFA operator’s moderation queue, and providers can dispute published reviews using an evidence reference. A dispute removes the review from public aggregates until it is resolved. Public counts require responses from at least three distinct patients per offering, topic and experience. Reviews and subscriptions have no ranking weight.

## Acceptance evidence

Run `mvn -B -ntp verify` in `backend` with `ZIMEDIS_TEST_POSTGIS=true` and local Docker to verify the migration and synthetic contracts. Run `npm run typecheck` and `npm run build` in `frontend`. In `navigation`, run `uv run --python 3.13 --with-requirements requirements.txt python -m unittest -v`. The dependencies are hash-locked for packaging.

Production exit evidence requires actual agreements and privacy approvals, a licensed PSP test account and reconciliation drills, partner scheduling and outage acceptance, approved navigation content and safety evaluation, and staffed operational and moderation workflows. The synthetic fixtures use fictional approvals and provider references for automated verification.
