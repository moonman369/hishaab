// Generates the typed client from the backend contract (SPEC-M000) and checks it for drift.
//
//   node scripts/api.mjs generate [--input <openapi.json>]   writes src/generated
//   node scripts/api.mjs check    [--input <openapi.json>]   regenerates into a temp folder and
//                                                            fails if it differs from src/generated (R-M000-3)
import { cp, mkdtemp, readdir, readFile, rm, stat } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { generate } from 'orval';

export const PKG_DIR = resolve(dirname(fileURLToPath(import.meta.url)), '..');
export const REPO_ROOT = resolve(PKG_DIR, '../..');
export const DEFAULT_INPUT = join(REPO_ROOT, 'hishaab-backend', 'openapi', 'openapi.json');
const GENERATED = join('src', 'generated');

/** Orval config. Paths are relative to the workspace folder the client is generated into. */
export function orvalConfig(input) {
  return {
    input: { target: input },
    output: {
      mode: 'tags-split',
      target: 'src/generated/endpoints',
      schemas: 'src/generated/model',
      client: 'react-query',
      httpClient: 'fetch',
      clean: true,
      indexFiles: true,
      override: {
        // R-M000-4: no base URL; the app's fetcher adds it.
        mutator: { path: 'src/mutator.ts', name: 'customFetch' },
        // Calls resolve with the body; the fetcher throws ApiProblem on non-2xx.
        fetch: { includeHttpResponseReturnType: false },
      },
    },
  };
}

export async function generateInto(workspace, input = DEFAULT_INPUT) {
  await generate(orvalConfig(resolve(input)), workspace);
}

async function listFiles(dir) {
  const out = [];
  async function walk(d) {
    for (const entry of await readdir(d, { withFileTypes: true })) {
      const p = join(d, entry.name);
      if (entry.isDirectory()) await walk(p);
      else out.push(relative(dir, p).split(sep).join('/'));
    }
  }
  try {
    await walk(dir);
  } catch (e) {
    if (e.code !== 'ENOENT') throw e;
  }
  return out.sort();
}

// Git may check text files out with CRLF on Windows; compare content, not line endings.
const normalise = (buf) => buf.toString('utf8').replace(/\r\n/g, '\n');

/** Returns the list of differences between `expectedDir` (committed) and `actualDir` (fresh). */
export async function diffTrees(expectedDir, actualDir) {
  const [a, b] = await Promise.all([listFiles(expectedDir), listFiles(actualDir)]);
  const diffs = [];
  const all = new Set([...a, ...b]);
  for (const f of [...all].sort()) {
    if (!a.includes(f)) diffs.push(`new file (not committed): ${f}`);
    else if (!b.includes(f)) diffs.push(`stale file (no longer generated): ${f}`);
    else {
      const [x, y] = await Promise.all([readFile(join(expectedDir, f)), readFile(join(actualDir, f))]);
      if (normalise(x) !== normalise(y)) diffs.push(`changed: ${f}`);
    }
  }
  return diffs;
}

/** Regenerates into a temp copy of this package and diffs against the committed client. */
export async function check({ input = DEFAULT_INPUT, pkgDir = PKG_DIR } = {}) {
  const tmp = await mkdtemp(join(tmpdir(), 'hishaab-api-check-'));
  try {
    // The temp workspace mirrors the package so relative imports (the mutator) come out identical.
    await cp(join(pkgDir, 'src', 'mutator.ts'), join(tmp, 'src', 'mutator.ts'));
    await cp(join(pkgDir, 'tsconfig.json'), join(tmp, 'tsconfig.json'));
    await cp(join(pkgDir, 'package.json'), join(tmp, 'package.json'));
    await generateInto(tmp, input);
    return await diffTrees(join(pkgDir, GENERATED), join(tmp, GENERATED));
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
}

function argValue(args, name) {
  const i = args.indexOf(name);
  return i >= 0 ? args[i + 1] : undefined;
}

async function main(argv) {
  const [cmd, ...rest] = argv;
  const input = argValue(rest, '--input') ?? DEFAULT_INPUT;
  await stat(input); // fail fast with a clear error if the contract is missing
  if (cmd === 'generate') {
    await generateInto(PKG_DIR, input);
    console.log(`api:generate: wrote ${GENERATED} from ${relative(REPO_ROOT, input)}`);
    return 0;
  }
  if (cmd === 'check') {
    const diffs = await check({ input });
    if (diffs.length === 0) {
      console.log('api:check: generated client matches the backend contract');
      return 0;
    }
    console.error('api:check: the committed client differs from openapi.json. Run `pnpm api:generate` and commit:');
    for (const d of diffs.slice(0, 50)) console.error(`  ${d}`);
    if (diffs.length > 50) console.error(`  … and ${diffs.length - 50} more`);
    return 1;
  }
  console.error('usage: api.mjs generate|check [--input <openapi.json>]');
  return 2;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  main(process.argv.slice(2)).then(
    (code) => process.exit(code),
    (err) => {
      console.error(err);
      process.exit(1);
    },
  );
}
