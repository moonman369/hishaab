/**
 * Money is integer paise everywhere (H-1). Rupees exist only in the final display string.
 * The formatter is hand-written so it does not depend on Hermes `Intl` support for en-IN (decision 2026-11-26).
 */
declare const PaiseBrand: unique symbol;
export type Paise = number & { readonly [PaiseBrand]: true };

/** Brands a backend `…Paise` value. Throws on anything that is not a safe integer. */
export function paise(n: number): Paise {
  if (!Number.isSafeInteger(n)) throw new RangeError(`not a whole number of paise: ${String(n)}`);
  return n as Paise;
}

export interface FormatInrOptions {
  /** 'auto' (default): minus on negatives. 'always': also + on positives. 'never': no sign at all. */
  sign?: 'auto' | 'always' | 'never';
  /** 2 (default) or 0 (rounded half away from zero). */
  decimals?: 0 | 2;
}

/** `1234567` → `12,34,567` (last three digits, then pairs). */
function groupIndian(digits: string): string {
  if (digits.length <= 3) return digits;
  const last3 = digits.slice(-3);
  let rest = digits.slice(0, -3);
  const parts: string[] = [];
  while (rest.length > 2) {
    parts.unshift(rest.slice(-2));
    rest = rest.slice(0, -2);
  }
  if (rest.length > 0) parts.unshift(rest);
  return `${parts.join(',')},${last3}`;
}

export function formatInr(value: Paise, opts: FormatInrOptions = {}): string {
  const { sign = 'auto', decimals = 2 } = opts;
  if (!Number.isSafeInteger(value)) throw new RangeError(`not a whole number of paise: ${String(value)}`);
  const abs = Math.abs(value);
  const frac = abs % 100;
  // (abs - frac) is an exact multiple of 100, so this division is exact for every safe integer.
  let rupees = (abs - frac) / 100;
  let tail = '';
  if (decimals === 2) tail = `.${String(frac).padStart(2, '0')}`;
  else if (frac >= 50) rupees += 1;

  const isZero = rupees === 0 && (decimals === 0 || frac === 0);
  let prefix = '';
  if (!isZero && sign !== 'never') {
    if (value < 0) prefix = '-';
    else if (sign === 'always') prefix = '+';
  }
  return `${prefix}₹${groupIndian(String(rupees))}${tail}`;
}

export type ParseInrError = 'EMPTY' | 'INVALID' | 'TOO_MANY_DECIMALS' | 'TOO_LARGE';
export type ParseInrResult = { ok: true; paise: Paise } | { ok: false; error: ParseInrError };

/**
 * Parses what you type into an amount field: `450`, `450.5`, `1,234.50`, `₹ 1,00,000`.
 * Positive amounts only; commas only between digits; at most two decimals. Never goes through a float.
 */
export function parseInrInput(text: string): ParseInrResult {
  const t = text.trim().replace(/^₹\s*/, '');
  if (text.trim() === '') return { ok: false, error: 'EMPTY' };
  const m = /^(\d+(?:,\d+)*)?(?:\.(\d*))?$/.exec(t);
  if (m === null || t === '' || t === '.') return { ok: false, error: 'INVALID' };
  const intDigits = (m[1] ?? '').replace(/,/g, '');
  const fracDigits = m[2] ?? '';
  if (intDigits === '' && fracDigits === '') return { ok: false, error: 'INVALID' };
  if (fracDigits.length > 2) return { ok: false, error: 'TOO_MANY_DECIMALS' };
  const digits = `${intDigits === '' ? '0' : intDigits}${fracDigits.padEnd(2, '0')}`.replace(/^0+(?=\d)/, '');
  if (digits.length > 15) return { ok: false, error: 'TOO_LARGE' };
  const n = Number(digits);
  if (!Number.isSafeInteger(n)) return { ok: false, error: 'TOO_LARGE' };
  return { ok: true, paise: n as Paise };
}
