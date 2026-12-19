#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

echo "==> [0/6] Gate self-tests"
python3 scripts/check_test.py

echo "==> [1/6] Secret & tracked-artifact hygiene check"
python3 scripts/check_lib.py secrets

echo "==> [2/6] Source-level module & layer dependency hygiene check"
python3 scripts/check_lib.py deps

echo "==> [3/6] Gradle :core JVM check, tests, lint & debug APK build"
./gradlew :core:verifyPureJvm :core:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-build-cache --console=plain

echo "==> [4/6] Test report verification (0 failures, 0 skipped)"
python3 scripts/check_lib.py junit

echo "==> [5/6] Lint SARIF baseline check"
python3 scripts/check_lib.py sarif

echo "==> [6/6] Debug APK & summary"
APK_PATH="app/build/outputs/apk/debug/app-debug.apk"
if [[ ! -f "$APK_PATH" ]]; then
  echo "ERROR: Missing debug APK at $APK_PATH" >&2
  exit 1
fi
APK_SIZE=$(du -h "$APK_PATH" | cut -f1)
echo "  OK: $APK_PATH ($APK_SIZE)"
echo "ALL CHECKS PASSED."
