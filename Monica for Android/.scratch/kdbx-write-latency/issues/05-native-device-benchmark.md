Part of: kdbx-write-latency
Type: task
Status: completed on emulator; physical-device confirmation pending
Blocked by: 02

## Question

With `libmonica_rust_jni.so` packaged for the tested ABI, run the same-parameter Argon2d/KDBX benchmark on named devices and compare native C, forced Kotlin fallback, and K2PA's native path where its API is semantically applicable. Record native-hit/fallback markers, KDF-only and full-encode medians/p95, thermal state, and exact KDBX parameters. Produce the evidence needed to choose reference C build flags versus an optimized full-context libargon2 implementation.

## Emulator run: 2026-09-27

### Device and build

- Target: `emulator-5554`, model/product `sdk_gphone16k_x86_64`, Android 17 / API 37.
- Runtime ABI: primary `x86_64`; `ro.product.cpu.abilist` also contains `arm64-v8a`. The app installed as `primaryCpuAbi=arm64-v8a` and runs through `libndk_translation.so`. This is arm64 code under the emulator's translation layer, not native arm64 hardware and not a physical-device result.
- Thermal/battery: thermal status `0` before and after; skin `30.1 C`, battery sensor `30.2 C` after; battery level `100%`. No thermal throttling was reported. Temperature was sampled before/after the run, not for every sample.
- Branch: `no-bitwarden`; source HEAD `f55651676542e815a4aeddefad1713ccaa80fc2e`. The worktree was already dirty; the benchmark test was an additional uncommitted file. App BuildConfig SHA: `f556516`.
- Build: Debug, version `1.0.314-26092712-03`, package `takagi.ru.monica`.
- APK: `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.314-26092712-03.APK`; SHA-256 `c2567cbc98976cf8e9a4ba200844c65ecd2ee3a6b6e8fb5c282d5046c3436a85`. `apksigner verify --verbose` passed; APK contains `lib/arm64-v8a/libmonica_rust_jni.so` (739,520 bytes).
- Test APK: `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`; SHA-256 `e0b5affbb0c269dcfd8bc99a6721096c120261d908a52a09f1a1f4e38d4d59ce`.

### Method

The diagnostic-only instrumentation test is [KdbxNativeArgon2BenchmarkTest.kt](../../../app/src/androidTest/java/takagi/ru/monica/rustcore/KdbxNativeArgon2BenchmarkTest.kt). It uses Argon2d v1.3, 64 MiB memory, 41 iterations, parallelism 2, 32-byte output, a deterministic 32-byte password input and 32-byte salt; KDBX secret and associated data are absent. Each backend had one warm-up and ten formal samples, interleaved in `rust-jni`, `kotpass-kotlin`, `k2pa-argon2kt` order.

The encode fixture is a generated one-entry KDBX with a deterministic pseudorandom Notes payload. Result size was 363,485-363,517 bytes. KDF-only time measures the KDF call path (including JNI conversion for Rust); encode time wraps Kotpass `KeePassDatabase.encode` into a `ByteArrayOutputStream`. Encode includes XML serialization/compression, KDF, encryption and KDBX framing; it excludes source load/decode, revision hashing, temporary artifact handling, final file replacement, SAF and remote work.

K2PA is semantically comparable for this fixture only: its API accepts Argon2 mode/version, password, salt, iterations, memory, parallelism and output size, but not secret/associated-data. Both optional KDBX fields were deliberately absent. The benchmark does not establish compatibility for KDBX files that use either optional field.

Correctness gate passed: all three backends returned the same 32-byte digest, `c00b9868d42c2202fed889c7f6335ce4d1df19a47ec1153283d94ea8fa28cf0a`. Logcat reported `Rust JNI loaded successfully`; all ten native KDBX encodes returned from `RustKeePassArgon2Core` and reported `providerCalls=1`. All ten Kotlin encodes invoked the installed diagnostic provider once, which returned null and selected Kotpass's Kotlin engine. K2PA similarly reported one provider call per encode.

### Results

Times are milliseconds. p95 uses nearest-rank (`ceil(0.95*n)`); with ten samples this is the maximum sample. There were no dropped samples.

| Backend | KDF median / p95 | Encode median / p95 | Encode output |
| --- | ---: | ---: | ---: |
| Rust JNI / reference C | 2,508 / 2,601 | 2,629 / 2,759 | 363,485-363,517 B |
| Kotpass Kotlin fallback | 7,192 / 7,408 | 7,314 / 7,886 | 363,501-363,517 B |
| K2PA `argon2kt` | 2,539 / 2,621 | 2,635 / 2,814 | 363,501-363,517 B |

Raw KDF samples, in milliseconds:

```text
rust-jni:       2489,2571,2593,2601,2507,2507,2509,2483,2484,2536
kotpass-kotlin: 7408,7101,7183,7074,7201,7172,7357,7152,7222,7263
k2pa-argon2kt:  2549,2529,2621,2516,2509,2551,2498,2440,2590,2620
```

Raw full-encode samples, in milliseconds:

```text
rust-jni:       2595,2759,2624,2634,2507,2651,2602,2711,2516,2662
kotpass-kotlin: 7210,7261,7607,7327,7273,7318,7310,7426,7253,7886
k2pa-argon2kt:  2597,2695,2614,2716,2598,2759,2636,2553,2635,2814
```

### Reproduction and evidence

```bash
./gradlew :app:assembleDebugAndroidTest --console=plain
adb -s emulator-5554 install -r app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.314-26092712-03.APK
adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 logcat -c
adb -s emulator-5554 shell am instrument -w -e class takagi.ru.monica.rustcore.KdbxNativeArgon2BenchmarkTest takagi.ru.monica.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 logcat -d -s KdbxArgonBenchmark:I MonicaRustNative:I AndroidRuntime:E
```

`assembleDebugAndroidTest` passed. The first attempted `connectedDebugAndroidTest --tests ...` failed because the Android connected-test task does not accept Gradle's `--tests` option. Retrying with `-Pandroid.testInstrumentationRunnerArguments.class=...` built successfully but the connected-test plugin failed before running tests: ABI split install reported an empty main-APK list. The signed arm64 APK and test APK were therefore installed explicitly and the runner launched via ADB. Final instrumentation result: `OK (1 test)`, 288.042 seconds. No `AndroidRuntime` error was present in the filtered log.

### Conclusion and limits

On this translated emulator, packaged JNI dispatch is confirmed and the reference-C JNI path is about 2.87x faster than Kotpass Kotlin by KDF median. K2PA and Rust JNI medians differ by about 1.2% for KDF and less than 1% for encode; their sample ranges overlap, so this run does not show a material throughput advantage for either native implementation. It does not justify replacing the bundled reference C implementation with optimized libargon2.

KDF accounts for most of measured encode time. The native median encode is still about 2.63 seconds, above a two-second encode target on this emulator, before the excluded I/O/revision phases. This does not establish a physical-device lower bound or an end-to-end write latency. Repeat on named physical devices and with representative user KDBX files before making a cross-device performance decision.
