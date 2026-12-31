#!/usr/bin/env bash
# Builds Casebook if needed and starts it with a demo shop. Stop with Ctrl-C.
set -euo pipefail
cd "$(dirname "$0")"

java=${JAVA_HOME:+$JAVA_HOME/bin/}java
command -v "$java" >/dev/null || { echo "Java 21 is needed" >&2; exit 1; }
command -v node >/dev/null || { echo "Node.js 18 or later is needed" >&2; exit 1; }

shop=shop-service/target/shop-service.jar
casebook=casebook-service/target/casebook-service.jar
if [[ ! -f $shop || ! -f $casebook ]]; then
  echo "Building (a few minutes the first time)..."
  mvn -q -DskipTests package
fi

SHOP_PORT=${SHOP_PORT:-8081}
CASEBOOK_PORT=${CASEBOOK_PORT:-8090}
pids=()
trap 'kill "${pids[@]}" 2>/dev/null || true; wait' EXIT
trap 'exit 0' INT TERM

mkdir -p .run
PORT=$SHOP_PORT SPRING_PROFILES_ACTIVE=demo "$java" -jar "$shop" >.run/shop.log 2>&1 & pids+=($!)
PORT=$CASEBOOK_PORT SHOP_URL=http://localhost:$SHOP_PORT SPRING_PROFILES_ACTIVE=demo "$java" -jar "$casebook" >.run/casebook.log 2>&1 & pids+=($!)

wait_for() {
  for _ in $(seq 1 90); do
    curl -fs -o /dev/null "http://localhost:$1/actuator/health" && return 0
    kill -0 "$2" 2>/dev/null || break
    sleep 1
  done
  echo "$3 did not start; see .run/$3.log" >&2
  exit 1
}
wait_for "$SHOP_PORT" "${pids[0]}" shop
wait_for "$CASEBOOK_PORT" "${pids[1]}" casebook
echo "Casebook is running at http://localhost:$CASEBOOK_PORT"
wait
