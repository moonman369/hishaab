-- SPEC-034: replaying your answers and edits after rebuilds, and an audit trail of every change you make.

-- When an override was last re-applied. After a full rebuild, active overrides not replayed since the rebuild
-- started have nothing left to apply to → ORPHAN_OVERRIDE (R-034-4).
ALTER TABLE user_override ADD COLUMN last_replayed_at TIMESTAMPTZ;

-- R-034-5: every user change. Single user, so actor is 'user' (or 'device:<id>' / 'system').
CREATE TABLE audit_log (
  id        UUID        PRIMARY KEY,
  at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  actor     TEXT        NOT NULL,
  entity    TEXT        NOT NULL,
  entity_id TEXT,
  action    TEXT        NOT NULL,
  before    JSONB,
  after     JSONB
);

CREATE INDEX audit_log_entity_idx ON audit_log (entity, entity_id, at DESC);
