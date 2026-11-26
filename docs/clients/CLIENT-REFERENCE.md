# Hishaab clients: reference for the Web and Android specs

Starting point for writing the **Web UI**, **Android UI** and **Android sync worker** specs. Checked against the code on
2026-11-25.

## 1. What to read, and which document wins

| Topic | Source |
|---|---|
| Exact requests, responses, types | `hishaab-backend/openapi/openapi.json` (generated; **wins over everything**). Browse it: run the backend with `dev`, open `/swagger-ui/index.html` |
| What the backend does and why | `docs/backend/hishaab-backend-SPEC.md`: the "As built" block of each spec; §4 shared contracts |
| Screens, navigation, design tokens, trust rules | `docs/Hishaab-ai-HLD.md` §6 |
| Sync worker design | HLD §5 (corrections in §5 below) |
| Diagrams | `docs/Hishaab-ai-diagrams/diagrams/`: 11, 12 worker; 13 repo; 14 navigation; 15 data flow; 16 auth |

Where the HLD disagrees with this file, this file is right: the backend lives in `hishaab-backend/` (not `backend/`),
password login also exists in prod, and the hosts are in §2.

**Stack already decided (HLD §6.1):** web = Vite + React; mobile = Expo + React Native with a small Kotlin sync module;
shared packages `api` (generated client), `core` (money, dates, filters) and `tokens`. `apps/` is still empty.

## 2. Hosts and sign-in

| | Production | Local |
|---|---|---|
| API | `https://api.hishaab.moonman.in` | `http://localhost:8080` |
| Web | `https://hishaab.moonman.in` | Vite dev server; **proxy `/api`, `/oauth2` and `/login/oauth2` to 8080** so the browser sees one origin |

**Web (session cookie)**
1. Send the browser to `<api>/oauth2/authorization/google`. The backend returns it to the web app.
2. Call the API with `credentials: 'include'`.
3. On POST / PATCH / DELETE, send the `XSRF-TOKEN` cookie's value as the `X-XSRF-TOKEN` header. The first GET after login sets that cookie.
4. `GET /api/v1/auth/me` says who is signed in; 401 means show the login page. `POST /api/v1/auth/logout` signs out.

**Android (tokens)**
1. Google ID token from Credential Manager → `POST /api/v1/auth/mobile/google` `{idToken}`.
2. Use `accessToken` (15 min) as `Authorization: Bearer`. Refresh with `POST /api/v1/auth/refresh` `{refreshToken}`.
3. **Refresh tokens work once.** Store the new pair before using it, and never run two refreshes at the same time: reusing
   an old one signs the phone out (`REFRESH_TOKEN_REUSED`). Keep tokens in Keystore-backed storage.
4. Errors: `INVALID_ID_TOKEN` (401), `ACCOUNT_NOT_ALLOWED` (403).

**Sync worker (device token):** separate from the login; see §5.

The backend always accepts tokens made out to its own web client id, so `HISHAAB_GOOGLE_CLIENT_IDS` only needs extra ids. Neither Google login has been tried with the real clients yet. Until then use password login (HTTP Basic) in
development. The production web app **cannot** use password login from its own origin.

## 3. Rules every screen follows

- **Money is whole paise** in JSON (`amountPaise: 45000` = ₹450.00). Never use floats; convert only for display, Indian
  grouping (`₹1,23,456`). `spentPaise` and its groups **can be negative** (refund of an earlier purchase).
- **Times:** transaction times carry `+05:30`; other timestamps are UTC (`…Z`). Show everything in IST. Date filters are
  inclusive IST days (`yyyy-MM-dd`).
- **Totals come only from `GET /summary`.** Never add up a page of transactions.
- **Paging:** send back `nextCursor`; a cursor belongs to one sort. `GET /review` has no cursor (limit up to 500).
- **Filters** (same names for list and summary): `from to direction kind accountId categoryId merchantId minPaise maxPaise
  channel source categorySource q`; the list adds `status sort limit cursor`, the summary adds `groupBy`. Repeat a
  parameter or use commas. `categoryId` includes subcategories. `source=SMS` means *only* SMS.
- **Errors** are `application/problem+json`. Branch on `code`, never on the text. 400 bad input, 401 sign in, 403 not
  allowed, 404 gone, 409 the state changed (refetch), 429 wait `Retry-After`.
- **Trust rules** (HLD §6.6): show freshness, the mode chip, pending amounts, where a category came from, and the original
  message behind every transaction.

## 4. Screens and what they call

