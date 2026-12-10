#!/usr/bin/env bash
set -euo pipefail

project="carteira_smoke_${GITHUB_RUN_ID:-$$}"
export APP_PORT="${APP_PORT:-18080}"
cookie_jar="$(mktemp /tmp/carteira-smoke-cookies.XXXXXX)"
backup_file="$(mktemp /tmp/carteira-smoke-backup.XXXXXX)"
base="http://127.0.0.1:${APP_PORT}/api/v1"

cleanup() {
  docker compose -p "$project" -f compose.yaml down -v --remove-orphans
  rm -f "$cookie_jar" "$backup_file"
}
trap cleanup EXIT

csrf() {
  curl -fsS -b "$cookie_jar" -c "$cookie_jar" "$base/auth/csrf" -o /dev/null
  csrf_token="$(awk '$6 == "XSRF-TOKEN" { print $7 }' "$cookie_jar" | tail -n 1)"
  test -n "$csrf_token"
}

post() {
  csrf
  echo "POST $1" >&2
  response="$(curl -sS -w '\n%{http_code}' -b "$cookie_jar" -c "$cookie_jar" \
    -H "X-XSRF-TOKEN: $csrf_token" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: $(openssl rand -hex 16)" \
    --data "$2" "$base/$1")"
  status="${response##*$'\n'}"
  body="${response%$'\n'*}"
  if ((status >= 400)); then
    echo "HTTP $status on $1: $body" >&2
    docker compose -p "$project" -f compose.yaml logs api \
      | sed -n '/ERROR/,+20p' >&2
    return 1
  fi
  printf '%s' "$body"
}

docker compose -p "$project" -f compose.yaml up -d --no-build --wait
test "$(curl -fsS "http://127.0.0.1:${APP_PORT}/actuator/health/readiness" \
  | jq -r .status)" = UP

email="smoke-$(openssl rand -hex 8)@example.test"
post auth/register "{\"name\":\"Smoke\",\"email\":\"$email\",\"password\":\"smoke-password-123\"}" \
  | jq -e '.id' > /dev/null
post auth/login "{\"email\":\"$email\",\"password\":\"smoke-password-123\"}" \
  | jq -e '.id' > /dev/null
wallet="$(post wallets '{"name":"Smoke"}' | jq -r .id)"
test -n "$wallet"
account="$(post "wallets/$wallet/bank-accounts" \
  "{\"name\":\"Conta\",\"openingBalance\":\"100.00\",\"openingDate\":\"$(date +%F)\",\"confirmOpening\":true}" \
  | jq -r .id)"
test -n "$account"
transaction="$(post "wallets/$wallet/transactions" \
  "{\"description\":\"Smoke expense\",\"type\":\"EXPENSE\",\"amount\":\"12.00\",\"plannedDate\":\"$(date +%F)\",\"goalCode\":\"FIXED_COSTS\"}" \
  | jq -r .id)"
test -n "$transaction"
echo 'GET transaction' >&2
curl -fsS -b "$cookie_jar" "$base/wallets/$wallet/transactions/$transaction" \
  | jq -e '.amount == "12.00"' > /dev/null

# Recreate only the API and restart PostgreSQL without removing its named volume.
docker compose -p "$project" -f compose.yaml up -d --no-build \
  --force-recreate --no-deps api
docker compose -p "$project" -f compose.yaml restart postgres
docker compose -p "$project" -f compose.yaml up -d --no-build --wait
test "$(curl -fsS "http://127.0.0.1:${APP_PORT}/actuator/health/readiness" \
  | jq -r .status)" = UP
post auth/login "{\"email\":\"$email\",\"password\":\"smoke-password-123\"}" \
  | jq -e '.id' > /dev/null
curl -fsS -b "$cookie_jar" "$base/wallets/$wallet/transactions/$transaction" \
  | jq -e '.amount == "12.00"' > /dev/null

# A custom-format backup must restore to an isolated database with the row intact.
docker compose -p "$project" -f compose.yaml exec -T postgres \
  pg_dump -U carteira -d carteira -Fc > "$backup_file"
test -s "$backup_file"
docker compose -p "$project" -f compose.yaml exec -T postgres \
  createdb -U carteira carteira_restore
docker compose -p "$project" -f compose.yaml exec -T postgres \
  pg_restore -U carteira -d carteira_restore --no-owner --exit-on-error \
  < "$backup_file"
restored="$(docker compose -p "$project" -f compose.yaml exec -T postgres \
  psql -U carteira -d carteira_restore -At \
  -c "select count(*) from cash_transaction where id = '$transaction'")"
test "$restored" = 1
echo 'Smoke passed: API flow, named-volume persistence and isolated backup restore.'
