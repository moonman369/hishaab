import { formatIst } from '@hishaab/core';
import { useState } from 'react';
import type { Theme } from '@hishaab/tokens';
import { FlatList, Pressable, StyleSheet, View } from 'react-native';
import type { DroppedItem } from '../../../modules/hishaab-sync';
import { errorCode } from '../../auth/signInErrors';
import { Text, useStyles } from '../../ui/Text';
import { DROP_REASON_LABEL, UPLOAD_ANYWAY_BLOCKER_TEXT } from './banner';

export interface DroppedListViewProps {
  items: DroppedItem[];
  /** Resolves true when you confirm. The app passes an Alert-based dialog. */
  confirm: (title: string, message: string) => Promise<boolean>;
  onUploadAnyway: (id: string) => Promise<{ duplicate: boolean }>;
}

export const UPLOAD_ANYWAY_WARNING =
  'This message will be sent to the Hishaab server and stored forever. It cannot be deleted later. ' +
  'Only do this for a message the filter dropped by mistake.';

type RowState = { kind: 'idle' } | { kind: 'busy' } | { kind: 'done'; text: string } | { kind: 'error'; text: string };

function Row({ item, confirm, onUploadAnyway }: { item: DroppedItem } & Omit<DroppedListViewProps, 'items'>) {
  const [state, setState] = useState<RowState>({ kind: 'idle' });
  const styles = useStyles(makeStyles);

  async function upload() {
    const ok = await confirm('Upload this message?', UPLOAD_ANYWAY_WARNING);
    if (!ok) return;
    setState({ kind: 'busy' });
    try {
      const r = await onUploadAnyway(item.id);
      setState({ kind: 'done', text: r.duplicate ? 'The server already had it.' : 'Uploaded.' });
    } catch (e) {
      setState({ kind: 'error', text: `Not uploaded (${errorCode(e)}).` });
    }
  }

  return (
    <View style={styles.row}>
      <View style={styles.head}>
        <Text style={styles.sender}>{item.sender}</Text>
        <Text style={styles.reason}>{DROP_REASON_LABEL[item.reason]}</Text>
      </View>
      <Text style={styles.date}>{formatIst(item.receivedAtMs)}</Text>
      <Text style={styles.sample}>{item.sample}</Text>
      {state.kind === 'done' && <Text style={styles.ok}>{state.text}</Text>}
      {state.kind === 'error' && <Text style={styles.error}>{state.text}</Text>}
      {state.kind !== 'done' &&
        (item.uploadAnywayBlocker === null ? (
          <Pressable accessibilityRole="button" accessibilityLabel="Upload this one anyway" disabled={state.kind === 'busy'} onPress={upload} style={styles.link}>
            <Text style={styles.linkText}>{state.kind === 'busy' ? 'Uploading…' : 'Upload this one anyway'}</Text>
          </Pressable>
        ) : (
          <Text style={styles.muted}>{UPLOAD_ANYWAY_BLOCKER_TEXT[item.uploadAnywayBlocker] ?? item.uploadAnywayBlocker}</Text>
        ))}
    </View>
  );
}

/** Messages kept on the phone (R-M021-7): built locally, never sent; one-off upload on your confirmation (Q-M6). */
export function DroppedListView({ items, confirm, onUploadAnyway }: DroppedListViewProps) {
  const styles = useStyles(makeStyles);
  if (items.length === 0) return <Text style={[styles.muted, styles.empty]}>Nothing was kept on the phone in this period.</Text>;
  return (
    <FlatList
      data={items}
      keyExtractor={(i) => i.id}
      contentContainerStyle={styles.list}
      renderItem={({ item }) => <Row item={item} confirm={confirm} onUploadAnyway={onUploadAnyway} />}
    />
  );
}

const makeStyles = (t: Theme) => StyleSheet.create({
  list: { padding: 16, gap: 12 },
  empty: { padding: 20 },
  row: { padding: 12, borderRadius: 16, backgroundColor: t.bg.panel, gap: 4 },
  head: { flexDirection: 'row', justifyContent: 'space-between' },
  sender: { fontWeight: '700' },
  reason: { fontWeight: '600', color: t.text.soft },
  date: { fontSize: 12, color: t.text.muted },
  sample: { fontFamily: 'monospace', fontSize: 13, color: t.text.soft },
  link: { paddingTop: 6 },
  linkText: { color: t.accent.gold, fontWeight: '600' },
  ok: { color: t.status.ok },
  error: { color: t.status.error },
  muted: { color: t.text.muted },
});
