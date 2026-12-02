import { formatAgo } from '@hishaab/core';
import { radius, space } from '@hishaab/tokens';
import { Pressable, StyleSheet } from 'react-native';
import type { Permissions, SyncStatus } from '../../modules/hishaab-sync';
import { syncBanner } from '../features/sync/banner';
import { StatusDot, type Tone } from './StatusDot';
import { useTheme } from './theme';

/** What the bar says: healthy freshness, or the most urgent sync problem (same rules as the Sync home banner). */
export function syncStatusLine(status: SyncStatus | null, perms: Permissions | null, nowMs: number): { tone: Tone; label: string } {
  if (status === null) return { tone: 'neutral', label: 'Sync status unknown' };
  if (status.state === 'RUNNING') return { tone: 'warn', label: 'Syncing now…' };
  const banner = syncBanner(status, perms, nowMs);
  if (banner !== null) return { tone: 'error', label: `${banner.title} · ${banner.code}` };
  return { tone: 'ok', label: `Synced ${formatAgo(status.lastSuccessAtMs, nowMs)}` };
}

/** HLD §6.6 "always show freshness": a tappable line that leads to Sync home. */
export function SyncStatusBar({ status, perms, nowMs, onPress }: { status: SyncStatus | null; perms: Permissions | null; nowMs: number; onPress: () => void }) {
  const t = useTheme();
  const line = syncStatusLine(status, perms, nowMs);
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={`Sync status: ${line.label}`}
      onPress={onPress}
      style={[styles.bar, { backgroundColor: t.bg.panel }]}
    >
      <StatusDot tone={line.tone} label={line.label} />
    </Pressable>
  );
}

const styles = StyleSheet.create({
  bar: { borderRadius: radius.pill, paddingVertical: space.s, paddingHorizontal: space.l, alignSelf: 'flex-start' },
});
