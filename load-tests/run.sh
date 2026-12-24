#!/usr/bin/env bash
# Measures transfers over HTTP with both locking strategies. Everything runs next to your own setup,
# on other ports and with its own empty database, and is removed at the end.
#
#   load-tests/run.sh          5 minutes per measurement, about an hour in total
#   load-tests/run.sh 20       20 seconds per measurement, to try it out
#   LOADS=hot STRATEGIES=row load-tests/run.sh 60       only one of them
set -euo pipefail
cd "$(dirname "$0")/.."

export SECONDS_EACH=${1:-300}
LOADS=${LOADS:-steady spread hot duplicates}
STRATEGIES=${STRATEGIES:-row optimistic}
LOG=target/load-test-app.log
RESULTS=target/load-test-results.md

export DB_USER=ledger DB_PASSWORD=load-test
ADMIN_API_KEY=$(openssl rand -hex 32)
DEMO_API_KEY=$(openssl rand -hex 32)
export ADMIN_API_KEY DEMO_API_KEY

for port in 5433 8081 9094; do
  if lsof -nP -iTCP:$port -sTCP:LISTEN >/dev/null; then echo "Port $port is in use"; exit 1; fi
done

containers() { docker compose -p ledger-load -f docker-compose.yml -f load-tests/docker-compose.yml "$@"; }

app=
stop_all() {
  if [ -n "$app" ]; then kill "$app" 2>/dev/null || true; wait "$app" 2>/dev/null || true; app=; fi
  containers down -v >/dev/null 2>&1
}
trap stop_all EXIT
trap 'exit 1' INT TERM

start_all() {   # with an empty database, so that every measurement starts the same
  containers up -d --wait postgres kafka >/dev/null 2>&1
  # A profile that isn't "local", so the app doesn't read .env.
  SPRING_PROFILES_ACTIVE=load-test SERVER_ADDRESS=127.0.0.1 SERVER_PORT=8081 \
    DB_URL=jdbc:postgresql://localhost:5433/ledger KAFKA_BOOTSTRAP_SERVERS=localhost:9094 \
    LEDGER_LOCKING_STRATEGY=$1 LEDGER_RATE_LIMIT_PER_MINUTE=100000000 \
    java -Xmx512m -jar target/payments-ledger-*.jar >"$LOG" 2>&1 &
  app=$!
  for _ in $(seq 60); do
    if curl -sf -o /dev/null http://localhost:8081/actuator/health; then return; fi
    if ! kill -0 "$app" 2>/dev/null; then break; fi
    sleep 1
  done
  echo "The app did not start; see $LOG"; exit 1
}

measure() {   # load, strategy, seconds
  k6 run --quiet --no-usage-report -e APP=http://localhost:8081 -e LOAD="$1" -e STRATEGY="$2" -e SECONDS="$3" \
    -e RUN="$1-$2-$3-$RANDOM" -e ADMIN_API_KEY="$ADMIN_API_KEY" -e DEMO_API_KEY="$DEMO_API_KEY" load-tests/transfers.js
}

./mvnw -B -ntp -q package -DskipTests
: >"$RESULTS"
echo '| Load | Locking | Transfers/sec | p50 | p95 | p99 | Retries | Errors | Outbox lag p95 |' | tee -a "$RESULTS"
echo '|---|---|---|---|---|---|---|---|---|' | tee -a "$RESULTS"
for load in $LOADS; do
  for strategy in $STRATEGIES; do
    start_all "$strategy"
    if [ "$load" != duplicates ]; then measure "$load" "$strategy" 20 >/dev/null; fi   # warm-up, not counted
    measure "$load" "$strategy" "$SECONDS_EACH" | tee -a "$RESULTS"
    stop_all
  done
done
