-- SPEC-046: which message or transaction proved (or failed) which instalment. Derived data: rebuilds clear and
-- re-create it (R-046-11). Rows go with the transaction / parsed record they point at.

CREATE TABLE instalment_evidence (
  id               UUID        PRIMARY KEY,
  instalment_id    UUID        NOT NULL REFERENCES instalment (id) ON DELETE CASCADE,
  kind             TEXT        NOT NULL CHECK (kind IN ('BANK_DEBIT', 'AMC_CONFIRMATION', 'FAILED_DEBIT')),
  transaction_id   UUID        REFERENCES transaction (id) ON DELETE CASCADE,
  parsed_record_id UUID        REFERENCES parsed_record (id) ON DELETE CASCADE,
  raw_message_id   TEXT        REFERENCES raw_message (id),
  created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
  CHECK (num_nonnulls(transaction_id, raw_message_id) >= 1)
);

-- A transaction or message proves at most one instalment.
CREATE UNIQUE INDEX ux_inst_ev_txn ON instalment_evidence (transaction_id) WHERE transaction_id IS NOT NULL;
CREATE UNIQUE INDEX ux_inst_ev_raw ON instalment_evidence (raw_message_id) WHERE raw_message_id IS NOT NULL;
CREATE INDEX instalment_evidence_instalment_idx ON instalment_evidence (instalment_id);

INSERT INTO settings (key, value) VALUES
  ('investments.windowDaysBefore', '2'),
  ('investments.windowDaysAfter', '5'),
  ('investments.amcTolerancePpm', '100'),
  ('investments.sipHints', '["SIP","NACH","ACH","MUTUAL FUND","FOLIO","BSE STAR","CAMS","KFIN","ICCL"]');
