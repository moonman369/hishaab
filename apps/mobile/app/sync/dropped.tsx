import { Stack } from 'expo-router';
import { useCallback, useEffect, useState } from 'react';
import { ActivityIndicator, Alert, View } from 'react-native';
import { type DroppedItem, HishaabSync } from '../../modules/hishaab-sync';
import { errorCode } from '../../src/auth/signInErrors';
import { DroppedListView } from '../../src/features/sync/DroppedListView';
import { Text } from '../../src/ui/Text';
import { useTheme } from '../../src/ui/theme';

/** How far back the dropped list looks (the backend's default backfill). */
const DAYS = 31;

function confirmDialog(title: string, message: string): Promise<boolean> {
  return new Promise((resolve) => {
    Alert.alert(title, message, [
      { text: 'Cancel', style: 'cancel', onPress: () => resolve(false) },
      { text: 'Upload', style: 'destructive', onPress: () => resolve(true) },
    ], { cancelable: true, onDismiss: () => resolve(false) });
  });
}

/** Messages kept on the phone (R-M021-7): built here, never sent anywhere. */
export default function Dropped() {
  const [items, setItems] = useState<DroppedItem[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const t = useTheme();

  const load = useCallback(async () => {
    try {
      setItems(await HishaabSync.getDropped(DAYS));
      setError(null);
    } catch (e) {
      setError(errorCode(e));
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  return (
    <>
      <Stack.Screen options={{ title: `Kept on the phone (${DAYS} days)` }} />
      {error !== null ? (
        <Text style={{ padding: 20, color: t.status.error }}>Can't read the inbox ({error}).</Text>
      ) : items === null ? (
        <View style={{ padding: 20 }}>
          <ActivityIndicator />
        </View>
      ) : (
        <DroppedListView items={items} confirm={confirmDialog} onUploadAnyway={(id) => HishaabSync.uploadDroppedAnyway(id, DAYS)} />
      )}
    </>
  );
}
