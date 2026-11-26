# Setting up Google sign-in

About 30 minutes, once. You get **two clients**: one for the web login (and the backend), one that proves the Android app
is yours. Google renames its console menus from time to time; if a name below differs, look for the nearest match.

**Keep private:** the web client **secret** and the Android **keystore** with its passwords. Never put them in the repo or
in a chat. Client **IDs** are not secret.

---

## Part 1 — Project and consent screen

1. Open <https://console.cloud.google.com>, sign in with the Google account you will use for Hishaab.
2. Top bar → project picker → **New project**. Name: `hishaab`. **Create**, then make sure it is selected.
3. Left menu → **Google Auth Platform** (older consoles: *APIs & Services → OAuth consent screen*). Click **Get started**.
   - **App name:** `Hishaab`. **User support email:** yours.
   - **Audience:** **External**.
   - **Contact information:** your email. Agree to the policy, **Create**.
4. **Audience** page:
   - Leave **Publishing status** as **Testing**.
   - **Test users → Add users →** the email you will sign in with. That is the same address as `HISHAAB_ALLOWED_EMAIL`.
5. **Data access** page: add only **`openid`**, **`.../auth/userinfo.email`** and **`.../auth/userinfo.profile`**. Nothing
   else, and **no Gmail scope** (Gmail is a separate, later step).

---

## Part 2 — Web client (used by the web login *and* by the phone app)

1. Google Auth Platform → **Clients → Create client**.
2. **Application type:** **Web application**. **Name:** `hishaab web`.
3. **Authorised redirect URIs → Add URI**, both of these, exactly:
   - `https://api.hishaab.moonman.in/login/oauth2/code/google`
   - `http://localhost:8080/login/oauth2/code/google`
4. Leave **Authorised JavaScript origins** empty. **Create**.
5. Copy the **Client ID** (ends in `.apps.googleusercontent.com`) and the **Client secret** into a password manager now.
   Google may not show the secret in full again; if it is lost, add a new secret on the client's page.

---

## Part 3 — Android client

Google identifies the app by **package name + SHA-1 of its signing key**. The app does not exist yet, so you make the key now
and give the same key to the app build later.

### 3a. Make the signing key (once, on your laptop)

Open PowerShell **outside the repo**, for example in your Documents folder:

```powershell
& "C:\Program Files\Java\jdk-25.0.5.0.2\bin\keytool.exe" -genkeypair -v -storetype JKS `
  -keystore hishaab-release.jks -alias hishaab -keyalg RSA -keysize 2048 -validity 10000
```

- It asks for a **keystore password** and a **key password**: use long ones and save both in your password manager.
- "What is your first and last name?" and the rest: your name is enough; the others can be left empty (press Enter), then
  type `yes`.

Then print its fingerprint:

```powershell
& "C:\Program Files\Java\jdk-25.0.5.0.2\bin\keytool.exe" -list -v -keystore hishaab-release.jks -alias hishaab
```

Copy the line **`SHA1:`**, e.g. `AB:CD:12:...` (20 pairs).

> **Back up `hishaab-release.jks` and its two passwords in two places** (password manager + USB). If it is lost, the app on
> your phone cannot be updated: you would have to uninstall it and register a new Android client.

### 3b. Create the client

1. Google Auth Platform → **Clients → Create client**.
2. **Application type:** **Android**. **Name:** `hishaab android`.
3. **Package name:** `in.moonman.hishaab`. It must be the same in the app later and cannot change without a new client.
4. **SHA-1 certificate fingerprint:** paste the `SHA1:` value. **Create**.
5. Android clients have no secret. Nothing from this client goes into `.env`; it only has to exist.

---

## Part 4 — Tell the backend

In the repo-root `.env` on your laptop (and later in `/opt/hishaab/hishaab.env` on the VM), with plain `KEY=value` lines:

```
HISHAAB_ALLOWED_EMAIL=<the Google address you added as test user>
HISHAAB_GOOGLE_WEB_CLIENT_ID=<web client ID>
HISHAAB_GOOGLE_WEB_CLIENT_SECRET=<web client secret>
HISHAAB_GOOGLE_CLIENT_IDS=<web client ID>
```

`HISHAAB_GOOGLE_CLIENT_IDS` can stay as it is: the backend always accepts its own web client ID (the phone app asks Google
for tokens made out to that ID). The Android client ID is not needed by the backend.

## Part 5 — Test it on your laptop

New settings can take a few minutes to start working at Google.

1. Restart the backend (`.\scripts\run-backend.ps1`).
2. In the browser open <http://localhost:8080/oauth2/authorization/google>, choose your account and accept.
3. You land on an error page (the web app does not exist yet) — that is expected.
4. In the **same browser** open <http://localhost:8080/api/v1/auth/me>. Expected: your email with `"method": "GOOGLE_WEB"`.

| You see | Meaning |
|---|---|
| `redirect_uri_mismatch` at Google | Part 2, step 3: the URI differs (`http`, port `8080`, no slash at the end) |
| `access_denied` / "app not verified, access blocked" | Part 1, step 4: your email is not a test user |
| `ACCOUNT_NOT_ALLOWED` | `HISHAAB_ALLOWED_EMAIL` is not the account you chose |
| 401 on `/auth/me` | Login did not finish; check the backend log for `oauth2` lines |

Send me the result, or the error text (without the secret), and I will check the backend side.
