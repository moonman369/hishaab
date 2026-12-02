import { Redirect, Stack, useRouter } from 'expo-router';
import { useMemo } from 'react';
import { useAuth } from '../src/auth/AuthProvider';
import { SetupFlow } from '../src/features/setup/SetupFlow';
import { setupDeps } from '../src/features/setup/instance';

/** SPEC-M030: register this phone, permissions, senders, preview, battery, notifications, backfill. */
export default function Setup() {
  const auth = useAuth();
  const router = useRouter();
  const deps = useMemo(() => setupDeps(() => router.replace('/')), [router]);

  if (auth.state.status === 'signedOut') return <Redirect href="/sign-in" />;
  return (
    <>
      <Stack.Screen options={{ title: 'Set up this phone' }} />
      {auth.state.status === 'signedIn' && <SetupFlow deps={deps} />}
    </>
  );
}
