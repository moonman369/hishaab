import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { font } from '@hishaab/tokens';
import { Redirect, useFocusEffect } from 'expo-router';
import { Tabs } from 'expo-router/tabs';
import { type ComponentProps, useCallback, useState } from 'react';
import { ActivityIndicator, View } from 'react-native';
import { useAuth } from '../../src/auth/AuthProvider';
import { setupProgress } from '../../src/features/setup/instance';
import { useTheme } from '../../src/ui/theme';

type IconName = ComponentProps<typeof MaterialIcons>['name'];

/** HLD §6.2: icons are filled on the active tab, outlined otherwise. */
const ICONS: Record<string, { active: IconName; inactive: IconName }> = {
  index: { active: 'home-filled', inactive: 'home' },
  transactions: { active: 'receipt-long', inactive: 'receipt' },
  review: { active: 'rate-review', inactive: 'rate-review' },
  more: { active: 'menu', inactive: 'menu' },
};

/**
 * Main navigation (SPEC-M050): Home · Transactions · Review · More. Signed out → sign-in; setup not finished →
 * setup (SPEC-M030 resumes where it stopped).
 */
export default function TabsLayout() {
  const auth = useAuth();
  const t = useTheme();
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
      <View style={{ flex: 1, alignItems: 'center', justifyContent: 'center', backgroundColor: t.bg.page }}>
        <ActivityIndicator />
      </View>
    );
  }
  if (auth.state.status === 'signedOut') return <Redirect href="/sign-in" />;
  if (setupDone === false) return <Redirect href="/setup" />;

  return (
    <Tabs
      screenOptions={({ route }) => ({
        headerStyle: { backgroundColor: t.bg.page },
        headerTintColor: t.text.primary,
        headerTitleStyle: { fontFamily: font.semibold },
        sceneStyle: { backgroundColor: t.bg.page },
        tabBarStyle: { backgroundColor: t.bg.page, borderTopColor: t.border },
        tabBarActiveTintColor: t.text.primary,
        tabBarInactiveTintColor: t.text.muted,
        tabBarLabelStyle: { fontFamily: font.medium },
        tabBarIcon: ({ focused, color, size }) => {
          const icon = ICONS[route.name];
          return icon === undefined ? null : <MaterialIcons name={focused ? icon.active : icon.inactive} color={color as string} size={size} />;
        },
      })}
    >
      <Tabs.Screen name="index" options={{ title: 'Home' }} />
      <Tabs.Screen name="transactions" options={{ title: 'Transactions' }} />
      <Tabs.Screen name="review" options={{ title: 'Review' }} />
      <Tabs.Screen name="more" options={{ title: 'More' }} />
    </Tabs>
  );
}
