import { describe, expect, it } from '@jest/globals';
import { resumeStep, SETUP_KEY, SetupProgressStore, type SetupFacts, type SetupProgress } from '../../src/features/setup/progress';
import { FakeKv } from '../auth/fakes';

const ready: SetupFacts = { deviceOk: true, sms: 'granted', savedTicked: ['AXISBK'] };
const at = (step: SetupProgress['step'], ticked: string[] = ['AXISBK']): SetupProgress => ({ step, ticked });

describe('setup resume (SPEC-M030)', () => {
  it('AC-M030-3 setup killed at step 5 resumes at step 5', () => {
    expect(resumeStep(at('battery'), ready)).toBe('battery');
  });

  it('later steps resume where they were', () => {
    expect(resumeStep(at('notifications'), ready)).toBe('notifications');
    expect(resumeStep(at('backfill'), ready)).toBe('backfill');
    expect(resumeStep(at('preview'), ready)).toBe('preview');
  });

  it('an unregistered or removed phone always starts at step 1 (R-M030-5)', () => {
    expect(resumeStep(at('battery'), { ...ready, deviceOk: false })).toBe('register');
  });

  it('R-M030-4 a lost SMS permission reopens step 2', () => {
    expect(resumeStep(at('notifications'), { ...ready, sms: 'denied' })).toBe('sms');
    expect(resumeStep(at('done'), { ...ready, sms: 'blocked' })).toBe('sms');
  });

  it('steps after the confirmation need saved senders; the preview needs a selection', () => {
    expect(resumeStep(at('battery'), { ...ready, savedTicked: [] })).toBe('senders');
    expect(resumeStep(at('preview', []), ready)).toBe('senders');
  });

  it('a finished setup re-run starts at the sender picker (R-M030-5: no re-registering)', () => {
    expect(resumeStep(at('done'), ready)).toBe('senders');
  });

  it('a registered phone with permission skips steps 1 and 2', () => {
    expect(resumeStep(at('register', []), ready)).toBe('senders');
  });
});

describe('SetupProgressStore', () => {
  it('missing or broken progress starts from step 1', async () => {
    const kv = new FakeKv();
    const store = new SetupProgressStore(kv);
    expect(await store.read()).toEqual({ step: 'register', ticked: [] });
    await kv.set(SETUP_KEY, '{oops');
    expect(await store.read()).toEqual({ step: 'register', ticked: [] });
    await kv.set(SETUP_KEY, JSON.stringify({ step: 'somewhere', ticked: ['A'] }));
    expect(await store.read()).toEqual({ step: 'register', ticked: [] });
  });

  it('round-trips the step and the selection', async () => {
    const store = new SetupProgressStore(new FakeKv());
    await store.write({ step: 'preview', ticked: ['AXISBK', 'SBIINB'] });
    expect(await store.read()).toEqual({ step: 'preview', ticked: ['AXISBK', 'SBIINB'] });
  });
});
