import { formatIstDate } from '@hishaab/core';
import { useCallback, useEffect, useRef, useState } from 'react';
import { ActivityIndicator, AppState, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from 'react-native';
import type { DropReason, FilterPreview, HishaabSyncApi, PermState, SenderSummary, SyncStatus } from '../../../modules/hishaab-sync';
import { errorCode } from '../../auth/signInErrors';
import { DROP_REASON_LABEL } from '../sync/banner';
import { batteryGuide } from './battery';
import { resumeStep, SETUP_STEPS, type SetupProgress, type SetupStep } from './progress';

/** The bridge functions setup uses (mocked in tests). */
export type SetupBridge = Pick<
  HishaabSyncApi,
  | 'isConfigured'
  | 'checkDevice'
  | 'configure'
  | 'checkPermissions'
  | 'requestSmsPermission'
  | 'requestNotificationPermission'
  | 'openAppSettings'
  | 'openBatterySettings'
  | 'listSenders'
  | 'getTickedSenders'
  | 'setTickedSenders'
  | 'previewUpload'
  | 'syncNow'
  | 'getStatus'
  | 'addStatusListener'
>;

export interface SetupDeps {
  sync: SetupBridge;
  /** `POST /devices {name}` with the user's session. The token goes straight to `configure` (R-M023-1). */
  registerDevice(name: string): Promise<{ deviceId?: string; deviceToken?: string }>;
  /** Q-M2: `PATCH /settings {"senders.allowlist": [...]}`; replaces the server's list. */
  saveServerAllowlist(middleParts: string[]): Promise<void>;
  progress: { read(): Promise<SetupProgress>; write(p: SetupProgress): Promise<void> };
  apiBase: string;
  device: { defaultName: string; manufacturer: string };
  onFinished(): void;
}

const TITLES: Record<SetupStep, string> = {
  register: 'Register this phone',
  sms: 'SMS access',
  senders: 'Pick senders',
  preview: 'Check what will be uploaded',
  battery: 'Battery',
  notifications: 'Notifications',
  backfill: 'First upload',
};

type View_ = { kind: 'loading' } | { kind: 'error'; code: string } | { kind: 'step'; step: SetupStep };

/**
 * SPEC-M030: from a fresh install to a finished backfill, one screen per step. Progress is saved after every step
 * (AC-M030-3). Nothing is uploaded before step 4 is confirmed (R-M030-1): the selection stays unsaved until then,
 * and a sync run with no saved senders does not read the inbox.
 */
export function SetupFlow({ deps }: { deps: SetupDeps }) {
  const { sync } = deps;
  const [view, setView] = useState<View_>({ kind: 'loading' });
  const [ticked, setTicked] = useState<string[]>([]);
  const [days, setDays] = useState(0);

  const go = useCallback(
    async (step: SetupStep | 'done', selection: string[]) => {
      await deps.progress.write({ step, ticked: selection });
      if (step === 'done') deps.onFinished();
      else setView({ kind: 'step', step });
    },
    [deps],
  );

  const load = useCallback(async () => {
    setView({ kind: 'loading' });
    try {
      const saved = await deps.progress.read();
      let deviceOk = false;
      if (await sync.isConfigured()) {
        try {
          const config = await sync.checkDevice();
          setDays(config.backfillDays);
          deviceOk = true;
        } catch (e) {
          const code = errorCode(e);
          // Removed or never set up → register again (R-M030-5). Anything else: we cannot tell, so stop and say why.
          if (code !== 'DEVICE_REVOKED' && code !== 'NOT_CONFIGURED') {
            setView({ kind: 'error', code });
            return;
          }
        }
      }
      const perms = await sync.checkPermissions();
      const savedTicked = await sync.getTickedSenders();
      const selection = saved.ticked.length > 0 ? saved.ticked : savedTicked;
      setTicked(selection);
      await go(resumeStep(saved, { deviceOk, sms: perms.sms, savedTicked }), selection);
    } catch (e) {
      setView({ kind: 'error', code: errorCode(e) });
    }
  }, [deps, sync, go]);

  useEffect(() => {
    void load();
  }, [load]);

  if (view.kind === 'loading') {
    return (
      <View style={styles.center}>
        <ActivityIndicator />
      </View>
    );
  }
  if (view.kind === 'error') {
    return (
      <View style={styles.page}>
        <Text style={styles.h1}>Can't continue setup</Text>
        <Text style={styles.error}>Error {view.code}</Text>
        <Button label="Try again" onPress={() => void load()} />
      </View>
    );
  }

  const step = view.step;
  const n = SETUP_STEPS.indexOf(step) + 1;
  return (
    <ScrollView contentContainerStyle={styles.page}>
      <Text style={styles.stepNo}>
        Step {n} of {SETUP_STEPS.length} · {TITLES[step]}
      </Text>
      {step === 'register' && <RegisterStep deps={deps} onDone={() => void load()} />}
      {step === 'sms' && <SmsStep sync={sync} days={days} onGranted={() => void go('senders', ticked)} />}
      {step === 'senders' && (
        <SendersStep
          sync={sync}
          days={days}
          initial={ticked}
          onNext={(selection) => {
            setTicked(selection);
            void go('preview', selection);
          }}
        />
      )}
      {step === 'preview' && <PreviewStep deps={deps} days={days} ticked={ticked} onBack={() => void go('senders', ticked)} onConfirmed={() => void go('battery', ticked)} />}
      {step === 'battery' && <BatteryStep sync={sync} manufacturer={deps.device.manufacturer} onNext={() => void go('notifications', ticked)} />}
      {step === 'notifications' && <NotificationsStep sync={sync} onNext={() => void go('backfill', ticked)} />}
      {step === 'backfill' && <BackfillStep sync={sync} onFinish={() => void go('done', ticked)} />}
    </ScrollView>
  );
}

// ---- Step 1

function RegisterStep({ deps, onDone }: { deps: SetupDeps; onDone: () => void }) {
  const [name, setName] = useState(deps.device.defaultName);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const register = async () => {
    setBusy(true);
    setError(null);
    try {
      const created = await deps.registerDevice(name.trim() || deps.device.defaultName);
      if (!created.deviceToken || !created.deviceId) throw Object.assign(new Error('bad response'), { code: 'BAD_DEVICE_RESPONSE' });
      // Straight to Kotlin (Keystore); JS keeps no copy (R-M023-1, H-5).
      await deps.sync.configure({ apiBase: deps.apiBase, deviceToken: created.deviceToken, deviceId: created.deviceId });
      onDone();
    } catch (e) {
      setError(errorCode(e));
      setBusy(false);
    }
  };

  return (
    <View style={styles.gap}>
      <Text>Give this phone a name. It is shown in the list of your devices.</Text>
      <TextInput accessibilityLabel="Phone name" value={name} onChangeText={setName} maxLength={100} style={styles.input} />
      {error !== null && <Text style={styles.error}>Registration failed: {error}</Text>}
      <Button label="Register this phone" onPress={() => void register()} disabled={busy || name.trim() === ''} />
    </View>
  );
}

// ---- Step 2

function SmsStep({ sync, days, onGranted }: { sync: SetupBridge; days: number; onGranted: () => void }) {
  const [state, setState] = useState<PermState | null>(null);
  const [error, setError] = useState<string | null>(null);

  const ask = async () => {
    setError(null);
    try {
      const r = await sync.requestSmsPermission();
      if (r === 'granted') onGranted();
      else setState(r);
    } catch (e) {
      setError(errorCode(e));
    }
  };

  // Back from App info: check again.
  useEffect(() => {
    const sub = AppState.addEventListener('change', (s) => {
      if (s !== 'active') return;
      void sync.checkPermissions().then((p) => {
        if (p.sms === 'granted') onGranted();
      }).catch(() => undefined);
    });
    return () => sub.remove();
  }, [sync, onGranted]);

  return (
    <View style={styles.gap}>
      <Text>Hishaab reads the SMS inbox on this phone: the last {days || 'few'} days now, then new messages every day.</Text>
      <Text>
        Only messages from senders you tick on the next screen, and that are not OTPs or promotions, are uploaded. Everything
        else stays on the phone.
      </Text>
      <Text style={styles.warn}>Uploaded messages are stored forever on your server; they cannot be deleted.</Text>
      {error !== null && <Text style={styles.error}>Error {error}</Text>}
      {state === 'denied' && <Text>Hishaab cannot sync without SMS access. You can ask again.</Text>}
      <Button label="Allow SMS access" onPress={() => void ask()} />
      {state === 'blocked' && (
        <View style={styles.gap}>
          <Text>Android will not show the request again. Turn SMS on in App info → Permissions.</Text>
          <Text>
            If SMS is greyed out (an app installed from a file): in App info, open the ⋮ menu → Allow restricted settings, then
            turn SMS on.
          </Text>
          <Button label="Open App info" onPress={() => void sync.openAppSettings().catch((e) => setError(errorCode(e)))} />
        </View>
      )}
    </View>
  );
}

// ---- Step 3

function SendersStep({ sync, days, initial, onNext }: { sync: SetupBridge; days: number; initial: string[]; onNext: (s: string[]) => void }) {
  const [senders, setSenders] = useState<SenderSummary[] | null>(null);
  const [picked, setPicked] = useState<Set<string>>(() => new Set(initial));
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    sync.listSenders(days).then(setSenders, (e) => setError(errorCode(e)));
  }, [sync, days]);

  const toggle = (part: string) =>
    setPicked((prev) => {
      const next = new Set(prev);
      if (next.has(part)) next.delete(part);
      else next.add(part);
      return next;
    });

  if (error !== null) return <Text style={styles.error}>Can't read the inbox: {error}</Text>;
  if (senders === null) return <ActivityIndicator />;

  return (
    <View style={styles.gap}>
      <Text>Tick the banks and fund houses whose messages may be uploaded. Suggestions are marked; nothing is ticked for you.</Text>
      {senders.length === 0 && <Text>No sender ids found in the last {days} days.</Text>}
      {senders.map((s) => {
        const on = picked.has(s.middlePart);
        return (
          <Pressable
            key={s.middlePart}
            accessibilityRole="checkbox"
            accessibilityState={{ checked: on }}
            accessibilityLabel={`${s.middlePart}, ${s.count} messages`}
            onPress={() => toggle(s.middlePart)}
            style={[styles.row, on && styles.rowOn]}
          >
            <Text style={styles.rowTitle}>
              {on ? '☑' : '☐'} {s.middlePart}
              {s.suggested ? '  · suggested' : ''}
            </Text>
            <Text style={styles.dim}>
              {s.count} messages · last {formatIstDate(s.lastAtMs)} · {s.rawSenders.join(', ')}
            </Text>
            <Text style={styles.dim}>{s.sample}</Text>
          </Pressable>
        );
      })}
      <Button label="Next" disabled={picked.size === 0} onPress={() => onNext([...picked].sort())} />
    </View>
  );
}

