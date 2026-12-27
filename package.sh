#!/bin/sh
# Build one relocatable SDK plugin. No Java toolchain is needed on the destination.
set -eu
if [ -n "${BRIDGE_TOOLS_DIR:-}" ]; then
    case "$BRIDGE_TOOLS_DIR" in /*) ;; *) export BRIDGE_TOOLS_DIR="$PWD/$BRIDGE_TOOLS_DIR" ;; esac
fi
cd "$(dirname "$0")"
profile=${PROFILE:-release}
case "$profile" in
    release) set -- --release ;;
    debug) set -- ;;
    *) echo 'PROFILE must be debug or release' >&2; exit 2 ;;
esac
cargo build --manifest-path manager/Cargo.toml --locked --target-dir target/native "$@"
python3 package.py "$profile"
