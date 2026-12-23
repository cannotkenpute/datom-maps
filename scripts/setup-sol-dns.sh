#!/bin/bash
# Install the datom.maps custom DNS server on sol (68.183.229.229) and the
# nginx TLS vhost for datom.maps (SNI -> same backend as map.datom.world).
# Idempotent. Run as root on sol (or via: ssh sol 'bash -s' < scripts/setup-sol-dns.sh)
set -euo pipefail

# --- custom DNS server (dnsmasq on :5353; Pi-hole owns :53 on this host) ---
mkdir -p /opt/datom-dns
cat > /opt/datom-dns/dnsmasq.conf <<'CONF'
# datom.maps custom DNS server (sol: 68.183.229.229, UDP/TCP 5353)
# Authoritative for datom.maps; forwards everything else upstream.
port=5353
listen-address=68.183.229.229
listen-address=127.0.0.1
bind-interfaces
user=dnsmasq
no-hosts
no-resolv
server=1.1.1.1
server=8.8.8.8
cache-size=1000
log-queries
log-facility=/var/log/datom-dns.log
local=/datom.maps/
address=/datom.maps/68.183.229.229
CONF

cat > /etc/systemd/system/datom-dns.service <<'UNIT'
[Unit]
Description=Authoritative DNS for datom.maps (custom DNS server)
After=network-online.target

[Service]
Type=simple
ExecStart=/usr/sbin/dnsmasq --keep-in-foreground --conf-file=/opt/datom-dns/dnsmasq.conf --no-daemon
Restart=always
RestartSec=2

[Install]
WantedBy=multi-user.target
UNIT

id dnsmasq >/dev/null 2>&1 || useradd -r -s /usr/sbin/nologin dnsmasq
which dnsmasq >/dev/null 2>&1 || { apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq dnsmasq-base; }
touch /var/log/datom-dns.log && chown dnsmasq: /var/log/datom-dns.log
dnsmasq --test -C /opt/datom-dns/dnsmasq.conf
systemctl daemon-reload
systemctl enable datom-dns
systemctl restart datom-dns
sleep 1
systemctl is-active datom-dns

# --- nginx: SNI route + TLS vhost for datom.maps ---
if ! grep -q "datom.maps" /etc/nginx/nginx.conf; then
  cp /etc/nginx/nginx.conf /etc/nginx/nginx.conf.bak.$(date +%s)
  python3 - <<'PY'
p = "/etc/nginx/nginx.conf"
s = open(p).read()
s = s.replace("        map.datom.world     map_datoms;",
              "        map.datom.world     map_datoms;\n"
              "        datom.maps          map_datoms;\n"
              "        www.datom.maps      map_datoms;\n"
              "        api.datom.maps      map_datoms;")
open(p, "w").write(s)
PY
fi

if [ ! -f /root/cert/datom.maps/fullchain.pem ]; then
  mkdir -p /root/cert/datom.maps
  openssl req -x509 -newkey rsa:2048 -nodes -days 3650 \
    -keyout /root/cert/datom.maps/privkey.pem -out /root/cert/datom.maps/fullchain.pem \
    -subj "/CN=datom.maps" \
    -addext "subjectAltName=DNS:datom.maps,DNS:www.datom.maps,DNS:api.datom.maps,DNS:tiles.datom.maps" >/dev/null 2>&1
  chmod 600 /root/cert/datom.maps/privkey.pem
fi

cat > /etc/nginx/sites-available/datom.maps <<'CONF'
# datom.maps — same app as map.datom.world (127.0.0.1:8788), reached via SNI mux on :443
server {
    listen 80;
    listen [::]:80;
    server_name datom.maps www.datom.maps api.datom.maps;

    location /.well-known/acme-challenge/ { root /var/www/hive-acme; }
    location / { return 301 https://$host$request_uri; }
}

server {
    listen 127.0.0.1:24444 ssl http2;
    listen [::1]:24444 ssl http2;
    server_name datom.maps www.datom.maps api.datom.maps;

    ssl_certificate     /root/cert/datom.maps/fullchain.pem;
    ssl_certificate_key /root/cert/datom.maps/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    ssl_ciphers HIGH:!aNULL:!MD5;

    client_max_body_size 8m;

    location = /nodes {
        proxy_pass http://127.0.0.1:8788;
        proxy_http_version 1.1;
        proxy_set_header Host              $host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_intercept_errors on;
        error_page 502 503 504 = @nodes_cache;
    }
    location @nodes_cache {
        root /var/lib/datom-maps;
        try_files /nodes-cache.html =404;
        add_header Cache-Control "no-store";
        add_header X-Nodes-Cache "stale";
    }
    location / {
        proxy_pass http://127.0.0.1:8788;
        proxy_http_version 1.1;
        proxy_set_header Host              $host;
        proxy_set_header X-Real-IP         $remote_addr;
        proxy_set_header X-Forwarded-For   $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_set_header Upgrade           $http_upgrade;
        proxy_set_header Connection        "upgrade";
        proxy_read_timeout 60s;
        proxy_connect_timeout 10s;
    }
}
CONF
ln -sf /etc/nginx/sites-available/datom.maps /etc/nginx/sites-enabled/datom.maps
nginx -t
systemctl reload nginx
echo "datom-dns + nginx datom.maps vhost installed"
