#!/bin/sh
# One installable SDK package. Maven produces only the headless backend.
set -eu
cd "$(dirname "$0")"
profile=${PROFILE:-release}
case "$profile" in
    release) set -- --release ;;
    debug) set -- ;;
    *) echo 'PROFILE must be debug or release' >&2; exit 2 ;;
esac
mvn -B -ntp package
cargo build --manifest-path manager/Cargo.toml --locked --target-dir target/native "$@"
out=target/plugin
mkdir -p "$out"
cp src/main/resources/manifest.json src/main/resources/THIRD-PARTY*.txt target/backend/bridge.jar "$out/"
install -m 755 src/main/resources/bridge "$out/bridge"
install -m 755 "target/native/$profile/bridge-manager" "$out/bridge-manager"
printf 'Bridge provider: %s/%s\n' "$PWD" "$out"
