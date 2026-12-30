#!/bin/sh
set -eu
COOP_MOD_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
exec sh "$COOP_MOD_DIR/CoopBrowser/start.sh" "$@"
