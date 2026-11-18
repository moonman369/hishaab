-- SPEC-031: transactions and their evidence (HLD §4.7). Derived data: rebuilt from raw messages (+ overrides).

CREATE TABLE transaction (
  id               UUID        PRIMARY KEY,
  amount_paise     BIGINT      NOT NULL CHECK (amount_paise >= 0),
  direction        TEXT        NOT NULL CHECK (direction IN ('DR', 'CR')),
  txn_time         TIMESTAMPTZ NOT NULL,
  account_id       UUID        REFERENCES account (id),      -- repointed on AccountMerged (R-031-11)
  merchant_id      UUID        REFERENCES merchant (id),     -- repointed on MerchantMerged (R-031-11)
  channel          TEXT        NOT NULL CHECK (channel IN ('UPI', 'CARD', 'NEFT', 'IMPS', 'RTGS', 'ATM', 'AUTOPAY', 'OTHER')),
  category_id      UUID,                                     -- FK added by SPEC-043
  category_source  TEXT        NOT NULL DEFAULT 'NONE' CHECK (category_source IN ('USER', 'RULE', 'AI', 'NONE')),
  ai_confidence    NUMERIC(4, 3),
  ai_model_version TEXT,
  kind             TEXT        NOT NULL CHECK (kind IN ('SPEND', 'INCOME', 'TRANSFER', 'REFUND', 'CC_PAYMENT', 'REVERSAL', 'INVESTMENT')),
  status           TEXT        NOT NULL CHECK (status IN ('CONFIRMED', 'PENDING', 'HIDDEN')),
  ref_no           TEXT        CHECK (ref_no ~ '^[0-9]{6,22}$'),
  note             TEXT,
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Ref + direction: a reversal can reuse the original ref with the opposite direction.
CREATE UNIQUE INDEX ux_txn_ref_dir ON transaction (ref_no, direction) WHERE ref_no IS NOT NULL AND status <> 'HIDDEN';
CREATE INDEX transaction_window_idx ON transaction (account_id, amount_paise, direction, txn_time);
CREATE INDEX transaction_time_idx ON transaction (txn_time DESC, id);

CREATE TABLE transaction_evidence (
  id               UUID        PRIMARY KEY,
  transaction_id   UUID        NOT NULL REFERENCES transaction (id),
  parsed_record_id UUID        NOT NULL REFERENCES parsed_record (id),
  source           TEXT        NOT NULL CHECK (source IN ('SMS', 'EMAIL')),   -- for the same-source rule (R-031-2)
  match_method     TEXT        NOT NULL CHECK (match_method IN ('FIRST', 'REF', 'WINDOW', 'MANUAL')),
  score            NUMERIC(4, 3),
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX ux_evidence_record ON transaction_evidence (parsed_record_id);
CREATE INDEX transaction_evidence_txn_idx ON transaction_evidence (transaction_id);

-- review_item (V6) now gets its transaction FK; answered items outlive a rebuilt transaction.
ALTER TABLE review_item
  ADD CONSTRAINT review_item_transaction_fk FOREIGN KEY (transaction_id) REFERENCES transaction (id) ON DELETE SET NULL;

-- Review types added by the optional-email change (R-031-9) and the balance check (R-035-7).
ALTER TABLE review_item DROP CONSTRAINT review_item_type_check;
ALTER TABLE review_item ADD CONSTRAINT review_item_type_check CHECK (type IN (
  'AMBIGUOUS_MATCH', 'UNPARSED', 'LOW_CONFIDENCE', 'UNKNOWN_CATEGORY', 'UNKNOWN_KIND', 'BALANCE_GAP', 'ORPHAN_OVERRIDE',
  'INSTALMENT_AMBIGUOUS', 'SIP_SCHEDULE_SUGGESTION', 'EMAIL_ONLY', 'BALANCE_STALE'));
