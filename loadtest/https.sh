#!/usr/bin/env bash
# Run after DOMAIN=canvas.test loadtest/machines.sh up. Fails unless each of the three machines has its own
# certificate and accepts WebSockets over HTTPS, and only from its own pages.
set -euo pipefail
domain=canvas.test

request() { # address, then arguments of curl
  local address=$1; shift
  curl -sk --max-time 3 --resolve "$domain:443:$address" --resolve "$domain:80:$address" "$@" || true
}
socket() { # address, page that opens it
  request "$1" --http1.1 --max-time 1 -o /dev/null -w '%{http_code}' -H "Origin: $2" \
    -H 'Connection: Upgrade' -H 'Upgrade: websocket' -H 'Sec-WebSocket-Version: 13' \
    -H 'Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==' "https://$domain/ws?uid=https-test"
}
expect() { [[ $2 == "$3" ]] || { echo "$1: expected $3, but got $2" >&2; exit 1; }; }

serials=()
for address in 172.30.78.11 172.30.78.12 172.30.78.13; do
  for _ in {1..90}; do
    [[ $(request "$address" -o /dev/null -w '%{http_code}' "https://$domain/") == 200 ]] && break
    sleep 1
  done
  serial=$(openssl s_client -connect "$address:443" -servername "$domain" < /dev/null 2> /dev/null \
    | openssl x509 -noout -checkhost "$domain" -serial | tr '\n' ' ')
  echo "$address: $serial"
  [[ $serial == *"does match"* ]] || { echo "No certificate for $domain" >&2; exit 1; }
  serials+=("$serial")
  expect "http://$domain" "$(request "$address" -o /dev/null -w '%{redirect_url}' "http://$domain/x?y")" "https://$domain/x?y"
  expect "WebSocket" "$(socket "$address" "https://$domain")" 101
  expect "WebSocket from another site" "$(socket "$address" https://example.com)" 403
done
expect "Different certificates" "$(printf '%s\n' "${serials[@]}" | sort -u | wc -l)" 3
