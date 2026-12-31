CREATE TABLE subscription_plans (
    plan_key varchar(20) PRIMARY KEY CHECK (plan_key IN ('TRIAL','STARTER','GROWTH','BUSINESS','ENTERPRISE')),
    display_name varchar(80) NOT NULL,
    monthly_price_inr numeric(12,2),
    contestant_limit integer CHECK (contestant_limit IS NULL OR contestant_limit > 0),
    candidate_attempt_limit integer CHECK (candidate_attempt_limit IS NULL OR candidate_attempt_limit > 0),
    ai_request_limit bigint CHECK (ai_request_limit IS NULL OR ai_request_limit >= 0),
    storage_limit_bytes bigint CHECK (storage_limit_bytes IS NULL OR storage_limit_bytes >= 0),
    additional_candidate_attempts integer NOT NULL DEFAULT 0 CHECK (additional_candidate_attempts >= 0),
    additional_ai_requests bigint NOT NULL DEFAULT 0 CHECK (additional_ai_requests >= 0),
    validity_days integer CHECK (validity_days IS NULL OR validity_days > 0),
    contest_limit integer CHECK (contest_limit IS NULL OR contest_limit > 0),
    public_listing boolean NOT NULL DEFAULT true,
    enabled boolean NOT NULL DEFAULT true,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (monthly_price_inr IS NULL OR monthly_price_inr >= 0)
);

INSERT INTO subscription_plans
    (plan_key,display_name,monthly_price_inr,contestant_limit,candidate_attempt_limit,validity_days,contest_limit)
VALUES
    ('TRIAL','Free Trial',0,20,100,30,5),
    ('STARTER','Starter',1999,50,150,30,NULL),
    ('GROWTH','Growth',4999,100,500,30,NULL),
    ('BUSINESS','Business',9999,300,1000,30,NULL),
    ('ENTERPRISE','Enterprise',NULL,NULL,NULL,NULL,NULL);

CREATE TABLE workspace_subscriptions (
    id uuid PRIMARY KEY,
    workspace_id uuid NOT NULL UNIQUE REFERENCES contest_maker_workspaces(id),
    plan_key varchar(20) NOT NULL REFERENCES subscription_plans(plan_key),
    status varchar(20) NOT NULL CHECK (status IN ('TRIAL','ACTIVE','EXPIRED','SUSPENDED','REVOKED')),
    starts_at timestamptz NOT NULL,
    expires_at timestamptz,
    custom_price_inr numeric(12,2) CHECK (custom_price_inr IS NULL OR custom_price_inr >= 0),
    contestant_limit integer CHECK (contestant_limit IS NULL OR contestant_limit > 0),
    candidate_attempt_limit integer CHECK (candidate_attempt_limit IS NULL OR candidate_attempt_limit > 0),
    ai_request_limit bigint CHECK (ai_request_limit IS NULL OR ai_request_limit >= 0),
    storage_limit_bytes bigint CHECK (storage_limit_bytes IS NULL OR storage_limit_bytes >= 0),
    contests_used integer NOT NULL DEFAULT 0 CHECK (contests_used >= 0),
    created_by uuid NOT NULL REFERENCES users(id),
    updated_by uuid NOT NULL REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (expires_at IS NULL OR expires_at > starts_at),
    CHECK (status <> 'TRIAL' OR plan_key = 'TRIAL')
);
CREATE INDEX workspace_subscriptions_expiry_idx ON workspace_subscriptions(status,expires_at);

CREATE TABLE subscription_usage (
    subscription_id uuid PRIMARY KEY REFERENCES workspace_subscriptions(id) ON DELETE CASCADE,
    candidate_attempts_used integer NOT NULL DEFAULT 0 CHECK (candidate_attempts_used >= 0),
    ai_requests_used bigint NOT NULL DEFAULT 0 CHECK (ai_requests_used >= 0),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE subscription_modifications (
    id uuid PRIMARY KEY,
    subscription_id uuid NOT NULL REFERENCES workspace_subscriptions(id),
    workspace_id uuid NOT NULL REFERENCES contest_maker_workspaces(id),
    actor_id uuid REFERENCES users(id),
    previous_values jsonb NOT NULL,
    updated_values jsonb NOT NULL,
    reason text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX subscription_modifications_history_idx
    ON subscription_modifications(workspace_id,created_at DESC);

CREATE TABLE subscription_plan_modifications (
    id uuid PRIMARY KEY,
    plan_key varchar(20) NOT NULL REFERENCES subscription_plans(plan_key),
    actor_id uuid NOT NULL REFERENCES users(id),
    previous_values jsonb NOT NULL,
    updated_values jsonb NOT NULL,
    reason text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX subscription_plan_modifications_history_idx
    ON subscription_plan_modifications(plan_key,created_at DESC);

CREATE TABLE subscription_payments (
    id uuid PRIMARY KEY,
    subscription_id uuid NOT NULL REFERENCES workspace_subscriptions(id),
    workspace_id uuid NOT NULL REFERENCES contest_maker_workspaces(id),
    actor_id uuid NOT NULL REFERENCES users(id),
    amount_inr numeric(12,2) NOT NULL CHECK (amount_inr >= 0),
    transaction_reference varchar(240) NOT NULL,
    received_at timestamptz NOT NULL,
    notes text NOT NULL DEFAULT '',
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX subscription_payments_history_idx ON subscription_payments(workspace_id,received_at DESC);

CREATE TABLE subscription_notifications (
    id uuid PRIMARY KEY,
    subscription_id uuid NOT NULL REFERENCES workspace_subscriptions(id) ON DELETE CASCADE,
    days_before integer NOT NULL CHECK (days_before IN (7,3,1,0)),
    scheduled_for date NOT NULL,
    delivered_at timestamptz,
    delivery_error text,
    attempts integer NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(subscription_id,days_before,scheduled_for)
);
