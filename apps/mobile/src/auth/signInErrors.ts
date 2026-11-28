import { ApiProblem } from '@hishaab/core';

/** The `code` of a bridge error (`{code, message}`, R-M023-4) or an ApiProblem; never the text (H-8). */
export function errorCode(e: unknown): string {
  if (e instanceof ApiProblem) return e.code;
  if (typeof e === 'object' && e !== null && typeof (e as { code?: unknown }).code === 'string') return (e as { code: string }).code;
  return 'UNKNOWN';
}

/**
 * What the sign-in screen says for a failure (R-M010-7, SPEC §4.6). `null` = say nothing (you cancelled).
 */
export function signInErrorMessage(e: unknown): string | null {
  const code = errorCode(e);
  switch (code) {
    case 'CANCELLED':
      return null;
    case 'NO_CREDENTIAL':
      return 'Add a Google account on this phone, then try again.';
    case 'CONFIG_ERROR':
      // R-M002-2: usually a build signed with a key whose SHA-1 is not on the Android OAuth client.
      return "The app's Google setup is wrong: check the package name, SHA-1 and Google Cloud project.";
    case 'MISSING_WEB_CLIENT_ID':
      return 'This build has no Google web client id (EXPO_PUBLIC_GOOGLE_WEB_CLIENT_ID).';
    case 'INVALID_ID_TOKEN':
      return 'Google sign-in was not accepted. Try again.';
    case 'ACCOUNT_NOT_ALLOWED':
      return 'This Google account is not allowed to use Hishaab.';
    case 'NETWORK':
      return "Can't reach the server. Check the connection and try again.";
    default:
      return `Sign-in failed (${code}).`;
  }
}
