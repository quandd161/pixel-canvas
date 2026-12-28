#!/bin/sh
# Gets a certificate for DOMAIN from Let's Encrypt, and a new one long before it expires. nginx takes both from
# /certs without a restart. Let's Encrypt asks for a file below http://DOMAIN/.well-known/acme-challenge/ to see
# that the domain is ours.
files=/certs/.well-known/acme-challenge
mkdir -p "$files"

tell_expiry() { # for the alert; 0 means that there is no certificate yet
  echo "certificate_expires_seconds $1" > /certs/metrics.new
  mv /certs/metrics.new /certs/metrics
}
[ -f /certs/site.pem ] || tell_expiry 0

# After too many failures Let's Encrypt refuses for an hour. So wait until the cluster has started. But not
# forever: behind some routers the domain cannot be reached from the inside, although everybody else can.
test_file=test-$(cat /proc/sys/kernel/random/uuid)
echo ok > "$files/$test_file"
for _ in $(seq 60); do
  wget -q -T 2 -O /dev/null "http://$DOMAIN/.well-known/acme-challenge/$test_file" 2> /dev/null && reached=yes && break
  sleep 2
done
rm "$files/$test_file"
[ -n "${reached:-}" ] || echo "http://$DOMAIN does not lead here, at least not from this machine. Trying anyway."

while true; do
  # Does nothing while the certificate is good for long enough and is for this domain.
  if /lego run --path /lego-data --server "$ACME_SERVER" --accept-tos --domains "$DOMAIN" --cert.name site --pem \
    --key-type EC256 --force-cert-domains --http --http.webroot /certs; then
    pause=12h
  else
    pause=1h
  fi
  pem=/lego-data/certificates/site.pem
  if [ -f "$pem" ] && ! cmp -s "$pem" /certs/site.pem; then
    cp "$pem" /certs/site.new
    chown 101 /certs/site.new # the workers of nginx read it, not only its root process
    chmod 400 /certs/site.new
    mv /certs/site.new /certs/site.pem
    expiry=$(/lego certificates list --json --path /lego-data | sed 's/.*"expirationDate":"\([0-9: -]*\) .*/\1/')
    tell_expiry "$(date -u -d "$expiry" +%s)"
  fi
  sleep "$pause"
done
