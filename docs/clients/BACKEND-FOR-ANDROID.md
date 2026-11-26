# Hishaab backend — reference for the Android app

**What this is:** a description of what the Hishaab backend offers the Android app: features, endpoints, data rules and limits.
It is context, **not a design or a plan**: it does not prescribe screens, flows, libraries or an order of work. Those
are for whoever designs the app.

**Exact contract:** `hishaab-backend/openapi/openapi.json` (generated from the code). It wins when anything here disagrees.
Run the backend locally with the `dev` profile and open `/swagger-ui/index.html` to browse and try every endpoint.
**Why it behaves as it does:** `docs/backend/hishaab-backend-SPEC.md`. **Product context:** `docs/Hishaab-ai-HLD.md`. Both
are older than the code in places (see §9).

Checked against the code on 2026-11-26.

## 1. What Hishaab is, from the backend's side

A single-user personal-finance backend for India.
- **Input:** an Android phone uploads bank and fund-house SMS. Gmail is planned but not built.
- **Processing:** the backend parses each message into transactions (Axis savings and credit card, SBI savings,
  fund-house SIP confirmations), removes duplicates and detects transfers, card bill payments, refunds and reversals.
- **Your data on top:** it categorises by your rules, tracks your investments and SIP instalments, and checks bank balances.
- **Daily scan:** it builds a report and sends a push notification. Anything it is unsure about becomes a review question
  for you, rather than a guess.

One person uses it: only the email in `HISHAAB_ALLOWED_EMAIL` can sign in.

## 2. Hosts

| | Production | Local development |
|---|---|---|
| API | `https://api.hishaab.moonman.in` | `http://localhost:8080` |
| Web app | `https://hishaab.moonman.in` (a separate origin from the API) | wherever its dev server runs |

`GET /actuator/health` is the only open endpoint apart from sign-in. The API docs are off in production.

## 3. Signing in from the phone

The Android app has **two identities**:
- **You:** for reading and changing your data.
- **The phone itself (a device token):** only for uploading SMS (§6).

**You: Google → app tokens**
1. The app gets a Google **ID token** from Android (Credential Manager), using the **web** client id as the server client
   id. An Android OAuth client exists for package `in.moonman.hishaab`; it ties the app's signing key to the project.
2. `POST /api/v1/auth/mobile/google` `{idToken}` → `{tokenType, accessToken, accessTokenExpiresAt, refreshToken,
   refreshTokenExpiresAt}`. No other credentials are needed for this call.
3. Send `Authorization: Bearer <accessToken>`. It lasts 15 minutes and has all scopes.
4. `POST /api/v1/auth/refresh` `{refreshToken}` → a new pair. **Each refresh token works once.** Using a spent one revokes
   the whole chain: 401 `REFRESH_TOKEN_REUSED`, and you sign in again.
5. `POST /api/v1/auth/logout` `{refreshToken}` ends that chain.
6. Errors: 401 `INVALID_ID_TOKEN` (bad, expired or foreign token), 403 `ACCOUNT_NOT_ALLOWED`, 401 `INVALID_REFRESH_TOKEN`.

**Status:** never run from a real app yet. The backend side is tested with stand-in Google tokens, and the same flow
can be tried by hand with Google's OAuth Playground.

**Password login (HTTP Basic)** also works, in development and over HTTPS in production.

## 4. Data rules that apply everywhere

- **Money:** whole **paise** as integers (`amountPaise: 45000` = ₹450.00), never floats. `spentPaise` and summary groups
  **can be negative** (a refund this month for an earlier purchase).
- **Time:**
  - Transaction times are ISO-8601 with `+05:30`; other timestamps are UTC (`…Z`).
  - Date parameters are `yyyy-MM-dd`, inclusive IST days.
  - The backend's "today" is the IST date.
- **Totals:** `GET /summary` is the single source of totals; it applies the rules in §5.1. A page of transactions is not a
  total.
