#!/usr/bin/env bash
# Invoked only by GitHub Actions, inside the emulator-runner step.
set -euo pipefail

mkdir -p app/build/reports/release-smoke
trap 'adb logcat -d -v threadtime > app/build/reports/release-smoke/logcat.txt' EXIT

./gradlew connectedDebugAndroidTest --stacktrace

# Exercise the exact optimized APK from assembleRelease. The CI debug key is only used to install
# this smoke-test copy; the uploaded unsigned APK and production signing configuration are untouched.
apksigner=$(find "$ANDROID_HOME/build-tools" -mindepth 2 -maxdepth 2 -name apksigner | sort -V | tail -1)
"$apksigner" sign \
  --ks "$ANDROID_USER_HOME/debug.keystore" \
  --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android \
  --out "$RUNNER_TEMP/ColdFront-release-smoke.apk" \
  app/build/outputs/apk/release/app-release-unsigned.apk
adb install -r -g "$RUNNER_TEMP/ColdFront-release-smoke.apk"
# connectedDebugAndroidTest may uninstall the test APK after completing its suite. Reinstall it explicitly
# before running the same instrumentation class against the optimized release app.
test_apk=$(find app/build/outputs/apk/androidTest -name '*androidTest*.apk' -type f | head -1)
test -n "$test_apk"
adb install -r -t -g "$test_apk"
adb shell am force-stop io.github.wxmyyds.coldfront
adb shell am force-stop io.github.wxmyyds.coldfront.test

adb logcat -c
adb shell am instrument -w -r \
  -e class io.github.wxmyyds.coldfront.ui.ReleaseSmokeTest \
  io.github.wxmyyds.coldfront.test/androidx.test.runner.AndroidJUnitRunner \
  | tee app/build/reports/release-smoke/instrumentation.txt
# am instrument can exit zero even when JUnit fails, so require the runner's success result.
grep -Fq 'OK (1 test)' app/build/reports/release-smoke/instrumentation.txt
