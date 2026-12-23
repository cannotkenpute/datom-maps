#!/bin/bash
# Verify the datom.maps custom DNS server + TLS vhost on sol.
# Run locally: bash scripts/verify-sol-dns.sh
set -u
SOL=68.183.229.229
echo "== DNS (custom server on sol:5353) =="
for n in datom.maps www.datom.maps api.datom.maps tiles.datom.maps a.b.datom.maps; do
  printf '%-22s -> %s\n' "$n" "$(dig +short @$SOL -p 5353 "$n" A | tr '\n' ' ')"
done
echo "-- non-zone names still forwarded upstream --"
printf '%-22s -> %s\n' "example.com" "$(dig +short @$SOL -p 5353 example.com A | head -1)"
echo
echo "== public DNS (expected: NO ANSWER — .maps not delegated) =="
printf '%-22s -> %s\n' "datom.maps (public)" "$(dig +short datom.maps A | tr '\n' ' ' || true)"
echo
echo "== HTTPS via SNI mux on sol:443 (self-signed) =="
curl -sk -m 8 --resolve datom.maps:443:$SOL https://datom.maps/health -w '  /health -> %{http_code} (%{size_download}B)\n'
curl -sk -m 8 --resolve datom.maps:443:$SOL https://datom.maps/ -o /dev/null -w '  / -> %{http_code} (%{size_download}B)\n'
curl -sk -m 8 --resolve api.datom.maps:443:$SOL https://api.datom.maps/api/cities -o /dev/null -w '  /api/cities -> %{http_code} (%{size_download}B)\n'
echo
echo "== HTTP :80 -> 301 =="
curl -s -m 5 -H 'Host: datom.maps' http://$SOL/ -o /dev/null -w '  http://datom.maps/ -> %{http_code} -> %{redirect_url}\n'
