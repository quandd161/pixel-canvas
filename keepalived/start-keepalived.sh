#!/bin/sh
# Needs SHARED_ADDRESS (with its prefix length) and INTERFACE. PEERS are the addresses of all machines, and
# ADDRESS that of this one. Without them the two find each other by multicast.
if [ -n "$PEERS" ]; then
  others=
  UNICAST="unicast_src_ip $ADDRESS
  unicast_peer {"
  for peer in $PEERS; do
    [ "$peer" != "$ADDRESS" ] || continue
    others="$others $peer"
    UNICAST="$UNICAST
    $peer"
  done
  UNICAST="$UNICAST
  }"
  PEERS=$others
fi
export UNICAST PEERS
# shellcheck disable=SC2016 # envsubst wants the names
envsubst '$SHARED_ADDRESS $INTERFACE $UNICAST $PEERS' < /etc/keepalived/keepalived.conf.template > /etc/keepalived/keepalived.conf
# Without keepalived this container is no spare. So nginx (process 1) stops too, and an alert tells.
(keepalived --dont-fork --log-console; kill -TERM 1) &
