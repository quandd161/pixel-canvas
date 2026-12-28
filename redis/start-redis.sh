#!/bin/sh
# Usage: start-redis.sh NAME PRIMARY. NAME is where the others reach this Redis, PRIMARY which one starts as
# the primary.
# Sentinel changes the role of a Redis and has it write that to its configuration. So the file has to
# survive a restart: otherwise an old primary would come back as a second one.
if [ ! -f /data/redis.conf ]; then
  printf 'appendonly yes\nreplica-announce-ip %s\n' "$1" > /data/redis.conf
  [ "$1" = "$2" ] || echo "replicaof $2 6379" >> /data/redis.conf
fi
# Redis writes its modules there too, but the image adds them on every start, and twice is an error.
sed -i '/^loadmodule/d' /data/redis.conf
exec docker-entrypoint.sh redis-server /data/redis.conf