// ---- Step 4

function PreviewStep({ deps, days, ticked, onBack, onConfirmed }: { deps: SetupDeps; days: number; ticked: string[]; onBack: () => void; onConfirmed: () => void }) {
  const [preview, setPreview] = useState<FilterPreview | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    deps.sync.previewUpload(days, ticked).then(setPreview, (e) => setError(errorCode(e)));
  }, [deps, days, ticked]);

  const confirm = async () => {
    setBusy(true);
    setError(null);
    try {
      // Q-M2 (decision 2026-12-02): the server list first; if it cannot be saved, nothing changes on the phone.
      await deps.saveServerAllowlist(ticked);
      await deps.sync.setTickedSenders(ticked);
      onConfirmed();
    } catch (e) {
      setError(errorCode(e));
      setBusy(false);
    }
  };

  if (preview === null) return error !== null ? <Text style={styles.error}>Can't build the preview: {error}</Text> : <ActivityIndicator />;

  const reasons = (Object.entries(preview.dropped) as [DropReason, number][]).filter(([, c]) => c > 0);
  const stay = reasons.reduce((sum, [, c]) => sum + c, 0);
  return (
    <View style={styles.gap}>
      <Text style={styles.h1}>
        {preview.uploadCount} messages will be uploaded · {stay} stay on the phone
      </Text>
      {reasons.length > 0 && <Text style={styles.dim}>{reasons.map(([r, c]) => `${DROP_REASON_LABEL[r]} ${c}`).join(' · ')}</Text>}
      <Text style={styles.warn}>This cannot be undone: uploaded messages are stored forever.</Text>
      {error !== null && <Text style={styles.error}>Could not save your senders on the server: {error}. Nothing was uploaded.</Text>}
      <Button label="Upload these" disabled={busy} onPress={() => void confirm()} />
      <Button label="Back" disabled={busy} onPress={onBack} secondary />
      {preview.uploads.map((m) => (
        <View key={m.id} style={styles.row}>
          <Text style={styles.rowTitle}>
            {m.sender} · {formatIstDate(m.receivedAtMs)}
          </Text>
          <Text style={styles.dim}>{m.sample}</Text>
        </View>
      ))}
      {preview.uploads.length < preview.uploadCount && <Text style={styles.dim}>Showing the newest {preview.uploads.length}.</Text>}
    </View>
  );
}

