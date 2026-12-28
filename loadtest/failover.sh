#!/usr/bin/env bash
# Usage: loadtest/failover.sh kafka-2 kill     (or pause: the process hangs instead of dying)
# Breaks one service of compose.ha.yml while 100 people paint, and shows what they notice. Fails if a
# pixel got lost, was painted twice, or got no answer, or if the outage was longer than MAX_SILENCE_MS.
# Start the cluster with CANVAS_KEYPREFIX=loadtest CANVAS_COOLDOWN=1s CANVAS_LIMITS_PERIP=false.
set -euo pipefail
cd "$(dirname "$0")/.."
service=$1 action=$2

address=172.30.77.10 # shared by both nginx

compose() { docker compose -f compose.yml -f compose.ha.yml --profile cluster "$@"; }
before=$(curl -sf "http://$address/api/history?$RANDOM" | jq .pixels)
report=$(mktemp)
URL=ws://$address/ws CONNECTIONS=100 PIXELS_PER_SEC=50 VUS=10 RAMP_SEC=3 DURATION_SEC=${DURATION_SEC:-40} \
  RECONNECT=1 loadtest/run.sh > "$report" 2>&1 &
load=$!
sleep 10
if [[ $service != none ]]; then
  compose "$action" "$service" 2> /dev/null
  repair() { if [[ $action == pause ]]; then compose unpause "$service"; else compose start "$service"; fi 2> /dev/null; }
  trap repair EXIT
fi
wait "$load" || true # k6 reports the missed latency target as a failure
if [[ $service != none ]]; then # reading the whole log needs every broker to answer
  repair
  trap - EXIT
fi
for _ in {1..20}; do curl -sf -o /dev/null "http://$address/api/history?$RANDOM" && break; sleep 1; done
read -r logged positions < <(python3 loadtest/log.py "http://$address" "$before")

value() { awk -v name="$1" '$1 ~ "^" name "\\.*:$" { print $2 }' "$report"; }
sent=$(value pixels_sent) confirmed=$(value pixels_confirmed) refused=$(value pixels_rejected)
unanswered=$(value pixels_unanswered) repeated=$(value pixels_repeated) closed=$(value unexpected_closes)
silence=$(grep -oP 'silence_ms.*max=\K[0-9]+' "$report") || { cat "$report"; exit 1; }
echo "$service $action: sent $sent, confirmed $confirmed, refused ${refused:-0}, sent again ${repeated:-0}," \
  "in the log $logged, twice $((logged - positions)), longest silence $silence ms, connections closed ${closed:-0}"
rm "$report"

# More in the log than confirmed is fine: the last answer can get lost, or come after the client gave up.
if ((confirmed > positions)); then
  echo "$((confirmed - positions)) confirmed pixels are not in the log" >&2
  exit 1
fi
if ((${unanswered:-0} > 0)); then
  echo "$unanswered pixels were neither confirmed nor refused" >&2
  exit 1
fi
if ((logged > positions)); then
  echo "$((logged - positions)) pixels were written twice" >&2
  exit 1
fi
if ((silence > ${MAX_SILENCE_MS:-20000})); then
  echo "The outage was too long" >&2
  exit 1
fi
