import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { TXN_FILTER_KEYS, toQuery } from '../src/filter.ts';

describe('TxnFilter (R-M001-5)', () => {
  it('AC-M001-5 writes multi-values as repeated params, in the order given', () => {
    assert.equal(toQuery({ kind: ['SPEND', 'INCOME'], from: '2026-11-01' }), 'kind=SPEND&kind=INCOME&from=2026-11-01');
  });

  it('uses exactly the backend parameter names', () => {
    assert.deepEqual(
      [...TXN_FILTER_KEYS].sort(),
      ['accountId', 'categoryId', 'categorySource', 'channel', 'direction', 'from', 'kind', 'maxPaise', 'merchantId', 'minPaise', 'q', 'sort', 'source', 'status', 'to'],
    );
  });

  it('skips empty values and encodes text', () => {
    assert.equal(toQuery({ kind: [], q: '', to: undefined, minPaise: 0, channel: ['UPI'] }), 'minPaise=0&channel=UPI');
    assert.equal(toQuery({ q: 'chai & co' }), 'q=chai+%26+co');
  });

  it('an empty filter is an empty string', () => {
    assert.equal(toQuery({}), '');
  });
});
