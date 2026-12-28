#!/usr/bin/env bash
# Run after loadtest/failover.sh, with --profile monitoring. Waits until the alerts are over, shows the
# mails that arrived in Mailpit, and fails if there was none about the outage or none about its end.
set -euo pipefail

subjects() { curl -sf http://localhost:8025/api/v1/messages | jq -r '.messages[].Subject'; } # newest first
for _ in {1..60}; do
  mails=$(subjects)
  if [[ $mails == *PaintingFails* && ${mails%%$'\n'*} == *"đã hết sự cố" ]]; then
    tac <<< "$mails"
    exit
  fi
  sleep 3
done
echo "Expected a mail about PaintingFails and then one about its end, but got: ${mails:-none}" >&2
exit 1
