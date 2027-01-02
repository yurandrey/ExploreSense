#!/usr/bin/env bash
# Run only on an isolated Linux CI worker. Build APKs before booting.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
: "${ANDROID_HOME:?Android SDK required}"
: "${RUNNER_TEMP:?Isolated CI runner required}"
: "${EXPLORESENSE_GEOID_ASSETS:?Qualified staged geoid required}"
out="$RUNNER_TEMP/exploresense-emulator"
mkdir -p "$out"
export ANDROID_SERIAL=emulator-5554
export ANDROID_AVD_HOME="$RUNNER_TEMP/exploresense-avd"
mkdir -p "$ANDROID_AVD_HOME"
sdkmanager="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
avdmanager="$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager"
emulator="$ANDROID_HOME/emulator/emulator"
image="system-images;android-35;google_apis;x86_64"
"$sdkmanager" --install "platform-tools" "emulator" "platforms;android-36" "$image"
# SDK installation does not put platform-tools on PATH. Use the exact
# SDK binary for timeout/cleanup and expose it to Gradle subprocesses.
adb="$ANDROID_HOME/platform-tools/adb"
test -x "$adb"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
"$adb" version
timeout 30 "$adb" start-server
printf 'no\n' | "$avdmanager" create avd --force --name exploresense-ci --package "$image"
"$emulator" -accel-check
"$emulator" -avd exploresense-ci -port 5554 -accel on -gpu swiftshader_indirect \
  -no-window -no-audio -no-boot-anim -no-snapshot -wipe-data -memory 3072 -cores 2 \
  >"$out/emulator.log" 2>&1 &
pid=$!
cleanup() {
  set +e
  timeout 30 "$adb" logcat -d >"$out/logcat.txt" 2>&1
  timeout 15 "$adb" shell dumpsys activity activities >"$out/activities.txt" 2>&1
  timeout 15 "$adb" emu kill >/dev/null 2>&1
  kill "$pid" 2>/dev/null
  wait "$pid" 2>/dev/null
}
trap cleanup EXIT
timeout 240 "$adb" wait-for-device
booted=0
for ((i=0;i<120;i++)); do
  if ! kill -0 "$pid" 2>/dev/null; then
    echo "Emulator exited before boot" >&2
    exit 1
  fi
  if [[ "$(timeout 15 "$adb" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then
    booted=1
    break
  fi
  sleep 5
done
[[ "$booted" == 1 ]] || { echo "Android boot timed out" >&2; exit 1; }
"$adb" shell getprop ro.build.version.sdk | tee "$out/api-level.txt"
"$adb" shell getprop ro.product.cpu.abi | tee "$out/abi.txt"
[[ "$(tr -d '\r\n' <"$out/api-level.txt")" == 35 ]]
[[ "$(tr -d '\r\n' <"$out/abi.txt")" == x86_64 ]]
"$adb" shell input keyevent 82
"$adb" shell settings put global window_animation_scale 0
"$adb" shell settings put global transition_animation_scale 0
"$adb" shell settings put global animator_duration_scale 0
# No provider calls or external network needed by these fixture tests.
"$adb" shell cmd connectivity airplane-mode enable
"$adb" shell svc wifi disable
"$adb" shell svc data disable
[[ "$(timeout 15 "$adb" shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]]
# Fresh results only, no stale XML from prior invocations.
rm -rf android/app/build/outputs/androidTest-results/connected
# Preserve both exit codes: Gradle failure must not bypass XML diagnostics,
# and a successful Gradle invocation must not bypass the mandatory-case gate.
gradle_status=0
(
  cd android
  ./gradlew -Px86_64 -PdisableHWAsan -Pnjobs=2 -PexploreSenseGeoidAssets="$EXPLORESENSE_GEOID_ASSETS" \
    :app:connectedWebDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.package=app.organicmaps.terrain
) 2>&1 | tee "$out/instrumentation.log" || gradle_status=$?
report_status=0
python3 tools/unix/check_exploresense_emulator_reports.py 2>&1 | tee "$out/report-gate.log" || report_status=$?
echo "Android Gradle exit=$gradle_status; mandatory report gate exit=$report_status"
if (( gradle_status != 0 )); then exit "$gradle_status"; fi
exit "$report_status"
