CREATE TABLE assurance_control (
    code text PRIMARY KEY,
    title text NOT NULL,
    cadence_days integer NOT NULL CHECK(cadence_days BETWEEN 1 AND 366),
    next_due date NOT NULL,
    owner text
);
INSERT INTO assurance_control(code,title,cadence_days,next_due)
SELECT s.code,s.title,s.days,(statement_timestamp() AT TIME ZONE 'Africa/Harare')::date
FROM (VALUES
    ('REGISTRATION','Registration and price verification',30),
    ('CONTACTS','Directory contact freshness',90),
    ('OUTREACH','Outreach freshness',7),
    ('GEOGRAPHY','Geography and source permissions',182),
    ('CORRECTIONS','Directory correction review',7),
    ('PRIVACY','Privacy requests and retention review',7),
    ('AUDIT','Audit access review',30),
    ('PATCHES','Security patch review',7),
    ('DEPENDENCIES','Dependency and SBOM review',7),
    ('VULNERABILITIES','Vulnerability review',7),
    ('PENETRATION','Independent security assessment',90),
    ('BACKUPS','Encrypted backup and WAL evidence',1),
    ('RESTORE','Restore and failover rehearsal',90),
    ('INCIDENTS','Incident response readiness',30),
    ('COMMERCIAL','Commercial reconciliation review',30),
    ('PUBLIC_INFORMATION','Status, support and documentation review',30)
) AS s(code,title,days);

CREATE TABLE assurance_run (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    control_code text NOT NULL REFERENCES assurance_control(code),
    due_on date NOT NULL,
    status text NOT NULL DEFAULT 'DUE' CHECK(status IN ('DUE','PASSED','ACTION_REQUIRED','VERIFIED')),
    result_reference text,
    recorded_by text,
    recorded_at timestamptz,
    action_owner text,
    action_due date,
    resolution_reference text,
    resolved_by text,
    resolved_at timestamptz,
    UNIQUE(control_code,due_on),
    CHECK((status='DUE')=(recorded_by IS NULL AND recorded_at IS NULL AND result_reference IS NULL)),
    CHECK(status NOT IN ('ACTION_REQUIRED','VERIFIED') OR (action_owner IS NOT NULL AND action_due IS NOT NULL)),
    CHECK((status='VERIFIED')=(resolved_by IS NOT NULL AND resolved_at IS NOT NULL AND resolution_reference IS NOT NULL)),
    CHECK(resolved_by IS NULL OR resolved_by<>recorded_by)
);
CREATE INDEX assurance_run_open_idx ON assurance_run(due_on,id) WHERE status IN ('DUE','ACTION_REQUIRED');

CREATE TABLE assurance_privacy_officer (
    subject text PRIMARY KEY,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz
);
ALTER TABLE booking_account ADD COLUMN processing_restricted_at timestamptz;
ALTER TABLE booking_account ADD CONSTRAINT assurance_restricted_consent
    CHECK(processing_restricted_at IS NULL OR consent_version IS NULL);

CREATE TABLE assurance_privacy_request (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    subject text NOT NULL,
    kind text NOT NULL CHECK(kind IN ('ACCESS','CORRECTION','DELETION','RESTRICTION','LIFT_RESTRICTION')),
    state text NOT NULL DEFAULT 'SUBMITTED' CHECK(state IN ('SUBMITTED','IN_REVIEW','COMPLETED','DECLINED','CANCELLED')),
    details text,
    submitted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    due_on date NOT NULL,
    assigned_to text,
    decision_reference text,
    decision_message text,
    decided_at timestamptz,
    access_until timestamptz,
    CHECK(state NOT IN ('COMPLETED','DECLINED') OR (assigned_to IS NOT NULL AND decided_at IS NOT NULL
        AND decision_reference IS NOT NULL AND decision_message IS NOT NULL)),
    CHECK(access_until IS NULL OR (kind='ACCESS' AND state='COMPLETED'))
);
CREATE UNIQUE INDEX assurance_one_open_privacy_request ON assurance_privacy_request(subject,kind)
    WHERE state IN ('SUBMITTED','IN_REVIEW');
CREATE INDEX assurance_privacy_subject_idx ON assurance_privacy_request(subject,submitted_at DESC,id);
CREATE INDEX assurance_privacy_due_idx ON assurance_privacy_request(due_on,id) WHERE state IN ('SUBMITTED','IN_REVIEW');

ALTER TABLE directory_correction ADD COLUMN offering_id uuid REFERENCES service_offering(id);
ALTER TABLE directory_correction ADD COLUMN category text CHECK(category IN ('REGISTRATION','PRICE','CONTACT','LOCATION','ACCESSIBILITY','MEDICAL_AID'));
CREATE UNIQUE INDEX assurance_one_open_correction ON directory_correction(submitted_by,offering_id,category)
    WHERE status='PENDING' AND offering_id IS NOT NULL;

