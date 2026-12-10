CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Explicit, reviewed public fields. Directory, import and verification evidence stay private.
CREATE TABLE public_directory_release (
    offering_id uuid PRIMARY KEY REFERENCES service_offering(id),
    source_id uuid NOT NULL REFERENCES data_source(id),
    reviewed_by text NOT NULL CHECK (btrim(reviewed_by) <> ''),
    published_at timestamptz NOT NULL,
    withdrawn_at timestamptz,
    facility_name text NOT NULL,
    practitioner_name text,
    service_name text NOT NULL,
    specialties text[] NOT NULL DEFAULT '{}',
    province_name text NOT NULL,
    districts text[] NOT NULL DEFAULT '{}',
    locality_name text NOT NULL,
    address text,
    public_contact text,
    ownership text NOT NULL,
    aliases text[] NOT NULL DEFAULT '{}',
    languages text[] NOT NULL DEFAULT '{}',
    age_groups text[] NOT NULL DEFAULT '{}',
    accessibility text[] NOT NULL DEFAULT '{}',
    modality text,
    referral_required boolean,
    outreach boolean,
    location geography(Point, 4326),
    registration_checked_at timestamptz,
    search_text text NOT NULL
);
CREATE FUNCTION index_public_directory_release() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.search_text := lower(concat_ws(' ', NEW.service_name, NEW.facility_name, NEW.practitioner_name,
        NEW.province_name, NEW.locality_name, array_to_string(NEW.districts, ' '),
        array_to_string(NEW.specialties, ' '), array_to_string(NEW.aliases, ' ')));
    RETURN NEW;
END;
$$;
CREATE TRIGGER public_directory_release_search_text
    BEFORE INSERT OR UPDATE ON public_directory_release
    FOR EACH ROW EXECUTE FUNCTION index_public_directory_release();
CREATE INDEX public_directory_release_location_idx ON public_directory_release USING gist (location);
CREATE INDEX public_directory_release_search_idx ON public_directory_release USING gin (search_text gin_trgm_ops);

CREATE TABLE public_directory_price (
    price_id uuid PRIMARY KEY REFERENCES service_price(id)
);
CREATE TABLE public_directory_aid (
    acceptance_id uuid PRIMARY KEY REFERENCES aid_acceptance(id)
);
CREATE TABLE public_comparison_price_bound (
    policy_version text NOT NULL,
    service_id uuid NOT NULL REFERENCES catalogue_term(id),
    currency char(3) NOT NULL CHECK (currency IN ('USD', 'ZWG')),
    fee_type text NOT NULL,
    upper_amount numeric(19,4) NOT NULL CHECK (upper_amount > 0),
    PRIMARY KEY (policy_version, service_id, currency, fee_type)
);

CREATE VIEW public_discovery_offering AS
SELECT r.offering_id, r.published_at, r.facility_name, r.practitioner_name,
       r.service_name, r.specialties, r.province_name, r.districts, r.locality_name,
       r.address, r.public_contact, r.ownership, r.aliases, r.languages, r.age_groups,
       r.accessibility, r.modality, r.referral_required, r.outreach, r.location,
       r.registration_checked_at, r.search_text, s.name AS source_name,
       o.service_id, f.id AS facility_id, p.id AS practitioner_id, o.booking_mode
FROM public_directory_release r
JOIN data_source s ON s.id = r.source_id AND s.approved_at <= statement_timestamp()
JOIN service_offering o ON o.id = r.offering_id AND o.active
JOIN catalogue_term t ON t.id = o.service_id AND t.kind IN ('SERVICE', 'PROCEDURE')
JOIN catalogue_version cv ON cv.id = t.version_id AND cv.status = 'APPROVED'
JOIN data_source cs ON cs.id = cv.source_id AND cs.approved_at <= statement_timestamp()
LEFT JOIN practitioner_role pr ON pr.id = o.practitioner_role_id
JOIN facility f ON f.id = COALESCE(o.facility_id, pr.facility_id) AND f.status = 'ACTIVE'
JOIN data_source fs ON fs.id = f.source_id AND fs.approved_at <= statement_timestamp()
LEFT JOIN practitioner p ON p.id = pr.practitioner_id
LEFT JOIN data_source ps ON ps.id = p.source_id
LEFT JOIN LATERAL (
    SELECT decision FROM directory_verification
    WHERE facility_id = f.id AND dimension = 'REGISTRATION' AND decided_at <= statement_timestamp()
    ORDER BY decided_at DESC, id DESC LIMIT 1
) fv ON true
LEFT JOIN LATERAL (
    SELECT decision FROM directory_verification
    WHERE practitioner_id = p.id AND dimension = 'REGISTRATION' AND decided_at <= statement_timestamp()
    ORDER BY decided_at DESC, id DESC LIMIT 1
) pv ON true
WHERE r.withdrawn_at IS NULL AND r.published_at <= statement_timestamp()
  AND (fv.decision IS NULL OR fv.decision = 'APPROVED')
  AND (pv.decision IS NULL OR pv.decision = 'APPROVED')
  AND (pr.id IS NULL OR (p.status = 'ACTIVE' AND ps.approved_at <= statement_timestamp()
      AND daterange(pr.valid_from, pr.valid_to, '[)') @> (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date));

CREATE VIEW public_discovery_price AS
SELECT p.id, p.offering_id, p.amount, p.currency, p.fee_type, p.price_kind,
       p.valid_from, p.verified_at, s.name AS source_name
FROM public_directory_price release
JOIN service_price p ON p.id = release.price_id
JOIN data_source s ON s.id = p.source_id AND s.approved_at <= statement_timestamp()
WHERE daterange(p.valid_from, p.valid_to, '[)') @> (statement_timestamp() AT TIME ZONE 'Africa/Harare')::date;

CREATE VIEW public_discovery_aid AS
SELECT a.id, a.offering_id, p.id AS plan_id, p.name AS plan_name, m.name AS society_name,
       a.acceptance, a.direct_billing, a.verified_at, s.name AS source_name
FROM public_directory_aid release
JOIN aid_acceptance a ON a.id = release.acceptance_id
JOIN aid_plan p ON p.id = a.plan_id
JOIN aid_society m ON m.id = p.society_id
JOIN data_source s ON s.id = a.source_id AND s.approved_at <= statement_timestamp();

CREATE INDEX directory_verification_facility_registration_idx ON directory_verification(facility_id, decided_at DESC, id DESC)
    WHERE dimension = 'REGISTRATION' AND facility_id IS NOT NULL;
CREATE INDEX directory_verification_practitioner_registration_idx ON directory_verification(practitioner_id, decided_at DESC, id DESC)
    WHERE dimension = 'REGISTRATION' AND practitioner_id IS NOT NULL;
