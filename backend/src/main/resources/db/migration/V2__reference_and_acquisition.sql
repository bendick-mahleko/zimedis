CREATE EXTENSION IF NOT EXISTS postgis;

CREATE TABLE data_source (
    id uuid PRIMARY KEY,
    name text NOT NULL,
    owner text NOT NULL,
    licence_reference text,
    permitted_purpose text,
    approval_evidence text,
    approved_at timestamptz,
    CHECK (approved_at IS NULL OR (licence_reference IS NOT NULL AND permitted_purpose IS NOT NULL AND approval_evidence IS NOT NULL))
);

CREATE TABLE province (
    id uuid PRIMARY KEY,
    code text NOT NULL UNIQUE,
    name text NOT NULL UNIQUE,
    source_id uuid REFERENCES data_source(id),
    verified_at timestamptz
);

CREATE TABLE district (
    id uuid PRIMARY KEY,
    province_id uuid NOT NULL REFERENCES province(id),
    code text NOT NULL,
    name text NOT NULL,
    district_type text NOT NULL CHECK (district_type IN ('ADMINISTRATIVE', 'HEALTH')),
    source_id uuid NOT NULL REFERENCES data_source(id),
    UNIQUE (province_id, code, district_type)
);

CREATE TABLE locality (
    id uuid PRIMARY KEY,
    province_id uuid NOT NULL REFERENCES province(id),
    name text NOT NULL,
    location geography(Point, 4326),
    source_id uuid NOT NULL REFERENCES data_source(id)
);
CREATE INDEX locality_location_idx ON locality USING gist (location);
CREATE TABLE locality_district (
    locality_id uuid NOT NULL REFERENCES locality(id),
    district_id uuid NOT NULL REFERENCES district(id),
    PRIMARY KEY (locality_id, district_id)
);
CREATE TABLE geography_alias (
    id uuid PRIMARY KEY,
    province_id uuid REFERENCES province(id),
    district_id uuid REFERENCES district(id),
    locality_id uuid REFERENCES locality(id),
    alias text NOT NULL,
    source_id uuid NOT NULL REFERENCES data_source(id),
    CHECK (num_nonnulls(province_id, district_id, locality_id) = 1)
);
CREATE TABLE district_neighbour (
    district_id uuid NOT NULL REFERENCES district(id),
    neighbour_id uuid NOT NULL REFERENCES district(id),
    source_id uuid NOT NULL REFERENCES data_source(id),
    PRIMARY KEY (district_id, neighbour_id),
    CHECK (district_id <> neighbour_id)
);

CREATE TABLE catalogue_version (
    id uuid PRIMARY KEY,
    version text NOT NULL UNIQUE,
    source_id uuid NOT NULL REFERENCES data_source(id),
    status text NOT NULL CHECK (status IN ('DRAFT', 'APPROVED', 'RETIRED')),
    approved_at timestamptz,
    CHECK (status <> 'APPROVED' OR approved_at IS NOT NULL)
);
CREATE TABLE catalogue_term (
    id uuid PRIMARY KEY,
    version_id uuid NOT NULL REFERENCES catalogue_version(id),
    parent_id uuid REFERENCES catalogue_term(id),
    kind text NOT NULL CHECK (kind IN ('SPECIALTY', 'SERVICE', 'PROCEDURE', 'MODALITY', 'LANGUAGE', 'ACCESSIBILITY')),
    code text NOT NULL,
    name text NOT NULL,
    UNIQUE (version_id, kind, code)
);
CREATE TABLE catalogue_synonym (
    term_id uuid NOT NULL REFERENCES catalogue_term(id),
    language_code text NOT NULL,
    synonym text NOT NULL,
    PRIMARY KEY (term_id, language_code, synonym)
);

CREATE TABLE import_batch (
    id uuid PRIMARY KEY,
    source_id uuid NOT NULL REFERENCES data_source(id),
    mapping_version text NOT NULL,
    fetched_at timestamptz NOT NULL,
    source_hash text NOT NULL,
    status text NOT NULL CHECK (status IN ('STAGED', 'REVIEW', 'APPROVED', 'PUBLISHED', 'ROLLED_BACK', 'REJECTED')),
    created_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE staging_record (
    id uuid PRIMARY KEY,
    batch_id uuid NOT NULL REFERENCES import_batch(id),
    row_number integer NOT NULL CHECK (row_number > 0),
    raw_payload jsonb NOT NULL,
    normalized_payload jsonb,
    validation_errors jsonb NOT NULL DEFAULT '[]'::jsonb,
    status text NOT NULL CHECK (status IN ('PENDING', 'INVALID', 'CONFLICT', 'APPROVED', 'REJECTED')),
    reviewer text,
    reviewed_at timestamptz,
    UNIQUE (batch_id, row_number),
    CHECK (status NOT IN ('APPROVED', 'REJECTED') OR (reviewer IS NOT NULL AND reviewed_at IS NOT NULL))
);
CREATE INDEX staging_record_batch_status_idx ON staging_record (batch_id, status);
CREATE TABLE import_conflict (
    id uuid PRIMARY KEY,
    staging_record_id uuid NOT NULL REFERENCES staging_record(id),
    candidate_reference text NOT NULL,
    reason text NOT NULL,
    resolution text,
    resolved_by text,
    resolved_at timestamptz,
    CHECK ((resolution IS NULL AND resolved_by IS NULL AND resolved_at IS NULL) OR (resolution IS NOT NULL AND resolved_by IS NOT NULL AND resolved_at IS NOT NULL))
);
