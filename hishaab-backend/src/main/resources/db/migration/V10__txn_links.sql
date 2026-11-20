-- SPEC-032: links between paired transactions (card payment, transfer, reversal, refund) and who set the kind.
ALTER TABLE transaction ADD COLUMN linked_txn_id UUID REFERENCES transaction (id) ON DELETE SET NULL;
-- R-032-6: AUTO = set by the pipeline/rules; USER = your answer or edit. Rules only ever touch AUTO.
ALTER TABLE transaction ADD COLUMN kind_source TEXT NOT NULL DEFAULT 'AUTO' CHECK (kind_source IN ('AUTO', 'USER'));
CREATE INDEX transaction_linked_idx ON transaction (linked_txn_id) WHERE linked_txn_id IS NOT NULL;