- **Paging:** cursor-based (`nextCursor`; a cursor is tied to its sort order). `GET /review` and `GET /merchants` are not
  paged (limits up to 500 and 50).
- **Errors:** `application/problem+json` with a stable `code` field (the text is for humans).

  | Status | Meaning |
  |---|---|
  | 400 | Invalid input |
  | 401 | Not signed in |
  | 403 | Not allowed |
  | 404 | Not found |
  | 409 | The state changed or is in conflict |
  | 429 | Too many attempts; see `Retry-After` |
- **Stable identity:** the original messages are kept **forever** and never change; transactions are rebuilt from them
  (admin "rebuild"), with your edits and answers re-applied. Transaction ids can change after a rebuild; message ids never
  do.
- **IDs:** UUIDs, except message ids (strings, §5.12).

## 5. Features

### 5.1 Totals and dashboard data — `GET /api/v1/summary`

**Filters** (§5.2) plus optional `groupBy`: `category` (top-level categories), `merchant`, `account`, `day`, `week`
(Monday) or `month`. With no dates it covers the current month.

**Returns:**
- **Totals:** `spentPaise`, `receivedPaise`, `refundsPaise`, `investedPaise`, `pendingPaise`, `pendingCount`, and
  `groups[{key, label, spentPaise, count}]`. The groups always add up to `spentPaise`.
