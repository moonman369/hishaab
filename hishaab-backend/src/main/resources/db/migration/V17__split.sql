-- SPEC-042: splitting one transaction into parts, and your "keep these apart" edits.

-- R-042-3: parts are child rows; the parent becomes HIDDEN. Parts go with their parent (rebuilds re-create them
-- from the SPLIT override).
ALTER TABLE transaction ADD COLUMN parent_txn_id UUID REFERENCES transaction (id) ON DELETE CASCADE;
CREATE INDEX transaction_parent_idx ON transaction (parent_txn_id) WHERE parent_txn_id IS NOT NULL;

-- Unmerge is an edit too: it must survive rebuilds, where the matcher would join the messages again.
ALTER TABLE user_override DROP CONSTRAINT user_override_field_check;
ALTER TABLE user_override ADD CONSTRAINT user_override_field_check CHECK (field IN (
  'REVIEW_ANSWER', 'CATEGORY', 'KIND', 'NOTE', 'HIDE', 'MERGE_WITH', 'SPLIT', 'MANUAL_FIELDS', 'INSTALMENT_STATUS',
  'UNMERGE'));
