import { formatAgo, formatIst } from '@hishaab/core';
import type { Theme } from '@hishaab/tokens';
import { Pressable, ScrollView, StyleSheet, View } from 'react-native';
import type { DropReason, Permissions, SyncStatus } from '../../../modules/hishaab-sync';
import { Text, useStyles } from '../../ui/Text';
import { type BannerAction, DROP_REASON_LABEL, PHASE_LABEL, syncBanner } from './banner';

export interface SyncHomeViewProps {
  status: SyncStatus | null;
  perms: Permissions | null;
  nowMs: number;
  /** A bridge error code, shown instead of hiding behind an empty screen (H-13, R-M023-4). */
  error?: string | null;
  onSyncNow: () => void;
  onOpenSetup: () => void;
  onGrantPermission: () => void;
  onSeeDropped: () => void;
  onSeeRejected: () => void;
  /** Signs you out of the app; sync keeps running (R-M010-4). */
  onSignOut?: () => void;
}

function Count({ label, value }: { label: string; value: number }) {
  const styles = useStyles(makeStyles);
  return (
    <View accessible accessibilityLabel={`${label}: ${value}`} style={styles.count}>
      <Text style={styles.countValue}>{value}</Text>
      <Text style={styles.countLabel}>{label}</Text>
    </View>
  );
}

function Button({ label, onPress, disabled = false, kind = 'primary' }: { label: string; onPress: () => void; disabled?: boolean; kind?: 'primary' | 'secondary' | 'danger' }) {
  const styles = useStyles(makeStyles);
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      style={[styles.button, kind === 'secondary' && styles.secondary, kind === 'danger' && styles.dangerButton, disabled && styles.disabled]}
    >
      <Text style={[styles.buttonText, kind === 'secondary' && styles.buttonTextSecondary]}>{label}</Text>
    </Pressable>
  );
}

/** Sync home (SPEC-M023): is sync healthy, and what to do when it is not. */
export function SyncHomeView(p: SyncHomeViewProps) {
  const { status, perms, nowMs } = p;
  const styles = useStyles(makeStyles);
  const actions: Record<BannerAction, () => void> = { OPEN_SETUP: p.onOpenSetup, GRANT_PERMISSION: p.onGrantPermission, SYNC_NOW: p.onSyncNow };

  if (status === null) {
    return (
      <View style={styles.container}>
        {p.error ? (
          <View testID="sync-banner" style={styles.banner}>
            <Text style={styles.bannerTitle}>Can't read the sync status</Text>
            <Text style={styles.bannerText}>Error {p.error}.</Text>
          </View>
        ) : (
          <Text>Loading…</Text>
        )}
      </View>
    );
  }

  const banner = syncBanner(status, perms, nowMs);
  const run = status.lastRun;
  const running = status.state === 'RUNNING';
  const dropped = Object.entries(run?.dropped ?? {}) as [DropReason, number][];

  return (
    <ScrollView contentContainerStyle={styles.container}>
      {banner !== null && (
        <View testID="sync-banner" accessibilityRole="alert" style={styles.banner}>
          <Text style={styles.bannerTitle}>{banner.title}</Text>
          <Text style={styles.bannerText}>
            {banner.detail} ({banner.code})
          </Text>
          <Button label={banner.actionLabel} onPress={actions[banner.action]} kind="danger" />
        </View>
      )}

      {p.error ? <Text accessibilityRole="alert" style={styles.actionError}>Last action failed: {p.error}</Text> : null}

      <View style={styles.row}>
        <Text style={[styles.chip, status.state === 'FAILED' || status.state === 'NEEDS_SETUP' ? styles.chipBad : running ? styles.chipBusy : styles.chipOk]}>
          {PHASE_LABEL[status.state]}
        </Text>
        {status.lastError !== null && banner === null && <Text style={styles.muted}>last code {status.lastError.code}</Text>}
      </View>

      <View style={styles.times}>
        <Text style={styles.label}>Last successful sync</Text>
        <Text style={styles.value}>
          {status.lastSuccessAtMs === null ? 'never' : `${formatAgo(status.lastSuccessAtMs, nowMs)} · ${formatIst(status.lastSuccessAtMs)}`}
        </Text>
        <Text style={styles.label}>Next run</Text>
        <Text style={styles.value}>{status.nextRunAtMs === null ? 'not scheduled' : formatIst(status.nextRunAtMs)}</Text>
      </View>

      <Text style={styles.section}>Last run</Text>
      {run === null ? (
        <Text style={styles.muted}>No run yet.</Text>
      ) : (
        <>
          <View style={styles.counts}>
            <Count label="Read" value={run.read} />
            <Count label="Uploaded" value={run.uploaded} />
            <Count label="Accepted" value={run.accepted} />
            <Count label="Duplicate" value={run.duplicate} />
            <Count label="Rejected" value={run.rejected} />
          </View>
          <Text style={styles.section}>Kept on the phone</Text>
          {dropped.length === 0 ? (
            <Text style={styles.muted}>Nothing dropped.</Text>
          ) : (
            <View style={styles.counts}>
              {dropped.map(([reason, n]) => (
                <Count key={reason} label={`Dropped, ${DROP_REASON_LABEL[reason]}`} value={n} />
              ))}
            </View>
          )}
        </>
      )}

      <Button label="Sync now" onPress={p.onSyncNow} disabled={running} />
      <Button label="See dropped" onPress={p.onSeeDropped} kind="secondary" />
      <Button label="See rejected" onPress={p.onSeeRejected} kind="secondary" />
      {p.onSignOut !== undefined && <Button label="Sign out" onPress={p.onSignOut} kind="secondary" />}
    </ScrollView>
  );
}

const makeStyles = (t: Theme) => StyleSheet.create({
  container: { padding: 20, gap: 12 },
  banner: { backgroundColor: t.bg.panel, borderColor: t.status.error, borderWidth: 1, borderRadius: 12, padding: 14, gap: 8 },
  bannerTitle: { color: t.status.error, fontWeight: '700', fontSize: 16 },
  bannerText: { color: t.status.error },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  chip: { paddingHorizontal: 12, paddingVertical: 4, borderRadius: 12, overflow: 'hidden', fontWeight: '600' },
  chipOk: { backgroundColor: t.bg.control, color: t.status.ok },
  chipBusy: { backgroundColor: t.bg.control, color: t.accent.gold },
  chipBad: { backgroundColor: t.bg.control, color: t.status.error },
  times: { gap: 2 },
  label: { fontSize: 13, color: t.text.muted, marginTop: 6 },
  value: { fontSize: 16, fontWeight: '600' },
  section: { fontSize: 15, fontWeight: '700', marginTop: 8 },
  counts: { flexDirection: 'row', flexWrap: 'wrap', gap: 12 },
  count: { minWidth: 80, padding: 8, borderRadius: 12, backgroundColor: t.bg.panel },
  countValue: { fontSize: 20, fontWeight: '700' },
  countLabel: { fontSize: 12, color: t.text.muted },
  muted: { color: t.text.muted },
  actionError: { color: t.status.error, fontWeight: '600' },
  button: { paddingVertical: 12, borderRadius: 24, alignItems: 'center', backgroundColor: t.inverse },
  secondary: { backgroundColor: t.bg.control },
  dangerButton: { backgroundColor: t.status.error },
  disabled: { opacity: 0.4 },
  buttonText: { color: t.onInverse, fontWeight: '600' },
  buttonTextSecondary: { color: t.text.primary },
});
