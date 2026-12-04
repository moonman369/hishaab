import type { CategoryNode, TransactionDetail } from '@hishaab/api';
import { formatInr, formatIst, paise } from '@hishaab/core';
import { radius, space } from '@hishaab/tokens';
import { type ReactNode, useState } from 'react';
import { Modal, Pressable, ScrollView, StyleSheet, TextInput, View } from 'react-native';
import { AmountLockup } from '../../ui/AmountLockup';
import { AppText } from '../../ui/AppText';
import { Card } from '../../ui/Card';
import { PillButton } from '../../ui/PillButton';
import { useTheme } from '../../ui/theme';
import { rowTitle } from '../../ui/TxnRow';
import type { EditResult, TxnPatch } from './edit';
import { CATEGORY_SOURCE_TAG, KIND_LABEL, STATUS_LABEL } from './filters';
import { kindTag, PaymentTypeSheet, paymentTypeOptions } from './paymentType';

const HISTORY_LABEL: Record<string, string> = {
  CATEGORY: 'Category changed',
  KIND: 'Payment type changed',
  NOTE: 'Note changed',
  HIDDEN: 'Hidden or shown',
  SPLIT: 'Split',
  MERGE: 'Merged',
  UNMERGE: 'Messages moved out',
};

function flatten(nodes: CategoryNode[], depth = 0): { id: string; name: string; depth: number }[] {
  return nodes.flatMap((n) => [...(n.id == null ? [] : [{ id: n.id, name: n.name ?? 'Unnamed', depth }]), ...flatten(n.children ?? [], depth + 1)]);
}

/**
 * Transaction detail (SPEC-M053): the proof (every message in full, R-M053-1), the history, links, parts, and the
 * edits that change one transaction (R-M053-2, R-M053-6). Each edit sends only its own field; the caller makes it
 * optimistic and rolls it back on error (R-M053-5, `editTransaction`).
 */
