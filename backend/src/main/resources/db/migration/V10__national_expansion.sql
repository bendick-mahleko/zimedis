CREATE TABLE national_capacity_evidence (
    id uuid PRIMARY KEY,
    environment text NOT NULL,
    measured_at timestamptz NOT NULL,
    duration_seconds integer NOT NULL CHECK(duration_seconds>0),
    concurrent_users integer NOT NULL CHECK(concurrent_users>0),
    search_rps numeric(10,2) NOT NULL CHECK(search_rps>0),
    search_p95_ms integer NOT NULL CHECK(search_p95_ms>0),
    error_basis_points integer NOT NULL CHECK(error_basis_points BETWEEN 0 AND 10000),
    practitioners integer NOT NULL CHECK(practitioners>=0),
    facilities integer NOT NULL CHECK(facilities>=0),
    accounts integer NOT NULL CHECK(accounts>=0),
    appointments integer NOT NULL CHECK(appointments>=0),
    daily_notifications integer NOT NULL CHECK(daily_notifications>=0),
    uptime_minutes integer NOT NULL CHECK(uptime_minutes>0),
    unavailable_seconds integer NOT NULL CHECK(unavailable_seconds>=0),
    evidence text NOT NULL,
    recorded_by text NOT NULL
);
CREATE TABLE national_recovery_evidence (
    id uuid PRIMARY KEY,
    environment text NOT NULL,
    exercised_at timestamptz NOT NULL,
    rpo_seconds integer NOT NULL CHECK(rpo_seconds>=0),
    rto_seconds integer NOT NULL CHECK(rto_seconds>0),
    failover_verified boolean NOT NULL,
    restore_verified boolean NOT NULL,
    evidence text NOT NULL,
    recorded_by text NOT NULL
);
CREATE TABLE national_province_rollout (
    code text PRIMARY KEY,
    name text NOT NULL UNIQUE,
    province_id uuid UNIQUE REFERENCES province(id),
    state text NOT NULL DEFAULT 'PLANNING' CHECK(state IN ('PLANNING','ENROLLING','OPEN','PAUSED')),
    minimum_listings integer CHECK(minimum_listings>0),
    minimum_districts integer CHECK(minimum_districts>0),
    verification_owner text,
    support_owner text,
    readiness_reference text,
    partner_reference text,
    capacity_id uuid REFERENCES national_capacity_evidence(id),
    recovery_id uuid REFERENCES national_recovery_evidence(id),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK(state<>'OPEN' OR (province_id IS NOT NULL AND minimum_listings IS NOT NULL AND minimum_districts IS NOT NULL
        AND verification_owner IS NOT NULL AND support_owner IS NOT NULL AND readiness_reference IS NOT NULL
        AND partner_reference IS NOT NULL AND capacity_id IS NOT NULL AND recovery_id IS NOT NULL))
);
-- Internal rollout codes. Source-backed geography is linked separately by an authorised operator.
INSERT INTO national_province_rollout(code,name) VALUES
    ('BUL','Bulawayo'),('HAR','Harare'),('MAN','Manicaland'),('MSC','Mashonaland Central'),('MSE','Mashonaland East'),
    ('MSW','Mashonaland West'),('MAS','Masvingo'),('MTN','Matabeleland North'),('MTS','Matabeleland South'),('MID','Midlands');

