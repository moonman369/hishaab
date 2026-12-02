import { space } from '@hishaab/tokens';
import { Stack, useRouter } from 'expo-router';
import { useState } from 'react';
import { ScrollView, Switch, View } from 'react-native';
import { ENABLE_MESSAGE, enableAppLock } from '../src/features/lock/enable';
import { lockApi } from '../src/features/lock/instance';
import type { ThemePreference } from '../src/prefs';
import { prefsStore, usePrefs } from '../src/prefsContext';
import { AppText } from '../src/ui/AppText';
import { Card } from '../src/ui/Card';
import { PillButton } from '../src/ui/PillButton';
import { useTheme } from '../src/ui/theme';

const THEME_LABEL: Record<ThemePreference, string> = { system: 'System', dark: 'Dark', light: 'Light' };

/** Settings (SPEC-M050 part): theme (R-M050-4), app lock (R-M050-3), re-run setup (R-M030-5). */
export default function Settings() {
  const router = useRouter();
  const t = useTheme();
  const { prefs, update, reload } = usePrefs();
  const [lockMessage, setLockMessage] = useState<string | null>(null);

  if (prefs === null) return null;

  const toggleLock = async (on: boolean) => {
    setLockMessage(null);
    if (!on) {
      await update({ appLock: false });
      return;
    }
    const r = await enableAppLock(lockApi, prefsStore).catch(() => 'CANCELLED' as const);
    if (r === 'ENABLED') await reload();
    else setLockMessage(ENABLE_MESSAGE[r]);
  };

  return (
    <ScrollView contentContainerStyle={{ padding: space.l, gap: space.l }}>
      <Stack.Screen options={{ title: 'Settings' }} />
      <Card>
        <AppText variant="title">Theme</AppText>
        <View style={{ flexDirection: 'row', gap: space.s, flexWrap: 'wrap' }}>
          {(Object.keys(THEME_LABEL) as ThemePreference[]).map((k) => (
            <PillButton key={k} label={THEME_LABEL[k]} kind={prefs.theme === k ? 'primary' : 'secondary'} onPress={() => void update({ theme: k })} />
          ))}
        </View>
      </Card>
      <Card>
        <View style={{ flexDirection: 'row', alignItems: 'center', gap: space.m }}>
          <View style={{ flex: 1, gap: space.xs }}>
            <AppText variant="title">App lock</AppText>
            <AppText tone="soft">Ask for your fingerprint or screen lock on open and after 5 minutes away; hide Hishaab in recent apps.</AppText>
          </View>
          <Switch
            accessibilityLabel="App lock"
            value={prefs.appLock}
            onValueChange={(on) => void toggleLock(on)}
            trackColor={{ true: t.accent.gold, false: t.bg.control }}
          />
        </View>
        {lockMessage !== null && <AppText tone="soft">{lockMessage}</AppText>}
      </Card>
      <Card>
        <AppText variant="title">This phone</AppText>
        <AppText tone="soft">Change which senders are uploaded, or finish setup again. Shows the upload preview first.</AppText>
        <PillButton label="Run setup again" kind="secondary" onPress={() => router.push('/setup')} />
      </Card>
    </ScrollView>
  );
}
