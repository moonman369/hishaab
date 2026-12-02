import MaterialIcons from '@expo/vector-icons/MaterialIcons';
import { space } from '@hishaab/tokens';
import { useRouter } from 'expo-router';
import type { ComponentProps } from 'react';
import { Pressable, ScrollView, StyleSheet } from 'react-native';
import { useAuth } from '../../src/auth/AuthProvider';
import { AppText } from '../../src/ui/AppText';
import { Card } from '../../src/ui/Card';
import { useTheme } from '../../src/ui/theme';

/** More (SPEC-M050): sync status, settings, diagnostics, sign out. Categories, accounts and investments come later. */
export default function More() {
  const router = useRouter();
  const auth = useAuth();
  return (
    <ScrollView contentContainerStyle={{ padding: space.l, gap: space.s }}>
      <Card>
        <Row icon="sync" label="Sync status" onPress={() => router.push('/sync')} />
        <Row icon="settings" label="Settings" onPress={() => router.push('/settings')} />
        <Row icon="build" label="Diagnostics" onPress={() => router.push('/diagnostics')} />
      </Card>
      <Card>
        <Row icon="logout" label="Sign out" onPress={() => void auth.signOut()} />
      </Card>
    </ScrollView>
  );
}

function Row({ icon, label, onPress }: { icon: ComponentProps<typeof MaterialIcons>['name']; label: string; onPress: () => void }) {
  const t = useTheme();
  return (
    <Pressable accessibilityRole="button" accessibilityLabel={label} onPress={onPress} style={styles.row}>
      <MaterialIcons name={icon} size={22} color={t.text.soft} />
      <AppText style={styles.label}>{label}</AppText>
      <MaterialIcons name="chevron-right" size={22} color={t.text.muted} />
    </Pressable>
  );
}

const styles = StyleSheet.create({
  row: { flexDirection: 'row', alignItems: 'center', gap: space.m, paddingVertical: space.m },
  label: { flex: 1 },
});
