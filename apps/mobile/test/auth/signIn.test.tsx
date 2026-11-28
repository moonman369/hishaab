import { describe, expect, it, jest } from '@jest/globals';
import { fireEvent, render, screen, waitFor } from '@testing-library/react-native';
import { ApiProblem } from '@hishaab/core';
import { SignInView } from '../../src/auth/SignInView';
import { signInErrorMessage } from '../../src/auth/signInErrors';

function bridgeError(code: string): Error & { code: string } {
  return Object.assign(new Error(code), { code });
}

describe('Sign-in screen (SPEC-M010)', () => {
  it('signs in with the ID token from the Google bridge', async () => {
    const getIdToken = jest.fn(async (_webClientId: string) => ({ idToken: 'google-id-token' }));
    const exchange = jest.fn(async (_t: string) => undefined);
    await render(<SignInView webClientId="web-client.apps.googleusercontent.com" getIdToken={getIdToken} exchange={exchange} />);

    await fireEvent.press(screen.getByRole('button', { name: 'Sign in with Google' }));
    await waitFor(() => expect(exchange).toHaveBeenCalledWith('google-id-token'));
    expect(getIdToken).toHaveBeenCalledWith('web-client.apps.googleusercontent.com');
  });

  it('AC-M010-6 (unit part) ACCOUNT_NOT_ALLOWED shows the reason and stays on sign-in', async () => {
    const exchange = jest.fn(async () => {
      throw new ApiProblem(403, 'ACCOUNT_NOT_ALLOWED', 'this account may not sign in');
    });
    await render(<SignInView webClientId="w" getIdToken={async () => ({ idToken: 't' })} exchange={exchange} />);
    await fireEvent.press(screen.getByRole('button', { name: 'Sign in with Google' }));
    expect(await screen.findByText('This Google account is not allowed to use Hishaab.')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Sign in with Google' })).toBeTruthy();
  });

  it('R-M010-7 CANCELLED stays quiet', async () => {
    const exchange = jest.fn(async () => undefined);
    await render(<SignInView webClientId="w" getIdToken={async () => { throw bridgeError('CANCELLED'); }} exchange={exchange} />);
    await fireEvent.press(screen.getByRole('button', { name: 'Sign in with Google' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Sign in with Google' })).toBeEnabled());
    expect(screen.queryByTestId('sign-in-error')).toBeNull();
    expect(exchange).not.toHaveBeenCalled();
  });

  it('R-M010-7 maps every code to a message, by code never by text', () => {
    expect(signInErrorMessage(bridgeError('CANCELLED'))).toBeNull();
    expect(signInErrorMessage(bridgeError('NO_CREDENTIAL'))).toBe('Add a Google account on this phone, then try again.');
    expect(signInErrorMessage(bridgeError('CONFIG_ERROR'))).toBe("The app's Google setup is wrong: check the package name, SHA-1 and Google Cloud project.");
    expect(signInErrorMessage(new ApiProblem(401, 'INVALID_ID_TOKEN', null))).toBe('Google sign-in was not accepted. Try again.');
    expect(signInErrorMessage(new ApiProblem(0, 'NETWORK', null))).toBe("Can't reach the server. Check the connection and try again.");
    expect(signInErrorMessage(new ApiProblem(500, 'HTTP_500', null))).toBe('Sign-in failed (HTTP_500).');
    expect(signInErrorMessage(new Error('whatever'))).toBe('Sign-in failed (UNKNOWN).');
  });

  it('a missing web client id is reported instead of calling Google', async () => {
    const getIdToken = jest.fn(async (_webClientId: string) => ({ idToken: 't' }));
    await render(<SignInView webClientId="" getIdToken={getIdToken} exchange={async () => undefined} />);
    await fireEvent.press(screen.getByRole('button', { name: 'Sign in with Google' }));
    expect(await screen.findByTestId('sign-in-error')).toBeTruthy();
    expect(getIdToken).not.toHaveBeenCalled();
  });

  it('R-M010-6 the password form only exists when the dev flag is on', async () => {
    const { rerender } = await render(<SignInView webClientId="w" getIdToken={async () => ({ idToken: 't' })} exchange={async () => undefined} />);
    expect(screen.queryByLabelText('Username')).toBeNull();

    const passwordLogin = jest.fn(async (_u: string, _p: string) => undefined);
    await rerender(<SignInView webClientId="w" getIdToken={async () => ({ idToken: 't' })} exchange={async () => undefined} passwordLogin={passwordLogin} />);
    await fireEvent.changeText(screen.getByLabelText('Username'), 'owner');
    await fireEvent.changeText(screen.getByLabelText('Password'), 'secret');
    await fireEvent.press(screen.getByRole('button', { name: 'Sign in with password (dev)' }));
    await waitFor(() => expect(passwordLogin).toHaveBeenCalledWith('owner', 'secret'));
  });
});
