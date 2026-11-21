#!/usr/bin/env bash
# Runs the instrumented tests (app/src/androidTest) on a running emulator or a
# connected device and prints a summary. CI cannot do this (its runner has no
# KVM), so CI only compiles the test APK (assembleDebugAndroidTest).
#
#   scripts/device-tests.sh                      the only connected device
#   scripts/device-tests.sh -s emulator-5554     a specific one
#   scripts/device-tests.sh -c com.julianrottenberg.verbatide.KeystoreStoreInstrumentedTest
#   scripts/device-tests.sh --allow-physical     run on a real phone (see below)
#
# Needs the Android SDK (ANDROID_HOME, or adb on PATH) and a device that is
# already booted. It builds the app for the device's ABI: the app is arm64-only
# by default, so an x86_64 emulator gets -Pverbatide.extraAbis=x86_64.
#
# The tests switch Verbatide's accessibility service on and restore the setting
# afterwards, grant nothing to other apps, and keep their key-storage files
# apart from the app's own. The local-model tests download two models (about
# 100 MB each) into the app's data on the first run, and the APKs stay
# installed afterwards so later runs reuse them; the next uninstall removes
# them. A physical phone is refused unless --allow-physical is given, because
# the tests also use the app's real settings and history (one history entry
# per dictation test) and, for the first run, the network.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
serial="${ANDROID_SERIAL:-}"
class=""
allow_physical=0
while [ $# -gt 0 ]; do
    case "$1" in
        -s | --serial) serial="$2"; shift 2 ;;
        -c | --class) class="$2"; shift 2 ;;
        --allow-physical) allow_physical=1; shift ;;
        -h | --help) sed -n '2,24p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

adb="${ANDROID_HOME:+$ANDROID_HOME/platform-tools/}adb"
command -v "$adb" > /dev/null || { echo "adb not found: set ANDROID_HOME or put adb on PATH" >&2; exit 2; }

if [ -z "$serial" ]; then
    mapfile -t devices < <("$adb" devices | awk 'NR>1 && $2=="device" {print $1}')
    case "${#devices[@]}" in
        0) echo "no booted emulator or device: start one, or pass -s SERIAL" >&2; exit 2 ;;
        1) serial="${devices[0]}" ;;
        *) echo "several devices connected (${devices[*]}): choose with -s SERIAL" >&2; exit 2 ;;
    esac
fi
export ANDROID_SERIAL="$serial"

abis="$("$adb" -s "$serial" shell getprop ro.product.cpu.abilist | tr -d '\r')"
# The device's own ABI, not the whole list: an x86_64 emulator lists arm64-v8a
# too (it translates it), and running the arm64 libraries that way is slow.
abi="$("$adb" -s "$serial" shell getprop ro.product.cpu.abi | tr -d '\r')"
emulator="$("$adb" -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')"
sdk="$("$adb" -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')"
echo "device: $serial (SDK $sdk, ABI $abi of $abis, emulator: ${emulator:-0})"
if [ "$emulator" != "1" ] && [ "$allow_physical" != "1" ]; then
    echo "refusing to run on a physical device without --allow-physical" >&2
    exit 2
fi

args=(connectedDebugAndroidTest -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true)
case "$abi" in
    arm64-v8a) ;;
    x86_64) args+=(-Pverbatide.extraAbis=x86_64) ;;
    *) echo "unsupported ABI: $abi (the app builds arm64-v8a, plus x86_64 on request)" >&2; exit 2 ;;
esac
[ -n "$class" ] && args+=("-Pandroid.testInstrumentationRunnerArguments.class=$class")

results="$root/app/build/outputs/androidTest-results/connected"
rm -rf "$results"
status=0
(cd "$root" && ./gradlew --no-daemon "${args[@]}") || status=$?

echo
echo "== instrumented test summary =="
shopt -s globstar nullglob
xmls=("$results"/**/TEST-*.xml)
if [ ${#xmls[@]} -eq 0 ]; then
    echo "no result files under $results (the build failed before the tests ran)"
    [ "$status" -ne 0 ] || status=1
    exit "$status"
fi
# One line per test case (PASS / FAIL / SKIP), then the totals over every suite.
for f in "${xmls[@]}"; do
    awk '
        function attr(line, key,    v) {
            if (!match(line, " " key "=\"[^\"]*\"")) return ""
            v = substr(line, RSTART + length(key) + 3, RLENGTH - length(key) - 4)
            return v
        }
        function flush() { if (name != "") print state "  " cls "." name; name = "" }
        /<testcase / {
            flush()
            cls = attr($0, "classname"); sub(/^.*\./, "", cls)
            name = attr($0, "name")
            state = "PASS"
            if ($0 ~ /\/>[ \t]*$/) flush()
        }
        /<failure|<error/ { state = "FAIL" }
        /<skipped/ { state = "SKIP" }
        END { flush() }
    ' "$f"
done | sort -k2 | tee "$results/summary.txt"
pass=$(grep -c '^PASS' "$results/summary.txt" || true)
fail=$(grep -c '^FAIL' "$results/summary.txt" || true)
skip=$(grep -c '^SKIP' "$results/summary.txt" || true)
echo "total: $((pass + fail + skip)), passed: $pass, failed: $fail, skipped: $skip"
[ "$fail" -eq 0 ] || status=1
# An install failure (for example a build signed with another key still on the
# device) can leave a result file with no test cases in it: that is not a pass.
if [ $((pass + fail + skip)) -eq 0 ]; then
    echo "no test ran" >&2
    status=1
fi
exit "$status"
