#!/usr/bin/env bash
# Starts a freshly built backend image with the PRODUCTION compose file (same images, settings and
# memory limits) against an empty PostgreSQL and Kafka, and waits for its health check.
#
# Why: tests run on the full JDK, production runs the image's JRE. A release once passed every test
# and still crashed on start-up in production (handbook Bug 5). CI runs this before pushing images,
# so an image that cannot start never reaches the registry or the server.
#
# Usage: infrastructure/startup-check.sh <image-tag>   (the backend image must already be built locally)
set -euo pipefail

tag="${1:?usage: startup-check.sh <image-tag>}"
dir="$(cd "$(dirname "$0")" && pwd)"
project="startup-check"
override="$(mktemp)"

# Only additions to the production file: a local port for the health check, and no restart loop
# (a crash must show up as a stopped container, not hide behind restarts).
cat > "$override" <<'YAML'
services:
  backend:
    restart: "no"
    ports: ["127.0.0.1:18080:8080"]
networks:
  support:
    name: startup-check-support
YAML

compose() {
  IMAGE_TAG="$tag" DB_PASSWORD="startup-check-only" \
    docker compose -p "$project" -f "$dir/compose.prod.yaml" -f "$override" "$@"
}

cleanup() {
  compose down --volumes --remove-orphans >/dev/null 2>&1 || true
  rm -f "$override"
}
trap cleanup EXIT

# The web container is not started, so the shared "edge" network the server has is not needed.
compose up -d postgres kafka backend

for _ in $(seq 1 60); do
  if curl -fsS http://127.0.0.1:18080/actuator/health; then
    echo
    echo "Backend image $tag started and is healthy"
    exit 0
  fi
  if [ "$(compose ps -a --format '{{.State}}' backend)" = "exited" ]; then
    echo "Backend container exited during start-up"
    break
  fi
  sleep 2
done

echo "Backend image $tag did not become healthy. Last log lines:"
compose logs --no-color --tail 80 backend
exit 1
