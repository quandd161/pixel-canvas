#!/usr/bin/env bash
# Usage: loadtest/failover.sh kafka-2 kill     (or pause: the process hangs instead of dying)
# Breaks one service of compose.ha.yml while 100 people paint, and shows what they notice. Fails if a
# pixel got lost or the outage was longer than MAX_SILENCE_MS.
# Start the cluster with CANVAS_KEYPREFIX=loadtest CANVAS_COOLDOWN=1s CANVAS_LIMITS_PERIP=false.
set -euo pipefail
cd "$(dirname "$0")/.."
service=$1 action=$2

compose() { docker compose -f compose.yml -f compose.ha.yml --profile cluster "$@"; }
# The heatmap counts every pixel of the log exactly once. The parameter goes around the cache of nginx.
in_log() {
  curl -sf "http://localhost:8090/api/heatmap?$RANDOM" | sed 's/.*\[//; s/\].*//' \
    | awk -F, '{ for (i = 1; i <= NF; i++) sum += $i; print sum }'
}

before=$(in_log)
report=$(mktemp)
URL=ws://localhost:8090/ws CONNECTIONS=100 PIXELS_PER_SEC=50 VUS=10 RAMP_SEC=3 DURATION_SEC=${DURATION_SEC:-35} \
  RECONNECT=1 loadtest/run.sh > "$report" 2>&1 &
load=$!
sleep 10
if [[ $service != none ]]; then
  compose "$action" "$service" 2> /dev/null
  repair() { if [[ $action == pause ]]; then compose unpause "$service"; else compose start "$service"; fi 2> /dev/null; }
  trap repair EXIT
fi
wait "$load" || true # k6 reports the missed latency target as a failure
sleep 1
after=$(in_log)

value() { awk -v name="$1" '$1 ~ "^" name "\\.*:$" { print $2 }' "$report"; }
sent=$(value pixels_sent) refused=$(value pixels_rejected) closed=$(value unexpected_closes)
silence=$(grep -oP 'silence_ms.*max=\K[0-9]+' "$report") || { cat "$report"; exit 1; }
logged=$((after - before))
echo "$service $action: sent $sent, refused ${refused:-0}, in the log $logged," \
  "longest silence $silence ms, connections closed ${closed:-0}"
rm "$report"

# More in the log than expected is fine: Kafka can store a pixel although its answer came too late.
lost=$((sent - ${refused:-0} - logged))
if ((lost > 0)); then
  echo "$lost pixels were neither refused nor written to the log" >&2
  exit 1
fi
if ((silence > ${MAX_SILENCE_MS:-20000})); then
  echo "The outage was too long" >&2
  exit 1
fi
