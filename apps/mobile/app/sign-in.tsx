import { Redirect } from 'expo-router';
import { HishaabSync } from '../modules/hishaab-sync';
import { useAuth } from '../src/auth/AuthProvider';
import { SignInView } from '../src/auth/SignInView';
import { config } from '../src/config';

export default function SignIn() {
  const auth = useAuth();
  if (auth.state.status === 'signedIn') return <Redirect href="/" />;
  return (
    <SignInView
      webClientId={config.googleWebClientId}
      getIdToken={(id) => HishaabSync.googleIdToken(id)}
      exchange={auth.signInWithGoogleToken}
      // R-M010-6: config.passwordLogin is inlined at build time; false in preview/production.
      passwordLogin={config.passwordLogin ? auth.signInWithPassword : undefined}
    />
  );
}
