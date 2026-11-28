import { Redirect, Stack } from 'expo-router';
import { useCallback, useEffect, useState } from 'react';
import { ActivityIndicator, Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import { HishaabSync } from '../modules/hishaab-sync';
import { useAuth } from '../src/auth/AuthProvider';
import { config } from '../src/config';

/**
 * Signed-in home until Sync home (SPEC-M023) replaces it: who you are, the SPEC-M002 bring-up checks
 * (Kotlin ping, backend health) and Sign out.
 */
type Check = { state: 'pending' } | { state: 'ok'; value: string } | { state: 'error'; value: string };

async function checkHealth(): Promise<string> {
  const res = await fetch(`${config.apiBase}/actuator/health`, { headers: { Accept: 'application/json' } });
  if (!res.ok) throw new Error(`HTTP_${res.status}`);
  const body: unknown = await res.json();
  const status = typeof body === 'object' && body !== null ? (body as { status?: unknown }).status : undefined;
  return typeof status === 'string' ? status : 'UNKNOWN';
}

function Row({ label, check }: { label: string; check: Check }) {
  return (
    <View style={styles.row}>
      <Text style={styles.label}>{label}</Text>
      <Text style={[styles.value, check.state === 'error' && styles.error]}>{check.state === 'pending' ? '…' : check.value}</Text>
    </View>
  );
}

export default function Home() {
  const auth = useAuth();
  const [ping, setPing] = useState<Check>({ state: 'pending' });
  const [health, setHealth] = useState<Check>({ state: 'pending' });

  const run = useCallback(() => {
    setPing({ state: 'pending' });
    setHealth({ state: 'pending' });
    try {
      setPing({ state: 'ok', value: HishaabSync.ping() });
    } catch (e) {
      setPing({ state: 'error', value: e instanceof Error ? e.message : 'failed' });
    }
    checkHealth().then(
      (v) => setHealth({ state: v === 'UP' ? 'ok' : 'error', value: v }),
      (e: unknown) => setHealth({ state: 'error', value: e instanceof Error ? e.message : 'failed' }),
    );
  }, []);

  const signedIn = auth.state.status === 'signedIn';
  useEffect(() => {
    if (signedIn) run();
  }, [signedIn, run]);

  if (auth.state.status === 'loading') {
    return (
      <View style={styles.center}>
        <ActivityIndicator />
      </View>
    );
  }
  if (auth.state.status === 'signedOut') return <Redirect href="/sign-in" />;

  const me = auth.state.me;
  return (
    <ScrollView contentContainerStyle={styles.container}>
      <Stack.Screen options={{ title: 'Hishaab' }} />
      <Row label="Signed in as" check={me === null ? { state: 'error', value: "Server not reachable; can't confirm who" } : { state: 'ok', value: me.name ?? '(no name)' }} />
      <Row label="Kotlin ping()" check={ping} />
      <Row label={`${config.apiBase}/actuator/health`} check={health} />
      <Pressable accessibilityRole="button" onPress={run} style={styles.button}>
        <Text style={styles.buttonText}>Check again</Text>
      </Pressable>
      <Pressable accessibilityRole="button" onPress={() => void auth.signOut()} style={[styles.button, styles.secondary]}>
        <Text style={styles.buttonText}>Sign out</Text>
      </Pressable>
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  center: { flex: 1, alignItems: 'center', justifyContent: 'center' },
  container: { padding: 20, gap: 16 },
  row: { gap: 4 },
  label: { fontSize: 13, opacity: 0.7 },
  value: { fontSize: 18, fontWeight: '600' },
  error: { color: '#c62828' },
  button: { marginTop: 8, paddingVertical: 12, borderRadius: 24, alignItems: 'center', backgroundColor: '#1f6feb' },
  secondary: { backgroundColor: '#57606a' },
  buttonText: { color: 'white', fontWeight: '600' },
});
