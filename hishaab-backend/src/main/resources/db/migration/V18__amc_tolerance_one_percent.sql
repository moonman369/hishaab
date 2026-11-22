-- Ayan, 2026-11-22: a fund-house allotment may be up to 1% below the instalment (was 0.01%, SPEC-046 R-046-3).
-- Only the untouched default changes; a value you set yourself is kept.
UPDATE settings SET value = '10000' WHERE key = 'investments.amcTolerancePpm' AND value = '100'::jsonb;
