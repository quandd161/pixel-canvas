#!/usr/bin/env bash
# Usage: CONNECTIONS=10000 PIXELS_PER_SEC=50 loadtest/crowd.sh [compose project]
# Measures the simple cluster with thousands of viewers. Start it with
# CANVAS_KEYPREFIX=loadtest CANVAS_COOLDOWN=1s CANVAS_LIMITS_PERIP=false.
# TARGET=app goes to one node directly, without nginx. CONNECT_PER_SEC says how fast they arrive. With HTTPS
# turned on, everybody uses it. Run it twice: the first run warms up the JVMs.
set -euo pipefail
project=${1:-pixel-canvas} target=${TARGET:-nginx}

url="" groups=()
for service in nginx app redis kafka; do
  for id in $(docker ps -q --no-trunc -f "label=com.docker.compose.project=$project" -f "label=com.docker.compose.service=$service"); do
    # The address of the container, because the published port goes through a proxy process of Docker.
    if [[ $service == "$target" && -z $url ]]; then
      address=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$id")
      url="ws://$address:$([[ $service == app ]] && echo 8080 || echo 80)"
      [[ $(curl -s -o /dev/null -w '%{redirect_url}' "http${url#ws}/") != https:* ]] || url="wss://$address:443"
    fi
    name=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.container-number"}}' "$id")
    groups+=("$service $name=/sys/fs/cgroup/system.slice/docker-$id.scope")
  done
done
ulimit -n 65536
echo "$url"
exec java -Xmx2g "$(dirname "$0")/Crowd.java" "$url" "${CONNECTIONS:-10000}" "${PIXELS_PER_SEC:-50}" "${DURATION_SEC:-15}" "${groups[@]}"
