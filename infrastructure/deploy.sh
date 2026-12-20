#!/usr/bin/env bash
# Runs on the server, in /srv/merchant-commerce. Deploys (or rolls back to) one image tag:
#   ./deploy.sh <git-commit-sha>
# The tag is saved in release.env so a later `docker compose` command or reboot uses the same version.
set -euo pipefail
cd "$(dirname "$0")"

tag="${1:?usage: deploy.sh <image-tag>}"
echo "IMAGE_TAG=${tag}" > release.env

compose() { docker compose --env-file .env --env-file release.env "$@"; }

compose pull --quiet
compose up -d --remove-orphans
docker image prune -f > /dev/null
compose ps
