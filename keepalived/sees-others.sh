#!/bin/sh
# Usage: sees-others.sh ADDRESS... Succeeds if nginx answers on any of these machines, or if there are none.
[ $# -gt 0 ] || exit 0
for address; do
  wget -q -T 1 -O /dev/null "http://$address:8081/metrics" && exit 0
done
exit 1
