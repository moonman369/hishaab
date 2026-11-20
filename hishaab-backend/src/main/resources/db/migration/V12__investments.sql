-- SPEC-045: investments you enter and the instalments their schedules expect. NOT derived from messages:
-- rebuilds never delete them (SPEC-046 adds automatic statuses on top).

CREATE TABLE investment (
  id            UUID        PRIMARY KEY,
  name          TEXT        NOT NULL,
  type          TEXT        NOT NULL CHECK (type IN ('SIP', 'RD', 'FD', 'PPF', 'OTHER')),
  amount_paise  BIGINT      NOT NULL CHECK (amount_paise > 0),
  account_id    UUID        REFERENCES account (id),          -- null = any/unknown account
  frequency     TEXT        NOT NULL CHECK (frequency IN ('MONTHLY', 'QUARTERLY', 'YEARLY', 'EVERY_N_DAYS',
                                                            'EVERY_N_MONTHS', 'ONE_TIME')),
  interval_n    INT         CHECK (interval_n BETWEEN 1 AND 3650),
  schedule_day  INT         CHECK (schedule_day BETWEEN 1 AND 31),
  start_date    DATE        NOT NULL,
  end_date      DATE,
  maturity_date DATE,                                         -- lock-in / maturity, informational (R-045-9)
  tracked_from  DATE        NOT NULL,                         -- first due date we generate (no distant-past MISSED)
  match_text    JSONB       NOT NULL DEFAULT '[]',            -- folio, scheme, mandate words (SPEC-046)
  grace_days    INT         NOT NULL DEFAULT 3 CHECK (grace_days BETWEEN 0 AND 30),
  active        BOOLEAN     NOT NULL DEFAULT true,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  CHECK (end_date IS NULL OR end_date >= start_date),
  CHECK (tracked_from >= start_date)
);

CREATE TABLE instalment (
  id             UUID        PRIMARY KEY,
  investment_id  UUID        NOT NULL REFERENCES investment (id),
  due_date       DATE        NOT NULL,
  expected_paise BIGINT      NOT NULL CHECK (expected_paise > 0),
  status         TEXT        NOT NULL DEFAULT 'SCHEDULED'
                 CHECK (status IN ('SCHEDULED', 'CONFIRMED', 'MARKED_PAID', 'MISSED', 'SKIPPED', 'FAILED')),
  status_source  TEXT        NOT NULL DEFAULT 'AUTO' CHECK (status_source IN ('AUTO', 'USER')),
  note           TEXT,
  updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (investment_id, due_date)
);

CREATE INDEX instalment_due_idx ON instalment (due_date, status);

-- R-045-3: how far ahead instalments are stored.
INSERT INTO settings (key, value) VALUES ('investments.horizonDays', '45');
