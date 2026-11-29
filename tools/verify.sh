#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
bash tools/static_checks.sh
echo 'Static checks passed; starting Gradle build.'
bash gradlew --no-daemon clean lintDebug lintRelease testDebugUnitTest assembleDebug assembleRelease bundleRelease assembleDebugAndroidTest "$@"
echo 'Gradle build passed; computing checksums.'
sha256sum app/build/outputs/apk/debug/app-debug.apk app/build/outputs/bundle/release/app-release.aab
echo 'Verification passed.'
