# Stage 6 appointment requests

The patient portal is at `/booking`. Open a published request-mode offering to submit an appointment request. The provider queue at `/booking/provider` uses Keycloak MFA and a current provider or receptionist membership for the appointment's tenant. Appointment requests start pending. Only an authorised provider can confirm them. Patients can accept alternatives, cancel, or request a new time for a confirmed appointment.

## Local setup

Set the existing database and Keycloak bootstrap variables from the [Stage 2 notes](stage-2.md) and generate a local web session key with the command below. Then run `docker compose up --build` and open `http://localhost:3000`.

```powershell
$env:ZIMEDIS_SESSION_KEY = node -p "require('node:crypto').randomBytes(32).toString('base64url')"
```

Compose imports the development `zimedis` realm on first startup. Use **Sign in or register** to create a Keycloak identity and verify its email through the local mail inbox at `http://localhost:8025`. Open the patient portal to create a booking account and accept the current consent notice. The browser has an encrypted, HTTP-only web cookie that lasts up to five minutes. The web server exchanges the authorization code with PKCE and forwards the bearer token to Spring Boot.

For staff, provision the verified identity in Keycloak and assign the **Configure OTP** required action for staff who have yet to enroll. Create a `booking_provider_membership` row with the Keycloak subject, the verified tenant UUID, and role `PROVIDER` or `RECEPTIONIST`. The provider sign-in requests authentication level 2 with TOTP. The API checks the booking audience, verified email and level 2 claim, then checks tenant membership on each protected provider operation. Use the same trust requirements when provisioning a staging realm. The realm configuration follows the [Keycloak step-up authentication guide](https://www.keycloak.org/docs/26.0.8/server_admin/).

Before accepting requests, publish an approved offering as described in the [Stage 5 notes](stage-5.md) and add a versioned `booking_policy` row for its facility. Keep policy versions immutable so that existing appointments retain the agreed terms. A contact-only offering or one without a current policy cannot accept requests. The portal sends the accepted policy version with the request. Set `revoked_at` on a staff membership to end access.

Patients can grant and revoke appointment delegation using a caregiver's booking account code. Grant expiry is limited to 90 days. The caregiver can access only requests they submitted under a current grant. Consent withdrawal blocks new requests and delegated access. The patient can still view or cancel existing appointments.

## Schedules and expiry

Live booking defaults to disabled. Keep `ZIMEDIS_BOOKING_LIVE_ENABLED=false` for the request-booking pilot. For a test with an approved live offering, a provider can open `/booking/provider/schedule/{offeringId}` to add explicit slot windows and capacity.

PostgreSQL locks the requested slot during allocation and confirmation. A hold lasts up to 15 minutes. A confirmed live appointment keeps its original slot while a replacement is held, and the provider must confirm the new slot before the original is released. Manual requests expire after seven days or at the requested time, whichever comes first. The scheduled expiry worker records transitions and releases expired holds. Booking requests use a UUID in the `Idempotency-Key` header and return the same appointment reference when the same request is retried.

## Verification and release

Run `mvn -B verify` in `backend` with `ZIMEDIS_TEST_POSTGIS=true` and Docker running for the booking and discovery integration tests. Run `npm run typecheck` and `npm run build` in `frontend`.

The pilot release gate requires provider UAT, approved provider policies and production identity configuration. The Compose realm and mail inbox are for development. Stage 7 owns operational appointment notifications. No appointments, identities or memberships are seeded in production migrations.
