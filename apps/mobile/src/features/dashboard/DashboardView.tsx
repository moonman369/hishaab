import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import type { Summary, SummaryGroup } from '@hishaab/api';
import { formatAgo, formatInr, istMonthRange, istToday, paise } from '@hishaab/core';
import { font, radius, size, space } from '@hishaab/tokens';
import { Pressable, StyleSheet, View } from 'react-native';
import { AppText } from '../../ui/AppText';
import { Card } from '../../ui/Card';
import { useTheme } from '../../ui/theme';

const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];

/** R-M051-6: `from`/`to` for the IST calendar month `offset` months from today. */
export function monthParams(offset: number, nowMs: number): { from: string; to: string } {
  return istMonthRange(istToday(nowMs), offset);
}

export function monthLabel(from: string): string {
  const [y, m] = from.split('-');
  return `${MONTHS[Number(m) - 1] ?? m} ${y}`;
}

const MODE_LABEL: Record<string, string> = { SMS_ONLY: 'SMS only', SMS_AND_EMAIL: 'SMS + email' };

/**
 * R-M051-2: "Phone synced 6 h ago · Server scan 5 h ago · 3 need review · SMS only". Optional fields in the generated
 * types arrive as JSON `null` at runtime (the backend writes every field), so both null and undefined mean "none".
 */
export function freshnessLine(s: Summary, nowMs: number): string {
  const ago = (label: string, t: string | null | undefined) => (t == null ? `${label}: never` : `${label} ${formatAgo(t, nowMs)}`);
  const review = s.openReviewCount > 0 ? `${s.openReviewCount} need review` : 'Nothing to review';
  const mode = s.sourceMode == null ? 'mode unknown' : (MODE_LABEL[s.sourceMode] ?? s.sourceMode);
  return [ago('Phone synced', s.lastSyncAt), ago('Server scan', s.lastScanAt), review, mode].join(' · ');
}

export interface DashboardViewProps {
  /** `GET /summary` for the month, grouped by category. */
  summary: Summary;
  /** The same month grouped by merchant (top merchants). */
  merchants: Summary | null;
  nowMs: number;
  month: string;
  canGoForward: boolean;
  onPrevMonth: () => void;
  onNextMonth: () => void;
  onOpenCategory: (key: string) => void;
  onOpenMerchant: (key: string) => void;
  onOpenReview: () => void;
}

/**
 * This month at a glance (SPEC-M051). Every number is a summary field as the server sent it (R-M051-1, H-4): the
 * app formats, it never adds up. Bars only show each group's share of the largest group.
 */
export function DashboardView(p: DashboardViewProps) {
  const t = useTheme();
  const s = p.summary;
  const categories = s.groups ?? [];
  const topMerchants = (p.merchants?.groups ?? []).slice(0, 5);
  const inr = (v: number) => formatInr(paise(v));

  return (
    <View style={styles.page}>
      <AppText variant="caption" tone="muted">
        {freshnessLine(s, p.nowMs)}
      </AppText>

      <View style={styles.monthRow}>
        <IconButton label="Previous month" icon="chevron-left" onPress={p.onPrevMonth} />
        <AppText variant="title">{p.month}</AppText>
        <IconButton label="Next month" icon="chevron-right" onPress={p.onNextMonth} disabled={!p.canGoForward} />
      </View>

      <Card>
        <Metric label="Spent" value={inr(s.spentPaise)} big />
        {s.pendingCount > 0 && (
          <AppText style={{ color: t.status.review }}>{`${inr(s.pendingPaise)} pending review (${s.pendingCount})`}</AppText>
        )}
        <View style={styles.metrics}>
          <Metric label="Inflow" value={inr(s.inflowPaise)} />
          <Metric label="Received" value={inr(s.receivedPaise)} />
          <Metric label="Refunds" value={inr(s.refundsPaise)} />
          <Metric label="Invested" value={inr(s.investedPaise)} />
        </View>
      </Card>

      {s.openReviewCount > 0 && (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel={`${s.openReviewCount} need review`}
          onPress={p.onOpenReview}
          style={[styles.reviewPill, { backgroundColor: t.bg.control }]}
        >
          <MaterialIcons name="rate-review" size={18} color={t.status.review} />
          <AppText>{`${s.openReviewCount} need review`}</AppText>
        </Pressable>
      )}

      <Card>
        <AppText variant="title">By category</AppText>
        {categories.length === 0 ? (
          <AppText tone="soft">No spending this month.</AppText>
        ) : (
          <Bars groups={categories} onOpen={p.onOpenCategory} />
        )}
      </Card>

      {topMerchants.length > 0 && (
        <Card>
          <AppText variant="title">Top merchants</AppText>
          <Bars groups={topMerchants} onOpen={p.onOpenMerchant} />
        </Card>
      )}
    </View>
  );
}

