import { formatAgo } from '@hishaab/core';
import type { DropReason, Permissions, SyncPhase, SyncStatus } from '../../../modules/hishaab-sync';

export type BannerAction = 'OPEN_SETUP' | 'GRANT_PERMISSION' | 'SYNC_NOW';

export interface Banner {
  /** The code the screen shows (R-M023-4). */
  code: string;
  title: string;
  detail: string;
  action: BannerAction;
  actionLabel: string;
}

/** R-M023-2: no successful sync for longer than this is "late". */
export const LATE_AFTER_MS = 36 * 3_600_000;

const REMOVED = new Set(['DEVICE_REVOKED', 'DEVICE_REMOVED']);

/**
 * The red banner on Sync home (R-M023-2, H-13): the most urgent problem first, each with its fix.
 * Returns null when sync is healthy.
 */
export function syncBanner(status: SyncStatus, perms: Permissions | null, nowMs: number): Banner | null {
  const code = status.lastError?.code;
  if (status.state === 'NEEDS_SETUP' && code !== undefined && REMOVED.has(code)) {
    return { code, title: 'This phone was removed', detail: 'Sync has stopped. Set this phone up again to restart it.', action: 'OPEN_SETUP', actionLabel: 'Open setup' };
  }
  if (perms !== null && perms.sms !== 'granted') {
    return {
      code: 'SMS_PERMISSION_MISSING',
      title: 'SMS permission is off',
      detail: 'Hishaab cannot read bank SMS, so nothing is synced.',
      action: 'GRANT_PERMISSION',
      actionLabel: 'Grant permission',
    };
  }
  if (status.state === 'NEEDS_SETUP') {
    return { code: code ?? 'NOT_CONFIGURED', title: 'This phone is not set up', detail: 'Finish setup to start syncing.', action: 'OPEN_SETUP', actionLabel: 'Open setup' };
  }
  if (status.state === 'FAILED') {
    return { code: code ?? 'FAILED', title: 'Sync failed', detail: `Error ${code ?? 'FAILED'}.`, action: 'SYNC_NOW', actionLabel: 'Sync now' };
  }
  if (status.state !== 'RUNNING') {
    if (status.lastSuccessAtMs === null) {
      return { code: 'SYNC_LATE', title: 'Sync is late', detail: 'No successful sync yet.', action: 'SYNC_NOW', actionLabel: 'Sync now' };
    }
    if (nowMs - status.lastSuccessAtMs > LATE_AFTER_MS) {
      return { code: 'SYNC_LATE', title: 'Sync is late', detail: `Last success ${formatAgo(status.lastSuccessAtMs, nowMs)}.`, action: 'SYNC_NOW', actionLabel: 'Sync now' };
    }
  }
  return null;
}

export const PHASE_LABEL: Record<SyncPhase, string> = {
  NEEDS_SETUP: 'Needs setup',
  IDLE: 'Idle',
  RUNNING: 'Running',
  RETRYING: 'Retrying',
  FAILED: 'Failed',
};

export const DROP_REASON_LABEL: Record<DropReason, string> = {
  OTP: 'OTP',
  PROMO: 'Promotion',
  NO_MONEY: 'No amount',
  NOT_TICKED: 'Sender not ticked',
  NOT_A_SENDER_ID: 'Not a bank sender',
  NOT_ON_SERVER_ALLOWLIST: 'Not on server allowlist',
  INVALID: 'Too long or invalid',
};

/** Why "Upload this one anyway" is not offered (ForcedUpload.blocker codes). */
export const UPLOAD_ANYWAY_BLOCKER_TEXT: Record<string, string> = {
  SERVER_WOULD_REJECT: 'The server would reject this message.',
  SYNC_NOT_IDLE: 'Can be uploaded once the current sync has finished.',
  NOT_YET_SYNCED: 'Can be uploaded after the next successful sync.',
};
