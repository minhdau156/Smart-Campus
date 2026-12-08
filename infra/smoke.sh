#!/usr/bin/env bash
# Smoke test: are all 4 backend apps up and reachable through the gateway? (spec I3)
#
#   bash infra/smoke.sh                      # apps started with `./mvnw ... spring-boot:run`
#   MODE=compose bash infra/smoke.sh         # apps running as containers (Compose "apps" profile, T15)
#   BASE_URL=http://my-host:8080 bash infra/smoke.sh
#
# Checks, in order:
#   1. the 3 ping routes answer through the gateway (BASE_URL), each from the right app;
#   2. every app is healthy:
#        MODE=local   (default) GET /actuator/health on each app's own port must say "UP";
#        MODE=compose `docker compose ps` must show each app container as "healthy".
# Prints one line per check and exits 1 if ANY check failed (0 only when all passed).
set -uo pipefail
# Git Bash on Windows: do not rewrite arguments that look like paths (no effect elsewhere).
export MSYS_NO_PATHCONV=1

BASE_URL="${BASE_URL:-http://localhost:8080}"
MODE="${MODE:-local}"
# Each app's own address, for MODE=local.
GATEWAY_URL="${GATEWAY_URL:-$BASE_URL}"
CORE_APP_URL="${CORE_APP_URL:-http://localhost:8081}"
REGISTRATION_URL="${REGISTRATION_URL:-http://localhost:8082}"
NOTIFICATION_URL="${NOTIFICATION_URL:-http://localhost:8083}"
# Compose service names, for MODE=compose.
APP_SERVICES="${APP_SERVICES:-gateway core-app registration-service notification-service}"
# Seconds before one HTTP call gives up.
TIMEOUT="${TIMEOUT:-5}"

# `pwd -W` gives the Windows form (C:/...) in Git Bash, needed because path conversion is off;
# elsewhere it fails and plain `pwd` is used.
ROOT="$(cd "$(dirname "$0")/.." && (pwd -W 2>/dev/null || pwd))"
failures=0

pass() { echo "  ok    $*"; }
fail() { echo "  FAIL  $*"; failures=$((failures + 1)); }

# check_ping <path> <app>: the ping must answer 200 with "app":"<app>" in its JSON.
check_ping() {
  local path="$1" app="$2" body
  if ! body="$(curl -fsS --max-time "$TIMEOUT" "$BASE_URL$path" 2>&1)"; then
    fail "GET $BASE_URL$path -> $body"
  elif [[ "$body" != *"\"app\":\"$app\""* ]]; then
    fail "GET $BASE_URL$path answered, but not from $app: $body"
  else
    pass "GET $BASE_URL$path -> $app"
  fi
}

# check_health <name> <base url>: /actuator/health must answer 200 with "status":"UP".
check_health() {
  local name="$1" url="$2/actuator/health" body
  if ! body="$(curl -fsS --max-time "$TIMEOUT" "$url" 2>&1)"; then
    fail "$name health: GET $url -> $body"
  elif [[ "$body" != *'"status":"UP"'* ]]; then
    fail "$name health: GET $url -> not UP: $body"
  else
    pass "$name health: UP"
  fi
}

# check_container <service>: docker compose must report the service's container as healthy.
check_container() {
  local service="$1" health
  health="$(docker compose -f "$ROOT/infra/docker-compose.yml" --profile apps \
    ps --format '{{.Health}}' "$service" 2>/dev/null | head -n 1)"
  if [ "$health" = "healthy" ]; then
    pass "$service container: healthy"
  else
    fail "$service container: ${health:-not running}"
  fi
}

echo "Pings through the gateway ($BASE_URL):"
check_ping /api/v1/platform/ping core-app
check_ping /api/v1/registration/ping registration-service
check_ping /api/v1/notification/ping notification-service

echo "App health (MODE=$MODE):"
case "$MODE" in
  local)
    check_health gateway "$GATEWAY_URL"
    check_health core-app "$CORE_APP_URL"
    check_health registration-service "$REGISTRATION_URL"
    check_health notification-service "$NOTIFICATION_URL"
    ;;
  compose)
    for service in $APP_SERVICES; do
      check_container "$service"
    done
    ;;
  *)
    fail "unknown MODE '$MODE' (use local or compose)"
    ;;
esac

if [ "$failures" -gt 0 ]; then
  echo "smoke: $failures check(s) FAILED"
  exit 1
fi
echo "smoke: all checks passed"
