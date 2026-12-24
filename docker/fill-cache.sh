#!/bin/bash
# Runs only while the image is built: starts the app as the live demo does, uses it a little, and stops
# it. Java then writes what it loaded to app.aot. The keys and the database exist only here.
set -euo pipefail
service postgresql start
runuser -u postgres -- psql -qc "create role neondb_owner login password 'build'" -c "create database neondb owner neondb_owner"

demo_key=$(cat /proc/sys/kernel/random/uuid)
admin_key=$(cat /proc/sys/kernel/random/uuid)
SPRING_PROFILES_ACTIVE=demo DB_HOST=localhost DB_PASSWORD=build DB_SSL_MODE=disable \
  DEMO_API_KEY=$demo_key ADMIN_API_KEY=$admin_key \
  java -XX:AOTCacheOutput=app.aot -jar app.jar >app.log 2>&1 &
app=$!
for _ in $(seq 120); do
  curl -sf -o /dev/null localhost:8080/actuator/health && break
  kill -0 $app || break
  sleep 1
done

get() { curl -sf -o /dev/null -H "X-API-Key: $demo_key" "$@"; }
accounts=localhost:8080/api/v1/accounts/00000000-0000-0000-0000-00000000a5a
get localhost:8080/v3/api-docs
get localhost:8080/
get localhost:8080/console/app.js
get ${accounts}1
get "${accounts}1/statement"
get localhost:8080/api/v1/transfers -H 'Idempotency-Key: 1' -H 'Content-Type: application/json' -d \
  '{"fromAccountId":"00000000-0000-0000-0000-00000000a5a1","toAccountId":"00000000-0000-0000-0000-00000000a5a2","amountPaise":1}'
sleep 3   # lets the background jobs run

kill $app
wait $app || true   # stopped by a signal, so never 0
test -s app.aot || { tail -20 app.log; exit 1; }
