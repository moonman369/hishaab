import { QueryClientProvider } from '@tanstack/react-query';
import { Stack } from 'expo-router';
import { AuthProvider } from '../src/auth/AuthProvider';
import { session } from '../src/auth/instance';
import { queryClient } from '../src/queryClient';

export default function RootLayout() {
  return (
    <QueryClientProvider client={queryClient}>
      <AuthProvider session={session}>
        <Stack screenOptions={{ headerShown: true }}>
          <Stack.Screen name="sign-in" options={{ headerShown: false }} />
        </Stack>
      </AuthProvider>
    </QueryClientProvider>
  );
}
