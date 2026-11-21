#!/usr/bin/env bash
# Measures cold start, memory, on-device transcription speed and APK size, and
# writes the raw numbers to a directory. docs/performance.md explains the
# method and holds the numbers from the last run.
#
#   scripts/measure-performance.sh [-s SERIAL] [-n RUNS] [-o OUTDIR] [--skip-build] [--skip-model] [--allow-physical]
#
# Needs a booted emulator or device (see scripts/device-tests.sh), the Android
# SDK (adb, build-tools for zipalign and apksigner) and a JDK. The numbers are
# only comparable between runs on the same machine and device.
#
# What it does:
#  1. Builds the release APK twice, unsigned: arm64-only (what ships: its size
#     is the APK size) and arm64 + x86_64 (so it runs on an x86_64 emulator).
#  2. Runs the instrumented transcription test on the debug build (model load
#     time, real-time factor, PSS before and after the load and at the peak of
#     a decode), then reads PSS with the accessibility service on and a model
#     installed but not yet used (the service loads it only when a recording
#     starts). The first run downloads the models (about 100 MB each).
#  3. Uninstalls the debug build, signs the release build with a throwaway key
#     made for this run (never the release key), installs it and times RUNS
#     cold starts of MainActivity (`am force-stop`, then `am start -W`).
#  4. Switches the accessibility service on in the release build and reads its
#     PSS from `dumpsys meminfo` while idle, with no model installed.
#
# It uninstalls Verbatide from the device, which deletes the app's history,
# keys and models there. A physical phone is therefore refused unless
# --allow-physical is given.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
serial="${ANDROID_SERIAL:-}"
runs=10
out="$root/app/build/performance"
build=1
model=1
allow_physical=0
while [ $# -gt 0 ]; do
    case "$1" in
        -s | --serial) serial="$2"; shift 2 ;;
        -n | --runs) runs="$2"; shift 2 ;;
        -o | --out) out="$2"; shift 2 ;;
        --skip-build) build=0; shift ;;
        --skip-model) model=0; shift ;;
        --allow-physical) allow_physical=1; shift ;;
        -h | --help) sed -n '2,27p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

sdk="${ANDROID_HOME:?set ANDROID_HOME}"
adb="$sdk/platform-tools/adb"
bt="$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)"
if [ -z "$serial" ]; then
    mapfile -t devices < <("$adb" devices | awk 'NR>1 && $2=="device" {print $1}')
    [ "${#devices[@]}" -eq 1 ] || { echo "need exactly one booted device (or pass -s): found ${#devices[@]}" >&2; exit 2; }
    serial="${devices[0]}"
fi
export ANDROID_SERIAL="$serial"
a() { "$adb" -s "$serial" "$@"; }
if [ "$(a shell getprop ro.kernel.qemu | tr -d '\r')" != "1" ] && [ "$allow_physical" != "1" ]; then
    echo "refusing to run on a physical device without --allow-physical: this uninstalls Verbatide and deletes its data" >&2
    exit 2
fi
pkg=com.julianrottenberg.verbatide
svc="$pkg/$pkg.WhisperAccessibilityService"
mkdir -p "$out"
: > "$out/summary.txt"
say() { echo "$*" | tee -a "$out/summary.txt"; }

median() { sort -n | awk '{v[NR]=$1} END {if (NR%2) print v[(NR+1)/2]; else printf "%.1f\n", (v[NR/2]+v[NR/2+1])/2}'; }

abis="$(a shell getprop ro.product.cpu.abilist | tr -d '\r')"
# The device's own ABI: an x86_64 emulator also lists arm64-v8a (translated, slow).
abi="$(a shell getprop ro.product.cpu.abi | tr -d '\r')"
extra=()
[ "$abi" = x86_64 ] && extra=(-Pverbatide.extraAbis=x86_64)

