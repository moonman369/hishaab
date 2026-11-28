/**
 * The one mutator every generated call goes through (SPEC-M000).
 *
 * The generated client knows only paths (`/api/v1/transactions?...`), never a base URL (R-M000-4).
 * Each app installs its own fetcher at start-up:
 *  - mobile: base URL + bearer token + single-flight refresh (SPEC-M010)
 *  - web:    same-origin cookie + XSRF header
 *
 * A fetcher resolves with the parsed response body on 2xx and throws an `ApiProblem`
 * (packages/core, SPEC-M001) on anything else.
 */
export type ApiFetcher = <T>(path: string, init: RequestInit) => Promise<T>;

let installed: ApiFetcher | null = null;

export function setApiFetcher(fetcher: ApiFetcher | null): void {
  installed = fetcher;
}

export const customFetch = <T>(path: string, init: RequestInit): Promise<T> => {
  if (installed === null) {
    return Promise.reject(new Error('API fetcher not installed: call setApiFetcher() at app start'));
  }
  return installed<T>(path, init);
};

export default customFetch;