| Screen | Calls | Notes |
|---|---|---|
| Dashboard | `/summary` (with `groupBy`), `/review/count`, `/scan-runs/latest` | `groupBy=category` is top level only; also `merchant account day week month`. `lastSyncAt`, `lastScanAt` may be null |
| Transactions | `/transactions` | Sorts: `time_desc time_asc amount_desc amount_asc merchant_asc`. Hidden ones are excluded unless asked for |
| Detail | `/transactions/{id}`, `/raw-messages/{id}` | `evidence[]` has the original messages; `history[]` the changes; `parts[]` for a split |
| Edit | `PATCH /transactions/{id}` `{kind?, note?, hidden?, categoryId?, categoryScope?, applyPast?}` | `categoryScope: "ALWAYS"` makes a merchant rule. `categoryId: null` withdraws your choice |
| Split / merge / unmerge | `/{id}/split`, `/merge`, `/{id}/unmerge` | Parts must add up exactly. Merge needs the same amount and direction |
| Review | `/review`, `/{id}/resolve` `{resolution}`, `/dismiss`, `/reopen` | §6 |
| Categories, rules | `/categories`, `/rules`, `/rules/{id}/apply-past` | Two levels. Delete needs `?moveTo=` |
| Accounts, merchants | `/accounts`, `/merchants` | `balanceStatus` `OK GAP STALE`; null for cards. Accounts are created from messages |
| Investments | `/investments`, `/investments/preview`, `/instalments` | `PATCH /instalments/{id}` `{status?, note?}` or `{revert: true}` |
| Sync status | `/scan-runs`, `/devices`, `POST /scan-runs` (202; poll `latest`; 409 `SCAN_RUNNING`) | Steps show `OK SKIPPED_SMS_ONLY SKIPPED_NOT_CONFIGURED WARNING FAILED` |
| Settings | `/settings` (GET, PATCH with only the changed keys), `/api-tokens`, `/devices` | A new API or device token is shown **once** |
| Chat, Gmail | not built (SPEC-070, SPEC-020) | Leave room; do not call |

## 5. Android sync worker

**Contract**
1. Register once, signed in as you: `POST /api/v1/devices` `{name}` → `{deviceId, deviceToken}`. Store `hdt_…` in Keystore.
2. `GET /api/v1/device/config` → `{senderAllowlist, scanCron, scanZone, backfillDays, cursorMs}`.
3. Read the inbox, filter, sort **oldest first**, upload batches of 100 (limit 500): `POST /api/v1/ingest/sms`
   `{messages: [{id, sender, body, receivedAtMs}]}` → `{accepted, duplicate, rejected[{id, reason}], cursorMs}`.
4. `PATCH /api/v1/devices/me` `{fcmToken}` whenever Firebase gives a new token.
5. 401 = the device was revoked: stop and show setup.

**Message id** = lowercase hex SHA-256 of UTF-8 `sender + "\n" + body + "\n" + receivedAtMs`. Use the inbox values untouched
(no trimming, no newline changes; `receivedAtMs` is the `date` column). Test against
`hishaab-backend/src/test/resources/contract/sms-id-vectors.json`.

**Points the spec must settle**
- **The filter on the phone protects your privacy.** The server allowlist is `["*"]`, so whatever the phone uploads is
  stored **forever** (raw messages cannot be deleted). Upload only senders you ticked, and drop OTP messages on the phone.
  Compare the middle part (`AX-AXISBK-S` → `AXISBK`).
- **Re-read an overlap.** SMS can appear late with an older date, behind the cursor. Start each run a day or two before
  `cursorMs`; duplicates are harmless.
- **The cursor is the newest accepted *or* duplicate message,** so upload oldest first; a later batch that succeeds would
  otherwise hide an earlier one that failed. Rejected messages do not move it by themselves.
- **Rejected** (`HASH_MISMATCH`, `SENDER_NOT_ALLOWED`, `INVALID_MESSAGE`): log and show; do not retry forever.
- **First run:** `cursorMs` is null → read `backfillDays`.
- **Timing:** run at `scanCron` in `scanZone`; the server scans `scan.serverDelayMinutes` later. WorkManager may be late.
  Also retry on network, and offer "Sync now".
- **Permissions:** `READ_SMS` is restricted on Google Play, so plan to install the app directly. Cover "denied" and
  "revoked" states, battery exemption and `POST_NOTIFICATIONS`.
- The worker never parses, categorises or removes duplicates.

**Push:** title "Hishaab daily scan" plus counts. There is no data payload yet (§7).

## 6. Review answers (as built)

Body: `{"resolution": {…}}`. Answers are stored and survive a rebuild. `REVIEW_STALE` / `REVIEW_NOT_OPEN` (409): refetch.

