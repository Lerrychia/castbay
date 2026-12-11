# ADR-0001: minSdk 21

- Status: accepted (device verification pending)
- Date: 2026-12-10

## Context

CastBay (`com.weenas.castbay`) ships `minSdk 23`, so it cannot install on the projector this
receiver targets: a 2014-era Konka unit whose framework is Android 5.1 (API 22) but whose
`ro.build.version.release` was rewritten to `9.0`. Lowering `minSdk` to 21 covers Android 5.0 and
5.1 with the same work as targeting 22, because no dependency or API sits exactly at 22.

The migration plan is `shared/docs/plan/refactor-api21.md` (arena synthesized, 2026-12-09). This
ADR records the decisions that plan turns on and the gaps that remain.

## Decision

- `minSdk = 21` in both `:app` and `:airplay`. `targetSdk` stays 35, `compileSdk` stays 37,
  `versionCode`/`versionName` unchanged.
- Every unguarded API 23+ call is routed through one package,
  `app/src/main/java/com/weenas/castbay/compat/`, which owns every new
  `Build.VERSION.SDK_INT` branch. Call sites never gain a version check of their own.
- `tools/build-openssl.sh` derives the OpenSSL `API` from `minSdk` in `airplay/build.gradle.kts`
  instead of hardcoding 23, so the prebuilt libcrypto lands at API 21.
- The native OpenSSL build happens only on Linux CI. Windows consumes the prebuilt
  `third_party/openssl-android` artifacts.

## Consequences

### Dependency ceilings

`androidx.core` 1.18.0+, Compose 1.10.0+ and Media3 1.9.0+ all require minSdk 23, so this pins:

| artifact | pinned | next version up |
|---|---|---|
| core-ktx | 1.17.0 | 1.18.0 (23) |
| compose-bom | 2025.11.01 (ui/foundation/runtime 1.9.5) | 2025.12.00 (ui 1.10.0 = 23) |
| media3 x4 | 1.8.1 | 1.9.0 (23) |

material3 1.4.0, activity-compose 1.9.0 and lifecycle-viewmodel-compose 2.8.2 already target 21
and stay. Each pin carries a ceiling comment so Dependabot does not raise it back and break the
manifest merger. Do not add `tools:overrideLibrary` (it hides the merger error and crashes at
runtime) and do not enable core library desugaring (the repo has zero java.time/stream/Optional
uses; it would add ~1.5 MB for nothing).

### Known gaps

- **AudioTrack on API 21/22** uses the five-argument constructor and a blocking three-argument
  `write`, where API 23+ uses `AudioTrack.Builder` and non-blocking write. The compat layer
  `Audio.kt` switches on the literal version. Untested on the projector.
- **CastBay Link is unavailable below API 23.** `compat/LinkKeys.kt` throws
  `UnsupportedOperationException`; the existing `catch (Throwable)` in the Link-start thread keeps
  AirPlay and DLNA working. Untested on the projector.
- **Device verification is pending.** No machine on the `192.168.100.x` network has run the smoke
  test yet (P5). Everything above is code analysis plus CI, not a real API 22 boot.

### Verification

- `:app:lintVitalRelease` is the gate: 57 NewApi errors -> 0, `fatal += "NewApi"`.
- `tools/ci/check-libcrypto-api.sh 21` proves the prebuilt libcrypto needs no libc symbol that
  API 21 lacks (llvm-nm set difference; counts the NDK crt objects, which define `atexit`).
- `tools/ci/check-api21.sh 21` proves the native `.so` ELF note, the merged manifest
  `minSdkVersion` and the libcrypto stamp all landed at 21.
- Linux CI runs `assembleDebug :app:testDebugUnitTest :app:lintVitalRelease :airplay:lintDebug`
  plus the two checks above.

## Rollback

Revert the three commits on the branch (dependencies + compat layer + native build) and set
`minSdk` back to 23 in both modules. The compat package is additive, so the call sites still
compile unchanged after the `minSdk` revert; only the version branches become dead code.
