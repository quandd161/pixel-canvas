#!/usr/bin/env bash
# Usage: CONNECTIONS=1000 PIXELS_PER_SEC=50 loadtest/run.sh
# Paints random pixels, so start the app with its own canvas and a short cooldown:
#   --canvas.key-prefix=loadtest --canvas.cooldown=1s --canvas.limits.per-ip=false
set -euo pipefail
cd "$(dirname "$0")"

args=()
for name in URL CONNECTIONS PIXELS_PER_SEC RAMP_SEC DURATION_SEC VUS RECONNECT; do
  [[ -n "${!name:-}" ]] && args+=(-e "$name=${!name}")
done

# A machine that runs out of memory kills other programs, such as the IDE. So keep a reserve and cap k6.
available_mb=$(awk '/MemAvailable/ {print int($2 / 1024)}' /proc/meminfo)
if ((available_mb < 5000)); then
  echo "Only ${available_mb} MB of memory available, need 5000. Close some programs first." >&2
  exit 1
fi

exec docker run --rm -i --network host --memory 3g --memory-swap 3g --ulimit nofile=65536:65536 \
  grafana/k6:2.4.0 run --quiet "${args[@]}" - < canvas.js
