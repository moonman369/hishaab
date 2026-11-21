-- SPEC-035 R-035-7: a savings account with no balance-bearing SMS for this many days is flagged stale.
INSERT INTO settings (key, value) VALUES ('balance.staleDays', '14');
