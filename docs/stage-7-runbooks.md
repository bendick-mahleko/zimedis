# Stage 7 operating runbooks

## Deploy and roll back

1. Record the release commit, immutable images, migration range, owners, rollback image and planned window. Verify CI tests, SBOM, image scans, approved change records and source permissions.
2. Keep the staging and production services, credentials and recipient lists separate. Use TLS, private metrics access, approved email and SMS settings, a separate production identity realm, and non-development storage and secrets. Keep SMS and live booking off until approved. Route staging messages to a test inbox or provider sandbox.
3. Before migration, confirm encrypted backups and the restore target. Apply Flyway with the authorised migration role. Check readiness, anonymous search, sign-in, patient request, provider confirmation, staff restrictions, preference changes, and a test delivery on staging.
4. Confirm the monitoring targets and test an alert delivery to the on-call owner. Run the bounded smoke check on the approved deployment. Verify the provider inbox and worker review queue before expanding traffic.
5. On regression, pause notification delivery and live booking if affected. Restore the previous compatible image and verify paths again. Treat V6 as additive. Leave its tables in place during an application rollback. For database recovery use the approved restore procedure rather than reversing migrations on live data.

## Monitoring

Start from [the example scrape configuration](../infra/monitoring/prometheus.example.yml) and [alert rules](../infra/monitoring/zimedis-alerts.yml). Set `ZIMEDIS_MONITORING_SCRAPE_TOKEN` to a random secret of at least 32 characters. Provision the same secret through the scraper credentials file. Restrict the metrics endpoint to the monitoring network even when bearer authentication is configured. Configure an internal OIDC discovery endpoint in `ZIMEDIS_MONITORING_IDENTITY_PROBE_URL`. The database readiness check is available at `/actuator/health/readiness`.

Use the Operations summary for pending requests, imports and corrections, stale directory checks, the notification backlog, delivery reviews and audit activity. Use Prometheus for API availability and p95 latency, database waits, identity health and alert routing. Tune sample rules against the pilot workload. In environments where delivery is deliberately disabled, route or silence notification backlog alerts for that environment only. Keep booking and audit alerts active.

## Outage or delivery failure

1. Record start time, affected paths, recent changes, aggregate counts and the owner. Check API readiness, OIDC discovery, database connections and current alert state.
2. If notifications fail, keep request booking available. Use **Delivery review** and inspect the gateway using the delivery key shown on the record. Pause dispatch with the feature flag if the gateway cannot safely accept messages. Resume after checking a test receipt. Treat SMTP acceptance as distinct from arrival.
3. If identity fails, keep public discovery available and direct affected users to try booking sign-in again once service returns. If the database fails, use the status channel and restore procedure.
4. Record the resolution, any skipped or pending work, and the post-incident checks. Confirm existing appointments are still visible to their authorised owners.

## Stale directory data or suspected breach

- **Stale data:** review the current source, date and import conflicts. If the listing is unsafe, suspend it or revoke the registration with an evidence reference. Record a correction and publish the reviewed snapshot through the controlled process. Confirm it appears correctly in anonymous search.
- **Suspected disclosure:** contain the affected route or integration, preserve access and audit evidence, remove affected access or secrets through the authorised owner, and alert the incident lead and DPO through the approved contact path. Keep patient details out of incident chat and logs. The DPO owns notification obligations and approval.

## Backup and recovery

1. Run daily encrypted backups with continuous WAL archiving against the approved private backup location. Record the backup ID, timestamps, digest, encryption key reference and availability of the matching WAL. The operator should verify backup and restore alerts.
2. On recovery request, establish the target timestamp with the incident lead. Restore into an isolated PostgreSQL/PostGIS instance with dispatch disabled. Validate Flyway history, publication state, recent appointments, outbox leases, notification outcomes, and audit history. Reconcile any provider acceptance or receipts newer than the recovery point before resuming dispatch.
3. Record time to restore and recovered data checkpoint. The MVP targets are RPO four hours and RTO eight hours. Verify application smoke checks, obtain incident owner approval, switch traffic, and monitor queue age and errors.
4. Run scheduled restore drills against the actual staging backup tooling as well as the CI synthetic logical restore. Use the run results, rather than a successful synthetic dump, as production recovery evidence.
