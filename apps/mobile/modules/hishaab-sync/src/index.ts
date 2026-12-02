import { type EventSubscription, NativeModule, requireNativeModule } from 'expo';

/**
 * Typed TS API of the Kotlin sync module (SPEC §4.7). Mirrors sync-core's `BridgeMaps` (tested on the JVM).
 * Errors are thrown as `{code, message}` (R-M023-4): branch on `code`, never on the text (H-8).
 */
export type PermState = 'granted' | 'denied' | 'blocked';
export type SyncPhase = 'NEEDS_SETUP' | 'IDLE' | 'RUNNING' | 'RETRYING' | 'FAILED';
export type DropReason = 'NOT_A_SENDER_ID' | 'NOT_TICKED' | 'NOT_ON_SERVER_ALLOWLIST' | 'OTP' | 'PROMO' | 'NO_MONEY' | 'INVALID';

export interface RunCounts {
  read: number;
  dropped: Partial<Record<DropReason, number>>;
  uploaded: number;
  accepted: number;
  duplicate: number;
  rejected: number;
  batches: number;
  /** Batches sent so far in the current run (progress). */
  batchesDone: number;
}

export interface SyncStatus {
  state: SyncPhase;
  lastRunAtMs: number | null;
  lastSuccessAtMs: number | null;
  nextRunAtMs: number | null;
  lastError: { code: string; at: number } | null;
  lastRun: RunCounts | null;
  filterVersion: number;
}

export interface Permissions {
  sms: PermState;
  notifications: PermState;
  batteryExempt: boolean;
}

/** Local only: a masked sample, never a body (R-M023-3, R-M030-3). */
export interface SenderSummary {
  middlePart: string;
  rawSenders: string[];
  count: number;
  lastAtMs: number;
  sample: string;
  /** Looks like a bank or fund house: suggested, never ticked for you. */
  suggested: boolean;
}

export interface LocalItem {
  id: string;
  sender: string;
  receivedAtMs: number;
  sample: string;
}

export interface FilterPreview {
  uploadCount: number;
  dropped: Partial<Record<DropReason, number>>;
  uploads: LocalItem[];
}

export interface RejectedItem {
  id: string;
  sender: string;
  receivedAtMs: number;
  reason: string;
}

export interface DroppedItem extends LocalItem {
  reason: DropReason;
  rule: string | null;
  /** null = "Upload this one anyway" allowed; else SERVER_WOULD_REJECT | SYNC_NOT_IDLE | NOT_YET_SYNCED. */
  uploadAnywayBlocker: string | null;
}

/** Non-secret part of `GET /device/config` (SPEC-M030 step 1). */
export interface DeviceCheck {
  backfillDays: number;
  senderAllowlist: string[];
  cursorMs: number | null;
}

export interface ForcedUploadRecord {
  id: string;
  sender: string;
  receivedAtMs: number;
  reason: DropReason;
  atMs: number;
}

declare class HishaabSyncModule extends NativeModule<{ onStatus: (s: SyncStatus) => void }> {
  ping(): string;
  googleIdToken(webClientId: string): Promise<{ idToken: string }>;
  configure(opts: { apiBase: string; deviceToken: string; deviceId: string }): Promise<void>;
  isConfigured(): Promise<boolean>;
  getDeviceId(): Promise<string | null>;
  checkDevice(): Promise<DeviceCheck>;
  clearDevice(): Promise<void>;
  checkPermissions(): Promise<Permissions>;
  requestSmsPermission(): Promise<PermState>;
  requestNotificationPermission(): Promise<PermState>;
  openBatterySettings(): Promise<void>;
  openAppSettings(): Promise<void>;
  setSecureScreen(on: boolean): Promise<void>;
  listSenders(days: number): Promise<SenderSummary[]>;
  getTickedSenders(): Promise<string[]>;
  setTickedSenders(middleParts: string[]): Promise<void>;
  previewUpload(days: number, tickedSenders: string[] | null): Promise<FilterPreview>;
  syncNow(): Promise<void>;
  ensureScheduled(): Promise<{ nextRunAtMs: number }>;
  getStatus(): Promise<SyncStatus>;
  getRejected(): Promise<RejectedItem[]>;
  getDropped(days: number): Promise<DroppedItem[]>;
  uploadDroppedAnyway(id: string, days: number): Promise<{ duplicate: boolean }>;
  getForcedUploads(): Promise<ForcedUploadRecord[]>;
  updateFcmToken(token: string): Promise<void>;
}

const native = requireNativeModule<HishaabSyncModule>('HishaabSync');

/** The bridge as the app uses it; `addStatusListener` wraps the `onStatus` event. */
export const HishaabSync = {
  ping: () => native.ping(),
  googleIdToken: (webClientId: string) => native.googleIdToken(webClientId),
  configure: (opts: { apiBase: string; deviceToken: string; deviceId: string }) => native.configure(opts),
  isConfigured: () => native.isConfigured(),
  getDeviceId: () => native.getDeviceId(),
  checkDevice: () => native.checkDevice(),
  clearDevice: () => native.clearDevice(),
  checkPermissions: () => native.checkPermissions(),
  requestSmsPermission: () => native.requestSmsPermission(),
  requestNotificationPermission: () => native.requestNotificationPermission(),
  openBatterySettings: () => native.openBatterySettings(),
  openAppSettings: () => native.openAppSettings(),
  /** App lock (R-M050-3): hide the app in recent apps. */
  setSecureScreen: (on: boolean) => native.setSecureScreen(on),
  listSenders: (days: number) => native.listSenders(days),
  getTickedSenders: () => native.getTickedSenders(),
  setTickedSenders: (middleParts: string[]) => native.setTickedSenders(middleParts),
  /** `tickedSenders`: preview a selection that is not saved yet (SPEC-M030 step 4); omit for the saved one. */
  previewUpload: (days: number, tickedSenders?: string[]) => native.previewUpload(days, tickedSenders ?? null),
  syncNow: () => native.syncNow(),
  ensureScheduled: () => native.ensureScheduled(),
  getStatus: () => native.getStatus(),
  getRejected: () => native.getRejected(),
  getDropped: (days: number) => native.getDropped(days),
  uploadDroppedAnyway: (id: string, days: number) => native.uploadDroppedAnyway(id, days),
  getForcedUploads: () => native.getForcedUploads(),
  updateFcmToken: (token: string) => native.updateFcmToken(token),
  addStatusListener: (cb: (s: SyncStatus) => void): EventSubscription => native.addListener('onStatus', cb),
};

export type HishaabSyncApi = typeof HishaabSync;
