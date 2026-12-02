import { setApiFetcher } from '@hishaab/api';
import * as SecureStore from 'expo-secure-store';
import { config } from '../config';
import { Session } from './session';
import { type KeyValueStore, TokenStore } from './tokens';

/** expo-secure-store: Android Keystore-backed (H-5). */
export const secureStore: KeyValueStore = {
  get: (key) => SecureStore.getItemAsync(key),
  set: (key, value) => SecureStore.setItemAsync(key, value),
  delete: (key) => SecureStore.deleteItemAsync(key),
};

/** The app's one session; every generated API call goes through it. */
export const session = new Session({
  apiBase: config.apiBase,
  tokens: new TokenStore(secureStore),
  fetch: (url, init) => fetch(url, init),
});

setApiFetcher(session.request);
