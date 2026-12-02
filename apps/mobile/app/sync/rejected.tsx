import { formatIst } from '@hishaab/core';
import { Stack } from 'expo-router';
import { useEffect, useState } from 'react';
import { FlatList, View } from 'react-native';
import { HishaabSync, type RejectedItem } from '../../modules/hishaab-sync';
import { errorCode } from '../../src/auth/signInErrors';
import { Text } from '../../src/ui/Text';
import { useTheme } from '../../src/ui/theme';

/** Messages the server refused (R-M022-6): last 50, no bodies, never re-sent automatically. */
export default function Rejected() {
  const [items, setItems] = useState<RejectedItem[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const t = useTheme();

  useEffect(() => {
    HishaabSync.getRejected().then(setItems, (e: unknown) => setError(errorCode(e)));
  }, []);

  return (
    <>
      <Stack.Screen options={{ title: 'Rejected by the server' }} />
      {error !== null && <Text style={{ padding: 20, color: t.status.error }}>Error {error}.</Text>}
      {items !== null && items.length === 0 && <Text style={{ padding: 20, color: t.text.muted }}>The server has not rejected anything.</Text>}
      {items !== null && items.length > 0 && (
        <FlatList
          data={items}
          keyExtractor={(i, n) => `${i.id}-${n}`}
          contentContainerStyle={{ padding: 16, gap: 10 }}
          renderItem={({ item }) => (
            <View style={{ padding: 12, borderRadius: 10, backgroundColor: t.bg.panel, gap: 2 }}>
              <Text style={{ fontWeight: '700' }}>{item.sender || '(unknown sender)'}</Text>
              <Text style={{ fontSize: 12, color: t.text.muted }}>{item.receivedAtMs > 0 ? formatIst(item.receivedAtMs) : ''}</Text>
              <Text style={{ color: t.status.error, fontWeight: '600' }}>{item.reason}</Text>
            </View>
          )}
        />
      )}
    </>
  );
}
