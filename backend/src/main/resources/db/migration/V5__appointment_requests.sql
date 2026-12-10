CREATE TABLE booking_account (
    id uuid PRIMARY KEY,
    subject text NOT NULL UNIQUE,
    consent_version text,
    consent_at timestamptz,
    CHECK ((consent_version IS NULL) = (consent_at IS NULL))
);

CREATE TABLE booking_provider_membership (
    subject text NOT NULL,
    tenant_id uuid NOT NULL,
    role text NOT NULL CHECK (role IN ('PROVIDER', 'RECEPTIONIST')),
    expires_at timestamptz,
    revoked_at timestamptz,
    PRIMARY KEY (subject, tenant_id)
);

CREATE TABLE booking_delegation (
    patient_id uuid NOT NULL REFERENCES booking_account(id),
    caregiver_id uuid NOT NULL REFERENCES booking_account(id),
    scope text NOT NULL CHECK (scope = 'APPOINTMENT_REQUEST'),
    granted_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    PRIMARY KEY (patient_id, caregiver_id),
    CHECK (patient_id <> caregiver_id AND expires_at > granted_at)
);

CREATE TABLE booking_policy (
    facility_id uuid NOT NULL REFERENCES facility(id),
    version integer NOT NULL CHECK (version > 0),
    terms text NOT NULL CHECK (length(btrim(terms)) BETWEEN 1 AND 4000),
    published_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (facility_id, version)
);

CREATE TABLE booking_slot (
    id uuid PRIMARY KEY,
    offering_id uuid NOT NULL REFERENCES service_offering(id),
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    capacity integer NOT NULL CHECK (capacity BETWEEN 1 AND 100),
    UNIQUE (id, offering_id),
    CHECK (starts_at < ends_at),
    EXCLUDE USING gist (offering_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&)
);

CREATE TABLE appointment (
    id uuid PRIMARY KEY,
    patient_id uuid NOT NULL REFERENCES booking_account(id),
    requester_id uuid NOT NULL REFERENCES booking_account(id),
    offering_id uuid NOT NULL REFERENCES service_offering(id),
    facility_id uuid NOT NULL REFERENCES facility(id),
    tenant_id uuid NOT NULL,
    facility_name text NOT NULL,
    service_name text NOT NULL,
    policy_version integer NOT NULL,
    status text NOT NULL CHECK (status IN ('PENDING','CONFIRMED','DECLINED','EXPIRED','CANCELLED','COMPLETED','NO_SHOW')),
    preferred_start timestamptz NOT NULL,
    alternative_start timestamptz,
    expires_at timestamptz NOT NULL,
    slot_id uuid,
    hold_until timestamptz,
    replacement_slot_id uuid,
    replacement_until timestamptz,
    version bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (facility_id, policy_version) REFERENCES booking_policy(facility_id, version),
    FOREIGN KEY (slot_id, offering_id) REFERENCES booking_slot(id, offering_id),
    FOREIGN KEY (replacement_slot_id, offering_id) REFERENCES booking_slot(id, offering_id),
    CHECK (hold_until IS NULL OR (slot_id IS NOT NULL AND status = 'PENDING')),
    CHECK ((replacement_slot_id IS NULL) = (replacement_until IS NULL)),
    CHECK (replacement_slot_id IS NULL OR (status = 'CONFIRMED' AND slot_id IS NOT NULL AND replacement_slot_id <> slot_id))
);
CREATE INDEX appointment_patient_idx ON appointment(patient_id, created_at DESC, id);
CREATE INDEX appointment_provider_idx ON appointment(tenant_id, status, created_at DESC, id);
CREATE INDEX appointment_slot_idx ON appointment(slot_id) WHERE status IN ('PENDING', 'CONFIRMED');
CREATE INDEX appointment_replacement_idx ON appointment(replacement_slot_id) WHERE replacement_slot_id IS NOT NULL;
CREATE INDEX appointment_expiry_idx ON appointment(expires_at) WHERE status = 'PENDING';

CREATE TABLE appointment_request_key (
    requester_id uuid NOT NULL REFERENCES booking_account(id),
    request_key uuid NOT NULL,
    request_hash text NOT NULL,
    appointment_id uuid NOT NULL REFERENCES appointment(id) DEFERRABLE INITIALLY DEFERRED,
    PRIMARY KEY (requester_id, request_key)
);

CREATE TABLE appointment_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    appointment_id uuid NOT NULL REFERENCES appointment(id),
    actor_subject text,
    action text NOT NULL,
    status text NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX appointment_event_history_idx ON appointment_event(appointment_id, id);
