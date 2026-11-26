# Hishaab backend — reference for the web app

**What this is:** a description of what the Hishaab backend offers the web app: features, endpoints, data rules and limits.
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

## 3. Signing in from a browser

**Google login (session cookie)**
1. The browser goes to `<api>/oauth2/authorization/google`; Google sends it back to the API, which then redirects to
   `HISHAAB_WEB_ORIGIN` (`https://hishaab.moonman.in`).
2. After that, requests carry the session cookie (`credentials: 'include'`).
3. `GET /api/v1/auth/me` → `{name, method, scopes}`; 401 when not signed in. `POST /api/v1/auth/logout` ends the session.
4. Asks Google only for `openid email profile`. Any account other than the allowed email: 403 `ACCOUNT_NOT_ALLOWED`.

**CSRF**
- A POST, PATCH or DELETE that rides the session cookie needs the `XSRF-TOKEN` cookie's value in an `X-XSRF-TOKEN` header.
- The cookie appears after the first signed-in request. It is set on the web app's domain, so the web app can read it.
- Without the header: 403.

**Cross-origin (CORS):**
- Only `HISHAAB_WEB_ORIGIN` may call the API from a browser, with credentials.
- Allowed request headers: `Content-Type` and `X-XSRF-TOKEN`. Exposed header: `Retry-After`.
- Other origins get 403.

**Password login (HTTP Basic):** works in development, and in production over HTTPS with a throttle.
- From the production web origin it is **not usable**: CORS does not allow the `Authorization` header.
- In local development it works when the page and the API share an origin, e.g. a dev-server proxy for `/api`, `/oauth2`
  and `/login/oauth2`.

**Status:** Google login has been tried with the real client on `localhost` only. The redirect address for production
(`https://api.hishaab.moonman.in/login/oauth2/code/google`) is registered.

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

## 6. Phone uploads (context)

SMS arrive from the Android app with a device token; the web app is never involved. Its visible traces: `GET /devices` (`lastSyncAt` per phone), `lastSyncAt` in the summary, and the scan runs.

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