// ---- Step 5

function BatteryStep({ sync, manufacturer, onNext }: { sync: SetupBridge; manufacturer: string; onNext: () => void }) {
  const [exempt, setExempt] = useState<boolean | null>(null);
  const [error, setError] = useState<string | null>(null);
  const guide = batteryGuide(manufacturer);

  const refresh = useCallback(() => {
    sync.checkPermissions().then((p) => setExempt(p.batteryExempt), (e) => setError(errorCode(e)));
  }, [sync]);

  useEffect(() => {
    refresh();
    const sub = AppState.addEventListener('change', (s) => s === 'active' && refresh());
    return () => sub.remove();
  }, [refresh]);

  return (
    <View style={styles.gap}>
      <Text>Android may stop the daily sync to save battery. Let Hishaab run in the background.</Text>
      <Text>{exempt ? 'Battery optimisation is off for Hishaab.' : 'Battery optimisation is on for Hishaab.'}</Text>
      {!exempt && <Button label="Allow background running" onPress={() => void sync.openBatterySettings().catch((e) => setError(errorCode(e)))} />}
      {guide !== null && (
        <View style={styles.gap}>
          <Text style={styles.rowTitle}>Extra steps for {guide.maker} phones</Text>
          {guide.steps.map((s, i) => (
            <Text key={s}>
              {i + 1}. {s}
            </Text>
          ))}
          <Button label="Open App info" secondary onPress={() => void sync.openAppSettings().catch((e) => setError(errorCode(e)))} />
        </View>
      )}
      {error !== null && <Text style={styles.error}>Error {error}</Text>}
      {!exempt && <Text style={styles.warn}>If you skip this, the daily sync may run late or not at all.</Text>}
      <Button label={exempt ? 'Next' : 'Skip for now'} onPress={onNext} secondary={!exempt} />
    </View>
  );
}

