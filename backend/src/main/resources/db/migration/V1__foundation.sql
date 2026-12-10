CREATE TABLE audit_event (
    id uuid PRIMARY KEY,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    actor_reference text NOT NULL,
    action text NOT NULL,
    resource_type text NOT NULL,
    resource_reference text NOT NULL,
    outcome text NOT NULL,
    correlation_id uuid NOT NULL
);
CREATE INDEX audit_event_occurred_at_idx ON audit_event (occurred_at);

CREATE TABLE outbox_event (
    id uuid PRIMARY KEY,
    event_type text NOT NULL,
    aggregate_id uuid NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    processed_at timestamptz,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0)
);
