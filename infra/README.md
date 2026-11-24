# Deploying

Nothing here contains secrets; they live in `/opt/hishaab/hishaab.env` on the VM (`env.prod.example`).

## First time on the VM
1. Docker with Compose v2. Open ports 80 and 443 in the Oracle security list **and** the VM firewall. Nothing else.
2. `sudo mkdir -p /opt/hishaab/{tls,acme,app}`, owned by the deploy user; fill in `/opt/hishaab/hishaab.env`, `chmod 600`.
3. Certificate: before first start, `certbot certonly --standalone -d <host>`; copy `fullchain.pem` and `privkey.pem`
   (with `cp -L`) to `/opt/hishaab/tls`. Renewals: `--webroot -w /opt/hishaab/acme` with a deploy hook that copies the
   files again and runs `docker compose ... exec nginx nginx -s reload`.
4. If another Nginx already owns 80/443, set `HISHAAB_HTTP_PORT` / `HISHAAB_HTTPS_PORT` and proxy to 443 by **TLS
   passthrough**; terminating TLS twice would lose the real client address.
5. From a clone: `docker compose --env-file /opt/hishaab/hishaab.env -f infra/docker-compose.yml up -d --build --wait`
6. Set up backups and do the test restore: `backup/RESTORE.md`.

## Automatic deploys (off by default)
`.github/workflows/ci.yml` runs the tests on every push. On `main`/`master` it deploys **only** if the repository
variable `DEPLOY_ENABLED` is `true`. It needs (Settings > Secrets and variables > Actions, environment `production`):

| Name | Kind | Value |
|---|---|---|
| `DEPLOY_ENABLED` | repository variable | `true` |
| `DEPLOY_HOST`, `DEPLOY_USER` | variables | the VM and its deploy user (in the `docker` group) |
| `DEPLOY_SSH_KEY` | secret | a private key made only for this |
| `DEPLOY_KNOWN_HOSTS` | secret | output of `ssh-keyscan <vm>`, checked against the VM |

On the VM, once: `docker login ghcr.io` with a token that has `read:packages`.
A deploy takes a backup first, then starts the new image and waits for it to be healthy. If it is not, the previous
image is started again. Database migrations are not undone by that.

## Test the whole thing locally
`bash infra/test/e2e.sh` (Git Bash or Linux; Docker, openssl, curl): the prod stack over HTTPS, a backup to an S3
store and a restore, in a throwaway project.
