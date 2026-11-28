import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { formatInr, paise, parseInrInput } from '../src/money.ts';

describe('formatInr (R-M001-1)', () => {
  it('AC-M001-1 formats with Indian grouping, a minus for negatives and paise digits', () => {
    assert.equal(formatInr(paise(12345678)), '₹1,23,456.78');
    assert.equal(formatInr(paise(-45000)), '-₹450.00');
    assert.equal(formatInr(paise(5)), '₹0.05');
  });

  it('groups lakhs and crores', () => {
    assert.equal(formatInr(paise(123456789000)), '₹1,23,45,67,890.00');
    assert.equal(formatInr(paise(1234567890)), '₹1,23,45,678.90');
    assert.equal(formatInr(paise(100000)), '₹1,000.00');
    assert.equal(formatInr(paise(99999)), '₹999.99');
    assert.equal(formatInr(paise(0)), '₹0.00');
  });

  it('sign "always" puts + on positives and nothing on zero', () => {
    assert.equal(formatInr(paise(45000), { sign: 'always' }), '+₹450.00');
    assert.equal(formatInr(paise(-45000), { sign: 'always' }), '-₹450.00');
    assert.equal(formatInr(paise(0), { sign: 'always' }), '₹0.00');
  });

  it('sign "never" drops the minus (for lockups that show direction with an arrow)', () => {
    assert.equal(formatInr(paise(-45000), { sign: 'never' }), '₹450.00');
  });

  it('decimals 0 rounds half away from zero on whole paise', () => {
    assert.equal(formatInr(paise(12350), { decimals: 0 }), '₹124');
    assert.equal(formatInr(paise(12349), { decimals: 0 }), '₹123');
    assert.equal(formatInr(paise(-12350), { decimals: 0 }), '-₹124');
    assert.equal(formatInr(paise(-49), { decimals: 0 }), '₹0');
  });

  it('is exact at the largest safe integer (no float division)', () => {
    assert.equal(formatInr(paise(Number.MAX_SAFE_INTEGER)), '₹9,00,71,99,25,47,409.91');
  });

  it('paise() rejects non-integers', () => {
    assert.throws(() => paise(1.5));
    assert.throws(() => paise(Number.NaN));
    assert.throws(() => paise(2 ** 53));
  });
});

describe('parseInrInput (R-M001-2)', () => {
  it('AC-M001-2 parses grouped input with one decimal and rejects three decimals', () => {
    assert.deepEqual(parseInrInput('1,234.5'), { ok: true, paise: 123450 });
    assert.deepEqual(parseInrInput('12.345'), { ok: false, error: 'TOO_MANY_DECIMALS' });
  });

  it('accepts the documented shapes', () => {
    assert.deepEqual(parseInrInput('450'), { ok: true, paise: 45000 });
    assert.deepEqual(parseInrInput('450.5'), { ok: true, paise: 45050 });
    assert.deepEqual(parseInrInput('1,234.50'), { ok: true, paise: 123450 });
    assert.deepEqual(parseInrInput('  ₹ 1,00,000 '), { ok: true, paise: 10000000 });
    assert.deepEqual(parseInrInput('0.05'), { ok: true, paise: 5 });
    assert.deepEqual(parseInrInput('.5'), { ok: true, paise: 50 });
    assert.deepEqual(parseInrInput('7.'), { ok: true, paise: 700 });
  });

  it('rejects anything that is not a plain positive amount', () => {
    assert.deepEqual(parseInrInput(''), { ok: false, error: 'EMPTY' });
    assert.deepEqual(parseInrInput('   '), { ok: false, error: 'EMPTY' });
    for (const bad of ['-5', 'abc', '1.2.3', '1e5', '12,', ',12', '1,,2', '.', '₹', '0x10', 'Infinity']) {
      assert.deepEqual(parseInrInput(bad), { ok: false, error: 'INVALID' }, bad);
    }
    assert.deepEqual(parseInrInput('99999999999999999'), { ok: false, error: 'TOO_LARGE' });
  });
});
