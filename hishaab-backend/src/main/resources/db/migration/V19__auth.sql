-- SPEC-050: real login. One allowed person (HISHAAB_ALLOWED_EMAIL); rows exist only after a successful login.

CREATE TABLE app_user (
  id         UUID        PRIMARY KEY,
  email      TEXT        NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  last_login_at TIMESTAMPTZ
);
CREATE UNIQUE INDEX ux_app_user_email ON app_user (lower(email));

-- Mobile refresh tokens, rotated on every use (R-050-4). Only the SHA-256 of a token is stored.
CREATE TABLE refresh_token (
  id          UUID        PRIMARY KEY,
  user_id     UUID        NOT NULL REFERENCES app_user (id),
  family_id   UUID        NOT NULL,                 -- every token descended from one login
  token_hash  TEXT        NOT NULL UNIQUE,
  expires_at  TIMESTAMPTZ NOT NULL,
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  revoked_at  TIMESTAMPTZ,
  replaced_by UUID        REFERENCES refresh_token (id)
);
CREATE INDEX refresh_token_family_idx ON refresh_token (family_id);

-- Long-lived scoped tokens for scripts (R-050-7). Shown once at creation.
CREATE TABLE api_token (
  id           UUID        PRIMARY KEY,
  name         TEXT        NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 60),
  token_hash   TEXT        NOT NULL UNIQUE,
  scopes       TEXT[]      NOT NULL CHECK (scopes <@ ARRAY['read', 'write', 'admin'] AND cardinality(scopes) >= 1),
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  revoked_at   TIMESTAMPTZ,
  last_used_at TIMESTAMPTZ
);
