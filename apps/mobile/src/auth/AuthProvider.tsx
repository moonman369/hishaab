import { type AuthMe, getCurrentUser } from '@hishaab/api';
import { ApiProblem } from '@hishaab/core';
import { useQueryClient } from '@tanstack/react-query';
import { createContext, type ReactNode, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import type { Session } from './session';

export type AuthState =
  | { status: 'loading' }
  | { status: 'signedOut'; reason: string | null }
  /** `me` is null when the server could not be reached at start (H-13: shown, not hidden). */
  | { status: 'signedIn'; me: AuthMe | null };

interface AuthContextValue {
  state: AuthState;
  signInWithGoogleToken(idToken: string): Promise<void>;
  signInWithPassword(username: string, password: string): Promise<void>;
  signOut(): Promise<void>;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function useAuth(): AuthContextValue {
  const v = useContext(AuthContext);
  if (v === null) throw new Error('useAuth outside AuthProvider');
  return v;
}

/** Stable across renders (it is an effect dependency). */
const defaultFetchMe = (): Promise<AuthMe> => getCurrentUser();

/** Sign-in state for the app (SPEC-M010). `GET /auth/me` on start; sign-out clears the query cache (R-M010-5). */
export function AuthProvider({ session, children, fetchMe = defaultFetchMe }: {
  session: Session;
  children: ReactNode;
  fetchMe?: () => Promise<AuthMe>;
}) {
  const queryClient = useQueryClient();
  const [state, setState] = useState<AuthState>({ status: 'loading' });

  useEffect(() => {
    // R-M010-4: the server ended the session. User tokens are already cleared; sync keeps running.
    session.setOnSignedOut((reason) => {
      queryClient.clear();
      setState({ status: 'signedOut', reason });
    });
    let cancelled = false;
    (async () => {
      if (!(await session.isSignedIn())) {
        if (!cancelled) setState({ status: 'signedOut', reason: null });
        return;
      }
      try {
        const me = await fetchMe();
        if (!cancelled) setState({ status: 'signedIn', me });
      } catch (e) {
        if (cancelled) return;
        if (e instanceof ApiProblem && e.status === 401) {
          await session.signOut();
          setState({ status: 'signedOut', reason: e.code });
        } else {
          setState({ status: 'signedIn', me: null });
        }
      }
    })();
    return () => {
      cancelled = true;
      session.setOnSignedOut(undefined);
    };
  }, [session, queryClient, fetchMe]);

  const signInWithGoogleToken = useCallback(async (idToken: string) => {
    await session.signInWithGoogle(idToken);
    setState({ status: 'signedIn', me: await fetchMe() });
  }, [session, fetchMe]);

  const signInWithPassword = useCallback(async (username: string, password: string) => {
    session.signInWithPassword(username, password);
    try {
      setState({ status: 'signedIn', me: await fetchMe() });
    } catch (e) {
      await session.signOut();
      throw e;
    }
  }, [session, fetchMe]);

  const signOut = useCallback(async () => {
    await session.signOut();
    queryClient.clear();
    setState({ status: 'signedOut', reason: null });
  }, [session, queryClient]);

  const value = useMemo(() => ({ state, signInWithGoogleToken, signInWithPassword, signOut }), [state, signInWithGoogleToken, signInWithPassword, signOut]);
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}
