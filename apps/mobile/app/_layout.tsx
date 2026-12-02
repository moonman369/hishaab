import { font } from '@hishaab/tokens';
import { QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { type ReactNode } from 'react';
import { ActivityIndicator, StatusBar, useColorScheme, View } from 'react-native';
import { AuthProvider } from '../src/auth/AuthProvider';
import { session } from '../src/auth/instance';
import { lockApi } from '../src/features/lock/instance';
import { LockGate } from '../src/features/lock/LockGate';
import { PrefsProvider, usePrefs } from '../src/prefsContext';
import { queryClient } from '../src/queryClient';
import { resolveTheme, ThemeContext, useTheme } from '../src/ui/theme';

/** Theme (R-M050-4) and app lock (R-M050-3) wrap every screen. Nothing renders until the preferences are read. */
function Shell({ children }: { children: ReactNode }) {
  const { prefs } = usePrefs();
  const system = useColorScheme();
  const theme = resolveTheme(prefs?.theme ?? 'system', system);
  if (prefs === null) {
    return (
      <View style={{ flex: 1, alignItems: 'center', justifyContent: 'center', backgroundColor: theme.bg.page }}>
        <ActivityIndicator />
      </View>
    );
  }
  return (
    <ThemeContext.Provider value={theme}>
      <StatusBar barStyle={theme.name === 'dark' ? 'light-content' : 'dark-content'} />
      <LockGate enabled={prefs.appLock} api={lockApi}>
        {children}
      </LockGate>
    </ThemeContext.Provider>
  );
}

function ThemedStack() {
  const t = useTheme();
  return (
    <Stack
      screenOptions={{
        headerShown: true,
        headerStyle: { backgroundColor: t.bg.page },
        headerTintColor: t.text.primary,
        headerTitleStyle: { fontFamily: font.semibold },
        contentStyle: { backgroundColor: t.bg.page },
      }}
    >
      <Stack.Screen name="(tabs)" options={{ headerShown: false }} />
      <Stack.Screen name="sign-in" options={{ headerShown: false }} />
    </Stack>
  );
}

export default function RootLayout() {
  return (
    <QueryClientProvider client={queryClient}>
      <AuthProvider session={session}>
        <PrefsProvider>
          <Shell>
            <ThemedStack />
          </Shell>
        </PrefsProvider>
      </AuthProvider>
    </QueryClientProvider>
  );
}
