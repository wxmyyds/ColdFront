#!/usr/bin/env bash
set -euo pipefail

apksigner=$(find "${ANDROID_HOME:?Android SDK path is required}/build-tools" -name apksigner -type f | sort -V | tail -1)
if [[ ! -x "$apksigner" ]]; then
    echo '::error::Android SDK build-tools is missing apksigner' >&2
    exit 1
fi
printf '%s\n' "$apksigner"
