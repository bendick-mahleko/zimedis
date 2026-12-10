CREATE TABLE pilot_release (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    phase text NOT NULL CHECK (phase IN ('PREPARATION','PREVIEW','OPEN','PAUSED')),
    revision bigint NOT NULL DEFAULT 0,
    booking_enabled boolean NOT NULL DEFAULT false,
    onboarding_enabled boolean NOT NULL DEFAULT false,
    maps_enabled boolean NOT NULL DEFAULT false,
    messaging_enabled boolean NOT NULL DEFAULT false,
    messages_per_day integer NOT NULL DEFAULT 0 CHECK (messages_per_day BETWEEN 0 AND 5000),
    first_opened_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
INSERT INTO pilot_release(singleton, phase) VALUES (true, 'PREPARATION');

CREATE TABLE pilot_release_authority (
    subject text PRIMARY KEY,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz
);
CREATE TABLE pilot_readiness_check (
    code text PRIMARY KEY,
    passed boolean NOT NULL DEFAULT false,
    evidence text,
    reviewed_by text,
    reviewed_at timestamptz,
    CHECK (NOT passed OR (evidence IS NOT NULL AND reviewed_by IS NOT NULL AND reviewed_at IS NOT NULL))
);
INSERT INTO pilot_readiness_check(code) VALUES
    ('P0_ACCEPTANCE'), ('COVERAGE_AND_SECURITY'), ('PRIVACY_AND_DATA_RIGHTS'),
    ('PERFORMANCE_AND_ACCESSIBILITY'), ('PROVIDER_UAT'), ('RECOVERY_AND_ROLLBACK'), ('MONITORING_AND_SUPPORT');

CREATE TABLE pilot_provider_application (
    facility_id uuid PRIMARY KEY REFERENCES facility(id),
    tenant_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED','WITHDRAWN')),
    requested_by text NOT NULL,
    requested_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE pilot_facility_approval (
    facility_id uuid PRIMARY KEY REFERENCES facility(id),
    tenant_id uuid NOT NULL,
    locality_id uuid NOT NULL REFERENCES locality(id),
    province_id uuid NOT NULL REFERENCES province(id),
    evidence text NOT NULL,
    approved_by text NOT NULL,
    approved_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    revoked_at timestamptz
);

ALTER TABLE public_directory_release ADD COLUMN pilot_revision uuid NOT NULL DEFAULT gen_random_uuid();
CREATE FUNCTION revise_pilot_release_snapshot() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.pilot_revision := gen_random_uuid();
    RETURN NEW;
END;
$$;
CREATE TRIGGER public_directory_release_pilot_revision BEFORE UPDATE ON public_directory_release
    FOR EACH ROW EXECUTE FUNCTION revise_pilot_release_snapshot();

CREATE TABLE pilot_offering_approval (
    offering_id uuid PRIMARY KEY REFERENCES service_offering(id),
    facility_id uuid NOT NULL REFERENCES facility(id),
    snapshot_revision uuid NOT NULL,
    booking_mode text NOT NULL CHECK (booking_mode IN ('CONTACT_ONLY','REQUEST')),
    service_id uuid NOT NULL REFERENCES catalogue_term(id),
    practitioner_id uuid REFERENCES practitioner(id),
    evidence text NOT NULL,
    approved_by text NOT NULL,
    approved_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    revoked_at timestamptz
);

CREATE VIEW pilot_eligible_facility AS
SELECT f.id, f.tenant_id, l.id AS locality_id, p.id AS province_id, p.name AS province_name, l.name AS locality_name
FROM facility f JOIN locality l ON l.id = f.locality_id JOIN province p ON p.id = l.province_id
JOIN data_source ls ON ls.id = l.source_id AND ls.approved_at <= statement_timestamp()
JOIN data_source ps ON ps.id = p.source_id AND ps.approved_at <= statement_timestamp()
JOIN data_source fs ON fs.id = f.source_id AND fs.approved_at <= statement_timestamp()
WHERE f.status = 'ACTIVE' AND (
    lower(btrim(p.name)) IN ('harare', 'bulawayo') OR
    (lower(btrim(p.name)) = 'manicaland' AND lower(btrim(l.name)) IN ('mutare','chipinge','checheche'))
);

CREATE VIEW pilot_eligible_offering AS
SELECT d.*
FROM public_discovery_offering d
JOIN pilot_eligible_facility f ON f.id = d.facility_id
JOIN public_directory_release r ON r.offering_id = d.offering_id
JOIN pilot_facility_approval a ON a.facility_id = f.id AND a.tenant_id = f.tenant_id
    AND a.locality_id = f.locality_id AND a.province_id = f.province_id AND a.revoked_at IS NULL
JOIN pilot_offering_approval o ON o.offering_id = d.offering_id AND o.facility_id = f.id
    AND o.snapshot_revision = r.pilot_revision AND o.booking_mode = d.booking_mode AND o.service_id = d.service_id
    AND o.practitioner_id IS NOT DISTINCT FROM d.practitioner_id AND o.revoked_at IS NULL
WHERE o.approved_at >= a.approved_at AND lower(btrim(d.province_name)) = lower(btrim(f.province_name))
    AND lower(btrim(d.locality_name)) = lower(btrim(f.locality_name));

CREATE VIEW pilot_public_offering AS
SELECT d.* FROM pilot_eligible_offering d
WHERE EXISTS (SELECT 1 FROM pilot_release WHERE phase IN ('PREVIEW','OPEN'));

CREATE TABLE pilot_message_budget (
    local_day date PRIMARY KEY,
    attempts integer NOT NULL CHECK (attempts >= 0)
);

CREATE TABLE pilot_release_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    action text NOT NULL,
    actor_subject text NOT NULL,
    target text NOT NULL,
    evidence text NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE pilot_daily_review (
    local_day date PRIMARY KEY,
    reviewer text NOT NULL,
    submitted_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    metrics jsonb NOT NULL,
    data_accuracy text NOT NULL,
    search_and_booking text NOT NULL,
    delivery_and_support text NOT NULL,
    incidents_and_feedback text NOT NULL
);

CREATE TABLE pilot_incident (
    id uuid PRIMARY KEY,
    summary text NOT NULL,
    owner text NOT NULL,
    due_on date NOT NULL,
    status text NOT NULL CHECK (status IN ('OPEN','RESOLVED','ACCEPTED')),
    disposition text,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (status = 'OPEN' OR disposition IS NOT NULL)
);
