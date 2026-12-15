#!/bin/bash
# Recompile + install the wallet/storefronts/datom modules into dist and
# (re)start the standalone no-SQL server on 3007.
# Note: swc -d always nests the source path under <out>/evershop/src/modules,
# so we compile into a temp dir and then place each module at dist/modules/<name>.
set -e
export PATH="$HOME/.hermes/tools/node-26.12.1-linux-x64/bin:$PATH"
cd /tmp/dm-ed-c/evershop
TMP=packages/evershop/dist/modules/_tmp
rm -rf "$TMP"
node_modules/.bin/swc packages/evershop/src/modules/datom packages/evershop/src/modules/wallet packages/evershop/src/modules/storefronts \
  -d "$TMP" --config-file packages/evershop/.swcrc --copy-files --strip-leading-paths >/dev/null
SRC="$TMP/evershop/src/modules"
for m in datom wallet storefronts; do
  rm -rf "packages/evershop/dist/modules/$m"
  cp -a "$SRC/$m" "packages/evershop/dist/modules/$m"
done
rm -rf "$TMP"
echo "compiled -> packages/evershop/dist/modules/{datom,wallet,storefronts}"