CREATE VIEW national_scale_gate AS
SELECT EXISTS(SELECT 1 FROM pilot_release WHERE phase='OPEN')
    AND NOT EXISTS(SELECT 1 FROM pilot_readiness_check WHERE NOT passed)
    AND NOT EXISTS(SELECT 1 FROM pilot_incident WHERE status='OPEN'
        OR (status='ACCEPTED' AND due_on < (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date))
    AND coalesce((SELECT d.outcome='SCALE'
        AND d.period_end BETWEEN (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date-89
            AND (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date
        AND (SELECT count(*) FROM pilot_learning_signoff s WHERE s.decision_id=d.id)=2
        FROM pilot_learning_decision d WHERE d.decided_at IS NOT NULL AND d.decided_at<=statement_timestamp()
        ORDER BY d.decided_at DESC,d.id DESC LIMIT 1),false) AS ready;

CREATE VIEW national_verified_province AS
SELECT r.code,r.state,p.id
FROM national_province_rollout r JOIN province p ON p.id=r.province_id
JOIN data_source s ON s.id=p.source_id AND s.approved_at<=statement_timestamp()
WHERE lower(btrim(p.name))=lower(r.name) AND p.verified_at BETWEEN statement_timestamp()-interval '1 year' AND statement_timestamp();

CREATE VIEW national_accepted_capacity AS
SELECT id,environment FROM national_capacity_evidence
WHERE measured_at BETWEEN statement_timestamp()-interval '90 days' AND statement_timestamp()
    AND duration_seconds>=1800 AND concurrent_users>=2000 AND search_rps>=250 AND search_p95_ms<=2000 AND error_basis_points<=10
    AND practitioners>=100000 AND facilities>=25000 AND accounts>=250000 AND appointments>=1000000 AND daily_notifications>=50000
    AND uptime_minutes>=40320 AND unavailable_seconds*1000::bigint<=uptime_minutes*60::bigint;
CREATE VIEW national_accepted_recovery AS
SELECT id,environment FROM national_recovery_evidence
WHERE exercised_at BETWEEN statement_timestamp()-interval '90 days' AND statement_timestamp()
    AND rpo_seconds<=900 AND rto_seconds<=7200 AND failover_verified AND restore_verified;

CREATE VIEW national_pilot_area AS
SELECT l.id AS locality_id FROM locality l JOIN province p ON p.id=l.province_id
WHERE lower(btrim(p.name)) IN ('harare','bulawayo')
    OR (lower(btrim(p.name))='manicaland' AND lower(btrim(l.name)) IN ('mutare','chipinge','checheche'));

CREATE OR REPLACE VIEW pilot_eligible_facility AS
SELECT f.id,f.tenant_id,l.id AS locality_id,p.id AS province_id,p.name AS province_name,l.name AS locality_name
FROM facility f JOIN locality l ON l.id=f.locality_id JOIN province p ON p.id=l.province_id
JOIN data_source ls ON ls.id=l.source_id AND ls.approved_at<=statement_timestamp()
JOIN data_source ps ON ps.id=p.source_id AND ps.approved_at<=statement_timestamp()
JOIN data_source fs ON fs.id=f.source_id AND fs.approved_at<=statement_timestamp()
WHERE f.status='ACTIVE' AND (EXISTS(SELECT 1 FROM national_pilot_area a WHERE a.locality_id=l.id)
    OR EXISTS(SELECT 1 FROM national_verified_province n WHERE n.id=p.id AND n.state IN ('ENROLLING','OPEN')));

CREATE FUNCTION national_current_registration(facility uuid,practitioner uuid,checked_at timestamptz) RETURNS boolean
LANGUAGE sql STABLE AS $$
SELECT checked_at BETWEEN statement_timestamp()-interval '1 month' AND statement_timestamp()
    AND (SELECT decision FROM directory_verification v WHERE v.facility_id=facility AND v.dimension='REGISTRATION'
        AND v.decided_at BETWEEN statement_timestamp()-interval '1 month' AND statement_timestamp()
        ORDER BY v.decided_at DESC,v.id DESC LIMIT 1)='APPROVED'
    AND (practitioner IS NULL OR (SELECT decision FROM directory_verification v WHERE v.practitioner_id=practitioner
        AND v.dimension='REGISTRATION' AND v.decided_at BETWEEN statement_timestamp()-interval '1 month' AND statement_timestamp()
        ORDER BY v.decided_at DESC,v.id DESC LIMIT 1)='APPROVED')
$$;

CREATE VIEW national_administrative_coverage AS
SELECT ld.locality_id,di.id AS district_id,di.province_id FROM locality_district ld
JOIN district di ON di.id=ld.district_id AND di.district_type='ADMINISTRATIVE'
JOIN data_source ds ON ds.id=di.source_id AND ds.approved_at<=statement_timestamp()
JOIN locality l ON l.id=ld.locality_id AND l.province_id=di.province_id;

CREATE VIEW national_province_coverage AS
SELECT c.province_id,count(DISTINCT d.offering_id) AS listings,count(DISTINCT c.district_id) AS districts
FROM pilot_eligible_offering d JOIN facility f ON f.id=d.facility_id
JOIN national_administrative_coverage c ON c.locality_id=f.locality_id
JOIN national_verified_province n ON n.id=c.province_id
WHERE national_current_registration(d.facility_id,d.practitioner_id,d.registration_checked_at)
GROUP BY c.province_id;

CREATE TABLE national_coverage_sample (
    province_id uuid PRIMARY KEY REFERENCES province(id),
    listings bigint NOT NULL CHECK(listings>=0),
    districts bigint NOT NULL CHECK(districts>=0),
    sampled_at timestamptz NOT NULL
);
CREATE FUNCTION national_refresh_coverage(target uuid) RETURNS integer LANGUAGE sql AS $$
WITH updated AS (
    INSERT INTO national_coverage_sample(province_id,listings,districts,sampled_at)
    SELECT r.province_id,coalesce(l.listings,0),coalesce(l.districts,0),statement_timestamp()
    FROM national_province_rollout r LEFT JOIN national_province_coverage l ON l.province_id=r.province_id
    WHERE r.province_id IS NOT NULL AND r.state IN ('ENROLLING','OPEN') AND (target IS NULL OR r.province_id=target)
    ON CONFLICT(province_id) DO UPDATE SET listings=excluded.listings,districts=excluded.districts,sampled_at=excluded.sampled_at
        WHERE national_coverage_sample.sampled_at<=excluded.sampled_at
    RETURNING province_id
)
SELECT count(*)::integer FROM updated
$$;

CREATE VIEW national_public_province AS
SELECT r.province_id FROM national_province_rollout r JOIN national_verified_province n ON n.id=r.province_id
JOIN national_coverage_sample c ON c.province_id=r.province_id AND c.sampled_at>statement_timestamp()-interval '5 minutes'
JOIN national_accepted_capacity cap ON cap.id=r.capacity_id
JOIN national_accepted_recovery rec ON rec.id=r.recovery_id AND rec.environment=cap.environment
WHERE r.state='OPEN' AND c.listings>=r.minimum_listings AND c.districts>=r.minimum_districts AND (SELECT ready FROM national_scale_gate);

CREATE OR REPLACE VIEW pilot_public_offering AS
SELECT d.* FROM pilot_eligible_offering d JOIN facility f ON f.id=d.facility_id JOIN locality l ON l.id=f.locality_id
WHERE EXISTS (SELECT 1 FROM pilot_release WHERE phase IN ('PREVIEW','OPEN'))
    AND CASE WHEN EXISTS(SELECT 1 FROM national_pilot_area a WHERE a.locality_id=l.id) THEN true
        WHEN l.province_id IN (SELECT province_id FROM national_public_province) THEN
            national_current_registration(d.facility_id,d.practitioner_id,d.registration_checked_at)
            AND EXISTS(SELECT 1 FROM national_administrative_coverage c WHERE c.locality_id=l.id)
        ELSE false END;

CREATE INDEX facility_locality_active_idx ON facility(locality_id,id) WHERE status='ACTIVE';
CREATE INDEX locality_district_district_idx ON locality_district(district_id,locality_id);

CREATE TABLE national_source_contract (
    source_id uuid PRIMARY KEY REFERENCES data_source(id),
    rollout_code text NOT NULL REFERENCES national_province_rollout(code),
    tenant_id uuid NOT NULL,
    partner_subject text UNIQUE NOT NULL,
    contract_version text NOT NULL CHECK(contract_version IN ('institutional-directory-v1','fhir-r4-location-v1')),
    agreement_reference text NOT NULL,
    expires_at timestamptz NOT NULL,
    max_age_hours integer NOT NULL CHECK(max_age_hours BETWEEN 1 AND 2160),
    revoked_at timestamptz
);
CREATE TABLE national_source_batch (
    batch_id uuid PRIMARY KEY REFERENCES import_batch(id),
    source_id uuid NOT NULL REFERENCES national_source_contract(source_id),
    external_reference text NOT NULL,
    contract_version text NOT NULL,
    tenant_id uuid NOT NULL,
    rollout_code text NOT NULL REFERENCES national_province_rollout(code),
    UNIQUE(source_id,external_reference)
);
CREATE TABLE national_facility_source_record (
    source_id uuid NOT NULL REFERENCES national_source_contract(source_id),
    external_id text NOT NULL,
    facility_id uuid NOT NULL UNIQUE REFERENCES facility(id),
    PRIMARY KEY(source_id,external_id)
);
CREATE TABLE national_directory_offering (
    facility_id uuid NOT NULL REFERENCES facility(id),
    service_id uuid NOT NULL REFERENCES catalogue_term(id),
    offering_id uuid NOT NULL UNIQUE REFERENCES service_offering(id),
    PRIMARY KEY(facility_id,service_id)
);
CREATE INDEX national_source_batch_source_idx ON national_source_batch(source_id,batch_id);

CREATE TABLE national_source_row_review (
    staging_id uuid PRIMARY KEY REFERENCES staging_record(id),
    locality_id uuid REFERENCES locality(id),
    existing_facility_id uuid REFERENCES facility(id),
    facility_type text,
    ownership text,
    evidence text NOT NULL
);

CREATE VIEW national_source_health AS
SELECT c.source_id,s.name,c.rollout_code,c.contract_version,c.max_age_hours,c.expires_at,c.revoked_at,
    last_batch.fetched_at AS last_received_at,coalesce(backlog.pending,0) AS pending_batches,
    CASE WHEN c.revoked_at IS NOT NULL OR c.expires_at<=statement_timestamp() OR s.approved_at IS NULL
        OR s.approved_at>statement_timestamp() THEN 'CLOSED'
        WHEN last_batch.fetched_at IS NULL OR last_batch.fetched_at<=statement_timestamp()-make_interval(hours=>c.max_age_hours)
        THEN 'STALE' ELSE 'CURRENT' END AS status
FROM national_source_contract c JOIN data_source s ON s.id=c.source_id
LEFT JOIN LATERAL (
    SELECT max(b.fetched_at) AS fetched_at FROM national_source_batch n JOIN import_batch b ON b.id=n.batch_id WHERE n.source_id=c.source_id
) last_batch ON true
LEFT JOIN LATERAL (
    SELECT count(*) AS pending FROM national_source_batch n JOIN import_batch b ON b.id=n.batch_id
    WHERE n.source_id=c.source_id AND b.status='REVIEW'
) backlog ON true;
