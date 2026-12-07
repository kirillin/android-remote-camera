#!/usr/bin/env bash
set -euo pipefail

XAUTH=/tmp/.docker.xauth
rm -f "$XAUTH"
touch "$XAUTH"

if command -v xauth >/dev/null 2>&1; then
    xauth nlist "$DISPLAY" | sed -e 's/^..../ffff/' | xauth -f "$XAUTH" nmerge -
else
    echo "xauth not found; install x11-xserver-utils or equivalent" >&2
    exit 1
fi

docker compose up --build "$@"
