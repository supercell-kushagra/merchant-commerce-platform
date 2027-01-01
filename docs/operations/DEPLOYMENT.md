# Deployment runbook

How the demo environment is built, deployed, checked and rolled back. Architecture background: section 11 of [ARCHITECTURE.md](../architecture/ARCHITECTURE.md).

## What runs where

| Where | What | Managed by |
|---|---|---|
| `/srv/edge` on the server | Shared Caddy reverse proxy (ports 80/443, HTTPS certificates) | [By hand](#updating-the-edge-proxy), rarely changes |
| `/srv/merchant-commerce` | `compose.yaml`, `deploy.sh`, `.env` (secrets), `release.env` (current version) | Deploy job (except `.env`) |
| GitHub Container Registry | `merchant-commerce-backend` and `merchant-commerce-web` images, tagged with the Git commit SHA | `images` CI job |

Server prerequisites: Ubuntu with Docker Engine and the Compose plugin, a non-root `deploy` user in the `docker` group, SSH key login only, and a firewall that allows only 22, 80 and 443.

## One-time setup

Replace `SERVER_IP` with the server's address. With `sslip.io`, `marketplace.<ip-with-dashes>.sslip.io` resolves to that IP, so HTTPS works before a real domain exists.

### 1. Server folders and secrets (on the server, as `deploy`)

```bash
sudo mkdir -p /srv/edge /srv/merchant-commerce
sudo chown deploy:deploy /srv/edge /srv/merchant-commerce

# Application secrets. Generate a strong database password; choose the admin email and password.
cat > /srv/merchant-commerce/.env <<EOF
DB_PASSWORD=$(openssl rand -hex 24)
BOOTSTRAP_ADMIN_EMAIL=admin@example.com
BOOTSTRAP_ADMIN_PASSWORD=choose-a-long-password
EOF
chmod 600 /srv/merchant-commerce/.env
nano /srv/merchant-commerce/.env    # set the admin email and password
```

### 2. Edge proxy (from a local clone of this repository)

```bash
scp infrastructure/edge/compose.yaml infrastructure/edge/Caddyfile deploy@SERVER_IP:/srv/edge/
scp infrastructure/edge/.env.example deploy@SERVER_IP:/srv/edge/.env   # then edit the hostnames in it
ssh deploy@SERVER_IP 'cd /srv/edge && docker compose up -d'
```

`/srv/edge/.env` holds `ROOT_HOST` (the bare domain), `MARKETPLACE_HOST`, `MARKETPLACE_OLD_HOST` (a previous address, redirected permanently) and `CHAT_HOST`, `SUPPORT_HOST` and `REVIEW_HOST` (the other projects; leave one blank if the server doesn't run it). The first three must be set, and no two may be the same: otherwise Caddy refuses the whole file and every site is down. Without a real domain, use different `sslip.io` names, for example `<ip-with-dashes>.sslip.io`, `marketplace.<ip-with-dashes>.sslip.io` and `old.<ip-with-dashes>.sslip.io`.

Until the first deployment, the hostname returns 502: Caddy is running but the web container does not exist yet.

### 3. A dedicated deploy key for GitHub Actions (on your computer)

The CI key is separate from your personal key, has no passphrase (CI cannot type one), and can be revoked on its own.

```bash
ssh-keygen -t ed25519 -N "" -C "github-actions-deploy" -f ~/.ssh/merchant-commerce-deploy
ssh-copy-id -i ~/.ssh/merchant-commerce-deploy.pub deploy@SERVER_IP
ssh-keyscan -t ed25519 SERVER_IP > /tmp/known_hosts_entry   # pins the server's identity for CI
```

### 4. GitHub settings (repository → Settings → Environments → `production`)

| Kind | Name | Value |
|---|---|---|
| Secret | `DEPLOY_HOST` | the server IP |
| Secret | `DEPLOY_SSH_KEY` | contents of `~/.ssh/merchant-commerce-deploy` (the private key) |
| Secret | `DEPLOY_KNOWN_HOSTS` | contents of `/tmp/known_hosts_entry` |
| Variable | `PUBLIC_HOST` | the hostname, e.g. `marketplace.SERVER-IP-WITH-DASHES.sslip.io` |

With the GitHub CLI: `gh secret set DEPLOY_SSH_KEY --env production < ~/.ssh/merchant-commerce-deploy` (and likewise for the others; `gh variable set PUBLIC_HOST --env production --body ...`). Then delete the local private key copy if you like: CI has it, and a new one can be generated any time.

## Normal deployment

Push to `main`. CI runs the tests, then:

1. `images`: builds both images on an ARM runner. Before pushing, `infrastructure/startup-check.sh` starts the new backend image with the production compose file against an empty PostgreSQL and Kafka and waits for `/actuator/health`; an image that can't start is never pushed or deployed. Then both images are pushed as `:<commit-sha>`.
2. `deploy`: copies `compose.prod.yaml` and `deploy.sh` to the server, logs the server in to the registry with the job's short-lived token, runs `deploy.sh <commit-sha>`, logs out, and checks `https://PUBLIC_HOST/actuator/health`.

Database migrations run automatically when the backend starts (Flyway). A migration that fails stops the new backend from starting, and the health check fails the deploy.

## Updating the edge proxy

CI checks the Caddyfile in `infrastructure/edge/` but doesn't copy it to the server: the proxy serves every project, so it is updated by hand. Caddy refuses a file with a mistake in it, and then every site is down. So put the new file next to the live one, and switch only once Caddy has accepted it with the server's own `.env`:

```bash
# From a local clone of this repository:
scp infrastructure/edge/compose.yaml deploy@SERVER_IP:/srv/edge/
scp infrastructure/edge/Caddyfile deploy@SERVER_IP:/srv/edge/Caddyfile.new

# On the server:
cd /srv/edge
diff Caddyfile Caddyfile.new
docker compose run --rm --no-deps -v ./Caddyfile.new:/tmp/Caddyfile:ro caddy caddy validate --config /tmp/Caddyfile \
  && cp Caddyfile Caddyfile.previous && cp Caddyfile.new Caddyfile \
  && docker compose up -d --force-recreate
```

Every site is unreachable for a second or two. To go back: `cp Caddyfile.previous Caddyfile && docker compose up -d --force-recreate`.

After changing only `.env`, run just the last command. A plain `docker compose restart` isn't enough: a container keeps the variables it was created with.

## Checks and logs (on the server)

```bash
cd /srv/merchant-commerce
docker compose --env-file .env --env-file release.env ps
docker compose --env-file .env --env-file release.env logs -f backend
cat release.env                      # which commit is live
docker stats --no-stream             # memory per container
```

## Demo data and one-click demo sign-in

The marketplace starts empty. `infrastructure/demo-data/seed_demo.py` fills it with four stores, 24 products with photos, three customers and nine orders in different states (one rejected and refunded). It uses only the public API, like a browser, so every rule still applies and the events flow through Kafka. It refuses to run twice.

The shared **demo store** may not add products or change their names, descriptions or photos once it is the demo account, so seed **before** turning on demo sign-in:

```bash
# 0. From a local clone: copy the script to the server.
scp infrastructure/demo-data/seed_demo.py deploy@SERVER_IP:/srv/merchant-commerce/

# 1. On the server, using the admin login from .env (Python 3 comes with Ubuntu).
cd /srv/merchant-commerce
set -a; . ./.env; set +a
BASE_URL=https://PUBLIC_HOST ADMIN_EMAIL="$BOOTSTRAP_ADMIN_EMAIL" ADMIN_PASSWORD="$BOOTSTRAP_ADMIN_PASSWORD" \
  DEMO_CUSTOMER_EMAIL=demo.customer@example.com DEMO_MERCHANT_EMAIL=terracotta-lane@example.com \
  python3 seed_demo.py

# 2. Turn on one-click demo sign-in (the same two emails) and restart the backend.
printf 'DEMO_CUSTOMER_EMAIL=demo.customer@example.com\nDEMO_MERCHANT_EMAIL=terracotta-lane@example.com\n' >> .env
docker compose --env-file .env --env-file release.env up -d backend
```

Every account the script creates gets a random password that is never shown; visitors use the **Try the demo** buttons on the login page. There is no demo administrator, on purpose. To turn demo sign-in off, remove the two lines and restart the backend.

Product photos are CC0 images from the WordPress Photo Directory, bundled in `frontend/public/product-images/` (sources in its `CREDITS.md`).

## Connecting the support site

The support agent is a separate application on the same server. It talks to this backend over the Docker network `marketplace-support`, which this project's compose file creates. Until the settings below exist, there is no "Get help" button and its way in answers 404.

```bash
# On the server. The same token goes into the support application's .env as MARKETPLACE_TOKEN.
cd /srv/merchant-commerce
printf 'SUPPORT_SITE_URL=https://support.example.com\nSUPPORT_SERVICE_TOKEN=%s\nSUPPORT_SAMPLES=true\n' "$(openssl rand -hex 32)" >> .env
docker compose --env-file .env --env-file release.env up -d backend
```

Set `SUPPORT_SITE_URL` last, once the support site is up: it makes the button appear. To switch everything off, remove the three lines and run the last command again. To change the token, change it in both files and restart both applications.

## Rollback

Pick an earlier commit SHA from GitHub (its images are already in the registry):

```bash
cd /srv/merchant-commerce
echo "$GITHUB_TOKEN_WITH_READ_PACKAGES" | docker login ghcr.io -u <github-user> --password-stdin   # only needed while images are private
./deploy.sh <older-commit-sha>
docker logout ghcr.io
```

Rollback restores code, not data: a migration that already ran stays applied. Migrations must therefore stay backward compatible with the previous release (add columns first, remove them in a later release).

## Switching to a real domain

Done 2026-12-21: the domain is `kushagrarawat.dev` (Porkbun), the marketplace is at `https://marketplace.kushagrarawat.dev`.

1. At the domain registrar, delete the default parking records and add DNS `A` records for `@` (empty host) and `*`, both pointing to the server IP. Check with `dig +short A marketplace.<domain> @1.1.1.1`.
2. On the server: set `ROOT_HOST`, `MARKETPLACE_HOST`, `MARKETPLACE_OLD_HOST` (the old address) and `CHAT_HOST` in `/srv/edge/.env`, then [update the edge proxy](#updating-the-edge-proxy). The logs should show "certificate obtained successfully" for each name.
3. In GitHub, change the `PUBLIC_HOST` variable (environment `production`), so the deploy job checks the new address.

Caddy requests and renews the certificates automatically. The bare domain and `www.` redirect to the marketplace with a temporary 302 until the portfolio site exists; the old sslip.io address redirects permanently (301), so links already shared keep working. Session cookies are tied to the hostname, so visitors sign in again once after the move.
