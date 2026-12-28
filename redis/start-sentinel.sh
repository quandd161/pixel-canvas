#!/bin/sh
# Usage: start-sentinel.sh PRIMARY [ADDRESS]. ADDRESS is where the others reach this Sentinel, if it cannot
# find that out itself.
if [ ! -f /data/sentinel.conf ]; then
  cat > /data/sentinel.conf <<END
sentinel resolve-hostnames yes
sentinel announce-hostnames yes
${2:+sentinel announce-ip $2}
sentinel monitor canvas $1 6379 2
sentinel down-after-milliseconds canvas 3000
sentinel failover-timeout canvas 10000
END
fi
exec docker-entrypoint.sh redis-server /data/sentinel.conf --sentinel
