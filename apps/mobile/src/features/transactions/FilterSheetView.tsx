import type { CategoryNode, MerchantView } from '@hishaab/api';
import { parseInrInput, type TxnFilter } from '@hishaab/core';
import { radius, space } from '@hishaab/tokens';
import { type ReactNode, useRef, useState } from 'react';
import { Pressable, ScrollView, StyleSheet, TextInput, View } from 'react-native';
import { AppText } from '../../ui/AppText';
import { PillButton } from '../../ui/PillButton';
import { useTheme } from '../../ui/theme';
import { CATEGORY_SOURCE_TAG, CHANNELS, DIRECTION_LABEL, KIND_LABEL, SOURCE_LABEL, STATUS_LABEL } from './filters';

export interface FilterOptions {
  categories: CategoryNode[];
  accounts: { id?: string; nickname?: string }[];
}

const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** Paise as an editable rupee string, with integer maths only (H-1). */
function rupees(p: number | undefined): string {
  if (p === undefined) return '';
  return `${Math.trunc(p / 100)}.${String(Math.abs(p % 100)).padStart(2, '0')}`;
}

function flatten(nodes: CategoryNode[], depth = 0): { id: string; name: string; depth: number }[] {
  return nodes.flatMap((n) => [
    ...(n.id == null ? [] : [{ id: n.id, name: n.name ?? 'Unnamed', depth }]),
    ...flatten(n.children ?? [], depth + 1),
  ]);
}

/**
 * Every backend filter (R-M052-3, BACKEND-FOR-ANDROID §5.2), edited as a draft and applied at once. Hidden
 * transactions are only included when Status asks for them (R-M052-4). The sort is kept as it is.
 */
