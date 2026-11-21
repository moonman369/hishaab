-- SPEC-043: nested categories (max depth 2, R-043-2) and the rules that assign them (HLD §4.5). Not derived
-- data: rebuilds never touch them.

CREATE TABLE category (
  id          UUID        PRIMARY KEY,
  name        TEXT        NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 60),
  parent_id   UUID        REFERENCES category (id),
  icon        TEXT,
  color_token TEXT,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  CHECK (parent_id IS NULL OR parent_id <> id)
);

-- Sibling names are unique, ignoring case.
CREATE UNIQUE INDEX ux_category_sibling_name
  ON category (COALESCE(parent_id, '00000000-0000-0000-0000-000000000000'::uuid), lower(btrim(name)));
CREATE INDEX category_parent_idx ON category (parent_id);

CREATE TABLE category_rule (
  id          UUID        PRIMARY KEY,
  match_type  TEXT        NOT NULL CHECK (match_type IN ('MERCHANT', 'PERSON', 'KEYWORD')),
  match_value TEXT        NOT NULL,                 -- merchant id (MERCHANT / PERSON) or keyword
  category_id UUID        NOT NULL REFERENCES category (id),
  priority    INT         NOT NULL DEFAULT 0 CHECK (priority BETWEEN -1000 AND 1000),
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- One rule per merchant / person / keyword (keywords ignoring case).
CREATE UNIQUE INDEX ux_category_rule_match ON category_rule (match_type, lower(match_value));
CREATE INDEX category_rule_category_idx ON category_rule (category_id);

ALTER TABLE transaction ADD CONSTRAINT transaction_category_fk FOREIGN KEY (category_id) REFERENCES category (id);
ALTER TABLE merchant ADD CONSTRAINT merchant_default_category_fk
  FOREIGN KEY (default_category_id) REFERENCES category (id);

-- Default tree (SPEC-043).
DO $$
DECLARE
  top    TEXT[] := ARRAY['Food', 'Transport', 'Shopping', 'Bills', 'Health', 'Entertainment', 'Travel', 'Education',
                         'Investments', 'Transfers to people', 'Other'];
  t      TEXT;
  parent UUID;
  child  TEXT;
BEGIN
  FOREACH t IN ARRAY top LOOP
    parent := gen_random_uuid();
    INSERT INTO category (id, name) VALUES (parent, t);
    FOREACH child IN ARRAY CASE t
        WHEN 'Food' THEN ARRAY['Groceries', 'Eating out', 'Delivery']
        WHEN 'Transport' THEN ARRAY['Fuel', 'Cab', 'Public']
        WHEN 'Bills' THEN ARRAY['Electricity', 'Mobile', 'Internet', 'Rent']
        ELSE ARRAY[]::TEXT[] END LOOP
      INSERT INTO category (id, name, parent_id) VALUES (gen_random_uuid(), child, parent);
    END LOOP;
  END LOOP;
END
$$;
