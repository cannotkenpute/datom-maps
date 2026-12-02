#!/bin/sh
# Native Jolt policy suite. No simulator, network, or wallet credentials required.
set -eu
here=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
cd "$here"
jolt=${JOLT_BIN:-jolt}
for test in test-search.clj test-navigation.clj test-contribution-policy.clj test-wallet-policy.clj test-native-contributions.clj test-native-wallet.clj; do
    printf '\n== %s ==\n' "$test"
    "$jolt" "$test"
done
