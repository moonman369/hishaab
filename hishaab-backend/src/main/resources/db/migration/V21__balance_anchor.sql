-- Ayan, 2026-12-04: a balance you enter for a savings account ("Axis had 12,345.00 on 1 Dec"). The current balance is
-- the newest known balance (this one, or one printed in an SMS) plus the credits and minus the debits after it.
-- One per account; setting it again replaces it. Accounts survive rebuilds, so this does too; merging an account
-- into another drops the merged one's balance (the target keeps its own).
CREATE TABLE balance_anchor (
  account_id   UUID        PRIMARY KEY REFERENCES account (id) ON DELETE CASCADE,
  amount_paise BIGINT      NOT NULL,
  as_of        TIMESTAMPTZ NOT NULL,
  set_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
