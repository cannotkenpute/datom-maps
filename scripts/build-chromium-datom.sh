#!/bin/bash
# Build the datom.maps Chromium fork on sol.
# Prereqs on sol:
#   /opt/chromium-full        full chromium/src checkout (git fetch --depth 1)
#   /opt/depot_tools          depot_tools on PATH
#   /opt/chromium-build       build dir (gn args in out/DatomMaps/args.gn)
# The patch is ~/chromium-datom-dns.patch (see CHROMIUM_FORK.md).
set -euo pipefail

SRC=/opt/chromium-full
OUT=out/DatomMaps
PATCH=${PATCH:-/opt/chromium-datom-dns.patch}

export PATH=/opt/depot_tools:$PATH
export DEPOT_TOOLS_WIN_TOOLCHAIN=0

cd "$SRC"
if [ -f "$PATCH" ]; then
  git apply --check "$PATCH" 2>/dev/null && git apply "$PATCH" || echo "patch already applied (or needs manual merge)"
fi

# build deps (Ubuntu 24.04) — idempotent
if [ ! -f /opt/chromium-deps-installed ]; then
  ./build/install-build-deps.sh --no-arm --no-chromeos-fonts --no-nacl 2>&1 | tail -5
  touch /opt/chromium-deps-installed
fi

# hooks (once; downloads gn/ninja/clang etc. as needed)
if [ ! -f "$SRC/build/util/LASTCHANGE" ]; then
  gclient sync --nohooks 2>&1 | tail -3 || true
fi
gclient runhooks 2>&1 | tail -5 || true

mkdir -p out
if [ ! -f "$OUT/args.gn" ]; then
  mkdir -p "$OUT"
  cat > "$OUT/args.gn" <<'GN'
is_debug = false
is_component_build = false
symbol_level = 0
blink_symbol_level = 0
v8_symbol_level = 0
enable_nacl = false
# datom.maps fork: DNS pinning compiled in (chrome_main.cc + dns_config_service_linux.cc),
# default DATOM_DNS_SERVER = 68.183.229.229:5353.
GN
fi

gn gen "$OUT"
autoninja -C "$OUT" chrome

echo "BUILT: $SRC/$OUT/chrome"
"$SRC/$OUT/chrome" --version
