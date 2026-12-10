CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE facility (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    name text NOT NULL,
    facility_type text NOT NULL,
    ownership text NOT NULL,
    registration_reference text,
    locality_id uuid REFERENCES locality(id),
    address text,
    public_contact text,
    status text NOT NULL CHECK (status IN ('DRAFT', 'ACTIVE', 'CLOSED', 'SUSPENDED')),
    source_id uuid NOT NULL REFERENCES data_source(id),
    verified_at timestamptz,
    version bigint NOT NULL DEFAULT 0
);
CREATE TABLE department (
    id uuid PRIMARY KEY,
    facility_id uuid NOT NULL REFERENCES facility(id),
    name text NOT NULL,
    UNIQUE (facility_id, name)
);
CREATE TABLE practitioner (
    id uuid PRIMARY KEY,
    display_name text NOT NULL,
    council text,
    registration_reference text,
    status text NOT NULL CHECK (status IN ('DRAFT', 'ACTIVE', 'SUSPENDED', 'INACTIVE')),
    source_id uuid NOT NULL REFERENCES data_source(id),
    verified_at timestamptz,
    version bigint NOT NULL DEFAULT 0,
    CHECK ((council IS NULL) = (registration_reference IS NULL))
);
CREATE UNIQUE INDEX practitioner_registration_unique ON practitioner (lower(council), lower(registration_reference)) WHERE council IS NOT NULL;
CREATE TABLE practitioner_specialty (
    practitioner_id uuid NOT NULL REFERENCES practitioner(id),
    specialty_id uuid NOT NULL REFERENCES catalogue_term(id),
    PRIMARY KEY (practitioner_id, specialty_id)
);
CREATE TABLE practitioner_role (
    id uuid PRIMARY KEY,
    practitioner_id uuid NOT NULL REFERENCES practitioner(id),
    facility_id uuid NOT NULL REFERENCES facility(id),
    department_id uuid REFERENCES department(id),
    valid_from date NOT NULL,
    valid_to date,
    CHECK (valid_to IS NULL OR valid_to > valid_from),
    EXCLUDE USING gist (practitioner_id WITH =, facility_id WITH =, daterange(valid_from, valid_to, '[)') WITH &&)
);
CREATE TABLE service_offering (
    id uuid PRIMARY KEY,
    service_id uuid NOT NULL REFERENCES catalogue_term(id),
    facility_id uuid REFERENCES facility(id),
    practitioner_role_id uuid REFERENCES practitioner_role(id),
    booking_mode text NOT NULL CHECK (booking_mode IN ('CONTACT_ONLY', 'REQUEST', 'LIVE')),
    active boolean NOT NULL DEFAULT false,
    CHECK (num_nonnulls(facility_id, practitioner_role_id) = 1)
);
CREATE TABLE service_price (
    id uuid PRIMARY KEY,
    offering_id uuid NOT NULL REFERENCES service_offering(id),
    amount numeric(19,4) NOT NULL CHECK (amount >= 0),
    currency char(3) NOT NULL CHECK (currency IN ('USD', 'ZWG')),
    fee_type text NOT NULL,
    price_kind text NOT NULL CHECK (price_kind IN ('FIXED', 'ESTIMATE', 'FROM')),
    valid_from date NOT NULL,
    valid_to date,
    source_id uuid NOT NULL REFERENCES data_source(id),
    verified_at timestamptz NOT NULL,
    CHECK (valid_to IS NULL OR valid_to > valid_from),
    EXCLUDE USING gist (offering_id WITH =, currency WITH =, fee_type WITH =, daterange(valid_from, valid_to, '[)') WITH &&)
);
CREATE TABLE aid_society (id uuid PRIMARY KEY, name text NOT NULL UNIQUE);
CREATE TABLE aid_plan (
    id uuid PRIMARY KEY,
    society_id uuid NOT NULL REFERENCES aid_society(id),
    code text NOT NULL,
    name text NOT NULL,
    UNIQUE (society_id, code)
);
CREATE TABLE aid_acceptance (
    id uuid PRIMARY KEY,
    plan_id uuid NOT NULL REFERENCES aid_plan(id),
    offering_id uuid NOT NULL REFERENCES service_offering(id),
    acceptance text NOT NULL CHECK (acceptance IN ('FULL', 'PARTIAL', 'UNKNOWN', 'NOT_ACCEPTED')),
    direct_billing boolean,
    notes text,
    source_id uuid NOT NULL REFERENCES data_source(id),
    verified_at timestamptz NOT NULL,
    UNIQUE (plan_id, offering_id)
);
CREATE TABLE directory_verification (
    id uuid PRIMARY KEY,
    facility_id uuid REFERENCES facility(id),
    practitioner_id uuid REFERENCES practitioner(id),
    dimension text NOT NULL CHECK (dimension IN ('REGISTRATION', 'SOURCE', 'PROVIDER_CONFIRMATION')),
    decision text NOT NULL CHECK (decision IN ('APPROVED', 'REJECTED', 'REVOKED')),
    evidence_reference text NOT NULL,
    reviewer text NOT NULL,
    decided_at timestamptz NOT NULL,
    CHECK (num_nonnulls(facility_id, practitioner_id) = 1)
);
CREATE TABLE directory_correction (
    id uuid PRIMARY KEY,
    facility_id uuid REFERENCES facility(id),
    practitioner_id uuid REFERENCES practitioner(id),
    submitted_by text NOT NULL,
    submitted_at timestamptz NOT NULL DEFAULT now(),
    proposed_change jsonb NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    reviewer text,
    reviewed_at timestamptz,
    CHECK (num_nonnulls(facility_id, practitioner_id) = 1),
    CHECK (status = 'PENDING' OR (reviewer IS NOT NULL AND reviewed_at IS NOT NULL))
);
