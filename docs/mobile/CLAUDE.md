# hishaab-mobile — instructions for Claude Code

This is the Android app of Hishaab.ai (personal spend tracker built from bank SMS): an Expo / React Native app with one Kotlin module that reads bank SMS, filters them and uploads them to the backend.

## Read before any work
1. `docs/mobile/hishaab-mobile-SPEC.md` — what to build, rules, acceptance criteria, status tracker. **Follow its §0 workflow for every task.**
2. `docs/BACKEND-FOR-ANDROID.md` — what the backend offers. `hishaab-backend/openapi/openapi.json` is the exact contract and wins over everything.
3. `../docs/Hishaab-ai-HLD.md` §5–§6 — the design and the reasons behind it (earlier ideas where the spec differs).

## Commands
- Install: `pnpm install` (repo root)
- API client: `pnpm api:generate`; drift check: `pnpm api:check`
- JS tests: `pnpm --filter mobile test`, `pnpm --filter core test`
- Kotlin logic tests (JDK only): `cd apps/mobile/sync-core && ./gradlew test`
- Dev server: `pnpm --filter mobile start` (dev client installed on the phone)
- Local backend from the phone: `adb reverse tcp:8080 tcp:8080`
- Phone logs: `adb logcat -s HishaabSync:* ReactNativeJS:*`
- Cloud builds: `eas build -p android --profile development|preview|production`
- There is no Android Studio on this machine. Do not add steps that need it.

## Non-negotiables (full list in SPEC §0.2)
- **Nothing leaves the phone unless the upload filter (SPEC-M021) says UPLOAD.** Uploads are stored forever. Any change to the filter or `filter-rules.json` needs passing shared vectors and Ayan's approval.
- Money is integer paise. Never floats in logic. Totals only from `GET /summary`.
- Never log SMS bodies, tokens or secrets.
- The SMS id uses the inbox values untouched. Upload oldest first; stop at the first failed batch.
- The device token stays in Kotlin. Never two token refreshes at once; save the new pair before using it.
- Never edit `packages/api` by hand; regenerate it.
- Branch on error `code`, never on text.
- Tests first, named after acceptance IDs (`AC_M021_04_...`). Never weaken a test to pass.
- When unsure about anything affecting what is uploaded, money totals or sign-in: stop and ask.
- No new dependencies without asking. No secrets in code.

## After finishing a spec
Update the Status tracker (§3), tick the spec's tasks, record device-check results, and add any decision to the Decision log (§6) in `docs/mobile/hishaab-mobile-SPEC.md`.
