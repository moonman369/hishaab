import { useState } from 'react';
import { ActivityIndicator, Pressable, StyleSheet, Text, TextInput, View } from 'react-native';
import { signInErrorMessage } from './signInErrors';

export interface SignInViewProps {
  /** Google OAuth web client id, the ID token's audience (BACKEND-FOR-ANDROID §3). */
  webClientId: string;
  /** Kotlin Credential Manager (bridge `googleIdToken`). */
  getIdToken: (webClientId: string) => Promise<{ idToken: string }>;
  /** `POST /auth/mobile/google`, storing the tokens. */
  exchange: (idToken: string) => Promise<void>;
  /** Dev builds only (R-M010-6): when absent, the password form does not exist. */
  passwordLogin?: (username: string, password: string) => Promise<void>;
}

/** The sign-in screen's content, free of app wiring so it can be tested with plain functions. */
export function SignInView({ webClientId, getIdToken, exchange, passwordLogin }: SignInViewProps) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(null);
    try {
      await action();
    } catch (e) {
      setError(signInErrorMessage(e));
    } finally {
      setBusy(false);
    }
  }

  const google = () =>
    run(async () => {
      if (webClientId === '') throw Object.assign(new Error('missing web client id'), { code: 'MISSING_WEB_CLIENT_ID' });
      const { idToken } = await getIdToken(webClientId);
      await exchange(idToken);
    });

  return (
    <View style={styles.container}>
      <Text style={styles.title}>Hishaab</Text>
      <Text style={styles.subtitle}>Your spending, from your bank SMS.</Text>

      <Pressable
        accessibilityRole="button"
        accessibilityLabel="Sign in with Google"
        accessibilityState={{ disabled: busy }}
        disabled={busy}
        onPress={google}
        style={[styles.button, busy && styles.disabled]}
      >
        {busy ? <ActivityIndicator color="white" /> : <Text style={styles.buttonText}>Sign in with Google</Text>}
      </Pressable>

      {error !== null && (
        <Text testID="sign-in-error" accessibilityRole="alert" style={styles.error}>
          {error}
        </Text>
      )}

      {passwordLogin !== undefined && (
        <View style={styles.dev}>
          <Text style={styles.devLabel}>Development login</Text>
          <TextInput accessibilityLabel="Username" autoCapitalize="none" value={username} onChangeText={setUsername} style={styles.input} />
          <TextInput accessibilityLabel="Password" secureTextEntry value={password} onChangeText={setPassword} style={styles.input} />
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="Sign in with password (dev)"
            disabled={busy}
            onPress={() => run(() => passwordLogin(username, password))}
            style={[styles.button, styles.secondary]}
          >
            <Text style={styles.buttonText}>Sign in with password (dev)</Text>
          </Pressable>
        </View>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, padding: 24, justifyContent: 'center', gap: 16 },
  title: { fontSize: 32, fontWeight: '700' },
  subtitle: { fontSize: 16, opacity: 0.7, marginBottom: 24 },
  button: { paddingVertical: 14, borderRadius: 24, alignItems: 'center', backgroundColor: '#1f6feb' },
  secondary: { backgroundColor: '#57606a' },
  disabled: { opacity: 0.6 },
  buttonText: { color: 'white', fontWeight: '600', fontSize: 16 },
  error: { color: '#c62828', fontSize: 15 },
  dev: { marginTop: 32, gap: 8 },
  devLabel: { fontSize: 13, opacity: 0.6 },
  input: { borderWidth: 1, borderColor: '#8c959f', borderRadius: 8, padding: 10 },
});