- **Status:** `lastSyncAt` (the phone's last upload), `lastScanAt`, `openReviewCount`.
- **Mode:** `sourceMode` (`SMS_ONLY` today) and `mail` (`DISCONNECTED`).

**Definitions:**
- **Spent** = confirmed spend debits minus confirmed refunds linked to them. A refund counts in the month it arrives,
  under the original purchase's category.
- **Received** = confirmed income.
- **Never counted as spend or income:** transfers between your own accounts, credit-card bill payments, reversals,
  investments, pending and hidden transactions.
- **Invested** = SIP and other instalments paid in the period, plus investment debits not tied to a schedule.

### 5.2 Transactions — `GET /api/v1/transactions`, `GET /api/v1/transactions/{id}`

**Filters** (same names on the summary):
- `from`, `to`: dates.
- `direction`: `DR` or `CR`.
- `kind`: `SPEND INCOME TRANSFER REFUND CC_PAYMENT REVERSAL INVESTMENT`.
- `accountId`, `categoryId` (includes subcategories), `merchantId`.
- `minPaise`, `maxPaise`.
- `channel`: `UPI CARD NEFT IMPS RTGS ATM AUTOPAY OTHER`.
- `source`: `SMS`, `EMAIL` or `BOTH`. `SMS` means *only* SMS.
- `categorySource`: `USER RULE AI NONE`.
- `q`: text in merchant name, note or reference number.

Repeat a parameter or use commas for several values.

**List only:**
- `status`: `CONFIRMED PENDING HIDDEN`; the default leaves hidden ones out.
- `sort`: `time_desc` (default), `time_asc`, `amount_desc`, `amount_asc`, `merchant_asc`.
- `limit` (1–200, default 50) and `cursor`.

**Each item:**
- `id`, `amountPaise`, `direction`, `kind`, `status`, `txnTime`.
- `account{id, nickname}`, `merchant{id, name, type}`, `category{id, name}`, `categorySource`.
- `channel`, `refNo`, `sources[]`, `openReviewCount`.
- `parentId`: set when the item is one part of a split.

**Detail** (`/transactions/{id}`) adds:
- `evidence[]`: every message proving it, with its full text, sender and time.
- `history[]`: the changes you made.
- `linkedTxn`: the other side of a transfer, card payment, reversal or refund.
- `note`.
- `parts[]`: the parts, when this one was split.

**Statuses:** `PENDING` means "held out of totals until a review question is answered". `HIDDEN` means "never counted".

### 5.3 Changing transactions

- `PATCH /api/v1/transactions/{id}` `{kind?, note?, hidden?, categoryId?, categoryScope?, applyPast?}`
  - The whole request succeeds or nothing changes.
  - `"note": null` clears the note; `"categoryId": null` withdraws your category.
  - `categoryScope: "ALWAYS"` also creates or updates a rule for that merchant. `applyPast: true` then re-categorises
    earlier transactions of that merchant, except ones whose category you set yourself.
  - Returns the detail.
- `POST /api/v1/transactions/{id}/split` `{parts:[{amountPaise, categoryId?, note?}]}`
  - 2–20 parts that must add up exactly (`SPLIT_SUM_MISMATCH`). Splitting again replaces the parts.
  - The original becomes hidden and the parts count instead.
  - Parts cannot be edited themselves (`SPLIT_PART`); change the split instead.
- `POST /api/v1/transactions/merge` `{ids:[a, b]}`
  - Same amount and direction required (`MERGE_MISMATCH`). Returns the surviving transaction.
- `POST /api/v1/transactions/{id}/unmerge` `{evidenceIds:[…]}`
  - Moves some messages out into a new transaction.

All edits survive rebuilds.

### 5.4 Review queue — `/api/v1/review`

**Calls:**
- `GET /review?status=&type=&limit=`: `status` defaults to `OPEN`; `ALL` returns every status.
- `GET /review/count` → `{open}`.
- `GET /review/{id}`.
- `POST /review/{id}/resolve` `{resolution:{…}}`, `POST /review/{id}/dismiss`, `POST /review/{id}/reopen`.

**Each item:** `id`, `type`, `status` (`OPEN RESOLVED DISMISSED AUTO_CLOSED`), `payload`, `resolution`, `rawMessageId`,
`transactionId`, `createdAt`, `resolvedAt`.

**Behaviour:**
- Items close by themselves (`AUTO_CLOSED`) when later data settles them.
- Answers are stored and re-applied after rebuilds. If an answer no longer fits, the item reopens with `previousAnswer`
  and `previousAnswerProblem` in its payload.
- Errors: `REVIEW_STALE` and `REVIEW_NOT_OPEN` (409), `INVALID_RESOLUTION` (400).

| Type | What it asks | Payload | Answers |
|---|---|---|---|
| `UNPARSED` | A message that looks like money but could not be read | `rawMessageId, reason` | `{action:"IGNORE"}`; `{action:"MANUAL", fields:{amountPaise, direction, txnTime?, account?:{bank,last4,type?}, channel?, refNo?, counterparty?}}` |
| `AMBIGUOUS_MATCH` | Two records may be the same payment | `transactionId` or `parsedRecordId`, `candidateIds` | `{action:"MERGE", into}`; `{action:"KEEP_SEPARATE"}` |
| `UNKNOWN_KIND` | Transfer, card payment, refund…? | `transactionId, candidates, reason` | `{kind, linkTo?}`; `SPEND INCOME REFUND` alone, `TRANSFER CC_PAYMENT REVERSAL` with `linkTo` |
| `BALANCE_GAP` | Printed balances do not add up | `accountId, from, to, expectedPaise, actualPaise` | `{action:"ACK"}` |
| `BALANCE_STALE` | No balance seen for an account for a while | `accountId, lastBalanceAt, staleDays` | `{action:"ACK"}` |
| `INSTALMENT_AMBIGUOUS` | Which SIP instalment did this pay? | `source, candidates[{instalmentId, investmentName, dueDate, expectedPaise}]` | `{action:"PICK", instalmentId}`; `{action:"NONE"}` |
| `SIP_SCHEDULE_SUGGESTION` | A SIP-like payment with no schedule | `source, suggestion{name, type, amountPaise, accountId, frequency, scheduleDay, startDate}` | `{action:"CREATE_SCHEDULE", name?, amountPaise?, scheduleDay?, matchText?}`; `{action:"LINK", investmentId}`; `{action:"NOT_INVESTMENT"}` |
| `EMAIL_ONLY` | An email with no matching SMS (needs Gmail; not built) | `parsedRecordId, rawMessageId, candidateIds` | `{action:"ADD"}`; `{action:"LINK", transactionId}`; `{action:"IGNORE"}` |
| `ORPHAN_OVERRIDE` | One of your edits no longer applies | `overrideId, field, detail, reason` | `{action:"DROP"}`; `{action:"REAPPLY", transactionId}` |
| `LOW_CONFIDENCE`, `UNKNOWN_CATEGORY` | Planned with the AI features | — | none yet (dismiss only) |

The message behind an item: `GET /api/v1/raw-messages/{rawMessageId}` (§5.12). New types may be added later.

### 5.5 Categories and rules

**Categories:**
- `GET/POST /api/v1/categories`, `PATCH/DELETE /api/v1/categories/{id}`.
- Fields: `name`, `parentId`, `icon`, `colorToken`.
- Two levels at most (`CATEGORY_TOO_DEEP`); sibling names are unique (`CATEGORY_NAME_TAKEN`).
- A default tree is seeded (Food, Transport, Shopping, Bills, Health, Entertainment, Travel, Education, Investments,
  Transfers to people, Other, with subcategories).
- Delete needs `?moveTo=`: everything in that branch moves there.

**Rules:**
- `GET/POST /api/v1/rules`, `PATCH/DELETE /api/v1/rules/{id}`, `POST /api/v1/rules/{id}/apply-past` → `{updated}`.
- Types: `MERCHANT`, `PERSON` (a merchant id) or `KEYWORD` (text in the counterparty), plus a `priority`.
- New transactions are categorised by rules automatically. Your own choice is never overwritten.
- AI categorising is not built yet. Uncategorised transactions show `categorySource: "NONE"`.

### 5.6 Accounts and merchants

**Accounts:** created automatically from messages.
- `GET /api/v1/accounts` → `id, bank (AXIS SBI), type (SAVINGS CREDIT_CARD), last4, nickname, aliases[],
  balanceStatus (OK GAP STALE; null for cards), lastBalanceAt`.
- `PATCH /accounts/{id}` `{nickname}`.
- `POST /accounts/{id}/aliases` `{last4, kind}`, where `kind` is `DEBIT_CARD CREDIT_CARD OTHER`, e.g. a debit card's
  number.
- `DELETE /accounts/{id}/aliases/{aliasId}`.
- `POST /accounts/{id}/merge-into/{targetId}` `{aliasKind?}`.

**Merchants:**
- `GET /api/v1/merchants?q=&limit=` → `id, name, type (MERCHANT PERSON), alwaysAsk, aliases`.
- `PATCH /merchants/{id}` `{name?, type?, alwaysAsk?}`.
- `POST /merchants/{id}/merge-into/{targetId}`.

### 5.7 Investments and SIP instalments

**Schedules:**
- `POST /api/v1/investments` `{name, type (SIP RD FD PPF OTHER), amountPaise, accountId?, frequency (MONTHLY QUARTERLY
  YEARLY EVERY_N_DAYS EVERY_N_MONTHS ONE_TIME), intervalN?, scheduleDay?, startDate, endDate?, maturityDate?, matchText?,
  graceDays?}` → `{investment, nextDueDates}`.
- `POST /investments/preview`, same body: the next due dates, without saving.
- `GET /investments?active=`, `GET/PATCH /investments/{id}`.
- `DELETE /investments/{id}`: stops it and keeps its history.

**Instalments:**
- `GET /investments/{id}/instalments?from=&to=`.
- `GET /api/v1/instalments?status=&from=&to=`, across all investments.
- `PATCH /api/v1/instalments/{id}` `{status?, note?}` or `{revert: true}`.

**Instalment statuses:** `SCHEDULED CONFIRMED MARKED_PAID MISSED SKIPPED FAILED`; `statusSource` is `AUTO` or `USER`.

**Automatic matching:** bank debits and fund-house confirmations confirm instalments; failed debits mark them failed. A
status you set yourself is never changed.

### 5.8 Daily scan and sync status — `/api/v1/scan-runs`

- **When:** once a day at the scan time from settings, plus the server delay.
- **Steps:** `MAIL PROCESS INVESTMENTS BALANCE REPORT PUSH`, each with a result `OK SKIPPED_SMS_ONLY
  SKIPPED_NOT_CONFIGURED WARNING FAILED`.
- **Calls:**
  - `GET /scan-runs/latest` (404 before the first one) and `GET /scan-runs?limit=&cursor=`.
  - `POST /scan-runs` starts one now: 202 `{id}`; 409 `SCAN_RUNNING` if one is going.
- **Each run:**
  - `status` (`QUEUED RUNNING SUCCESS PARTIAL FAILED`), `trigger`, times.
  - Counts: `smsIn`, `emailsIn`, `txnsCreated`, `txnsMerged`, `reviewOpened`, `errors`.
  - `steps[]`.
  - `report`: the day's spend, review count, account balance statuses and SIP lines (confirmed, due in 7 days, missed).

### 5.9 Settings — `GET/PATCH /api/v1/settings`

`PATCH` takes only the changed keys and checks all of them before saving any.

| Key | Meaning |
|---|---|
| `scan.cron` | Daily scan time (Spring 6-field cron) |
| `scan.zone` | Its time zone |
| `scan.serverDelayMinutes` | Server runs this long after the phone |
| `senders.allowlist` | SMS senders the server accepts; `["*"]` = all (current) |
| `backfill.days` | First upload / first instalment range |
| `balance.staleDays` | Days without a balance before an account counts as stale |
| `match.smsEmailWindowMinutes` | Email matching (with Gmail) |
| `ai.categoryConfidenceMin` | Planned AI |
| `investments.*` | SIP matching: horizon, window before/after, fund-house tolerance, SIP hint words |

### 5.10 Devices and API tokens

**Devices:**
- `POST /api/v1/devices` `{name}` → `{deviceId, deviceToken}`. The token is shown **once**.
- `GET /devices` → `id, name, createdAt, lastSyncAt, revokedAt, pushEnabled`.
- `DELETE /devices/{id}` revokes the phone.

**API tokens** (admin):
- `POST /api/v1/api-tokens` `{name, scopes}` (`read write admin`) → the `hat_…` token, shown once.
- `GET /api-tokens`, `DELETE /api-tokens/{id}`.

### 5.11 Who am I, rebuild

- `GET /api/v1/auth/me` → `{name, method (PASSWORD GOOGLE_WEB ACCESS_TOKEN API_TOKEN), scopes}`.
- `POST /api/v1/admin/rebuild` (admin) re-derives everything from the stored messages, keeping your edits and answers.
  It returns counts before and after. It can take a while.

### 5.12 Original messages — `GET /api/v1/raw-messages/{id}`

Returns `{id, source (SMS EMAIL), sender, body, receivedAt, ingestedAt, status, ignoreReason}`, exactly as stored.
`status`: `NEW CLASSIFIED PARSED IGNORED FAILED ERROR`.

## 6. SMS upload and push (device token)

**Registering the phone:** signed in as you, `POST /api/v1/devices` `{name}` → `{deviceId, deviceToken}` (`hdt_…`, shown
once). The device token can **only** call the three endpoints below; everything else returns 403. When it is revoked
(from Settings), it returns 401.

**`GET /api/v1/device/config`** → `{senderAllowlist, scanCron, scanZone, backfillDays, cursorMs}`
- `cursorMs`: the newest message time the server holds from this phone, or null before the first upload.
- `scanCron` / `scanZone`: your scan time. The server's own scan runs `scan.serverDelayMinutes` (default 15) later.

**`POST /api/v1/ingest/sms`** `{messages:[{id, sender, body, receivedAtMs}]}`, 1–500 per request
(`EMPTY_BATCH`, `BATCH_TOO_LARGE`).
- Response: `{accepted[], duplicate[], rejected[{id, reason}], cursorMs}`.
- **Rejections:** `HASH_MISMATCH` (id does not match), `SENDER_NOT_ALLOWED`, `INVALID_MESSAGE` (missing field, too long,
  NUL character). One bad message never fails the others.
- **Duplicates** are normal and harmless; re-sending is safe.
- **`cursorMs` in the response** = the newest `receivedAtMs` among accepted and duplicate messages. It never moves
  backwards.
- Each accepted message is processed right away, unless processing is switched off.

**`PATCH /api/v1/devices/me`** `{fcmToken}` stores the Firebase token for push.

**Message id:** lowercase hex SHA-256 of the UTF-8 text `sender + "\n" + body + "\n" + receivedAtMs`.
- The sender, body and `date` exactly as Android's SMS inbox reports them: no trimming, no case or newline changes.
- Shared test vectors: `hishaab-backend/src/test/resources/contract/sms-id-vectors.json`.

**Facts that matter for the phone side:**
- **What is uploaded stays forever.** Raw messages cannot be deleted or changed.
- **The server does not filter senders yet.** `senders.allowlist` is `["*"]`, so it accepts any sender, including OTPs and
  personal texts, if they are sent. The middle part of a header (`AX-AXISBK-S` → `AXISBK`) is what an allowlist compares.
- **Formats the server can read:** Axis (savings, credit card), SBI (savings), fund-house SIP confirmations. Other bank
  messages that mention money become `UNPARSED` review questions. OTPs, promotions and reminders are recognised and set
  aside.
- **Late SMS:** an SMS can appear in the inbox with a date older than `cursorMs`.

**Push (FCM):**
- Sent after each daily scan to every non-revoked device with an FCM token.
- Title "Hishaab daily scan"; body like "12 new · ₹3,420 spent · 1 SIP confirmed · 2 need review · SMS only".
- A second push, "Scan had problems — open Sync status", follows when something failed.
- **Notification only:** no data payload.
- Off until the server has Firebase credentials (`HISHAAB_FIREBASE_CREDENTIALS`).
- A token Firebase reports as gone is forgotten.

## 7. Not available yet

| Missing | Effect | Planned |
|---|---|---|
| Adding a transaction by hand | Cash, or a balance gap, cannot be entered | Next |
| AI categorising, AI reading of unknown message formats | Uncategorised transactions stay `NONE`; unreadable messages become `UNPARSED` questions | SPEC-060–062 |
| Chat | — | SPEC-070, streams over SSE (`/api/v1/chat`) |
| Gmail as a second source | Mode is always `SMS_ONLY` | SPEC-020 (deferred) |
| Push data payload | A push carries only a title and text | Not planned yet |
| A way for the phone to report its own status (errors, permission lost) | The server only sees `lastSyncAt` | Not planned yet |
| Paging for `GET /review` | Fine unless the queue gets very long | Later |

## 8. Running it locally

1. Start Postgres (`scripts/db-up.ps1`) and the backend with the `dev` profile (`scripts/run-backend.ps1`).
2. Set the values in the repo-root `.env`; see `.env.example`.
3. In `dev`:
   - password login is on;
   - Swagger UI is at `http://localhost:8080/swagger-ui/index.html`;
   - `scripts/smoke-test.sh` uploads two synthetic SMS end to end.

## 9. Where older documents disagree with the code

- The HLD's paths mention `backend/`; the code is in `hishaab-backend/`.
- The HLD and SPEC say password login exists only in development. It exists in production too, limited as described in §3.
- The review answer for `INSTALMENT_AMBIGUOUS` in the SPEC's table is `{instalmentId}`; the code takes
  `{action:"PICK", instalmentId}`. `BALANCE_GAP` has no `ADD_MANUAL` answer yet.
- The HLD's design and screen lists are earlier ideas, not commitments.