export function TransactionDetailView({
  detail,
  categories,
  onEdit,
  onOpenTransaction,
}: {
  detail: TransactionDetail;
  categories: CategoryNode[];
  onEdit: (patch: TxnPatch) => Promise<EditResult>;
  onOpenTransaction: (id: string) => void;
}) {
  const t = useTheme();
  const it = detail.transaction;
  const [note, setNote] = useState(detail.note ?? '');
  const [sheet, setSheet] = useState<'none' | 'category' | 'type'>('none');
  const [message, setMessage] = useState<string | null>(null);

  if (it === undefined) return <AppText tone="soft">This transaction has no data.</AppText>;

  const edit = async (patch: TxnPatch): Promise<EditResult> => {
    setMessage(null);
    const r = await onEdit(patch);
    if (!r.ok) setMessage(r.conflict ? 'This changed, here is the latest.' : `Not saved: ${r.code}`);
    return r;
  };

  const direction = it.direction === 'CR' ? 'CR' : 'DR';
  const typeLabel = paymentTypeOptions(direction).find((o) => o.kind === it.kind)?.label ?? (it.kind == null ? 'Unknown' : (KIND_LABEL[it.kind] ?? it.kind));
  const tag = it.categorySource == null || it.categorySource === 'NONE' ? null : (CATEGORY_SOURCE_TAG[it.categorySource] ?? it.categorySource);
  const hidden = it.status === 'HIDDEN';
  const parts = detail.parts ?? [];
  const linked = detail.linkedTxn;

  return (
    <ScrollView contentContainerStyle={styles.page}>
      <Card>
        <AppText variant="heading">{rowTitle(it)}</AppText>
        {it.direction != null && (
          <AmountLockup paise={paise(it.amountPaise)} direction={it.direction} size="large" neutral={['TRANSFER', 'CC_PAYMENT', 'REVERSAL'].includes(it.kind ?? '')} />
        )}
        <AppText tone="soft">{[it.txnTime == null ? null : formatIst(it.txnTime), it.account?.nickname, it.channel].filter((x) => x != null).join(' · ')}</AppText>
        {it.status !== 'CONFIRMED' && it.status != null && <AppText style={{ color: t.status.review }}>{STATUS_LABEL[it.status] ?? it.status}</AppText>}
        {kindTag(it) !== null && <AppText tone="soft">{kindTag(it)}</AppText>}
      </Card>

      {message !== null && <AppText style={{ color: message.startsWith('This changed') ? t.status.review : t.status.error }}>{message}</AppText>}

      <Card>
        <Field label="Payment type" value={typeLabel} action="Change payment type" onPress={() => setSheet('type')} />
        <Field label="Category" value={it.category?.name == null ? 'Uncategorised' : tag === null ? it.category.name : `${it.category.name} · ${tag}`} action="Change category" onPress={() => setSheet('category')} />
        <View style={styles.noteBox}>
          <AppText variant="caption" tone="muted">
            Note
          </AppText>
          <TextInput
            accessibilityLabel="Note"
            value={note}
            onChangeText={setNote}
            multiline
            placeholder="Add a note"
            placeholderTextColor={t.text.muted}
            style={[styles.input, { borderColor: t.text.muted, color: t.text.primary }]}
          />
          {note.trim() !== (detail.note ?? '').trim() && <PillButton label="Save note" onPress={() => void edit({ note: note.trim() === '' ? null : note.trim() })} />}
        </View>
        {hidden ? (
          <PillButton label="Show it again" kind="secondary" onPress={() => void edit({ hidden: false })} />
        ) : (
          <PillButton label="Hide this transaction" kind="secondary" onPress={() => void edit({ hidden: true })} />
        )}
        <AppText variant="caption" tone="muted">
          Hidden transactions are never counted in totals.
        </AppText>
      </Card>

      {(it.parentId != null || linked != null || parts.length > 0) && (
        <Card>
          {it.parentId != null && <PillButton label="Open the whole payment" kind="secondary" onPress={() => onOpenTransaction(it.parentId as string)} />}
          {linked != null && linked.id != null && (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={`Linked ${(KIND_LABEL[linked.kind ?? ''] ?? linked.kind ?? 'transaction').toLowerCase()}`}
              onPress={() => onOpenTransaction(linked.id as string)}
              style={[styles.linked, { backgroundColor: t.bg.control }]}
            >
              <AppText>{`Linked ${(KIND_LABEL[linked.kind ?? ''] ?? linked.kind ?? 'transaction').toLowerCase()}`}</AppText>
              <AppText tone="soft">{`${linked.direction === 'CR' ? '+' : '-'}${formatInr(paise(linked.amountPaise))}${linked.txnTime == null ? '' : ` · ${formatIst(linked.txnTime)}`}`}</AppText>
            </Pressable>
          )}
          {parts.length > 0 && (
            <View style={styles.gap}>
              <AppText variant="title">{`Split into ${parts.length} parts`}</AppText>
              {parts.map((p, i) => {
                const label = [formatInr(paise(p.amountPaise)), p.category?.name ?? 'Uncategorised', p.note].filter((x) => x != null && x !== '').join(', ');
                return (
                  <View key={p.id ?? `part-${i}`} accessible accessibilityLabel={`Part: ${label}`}>
                    <AppText>{label}</AppText>
                  </View>
                );
              })}
            </View>
          )}
        </Card>
      )}

      <Section title="Messages">
        {(detail.evidence ?? []).map((e, i) => (
          <View key={e.evidenceId ?? `ev-${i}`} style={[styles.message, { backgroundColor: t.bg.control }]}>
            <AppText variant="caption" tone="muted">
              {[e.sender, e.receivedAt == null ? null : formatIst(e.receivedAt), e.source, e.matchMethod === 'FIRST' ? null : e.matchMethod].filter((x) => x != null).join(' · ')}
            </AppText>
            <AppText selectable>{e.body ?? ''}</AppText>
          </View>
        ))}
        {(detail.evidence ?? []).length === 0 && <AppText tone="soft">No messages.</AppText>}
      </Section>

      {(detail.history ?? []).length > 0 && (
        <Section title="History">
          {(detail.history ?? []).map((h, i) => (
            <AppText key={`h-${i}`} tone="soft">
              {`${HISTORY_LABEL[h.action ?? ''] ?? h.action ?? 'Change'}${h.at == null ? '' : ` · ${formatIst(h.at)}`}${h.actor == null || h.actor === 'USER' ? '' : ` · ${h.actor}`}`}
            </AppText>
          ))}
        </Section>
      )}

      <Modal visible={sheet === 'type'} transparent animationType="slide" onRequestClose={() => setSheet('none')}>
        <View style={styles.backdrop}>
          <PaymentTypeSheet
            item={it}
            setKind={async (_id, kind) => {
              const r = await edit({ kind });
              if (!r.ok) throw Object.assign(new Error(r.code), { code: r.code });
            }}
            onDone={() => setSheet('none')}
            onCancel={() => setSheet('none')}
          />
        </View>
      </Modal>

      <Modal visible={sheet === 'category'} transparent animationType="slide" onRequestClose={() => setSheet('none')}>
        <View style={styles.backdrop}>
          <CategorySheet
            current={it.category?.id ?? null}
            hasMerchant={it.merchant?.id != null}
            categories={categories}
            onCancel={() => setSheet('none')}
            onSave={async (patch) => {
              setSheet('none');
              await edit(patch);
            }}
          />
        </View>
      </Modal>
    </ScrollView>
  );
}

