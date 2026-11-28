/**
 * Build-time configuration (EXPO_PUBLIC_* are inlined by Metro from eas.json / the shell).
 * No secrets here: everything is visible inside the APK.
 */
function apiBase(): string {
  const raw = process.env.EXPO_PUBLIC_API_BASE ?? 'http://localhost:8080';
  return raw.replace(/\/+$/, '');
}

export const config = {
  /** Backend origin, no trailing slash. Dev: http://localhost:8080 via `adb reverse tcp:8080 tcp:8080`. */
  apiBase: apiBase(),
  /** Google OAuth *web* client id, used as serverClientId for the ID token (BACKEND-FOR-ANDROID §3). */
  googleWebClientId: process.env.EXPO_PUBLIC_GOOGLE_WEB_CLIENT_ID ?? '',
  /** Dev-only HTTP Basic login (R-M010-6). Always false in preview/production (eas.json). */
  passwordLogin: process.env.EXPO_PUBLIC_PASSWORD_LOGIN === 'true',
} as const;
