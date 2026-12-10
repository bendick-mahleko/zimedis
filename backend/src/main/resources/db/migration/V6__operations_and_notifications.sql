ALTER TABLE booking_account ADD COLUMN suspended_at timestamptz;

CREATE TABLE operations_membership (
    subject text PRIMARY KEY,
    role text NOT NULL CHECK (role IN ('OPERATOR', 'AUDITOR')),
    expires_at timestamptz,
    revoked_at timestamptz
);

CREATE TABLE operations_feature_flag (
    code text PRIMARY KEY CHECK (code IN ('LIVE_BOOKING', 'NOTIFICATION_DELIVERY')),
    enabled boolean NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

-- Environment switches remain mandatory for these features.
INSERT INTO operations_feature_flag(code, enabled) VALUES ('LIVE_BOOKING', true), ('NOTIFICATION_DELIVERY', true);

CREATE TABLE operations_plan (
    code text PRIMARY KEY CHECK (code ~ '^[A-Z][A-Z0-9_]{0,39}$'),
    name text NOT NULL,
    active boolean NOT NULL DEFAULT false
);

ALTER TABLE directory_correction ADD COLUMN review_reason text;

CREATE TABLE notification_preference (
    account_id uuid NOT NULL REFERENCES booking_account(id),
    channel text NOT NULL CHECK (channel IN ('EMAIL', 'SMS')),
    destination text,
    opted_in_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (account_id, channel),
    CHECK ((destination IS NULL) = (opted_in_at IS NULL))
);

ALTER TABLE outbox_event ADD COLUMN appointment_event_id bigint REFERENCES appointment_event(id);
CREATE UNIQUE INDEX outbox_event_booking_once_idx ON outbox_event(appointment_event_id)
    WHERE appointment_event_id IS NOT NULL;
CREATE INDEX outbox_event_pending_idx ON outbox_event(event_type, created_at) WHERE processed_at IS NULL;

CREATE FUNCTION enqueue_appointment_notification() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.action IN ('REQUESTED', 'ALTERNATIVE_OFFERED', 'CONFIRMED', 'DECLINED', 'EXPIRED',
                      'CANCELLED_BY_PATIENT', 'CANCELLED_BY_PROVIDER', 'RESCHEDULE_CONFIRMED') THEN
        INSERT INTO outbox_event(id, event_type, aggregate_id, payload, appointment_event_id)
        VALUES (gen_random_uuid(), 'APPOINTMENT_NOTIFICATION', NEW.appointment_id,
                jsonb_build_object('action', NEW.action, 'status', NEW.status), NEW.id);
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER appointment_notification_outbox AFTER INSERT ON appointment_event
    FOR EACH ROW EXECUTE FUNCTION enqueue_appointment_notification();

CREATE TABLE notification_delivery (
    id uuid PRIMARY KEY,
    outbox_id uuid NOT NULL REFERENCES outbox_event(id),
    appointment_id uuid NOT NULL REFERENCES appointment(id),
    account_id uuid NOT NULL REFERENCES booking_account(id),
    channel text NOT NULL CHECK (channel IN ('EMAIL', 'SMS')),
    template text NOT NULL,
    reminder_start timestamptz,
    dedupe_key text NOT NULL UNIQUE,
    status text NOT NULL CHECK (status IN ('QUEUED', 'SENDING', 'ACCEPTED', 'DELIVERED', 'SUPPRESSED', 'REVIEW', 'FAILED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    due_at timestamptz NOT NULL,
    lease_until timestamptz,
    lease_id uuid,
    provider_reference text,
    failure_code text,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((status = 'SENDING') = (lease_until IS NOT NULL AND lease_id IS NOT NULL)),
    CHECK ((lease_until IS NULL) = (lease_id IS NULL))
);
CREATE INDEX notification_delivery_due_idx ON notification_delivery(due_at, id) WHERE status = 'QUEUED';
CREATE INDEX notification_delivery_lease_idx ON notification_delivery(lease_until) WHERE status = 'SENDING';
CREATE UNIQUE INDEX notification_sms_reference_idx ON notification_delivery(provider_reference)
    WHERE channel = 'SMS' AND provider_reference IS NOT NULL;

CREATE TABLE notification_attempt (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    delivery_id uuid NOT NULL REFERENCES notification_delivery(id),
    attempt integer NOT NULL,
    outcome text NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE notification_inbox (
    event_id text PRIMARY KEY,
    provider_reference text NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('DELIVERED', 'FAILED')),
    received_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX notification_inbox_reference_idx ON notification_inbox(provider_reference, received_at);
