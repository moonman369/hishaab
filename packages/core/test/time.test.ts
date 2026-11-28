import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { formatAgo, formatIst, formatIstTime, istDay, istMonthRange, istToday } from '../src/time.ts';

describe('IST time (R-M001-3)', () => {
  it('AC-M001-3 formatIst shows 21:42 on 17 Nov for 16:12Z', () => {
    assert.equal(formatIst('2026-11-17T16:12:00Z'), '17 Nov 2026, 21:42');
    assert.equal(formatIstTime('2026-11-17T16:12:00Z'), '21:42');
  });

  it('accepts explicit offsets', () => {
    assert.equal(formatIst('2026-11-17T21:42:00+05:30'), '17 Nov 2026, 21:42');
  });

  it('crosses midnight into the next IST day', () => {
    assert.equal(istDay('2026-11-30T18:30:00Z'), '2026-12-01');
    assert.equal(istDay('2026-11-30T18:29:59Z'), '2026-11-30');
    assert.equal(istDay(Date.parse('2026-12-31T18:30:00Z')), '2027-01-01');
  });

  it('istToday uses the IST calendar day of "now"', () => {
    assert.equal(istToday(Date.parse('2026-11-26T19:00:00Z')), '2026-11-27');
  });

  it('istMonthRange gives inclusive first and last IST days', () => {
    assert.deepEqual(istMonthRange('2026-11-17'), { from: '2026-11-01', to: '2026-11-30' });
    assert.deepEqual(istMonthRange('2028-02-10'), { from: '2028-02-01', to: '2028-02-29' });
    assert.deepEqual(istMonthRange('2026-12-05'), { from: '2026-12-01', to: '2026-12-31' });
  });

  it('istMonthRange accepts an offset in months for the month switcher', () => {
    assert.deepEqual(istMonthRange('2026-01-31', -1), { from: '2025-12-01', to: '2025-12-31' });
    assert.deepEqual(istMonthRange('2026-11-17', 2), { from: '2027-01-01', to: '2027-01-31' });
  });

  it('rejects malformed input instead of guessing', () => {
    assert.throws(() => formatIst('not a date'));
    assert.throws(() => istMonthRange('2026-13-01'));
  });

  it('formatAgo gives short relative times', () => {
    const now = Date.parse('2026-11-26T12:00:00Z');
    assert.equal(formatAgo(now - 30_000, now), 'just now');
    assert.equal(formatAgo(now - 5 * 60_000, now), '5 min ago');
    assert.equal(formatAgo(now - 6 * 3_600_000, now), '6 h ago');
    assert.equal(formatAgo(now - 3 * 86_400_000, now), '3 d ago');
    assert.equal(formatAgo(null, now), 'never');
  });
});
