import { space } from '@hishaab/tokens';
import type { ReactNode } from 'react';
import { ActivityIndicator, StyleSheet, View } from 'react-native';
import { errorCode } from '../auth/signInErrors';
import { AppText } from './AppText';
import { PillButton } from './PillButton';
import { useTheme } from './theme';

/** The parts of a TanStack Query result this needs (so tests can pass a plain object). */
export interface QueryLike<T> {
  isPending: boolean;
  isError: boolean;
  error: unknown;
  data: T | undefined;
  refetch: () => Promise<unknown>;
}

/**
 * Loading, error, empty and data states for one query (R-M050-2). An error is always shown as an error, with its
 * code and a Retry button, never as "no data".
 */
export function QueryState<T>({
  query,
  children,
  empty,
  isEmpty,
}: {
  query: QueryLike<T>;
  children: (data: T) => ReactNode;
  empty?: ReactNode;
  isEmpty?: (data: T) => boolean;
}) {
  const t = useTheme();
  if (query.isError) {
    return (
      <View style={styles.box}>
        <AppText variant="title">Couldn't load this</AppText>
        <AppText style={{ color: t.status.error }}>Error {errorCode(query.error)}</AppText>
        <PillButton label="Retry" onPress={() => void query.refetch()} />
      </View>
    );
  }
  if (query.isPending || query.data === undefined) {
    return (
      <View style={styles.box} testID="query-loading">
        <ActivityIndicator color={t.text.soft} />
      </View>
    );
  }
  if (isEmpty?.(query.data) === true) return <View style={styles.box}>{empty ?? <AppText tone="soft">Nothing here yet.</AppText>}</View>;
  return <>{children(query.data)}</>;
}

const styles = StyleSheet.create({
  box: { padding: space.xl, gap: space.m, alignItems: 'center' },
});
