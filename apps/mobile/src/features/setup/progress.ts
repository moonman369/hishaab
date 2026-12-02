import type { PermState } from '../../../modules/hishaab-sync';
import type { KeyValueStore } from '../../auth/tokens';

/** SPEC-M030: one screen per step, in this order. */
export const SETUP_STEPS = ['register', 'sms', 'senders', 'preview', 'battery', 'notifications', 'backfill'] as const;
export type SetupStep = (typeof SETUP_STEPS)[number];

/**
 * Saved after every step so a restart resumes (AC-M030-3). `ticked` is the selection on step 3 before you confirm
 * it on step 4; it is saved on the phone only, never sent (R-M030-3). No tokens here.
 */
export interface SetupProgress {
  step: SetupStep | 'done';
  ticked: string[];
}

export const SETUP_KEY = 'hishaab.setup.v1';
const START: SetupProgress = { step: 'register', ticked: [] };

export class SetupProgressStore {
  constructor(private readonly kv: KeyValueStore) {}

  async read(): Promise<SetupProgress> {
    const raw = await this.kv.get(SETUP_KEY);
    if (raw === null) return START;
    try {
      const o = JSON.parse(raw) as { step?: unknown; ticked?: unknown };
      const step = o.step === 'done' || SETUP_STEPS.includes(o.step as SetupStep) ? (o.step as SetupProgress['step']) : null;
      const ticked = Array.isArray(o.ticked) && o.ticked.every((t) => typeof t === 'string') ? (o.ticked as string[]) : null;
      return step !== null && ticked !== null ? { step, ticked } : START;
    } catch {
      return START;
    }
  }

  async write(p: SetupProgress): Promise<void> {
    await this.kv.set(SETUP_KEY, JSON.stringify(p));
  }
}

/** What is true on the phone right now. */
export interface SetupFacts {
  /** Registered and `/device/config` answers (step 1 can be skipped). */
  deviceOk: boolean;
  sms: PermState;
  /** Senders saved on the phone (only after step 4 was confirmed). */
  savedTicked: string[];
}

const index = (s: SetupStep) => SETUP_STEPS.indexOf(s);

/**
 * Where setup continues: the saved step, but never past something that is not true any more.
 * - Not registered or removed → step 1 (R-M030-5: only then is the phone registered again).
 * - SMS permission lost → step 2 (R-M030-4).
 * - A finished setup re-run starts at the sender picker (R-M030-2: changing senders shows the preview first).
 * - Steps after the confirmation need saved senders; the preview needs a selection.
 */
export function resumeStep(saved: SetupProgress, facts: SetupFacts): SetupStep {
  if (!facts.deviceOk) return 'register';
  if (facts.sms !== 'granted') return 'sms';
  const step: SetupStep = saved.step === 'done' || index(saved.step) < index('senders') ? 'senders' : saved.step;
  if (step === 'preview' && saved.ticked.length === 0) return 'senders';
  if (index(step) > index('preview') && facts.savedTicked.length === 0) return 'senders';
  return step;
}
