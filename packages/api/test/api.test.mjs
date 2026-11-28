// SPEC-M000 acceptance tests. Run: pnpm --filter @hishaab/api test
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { cp, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { join } from 'node:path';
import { after, before, describe, it } from 'node:test';
import { DEFAULT_INPUT, PKG_DIR, check, generateInto } from '../scripts/api.mjs';

const require = createRequire(import.meta.url);
const TSC = require.resolve('typescript/bin/tsc');

/** A copy of the contract with one response field removed (Summary.pendingCount). */
async function contractWithoutField(dir, schema, field) {
  const spec = JSON.parse(await readFile(DEFAULT_INPUT, 'utf8'));
  const s = spec.components.schemas[schema];
  assert.ok(s.properties[field], `fixture assumption: ${schema}.${field} exists in openapi.json`);
  delete s.properties[field];
  if (Array.isArray(s.required)) s.required = s.required.filter((r) => r !== field);
  const path = join(dir, 'openapi.json');
  await writeFile(path, JSON.stringify(spec, null, 2));
  return path;
}

/** Generates a client into a scratch copy of the package and type-checks `usage` against it. */
async function tscAgainst(work, input, usage) {
  await cp(join(PKG_DIR, 'src', 'mutator.ts'), join(work, 'src', 'mutator.ts'));
  await cp(join(PKG_DIR, 'src', 'index.ts'), join(work, 'src', 'index.ts'));
  await cp(join(PKG_DIR, 'package.json'), join(work, 'package.json'));
  await writeFile(
    join(work, 'tsconfig.json'),
    JSON.stringify({
      extends: '../../tsconfig.json',
      include: ['src', 'usage.ts'],
    }),
  );
  await generateInto(work, input);
  await writeFile(join(work, 'usage.ts'), usage);
  try {
    execFileSync(process.execPath, [TSC, '--noEmit', '-p', join(work, 'tsconfig.json')], { stdio: 'pipe' });
    return { ok: true, out: '' };
  } catch (e) {
    return { ok: false, out: `${e.stdout}${e.stderr}` };
  }
}

describe('SPEC-M000 generated API client', () => {
  let work;
  before(async () => {
    // Inside the package so the scratch client resolves @tanstack/react-query from node_modules.
    work = await mkdtemp(join(PKG_DIR, '.test-work-'));
  });
  after(async () => {
    await rm(work, { recursive: true, force: true });
  });

  it('AC-M000-1 the committed client exposes the backend operations and types', async () => {
    const endpoints = await readFile(join(PKG_DIR, 'src/generated/endpoints/index.ts'), 'utf8');
    const all = [endpoints];
    for (const m of endpoints.matchAll(/from '\.\/(.+)'/g)) {
      all.push(await readFile(join(PKG_DIR, 'src/generated/endpoints', `${m[1]}.ts`), 'utf8'));
    }
    const src = all.join('\n');
    // R-M000-2: names come from the backend operationIds.
    for (const op of ['listTransactions', 'getSummary', 'ingestSms', 'resolveReviewItem', 'refreshTokens']) {
      assert.match(src, new RegExp(`export const ${op} = `), `missing operation ${op}`);
    }
    const model = await readFile(join(PKG_DIR, 'src/generated/model/index.ts'), 'utf8');
    for (const t of ['transactionItem', 'summary']) {
      assert.match(model, new RegExp(`from './${t}'`), `missing type ${t}`);
    }
  });

  it('R-M000-4 the client has no base URL: calls go to a bare path through the mutator', async () => {
    const src = await readFile(join(PKG_DIR, 'src/generated/endpoints/summary-controller/summary-controller.ts'), 'utf8');
    assert.match(src, /`\/api\/v1\/summary`/);
    assert.doesNotMatch(src, /https?:\/\//);
    assert.match(src, /customFetch<Summary>/);
  });

  it('R-M000-3 api:check passes on the committed client', async () => {
    assert.deepEqual(await check(), []);
  });

  it('AC-M000-2 api:check fails when a backend response field is removed', async () => {
    const input = await contractWithoutField(work, 'Summary', 'pendingCount');
    const diffs = await check({ input });
    assert.ok(diffs.includes('changed: model/summary.ts'), `diffs: ${diffs.join(', ')}`);
  });

  it('AC-M000-3 a TS file using a removed field fails tsc', { timeout: 240_000 }, async () => {
    const usage = [
      "import type { Summary } from './src';",
      // Optional today: the contract marks almost no response field required (spec §7.1 Q-M7).
      'export const pending = (s: Summary): number | undefined => s.pendingCount;',
      '',
    ].join('\n');
    const good = await tscAgainst(join(work, 'good'), DEFAULT_INPUT, usage);
    assert.ok(good.ok, `expected the real contract to type-check:\n${good.out}`);

    const input = await contractWithoutField(work, 'Summary', 'pendingCount');
    const bad = await tscAgainst(join(work, 'bad'), input, usage);
    assert.equal(bad.ok, false, 'expected tsc to fail');
    assert.match(bad.out, /pendingCount/);
  });
});
