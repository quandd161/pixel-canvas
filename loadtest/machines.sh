#!/usr/bin/env bash
# Pretends to have three machines, and runs compose.machine.yml on them. Run ./mvnw package first.
#   loadtest/machines.sh up            the canvas is then at http://172.30.78.10
#   loadtest/machines.sh kill 1        the power fails; "start 1" turns the machine on again
#   loadtest/machines.sh cut 1         the network cable is pulled out; "join 1" puts it back
#   loadtest/machines.sh split 1       only the other two machines cannot reach it, but users can; also "join 1"
#   loadtest/machines.sh compose 1 ps  docker compose on one of them
#   loadtest/machines.sh down          deletes everything
# loadtest/failover.sh measures what painters notice. COMPOSE_PROFILES=cluster,monitoring adds the monitoring,
# and DOMAIN=canvas.test HTTPS with a test certificate.
set -euo pipefail
cd "$(dirname "$0")/.."

outer() { docker compose --env-file /dev/null -f loadtest/machines.yml "$@"; }
on() { local n=$1; shift; outer exec -T "machine-$n" "$@"; }

action=${1:-} n=${2:-}
[[ $action == @(up|down) || $n == [123] ]] || { sed -n '2,8s/^# *//p' "$0"; exit 2; }
case $action in
  up)
    outer up -d --wait
    # Build once here and copy, instead of downloading everything three times.
    # The addresses do not matter for that, but have to be valid.
    build() { MACHINE=1 ADDRESS=127.0.0.1 MACHINE_1='' MACHINE_2='' MACHINE_3='' SHARED_ADDRESS='' INTERFACE='' \
      COMPOSE_PROFILES=${COMPOSE_PROFILES:-cluster} docker compose --env-file /dev/null \
      -f compose.yml -f compose.machine.yml "$@"; }
    build build --quiet
    # Without Grafana: it is large, and no browser could reach it in there.
    mapfile -t images < <(build config --images | grep -v ^grafana/ | sort -u)
    for image in "${images[@]}"; do docker image inspect "$image" > /dev/null 2>&1 || docker pull -q "$image"; done
    install() {
      docker save "${images[@]}" | on "$1" docker load -q > /dev/null
      on "$1" sh -c 'docker compose up -d --no-build --wait --wait-timeout 180 \
        $(docker compose config --services | grep -vx grafana)' 2>&1 | tail -n 3
    }
    pids=()
    for i in 1 2 3; do install "$i" & pids+=($!); done
    for pid in "${pids[@]}"; do wait "$pid"; done
    ;;
  down) outer down -v ;;
  kill) outer kill "machine-$n" ;;
  start) outer start "machine-$n" ;;
  cut)
    on "$n" sh -c 'for table in "iptables -t mangle" arptables; do
      $table -I INPUT -i eth0 -j DROP && $table -I OUTPUT -o eth0 -j DROP || exit
    done; iptables -t mangle -I FORWARD -i eth0 -j DROP && iptables -t mangle -I FORWARD -o eth0 -j DROP'
    ;;
  split)
    on "$n" sh -c 'for other in $MACHINE_1 $MACHINE_2 $MACHINE_3; do
      [ $other = $ADDRESS ] || { iptables -t mangle -I PREROUTING -s $other -j DROP
        iptables -t mangle -I POSTROUTING -d $other -j DROP; }
    done'
    ;;
  join) on "$n" sh -c 'iptables -t mangle -F; arptables -F' ;;
  compose) on "$n" docker compose "${@:3}" ;;
esac
