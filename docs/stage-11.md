# Stage 11 national expansion and resilient scale

The national operations screen is at `/booking/operations/national`. The migration creates ten rollout records in planning. The records use internal rollout codes and link to source-backed geography after review. The established Harare, Bulawayo and selected Manicaland pilot area keeps its existing release policy. [ZIMSTAT census geography](https://nada.zimstat.co.zw/index.php/catalog/77)

## Province rollout

1. Use MFA release authority to register or refresh province, district and locality records from a current approved source. Record administrative district links used for coverage. A health district can be linked separately.
2. Record the approved listing and administrative district coverage thresholds, named verification and support owners, readiness evidence and partner acceptance evidence. Obtain the current signed Stage 9 scale decision and start enrolment.
3. Reconcile facility drafts from authorised sources. In Operations, record current registration evidence. Prepare the offering and its reviewed public fields from the national dashboard. A request-mode offering needs the provider's current booking policy. Use the existing provider application, facility approval and offering approval under Pilot release.
4. Attach accepted capacity and recovery records from the same environment and approve publication. The release guard also checks the open pilot, its readiness and incident status, a recent signed scale decision, verified geography, current registration evidence, and the province's listing and district coverage. Coverage is counted at approval and refreshed once a minute by default. An expansion area closes if its coverage sample reaches five minutes old, and invalid individual registrations are suppressed immediately. The operations screen shows suspended publication when these checks fail. Operators can pause a single expansion area, and the original pilot pause remains global. Existing appointments remain accessible to authorised users.

All staff routes require verified booking identity and MFA. Standard operators can review imports and pause a province. Release authority is required for changing approved geography, registering partner contracts, recording capacity and recovery evidence, preparing offerings, and opening provinces.

| Purpose | Route under `/api/v1/national/operations` |
|---|---|
| Verify or refresh geography | `POST /provinces/{code}/geography/province`, `/district`, `/locality` |
| Read and manage enrolment | `GET /provinces`, `POST /provinces/{code}/configure`, `POST /provinces/{code}/decision` |
| Review signed-off test records | `GET /evidence`, `POST /evidence/capacity`, `POST /evidence/recovery` |
| Locate reconciled facilities | `GET /facilities?province=MAS` with optional `after` cursor |
| Prepare or refresh a reviewed listing | `POST /facilities/{id}/offerings` |

Geography writes accept `sourceId` and `evidence`. A district also takes its approved `code`, `name` and `type` (`ADMINISTRATIVE` or `HEALTH`). A locality takes a `districtId`, `name`, optional matched `existingLocalityId` and an optional latitude/longitude pair. Refreshing a prepared listing changes its snapshot revision and requires Pilot offering reapproval.

## Institutional directory feeds

Start with an approved source registry entry and an executed contract. Provision a dedicated OAuth service account in the configured issuer with audience `zimedis-institutional`. Register its exact subject via `POST /api/v1/national/operations/sources/{sourceId}/configure`. Supply `rolloutCode`, `tenantId`, `partnerSubject`, `contractVersion`, `agreementReference`, `expiresAt` and `maxAgeHours`. Use a separate approved source for a new contract scope or version.

The partner submits a UTF-8 JSON directory export to `POST /api/v1/national/sources/{sourceId}/batches/{reference}` with `Zimedis-Contract` matching the registered version and its bearer token. An MFA operator can upload the same approved export to the corresponding `/api/v1/national/operations/sources/{sourceId}/batches/{reference}` route if the feed is unavailable. Requests are bounded to 128 KiB and 100 locations.

| Contract | Input |
|---|---|
| `institutional-directory-v1` | `facilities` array with `externalId`, `name`, `province`, and `locality` |
| `fhir-r4-location-v1` | FHIR R4 collection Bundle with active physical Location entries, `id`, `name`, and an address with Zimbabwe country, province in `state` and locality in `city` |

The adapters retain four directory fields per location. FHIR submissions are restricted to Location resources. Repeat the same reference for transient errors using bounded backoff and the same directory data. A conflicting reference or geography requires operator reconciliation. [HL7 FHIR R4 Location](https://hl7.org/fhir/R4/location.html) · [HL7 FHIR R4 Bundle](https://hl7.org/fhir/R4/bundle.html)

The national dashboard lists incoming batches and source-specific freshness. An operator other than the submitter reviews each row and matches it to a verified locality. They can link a facility in the contracted tenant or create a private draft, then reconcile the batch. Review unmatched records against the approved register and correct the evidence or reject the row. The same source cannot use an external location identifier to replace an existing facility identity. A revoked or expired contract closes intake. Use the Stage 7 directory controls when a source permission or registration is withdrawn. Prometheus measures stale sources, pending reconciliation and suspended national publication without exporting source payloads.

## Capacity and recovery evidence

Run the backend regression suite with `ZIMEDIS_TEST_POSTGIS=true`, and run the frontend type check and production build. Use a disposable, freshly Flyway-migrated PostGIS database named `zimedis_capacity` for the synthetic workload. Keep notification transports disabled and route the test API to loopback. The seed aborts on a different database name or a populated source registry. It creates fictional data and synthetic opening evidence solely to exercise the enforced directory path.

```text
psql -d zimedis_capacity -f infra/checks/national-capacity-seed.sql
psql -d zimedis_capacity -v practitioners=100000 -v facilities=25000 -v accounts=250000 -v appointments=1000000 -v notifications=50000 -f infra/checks/national-capacity-seed.sql
node infra/checks/national-capacity.mjs http://127.0.0.1:8080 2000 275 1800
pwsh -File infra/checks/recovery-drill.ps1
```

Use the first seed command for a small run and the second on a separate fresh database for the mature dataset. The load client reports active simulated sessions, peak requests in flight, successful search throughput, failures and p95. Set `ZIMEDIS_CAPACITY_OFFERINGS` to two comma-separated synthetic offering IDs from the seed to add detail and comparison requests. Use authenticated booking tests and an isolated notification sink to substantiate the remaining mixed workload. A populated notification queue demonstrates data volume. Delivery throughput requires a worker run and measured completion. Record the actual dataset and results, including timeouts and dropped operations.

Capacity evidence records take the environment, measurement time, duration, concurrent users, successful search RPS, p95, failure basis points, actual tested dataset and daily delivery volumes, observed uptime window and downtime, and supporting evidence. Opening requires at least a 30-minute test with 2,000 concurrent sessions, 250 successful search requests per second, search p95 at most 2 seconds and errors at most 0.1%. It also requires 100,000 practitioners, 25,000 facilities, 250,000 accounts, 1 million appointments and 50,000 daily notifications at the tested scale, plus at least 28 days of 99.9% availability. Collect availability from external observation across the service boundary.

The disposable Docker drill restores a logical backup, verifies a replicated marker, stops its test primary, promotes its standby and verifies a new write. The script reports its own elapsed times and marker loss. Repeat recovery in the candidate environment every quarter. Use durable encrypted PostgreSQL backups and WAL archiving, fence the former writer before promotion, reconnect application pools, and verify consent, directory and booking integrity before resuming writes. Collect observed data loss in seconds and elapsed time to restore service. The release gate accepts current evidence with RPO at most 900 seconds, RTO at most 7,200 seconds and successful backup restore and failover checks. Evidence expires after 90 days.

### Local verification baseline

| Synthetic dataset | Offered search requests/sec | Successful search requests/sec | Search p95 for successful requests | Search timeouts |
|---|---:|---:|---:|---:|
| 1,250 public listings, 10,000 appointments | 10 | 9.95 | 1.55 s | 0 |
| 12,500 public listings, 100,000 appointments | 25 | 2.32 | 5.72 s | 566 of 624 |

The larger local run failed the latency and error limits. The disposable recovery rehearsal restored the backup in four seconds and promoted the standby in two seconds with zero marker loss. Both results describe the synthetic local environment. The production capacity and recovery gates require target-environment evidence.

Use measured saturation and reliability to decide when to introduce a readiness-aware load balancer, stateless replicas, dedicated notification workers or database failover infrastructure. Share the existing session encryption key and OIDC configuration across web replicas, and use the same PostgreSQL writer endpoint for bookings and discovery. Keep Flyway execution controlled during deployment. Notification workers already use leases and `SKIP LOCKED`. Place workers on a private network and disable delivery on interactive API replicas when separating pools. Keep the existing pilot message budget until a separately approved delivery capacity and budget change. A replicated cache or OpenSearch needs evidence that the extra service improves the measured workload and preserves publication and privacy controls.

Production rollout requires approved geographic and directory sources, trained verification and support teams, real partner acceptance, mature load results, monitored uptime and a recovery exercise on the target topology. Local fixtures and the disposable drill support verification of the implementation.