function Metric({ label, value, big = false }: { label: string; value: string; big?: boolean }) {
  return (
    <View accessible accessibilityLabel={`${label}: ${value}`} style={styles.metric}>
      <AppText variant="caption" tone="muted">
        {label}
      </AppText>
      <AppText style={big ? styles.bigAmount : styles.amount}>{value}</AppText>
    </View>
  );
}

/** Horizontal bars built from Views (no chart library, decision 2026-12-02). Width = share of the largest group. */
function Bars({ groups, onOpen }: { groups: SummaryGroup[]; onOpen: (key: string) => void }) {
  const t = useTheme();
  const largest = Math.max(1, ...groups.map((g) => Math.abs(g.spentPaise)));
  return (
    <View style={styles.bars}>
      {groups.map((g, i) => {
        const label = g.label ?? 'Uncategorised';
        const amount = formatInr(paise(g.spentPaise));
        const key = g.key ?? undefined; // null for "no category": not tappable
        return (
          <Pressable
            key={key ?? `none-${i}`}
            accessibilityRole="button"
            accessibilityLabel={`${label}: ${amount}, ${g.count} transactions`}
            disabled={key === undefined}
            onPress={() => key !== undefined && onOpen(key)}
            style={styles.barRow}
          >
            <View style={styles.barText}>
              <AppText style={styles.barLabel} numberOfLines={1}>
                {label}
              </AppText>
              <AppText>{amount}</AppText>
            </View>
            <View style={[styles.track, { backgroundColor: t.bg.control }]}>
              <View style={[styles.fill, { backgroundColor: t.accent.gold, width: `${(Math.abs(g.spentPaise) / largest) * 100}%` }]} />
            </View>
          </Pressable>
        );
      })}
    </View>
  );
}

function IconButton({ label, icon, onPress, disabled = false }: { label: string; icon: 'chevron-left' | 'chevron-right'; onPress: () => void; disabled?: boolean }) {
  const t = useTheme();
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      hitSlop={12}
      style={{ opacity: disabled ? 0.3 : 1 }}
    >
      <MaterialIcons name={icon} size={28} color={t.text.primary} />
    </Pressable>
  );
}

const styles = StyleSheet.create({
  page: { padding: space.l, gap: space.l },
  monthRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  metrics: { flexDirection: 'row', flexWrap: 'wrap', gap: space.l, marginTop: space.s },
  metric: { gap: 2 },
  // HLD §6.2: big bold italic amounts.
  bigAmount: { fontFamily: font.boldItalic, fontSize: size.amount },
  amount: { fontFamily: font.semibold, fontSize: size.title },
  reviewPill: { flexDirection: 'row', alignItems: 'center', gap: space.s, alignSelf: 'flex-start', borderRadius: radius.pill, paddingVertical: space.s, paddingHorizontal: space.l },
  bars: { gap: space.m },
  barRow: { gap: space.xs },
  barText: { flexDirection: 'row', justifyContent: 'space-between', gap: space.m },
  barLabel: { flex: 1 },
  track: { height: 8, borderRadius: 4, overflow: 'hidden' },
  fill: { height: 8, borderRadius: 4 },
});
