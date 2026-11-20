-- SPEC-033: answering review items.

-- R-033-1: every answer is also stored as a user override, anchored on the raw message that raised the question,
-- so a rebuild (SPEC-034) can replay it. SPEC-034 adds the replay, audit_log and the other override fields' writers.
CREATE TABLE user_override (
  id                    UUID        PRIMARY KEY,
  anchor_raw_message_id TEXT        REFERENCES raw_message (id),
  instalment_key        TEXT,                                    -- SPEC-045
  field                 TEXT        NOT NULL CHECK (field IN ('REVIEW_ANSWER', 'CATEGORY', 'KIND', 'NOTE', 'HIDE',
                                                              'MERGE_WITH', 'SPLIT', 'MANUAL_FIELDS',
                                                              'INSTALMENT_STATUS')),
  value                 JSONB       NOT NULL,
  review_item_id        UUID        REFERENCES review_item (id) ON DELETE SET NULL,
  created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
  revoked_at            TIMESTAMPTZ,                             -- set when you undo the answer (reopen)
  CHECK (num_nonnulls(anchor_raw_message_id, instalment_key) = 1)
);

CREATE INDEX user_override_anchor_idx ON user_override (anchor_raw_message_id) WHERE revoked_at IS NULL;

-- "MANUAL" answers to UNPARSED items become parsed records entered by you. They have no template, so they carry
-- the bank and account type themselves.
ALTER TABLE parsed_record DROP CONSTRAINT parsed_record_parser_check;
ALTER TABLE parsed_record ADD CONSTRAINT parsed_record_parser_check CHECK (parser IN ('TEMPLATE', 'LLM', 'MANUAL'));
ALTER TABLE parsed_record DROP CONSTRAINT parsed_record_check;
ALTER TABLE parsed_record ADD CONSTRAINT parsed_record_template_check
  CHECK (parser <> 'TEMPLATE' OR (template_id IS NOT NULL AND template_version IS NOT NULL));
ALTER TABLE parsed_record ADD COLUMN bank TEXT CHECK (bank IN ('AXIS', 'SBI'));
ALTER TABLE parsed_record ADD COLUMN account_type TEXT CHECK (account_type IN ('SAVINGS', 'CREDIT_CARD'));