CREATE TABLE assurance_contact_verification (
    offering_id uuid PRIMARY KEY REFERENCES public_directory_release(offering_id),
    snapshot_revision uuid NOT NULL,
    checked_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    checked_by text NOT NULL,
    evidence text NOT NULL
);
ALTER TABLE commercial_outreach ADD COLUMN reviewed_at timestamptz;

CREATE TABLE assurance_incident (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    service text NOT NULL CHECK(service IN ('DIRECTORY','BOOKING','MESSAGING','PAYMENTS','IDENTITY','OTHER')),
    severity text NOT NULL CHECK(severity IN ('MINOR','MAJOR','CRITICAL')),
    state text NOT NULL DEFAULT 'INVESTIGATING' CHECK(state IN ('INVESTIGATING','MONITORING','RESOLVED','REVIEWED')),
    owner text NOT NULL,
    reference text NOT NULL,
    public_title text,
    public_update text,
    opened_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    resolved_at timestamptz,
    resolved_by text,
    resolution_reference text,
    review_due date,
    reviewed_by text,
    review_reference text,
    CHECK((public_title IS NULL)=(public_update IS NULL)),
    CHECK((state IN ('RESOLVED','REVIEWED'))=(resolved_at IS NOT NULL AND resolved_by IS NOT NULL
        AND resolution_reference IS NOT NULL AND review_due IS NOT NULL)),
    CHECK((state='REVIEWED')=(reviewed_by IS NOT NULL AND review_reference IS NOT NULL)),
    CHECK(reviewed_by IS NULL OR reviewed_by<>resolved_by)
);
CREATE INDEX assurance_incident_public_idx ON assurance_incident(updated_at DESC,id) WHERE public_title IS NOT NULL;

CREATE TABLE assurance_release (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    version text UNIQUE NOT NULL,
    artifact text NOT NULL,
    scope text NOT NULL,
    prepared_by text NOT NULL,
    readiness_reference text NOT NULL,
    rollback_reference text NOT NULL,
    flag_code text REFERENCES operations_feature_flag(code),
    minimum_requests integer NOT NULL CHECK(minimum_requests>0),
    max_p95_ms integer NOT NULL CHECK(max_p95_ms>0),
    max_error_bps integer NOT NULL CHECK(max_error_bps BETWEEN 0 AND 10000),
    state text NOT NULL DEFAULT 'DRAFT' CHECK(state IN ('DRAFT','CANARY','PROMOTED','ROLLBACK_REQUIRED','ROLLED_BACK')),
    canary_percent integer CHECK(canary_percent BETWEEN 1 AND 25),
    canary_started_at timestamptz,
    approved_by text,
    canary_reference text,
    assessment_reference text,
    requests integer,
    errors integer,
    p95_ms integer,
    release_note text,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK(approved_by IS NULL OR approved_by<>prepared_by),
    CHECK(state NOT IN ('CANARY','PROMOTED','ROLLBACK_REQUIRED') OR (approved_by IS NOT NULL AND canary_reference IS NOT NULL
        AND canary_started_at IS NOT NULL AND canary_percent IS NOT NULL)),
    CHECK(state<>'PROMOTED' OR (assessment_reference IS NOT NULL AND release_note IS NOT NULL AND requests IS NOT NULL
        AND errors IS NOT NULL AND p95_ms IS NOT NULL)),
    CHECK(requests IS NULL OR (requests>=0 AND errors BETWEEN 0 AND requests AND p95_ms>0))
);
CREATE UNIQUE INDEX assurance_release_flag_in_review ON assurance_release(flag_code)
    WHERE flag_code IS NOT NULL AND state IN ('CANARY','ROLLBACK_REQUIRED');
CREATE VIEW operations_effective_feature_flag AS
SELECT f.code,f.enabled AND NOT EXISTS(SELECT 1 FROM assurance_release r WHERE r.flag_code=f.code
    AND r.state='ROLLBACK_REQUIRED') AS enabled
FROM operations_feature_flag f;

CREATE TABLE assurance_commercial_review (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    start_on date NOT NULL,
    end_on date NOT NULL,
    metrics jsonb NOT NULL,
    ledger_reference text NOT NULL,
    finding_reference text NOT NULL,
    recorded_by text NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK(end_on>=start_on AND end_on-start_on<92)
);

CREATE TABLE assurance_roadmap_review (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    topic text NOT NULL CHECK(topic IN ('TELEMEDICINE','EHR','PRESCRIPTIONS','CLAIMS','PHARMACY','TRANSPORT','USSD','VOICE','SADC')),
    discovery_reference text NOT NULL,
    risk_reference text NOT NULL,
    proposed_by text NOT NULL,
    state text NOT NULL DEFAULT 'PROPOSED' CHECK(state IN ('PROPOSED','PLAN','DEFERRED')),
    decision_reference text,
    decided_by text,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK((state<>'PROPOSED')=(decision_reference IS NOT NULL AND decided_by IS NOT NULL)),
    CHECK(decided_by IS NULL OR decided_by<>proposed_by)
);

CREATE FUNCTION preserve_audit_record() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Audit events are append-only for ordinary operations';
END;
$$;
CREATE TRIGGER audit_event_preserve BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION preserve_audit_record();