| Type | Payload to show | Answer |
|---|---|---|
| `UNPARSED` | `rawMessageId, reason` | `{action:"IGNORE"}` or `{action:"MANUAL", fields:{amountPaise, direction, txnTime?, account?:{bank,last4,type?}, channel?, refNo?, counterparty?}}` |
| `AMBIGUOUS_MATCH` | `transactionId` or `parsedRecordId`, `candidateIds` | `{action:"MERGE", into}` or `{action:"KEEP_SEPARATE"}` |
| `UNKNOWN_KIND` | `transactionId, candidates, reason` | `{kind, linkTo?}`: `SPEND INCOME REFUND` alone; `TRANSFER CC_PAYMENT REVERSAL` need `linkTo` (the other side) |
| `BALANCE_GAP` | `accountId, from, to, expectedPaise, actualPaise` | `{action:"ACK"}` |
| `BALANCE_STALE` | `accountId, lastBalanceAt, staleDays` | `{action:"ACK"}` |
| `INSTALMENT_AMBIGUOUS` | `source, candidates[{instalmentId, investmentName, dueDate, expectedPaise}]` | `{action:"PICK", instalmentId}` or `{action:"NONE"}` |
| `SIP_SCHEDULE_SUGGESTION` | `source, suggestion{…}` | `{action:"CREATE_SCHEDULE", name?, amountPaise?, scheduleDay?, matchText?}`, `{action:"LINK", investmentId}` or `{action:"NOT_INVESTMENT"}` |
| `EMAIL_ONLY` | `parsedRecordId, rawMessageId, candidateIds` | `{action:"ADD"}`, `{action:"LINK", transactionId}` or `{action:"IGNORE"}` |
| `ORPHAN_OVERRIDE` | `overrideId, field, detail, reason` | `{action:"DROP"}` or `{action:"REAPPLY", transactionId}` |
| `LOW_CONFIDENCE`, `UNKNOWN_CATEGORY` | later (SPEC-062, 061) | dismiss only, for now |

A reopened item may carry `previousAnswer` and `previousAnswerProblem`: show them. Unknown types (new backend, old app)
must show a generic card with "dismiss".

## 7. Backend gaps the clients will hit

| # | Gap | Affects | Suggested fix |
|---|---|---|---|
| G1 | ~~No way to read a raw message~~ **Fixed 2026-11-26:** `GET /api/v1/raw-messages/{id}` → `{id, source, sender, body, receivedAt, ingestedAt, status, ignoreReason}` | Review | done |
| G2 | ~~Split parts not linked~~ **Fixed 2026-11-26:** `transaction.parentId` on every item (null unless it is a part); detail has `parts[{id, amountPaise, category, note}]` | Detail, split editing | done |
| G3 | Push has no data payload, so a tap cannot open Review | Android | Add `{screen: "review"}` |
| G4 | No endpoint for the worker's own status (errors, permission lost); HLD §5.3 assumes one | Sync status | Small `PATCH /devices/me` addition, or show it on the phone only |
| G5 | No "add a transaction by hand" | Transactions, balance gap | Planned next |
| G6 | `/review` has no paging | Review, only with a very long queue | Cursor later |
| G7 | Web sign-in in production works only with Google. Clients created 2026-11-26; the whole browser login is tested against a stand-in Google; **not yet tried with your real clients** | Web go-live | `docs/setup/GOOGLE-SIGN-IN.md` Part 5 |

## 8. Suggested spec breakdown

**Shared:** S1 monorepo + generated API client + drift check · S2 `core` (money, dates, filters) · S3 tokens, light/dark.

**Web:** W1 shell, routing, sign-in, errors · W2 dashboard · W3 transactions + filters in the URL · W4 detail, edit, split,
merge · W5 review · W6 categories and rules · W7 accounts and merchants · W8 investments · W9 sync status and settings ·
W10 chat (after SPEC-070).

**Android:** A1 shell + sign-in + token storage · A2 **sync worker** · A3 setup flow (permissions, sender picker, backfill) ·
A4 push · A5 dashboard and transactions · A6 review · A7 edits · A8 investments, settings · A9 offline cache.

**Order:** S1–S3 → **A1–A3** (real messages start arriving) → W1–W5 → the rest. G1 and G2 are fixed.

## 9. Decide before writing the specs

1. Is the web app desktop-first, or fully usable on a phone browser too?
2. One Expo app for UI and sync (HLD), or a separate small sync app first, to get data flowing sooner?
3. Which Android versions and phone (battery restrictions differ by maker)?
4. Which senders to tick, and who writes the OTP filter's test messages (synthetic only, HLD D-25)?
5. App lock (biometric) on Android? It shows your finances.
6. Offline: read-only cache (HLD), or also queue edits?
7. Where does the web app get served: the same VM Nginx, or a static host?
