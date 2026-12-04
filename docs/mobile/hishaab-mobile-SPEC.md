# hishaab-mobile — Spec-Driven Build Plan

| | |
|---|---|
| **Component** | `apps/mobile` — the Hishaab Android app (Expo / React Native) with its Kotlin sync module |
| **Repo path** | `hishaab/apps/mobile/` (plus shared `packages/api`, `packages/core`, `packages/tokens`) |
| **Backend reference** | `docs/BACKEND-FOR-ANDROID.md`: what the backend offers. `hishaab-backend/openapi/openapi.json`: the exact contract, which **wins over everything** |
| **Design reference** | `docs/Hishaab-ai-HLD.md` §5 (worker), §6 (UI). Earlier ideas, not commitments, where this file differs |
| **Version** | Spec v0.1 — 26 Nov 2026 (first draft) |
| **Audience** | Claude Code and Ayan |

---

## 0. How to use this document (read first)

### 0.1 For Claude Code — the workflow for every task

1. **Pick the next spec** from the Status Tracker (§3) whose dependencies are `DONE` and which is not `BLOCKED`.
2. **Read the whole spec**, plus the sections of `BACKEND-FOR-ANDROID.md` and the HLD it links to.
3. **Before writing code**, post a short plan: the rule IDs (`R-Mxxx`) and acceptance IDs (`AC-Mxxx`) you will cover, and the files you will create or change.
4. **Write tests first** from the acceptance criteria. Name each test after its AC, e.g. `AC_M021_04_otpWithTxnFooterIsKept()` (Kotlin) or `it('AC-M010-3 runs one refresh for two parallel 401s')` (TS).
5. **Implement** until the spec's test commands (§2.5) pass.
6. **Update this file:** set the spec's status in §3, tick its tasks, and record any decision in §6 (Decision Log).
7. **Stop and ask Ayan** when a spec is unclear, contradicts the backend contract, needs a dependency not in §2.2, or changes **what leaves the phone** (the upload filter, SPEC-M021). Uploaded messages are stored forever.

### 0.2 Hard rules (never break these)

| # | Rule |
|---|---|
| H-1 | Money is always integer **paise** (`amountPaise`). Never floats in logic. Convert to ₹ only for display, through `packages/core`. |
| H-2 | **Nothing leaves the phone unless the upload filter (SPEC-M021) says UPLOAD.** The server stores every uploaded message forever and cannot delete it. Changing the filter needs passing shared vectors (§4.3) and Ayan's approval. |
| H-3 | Never log SMS bodies, tokens or secrets (logcat, JS console, crash reports). At INFO: counts, ids, error codes only. |
| H-4 | Totals come only from `GET /summary`. Never add up a page of transactions. |
| H-5 | Tokens live only in Keystore-backed storage. The **device token never leaves Kotlin** after registration hands it over. |
| H-6 | Never weaken, skip or delete a test to make a build pass. If a test is wrong, say so and ask. |
| H-7 | No new dependency without listing it in §2.2 / §6 and asking first. |
| H-8 | Branch on the error `code` from `application/problem+json`, never on the text. |
| H-9 | The message id uses the inbox values **untouched** (no trim, no case change, no newline change). |
| H-10 | Upload oldest first. Stop at the first failed batch. The sync never skips past a message the server has not confirmed. |
| H-11 | Never run two token refreshes at once. Save the new token pair **before** using it. |
| H-12 | Never edit generated code (`packages/api`). Change the backend contract, regenerate. |
| H-13 | When the app is unsure, it shows it: freshness, pending amounts, sync errors are visible, never hidden behind an empty screen. |

### 0.3 Spec format

Each spec has: **Goal · Depends on · Scope · Rules (R-) · Acceptance criteria (AC-) · Tests · Out of scope · Tasks**. Rules say what must always be true. ACs are concrete Given/When/Then checks; every AC needs at least one automated test, except ACs marked **(device)**: those need real Android behaviour and are checked by hand on the phone, with the result written in §3.

---

## 1. Context in one paragraph

The Android app has two jobs. **(1) Sync:** a Kotlin worker reads the bank and fund-house SMS on the phone once a day (and on "Sync now"), filters out anything private or useless, and uploads the rest **raw** to the backend with a device token. It never parses, categorises or removes duplicates; the backend does that. **(2) UI:** you sign in with Google and see the dashboard, transactions, review questions, investments and settings, all read from the backend. The backend accepts every sender (`senders.allowlist = ["*"]`, backend Q-8), so **the phone's filter is the only thing that keeps OTPs and personal texts off the server**. The app is installed directly as an APK (not from the Play Store), because the Play Store restricts SMS reading (HLD D-02). One user.

---

## 2. Technical conventions

### 2.1 Stack

| Concern | Choice |
|---|---|
| Monorepo | pnpm workspaces at `hishaab/`: `apps/mobile`, `apps/web` (later), `packages/*`, `hishaab-backend/` |
| App | **Expo** (latest stable SDK at build time), React Native New Architecture, TypeScript `strict` |
| Navigation | Expo Router |
| Server state | TanStack Query |
| API client | **Orval**, generated from `openapi.json` into `packages/api` (fetch client + TanStack Query hooks) with a custom fetcher per platform |
| Native code | One Expo module `modules/hishaab-sync` (Expo Modules API, Kotlin) |
| Pure Kotlin logic | `apps/mobile/sync-core`: plain Kotlin/JVM Gradle project, no Android imports, so its tests run on the laptop with only a JDK |
| Background work | AndroidX WorkManager |
| HTTP in Kotlin | OkHttp |
| Google sign-in | AndroidX Credential Manager + Google ID library (`GetGoogleIdOption`), in the Kotlin module |
| Token storage | JS: `expo-secure-store`. Kotlin: a small `SecretStore` (Android Keystore AES-GCM key + ciphertext in SharedPreferences) |
| Push | `expo-notifications` (FCM device token) |
| Builds | **EAS Build** (cloud). Profiles `development` (dev client), `preview` (APK), `production` (APK) |
| Tests | Jest + React Native Testing Library (JS); JUnit 5 (sync-core); manual device checks (§0.3) |

### 2.2 Approved dependencies

Add when the spec that needs them starts, not before.

| Dependency | Needed from |
|---|---|
| expo, expo-router, expo-dev-client, react-native, typescript | SPEC-M002 |
| orval | SPEC-M000 |
| @tanstack/react-query | SPEC-M010 |
| expo-secure-store | SPEC-M010 |
| androidx.credentials, androidx.credentials-play-services-auth, com.google.android.libraries.identity.googleid | SPEC-M010 |
| jest, @testing-library/react-native | SPEC-M001 |
| junit-jupiter, kotlinx-serialization-json (sync-core) | SPEC-M020 |
| cron-utils (Spring cron definition) | SPEC-M020 |
| androidx.work:work-runtime-ktx, com.squareup.okhttp3:okhttp, kotlinx-coroutines-android | SPEC-M022 |
| expo-notifications | SPEC-M040 |
| A chart library (decided in SPEC-M051, HLD O-05) | SPEC-M051 |
| expo-local-authentication | SPEC-M050 |
| @expo/vector-icons (Material Icons) | SPEC-M050 (approved by Ayan 2026-12-02) |
| expo-font, @expo-google-fonts/urbanist (fonts embedded at build time by the expo-font plugin) | SPEC-M050 (approved by Ayan 2026-12-02) |

Not used: Redux/MobX (TanStack Query + small React context is enough), any analytics or crash-reporting SDK (they could carry SMS text off the phone, H-2/H-3).

### 2.3 Layout

```
hishaab/
├── hishaab-backend/
├── packages/
│   ├── api/            // GENERATED by Orval from openapi.json — never edited by hand (H-12)
│   ├── core/           // money, IST dates, filter object, error helpers — pure TS, no React
│   └── tokens/         // colours, radii, spacing, type (dark + light)
└── apps/mobile/
    ├── app/            // Expo Router routes: (auth)/, (setup)/, (tabs)/, transaction/[id] …
    ├── src/
    │   ├── auth/       // token store, single-flight refresh, fetcher
    │   ├── features/   // one folder per screen group: sync, dashboard, transactions, review …
    │   ├── ui/         // shared components (Card, PillButton, AmountLockup, StatusDot …)
    │   └── config.ts   // API base, web client id, flags (from app.config.ts / EXPO_PUBLIC_*)
    ├── modules/hishaab-sync/
    │   ├── src/index.ts            // typed TS API of the bridge (§4.7)
    │   └── android/src/main/java/in/moonman/hishaab/sync/
    │       ├── HishaabSyncModule.kt  // Expo module: bridge functions + events
    │       ├── worker/               // SyncWorker, Scheduler, RunLock
    │       ├── inbox/                // InboxReader (ContentResolver)
    │       ├── net/                  // DeviceApi (OkHttp)
    │       ├── store/                // SecretStore, SyncStateStore
    │       └── auth/                 // GoogleSignIn (Credential Manager)
    ├── sync-core/                    // plain Kotlin/JVM, compiled into the module as a source set
    │   ├── src/main/kotlin/in/moonman/hishaab/sync/core/
    │   │   ├── SmsId.kt  SenderIds.kt  UploadFilter.kt  FilterRules.kt
    │   │   ├── ReadWindow.kt  BatchPlanner.kt  NextRun.kt
    │   ├── src/main/resources/filter-rules.json
    │   └── src/test/kotlin/…   (uses the shared vectors, §4.1 and §4.3)
    ├── app.config.ts  eas.json
    └── CLAUDE.md
```

The module's `build.gradle` adds `../../sync-core/src/main/kotlin` and its resources as source sets, so the same pure code runs in the app and in laptop tests.

### 2.4 Coding conventions

| Topic | Convention |
|---|---|
| TS | `strict`, no `any`, no non-null `!` on API data. Types come from `packages/api` |
| Money | `Paise` branded number type in `core`; `formatInr(paise)` → `₹1,23,456.78` with Indian grouping (own formatter, not dependent on Hermes `Intl`) |
| Time | All display in IST via `core` (`formatIst`, `istDay`). Date filters are `yyyy-MM-dd` IST days |
| Errors | One `ApiProblem` type `{status, code, detail}`; screens switch on `code` |
| Query keys | One factory per resource in `src/features/*/keys.ts` |
| Kotlin | Coroutines; no Android imports in `sync-core`; results as sealed classes, not exceptions, across the bridge |
| Bridge | Every bridge function returns plain JSON-able objects; errors are `{code, message}` |
| Config | `EXPO_PUBLIC_API_BASE`, `EXPO_PUBLIC_GOOGLE_WEB_CLIENT_ID`, `EXPO_PUBLIC_PASSWORD_LOGIN` (dev only). No secrets in the app: the web client id is public |
| Package | `in.moonman.hishaab` (matches the Android OAuth client) |

### 2.5 Commands

| What | Command |
|---|---|
| Install | `pnpm install` (repo root) |
| Regenerate API client | `pnpm api:generate` (reads `hishaab-backend/openapi/openapi.json`) |
| Contract drift check | `pnpm api:check` (fails if the generated client differs from what is committed) |
| JS tests | `pnpm --filter mobile test` and `pnpm --filter core test` |
| Kotlin logic tests | `cd apps/mobile/sync-core && ./gradlew test` (JDK only; Gradle toolchain 17) |
| Run JS against a dev build | `pnpm --filter mobile start` (phone has the dev client installed) |
| Reach the laptop backend from the phone | `adb reverse tcp:8080 tcp:8080`, then API base `http://localhost:8080` |
| Phone logs | `adb logcat -s HishaabSync:* ReactNativeJS:*` |
| Cloud builds | `eas build -p android --profile development` / `preview` / `production` |

### 2.6 Global Definition of Done

A spec is `DONE` only when:
- every AC has a passing test, or a **(device)** check recorded in §3,
- `pnpm test`, `pnpm api:check` and `sync-core ./gradlew test` pass,
- TypeScript compiles with no errors,
- no body or token appears in logs (H-3) for the code paths touched,
- §3 and §6 of this file are updated.

---

## 3. Status tracker

Status: `TODO` · `IN PROGRESS` · `DONE` · `BLOCKED (reason)`

