/**
 * The one error type screens see for a failed API call (R-M001-4). Screens branch on `code`, never on
 * text (H-8). `detail` is the server's human text and is only set from a real problem+json body.
 */
export class ApiProblem extends Error {
  readonly status: number;
  readonly code: string;
  readonly detail: string | null;

  constructor(status: number, code: string, detail: string | null) {
    super(`${code} (HTTP ${status})`);
    this.name = 'ApiProblem';
    this.status = status;
    this.code = code;
    this.detail = detail;
  }
}

function isProblemJson(contentType: string | null | undefined): boolean {
  return (contentType ?? '').split(';')[0]?.trim().toLowerCase() === 'application/problem+json';
}

/** Builds an ApiProblem from a non-2xx response. Other bodies (HTML from a proxy, empty) → `HTTP_<status>`. */
export function parseProblem(status: number, contentType: string | null | undefined, bodyText: string): ApiProblem {
  if (isProblemJson(contentType)) {
    try {
      const body: unknown = JSON.parse(bodyText);
      if (typeof body === 'object' && body !== null) {
        const { code, detail } = body as { code?: unknown; detail?: unknown };
        if (typeof code === 'string' && code !== '') {
          return new ApiProblem(status, code, typeof detail === 'string' ? detail : null);
        }
      }
    } catch {
      // fall through: a broken problem body is treated like any other body
    }
  }
  return new ApiProblem(status, `HTTP_${status}`, null);
}

export function isProblemCode(err: unknown, ...codes: string[]): err is ApiProblem {
  return err instanceof ApiProblem && codes.includes(err.code);
}