// ---- Step 6

function NotificationsStep({ sync, onNext }: { sync: SetupBridge; onNext: () => void }) {
  const [state, setState] = useState<PermState | null>(null);
  const [error, setError] = useState<string | null>(null);

  const ask = async () => {
    try {
      const r = await sync.requestNotificationPermission();
      if (r === 'granted') onNext();
      else setState(r);
    } catch (e) {
      setError(errorCode(e));
    }
  };

  return (
    <View style={styles.gap}>
      <Text>Get a short note after each daily scan: new transactions, money spent and anything that needs review.</Text>
      {state !== null && state !== 'granted' && <Text>Notifications are off. You can turn them on later in App info.</Text>}
      {error !== null && <Text style={styles.error}>Error {error}</Text>}
      <Button label="Allow notifications" onPress={() => void ask()} />
      <Button label="Skip" secondary onPress={onNext} />
    </View>
  );
}

// ---- Step 7

function BackfillStep({ sync, onFinish }: { sync: SetupBridge; onFinish: () => void }) {
  const started = useRef<number | null>(null);
  const [status, setStatus] = useState<SyncStatus | null>(null);
  const [error, setError] = useState<string | null>(null);

  const start = useCallback(() => {
    started.current = Date.now();
    setStatus(null);
    setError(null);
    sync.syncNow().catch((e) => setError(errorCode(e)));
  }, [sync]);

  useEffect(() => {
    const sub = sync.addStatusListener(setStatus);
    if (started.current === null) start();
    return () => sub.remove();
  }, [sync, start]);

  // Only this run counts: the worker stamps lastRunAtMs when it starts.
  const mine = status !== null && started.current !== null && status.lastRunAtMs !== null && status.lastRunAtMs >= started.current ? status : null;
  const counts = mine?.lastRun ?? null;
  const finished = mine !== null && (mine.state === 'IDLE' || mine.state === 'FAILED' || mine.state === 'NEEDS_SETUP');

  if (error !== null) {
    return (
      <View style={styles.gap}>
        <Text style={styles.error}>Could not start the upload: {error}</Text>
        <Button label="Try again" onPress={start} />
      </View>
    );
  }
  if (!finished) {
    return (
      <View style={styles.gap}>
        <ActivityIndicator />
        <Text>{mine?.state === 'RETRYING' ? `Retrying after ${mine.lastError?.code ?? 'an error'}…` : 'Uploading your messages…'}</Text>
        {counts !== null && counts.batches > 0 && (
          <Text>
            Batch {counts.batchesDone} of {counts.batches} · {counts.uploaded} messages sent
          </Text>
        )}
      </View>
    );
  }
  if (mine.state !== 'IDLE') {
    return (
      <View style={styles.gap}>
        <Text style={styles.error}>The upload stopped: {mine.lastError?.code ?? mine.state}</Text>
        <Button label="Try again" onPress={start} />
        <Button label="Go to Sync home" secondary onPress={onFinish} />
      </View>
    );
  }
  const stay = Object.values(counts?.dropped ?? {}).reduce((a, b) => a + (b ?? 0), 0);
  return (
    <View style={styles.gap}>
      <Text style={styles.h1}>Done</Text>
      <Count label="Uploaded" value={counts?.uploaded ?? 0} />
      <Count label="New on the server" value={counts?.accepted ?? 0} />
      <Count label="Already there" value={counts?.duplicate ?? 0} />
      <Count label="Rejected" value={counts?.rejected ?? 0} />
      <Count label="Stayed on the phone" value={stay} />
      <Text style={styles.dim}>From now on Hishaab syncs once a day by itself.</Text>
      <Button label="Go to Sync home" onPress={onFinish} />
    </View>
  );
}

