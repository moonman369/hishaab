import { Link, Redirect, Stack, useFocusEffect, useRouter } from 'expo-router';
import { useCallback, useState } from 'react';
import { ActivityIndicator, Text, View } from 'react-native';
import { useAuth } from '../src/auth/AuthProvider';
import { setupProgress } from '../src/features/setup/instance';
import { SyncHomeScreen } from '../src/features/sync/SyncHomeScreen';

/** Signed in: setup until it is finished (SPEC-M030, resumes where it stopped), then Sync home (SPEC-M023). */
export default function Home() {
  const auth = useAuth();
  const router = useRouter();
  const [setupDone, setSetupDone] = useState<boolean | null>(null);

  useFocusEffect(
    useCallback(() => {
      let live = true;
      setupProgress.read().then(
        (p) => live && setSetupDone(p.step === 'done'),
        () => live && setSetupDone(false),
      );
      return () => {
        live = false;
      };
    }, []),
  );

  if (auth.state.status === 'loading' || (auth.state.status === 'signedIn' && setupDone === null)) {
    return (
      <View style={{ flex: 1, alignItems: 'center', justifyContent: 'center' }}>
        <ActivityIndicator />
      </View>
    );
  }
  if (auth.state.status === 'signedOut') return <Redirect href="/sign-in" />;
  if (setupDone === false) return <Redirect href="/setup" />;

  return (
    <>
      <Stack.Screen
        options={{
          title: 'Sync',
          headerRight: () => (
            <Link href="/diagnostics">
              <Text style={{ color: '#1f6feb' }}>Diagnostics</Text>
            </Link>
          ),
        }}
      />
      <SyncHomeScreen navigate={(route) => router.push(route)} onSignOut={() => void auth.signOut()} />
    </>
  );
}
