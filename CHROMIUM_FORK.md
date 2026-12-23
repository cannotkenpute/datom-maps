# Chromium datom.maps fork

A thin fork of Chromium whose **DNS resolver is compiled to use only the custom
DNS server on `sol`** (`68.183.229.229:5353`, dnsmasq, authoritative for the
`datom.maps` zone). Stock Chromium/system DNS on the machine is untouched; only
this build points at the custom server.

## Files

| Path | What it does |
| --- | --- |
| `chromium-datom-dns.patch` | Patch against `chromium/src` @ `fb97260cd895` (main, 2026-12-19). Two files: `chrome/app/chrome_main.cc` (prepends `--host-resolver-rules` mapping `datom.maps` + all subdomains to `68.183.229.229`) and `net/dns/dns_config_service_linux.cc` (replaces the DnsConfig nameserver list with `DATOM_DNS_SERVER`, default `68.183.229.229:5353`). |
| `scripts/setup-sol-dns.sh` | Installs the authoritative `datom.maps` DNS server on `sol` (dnsmasq on `:5353`, systemd unit `datom-dns`), plus the nginx `datom.maps` TLS vhost + SNI route to the existing datom-maps node on `:8788`. |
| `scripts/build-chromium-datom.sh` | On `sol`: full checkout of `chromium/src`, applies the patch, `gn gen out/DatomMaps` with the datom build args, builds `chrome`. |

## Design

- **Custom DNS server (`sol`)**: `/opt/datom-dns/dnsmasq.conf` -> `port=5353`,
  `local=/datom.maps/`, `address=/datom.maps/68.183.229.229`. Port 53 is owned by
  the existing Pi-hole container, so the custom server listens on 5353.
  Everything not under `datom.maps` is forwarded to `1.1.1.1`/`8.8.8.8`.
- **Only this Chromium uses it**: the patch is compiled into this build. It
  overrides the `DnsConfig` produced by `DnsConfigServiceLinux`
  (`net/dns/dns_config_service_linux.cc`) so the network service's stub resolver
  has exactly one nameserver: `DATOM_DNS_SERVER` (default
  `68.183.229.229:5353`). On top of that, `chrome_main.cc` appends static
  `MAP` rules for `datom.maps`, `www.`, `api.`, `tiles.` and `*.datom.maps`
  so the zone apex and subdomains always resolve to `68.183.229.229`.
  Runtime override: `DATOM_DNS_SERVER=ip:port`. Compile-time opt-out:
  `-DDATOM_DNS_BUILD_DISABLED=1`.
- **TLS**: `.maps` is not delegated in the public DNS root, so no public CA
  can issue a certificate for `datom.maps`; the vhost on `sol`
  (`/etc/nginx/sites-available/datom.maps`) uses a self-signed cert (SANs for
  `datom.maps`, `www.datom.maps`, `api.datom.maps`, `tiles.datom.maps`).
  `nginx.conf` stream SNI map routes `datom.maps` -> `127.0.0.1:24444` (same
  backend as `map.datom.world`), and the location `/` proxies to the
  existing `datom-maps.service` node on `127.0.0.1:8788` (the `dao.stream.http`
  boundary).

## Verify

```bash
# DNS: authoritative answer from sol's custom server
dig +short @68.183.229.229 -p 5353 datom.maps A       # 68.183.229.229
dig +short @68.183.229.229 -p 5353 sub.datom.maps A   # 68.183.229.229

# HTTPS (self-signed)
curl -sk --resolve datom.maps:443:68.183.229.229 https://datom.maps/health   # ok

# With the forked build (after scripts/build-chromium-datom.sh on sol)
/opt/chromium-build/out/DatomMaps/chrome --headless --user-data-dir=/tmp/datom-chrome \
  --dump-dom https://datom.maps/ | head
```

`datom.maps` is NOT in public DNS: `dig +short datom.maps A` from a normal
resolver returns nothing (the `.maps` TLD has no zone delegation for it), which
is exactly why the browser build compiles the custom DNS server in.
