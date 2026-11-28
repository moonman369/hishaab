import { Stack } from 'expo-router';
import { useCallback, useEffect, useState } from 'react';
import { Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import { HishaabSync } from '../modules/hishaab-sync';
import { config } from '../src/config';

/**
 * SPEC-M002 bring-up screen: proves the Kotlin module answers (AC-M002-1) and the laptop backend is
 * reachable (AC-M002-2). Replaced by Sync home in SPEC-M023.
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
  const text = check.state === 'pending' ? '…' : check.value;
  return (
    <View style={styles.row}>
      <Text style={styles.label}>{label}</Text>
      <Text style={[styles.value, check.state === 'error' && styles.error]}>{text}</Text>
    </View>
  );
}

export default function BringUp() {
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

  useEffect(run, [run]);

  return (
    <ScrollView contentContainerStyle={styles.container}>
      <Stack.Screen options={{ title: 'Hishaab' }} />
      <Row label="Kotlin ping()" check={ping} />
      <Row label={`${config.apiBase}/actuator/health`} check={health} />
      <Pressable accessibilityRole="button" onPress={run} style={styles.button}>
        <Text style={styles.buttonText}>Check again</Text>
      </Pressable>
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  container: { padding: 20, gap: 16 },
  row: { gap: 4 },
  label: { fontSize: 13, opacity: 0.7 },
  value: { fontSize: 18, fontWeight: '600' },
  error: { color: '#c62828' },
  button: { marginTop: 8, paddingVertical: 12, borderRadius: 24, alignItems: 'center', backgroundColor: '#1f6feb' },
  buttonText: { color: 'white', fontWeight: '600' },
});