say "host:   $(grep -m1 'model name' /proc/cpuinfo | sed 's/.*: //'), $(awk '/MemTotal/ {printf "%.0f GiB RAM", $2/1048576}' /proc/meminfo), $(uname -sr)"
say "device: $serial, $(a shell getprop ro.product.model | tr -d '\r'), Android $(a shell getprop ro.build.version.release | tr -d '\r') (SDK $(a shell getprop ro.build.version.sdk | tr -d '\r')), ABIs $abis"
say "cpu:    $(nproc) logical CPUs, load average at start: $(cut -d" " -f1-3 /proc/loadavg)"
say "date:   $(date -u +%Y-%m-%dT%H:%MZ)  commit: $(git -C "$root" rev-parse --short HEAD)"

# --- 1. builds ---
arm="$out/verbatide-arm64-release-unsigned.apk"
dev="$out/verbatide-device-release-unsigned.apk"
if [ "$build" = 1 ]; then
    (cd "$root" && ./gradlew --no-daemon -q assembleRelease && cp app/build/outputs/apk/release/app-release-unsigned.apk "$arm")
    if [ ${#extra[@]} -gt 0 ]; then
        (cd "$root" && ./gradlew --no-daemon -q assembleRelease "${extra[@]}" && cp app/build/outputs/apk/release/app-release-unsigned.apk "$dev")
    else
        cp "$arm" "$dev"
    fi
fi
say "apk size (arm64-only release, unsigned, as built by CI): $(stat -c %s "$arm") bytes ($(awk -v b="$(stat -c %s "$arm")" 'BEGIN {printf "%.1f MiB", b/1048576}'))"

# --- 2. transcription and memory on the debug build (models installed) ---
pss() { a shell dumpsys meminfo "$pkg" | awk '/TOTAL PSS:/ {print $3; exit} /^ *TOTAL +[0-9]/ {print $2; exit}'; }
settings_before="$(a shell settings get secure enabled_accessibility_services | tr -d '\r')"
enabled_before="$(a shell settings get secure accessibility_enabled | tr -d '\r')"
restore() {
    if [ "$settings_before" = "null" ]; then a shell settings delete secure enabled_accessibility_services > /dev/null
    else a shell settings put secure enabled_accessibility_services "$settings_before"; fi
    if [ "$enabled_before" = "null" ]; then a shell settings delete secure accessibility_enabled > /dev/null
    else a shell settings put secure accessibility_enabled "$enabled_before"; fi
}
trap restore EXIT
if [ "$model" = 1 ]; then
    # A release build from an earlier run is signed with another key: remove
    # it (and its data, models included) so the debug build can be installed.
    a uninstall "$pkg.test" > /dev/null 2>&1 || true
    a uninstall "$pkg" > /dev/null 2>&1 || true
    a logcat -c
    # The first run downloads the models (about 100 MB each) into the app's data.
    (cd "$root" && scripts/device-tests.sh -s "$serial" --allow-physical \
        -c com.julianrottenberg.verbatide.LocalTranscriptionInstrumentedTest) > "$out/transcription-run.log" 2>&1 || true
    a logcat -d -s VerbatidePerf:I | sed -n 's/.*VerbatidePerf: *\([^ ]*\.[a-z_]*=.*\)$/\1/p' > "$out/model-numbers.txt"
    say "on-device transcription (debug build, x86_64 emulator; raw lines in model-numbers.txt):"
    sed 's/^/  /' "$out/model-numbers.txt" | tee -a "$out/summary.txt"
    # Debug app with a model installed: the service must not load it until a
    # recording starts, so this should stay close to the idle figure.
    a shell am force-stop "$pkg"
    a shell settings delete secure enabled_accessibility_services > /dev/null
    sleep 1
    a shell settings put secure enabled_accessibility_services "$svc"
    a shell settings put secure accessibility_enabled 1
    sleep 30
    installed=()
    for i in 1 2 3 4 5; do installed+=("$(pss)"); sleep 3; done
    a shell dumpsys meminfo "$pkg" > "$out/meminfo-service-model-installed.txt"
    say "PSS, debug build, service on, model installed, no dictation yet (5 samples): median $(printf '%s\n' "${installed[@]}" | median) kB"
    restore
fi

# --- 3. cold start on a non-debuggable build ---
keytool="$(command -v keytool || true)"
if [ -z "$keytool" ]; then
    java_bin="$(command -v java)" && keytool="$(dirname "$(readlink -f "$java_bin")")/keytool"
fi
[ -x "$keytool" ] || { echo "keytool not found: put a JDK on PATH or set JAVA_HOME" >&2; exit 2; }
key="$out/throwaway.p12"
rm -f "$key"
"$keytool" -genkeypair -keystore "$key" -storetype PKCS12 -storepass perftest -keypass perftest -alias perf \
    -keyalg RSA -keysize 2048 -validity 2 -dname "CN=verbatide perf run" > /dev/null 2>&1
signed="$out/verbatide-device-release-signed.apk"
"$bt/zipalign" -f -p 4 "$dev" "$out/aligned.apk"
"$bt/apksigner" sign --ks "$key" --ks-pass pass:perftest --key-pass pass:perftest --out "$signed" "$out/aligned.apk"
rm -f "$out/aligned.apk" "$key"
# The debug build is signed with another key: remove it (and its data) first.
a uninstall "$pkg.test" > /dev/null 2>&1 || true
a uninstall "$pkg" > /dev/null 2>&1 || true
a install -r "$signed" > /dev/null
debuggable="$(a shell dumpsys package "$pkg" | grep -c 'DEBUGGABLE' || true)"
say "measured build: release (R8, resource shrinking), debuggable flag present: $debuggable, signed with a throwaway key, ABIs: $(unzip -l "$signed" | grep -o 'lib/[a-z0-9_-]*/' | sort -u | tr '\n' ' ')"

a shell input keyevent KEYCODE_WAKEUP
a shell wm dismiss-keyguard
a shell pm grant "$pkg" android.permission.RECORD_AUDIO 2> /dev/null || true
total=() wait_=()
: > "$out/cold-start.txt"
for i in $(seq 1 "$runs"); do
    a shell am force-stop "$pkg"
    a shell input keyevent KEYCODE_HOME
    sleep 2
    r="$(a shell am start -W -n "$pkg/.MainActivity" | tr -d '\r')"
    t="$(sed -n 's/^TotalTime: //p' <<< "$r")"
    w="$(sed -n 's/^WaitTime: //p' <<< "$r")"
    echo "run $i: TotalTime=$t WaitTime=$w" >> "$out/cold-start.txt"
    total+=("$t"); wait_+=("$w")
done
say "cold start, MainActivity ($runs runs): TotalTime median $(printf '%s\n' "${total[@]}" | median) ms (min $(printf '%s\n' "${total[@]}" | sort -n | head -1), max $(printf '%s\n' "${total[@]}" | sort -n | tail -1)); WaitTime median $(printf '%s\n' "${wait_[@]}" | median) ms; first run ${total[0]} ms"

# --- 4. idle memory with the service on, no model installed ---
a shell am force-stop "$pkg"
a shell settings delete secure enabled_accessibility_services > /dev/null
sleep 1
a shell settings put secure enabled_accessibility_services "$svc"
a shell settings put secure accessibility_enabled 1
sleep 20
a shell dumpsys accessibility | grep -q WhisperAccessibilityService || say "WARNING: service not bound"
idle=()
for i in 1 2 3 4 5; do idle+=("$(pss)"); sleep 3; done
a shell dumpsys meminfo "$pkg" > "$out/meminfo-idle-service-on.txt"
say "idle PSS, release build, accessibility service on, no model installed (5 samples): median $(printf '%s\n' "${idle[@]}" | median) kB"
restore

trap - EXIT
echo
echo "raw output in $out"
