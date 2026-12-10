CREATE TABLE commercial_release (
    capability text PRIMARY KEY CHECK (capability IN ('SUBSCRIPTIONS','PAYMENTS','NAVIGATION','OUTREACH','EXTERNAL_SCHEDULE','REVIEWS')),
    enabled boolean NOT NULL DEFAULT false,
    agreement_evidence text,
    privacy_evidence text,
    acceptance_evidence text,
    operations_evidence text,
    approved_by text,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (NOT enabled OR (agreement_evidence IS NOT NULL AND privacy_evidence IS NOT NULL
        AND acceptance_evidence IS NOT NULL AND operations_evidence IS NOT NULL AND approved_by IS NOT NULL))
);
INSERT INTO commercial_release(capability) VALUES
    ('SUBSCRIPTIONS'),('PAYMENTS'),('NAVIGATION'),('OUTREACH'),('EXTERNAL_SCHEDULE'),('REVIEWS');

CREATE TABLE commercial_finance_member (
    subject text PRIMARY KEY,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz
);
CREATE TABLE commercial_billing_plan (
    code text PRIMARY KEY REFERENCES operations_plan(code),
    version integer NOT NULL CHECK (version>0),
    currency char(3) NOT NULL CHECK (currency IN ('USD','ZWG')),
    amount numeric(19,4) NOT NULL CHECK (amount>0),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE commercial_invoice (
    id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    plan_code text NOT NULL REFERENCES commercial_billing_plan(code),
    plan_version integer NOT NULL,
    amount numeric(19,4) NOT NULL CHECK (amount>0),
    currency char(3) NOT NULL CHECK (currency IN ('USD','ZWG')),
    status text NOT NULL CHECK (status IN ('OPEN','PAID','VOID')),
    settlement_reference text UNIQUE,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    settled_at timestamptz,
    CHECK ((status='PAID')=(settlement_reference IS NOT NULL AND settled_at IS NOT NULL))
);
CREATE UNIQUE INDEX one_open_commercial_invoice ON commercial_invoice(tenant_id) WHERE status='OPEN';
CREATE TABLE commercial_entitlement (
    tenant_id uuid PRIMARY KEY,
    invoice_id uuid NOT NULL UNIQUE REFERENCES commercial_invoice(id),
    ends_at timestamptz NOT NULL,
    cancelled_at timestamptz
);

CREATE TABLE commercial_payment (
    id uuid PRIMARY KEY,
    appointment_id uuid NOT NULL REFERENCES appointment(id),
    payer_id uuid NOT NULL REFERENCES booking_account(id),
    price_id uuid NOT NULL REFERENCES service_price(id),
    amount numeric(19,4) NOT NULL CHECK (amount>0),
    currency char(3) NOT NULL CHECK (currency IN ('USD','ZWG')),
    status text NOT NULL CHECK (status IN ('CREATED','CHECKOUT','PAID','EXPIRED','REFUND_REQUESTED','REFUND_PENDING','REFUNDED')),
    provider_reference text UNIQUE,
    checkout_url text,
    settlement_reference text UNIQUE,
    refund_reference text UNIQUE,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE UNIQUE INDEX one_current_commercial_payment ON commercial_payment(appointment_id)
    WHERE status NOT IN ('EXPIRED','REFUNDED');
CREATE TABLE commercial_payment_inbox (
    event_id text PRIMARY KEY,
    payment_id uuid NOT NULL REFERENCES commercial_payment(id),
    outcome text NOT NULL,
    received_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE commercial_outreach (
    id uuid PRIMARY KEY,
    offering_id uuid NOT NULL REFERENCES service_offering(id),
    facility_id uuid NOT NULL REFERENCES facility(id),
    tenant_id uuid NOT NULL,
    starts_at timestamptz NOT NULL,
    capacity integer NOT NULL CHECK(capacity BETWEEN 1 AND 500),
    status text NOT NULL CHECK (status IN ('PROPOSED','APPROVED','CANCELLED')),
    proposed_by text NOT NULL,
    decision_reference text
);
CREATE TABLE commercial_outreach_interest (
    event_id uuid NOT NULL REFERENCES commercial_outreach(id),
    patient_id uuid NOT NULL REFERENCES booking_account(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (event_id,patient_id)
);
CREATE TABLE commercial_patient_notice (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    patient_id uuid NOT NULL REFERENCES booking_account(id),
    kind text NOT NULL,
    reference uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX commercial_patient_notice_patient_idx ON commercial_patient_notice(patient_id, created_at DESC);
CREATE TABLE commercial_referral (
    id uuid PRIMARY KEY,
    source_appointment_id uuid NOT NULL REFERENCES appointment(id),
    patient_id uuid NOT NULL REFERENCES booking_account(id),
    source_tenant_id uuid NOT NULL,
    target_offering_id uuid NOT NULL REFERENCES service_offering(id),
    target_facility_id uuid NOT NULL REFERENCES facility(id),
    target_tenant_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('CONSENTED','REQUESTED','ACCEPTED','DECLINED','WITHDRAWN','EXPIRED')),
    consent_expires_at timestamptz NOT NULL,
    consent_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK (source_tenant_id<>target_tenant_id)
);
CREATE UNIQUE INDEX one_current_referral ON commercial_referral(source_appointment_id,target_offering_id)
    WHERE status IN ('CONSENTED','REQUESTED','ACCEPTED');

CREATE TABLE commercial_external_connection (
    id uuid PRIMARY KEY,
    offering_id uuid NOT NULL REFERENCES service_offering(id),
    facility_id uuid NOT NULL REFERENCES facility(id),
    tenant_id uuid NOT NULL,
    booking_url text NOT NULL,
    contract_evidence text NOT NULL,
    revision bigint NOT NULL DEFAULT -1,
    refreshed_at timestamptz,
    revoked_at timestamptz
);
CREATE UNIQUE INDEX one_active_external_connection ON commercial_external_connection(offering_id) WHERE revoked_at IS NULL;
CREATE TABLE commercial_schedule_inbox (
    connection_id uuid NOT NULL REFERENCES commercial_external_connection(id),
    event_id text NOT NULL,
    revision bigint NOT NULL,
    received_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY(connection_id,event_id)
);
CREATE TABLE commercial_external_slot (
    connection_id uuid NOT NULL REFERENCES commercial_external_connection(id),
    slot_reference text NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL,
    PRIMARY KEY(connection_id,slot_reference),
    CHECK(ends_at>starts_at)
);

CREATE TABLE commercial_review (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    appointment_id uuid NOT NULL UNIQUE REFERENCES appointment(id),
    offering_id uuid NOT NULL REFERENCES service_offering(id),
    tenant_id uuid NOT NULL,
    patient_id uuid NOT NULL REFERENCES booking_account(id),
    topic text NOT NULL CHECK (topic IN ('COMMUNICATION','SCHEDULING','ACCESSIBILITY')),
    experience text NOT NULL CHECK (experience IN ('EASY','MIXED','DIFFICULT')),
    status text NOT NULL CHECK (status IN ('PENDING','PUBLISHED','REJECTED','DISPUTED','WITHDRAWN')),
    decision_reference text,
    dispute_reference text,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE commercial_navigation_source (
    id uuid PRIMARY KEY,
    source_id uuid NOT NULL REFERENCES data_source(id),
    topic text NOT NULL CHECK (topic IN ('SEARCH','BOOKING','PRICE','MEDICAL_AID','ACCESSIBILITY')),
    title text NOT NULL CHECK(length(btrim(title)) BETWEEN 1 AND 120),
    public_text text NOT NULL CHECK(length(btrim(public_text)) BETWEEN 1 AND 500),
    public_url text NOT NULL CHECK(public_url IN ('/','/booking','/status')),
    expires_at timestamptz NOT NULL,
    approved_by text NOT NULL,
    revoked_at timestamptz
);
CREATE TABLE commercial_navigation_budget (
    local_day date PRIMARY KEY,
    requests integer NOT NULL CHECK (requests>=0)
);
