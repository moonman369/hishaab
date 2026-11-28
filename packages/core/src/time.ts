/**
 * Every date shown in the app is IST (UTC+05:30, no daylight saving). Date filters are `yyyy-MM-dd`
 * inclusive IST days (BACKEND-FOR-ANDROID §2). Implemented on UTC arithmetic so it does not depend on
 * the phone's time zone or on Hermes `Intl` time-zone data.
 */
const IST_OFFSET_MS = 330 * 60_000;
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'] as const;

/** `yyyy-MM-dd` */
export type IstDay = string;

function toMs(t: string | number): number {
  const ms = typeof t === 'number' ? t : Date.parse(t);
  if (!Number.isFinite(ms)) throw new RangeError(`not a time: ${String(t)}`);
  return ms;
}

/** A Date whose UTC fields read as IST wall-clock fields. */
function istFields(t: string | number): Date {
  return new Date(toMs(t) + IST_OFFSET_MS);
}

const pad2 = (n: number): string => String(n).padStart(2, '0');

/** `2026-11-17T16:12:00Z` → `17 Nov 2026, 21:42` */
export function formatIst(t: string | number): string {
  const d = istFields(t);
  return `${d.getUTCDate()} ${MONTHS[d.getUTCMonth()]} ${d.getUTCFullYear()}, ${pad2(d.getUTCHours())}:${pad2(d.getUTCMinutes())}`;
}

/** `21:42` */
export function formatIstTime(t: string | number): string {
  const d = istFields(t);
  return `${pad2(d.getUTCHours())}:${pad2(d.getUTCMinutes())}`;
}

/** `17 Nov 2026` from a time or an IstDay. */
export function formatIstDate(t: string | number): string {
  const d = typeof t === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(t) ? parseDay(t) : istFields(t);
  return `${d.getUTCDate()} ${MONTHS[d.getUTCMonth()]} ${d.getUTCFullYear()}`;
}

/** The IST calendar day of an instant. */
export function istDay(t: string | number): IstDay {
  const d = istFields(t);
  return `${d.getUTCFullYear()}-${pad2(d.getUTCMonth() + 1)}-${pad2(d.getUTCDate())}`;
}

export function istToday(nowMs: number = Date.now()): IstDay {
  return istDay(nowMs);
}

/** `yyyy-MM-dd` → a Date at 00:00 UTC of that calendar day (for field access only). */
function parseDay(day: IstDay): Date {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day);
  if (m === null) throw new RangeError(`not a yyyy-MM-dd day: ${day}`);
  const [y, mo, da] = [Number(m[1]), Number(m[2]), Number(m[3])];
  const d = new Date(Date.UTC(y, mo - 1, da));
  if (d.getUTCFullYear() !== y || d.getUTCMonth() !== mo - 1 || d.getUTCDate() !== da) {
    throw new RangeError(`not a calendar day: ${day}`);
  }
  return d;
}

/**
 * The inclusive `from`/`to` of the month containing `day`, shifted by `offsetMonths`
 * (−1 = the month before, for the dashboard month switcher).
 */
export function istMonthRange(day: IstDay, offsetMonths = 0): { from: IstDay; to: IstDay } {
  const d = parseDay(day);
  const first = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + offsetMonths, 1));
  const last = new Date(Date.UTC(first.getUTCFullYear(), first.getUTCMonth() + 1, 0));
  const fmt = (x: Date): IstDay => `${x.getUTCFullYear()}-${pad2(x.getUTCMonth() + 1)}-${pad2(x.getUTCDate())}`;
  return { from: fmt(first), to: fmt(last) };
}

/** `6 h ago` for freshness labels. `null` → `never`. */
export function formatAgo(t: string | number | null | undefined, nowMs: number = Date.now()): string {
  if (t === null || t === undefined) return 'never';
  const diff = Math.max(0, nowMs - toMs(t));
  const min = Math.floor(diff / 60_000);
  if (min < 1) return 'just now';
  if (min < 60) return `${min} min ago`;
  const h = Math.floor(min / 60);
  if (h < 48) return `${h} h ago`;
  return `${Math.floor(h / 24)} d ago`;
}