export function FilterSheetView({
  initial,
  options,
  searchMerchants,
  onApply,
  onCancel,
  onNamesLearned,
}: {
  initial: TxnFilter;
  options: FilterOptions;
  searchMerchants: (q: string) => Promise<MerchantView[]>;
  onApply: (f: TxnFilter) => void;
  onCancel: () => void;
  /** Names of merchants picked here, for the chips. */
  onNamesLearned?: (names: Record<string, string>) => void;
}) {
  const t = useTheme();
  const [f, setF] = useState<TxnFilter>(initial);
  const [min, setMin] = useState(rupees(initial.minPaise));
  const [max, setMax] = useState(rupees(initial.maxPaise));
  const [merchantQuery, setMerchantQuery] = useState('');
  const [found, setFound] = useState<MerchantView[]>([]);
  const [merchantNames, setMerchantNames] = useState<Record<string, string>>({});
  const searchSeq = useRef(0);

  const toggle = (key: 'kind' | 'accountId' | 'categoryId' | 'merchantId' | 'channel' | 'categorySource' | 'status', value: string) =>
    setF((prev) => {
      const current = prev[key] ?? [];
      const next = current.includes(value) ? current.filter((v) => v !== value) : [...current, value];
      const out = { ...prev };
      if (next.length > 0) out[key] = next;
      else delete out[key];
      return out;
    });
  const single = (key: 'direction' | 'source', value: string) =>
    setF((prev) => {
      const out = { ...prev };
      if (prev[key] === value) delete out[key];
      else out[key] = value;
      return out;
    });
  const text = (key: 'from' | 'to' | 'q', value: string) =>
    setF((prev) => {
      const out = { ...prev };
      if (value.trim() === '') delete out[key];
      else out[key] = value.trim();
      return out;
    });

  const minParsed = min.trim() === '' ? null : parseInrInput(min);
  const maxParsed = max.trim() === '' ? null : parseInrInput(max);
  const amountError = (minParsed !== null && !minParsed.ok) || (maxParsed !== null && !maxParsed.ok);
  const dateError = (f.from !== undefined && !DATE.test(f.from)) || (f.to !== undefined && !DATE.test(f.to));

  const search = async (q: string) => {
    setMerchantQuery(q);
    const seq = ++searchSeq.current;
    if (q.trim().length < 2) {
      setFound([]);
      return;
    }
    try {
      const result = await searchMerchants(q.trim());
      if (seq === searchSeq.current) setFound(result);
    } catch {
      if (seq === searchSeq.current) setFound([]);
    }
  };

  const apply = () => {
    const out: TxnFilter = { ...f };
    delete out.minPaise;
    delete out.maxPaise;
    if (minParsed?.ok) out.minPaise = minParsed.paise;
    if (maxParsed?.ok) out.maxPaise = maxParsed.paise;
    if (Object.keys(merchantNames).length > 0) onNamesLearned?.(merchantNames);
    onApply(out);
  };

  const clearAll = () => {
    setF(initial.sort === undefined ? {} : { sort: initial.sort });
    setMin('');
    setMax('');
  };

  const inputStyle = [styles.input, { borderColor: t.text.muted, color: t.text.primary }];
  const pickedMerchants = (f.merchantId ?? []).map((id) => ({ id, name: merchantNames[id] ?? 'Selected merchant' }));
  const merchantRows = [...pickedMerchants, ...found.filter((m) => m.id != null && !(f.merchantId ?? []).includes(m.id)).map((m) => ({ id: m.id as string, name: m.name ?? 'Unnamed' }))];

  return (
    <View style={[styles.sheet, { backgroundColor: t.bg.page }]}>
      <ScrollView contentContainerStyle={styles.body} keyboardShouldPersistTaps="handled">
        <Section title="Dates">
          <TextInput accessibilityLabel="From date" placeholder="From (yyyy-mm-dd)" placeholderTextColor={t.text.muted} value={f.from ?? ''} onChangeText={(v) => text('from', v)} style={inputStyle} />
          <TextInput accessibilityLabel="To date" placeholder="To (yyyy-mm-dd)" placeholderTextColor={t.text.muted} value={f.to ?? ''} onChangeText={(v) => text('to', v)} style={inputStyle} />
          {dateError && <AppText style={{ color: t.status.error }}>Dates look like 2026-11-30.</AppText>}
        </Section>
        <Section title="Direction">
          <Wrap>
            {Object.entries(DIRECTION_LABEL).map(([v, label]) => (
              <Check key={v} label={label} on={f.direction === v} onPress={() => single('direction', v)} />
            ))}
          </Wrap>
        </Section>
        <Section title="Kind">
          <Wrap>
            {Object.entries(KIND_LABEL).map(([v, label]) => (
              <Check key={v} label={label} on={(f.kind ?? []).includes(v)} onPress={() => toggle('kind', v)} />
            ))}
          </Wrap>
        </Section>
        <Section title="Account">
          <Wrap>
            {options.accounts.filter((a) => a.id != null).map((a) => (
              <Check key={a.id} label={a.nickname ?? 'Account'} on={(f.accountId ?? []).includes(a.id as string)} onPress={() => toggle('accountId', a.id as string)} />
            ))}
          </Wrap>
        </Section>
        <Section title="Category">
          <Wrap>
            {flatten(options.categories).map((c) => (
              <Check key={c.id} label={c.name} on={(f.categoryId ?? []).includes(c.id)} onPress={() => toggle('categoryId', c.id)} />
            ))}
          </Wrap>
          {options.categories.length === 0 && <AppText tone="muted">No categories yet.</AppText>}
        </Section>
        <Section title="Merchant">
          <TextInput accessibilityLabel="Search merchants" placeholder="Type 2 letters or more" placeholderTextColor={t.text.muted} value={merchantQuery} onChangeText={(v) => void search(v)} style={inputStyle} />
          <Wrap>
            {merchantRows.map((m) => (
              <Check
                key={m.id}
                label={m.name}
                on={(f.merchantId ?? []).includes(m.id)}
                onPress={() => {
                  setMerchantNames((prev) => ({ ...prev, [m.id]: m.name }));
                  toggle('merchantId', m.id);
                }}
              />
            ))}
          </Wrap>
        </Section>
        <Section title="Amount">
          <TextInput accessibilityLabel="Minimum amount" placeholder="Min ₹" placeholderTextColor={t.text.muted} keyboardType="decimal-pad" value={min} onChangeText={setMin} style={inputStyle} />
          <TextInput accessibilityLabel="Maximum amount" placeholder="Max ₹" placeholderTextColor={t.text.muted} keyboardType="decimal-pad" value={max} onChangeText={setMax} style={inputStyle} />
          {amountError && <AppText style={{ color: t.status.error }}>Amounts look like 1,250 or 1,250.50.</AppText>}
        </Section>
        <Section title="Channel">
          <Wrap>
            {CHANNELS.map((c) => (
              <Check key={c} label={c} on={(f.channel ?? []).includes(c)} onPress={() => toggle('channel', c)} />
            ))}
          </Wrap>
        </Section>
        <Section title="Source">
          <Wrap>
            {Object.entries(SOURCE_LABEL).map(([v, label]) => (
              <Check key={v} label={label} on={f.source === v} onPress={() => single('source', v)} />
            ))}
          </Wrap>
        </Section>
        <Section title="Category source">
          <Wrap>
            {Object.entries(CATEGORY_SOURCE_TAG).map(([v, label]) => (
              <Check key={v} label={label} on={(f.categorySource ?? []).includes(v)} onPress={() => toggle('categorySource', v)} />
            ))}
          </Wrap>
        </Section>
        <Section title="Status">
          <Wrap>
            {Object.entries(STATUS_LABEL).map(([v, label]) => (
              <Check key={v} label={label} on={(f.status ?? []).includes(v)} onPress={() => toggle('status', v)} />
            ))}
          </Wrap>
          <AppText variant="caption" tone="muted">
            None ticked: confirmed and pending, without hidden ones.
          </AppText>
        </Section>
        <Section title="Search">
          <TextInput accessibilityLabel="Search text" placeholder="Merchant, note or reference" placeholderTextColor={t.text.muted} value={f.q ?? ''} onChangeText={(v) => text('q', v)} style={inputStyle} />
        </Section>
      </ScrollView>
      <View style={[styles.footer, { borderTopColor: t.border }]}>
        <PillButton label="Clear all" kind="secondary" onPress={clearAll} />
        <PillButton label="Cancel" kind="secondary" onPress={onCancel} />
        <PillButton label="Apply" disabled={amountError || dateError} onPress={apply} />
      </View>
    </View>
  );
}

function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <View style={styles.section}>
      <AppText variant="title">{title}</AppText>
      {children}
    </View>
  );
}

function Wrap({ children }: { children: ReactNode }) {
  return <View style={styles.wrap}>{children}</View>;
}

function Check({ label, on, onPress }: { label: string; on: boolean; onPress: () => void }) {
  const t = useTheme();
  return (
    <Pressable
      accessibilityRole="checkbox"
      accessibilityLabel={label}
      accessibilityState={{ checked: on }}
      onPress={onPress}
      style={[styles.check, { backgroundColor: on ? t.inverse : t.bg.control }]}
    >
      <AppText style={{ color: on ? t.onInverse : t.text.primary }}>{label}</AppText>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  sheet: { flex: 1 },
  body: { padding: space.l, gap: space.xl },
  section: { gap: space.s },
  wrap: { flexDirection: 'row', flexWrap: 'wrap', gap: space.s },
  check: { borderRadius: radius.pill, paddingVertical: space.s, paddingHorizontal: space.m },
  input: { borderWidth: 1, borderRadius: radius.control, padding: space.m },
  footer: { flexDirection: 'row', justifyContent: 'flex-end', gap: space.s, padding: space.l, borderTopWidth: StyleSheet.hairlineWidth },
});
