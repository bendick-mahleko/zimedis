# Stage 5 public discovery

Visit the Next.js home page to search, open service and provider profiles, view map locations, and compare up to four offerings for the same service. Search and comparison work without an account or location permission. Optional coordinates support distance and radius filters. Map tiles load on request. The text list shows location information independently of the map.

The web app uses `ZIMEDIS_API_URL` to reach Spring Boot at runtime. Compose supplies the internal API URL. For a local web process the default is `http://127.0.0.1:8080`. The anonymous API consists of `GET /api/v1/search`, `GET /api/v1/service-offerings/{id}` and the read-only `POST /api/v1/comparisons`. To paginate, send the returned `next` cursor as `after` with the original filters.

## Publishing pilot data

V4 adds a public projection that starts empty. A reviewer-approved release must explicitly list the fields that can be shared. Authorised publication writes the snapshot to `public_directory_release` and separately selects the approved price and aid rows. Record the approved source and review identity and use a transaction. Stage 3 and Stage 4 still need their production review and publication workflows. The Stage 5 fixture is synthetic and lives under test resources.

The public view filters out inactive and withdrawn records, disallowed registrations, expired affiliations and records with unapproved sources. Internal review evidence and unrelated directory fields stay outside API responses. Withdraw a snapshot with `withdrawn_at`, and remove its released price or aid links when they are withdrawn. Replace release links when the corresponding price or aid evidence changes. Directory responses are fetched fresh and display publication and check dates so that withdrawn data and old quotes are not silently reused.

## Comparison policy 1.0

The default preference weights are availability 30%, price 25%, distance 20%, medical aid 15% and accessibility 10%. Visitors can change these weights. The verified-only filter requires a current registration check. Equivalent offers share the same service identifier, and prices use the selected fee type and currency without conversion.

Price credit declines linearly up to the configured upper bound for the service, fee type and currency. No pilot price bounds have been approved or seeded. Distance credit declines linearly over 50 km. Full and partial aid acceptance earn full and half credit when the selected plan is current and unambiguous. A reported accessibility feature earns accessibility credit. Missing and stale inputs earn zero, as do availability inputs until an authoritative source exists. Scores break ties by data completeness and then offering ID. Price and aid details retain their own source and freshness labels.

## Verification

Run `mvn -B verify` in `backend` with `ZIMEDIS_TEST_POSTGIS=true` and Docker running to exercise Flyway V1–V4 and the anonymous search and comparison API on disposable PostGIS. GitHub Actions enables this test. Run `npm run build` and `npm run typecheck` in `frontend`.

The Stage 5 release gate requires approved pilot listings and ranking configuration, the agreed staging p95 and constrained-network measurements, and a WCAG 2.2 AA audit. The public listing remains empty until data is approved and published.
