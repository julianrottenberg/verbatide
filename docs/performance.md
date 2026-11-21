# Performance

Measured numbers for cold start, on-device transcription, memory and APK size, how they were taken, and how to take them again. They describe version 0.13.0 (commit `ec69753` of the `device-tests` branch, on top of `52f7539`) on one emulator. **They are not phone numbers.**

## Device

| | |
|---|---|
| Host | AMD Ryzen AI 5 340 w/ Radeon 840M, 12 logical CPUs, 23 GiB RAM, Linux 7.2 |
| Emulator | AVD `verbatide_api35`: Pixel 7 profile, Android 15 (API 35, Google APIs, x86_64), 4 emulated cores, 2 GiB RAM, hardware virtualisation (KVM), software GPU, no audio |
| Native code | x86_64 libraries, run natively (`-Pverbatide.extraAbis=x86_64`) |

This is an x86_64 emulator on a laptop CPU. It has no phone SoC, no big/little cores, no thermal limits and no NPU, and its storage is a host file in the page cache. Read the numbers as "the code is not slow or large in an obvious way" and as a baseline to compare later builds against on this same setup, not as what a user's phone will do. Expect a mid-range arm64 phone to be slower at decoding, probably by a factor of a few, and to load models more slowly from flash.

The machine was not idle. Another emulator (a different project's) was running on the host throughout, and the one-minute load average at the start of the runs below was 4.5 to 5 (12 logical CPUs). An earlier pair of runs at a load average of 6 to 10 gave a slower cold start (medians 949 and 1,167 ms against 901 ms), so treat cold start in particular as load sensitive.

## Numbers

Two complete runs of `scripts/measure-performance.sh` (A and B), back to back. "Runs" is the number of measurements behind each figure; medians are over all of them.

| Measurement | Result | Runs |
|---|---|---|
| Cold start of `MainActivity` (`am force-stop`, then `am start -W`), release build | **median 901 ms** TotalTime (min 823, max 1092); WaitTime median 906 ms. Per-run medians 922.5 ms and 893 ms | 20 (2 × 10) |
| APK as shipped: arm64-only release (R8, resource shrinking), unsigned, as CI builds it | **35,605,703 bytes (34.0 MiB)** | 1 (deterministic) |
| Idle PSS, release build, accessibility service on, no model installed | **29.7 MB** (29,704 and 29,814 kB) | 2 × 5 samples |
| PSS, debug build, service on, Parakeet 110M resident. Up to 0.13.1 the service loaded the model when it connected; from 0.13.2 it holds this only from the start of a recording until 10 idle minutes later | **259 to 262 MB** (258,891 and 261,804 kB). Of that, native heap 167 MB, code 58 MB | 2 × 5 samples |
| PSS, debug build, service on, Parakeet 110M installed but not yet used (0.13.2, `a2e82f4`; one run, load average 9.8 at the start) | **80.5 MB** (80,458 kB). Before 0.13.2 the same step read the 259 to 262 MB above, because the model loaded when the service connected | 5 samples |

On-device transcription of the 6.63 s test clip (`speech_sample.wav`, a LibriSpeech utterance), debug build, native x86_64 libraries. Both models returned the exact words (word error rate 0.000; Moonshine adds a comma and a full stop).

| | Moonshine Tiny (smallest by parameters) | Parakeet 110M (recommended default, smallest archive) |
|---|---|---|
| Model load, median | **852 ms** (851, 853 per run) | **1,098 ms** (1,090, 1,106) |
| Model load, first of five (after install) | 923 and 898 ms | 1,106 and 1,148 ms |
| Load runs | 2 × 5 | 2 × 5 |
| Decode time, median | **306 ms** (307, 304) | **392 ms** (389, 394) |
| Real-time factor (decode time / audio length), median | **0.046** | **0.059** |
| Real-time factor, first decode | 0.051 and 0.055 | 0.062 and 0.059 |
| Decode runs | 2 × 10 | 2 × 10 |
| PSS before load / after load | 73 / 223 MB | 112 / 259 MB |
| Peak PSS while decoding (sampled every 20 ms) | **266 MB** | **345 MB** |

The PSS figures in this table are the test process (the app plus the test classes, debug build), so they run a little above what the release app holds; the model's own share is the difference between before and after the load (about 150 MB for each model). Idle with the service on and a model loaded, `dumpsys meminfo` gives the 259 to 262 MB above.

### What not to measure

An x86_64 emulator also lists `arm64-v8a` as a supported ABI and will run the arm64 libraries through its translation layer if the APK carries only those. The first measurement here did exactly that: the same clip decoded at a real-time factor of 0.79 to 0.82 (about 14 times slower) and the models took 4.3 to 4.6 s to load. Always build with `-Pverbatide.extraAbis=x86_64` for an x86_64 emulator; both scripts choose this from the device's primary ABI (`ro.product.cpu.abi`). The same translation layer would also distort the cold start and idle memory of an arm64-only release build.

## Method

- **Build under test.** Cold start and idle memory use a release build: R8 and resource shrinking on, not debuggable (`dumpsys package` shows no `DEBUGGABLE` flag). It is built unsigned (as CI builds it), then aligned and signed with a throwaway key created for the run, never the release key. For the emulator it carries arm64-v8a and x86_64 libraries; the shipped size is measured on a separate arm64-only build. Model load, decode speed and PSS during decoding come from the instrumented test `LocalTranscriptionInstrumentedTest` in the debug build, because instrumenting needs the debug build; that code path is native decoding, so the debug build's extra Kotlin cost is small, but the memory figures include the test process and are slightly pessimistic.
- **Cold start.** `am force-stop`, Home key, 2 s pause, `am start -W -n …/.MainActivity`; `TotalTime` and `WaitTime` as reported. This is a cold process with warm file caches: the page cache is not dropped. The first launches also include ART compiling the app (the baseline profile is installed by `profileinstaller`), so the first run of a session is usually the slowest.
- **Model load and decode.** The test installs each model with the app's own downloader (checksum verified), loads it five times through `LocalTranscriber.create` (timed), decodes the clip ten times (timed, no warm-up discarded; the first decode is reported separately) and samples the process PSS every 20 ms while decoding. The timings are sent as instrumentation status keys `perf.<archive>.<name>` and logged under the tag `VerbatidePerf`.
- **Memory.** PSS (proportional set size) from `dumpsys meminfo <package>` for the app, five samples three seconds apart after the service has been on for 20 to 30 s; or from `Debug.getMemoryInfo` inside the test for the peak. The service was switched on through the Settings keys, as a user would.
- **APK size.** The file `app/build/outputs/apk/release/app-release-unsigned.apk` of `./gradlew assembleRelease`.

## Reproduce

```bash
export ANDROID_HOME=~/Android/Sdk
# a booted emulator or device; for an x86_64 emulator nothing else is needed
scripts/measure-performance.sh                  # everything, 10 cold starts
scripts/measure-performance.sh -n 20            # more cold starts
scripts/measure-performance.sh --skip-build     # reuse the APKs of the last run
scripts/measure-performance.sh --skip-model     # cold start, memory and size only
```

Output goes to `app/build/performance/`: `summary.txt` (the numbers above in one place, with the host, device, commit and load average), `cold-start.txt` (every run), `model-numbers.txt` (every key the test reported), `meminfo-*.txt` (full `dumpsys meminfo`) and the APKs. The script needs `adb`, the build tools (`zipalign`, `apksigner`), a JDK (`keytool`), and, the first time, the network for the two model downloads (about 100 MB each). It uninstalls the app and its test APK from the device (the debug build and the throwaway-signed release build cannot replace each other), so it deletes the app's data and any downloaded models on that device. For that reason it refuses a physical phone unless `--allow-physical` is given.

Compare runs only on the same machine and device, at a similar load, and say which build type was measured. Close other emulators and heavy programs first: the numbers above were not taken on a quiet machine.
