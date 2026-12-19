#!/usr/bin/env python3
"""Build the compact IPv4→country table for datom.maps.mobile.geo.

Reads the ipdeny.com per-country blocks (all-zones.tar.gz) and writes
geo-ipv4.bin: 4-byte little-endian record count, then records of
{start u32 BE, end u32 BE, 2 ASCII country bytes}, sorted by start.

    python3 scripts/build-geo.py <all-zones.tar.gz> <out.bin>
"""
import ipaddress, os, struct, sys, tarfile, tempfile

def main():
    if len(sys.argv) < 3:
        print(__doc__); sys.exit(2)
    src, out = sys.argv[1], sys.argv[2]
    tmp = tempfile.mkdtemp()
    with tarfile.open(src) as t:
        t.extractall(tmp)
    rows = []
    for f in os.listdir(tmp):
        if not f.endswith('.zone'):
            continue
        cc = f[:-5].upper()
        if cc == 'ZZ':
            continue  # ipdeny's reserved/unknown blocks overlap real countries
        with open(os.path.join(tmp, f)) as fh:
            for line in fh:
                line = line.strip()
                if not line:
                    continue
                try:
                    net = ipaddress.ip_network(line, strict=False)
                except ValueError:
                    continue
                rows.append((int(net.network_address), int(net.broadcast_address), cc))
    rows.sort()
    with open(out, 'wb') as o:
        o.write(struct.pack('<I', len(rows)))
        for s, e, cc in rows:
            o.write(struct.pack('>II', s, e))
            o.write(cc.encode('ascii').ljust(2, b' '))
    print(f"wrote {out}: {len(rows)} ranges, {os.path.getsize(out)} bytes")

if __name__ == '__main__':
    main()
