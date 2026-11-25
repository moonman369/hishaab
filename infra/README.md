# Deploying

Nothing here contains secrets; they live in `/opt/hishaab/hishaab.env` on the VM (`env.prod.example`).

The API is `https://api.hishaab.moonman.in`, served by the Nginx installed on the VM, which forwards to the backend on
`127.0.0.1:8081`. The web app will be `https://hishaab.moonman.in` (not built yet).

## First time on the VM
1. DNS: an A record for `api.hishaab.moonman.in` pointing at the VM. Docker with Compose v2.
   Port 8081 stays closed: the backend only listens on 127.0.0.1.
2. `sudo mkdir -p /opt/hishaab/app`, owned by the deploy user; fill in `/opt/hishaab/hishaab.env`, `chmod 600`.
   Check that 8081 is free: `ss -ltn | grep 8081`
3. From a clone: `docker compose --env-file /opt/hishaab/hishaab.env -f infra/docker-compose.yml up -d --build --wait`
   then `curl -s http://127.0.0.1:8081/actuator/health`
4. Nginx (your other sites keep working; reload only if the test passes):
   ```bash
   sudo cp infra/nginx/api.hishaab.moonman.in.conf /etc/nginx/sites-available/
   sudo ln -s ../sites-available/api.hishaab.moonman.in.conf /etc/nginx/sites-enabled/
   sudo nginx -t && sudo systemctl reload nginx
   sudo certbot --nginx -d api.hishaab.moonman.in --redirect
   curl -s https://api.hishaab.moonman.in/actuator/health
   ```
   Certbot edits the installed copy, so do not copy the file over it again later; edit it in place.
5. Google (when you set it up): the redirect URI is `https://api.hishaab.moonman.in/login/oauth2/code/google`.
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
