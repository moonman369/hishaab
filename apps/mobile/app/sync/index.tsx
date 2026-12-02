import { Stack, useRouter } from 'expo-router';
import { SyncHomeScreen } from '../../src/features/sync/SyncHomeScreen';

/** Sync home (SPEC-M023), now under More → Sync status (SPEC-M050). */
export default function SyncHome() {
  const router = useRouter();
  return (
    <>
      <Stack.Screen options={{ title: 'Sync status' }} />
      <SyncHomeScreen navigate={(route) => router.push(route)} />
    </>
  );
}
