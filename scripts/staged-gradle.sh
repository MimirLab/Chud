#!/usr/bin/env bash
set -euo pipefail

# Keep SDK state and the debug signing identity consistent across every build.
chud_repo=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
chud_dev_env=${CHUD_DEV_ENV:-"${XDG_CONFIG_HOME:-$HOME/.config}/chud/development.env"}
if [[ -f "$chud_dev_env" ]]; then
    source "$chud_dev_env"
fi
chud_stage=${CHUD_BUILD_ROOT:-"${XDG_CACHE_HOME:-$HOME/.cache}/chud/build"}
export CHUD_BUILD_ROOT="$chud_stage"
if [[ -n "${CHUD_JDK:-${JAVA_HOME:-}}" ]]; then
    export JAVA_HOME=${CHUD_JDK:-$JAVA_HOME}
else
    chud_javac=$(command -v javac || true)
    [[ -n "$chud_javac" ]] || { echo 'Set CHUD_JDK to a JDK21 installation.' >&2; exit 1; }
    export JAVA_HOME=$(dirname -- "$(dirname -- "$(readlink -f -- "$chud_javac")")")
fi
export PATH="$JAVA_HOME/bin:$PATH"
export ANDROID_HOME="$chud_stage/sdk"
export ANDROID_USER_HOME="$chud_stage/emulator"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
export GRADLE_USER_HOME="$chud_stage/gradle"

cd -- "$chud_repo"
exec ./gradlew --project-cache-dir "$chud_stage/project-cache" "-PchudOutputs=$chud_stage/outputs" "$@"
