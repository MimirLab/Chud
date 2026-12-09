#!/usr/bin/env bash
set -euo pipefail

chud_dev_env=${CHUD_DEV_ENV:-"${XDG_CONFIG_HOME:-$HOME/.config}/chud/development.env"}
if [[ -f "$chud_dev_env" ]]; then
    source "$chud_dev_env"
fi
: "${CHUD_BUILD_ROOT:?Set CHUD_BUILD_ROOT in the private developer configuration}"
: "${CHUD_JDK:?Set CHUD_JDK to JDK21}"
: "${CHUD_RELEASE_KEYSTORE:?Set CHUD_RELEASE_KEYSTORE outside the checkout}"
: "${CHUD_RELEASE_PASSWORD_FILE:?Set CHUD_RELEASE_PASSWORD_FILE outside the checkout}"
if [[ $# -ne 2 ]]; then
    echo 'Usage: bash scripts/sign-release.sh unsigned.apk signed.apk' >&2
    exit 1
fi
chud_unsigned=$1
chud_signed=$2
"$CHUD_BUILD_ROOT/sdk/build-tools/36.0.0/zipalign" -c -P 16 4 "$chud_unsigned"
mkdir -p -- "$(dirname -- "$chud_signed")"
"$CHUD_JDK/bin/java" -jar "$CHUD_BUILD_ROOT/sdk/build-tools/36.0.0/lib/apksigner.jar" sign \
    --ks "$CHUD_RELEASE_KEYSTORE" --ks-key-alias chud-release \
    --ks-pass "file:$CHUD_RELEASE_PASSWORD_FILE" \
    --v4-signing-enabled false --out "$chud_signed" "$chud_unsigned"
"$CHUD_JDK/bin/java" -jar "$CHUD_BUILD_ROOT/sdk/build-tools/36.0.0/lib/apksigner.jar" verify --verbose "$chud_signed"