// ---- Small pieces

function Count({ label, value }: { label: string; value: number }) {
  return (
    <View accessible accessibilityLabel={`${label}: ${value}`} style={styles.countRow}>
      <Text>{label}</Text>
      <Text style={styles.rowTitle}>{value}</Text>
    </View>
  );
}

function Button({ label, onPress, disabled = false, secondary = false }: { label: string; onPress: () => void; disabled?: boolean; secondary?: boolean }) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      style={[styles.button, secondary && styles.buttonSecondary, disabled && styles.buttonDisabled]}
    >
      <Text style={secondary ? styles.buttonTextSecondary : styles.buttonText}>{label}</Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  center: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  page: { padding: 20, gap: 14 },
  gap: { gap: 10 },
  stepNo: { fontSize: 13, opacity: 0.7 },
  h1: { fontSize: 18, fontWeight: '600' },
  dim: { opacity: 0.7 },
  warn: { color: '#9a6700', fontWeight: '600' },
  error: { color: '#cf222e' },
  input: { borderWidth: 1, borderColor: '#d0d7de', borderRadius: 6, padding: 10, fontSize: 16 },
  row: { borderWidth: 1, borderColor: '#d0d7de', borderRadius: 8, padding: 12, gap: 4 },
  rowOn: { borderColor: '#1f6feb', backgroundColor: '#ddf4ff' },
  rowTitle: { fontWeight: '600' },
  countRow: { flexDirection: 'row', justifyContent: 'space-between' },
  button: { backgroundColor: '#1f6feb', borderRadius: 8, padding: 14, alignItems: 'center' },
  buttonSecondary: { backgroundColor: 'transparent', borderWidth: 1, borderColor: '#1f6feb' },
  buttonDisabled: { opacity: 0.4 },
  buttonText: { color: 'white', fontWeight: '600' },
  buttonTextSecondary: { color: '#1f6feb', fontWeight: '600' },
});
