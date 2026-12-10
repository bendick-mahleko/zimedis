CREATE TABLE pilot_search_observation (
    id uuid PRIMARY KEY,
    local_day date NOT NULL,
    shown_offerings uuid[] NOT NULL CHECK (cardinality(shown_offerings) <= 50),
    profile_opened boolean NOT NULL DEFAULT false,
    expires_at timestamptz NOT NULL
);
CREATE INDEX pilot_search_observation_day_idx ON pilot_search_observation(local_day);

CREATE TABLE pilot_feedback (
    local_day date NOT NULL,
    actor_subject text NOT NULL,
    audience text NOT NULL CHECK (audience IN ('PATIENT','PROVIDER')),
    topic text NOT NULL CHECK (topic IN ('ONBOARDING','SEARCH','DATA_ACCURACY','BOOKING','ACCESSIBILITY','CONNECTIVITY','SUPPORT')),
    experience text NOT NULL CHECK (experience IN ('EASY','MIXED','DIFFICULT')),
    PRIMARY KEY (local_day, actor_subject, audience, topic)
);

CREATE TABLE pilot_daily_observation (
    local_day date PRIMARY KEY,
    support_contacts integer NOT NULL CHECK (support_contacts >= 0),
    support_minutes integer NOT NULL CHECK (support_minutes >= 0),
    uptime_up integer NOT NULL CHECK (uptime_up >= 0),
    uptime_samples integer NOT NULL CHECK (uptime_samples >= uptime_up),
    evidence text NOT NULL,
    recorded_by text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE pilot_improvement (
    id uuid PRIMARY KEY,
    category text NOT NULL CHECK (category IN ('ONBOARDING','SEARCH','DATA_QUALITY','PROVIDER_OPERATIONS',
        'ACCESSIBILITY','CONNECTIVITY','SUPPORT','RANKING')),
    summary text NOT NULL,
    owner text NOT NULL,
    due_on date NOT NULL,
    evidence text NOT NULL,
    status text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','VERIFIED')),
    verification_evidence text,
    verified_at timestamptz,
    CHECK ((status = 'VERIFIED') = (verified_at IS NOT NULL AND verification_evidence IS NOT NULL)),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE pilot_assurance_review (
    id uuid PRIMARY KEY,
    local_day date NOT NULL,
    security_review text NOT NULL,
    privacy_review text NOT NULL,
    restore_exercise text NOT NULL,
    risk_register text NOT NULL,
    dpia text NOT NULL,
    threat_model text NOT NULL,
    procedures text NOT NULL,
    recorded_by text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX pilot_assurance_review_day_idx ON pilot_assurance_review(local_day);

CREATE TABLE pilot_ranking_revision (
    version text PRIMARY KEY,
    previous_version text REFERENCES pilot_ranking_revision(version),
    evidence text NOT NULL,
    improvement_id uuid REFERENCES pilot_improvement(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
INSERT INTO pilot_ranking_revision(version,evidence) VALUES ('1.0','Existing comparison policy baseline');

CREATE TABLE pilot_learning_state (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    ranking_version text NOT NULL REFERENCES pilot_ranking_revision(version),
    next_revision integer NOT NULL DEFAULT 1 CHECK (next_revision > 0)
);
INSERT INTO pilot_learning_state(singleton,ranking_version) VALUES (true,'1.0');

CREATE TABLE pilot_learning_reviewer (
    subject text PRIMARY KEY,
    role text NOT NULL CHECK (role IN ('BUSINESS','PRODUCT')),
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz
);

CREATE TABLE pilot_learning_decision (
    id uuid PRIMARY KEY,
    outcome text NOT NULL CHECK (outcome IN ('SCALE','REMEDIATE','PAUSE','NARROW')),
    period_start date NOT NULL,
    period_end date NOT NULL,
    evidence text NOT NULL,
    metrics jsonb NOT NULL,
    proposed_by text NOT NULL,
    proposed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    decided_at timestamptz,
    CHECK (period_end >= period_start)
);

CREATE TABLE pilot_learning_signoff (
    decision_id uuid NOT NULL REFERENCES pilot_learning_decision(id),
    role text NOT NULL CHECK (role IN ('BUSINESS','PRODUCT')),
    subject text NOT NULL,
    evidence text NOT NULL,
    signed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (decision_id, role),
    UNIQUE (decision_id, subject)
);
