#!/usr/bin/env bash
# Builds Casebook if needed and starts it with an example. Stop with Ctrl-C.
# Usage: ./demo.sh [shop|bookings]
set -euo pipefail
cd "$(dirname "$0")"

example=${1:-shop}
case $example in
  shop) service=shop-service/target/shop-service.jar ready=/actuator/health ;;
  bookings) service=examples/bookings-service/target/bookings-service.jar ready=/bookings/bk-1 ;;
  *) echo "Usage: ./demo.sh [shop|bookings]" >&2; exit 2 ;;
esac
java=${JAVA_HOME:+$JAVA_HOME/bin/}java
command -v "$java" >/dev/null || { echo "Java 21 is needed" >&2; exit 1; }
command -v node >/dev/null || { echo "Node.js 18 or later is needed" >&2; exit 1; }

casebook=casebook-service/target/casebook-service.jar
# Also after a pull: any source file newer than the last build.
if [[ ! -f $service || ! -f $casebook || -n $(find casebook-service/src shop-service/src examples/*/src strutwork/*/src -type f -newer "$casebook" -print -quit) ]]; then
  echo "Building (a few minutes the first time)..."
  mvn -q -DskipTests clean package
fi

SHOP_PORT=${SHOP_PORT:-8081}
CASEBOOK_PORT=${CASEBOOK_PORT:-8090}
pids=()
trap 'kill "${pids[@]}" 2>/dev/null || true; wait' EXIT
trap 'exit 0' INT TERM

mkdir -p .run
PORT=$SHOP_PORT SPRING_PROFILES_ACTIVE=demo "$java" -jar "$service" >".run/$example.log" 2>&1 & pids+=($!)
PORT=$CASEBOOK_PORT SHOP_URL=http://localhost:$SHOP_PORT BOOKINGS_URL=http://localhost:$SHOP_PORT CASEBOOK_CONFIG=examples/$example.yml SPRING_PROFILES_ACTIVE=demo "$java" -jar "$casebook" >.run/casebook.log 2>&1 & pids+=($!)

wait_for() {
  for _ in $(seq 1 90); do
    curl -fs -o /dev/null "http://localhost:$1$4" && return 0
    kill -0 "$2" 2>/dev/null || break
    sleep 1
  done
  echo "$3 did not start; see .run/$3.log" >&2
  exit 1
}
wait_for "$SHOP_PORT" "${pids[0]}" "$example" "$ready"
wait_for "$CASEBOOK_PORT" "${pids[1]}" casebook /actuator/health
echo "Casebook is running at http://localhost:$CASEBOOK_PORT"
wait
