#!/usr/bin/env bash
set -euo pipefail

PROJ="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_ROOT="${FOGTRACE_BUILD_ROOT:-/tmp/fogtrace-build}"
GRADLE_HOME="${FOGTRACE_GRADLE_HOME:-/tmp/fogtrace-gradle}"
SEED_CACHE="${FOGTRACE_SEED_CACHE:-/Users/wjjzzd/Downloads/世界迷雾类开发/.gradle-home/caches/modules-2}"

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export GRADLE_USER_HOME="$GRADLE_HOME"

GRADLE_BIN="${GRADLE_BIN:-$HOME/.gradle/wrapper/dists/gradle-8.10.2-bin/a04bxjujx95o3nb99gddekhwo/gradle-8.10.2/bin/gradle}"
if [ ! -x "$GRADLE_BIN" ]; then
  echo "Gradle not found at $GRADLE_BIN" >&2
  exit 1
fi

CMD="${1:-debug}"
if [ "$CMD" = "clean" ]; then
  rm -rf "$BUILD_ROOT"
  echo "Cleaned $BUILD_ROOT"
  exit 0
fi

mkdir -p "$GRADLE_HOME/caches" "$BUILD_ROOT"
if [ ! -d "$GRADLE_HOME/caches/modules-2" ] && [ -d "$SEED_CACHE" ]; then
  cp -a "$SEED_CACHE" "$GRADLE_HOME/caches/modules-2"
fi

rsync -a --delete \
  --exclude='.git' \
  --exclude='dist' \
  --exclude='build' \
  --exclude='app/build' \
  --exclude='.gradle' \
  "$PROJ/" "$BUILD_ROOT/"

cd "$BUILD_ROOT"
case "$CMD" in
  debug)
    "$GRADLE_BIN" :app:assembleDebug --console=plain
    mkdir -p "$PROJ/dist"
    cp "$BUILD_ROOT/app/build/outputs/apk/debug/app-debug.apk" "$PROJ/dist/fogtrace-debug.apk"
    echo "APK -> $PROJ/dist/fogtrace-debug.apk"
    ;;
  test)
    "$GRADLE_BIN" :app:testDebugUnitTest --console=plain
    ;;
  check)
    "$GRADLE_BIN" :app:testDebugUnitTest :app:assembleDebug --console=plain
    mkdir -p "$PROJ/dist"
    cp "$BUILD_ROOT/app/build/outputs/apk/debug/app-debug.apk" "$PROJ/dist/fogtrace-debug.apk"
    echo "APK -> $PROJ/dist/fogtrace-debug.apk"
    ;;
  *)
    echo "Usage: $0 [debug|test|check|clean]" >&2
    exit 2
    ;;
esac
