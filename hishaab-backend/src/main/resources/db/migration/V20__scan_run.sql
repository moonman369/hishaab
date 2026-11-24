-- SPEC-036: one row per daily / manual scan. A run covers messages that arrived in (window_from, window_to].
CREATE TABLE scan_run (
  id             UUID        PRIMARY KEY,
  trigger        TEXT        NOT NULL CHECK (trigger IN ('CRON', 'MANUAL', 'STARTUP')),
  status         TEXT        NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCESS', 'PARTIAL', 'FAILED')),
  source_mode    TEXT        CHECK (source_mode IN ('SMS_ONLY', 'SMS_AND_EMAIL')),
  mail_status    TEXT,                                   -- null in SMS-only mode
  started_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  finished_at    TIMESTAMPTZ,
  window_from    TIMESTAMPTZ,
  window_to      TIMESTAMPTZ,
  sms_in         INT         NOT NULL DEFAULT 0,
  emails_in      INT         NOT NULL DEFAULT 0,
  txns_created   INT         NOT NULL DEFAULT 0,
  txns_merged    INT         NOT NULL DEFAULT 0,
  review_opened  INT         NOT NULL DEFAULT 0,
  errors         INT         NOT NULL DEFAULT 0,
  steps          JSONB       NOT NULL DEFAULT '[]',
  report         JSONB
);
CREATE INDEX scan_run_started_idx ON scan_run (started_at DESC, id DESC);
CREATE INDEX raw_message_ingested_idx ON raw_message (ingested_at);