/** R-M053-2: pick a category, then "Just this one" / "Always for this merchant" (+ "Also fix past ones"). */
function CategorySheet({
  current,
  hasMerchant,
  categories,
  onSave,
  onCancel,
}: {
  current: string | null;
  hasMerchant: boolean;
  categories: CategoryNode[];
  onSave: (patch: TxnPatch) => void;
  onCancel: () => void;
}) {
  const t = useTheme();
  const [picked, setPicked] = useState<string | null>(current);
  const [always, setAlways] = useState(false);
  const [past, setPast] = useState(false);
  const changed = picked !== current;

  const save = () => {
    const patch: TxnPatch = { categoryId: picked };
    if (picked !== null && always) {
      patch.categoryScope = 'ALWAYS';
      if (past) patch.applyPast = true;
    }
    onSave(patch);
  };

  return (
    <View style={[styles.sheet, { backgroundColor: t.bg.page }]}>
      <AppText variant="title">Category</AppText>
      <ScrollView style={styles.list}>
        {flatten(categories).map((c) => (
          <Choice key={c.id} role="radio" label={c.name} on={picked === c.id} indent={c.depth} onPress={() => setPicked(c.id)} />
        ))}
        {current !== null && <Choice role="radio" label="Uncategorised (remove my category)" on={picked === null} indent={0} onPress={() => setPicked(null)} />}
        {categories.length === 0 && <AppText tone="soft">No categories yet.</AppText>}
      </ScrollView>
      {picked !== null && (
        <View style={styles.gap}>
          <Choice role="radio" label="Just this one" on={!always} indent={0} onPress={() => setAlways(false)} />
          {hasMerchant && <Choice role="radio" label="Always for this merchant" on={always} indent={0} onPress={() => setAlways(true)} />}
          {always && <Choice role="checkbox" label="Also fix past ones" on={past} indent={1} onPress={() => setPast((v) => !v)} />}
        </View>
      )}
      <View style={styles.buttons}>
        <PillButton label="Cancel" kind="secondary" onPress={onCancel} />
        <PillButton label="Save category" disabled={!changed} onPress={save} />
      </View>
    </View>
  );
}

function Choice({ role, label, on, indent, onPress }: { role: 'radio' | 'checkbox'; label: string; on: boolean; indent: number; onPress: () => void }) {
  const t = useTheme();
  return (
    <Pressable
      accessibilityRole={role}
      accessibilityLabel={label}
      accessibilityState={{ checked: on }}
      onPress={onPress}
      style={[styles.choice, { marginLeft: indent * space.l, backgroundColor: on ? t.inverse : 'transparent' }]}
    >
      <AppText style={{ color: on ? t.onInverse : t.text.primary }}>{`${role === 'checkbox' ? (on ? '☑ ' : '☐ ') : ''}${label}`}</AppText>
    </Pressable>
  );
}

function Field({ label, value, action, onPress }: { label: string; value: string; action: string; onPress: () => void }) {
  const t = useTheme();
  return (
    <View style={styles.field}>
      <View style={styles.fieldText}>
        <AppText variant="caption" tone="muted">
          {label}
        </AppText>
        <AppText>{value}</AppText>
      </View>
      <Pressable accessibilityRole="button" accessibilityLabel={action} onPress={onPress} hitSlop={8}>
        <AppText style={{ color: t.accent.gold }}>Change</AppText>
      </Pressable>
    </View>
  );
}

function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <View style={styles.gap}>
      <AppText variant="title">{title}</AppText>
      {children}
    </View>
  );
}

const styles = StyleSheet.create({
  page: { padding: space.l, gap: space.l },
  gap: { gap: space.s },
  field: { flexDirection: 'row', alignItems: 'center', gap: space.m },
  fieldText: { flex: 1, gap: 2 },
  noteBox: { gap: space.xs },
  input: { borderWidth: 1, borderRadius: radius.control, padding: space.m, minHeight: 44 },
  linked: { borderRadius: radius.control, padding: space.m, gap: 2 },
  message: { borderRadius: radius.control, padding: space.m, gap: space.xs },
  backdrop: { flex: 1, justifyContent: 'flex-end', backgroundColor: 'rgba(0,0,0,0.5)' },
  sheet: { padding: space.xl, gap: space.m, borderTopLeftRadius: radius.card, borderTopRightRadius: radius.card, maxHeight: '85%' },
  list: { maxHeight: 320 },
  choice: { borderRadius: radius.pill, paddingVertical: space.s, paddingHorizontal: space.m },
  buttons: { flexDirection: 'row', justifyContent: 'flex-end', gap: space.s },
});
