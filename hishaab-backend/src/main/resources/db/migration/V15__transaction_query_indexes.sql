-- SPEC-040 R-040-3: indexes for the transaction list. (txn_time DESC, id) already exists (V8).
CREATE INDEX transaction_amount_idx   ON transaction (amount_paise, id);
CREATE INDEX transaction_category_idx ON transaction (category_id);
CREATE INDEX transaction_merchant_idx ON transaction (merchant_id);
CREATE INDEX transaction_account_idx  ON transaction (account_id);
CREATE INDEX review_item_transaction_idx ON review_item (transaction_id) WHERE transaction_id IS NOT NULL;

-- Text search (q): trigram indexes when pg_trgm can be installed; without it q still works (sequential ILIKE).
DO $$
BEGIN
  CREATE EXTENSION IF NOT EXISTS pg_trgm;
EXCEPTION WHEN OTHERS THEN
  RAISE NOTICE 'pg_trgm not available (%): q falls back to plain ILIKE', SQLERRM;
END
$$;

DO $$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_trgm') THEN
    EXECUTE 'CREATE INDEX merchant_name_trgm_idx ON merchant USING gin (name gin_trgm_ops)';
    EXECUTE 'CREATE INDEX transaction_note_trgm_idx ON transaction USING gin (note gin_trgm_ops)';
  END IF;
END
$$;
