import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ApiProblem, isProblemCode, parseProblem } from '../src/problem.ts';

describe('ApiProblem (R-M001-4)', () => {
  it('AC-M001-4 a 409 problem body with code REVIEW_STALE parses to that code', () => {
    const body = JSON.stringify({ type: 'about:blank', title: 'Conflict', status: 409, code: 'REVIEW_STALE', detail: 'changed' });
    const p = parseProblem(409, 'application/problem+json', body);
    assert.ok(p instanceof ApiProblem);
    assert.equal(p.status, 409);
    assert.equal(p.code, 'REVIEW_STALE');
    assert.equal(p.detail, 'changed');
    assert.ok(isProblemCode(p, 'REVIEW_STALE'));
  });

  it('accepts a content type with parameters', () => {
    const p = parseProblem(401, 'application/problem+json; charset=utf-8', '{"status":401,"code":"INVALID_ID_TOKEN","title":"x"}');
    assert.equal(p.code, 'INVALID_ID_TOKEN');
  });

  it('other bodies become HTTP_<status>', () => {
    assert.equal(parseProblem(502, 'text/html', '<html>bad gateway</html>').code, 'HTTP_502');
    assert.equal(parseProblem(500, null, '').code, 'HTTP_500');
  });

  it('a problem body without a code, or broken JSON, becomes HTTP_<status>', () => {
    assert.equal(parseProblem(400, 'application/problem+json', '{"status":400}').code, 'HTTP_400');
    assert.equal(parseProblem(400, 'application/problem+json', '{oops').code, 'HTTP_400');
  });

  it('the detail is never the raw body of a non-problem response', () => {
    const p = parseProblem(500, 'text/plain', 'secret stack trace');
    assert.equal(p.detail, null);
  });

  it('isProblemCode is false for other errors', () => {
    assert.equal(isProblemCode(new Error('x'), 'REVIEW_STALE'), false);
  });
});