| Phase | Spec | Title | Depends on | Status |
|---|---|---|---|---|
| 0 Foundation | SPEC-M000 | Monorepo + generated API client + drift check | — | DONE |
| | SPEC-M001 | `core`: money, IST dates, errors, filter object | M000 | DONE |
| | SPEC-M002 | Expo app skeleton, EAS profiles, Android OAuth client | M000 | IN PROGRESS (code done, `eas init` done; OAuth client, keystore backup and device checks AC-M002-1/2 are Ayan's) |
| 1 Sign-in | SPEC-M010 | Sign-in, token storage, single-flight refresh | M001, M002 | IN PROGRESS (code + tests done, compiles in EAS build 28db7642; device check AC-M010-6 is Ayan's) |
| 2 Sync | SPEC-M020 | Sync core (id, sender, read window, batches, next run) | M002 | DONE (laptop tests; first device build comes with M002) |
| | SPEC-M021 | **Upload filter** (on-phone message filter) | M020 | DONE (approved by Ayan 2026-11-28; device run of the vectors pending with the first build) |
| | SPEC-M022 | Sync worker (inbox, upload, WorkManager, status) | M020, M021 | IN PROGRESS (run logic + device API laptop-tested; Android classes compile (EAS build 28db7642); device checks need the M023 bridge) |
| | SPEC-M023 | Bridge + Sync home screen | M010, M022 | IN PROGRESS (bridge + Sync home + dropped/rejected lists done and tested; compiles in EAS build c53aea1e, no warnings; AC-M023-4 device check needs SPEC-M030) |
| 3 Setup | SPEC-M030 | Setup flow (register, permissions, sender picker, battery, backfill) | M023 | IN PROGRESS (seven screens + resume + tests done; device checks AC-M030-4/5 pending) |
| 4 Push | SPEC-M040 | Push notifications | M030 | TODO |
| 5 Screens | SPEC-M050 | App shell, tabs, theme, app lock | M010 | IN PROGRESS (tokens, theme, components, tabs, Settings, app lock done and tested; device check AC-M050-3 pending) |
| | SPEC-M051 | Dashboard | M050 | IN PROGRESS (dashboard view + Home wiring done and tested; device check pending) |
| | SPEC-M052 | Transactions list + filters | M050 | IN PROGRESS (list, paging, sort, chips, filter sheet done and tested; swipe actions move to M053; device check pending) |
| | SPEC-M053 | Transaction detail + edits (split, merge, unmerge) | M052 | IN PROGRESS (detail screen + single-transaction edits done and tested; split, merge, unmerge and swipe actions next) |
| | SPEC-M054 | Review queue | M053 | TODO |
| | SPEC-M055 | Categories, rules, accounts, merchants | M053 | TODO |
| | SPEC-M056 | Investments & instalments | M050 | TODO |
| | SPEC-M057 | Sync status, settings, devices | M023, M050 | TODO |
| 6 Later | SPEC-M060 | Read-only offline cache | M051–M054 | TODO |
| | SPEC-M070 | Chat | backend SPEC-070 | BLOCKED (backend chat not built) |

**Milestone 1 = M000 → M030.** Done when one month of real bank SMS is on the server and the nightly sync has run 7 days in a row with 0 rejected messages and nothing private uploaded. The web app can start after Milestone 1.

---

## 4. Shared contracts

Changing any of these needs a §6 decision and the matching change on the backend.

### 4.1 SMS message id (from backend §4.1)

```
id = lowercase_hex( SHA-256( UTF8( sender + "\n" + body + "\n" + receivedAtMs ) ) )
```
- `sender` = the inbox `address` column, exactly as stored. `body` = the `body` column, exactly as stored. `receivedAtMs` = the `date` column as a decimal string.
- Test vectors: `hishaab-backend/src/test/resources/contract/sms-id-vectors.json`, used by `sync-core` tests.

### 4.2 Sender middle part (from backend decision 2026-11-17)

`middlePart(sender)` = the 3–8 letter middle of an Indian header id, uppercased: `AX-AXISBK-S` → `AXISBK`, `JD-SBIINB` → `SBIINB`. Same rule as backend `SenderIds.middlePart` (`^(?:XX-)?([A-Z]{3,8})(?:-X)?$` on the uppercased sender, where `XX` is the 2-letter operator/circle prefix and `X` the 1-letter suffix). **Phone numbers, short numeric codes and anything else return `null`.** `sync-core` copies the backend's test cases.

### 4.3 Upload filter rules and shared filter vectors

- **Rules file:** `sync-core/src/main/resources/filter-rules.json`, versioned (`"version": n`). Its word lists and patterns are **copied from the backend classifier** (`hishaab-backend/src/main/resources/classify/*.yml`: the OTP, promo, amount, completed-action, future-tense and investment-confirmation fragments) and keep the backend's safety bias (SPEC-M021). The file names its source: `"derivedFrom": "classify/common.yml @ <git sha>"`.
- **Shared vectors:** `hishaab-backend/src/test/resources/contract/sms-filter-vectors.json`. Each vector: `{name, sender, body, expectedDecision: "UPLOAD"|"DROP", expectedReason, backendClass}`. **Synthetic only** (HLD D-25): shapes copied from real messages, every value invented.
- **Two tests read the same file:**
  - `sync-core`: the phone's decision equals `expectedDecision` / `expectedReason`.
  - Backend (task B-1, §7): the backend classifier's class equals `backendClass`, **and** the safety invariant holds: no vector the phone drops is classified by the backend as `TRANSACTION`, `INVESTMENT_CONFIRMATION` or `FAILED_TXN`.
- When the backend classifier changes, the backend test fails until the vectors (and, if needed, the phone rules) are updated. That is the drift check.

### 4.4 Device endpoints (from BACKEND-FOR-ANDROID §6)

| Call | Auth | Used by |
|---|---|---|
| `POST /api/v1/devices {name}` → `{deviceId, deviceToken}` (shown once) | user | Setup (JS), token handed straight to Kotlin |
| `GET /api/v1/device/config` → `{senderAllowlist, scanCron, scanZone, backfillDays, cursorMs}` | device | Worker |
| `POST /api/v1/ingest/sms {messages[1..500]}` → `{accepted[], duplicate[], rejected[{id, reason}], cursorMs}` | device | Worker |
| `PATCH /api/v1/devices/me {fcmToken}` | device | Push (Kotlin) |
| `DELETE /api/v1/devices/{id}` | user | Settings → "Remove this phone" |

A device token gets 403 on everything else and 401 once revoked.

### 4.5 User tokens (from BACKEND-FOR-ANDROID §3)

`POST /auth/mobile/google {idToken}` → `{accessToken (15 min), accessTokenExpiresAt, refreshToken (hrt_…), refreshTokenExpiresAt}`. `POST /auth/refresh {refreshToken}` → new pair; **each refresh token works once**; reuse → 401 `REFRESH_TOKEN_REUSED` and the whole chain is revoked. `POST /auth/logout {refreshToken}`. The ID token must be requested with the **web** client id as server client id.

### 4.6 Error codes the app branches on

| Code | Where | App does |
|---|---|---|
| `INVALID_ID_TOKEN` (401), `ACCOUNT_NOT_ALLOWED` (403) | sign-in | Show the reason; stay on sign-in |
| `REFRESH_TOKEN_REUSED`, `INVALID_REFRESH_TOKEN` (401) | refresh | Clear user tokens; go to sign-in (sync keeps running) |
| 401 with a device token | worker | State `NEEDS_SETUP`; stop; Sync home says "This phone was removed" |
| `HASH_MISMATCH` | ingest | Loud error: it means an id bug. Stop the run |
| `SENDER_NOT_ALLOWED`, `INVALID_MESSAGE` | ingest | Record in the rejected list; never retry |
| `EMPTY_BATCH`, `BATCH_TOO_LARGE` (400) | ingest | Bug: loud error |
| `REVIEW_STALE`, `REVIEW_NOT_OPEN` (409), any other 409 | edits | Refetch, show "This changed, here is the latest" |
| `SPLIT_SUM_MISMATCH`, `MERGE_MISMATCH`, `SPLIT_PART`, `MERGE_NOT_ALLOWED` | edits | Inline message on the form |
| `SCAN_RUNNING` (409) | Run scan now | Show "A scan is already running" and poll |
| 429 | any | Wait `Retry-After` |

### 4.7 Bridge API (`modules/hishaab-sync/src/index.ts`)

```ts
configure(opts: { apiBase: string; deviceToken: string; deviceId: string }): Promise<void>
isConfigured(): Promise<boolean>
checkDevice(): Promise<{ backfillDays; senderAllowlist; cursorMs }> // GET /device/config from Kotlin; 401 → clears the device, throws DEVICE_REVOKED
clearDevice(): Promise<void>                                   // after "Remove this phone" or a 401
checkPermissions(): Promise<{ sms: PermState; notifications: PermState; batteryExempt: boolean }>
requestSmsPermission(): Promise<PermState>                     // 'granted' | 'denied' | 'blocked'
requestNotificationPermission(): Promise<PermState>            // POST_NOTIFICATIONS (Android 13+)
openBatterySettings(): Promise<void>
openAppSettings(): Promise<void>
setSecureScreen(on: boolean): Promise<void>                    // FLAG_SECURE while the app lock is on (R-M050-3)
listSenders(days: number): Promise<SenderSummary[]>             // {middlePart, rawSenders[], count, lastAtMs, sample}
getTickedSenders(): Promise<string[]>
setTickedSenders(middleParts: string[]): Promise<void>
previewUpload(days: number, tickedSenders?: string[]): Promise<FilterPreview> // counts per decision/reason, no upload; tickedSenders = an unsaved selection (SPEC-M030 step 4)
syncNow(): Promise<void>                                        // enqueues a run; progress via events
ensureScheduled(): Promise<{ nextRunAtMs: number }>
getStatus(): Promise<SyncStatus>
getRejected(): Promise<RejectedItem[]>                           // last 50: {id, sender, receivedAtMs, reason}
getDropped(days: number): Promise<DroppedItem[]>                 // local only: {sender, receivedAtMs, reason, sample}
updateFcmToken(token: string): Promise<void>
googleIdToken(webClientId: string): Promise<{ idToken: string }> // errors: CANCELLED | NO_CREDENTIAL | CONFIG_ERROR
addStatusListener(cb: (s: SyncStatus) => void): Subscription
```

`SyncStatus = { state: 'NEEDS_SETUP'|'IDLE'|'RUNNING'|'RETRYING'|'FAILED', lastRunAtMs, lastSuccessAtMs, nextRunAtMs, lastError?: {code, at}, lastRun?: RunCounts, filterVersion }` and `RunCounts = { read, dropped: Record<DropReason, number>, uploaded, accepted, duplicate, rejected, batches, batchesDone }` (`batchesDone` is saved after every batch while `RUNNING`, for the backfill progress).

---

## 5. Specs

---

### SPEC-M000 — Monorepo + generated API client + drift check

**Goal:** One repo where the backend contract becomes a typed client the app (and later the web) builds against. Any backend change that breaks the app is a type error. HLD D-17.

**Depends on:** —

**Scope**
- pnpm workspace at the repo root: `apps/*`, `packages/*`. `hishaab-backend/` stays a Maven project, not a pnpm package.
- `packages/api`: Orval config reading `hishaab-backend/openapi/openapi.json`; output = types, fetch functions and TanStack Query hooks; one **mutator** (`customFetch`) that each app provides (web: cookie + XSRF; mobile: bearer + refresh, SPEC-M010).
- Scripts: `api:generate`, `api:check`.

**Rules**
- R-M000-1 Generated files are committed and never edited by hand (H-12).
- R-M000-2 Function names come from the backend `operationId`s (`listTransactions`, `resolveReviewItem`, …).
- R-M000-3 `api:check` regenerates into a temp folder and fails if it differs from the committed output.
- R-M000-4 The client has no base URL baked in; the mutator adds it.

**Acceptance criteria**
- AC-M000-1 `pnpm api:generate` on a clean checkout produces a client exposing `listTransactions`, `getSummary`, `ingestSms`… with types for `TransactionItem` and `Summary`.
- AC-M000-2 Removing a field from a backend response record and regenerating makes `api:check` fail until the new output is committed.
- AC-M000-3 A TS file using a removed field fails `tsc`.

**Tasks**
- [x] Root `package.json`, `pnpm-workspace.yaml`, `.gitignore` (no `.npmrc`: pnpm 11 reads its settings from `pnpm-workspace.yaml`)
- [x] `packages/api` with Orval config (`scripts/api.mjs`) + mutator interface (`setApiFetcher`)
- [x] `api:generate`, `api:check` scripts; tests in `packages/api/test/api.test.mjs` (AC-M000-1..3)

---

### SPEC-M001 — `core`: money, IST dates, errors, filter object

**Goal:** One place for the formatting and rules every screen (mobile and web) shares. HLD §6.1.

**Depends on:** M000

**Rules**
- R-M001-1 `formatInr(paise, {sign?, decimals?})`: Indian grouping (`₹1,23,45,678.90`), minus sign for negatives, never via floats beyond the final string. Implemented by hand (no reliance on Hermes `Intl`).
- R-M001-2 `parseInrInput(text)` → paise or error, for amount fields (`450`, `450.5`, `1,234.50`); more than 2 decimals → error.
- R-M001-3 Times: `formatIst(isoString)` for display; `istToday()`, `istMonthRange(date)`; date params as `yyyy-MM-dd` IST.
- R-M001-4 `ApiProblem` parser: any non-2xx with `application/problem+json` → `{status, code, detail}`; other bodies → `code = HTTP_<status>`.
- R-M001-5 `TxnFilter` object uses **exactly** the backend parameter names (`from to direction kind accountId categoryId merchantId minPaise maxPaise channel source categorySource q status sort`) and `toQuery(filter)` writes multi-values as repeated params.

**Acceptance criteria**
- AC-M001-1 `formatInr(12345678)` = `₹1,23,456.78`; `formatInr(-45000)` = `-₹450.00`; `formatInr(5)` = `₹0.05`.
- AC-M001-2 `parseInrInput("1,234.5")` = 123450; `"12.345"` → error.
- AC-M001-3 `formatIst("2026-11-17T16:12:00Z")` shows 21:42 on 17 Nov.
- AC-M001-4 A 409 problem body with `code: "REVIEW_STALE"` parses to that code.
- AC-M001-5 `toQuery({kind:['SPEND','INCOME'], from:'2026-11-01'})` = `kind=SPEND&kind=INCOME&from=2026-11-01`.

**Tasks**
- [x] `packages/core` + tests (Node test runner, see §6 2026-11-26 M001)
- [x] money, time, problem, filter modules + tests

---

### SPEC-M002 — Expo app skeleton, EAS profiles, Android OAuth client

**Goal:** A dev build of the app installs on Ayan's phone and reaches the local backend.

**Depends on:** M000

**Scope**
- `apps/mobile` with Expo Router, TypeScript strict, `app.config.ts` (`android.package = in.moonman.hishaab`, name "Hishaab").
- Empty Expo module `modules/hishaab-sync` with one function `ping()`; `sync-core` Gradle project with one passing test.
- `eas.json`: `development` (dev client, internal distribution, cleartext HTTP allowed **only to `localhost`**), `preview` and `production` (`buildType: apk`, API base `https://api.hishaab.moonman.in`, no cleartext).
- Ayan: run `eas credentials`, read the SHA-1, create the **Android OAuth client** (package + SHA-1) in the same Google Cloud project as the web client. Back up the keystore (`eas credentials` → download).

**Rules**
- R-M002-1 Release builds allow HTTPS only. Dev builds allow cleartext to `localhost` only (used with `adb reverse`).
- R-M002-2 All builds are signed with the one EAS-managed key whose SHA-1 is registered. A build signed by any other key cannot sign in with Google.
- R-M002-3 No secrets in `app.config.ts` or the repo.

**Acceptance criteria**
- AC-M002-1 **(device)** The development build installs; JS reloads on save; `ping()` returns from Kotlin.
- AC-M002-2 **(device)** With `adb reverse tcp:8080 tcp:8080`, the app shows `/actuator/health` = UP from the laptop backend.
- AC-M002-3 `sync-core ./gradlew test` runs on the laptop with no Android SDK installed.

**Tasks**
- [x] Create app + module (`ping()`) + sync-core (Gradle wrapper 9.9.2, Kotlin 2.2.21)
- [x] `eas.json`, network security config per profile (config plugin in `app.config.ts`, checked with `expo prebuild`)
- [x] `eas init` (Ayan, 2026-11-27); project id set by hand in `app.config.ts` `extra.eas.projectId` (EAS cannot write to a dynamic config)
- [ ] Android OAuth client (Ayan) + keystore backup (Ayan)
- [ ] Device checks AC-M002-1, AC-M002-2 (Ayan): `eas build -p android --profile development`, install, `adb reverse tcp:8080 tcp:8080` and `adb reverse tcp:8081 tcp:8081`, `pnpm --filter mobile start`

---

### SPEC-M010 — Sign-in, token storage, single-flight refresh

**Goal:** You sign in with Google once; the app keeps you signed in safely. BACKEND-FOR-ANDROID §3.

**Depends on:** M001, M002

**Scope**
- Kotlin: `googleIdToken(webClientId)` via Credential Manager (`GetGoogleIdOption`, `filterByAuthorizedAccounts=false`, `serverClientId = web client id`).
- JS: sign-in screen; token store (one JSON entry in `expo-secure-store`); the mobile mutator for `packages/api`; `GET /auth/me` on start.
- Dev only: password login (HTTP Basic) behind `EXPO_PUBLIC_PASSWORD_LOGIN=true`; credentials kept **in memory only**.

**Rules**
- R-M010-1 After `POST /auth/mobile/google`, the token pair is written to secure storage **before** the first API call uses it (H-11).
- R-M010-2 Refresh is **single-flight**: one shared promise; every request that needs a fresh token awaits it. The new pair is saved before the promise resolves.
- R-M010-3 Refresh happens when the access token is within 60 s of `accessTokenExpiresAt`, or after a 401 on a request that used a bearer token. A request is retried **once** after a refresh.
- R-M010-4 `REFRESH_TOKEN_REUSED` / `INVALID_REFRESH_TOKEN` / an expired refresh token → clear user tokens and show sign-in. This never touches the device token: sync keeps running.
- R-M010-5 Sign out: `POST /auth/logout {refreshToken}` (best effort), clear tokens, clear the query cache.
- R-M010-6 Password login is not compiled into `preview`/`production` builds (flag false), and the password is never written to storage.
- R-M010-7 Credential Manager errors map to `CANCELLED` (stay quietly), `NO_CREDENTIAL` ("Add a Google account on this phone"), `CONFIG_ERROR` ("App's Google setup is wrong: check package name, SHA-1 and project", R-M002-2).

**Acceptance criteria**
- AC-M010-1 Given a valid exchange response, tokens are stored, then `/auth/me` is called with `Bearer <accessToken>`.
- AC-M010-2 Given an access token 30 s from expiry, the next request refreshes first and uses the new token.
- AC-M010-3 Given two requests failing with 401 at the same time, exactly **one** `/auth/refresh` call is made and both requests are retried with the new token.
- AC-M010-4 Given refresh returns `REFRESH_TOKEN_REUSED`, tokens are cleared and the sign-in screen shows; the sync module's `clearDevice` is **not** called.
- AC-M010-5 Given the app is killed after the refresh response but before use, on restart the stored pair is the **new** one (write-before-resolve, tested with a fake store).
- AC-M010-6 **(device)** Real Google sign-in on the phone returns to the app signed in as `HISHAAB_ALLOWED_EMAIL`; another Google account shows `ACCOUNT_NOT_ALLOWED`.

**Tests:** `tokenStore.test.ts`, `refresh.test.ts` (fake clock + fake fetch), `signIn.test.tsx`.

**Out of scope:** biometric lock (M050).

**Tasks**
- [x] Kotlin `GoogleSignIn` + bridge function (`auth/GoogleSignIn.kt`, `googleIdToken`; compiles)
- [x] Token store + mutator + single-flight refresh + tests (`src/auth/tokens.ts`, `session.ts`; `test/auth/*`: 26 tests)
- [x] Sign-in screen, dev password login (`app/sign-in.tsx`, `src/auth/SignInView.tsx`, `AuthProvider.tsx`)
- [ ] Device check AC-M010-6 (needs the Android OAuth client)

---

### SPEC-M020 — Sync core (pure Kotlin)

**Goal:** All the sync decisions that can be wrong in subtle ways live in pure, laptop-tested code.

**Depends on:** M002

**Scope** — in `sync-core`:
```kotlin
object SmsId { fun of(sender: String, body: String, receivedAtMs: Long): String }
object SenderIds { fun middlePart(sender: String): String? }
data class InboxSms(val sender: String, val body: String, val receivedAtMs: Long)
object ReadWindow { fun start(nowMs: Long, serverCursorMs: Long?, scannedThroughMs: Long?, backfillDays: Int,
                              rulesChangedSinceLastRun: Boolean): Long }
object BatchPlanner { fun batches(msgs: List<InboxSms>, size: Int = 100): List<List<InboxSms>> }
object NextRun { fun after(nowMs: Long, springCron: String, zone: String): Long }
```

**Rules**
- R-M020-1 `SmsId` follows §4.1 exactly; bytes are UTF-8 of the untouched strings.
- R-M020-2 `SenderIds.middlePart` follows §4.2; returns `null` for phone numbers (`+919876543210`, `09876543210`), short codes (`56767`) and anything without a 3–8 letter middle.
- R-M020-3 **Read window start:**
  - First run (`serverCursorMs == null` and `scannedThroughMs == null`) or `rulesChangedSinceLastRun` → `now − backfillDays`.
  - Otherwise → `max(serverCursorMs ?: 0, scannedThroughMs ?: 0) − OVERLAP`, where `OVERLAP` = 48 h (late SMS can carry an older date, BACKEND-FOR-ANDROID §6).
  - Never later than `now`, never earlier than `now − backfillDays` unless it is the first run.
- R-M020-4 `scannedThroughMs` is the newest inbox date the phone has **evaluated** in a run where **every batch succeeded**. It lets the window move forward when the newest messages were all dropped (the server cursor only moves on uploads).
- R-M020-5 `BatchPlanner` sorts by `receivedAtMs` ascending (ties: by id) and cuts batches of 100 (server max 500).
- R-M020-6 `NextRun` parses the **Spring 6-field** cron (`sec min hour dom mon dow`, e.g. `0 0 22 * * *`) with cron-utils' Spring definition, in `scanZone`, and returns the next fire time strictly after `now`. An invalid cron → error result; the caller falls back to 22:00 `Asia/Kolkata` and reports `INVALID_CRON`.

**Acceptance criteria**
- AC-M020-1 Every vector in `sms-id-vectors.json` gives the expected id.
- AC-M020-2 A body with a trailing space and `\r\n` gives a different id from the trimmed body (nothing is normalised).
- AC-M020-3 `middlePart`: `AX-AXISBK-S` → `AXISBK`, `JD-SBIINB` → `SBIINB`, `VM-SBIUPI-T` → `SBIUPI`, `+919876543210` → null, `56767` → null.
- AC-M020-4 First run, backfill 31 → start = now − 31 days.
- AC-M020-5 Server cursor 10 Nov 20:00, scannedThrough 12 Nov 22:00 → start = 10 Nov 22:00 (12 Nov − 48 h).
- AC-M020-6 Rules version changed since the last run → start = now − backfillDays.
- AC-M020-7 250 messages in random order → 3 batches (100, 100, 50), all ascending by time.
- AC-M020-8 `0 0 22 * * *` in `Asia/Kolkata` at 21:59 IST → 22:00 same day; at 22:00:00 → 22:00 next day. `bad` → `INVALID_CRON`.

**Tests:** `SmsIdTest`, `SenderIdsTest`, `ReadWindowTest`, `BatchPlannerTest`, `NextRunTest`.

**Tasks**
- [x] Copy `sms-id-vectors.json` into the test classpath (Gradle copies it from `hishaab-backend/…/contract/`, never duplicates it)
- [x] The five objects + tests (`./gradlew test`: 44 tests incl. M002)

---

### SPEC-M021 — Upload filter (on-phone message filter)

**Goal:** The phone decides, message by message, what may leave the phone. Only bank and fund-house messages that can matter for money are uploaded; OTPs, promotions, personal texts and noise stay on the phone. Uses **simple keyword rules plus the same rules the backend classifier uses** (backend SPEC-012), with the same safety bias, so the phone never drops what the backend would count. HLD §5.1, §7.2; backend Q-8.

**Depends on:** M020

**Scope** — in `sync-core`:
```kotlin
enum class Decision { UPLOAD, DROP }
enum class DropReason { NOT_A_SENDER_ID, NOT_TICKED, NOT_ON_SERVER_ALLOWLIST, OTP, PROMO, NO_MONEY, INVALID }
data class FilterResult(val decision: Decision, val reason: DropReason?, val rule: String?)   // rule = which rule fired
class UploadFilter(rules: FilterRules, tickedSenders: Set<String>, serverAllowlist: List<String>) {
  fun decide(sms: InboxSms): FilterResult
}
```

**The filter, in order (first DROP wins; reaching the end = UPLOAD)**

| Step | Check | Drop reason |
|---|---|---|
| F1 | `SenderIds.middlePart(sender)` is null (phone numbers, short codes, e-mail gateways) | `NOT_A_SENDER_ID` |
| F2 | Middle part is not in your **ticked senders** (SPEC-M030), compared uppercase | `NOT_TICKED` |
| F3 | The server allowlist is not `["*"]` and the middle part is not in it | `NOT_ON_SERVER_ALLOWLIST` |
| F4 | Body over 10 000 chars or contains a NUL character (the server would reject it) | `INVALID` |
| F5 | **OTP / secret code:** OTP wording **and** a 4–8 digit code, and **no completed money movement** (see safety rule) | `OTP` |
| F6 | **Promotion:** the backend's promo rule matches, and no completed money movement, and it is not a statement notice | `PROMO` |
| F7 | **Nothing about money:** no amount pattern **and** no investment-confirmation wording (folio + units/NAV) | `NO_MONEY` |
| — | Otherwise | UPLOAD |

Text is matched on a **copy** that is lowercased with whitespace collapsed (like the backend). The uploaded body is always the untouched original (H-9).

**What the rules contain** (`filter-rules.json`, copied from the backend classifier, §4.3)
- `otpWords`: e.g. `otp`, `one time password`, `one-time password`, `verification code`, `passcode`, `security code`, `login code`, `mpin`, plus the backend's list. `otpCode`: a standalone 4–8 digit number near the wording (backend rule).
- `completedActions`: the backend's past-tense money words (*debited, credited, spent, withdrawn, sent, received, paid, processed, transaction has been done* …).
- `futureGuards`: the backend's not-completed markers (*will be, to be, being, not (be), due, scheduled*).
- `amountPatterns`: the backend's amount fragment (`Rs`, `Rs.`, `INR`, `₹`, `(INR) 1000.00`, SBI's `debited by 28.0` …).
- `promoWords`, `statementWords`, `investmentWords` (`folio`, `units`, `nav`, `allot`): the backend's lists.

**Safety rule (same bias as the backend, decision 2026-11-17):** a message that reports a **completed money movement** (a `completedActions` word plus an amount, not preceded by a `futureGuards` word) is **never** dropped by F5 or F6. So the "Never share your OTP" footer on a real debit SMS keeps that SMS, while "123456 is your OTP for a txn of Rs 500" is dropped (no completed action).

**What is deliberately uploaded even though the backend ignores it:** balance-only alerts, mandate/SIP reminders, failed or declined payments, statement notices that state an amount. They come from senders you ticked, are low-risk, and the backend needs some of them (failed SIP debits, SPEC-046) or may use them after a classifier fix (raw messages are the source for rebuilds). Open question Q-M4.

**Rules**
- R-M021-1 The filter is a **pure function** of the message, the rules file, the ticked senders and the server allowlist. No network, no clock, no randomness.
- R-M021-2 An empty ticked-sender set means **nothing uploads** (F2 drops all). The app never uploads "everything" by default.
- R-M021-3 Every decision records the `rule` that fired (e.g. `OTP:code_with_wording`), for the dropped list and tests.
- R-M021-4 `filter-rules.json` carries `version`; changing any list bumps it. A new version makes the next run re-read the whole backfill window (R-M020-3) so newly-allowed messages are not missed.
- R-M021-5 The shared vectors (§4.3) cover at least: pure OTP; OTP with amount but no completed action; debit SMS with an OTP-warning footer (UPLOAD); UPI debit; UPI credit; card spend; credit-card bill paid; fund-house allotment; SIP reminder; failed/declined debit; balance-only alert; promotion; promotion that also reports a credit (UPLOAD); bank notice with no amount (DROP `NO_MONEY`); personal phone number (DROP `NOT_A_SENDER_ID`); unticked bank sender; body with NUL; CRLF line endings; Hindi/mixed-script promo. At least 2 variants per UPLOAD shape (amount formats, spacing, case).
- R-M021-6 **Safety invariant** (checked by both sides of the vectors, task B-1): no vector dropped for its **content** (`OTP`, `PROMO`, `NO_MONEY`) has `backendClass` `TRANSACTION`, `INVESTMENT_CONFIRMATION` or `FAILED_TXN`. Sender and shape drops (`NOT_A_SENDER_ID`, `NOT_TICKED`, `NOT_ON_SERVER_ALLOWLIST`, `INVALID`) may carry any class: they are your choice or a server limit (reworded 2026-11-28, Q-M9). The phone also enforces it for every message, not only the vectors (§6).
- R-M021-7 Dropped messages are never uploaded automatically later. They are listed **on the phone only** (`getDropped`) with sender, date, reason and a short sample, so you can spot a wrong drop.
- R-M021-8 A wrong drop is fixed by changing the rules (new version + vector), never by a hidden toggle. **Q-M6 (answered yes, 2026-12-02):** the dropped list offers "Upload this one anyway" per message, after a confirmation that says the upload is stored forever. It is a one-off: the filter is unchanged and the message is dropped again on the next run. Allowed only for a message evaluated in a fully successful run (phase `IDLE`, date ≤ `scannedThroughMs`, so the server cursor cannot pass an un-uploaded message, H-10), and never for `INVALID` / `NOT_ON_SERVER_ALLOWLIST` (the server would reject them). Each forced upload is recorded on the phone (last 50, no body).

**Acceptance criteria**
- AC-M021-1 Every vector in `sms-filter-vectors.json` gives its `expectedDecision` and `expectedReason`.
- AC-M021-2 `"482913 is your OTP for txn of Rs 500.00 at AMAZON. Do not share."` from a ticked sender → DROP `OTP`.
- AC-M021-3 `"INR 450.00 debited from A/c no. XX1234 … UPI/P2M/432112345678/SWIGGY … Never share your OTP"` → UPLOAD.
- AC-M021-4 `"Rs 499 will be debited on 20-11 for your mandate"` from a ticked sender → UPLOAD (reminder; not dropped by F5/F6/F7).
- AC-M021-5 Ticked set `{AXISBK}`, sender `JD-SBIINB` → DROP `NOT_TICKED`; sender `+919876543210` → DROP `NOT_A_SENDER_ID`.
- AC-M021-6 Ticked set empty → every vector DROPs (R-M021-2).
- AC-M021-7 Server allowlist `["AXISBK"]`, ticked `{AXISBK, SBIINB}`, sender `JD-SBIINB` → DROP `NOT_ON_SERVER_ALLOWLIST`.
- AC-M021-8 `"Get 10% cashback on your card. Shop now!"` → DROP `PROMO`; `"Congrats! Rs 250 cashback credited to A/c XX1234"` → UPLOAD.
- AC-M021-9 `"Your account statement for Oct is ready"` (no amount) → DROP `NO_MONEY`.
- AC-M021-10 The decision never depends on the uploaded body being changed: a body with CRLF is decided on the normalised copy and uploaded byte-identical (id equals `SmsId.of` of the original).

**Tests:** `UploadFilterTest` (parameterised over the shared vectors) and `UploadFilterSafetyTest` (AC-M021-2..10). Backend: `SmsFilterVectorsTest` (task B-1).

**Out of scope:** parsing, categorising, dedup (backend only, HLD D-03).

**Tasks**
- [x] Read the backend `classify/*.yml` and copy the fragments into `filter-rules.json` (record the git sha): generated verbatim, `derivedFrom: classify/common.yml @ 0c7abdb`; `FilterRulesDriftTest` fails if they drift
- [x] `FilterRules` loader + `UploadFilter`
- [x] Write `sms-filter-vectors.json` (synthetic, D-25) in `hishaab-backend/src/test/resources/contract/` (40 vectors)
- [x] Phone tests (`UploadFilterTest`, `UploadFilterSafetyTest`, `FilterRulesDriftTest`); **backend task B-1** done (`classify/internal/SmsFilterVectorsTest`, 42 tests)
- [x] Ayan reviews the vectors before M022 starts (H-2): approved 2026-11-28
- [ ] Device check: run the vectors through the filter on the phone (Android's ICU regex may treat `\d`/`\b` differently from the JVM; see §6)

---

### SPEC-M022 — Sync worker (inbox, upload, WorkManager, status)

**Goal:** A daily run that reads the inbox, filters, uploads in order, survives failures and catches up after missed days. HLD §5.3–5.5, BACKEND-FOR-ANDROID §6.

**Depends on:** M020, M021

**Scope** — Android code in `modules/hishaab-sync`:
- `InboxReader`: `content://sms/inbox`, columns `address, body, date`, `date >= windowStart`, ascending.
- `DeviceApi` (OkHttp): `getConfig()`, `ingest(batch)`, `updateFcmToken()`, with `Authorization: Bearer hdt_…`.
- `SyncWorker` (CoroutineWorker) and `Scheduler`.
- `SecretStore` (device token, device id, API base) and `SyncStateStore` (status, scannedThroughMs, ticked senders, rules version, last 50 rejected).

**A run, step by step**
1. Take the run lock; if another run holds it, exit quietly.
2. If not configured or SMS permission is missing → state `NEEDS_SETUP`, stop (no retry).
3. `GET /device/config`. 401 → `clearDevice()`, `NEEDS_SETUP`, stop.
4. `windowStart = ReadWindow.start(…)`; read the inbox from there.
5. `UploadFilter.decide` each message; count drops by reason.
6. Plan batches of the UPLOAD messages; for each batch in order: `POST /ingest/sms`.
   - 2xx → record accepted/duplicate/rejected; continue.
   - Network error, timeout, 5xx, 429 → stop the run, `Result.retry()` (state `RETRYING`).
   - 401 → as step 3. `HASH_MISMATCH` or 400 → stop, state `FAILED` with the code, no retry.
7. All batches done → `scannedThroughMs = newest evaluated date`, `lastSuccessAt = now`, state `IDLE`.
8. Always: schedule the next daily run (`NextRun` from `scanCron`/`scanZone`).

**Rules**
- R-M022-1 Only one run at a time (unique WorkManager work name `hishaab-sync` with `KEEP`, plus an in-process mutex).
- R-M022-2 The daily run is a **one-time** request with an initial delay to the next fire time and a network constraint, re-enqueued at the end of every run (success or not). `ensureScheduled()` re-creates it if missing (called on app start and after setup).
- R-M022-3 Retry: exponential backoff starting at 30 s; after 5 attempts → state `FAILED`; the next daily run starts fresh.
- R-M022-4 "Sync now" enqueues the same unique work as expedited (falls back to normal when out of quota).
- R-M022-5 The run stops at the first failed batch (H-10). `scannedThroughMs` moves only when every batch succeeded (R-M020-4).
- R-M022-6 Rejected items: stored (last 50: id, sender, date, reason, **no body**), never re-sent automatically; the count shows on Sync home.
- R-M022-7 Logs at INFO: run start/end, counts, codes. Never bodies, tokens or full sender lists (H-3).
- R-M022-8 The run never deletes or changes anything in the SMS inbox (read-only permission only).
- R-M022-9 Status is persisted and emitted to JS on every state change.

**Acceptance criteria** (fake inbox + MockWebServer, JVM tests on the worker logic; device checks marked)
- AC-M022-1 Given 250 uploadable messages, 3 batches are sent oldest first; on success state is `IDLE` and `scannedThroughMs` = the newest date.
- AC-M022-2 Given batch 2 fails with a timeout, batch 3 is **not** sent, `scannedThroughMs` is unchanged, and the work returns retry.
- AC-M022-3 Given the same messages are uploaded twice, the second run reports them as duplicates and nothing else changes.
- AC-M022-4 Given `/device/config` returns 401, the device is cleared and state is `NEEDS_SETUP`; no ingest call is made.
- AC-M022-5 Given a `HASH_MISMATCH` rejection, state is `FAILED` with that code.
- AC-M022-6 Given a rejected `SENDER_NOT_ALLOWED`, it appears in `getRejected()` without a body and the run still ends `IDLE`.
- AC-M022-7 Given the last messages in the window were all dropped, the next run's window starts from `scannedThroughMs − 48 h`, not from the older server cursor.
- AC-M022-8 **(device)** With the phone in airplane mode at the scan time, the run happens after the network returns, and uploads everything since the last success.
- AC-M022-9 **(device)** Two "Sync now" taps in a row start one run.
- AC-M022-10 **(device)** After a reboot, the next daily run is still scheduled.

**Tests:** `SyncRunTest` (the run as a plain class with fake inbox/API/store, so it runs on the JVM), `SchedulerTest`; device checks above.

**Tasks**
- [x] `SyncRun` (pure-ish orchestration behind interfaces) + JVM tests (`SyncRunTest`: AC-M022-1..7, R-M022-1/3/6/7/9)
- [x] DeviceApi (`OkHttpDeviceApi` in sync-core, tested against the JDK's HTTP server), `SyncState` + codec, `RunLock`
- [x] InboxReader, SecretStore (+ `DeviceSecrets`), PrefsSyncStateStore (Android; not compiled yet)
- [x] SyncWorker + Scheduler (Android; not compiled yet)
- [x] First compile of the Android classes: EAS development build 28db7642 (2026-11-28) succeeded, no warnings from our code
- [ ] Device checks AC-M022-8..10 (need the M023 bridge to configure the phone and start runs)

---

### SPEC-M023 — Bridge + Sync home screen

**Goal:** JS can drive the worker, and you can see at a glance whether sync is healthy. HLD §6.6 "errors are loud".

**Depends on:** M010, M022

**Scope**
- All §4.7 bridge functions and the status event.
- **Sync home** (the only main screen in Milestone 1): state chip; last success time ("6 h ago"); next run time; last run counts (read, uploaded, accepted, duplicate, rejected, dropped by reason); buttons **Sync now**, **See dropped**, **See rejected**; banner for `FAILED` / `NEEDS_SETUP` / permission lost; sign out.

**Rules**
- R-M023-1 `configure()` is the **only** way the device token reaches Kotlin; JS keeps no copy (H-5).
- R-M023-2 A `FAILED` or `NEEDS_SETUP` state, a missing permission, or no successful sync for more than 36 h shows a red banner with the fix ("Open setup", "Grant permission", "Sync now").
- R-M023-3 The dropped list shows sender, date, reason and a short sample (first 60 chars, digits after the first 2 masked); it is built on the phone and never sent anywhere.
- R-M023-4 Bridge errors come back as `{code, message}`; the screen shows the code.

**Acceptance criteria**
- AC-M023-1 Given status `FAILED` with `HASH_MISMATCH`, the screen shows the red banner with the code (component test with a mocked bridge).
- AC-M023-2 Given last success 40 h ago and state `IDLE`, the banner says sync is late.
- AC-M023-3 Given counts `{uploaded 12, dropped {OTP 3, PROMO 5}}`, the screen shows them.
- AC-M023-4 **(device)** Tapping Sync now changes the chip to Running, then Idle with new counts.

**Tasks**
- [x] Bridge functions + TS types + mock for tests (all §4.7 functions plus `getDeviceId`, `uploadDroppedAnyway`, `getForcedUploads`; JSON shapes in sync-core `BridgeMaps`, JVM-tested)
- [x] Sync home screen + tests (`src/features/sync/*`, `app/index.tsx`, `app/sync/dropped.tsx`, `app/sync/rejected.tsx`; `test/sync/*`)
- [ ] Device check AC-M023-4 (needs SPEC-M030 setup to register the phone)

---

### SPEC-M030 — Setup flow

**Goal:** From a fresh install to a finished one-month backfill, with you choosing exactly what may leave the phone. HLD §5.6, §5.7.

**Depends on:** M023

**Steps (one screen each; progress kept so a restart resumes)**
1. **Register this phone:** name (default = phone model, editable) → `POST /devices` → `configure()`. If already configured and `/device/config` works, skip.
2. **SMS permission:** a screen that says in plain words what is read, what is uploaded and that uploads are permanent; then the system prompt. Handle `granted`, `denied` (ask again), `blocked` (open App info). If the prompt never appears on a sideloaded install, show how to **allow restricted settings** (App info → ⋮ → Allow restricted settings), then retry.
3. **Pick senders:** `listSenders(backfillDays)` grouped by middle part, with count, last date and a short local sample. Senders that look like your banks or fund houses (`AXIS…`, `SBI…`, names with `MF`, `AMC`, `CAMS`, `KFIN`) are **suggested, not ticked**; you tick them. At least one sender must be ticked.
4. **Check what will be uploaded:** `previewUpload(backfillDays)` → "N messages will be uploaded · M stay on the phone (OTP a, promo b, no amount c, not ticked d)", with a list of the N (sender, date, sample). Button: **Upload these** (with "this cannot be undone" text) or **Back**.
5. **Battery:** request "ignore battery optimisation"; for phone makers known to kill background work, show their extra steps (autostart / app launch / background activity). Can be skipped with a warning.
6. **Notifications:** `POST_NOTIFICATIONS` (Android 13+). Can be skipped.
7. **Backfill:** `syncNow()` with live progress (batches done / total), then the result counts and a link to Sync home.

**Rules**
- R-M030-1 Nothing is uploaded before step 4 is confirmed (H-2). The step-3 selection is kept in the setup progress only and previewed with `previewUpload(days, selection)`; it is saved (`setTickedSenders`) only on "Upload these". A sync run with no saved senders stops as `NEEDS_SETUP` (`NO_SENDERS_TICKED`) **before reading the inbox**, so it cannot move the read window (decision 2026-12-02).
- R-M030-2 Ticked senders are stored on the phone (`setTickedSenders`) **and written to the server's `senders.allowlist`** (Q-M2, answered yes): "Upload these" first saves the server list (`PATCH /settings`, which **replaces** it, e.g. `["*"]` → `["AXISBK","SBIINB"]`), and only if that succeeds saves them on the phone; a failure stops on step 4 with its code and nothing is uploaded. Changing them later (re-running setup, or Settings → Senders) shows the same preview first. A newly ticked sender makes the next run re-read the backfill window once (decision 2026-12-02).
- R-M030-3 The sender list and samples never leave the phone.
- R-M030-4 Losing the SMS permission later (revoked in system settings) → state `NEEDS_SETUP`, banner on Sync home, step 2 reopens.
- R-M030-5 Setup can be re-run any time from Settings; it never re-registers the phone unless the device was revoked.

**Acceptance criteria**
- AC-M030-1 Given no ticked sender, "Next" on step 3 is disabled.
- AC-M030-2 Given step 4 is cancelled, `syncNow` is never called (mocked bridge).
- AC-M030-3 Given setup is killed at step 5, reopening the app resumes at step 5.
- AC-M030-4 **(device)** On the real phone: one month of bank SMS uploaded, Sync home shows 0 rejected, and the backend shows transactions for Axis and SBI.
- AC-M030-5 **(device)** Revoking SMS permission in system settings → the next app open shows the permission banner.

**Tasks**
- [x] Seven screens + resume state + tests (`src/features/setup/*`, `app/setup.tsx`, redirect in `app/index.tsx`; `test/setup/*`; sync-core `SyncRunTest` R_M030_*)
- [x] Maker-specific battery guidance (after Q-M1): OnePlus / OPPO / realme (ColorOS family), Xiaomi, Samsung, vivo (`battery.ts`)
- [ ] Device checks AC-M030-4, AC-M030-5 → **Milestone 1**
  - 2026-12-02, OnePlus Nord CE 4 / Android 16, local backend: setup ran end to end and the backfill uploaded 126 SMS dated 2 Nov – 1 Dec (102 parsed, 17 classified, 7 ignored). Server allowlist replaced by the 11 ticked senders (Q-M2). Transactions: Axis savings 84, Axis credit card 13. **SBI: 0 transactions**: only 4 SBI messages in the window (3 balance-only, 1 classified). Still to confirm: Sync home shows 0 rejected; SBI transactions (needs an SBI debit/credit SMS in the window); AC-M030-5.

---

### SPEC-M040 — Push notifications

**Goal:** The daily scan report arrives as a notification. BACKEND-FOR-ANDROID §6 (Push).

**Depends on:** M030

**Scope:** Firebase project for `in.moonman.hishaab`; `google-services.json` supplied to EAS as a file variable (not committed); `expo-notifications` gets the FCM device token; **Kotlin sends it** with `PATCH /devices/me` (that call needs the device token, which only Kotlin has). Backend: `HISHAAB_FIREBASE_CREDENTIALS` set (Ayan).

**Rules**
- R-M040-1 The FCM token is sent after setup and every time it changes (`addPushTokenListener` → `updateFcmToken`).
- R-M040-2 One Android notification channel "Daily scan".
- R-M040-3 A tap opens the app (Dashboard after M051, Sync home before). The push has no data payload today, so it cannot open Review directly (backend gap G3, task B-2).

**Acceptance criteria**
- AC-M040-1 Given a new FCM token, `updateFcmToken` is called once with it (mocked).
- AC-M040-2 **(device)** After a scan on the server, "Hishaab daily scan" arrives on the phone.

**Tasks**
- [ ] Firebase project + EAS file variable (Ayan)
- [ ] Token flow + channel + tests

---

### SPEC-M050 — App shell, tabs, theme, app lock

**Goal:** The frame every screen sits in. HLD §6.2, §6.3.

**Depends on:** M010

**Scope:** `packages/tokens` (dark + light, contrast-checked); bottom tabs **Home · Transactions · Review · More** (Chat added with M070); core components (Card, PillButton, MetricCard, AmountLockup, StatusDot, TxnRow, FilterChips, ReviewCard, CategoryPicker, SyncStatusBar); empty / loading / error states; **biometric lock** (Q-M3).

**Rules**
- R-M050-1 Debit and credit are shown with sign and arrow, never by colour alone.
- R-M050-2 Every screen has designed empty, loading and error states; an error never looks like "no data".
- R-M050-3 App lock: when on, the app asks for fingerprint / screen lock on open and after 5 min in the background; the app's screen is hidden in the recent-apps view (`FLAG_SECURE`). **Q-M3 (answered 2026-12-02): off by default; Home offers it once** ("Turn on" / "Not now"); Settings can change it any time. Turning it on needs one successful check first, so you cannot lock yourself out; a phone with no screen lock is told to set one up.
- R-M050-4 Theme follows the system, with a manual override in Settings.

**Acceptance criteria**
- AC-M050-1 `AmountLockup` renders `-₹450.00` with a down arrow for DR and `+₹450.00` with an up arrow for CR.
- AC-M050-2 A query error renders the error state with a Retry button.
- AC-M050-3 **(device)** With lock on, reopening after 6 min asks for the fingerprint.

**Tasks**
- [x] `packages/tokens`: dark + light, contrast-checked (WCAG AA 4.5:1 for every text-like colour on page, panel and control; `test/tokens.test.ts`)
- [x] Theme provider (system + manual override, saved on the phone), Urbanist embedded, themed `Text` drop-in; all earlier screens moved onto tokens
- [x] Components: Card, MetricCard, PillButton, AmountLockup (AC-M050-1), StatusDot, SyncStatusBar, QueryState (AC-M050-2). TxnRow, FilterChips, ReviewCard and CategoryPicker are built with the specs that first use them (M052, M054, M055)
- [x] Tabs Home · Transactions · Review · More; Sync home moved to More → Sync status; Settings (theme, app lock, run setup again)
- [x] App lock (`LockGate`, `enableAppLock`, `setSecureScreen` bridge call) + tests
- [ ] Device check AC-M050-3

---

### SPEC-M051 — Dashboard

**Goal:** This month at a glance, with nothing that can be misread. BACKEND-FOR-ANDROID §5.1.

**Depends on:** M050

**Calls:** `GET /summary` (current month; `groupBy=category`, and `merchant` for top merchants), `GET /review/count`, `GET /scan-runs/latest`, plus local `getStatus()`.

**Rules**
- R-M051-1 Totals are exactly the summary's fields (H-4): spent, received, refunds, invested, pending (amount + count).
- R-M051-2 Freshness bar on top: "Phone synced 6 h ago · Server scan 5 h ago · 3 need review · SMS only" (`lastSyncAt`, `lastScanAt` may be null → "never").
- R-M051-3 Pending is always shown next to the totals when `pendingCount > 0`.
- R-M051-4 Negative spend (a refund-heavy period) is shown as negative, not hidden.
- R-M051-5 Tapping a category or merchant opens Transactions with that filter.
- R-M051-6 Month switcher (previous months) uses `from`/`to`.
- R-M051-7 **Inflow** (Ayan, 2026-12-04): every confirmed credit in the period except your own money moving (self transfers, card bill payments); shown next to Received (income only). From `GET /summary` `inflowPaise` (backend task B-6).
- R-M051-8 **Current balance** (Ayan, 2026-12-04): per savings account and in total, from `GET /balances` (B-7). Each balance = the newest known balance, either one you set (optional, "Set" on the card) or one printed in a bank SMS, plus the credits and minus the debits after it, counting what the balance check counts (confirmed and pending, plus hidden reversals). An account with neither shows "No balance yet" and is left out of the total, which says so. A date you give means the end of that IST day (never later than now); no date = now.

**Acceptance criteria**
- AC-M051-1 Given a summary fixture, the shown numbers equal its fields (no client sums).
- AC-M051-2 Given `lastScanAt = null`, the bar says "Server scan: never".
- AC-M051-3 Given `pendingCount 2, pendingPaise 124000`, "₹1,240.00 pending review (2)" is shown.

**Tasks**
- [x] Backend task B-5 (Q-M7): primitive response fields are `required` in the contract; client regenerated; AC-M000-3 now expects `number`
- [x] Dashboard view + tests (`src/features/dashboard/DashboardView.tsx`, `test/dashboard/*`): totals, pending, freshness line, review pill, category bars, top 5 merchants, month switcher
- [x] Home wiring: two `GET /summary` queries (`groupBy=category`, `groupBy=merchant`), pull to refresh; the phone's own sync problem bar stays on top when sync is broken
- [x] Inflow metric (R-M051-7) and current balance card with "Set balance" sheet (R-M051-8): `features/dashboard/balances.tsx`, `test/dashboard/balances.test.tsx`
- [ ] Device check: the numbers match the web / Swagger `GET /summary` for this month and last month

---

### SPEC-M052 — Transactions list + filters

**Goal:** Find any transaction fast. BACKEND-FOR-ANDROID §5.2; HLD §6.4.

**Depends on:** M050

**Rules**
- R-M052-1 Filtering, sorting and paging are server-side (`TxnFilter` from `core`, `nextCursor`). A sort change drops the cursor.
- R-M052-2 List grouped by IST day; each row shows merchant (or counterparty), amount lockup, account, category with its source tag (*You / Rule / AI / none*), and a "needs review" mark when `status = PENDING` or `openReviewCount > 0`.
- R-M052-3 Filter sheet covers every backend filter; active filters show as removable chips.
- R-M052-4 Hidden transactions appear only when the status filter asks for them.
- R-M052-6 **Payment type** (Ayan, 2026-12-04): a long press on a row lets you mark how the payment counts, from its direction: a debit is **Debit (spend)** or **Self transfer**, a credit is **Credit (income)** or **Self transfer**. It sets the transaction's `kind` (`SPEND` / `INCOME` / `TRANSFER`) with `PATCH /transactions/{id} {kind}` and never touches the category: kind is how money moved, category is what it was for. A self transfer (e.g. your Axis → SBI) counts as neither spend nor income; rows show "Self transfer". Saving refreshes the list and every summary.
- R-M052-7 The change shows on the row at once (Ayan, 2026-12-04): the row updates before the server answers and goes back if it refuses (the sheet then shows the code); a self transfer row carries a "⇄ Self transfer" badge and its amount loses the debit / credit colour (sign and arrow stay); a bar confirms "Marked as …" with **Undo**.
- R-M052-5 Swipe actions: categorise, add note, hide (each calls the M053 edit). **Built with SPEC-M053** (decision 2026-12-04), because the edits they call are part of it.

**Acceptance criteria**
- AC-M052-1 Scrolling to the end requests the next page with the returned cursor; changing the sort restarts without a cursor.
- AC-M052-2 Applying "Food" + "UPI" sends `categoryId=<food>&channel=UPI`.
- AC-M052-3 A `PENDING` row shows the needs-review mark.

**Tasks**
- [x] Filter helpers: route params → filter, chips, IST day sections, needs-review, page params (`src/features/transactions/filters.ts`)
- [x] `TxnRow` (R-M052-2, AC-M052-3), list screen with cursor paging, sort, chips (AC-M052-1), filter sheet with every backend filter (AC-M052-2, R-M052-3/4); tests in `test/transactions/*`
- [x] Dashboard links open the list with the category / merchant and month (R-M051-5)
- [x] Payment type on long press (R-M052-6): `paymentType.tsx`, tests in `test/transactions/paymentType.test.tsx`
- [x] Visible change: optimistic row update, badge, neutral amount, "Marked as …" bar with Undo (R-M052-7)
- [ ] Swipe actions (with SPEC-M053)
- [ ] Device check: scroll past 50 rows, a dashboard category link, and a filter + sort against Swagger `GET /transactions`

---

### SPEC-M053 — Transaction detail + edits

**Goal:** See the proof behind a transaction and fix it. BACKEND-FOR-ANDROID §5.2–5.3.

**Depends on:** M052

**Rules**
- R-M053-1 Detail shows every evidence message in full (sender, time, body), the change history, the linked transaction, the parent (for a part) or parts (for a split).
- R-M053-2 Edit uses `PATCH` with only the changed fields; category picker offers "Just this one" / "Always for this merchant" (+ "Also fix past ones").
- R-M053-3 Split editor: 2–20 parts; the Save button is disabled until the parts add up exactly (shown live in ₹); a part's own edit button opens the parent's split.
- R-M053-4 Merge: pick another transaction with the same amount and direction; unmerge: tick the messages to move out.
- R-M053-5 Edits update the cache optimistically and roll back on error; a 409 refetches.
- R-M053-6 The detail screen shows the payment type and offers the same choice as R-M052-6 (the swipe actions include it).

**Acceptance criteria**
- AC-M053-1 Split ₹1,000 into 600 + 300 → Save disabled, "₹100 left"; 600 + 400 → enabled.
- AC-M053-2 `SPLIT_PART` from the server opens the parent's split instead.
- AC-M053-3 A failed PATCH restores the previous category in the list.

**Tasks**
- [x] Detail screen: every message in full, history, linked transaction, parent / parts (R-M053-1) — `TransactionDetailView.tsx`, route `app/transaction/[id].tsx`; rows in the list open it
- [x] Single-transaction edits: category with "Just this one" / "Always for this merchant" (+ "Also fix past ones"), note, hide / show, payment type (R-M053-2, R-M053-6); only changed fields are sent
- [x] Optimistic edits with rollback in the detail and every loaded list; a 409 refetches and says so (R-M053-5, AC-M053-3) — `edit.ts`, `test/transactions/edit.test.ts`, `detail.test.tsx`
- [ ] Split editor (R-M053-3, AC-M053-1, AC-M053-2), merge and unmerge (R-M053-4)
- [ ] Swipe actions on list rows (R-M052-5): categorise, add note, hide, payment type

---

### SPEC-M054 — Review queue

**Goal:** Answer every question the backend asks, in a few taps. BACKEND-FOR-ANDROID §5.4.

**Depends on:** M053

**Rules**
- R-M054-1 One card per item, one question each, with the evidence: the raw message (`GET /raw-messages/{id}`) and/or the transaction(s) involved.
- R-M054-2 Answer forms per type exactly as the backend table: `UNPARSED` (Ignore / enter fields), `AMBIGUOUS_MATCH` (Same payment → pick / Keep separate), `UNKNOWN_KIND` (kind + linked transaction when needed), `BALANCE_GAP` and `BALANCE_STALE` (Acknowledge), `INSTALMENT_AMBIGUOUS` (pick / none), `SIP_SCHEDULE_SUGGESTION` (create schedule / link / not an investment), `EMAIL_ONLY`, `ORPHAN_OVERRIDE` (drop / reapply).
- R-M054-3 A reopened item shows `previousAnswer` and `previousAnswerProblem`.
- R-M054-4 **Unknown types** (newer backend) show a generic card with the payload summary and Dismiss only.
- R-M054-5 `LOW_CONFIDENCE`, `UNKNOWN_CATEGORY`: Dismiss only until the backend AI specs ship.
- R-M054-6 409 `REVIEW_STALE` / `REVIEW_NOT_OPEN` → refetch the queue, tell you it changed.
- R-M054-7 Dismissed items can be reopened from a "Done" tab (`status=ALL`).

**Acceptance criteria**
- AC-M054-1 Each known type renders its form from a fixture and sends the exact resolution shape.
- AC-M054-2 A fixture with type `SOMETHING_NEW` renders the generic card with Dismiss.
- AC-M054-3 `MANUAL` fields for `UNPARSED` send `amountPaise` from `parseInrInput`, never a float.

---

### SPEC-M055 — Categories, rules, accounts, merchants

**Goal:** Manage the lists behind categorisation. BACKEND-FOR-ANDROID §5.5–5.6.

**Depends on:** M053

**Rules**
- R-M055-1 Categories: two levels; create, rename, icon/colour, delete with a required "move everything to".
- R-M055-2 Rules: list, create (merchant / person / keyword), priority, delete, "apply to past" with the returned count.
- R-M055-3 Accounts: nickname, card aliases (add/remove), merge into another, balance status chip (`OK GAP STALE`; none for cards).
- R-M055-4 Merchants: search, rename, merchant ↔ person, "always ask", merge.

**Acceptance criteria**
- AC-M055-1 Deleting a category without choosing a target is impossible in the UI.
- AC-M055-2 `CATEGORY_NAME_TAKEN` shows inline on the name field.

---

### SPEC-M056 — Investments & instalments

**Goal:** Add SIPs and other schedules, and see what was paid, is due or was missed. BACKEND-FOR-ANDROID §5.7.

**Depends on:** M050

**Rules**
- R-M056-1 Add/edit form shows the next due dates live from `POST /investments/preview` before saving.
- R-M056-2 Instalment list per investment and an "Upcoming / Missed" view across all (`GET /instalments`).
- R-M056-3 Manual status change and "undo my change" (`{revert: true}`); `statusSource USER` is labelled "set by you".
- R-M056-4 Delete = stop (history kept), said in those words.

**Acceptance criteria**
- AC-M056-1 Changing the schedule day in the form refreshes the preview dates.
- AC-M056-2 Marking an instalment paid then reverting shows the automatic status again.

---

### SPEC-M057 — Sync status, settings, devices

**Goal:** Everything about sync and configuration in one place. BACKEND-FOR-ANDROID §5.8–5.10.

**Depends on:** M023, M050

**Rules**
- R-M057-1 Sync status: phone side (Sync home data) **and** server side (`/scan-runs` with steps and results); "Run server scan now" (`POST /scan-runs`, poll `latest`, handle `SCAN_RUNNING`).
- R-M057-2 Settings: scan time as a time picker that writes a Spring 6-field cron (`0 m h * * *`); changing it reschedules the phone (`ensureScheduled` after the next config read); theme; app lock; senders (opens step 3–4 of setup); backfill days.
- R-M057-3 `PATCH /settings` sends only changed keys.
- R-M057-4 Devices: list; "Remove this phone" = `DELETE /devices/{id}` + `clearDevice()`, with a warning that sync stops.
- R-M057-5 API tokens are not managed from the phone (admin task, web).

**Acceptance criteria**
- AC-M057-1 Picking 21:30 sends `{"scan.cron": "0 30 21 * * *"}`.
- AC-M057-2 `SCAN_RUNNING` shows "already running" and keeps polling.

---

### SPEC-M060 — Read-only offline cache

**Goal:** The last loaded dashboard, transactions and review list are readable without network. HLD §6.7.

**Depends on:** M051–M054

**Rules**
- R-M060-1 TanStack Query persistence to device storage for the dashboard, the first pages of transactions and the review list; edits are disabled offline ("You're offline").
- R-M060-2 An "offline · data from 14:20" chip shows whenever cached data is displayed.
- R-M060-3 Transaction ids change after a backend rebuild, so the cache is dropped when a fetch returns 404 for a cached id, and on sign-out.
- R-M060-4 The cache stores no raw message bodies.

---

### SPEC-M070 — Chat

**BLOCKED** until backend SPEC-070 (`POST /api/v1/chat`, SSE). Will need an SSE approach that works in React Native (HLD O-06). Leave a tab slot only.

---

## 6. Decision log (append-only)

| Date | Spec | Decision | Why | Decided by |
|---|---|---|---|---|
| 2026-11-26 | all | Stack: Expo + RN + TS, Expo Router, TanStack Query, Orval client, one Kotlin Expo module, EAS cloud builds | HLD D-15/D-17; Ayan's laptop does not run Android Studio | Ayan (HLD) / Claude |
| 2026-11-26 | all | Build the **sync-only app first** (Milestone 1 = M000–M030), screens after | Real data must exist before the UI is designed around it | Ayan |
| 2026-11-26 | M020 | Pure sync logic in a plain Kotlin/JVM project (`sync-core`) compiled into the module | Fast laptop tests with only a JDK; no emulator or Android SDK needed | Claude |
| 2026-11-26 | M021 | **The phone filters before upload**, with simple keyword rules plus the backend classifier's own rules and safety bias; enforced by shared vectors read by both sides | The server accepts every sender (`["*"]`, backend Q-8) and keeps uploads forever | Ayan (requirement) / Claude (design) |
| 2026-11-26 | M021 | The phone drops only OTP, promo, no-money, unticked, non-header and invalid messages; reminders, balance alerts, failed payments and amount-bearing statements from ticked senders are uploaded | The phone protects privacy and cuts noise; classification stays on the server (HLD D-03), and raw messages are the base for rebuilds | Claude — confirmed by Ayan 2026-11-28 (Q-M4) |
| 2026-11-26 | M021 | Empty ticked-sender set = upload nothing | Safe default; "everything" is never implied | Claude |
| 2026-11-26 | M020 | Local `scannedThroughMs` (moves only after a fully successful run) plus a 48 h overlap decides where the next read starts; a filter-rules version change re-reads the backfill window | The server cursor moves only on uploads; late SMS carry old dates; newly allowed messages must not be missed | Claude |
| 2026-11-26 | M022 | The upload runs entirely in Kotlin (WorkManager); the device token never returns to JS | The daily run must work when the app is closed; fewer places hold the token | Claude |
| 2026-11-26 | M010 | Google sign-in through Credential Manager in our own Kotlin module, not an RN library | Small code, current Google API, no dependency on a library's support for it | Claude |
| 2026-11-26 | M022 | Kotlin secrets in our own Keystore-backed `SecretStore`, not `EncryptedSharedPreferences` | Avoids depending on androidx security-crypto (deprecation status unclear) | Claude |
| 2026-11-26 | M040 | The FCM token is sent by Kotlin | `PATCH /devices/me` needs the device token | Claude |
| 2026-11-26 | M001 | Own Indian-grouping money formatter | Hermes `Intl` support for `en-IN` grouping is not guaranteed | Claude |
| 2026-11-26 | M000 | No `.npmrc`; pnpm settings (`nodeLinker: hoisted`, `allowBuilds`) live in `pnpm-workspace.yaml` | pnpm 11 reads them there; hoisted is what React Native autolinking and Metro expect | Claude |
| 2026-11-26 | M000 | Orval `tags-split`, react-query + fetch client, `includeHttpResponseReturnType: false`; one `customFetch` mutator that each app installs with `setApiFetcher()` | Calls resolve to the body type; the app's fetcher throws `ApiProblem`; no base URL in the client (R-M000-4) | Claude |
| 2026-11-26 | M000 | TypeScript ~6.0 (what the Expo SDK 58 template pins); `@tanstack/react-query` added at M000 as a dev/peer dependency of `packages/api` | The generated hooks import it, and AC-M000-3 needs `tsc` | Claude |
| 2026-11-26 | M001 | `packages/core` tests run on Node's built-in test runner (`node --test`, native TS type stripping), not Jest | Jest needs a TS transform (`ts-jest` or a Babel preset) that is not in §2.2; Node 24 runs the tests with no new dependency. Jest stays the plan for `apps/mobile` (RNTL) | Claude — **Ayan to confirm** |
| 2026-11-26 | M001 | `TxnFilter` = `Omit<ListTransactionsParams, 'cursor' \| 'limit'>` from the generated client | Exact backend names by construction; a backend rename is a type error | Claude |
| 2026-11-26 | M002 | Required peers of expo-router (`expo-linking`, `expo-constants`, `@expo/metro-runtime`, `react-native-screens`, `react-native-safe-area-context`) count as part of the approved expo-router | expo-router does not run without them | Claude |
| 2026-11-26 | M002 | `app.config.ts` is not in the app's `tsc` set; it is checked by `expo config` / `expo prebuild` | Type-checking it needs `@types/node` (not approved) | Claude |
| 2026-11-26 | M002 | `android.allowBackup = false` | Sync state and the encrypted token blob must not travel in Google backups (H-5) | Claude |
| 2026-11-26 | M002 | Dev cleartext is limited to `localhost`/`127.0.0.1`, so Metro is also reached through `adb reverse tcp:8081 tcp:8081` (`pnpm --filter mobile start` runs with `--localhost`) | R-M002-1; Metro on a LAN IP would need cleartext to that IP | Claude |
| 2026-11-26 | M020 | sync-core: Kotlin 2.2.21 with language/API version 2.2 and JVM target 17 (no toolchain download); kotlinx-serialization-json 1.9.0 (tests only); cron-utils 9.2.1 with `CronType.SPRING53` | Same Kotlin line (2.2.x) Expo compiles the module with; runs on the installed JDK | Claude |
| 2026-11-26 | M020 | `SenderIds.middlePart` copies the backend's actual rule (`^(?:[A-Z0-9]{2}-)?([A-Z]{3,8})(?:-[A-Z])?$` after a Java-whitespace strip), which is slightly wider than the §4.2 text (the prefix may contain digits) | §4.2 says "same rule as backend"; the backend code is the source of truth | Claude |
| 2026-11-26 | M020 | `NextRun` also returns `INVALID_ZONE` for an unknown `scanZone` and falls back like `INVALID_CRON` | A bad zone must not break scheduling | Claude |
| 2026-11-28 | M021 | `filter-rules.json` holds the backend's regexes **verbatim**: all fragments and all 8 classes in the backend check order (not re-written word lists). The phone evaluates them like `RuleBasedClassifier`, so it knows the class the backend would give each message | One source of truth; no hand-copy errors; the drift test compares against `common.yml` itself | Claude — approved by Ayan 2026-11-28 |
| 2026-11-28 | M021 | Hard guard: no content drop (F5–F7) applies when the backend would class the message TRANSACTION, INVESTMENT_CONFIRMATION or FAILED_TXN | Makes R-M021-6 hold for every message, not only the vectors | Claude — approved by Ayan 2026-11-28 |
| 2026-11-28 | M021 | F7 also keeps failed/declined messages without an amount (backend FAILED_TXN) | The backend needs failed payments (SPEC-046); the spec's F7 text alone would drop "Your UPI payment was declined." | Claude — approved by Ayan 2026-11-28 |
| 2026-11-28 | M021 | Phone-only extra wording: OTP (`passcode`, `security code`, `login code`, `auth code`, `mpin`, `one-time pin`, `secret code` + a 4–8 digit code) and promo (`shop now`, `buy now`, `shop more`, `discount`, `voucher`, `coupon code`, `cashback offer`, `N% cashback`), both refused when a completed movement is present | The spec asks for them, and AC-M021-8's "10% cashback… Shop now!" is not a backend PROMO. Without the OTP extras, "Use security code 66120 to approve the payment of Rs 1,500" would be uploaded | Claude — approved by Ayan 2026-11-28 |
| 2026-11-28 | M021 | `FilterResult` has a 4th field `backendClass`; UPLOAD records `rule = "UPLOAD:<class>"` | For the dropped list, tests and logs (R-M021-3) | Claude |
| 2026-11-28 | M021 | Text normalisation spells out Java's `\s` as `[ \t\n\u000B\f\r]`; the copied regexes keep `\d`/`\b` as written | Android's ICU regex can be more Unicode-aware than the JVM. `\s` was easy to pin; `\d`/`\b` are checked on the device instead of rewriting the backend's regexes | Claude |
| 2026-11-28 | M022 | `SyncRun`, `OkHttpDeviceApi`, `SyncState` (+ JSON codec) and `RunLock` live in sync-core (pure JVM); only the inbox, Keystore, prefs, worker and scheduler are Android code | Almost everything that can go wrong is tested on the laptop; the Android classes stay thin | Claude |
| 2026-11-28 | M022 | Device API tested against the JDK's built-in `com.sun.net.httpserver` instead of OkHttp's MockWebServer | Real HTTP with no extra test dependency (H-7) | Claude |
| 2026-11-28 | M022 | OkHttp **4.12.0**, not 5.x; coroutines 1.10.2; WorkManager 2.12.0 | React Native pins OkHttp 4.9.2 with `okhttp-urlconnection`; OkHttp 5 would override RN's copy app-wide. 4.12 stays on RN's major. Coroutines match expo-modules-core | Claude |
| 2026-11-28 | M022 | Two unique works: the daily run `hishaab-sync` (one-time, delayed, re-enqueued with REPLACE as the last action of every run) and "Sync now" `hishaab-sync-now` (expedited, KEEP). The in-process `RunLock` stops them overlapping | A run re-enqueueing itself under its own name with KEEP is ignored (it is still running); REPLACE on one shared name would cancel a pending Sync now | Claude |
| 2026-11-28 | M022 | Ticked senders are stored under their own prefs key and written only by `setTickedSenders`; run saves never write them | A run that started before you changed them could otherwise write the old set back | Claude |
| 2026-11-28 | M022 | Extra error codes in `lastError`: `NOT_CONFIGURED`, `SMS_PERMISSION_MISSING`, `DEVICE_REVOKED` (with `NEEDS_SETUP`), `INTERNAL_ERROR` (unexpected exception: logged by class name only, run marked FAILED, daily run still rescheduled), `TIMEOUT`/`NETWORK`/`HTTP_5xx`/`HTTP_429` (retries) | Sync home can say what to fix (M023); a crash must never stop the daily chain | Claude |
| 2026-11-28 | M022 | 429 is retried with WorkManager's backoff (30 s exponential); `Retry-After` is parsed but not used to delay | WorkManager cannot set a per-attempt delay; the backoff is longer than typical `Retry-After` values after a few tries | Claude |
| 2026-11-28 | M010 | `jest-expo` approved (Q-M8). Its required peers `jest` 30, `@react-native/jest-preset`, `test-renderer`, plus `@jest/globals` (typed test imports, so tests type-check without `@types/jest`) count as part of it. Mobile tests live in `apps/mobile/test/` and are in the app's `tsc` set | Approved by Ayan; peers are required by jest-expo / RNTL 14 | Ayan / Claude |
| 2026-11-28 | M010 | `Session` is the mobile `ApiFetcher`: adds base URL + bearer; refreshes when < 60 s are left or after a 401 (joining one shared refresh); retries once; a second 401 is returned as an error, not refreshed again. A network error during refresh keeps you signed in (code `NETWORK`); only a 401 / `REFRESH_TOKEN_REUSED` / `INVALID_REFRESH_TOKEN` / expired refresh token signs you out. Calls while signed out fail with `NOT_SIGNED_IN` without a request | R-M010-1..5; being offline must not sign you out | Claude |
| 2026-11-28 | M010 | Signed in but the server unreachable at start = signed in with `me: null`, shown as "can't confirm who" (H-13), not signed out | Being offline is not a reason to lose the session | Claude |
| 2026-11-28 | M010 | Credential Manager libraries: `androidx.credentials` 1.6.0, `credentials-play-services-auth` 1.6.0, `googleid` **1.2.0** (1.2.1 was tried: its classes carry Kotlin 2.4 metadata despite a POM naming stdlib 1.8, and the first EAS compile failed on it; check the class `kotlin.Metadata mv`, not the POM). Any other `GetCredentialException` maps to `CONFIG_ERROR` with the exception type (a constant) in the message | Built with Kotlin ≤ 2.1 (readable by the app's 2.2 compiler); a SHA-1/package mismatch surfaces as a generic credential error | Claude |
| 2026-11-28 | M010 | The Google **web client id** is in `eas.json` (all profiles) and in the gitignored `apps/mobile/.env` for the local dev server. Copied from the root `.env` key `HISHAAB_GOOGLE_WEB_CLIENT_ID`; the client secret was not read | Public identifier, inside the APK anyway (GOOGLE-SIGN-IN.md: only the secret and keystore are private). A dev build loads its JS from Metro, which reads `.env`, not `eas.json` | Claude |
| 2026-11-28 | M002 | EAS profiles extend a `base` profile pinning `node: 24.13.0` and `pnpm: 11.17.0` | The first EAS build failed in Install dependencies: the root `engines.node >= 24` (strict) vs the builder's default Node 22 | Claude |
| 2026-11-28 | M002 | The bridge entry class is `moonman.hishaab.sync.HishaabSyncModule` (not under `in.moonman.hishaab.sync` as in §2.3); every other Kotlin package keeps `in.moonman.hishaab…`. The app id stays `in.moonman.hishaab` | Expo autolinking writes the module class name verbatim into generated Kotlin (`ExpoModulesPackageList.kt`) without escaping keywords, so `in.` failed the third EAS build. Prebuild does escape the app's own package (writes it with backticks around `in`), so only this class had to move | Claude |
| 2026-12-02 | M023 | "Upload this one anyway" (Q-M6): one message at a time, after a "stored forever" confirmation; only when phase is `IDLE` and the message date ≤ `scannedThroughMs`; never for `INVALID` / `NOT_ON_SERVER_ALLOWLIST`; records kept on the phone (`ForcedUpload`, sync-core, JVM-tested) | An out-of-order single upload moves the server cursor; limiting it to already-covered messages keeps H-10. Rejected-by-design drops would only produce a rejection | Ayan (yes) / Claude (limits) |
| 2026-12-02 | M023 | Sample masking (R-M023-3): whitespace collapsed, first 60 characters, every digit after the first two in the sample replaced by `•` | One rule for the dropped list, the sender picker and the preview; account numbers, codes and amounts are unreadable at a glance | Claude |
| 2026-12-02 | M023 | Sender list order: suggested (bank / fund house look) first, then by count, then newest. `suggested` is computed in sync-core (`AXIS…`, `SBI…`, contains `MF`/`AMC`/`CAMS`/`KFIN`) and never ticks anything | SPEC-M030 step 3 needs it; tested on the JVM | Claude |
| 2026-12-02 | M023 | Previews and the dropped list use the server allowlist `["*"]` (today's backend value); a real run uses the live `/device/config` allowlist | A stricter live allowlist can only drop more, never upload more | Claude |
| 2026-12-02 | M023 | Sync home shows the code of a failed bridge action ("Last action failed: CODE"), not only failures to read status | R-M023-4, H-13 | Claude |
| 2026-12-02 | M023 | Sync home is the signed-in home; the M002 bring-up checks moved to a Diagnostics screen; `/setup` is a placeholder until SPEC-M030 | Milestone 1 has Sync home as its only main screen | Claude |
| 2026-12-02 | M023 | `configure` accepts only an `https://` API base (or `http://localhost` / `127.0.0.1` in development) and an `hdt_` token, and moves `NEEDS_SETUP` to `IDLE`; `clearDevice` records `DEVICE_REMOVED` | R-M002-1; the banner can tell "removed" from "never set up" | Claude |
| 2026-12-02 | M023 | Regexes in sync-core and `filter-rules.json` must also compile on Android (ICU): no bare `{` / `}` except quantifiers. Enforced by `AndroidRegexCompatTest` | Found on the device: an unescaped `}}` in `FRAGMENT_REF` passed every JVM test but made every bridge call that loads the rules fail with `ERR_UNEXPECTED` | Claude |
| 2026-12-02 | M030 | A sync run with no ticked senders stops as `NEEDS_SETUP` / `NO_SENDERS_TICKED` before reading the inbox and leaves `scannedThroughMs` unchanged (was: read, drop everything as `NOT_TICKED`, and move the window) | Found while planning setup: the daily run scheduled by `configure()` could run before step 4, move the window to "now", and the backfill would then read only 48 h, missing the month | Ayan (yes) / Claude |
| 2026-12-02 | M030 | A sender ticked since the last fully successful run makes the next run re-read the backfill window once (`SyncState.tickedAtLastSuccess`, like a rules-version change). Null (state saved before this) = re-read once | Otherwise a sender added later only uploads its last ~48 h. Messages still pass the filter; re-sent ones come back as duplicates | Ayan (yes) / Claude |
| 2026-12-02 | M030 | Q-M2: "Upload these" replaces the server `senders.allowlist` with exactly the ticked senders, before saving them on the phone; a failed save blocks the step | Second safety layer on the server; one list for all phones, so this phone's selection is the list | Ayan (yes) |
| 2026-12-02 | M030 | Setup progress (`hishaab.setup.v1`: step + unsaved selection) is kept in `expo-secure-store`; the app opens setup until it is `done`. Resume never goes past a fact that is no longer true (not registered → 1, SMS off → 2, no saved senders → 3); a finished setup re-run starts at step 3 | AC-M030-3, R-M030-4, R-M030-5 | Claude |
| 2026-12-02 | M030 | Step 1 checks the registration with a new bridge call `checkDevice()` (`GET /device/config` from Kotlin, returns only non-secret fields); `DEVICE_REVOKED` → register again; any other error stops setup with its code | The device token stays in Kotlin (H-5); the backfill days come from the server | Claude |
| 2026-12-02 | M030 | Backfill progress: the run saves its state after every successful batch (`RunCounts.batchesDone`, phase still `RUNNING`); step 7 only counts the run whose `lastRunAtMs` is after it pressed start | SPEC-M030 step 7 "batches done / total"; the read window still moves only at the end (H-10) | Claude |
| 2026-12-02 | M030 | New bridge call `requestNotificationPermission()` and `POST_NOTIFICATIONS` in the module manifest | Step 6 (Android 13+); needed again by SPEC-M040 | Claude |
| 2026-12-02 | M050 | Icons: `@expo/vector-icons` Material Icons (filled on the active tab). Font: Urbanist from `@expo-google-fonts/urbanist`, embedded by the `expo-font` config plugin (no runtime loading); a font weight maps to its own Urbanist file because Android does not pick weights from one family name | HLD §6.2; new dependencies approved by Ayan | Ayan / Claude |
| 2026-12-02 | M050 | Token values: dark page `#0B0B0C`, panel white @ 9%, gold `#F2C14E`, credit `#4ADE80`, debit `#FF7A7A`; light page `#F7F6F2`, panel black @ 4%, gold `#7A5600`, credit `#11682F`, debit `#B3261E`. Every text-like colour ≥ 4.5:1 on page, panel and control (tested) | HLD §6.2 "exact values are set during visual design"; these are the first values and can change while the test holds | Claude |
| 2026-12-02 | M050 | App lock: on open nothing of the app is rendered until unlocked; a lock after 5 min away covers the app (the open screen is kept). Fingerprint / face with the phone's PIN, pattern or password as fallback | R-M050-3; keeps navigation state across a re-lock | Claude |
| 2026-12-02 | M050 | Preferences (theme, app lock, lock prompt answered) are saved in `expo-secure-store` (`hishaab.prefs.v1`) | Already a dependency; no new storage library | Claude |
| 2026-12-02 | M050 | Sync home moved from `/` to `/sync` (More → Sync status); Home shows the sync freshness bar until the dashboard (M051). The tab layout sends you to sign-in or to unfinished setup | HLD §6.3 navigation | Claude |
| 2026-12-02 | M051 | B-5 / Q-M7: required = primitive fields of response-only records (money totals and counts). Reference fields (dates, lists, objects, enums) stay optional because they can be null; marking them needs a per-field look and is done when a screen needs it | Exactly true for every primitive; no guessing about nullable fields | Ayan (fix backend) / Claude (scope) |
| 2026-12-02 | M051 | The dashboard uses only `GET /summary` (two calls: `groupBy=category`, `groupBy=merchant`). Review count, last scan and mode come from the same response, so `GET /review/count` and `GET /scan-runs/latest` are not called | One source of truth per screen; fewer calls | Claude |
| 2026-12-02 | M051 | No chart library (HLD O-05): category and merchant bars are plain Views; a bar's width is its share of the largest group, and only the server's amounts are printed | No new dependency; nothing a chart could misread. Revisit if a trend chart is wanted | Claude |
| 2026-12-02 | M051 | Tapping a category or merchant opens Transactions with `categoryId` / `merchantId` and the month's `from` / `to` as route params; SPEC-M052 reads them | R-M051-5 | Claude |
| 2026-12-02 | M051 | An optional field in the generated types (`x?: T`) arrives as JSON `null` at runtime, because the backend writes every field. App code tests absence with `== null` / `??`, never `=== undefined`; tests use `null` fixtures for such fields | Found by checking the dashboard against the live backend: a `null` scan time and a `null` category key | Claude |
| 2026-12-04 | M052 | Swipe actions (R-M052-5) are built with SPEC-M053, which adds the edits they call; rows open nothing until the detail screen exists | No half-working gestures; one spec owns the edits | Claude |
| 2026-12-04 | M052 | Paging uses TanStack `useInfiniteQuery` around the generated `listTransactions` (Orval generates no infinite hook here); the query key is the whole filter, so any filter or sort change restarts without a cursor. A row repeated by a later page is shown once | R-M052-1, AC-M052-1 | Claude |
| 2026-12-04 | M052 | The filter sheet is a full-screen modal with every backend filter; amounts are typed in rupees and sent as paise (`parseInrInput`, integer only); merchants are searched on the server (2 letters or more); no status ticked = the backend default (hidden left out) | R-M052-3, R-M052-4, H-1 | Claude |
| 2026-12-04 | M052 | Dashboard links pass `categoryId` / `merchantId`, `from`, `to` and the group's `label` (for the chip only) as route params | R-M051-5: a chip should read "Food", not an id | Claude |
| 2026-12-04 | M052 | Tests that render screens reading the clock pin `Date.now` to the fixtures' time | A Sync home test broke on 2026-12-04 because its fixed fixtures became "late" by the wall clock | Claude |
| 2026-12-04 | M052 | Payment type (R-M052-6): a debit offers Debit (spend) / Self transfer, a credit offers Credit (income) / Self transfer. Not "credit" for a debit: the summary counts spend only as DR + SPEND and income only as CR + INCOME, so a debit marked INCOME would silently drop out of every total. The direction itself comes from the bank SMS and is not edited | Ayan asked for debit / credit / self transfer, separate from the recipient category; this keeps totals truthful | Ayan / Claude |
| 2026-12-04 | M052 | A self transfer is a single-transaction `kind = TRANSFER` (kept by the backend as your edit, survives rebuilds); it does not need the other side to have been uploaded | Your Axis → SBI payment has no SBI credit on the server | Claude |
| 2026-12-04 | all | Jest `testTimeout` 30 s for the mobile app (was 5 s): the first render-heavy test in a file pays for module transforms on a cold cache | Cold runs failed a different first test each time; warm runs always passed | Claude |
| 2026-12-04 | M010 | Dev profile password login needs at least 8 characters (prod stays 16; tests unchecked). Backend `PasswordLoginGuard` | Ayan: a short password for local development | Ayan |
| 2026-12-04 | M051 | Inflow = confirmed credits except TRANSFER and CC_PAYMENT (a card bill payment is your own money moving too). Computed on the server like every total (H-4) | Ayan: "all money in except self transfers" | Ayan / Claude |
| 2026-12-04 | M051 | Balance = newest known anchor (yours or printed; yours wins a tie) + later flows, using the balance check's rows (confirmed + pending + hidden reversals). The anchor you set is optional; one per account, replaced by setting again; survives rebuilds; dropped when its account is merged into another | Ayan: "user might enter; if not, populate as per last scan data". Axis SMS never print a balance, so a printed-only balance would be empty | Ayan / Claude |
| 2026-12-04 | M052 | A payment-type change is optimistic with an undo bar; a failure puts the row back and keeps the sheet open with the code | Ayan: "the long press state change must be indicated in the UI itself" | Ayan |
| 2026-12-04 | M051 | Money fields a screen shows are checked as they arrive (`src/api/requireFields.ts`, TanStack `select`): a missing or non-whole value is a `BAD_RESPONSE` error naming the field, shown with Retry, never ₹0 or a crash | The app crashed on the phone when the backend had not been restarted after `inflowPaise` was added | Claude |
| | | | | |

---

## 7. Open questions and backend tasks

### 7.1 Open questions

| # | Question | Blocks | Owner |
|---|---|---|---|
| Q-M1 | Phone make, model and Android version | M030 battery steps, `minSdk` | ~~Ayan~~ **Answered 2026-12-02: OnePlus Nord CE 4, Android 16** |
| Q-M2 | Also write ticked senders to the server's `senders.allowlist` (second safety layer, survives reinstall), or keep it phone-only as decided in backend Q-8? | M030 | ~~Ayan~~ **Answered 2026-12-02: yes** (see R-M030-2) |
| Q-M3 | Biometric app lock: on by default? | M050 | ~~Ayan~~ **Answered 2026-12-02: off by default; prompt to enable it** (see R-M050-3) |
| Q-M4 | Confirm: upload reminders, balance alerts, failed payments and amount-bearing statements from ticked senders (backend ignores most of them) | M021 | ~~Ayan~~ **Answered 2026-11-28: yes, upload them** |
| Q-M5 | `minSdk` (suggest Android 10 / API 29). Must be **≥ 26**: sync-core uses `java.time`; the React Native default is 24 | M002 | Ayan |
| Q-M6 | Add "upload this one anyway" for a dropped message (with a permanent-upload warning)? | M021, M023 | ~~Ayan~~ **Answered 2026-12-02: yes** (see R-M021-8) |
| Q-M7 | The backend contract marks almost no response field `required` (56 of 62 schemas have no `required` list), so every generated field is optional (`Summary.spentPaise: number \| undefined`). Fix on the backend (task B-5) before the screens (M051+)? | M051+ | ~~Ayan~~ **Answered 2026-12-02: fix the backend contract (B-5 done)** |
| Q-M8 | Approve `jest-expo` (Expo's Jest preset) for the mobile component tests from M010 on? It is how Jest runs in an Expo app, but it is not named in §2.2 | M010 | ~~Ayan~~ **Answered 2026-11-28: yes** |
| Q-M9 | R-M021-6 as written ("no DROP vector is TRANSACTION…") cannot hold for sender drops: a debit SMS from an unticked bank or a personal number is a backend TRANSACTION, but you chose not to upload it. The tests apply the invariant to **content** drops (OTP, PROMO, NO_MONEY) only. Agree to reword R-M021-6 that way? | M021 | ~~Ayan~~ **Answered 2026-11-28: yes; R-M021-6 reworded** |

### 7.2 Backend tasks this plan needs

| # | Task | Needed by |
|---|---|---|
| B-1 | `SmsFilterVectorsTest`: run the backend classifier over `contract/sms-filter-vectors.json`, check `backendClass`, and enforce the safety invariant (R-M021-6) — **done 2026-11-28** (`classify/internal/SmsFilterVectorsTest`) | M021 |
| B-2 | *(optional)* Push data payload `{screen: "review"}` (gap G3) | M040 |
| B-3 | *(optional)* `PATCH /devices/me` accepts the phone's status (state, last error, permission lost), so the web can show phone health (gap G4) | M057 |
| B-4 | Set `HISHAAB_FIREBASE_CREDENTIALS` on the server | M040 |
| B-5 | Mark non-null response record components `required` in `openapi.json` (Q-M7) | M051 — **done 2026-12-02**: `OpenApiConfig.requirePrimitives` marks every primitive component of a response-only record schema `required` (Jackson writes every component; a primitive is never null). Reference fields stay optional (they can be null); request schemas unchanged. Tested in `OpenApiContractIT.B_5_*` |
| B-6 | `inflowPaise` in `GET /summary`: confirmed credits except `TRANSFER` and `CC_PAYMENT` — **done 2026-12-04** (`SummaryIT.inflowIs…`) | M051 |
| B-7 | Current balances: `GET /balances`, `PUT` / `DELETE /accounts/{id}/balance`, table `balance_anchor` (V21) — **done 2026-12-04** (`BalancesIT`, `BalancesComputeTest`) | M051 |
