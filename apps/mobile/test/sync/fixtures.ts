import type { DroppedItem, Permissions, SyncStatus } from '../../modules/hishaab-sync';

export const NOW = Date.parse('2026-12-02T12:00:00Z');
export const HOUR = 3_600_000;

export function status(over: Partial<SyncStatus> = {}): SyncStatus {
  return {
    state: 'IDLE',
    lastRunAtMs: NOW - 2 * HOUR,
    lastSuccessAtMs: NOW - 2 * HOUR,
    nextRunAtMs: NOW + 8 * HOUR,
    lastError: null,
    lastRun: { read: 40, dropped: {}, uploaded: 0, accepted: 0, duplicate: 0, rejected: 0, batches: 0, batchesDone: 0 },
    filterVersion: 1,
    ...over,
  };
}

export const allowed: Permissions = { sms: 'granted', notifications: 'granted', batteryExempt: true };

export function dropped(over: Partial<DroppedItem> = {}): DroppedItem {
  return {
    id: 'a'.repeat(64),
    sender: 'AX-AXISBK-S',
    receivedAtMs: NOW - 5 * HOUR,
    sample: '48•••• is your OTP for login. Do not share.',
    reason: 'OTP',
    rule: 'OTP:otp-with-code',
    uploadAnywayBlocker: null,
    ...over,
  };
}
