# Agent Guidance

## Scope and workflow

- Before starting, read the relevant parts of `README.md` and `CONTRIBUTING.md`; read `SECURITY.md` for security-sensitive work and the applicable design or test guide (for example, `docs/test-builds.md`, `docs/design/usage-stats-and-reports.md`, or `desktop/docs/design.md`). The project structure is documented in `README.md`.
- For a reported device bug, inspect the issue and logs for the exact app version and device before proposing a cause. Keep confirmed observations separate from hypotheses, and verify the fix on the affected device or a clearly identified equivalent when possible.
- Keep each change focused and preserve unrelated working-tree changes.
- Check `git status` before editing. Never reset, clean, overwrite, or discard existing changes unless explicitly asked.
- Do not add machine-specific absolute paths, local build paths, credentials, signing material, or tokens to tracked files, commit messages, issues, or pull requests. Use repository-relative paths and redact private data.
- Discuss substantial protocol, dependency, or architecture changes in an issue or discussion before implementation, as described in `CONTRIBUTING.md`.
- Use a focused pull request for each topic. Write commit subjects in English and explain why a change is needed. Report the exact checks and device/emulator verification performed.
- Do not change `versionName` or `versionCode` outside an explicitly requested release. Do not publish a release or deploy production changes without authorization.
- Merge only after review and required CI checks pass, using the repository's rebase merge policy. Delete the source branch after merge.

## Repository boundaries

- `app/` is the Android application (Kotlin and Jetpack Compose).
- `airplay/` contains the Android native library, JNI bridge, and native protocol build.
- `desktop/` is the CastBay for PC Rust workspace.
- `web/` is the Astro website.
- `third_party/` contains pinned Git submodules. Treat each submodule revision as part of the reproducible build. Do not make upstream source edits directly in a submodule as a substitute for a tracked CastBay change; update the gitlink deliberately or maintain a documented local patch.
- Keep ADB, AirPlay, and DLNA protocol behavior in their existing native/library boundaries. Do not create a second protocol implementation in the UI layer.

## UxPlay compatibility patch

- The high-file-descriptor fix is maintained in `airplay/patches/uxplay-high-fd-poll.patch` and documented in `airplay/patches/README.md`. The Android build applies it to the pinned `third_party/UxPlay` checkout through `tools/apply-uxplay-patches.py`.
- The Gradle `preBuild` task runs the patch script. Applying the patch can make the corresponding files in the UxPlay submodule appear modified. Verify whether such changes are exactly the generated patch; when they are, do not report them as unrelated pending user changes or commit the generated submodule diff in addition to the tracked patch.
- Keep the patch target revision and instructions current. When an equivalent upstream fix is merged, review the upstream commit, update the pinned submodule intentionally, then remove or retarget the local patch and verify a clean build.

## Build and verification

Use the checks relevant to the changed area. The pinned toolchain and prerequisites are described in `README.md` and the workflows in `.github/workflows/`.

- Android: `./gradlew assembleDebug :app:testDebugUnitTest :app:lintVitalRelease --stacktrace`
- Website: `cd web && npm ci --no-fund --no-audit && npm test && npm run build`
- Desktop: `cd desktop && cargo build --workspace --locked && cargo test --workspace --locked`

Test behavior on an Android TV/emulator or other affected target when practical, especially for remote-control focus, media playback, and device-specific fixes. State when device verification was not possible. CI uses path filters, so unrelated jobs may be skipped; confirm that all applicable required checks passed rather than treating a skipped unrelated job as a failure.

Follow `CONTRIBUTING.md` for supported translations, placeholder handling, and device-layout expectations. Do not update only one locale when adding app-facing strings unless the PR clearly records why other translations are deferred.

## Security and release handling

- Never print or commit signing keys, passwords, private certificates, user logs containing secrets, or production credentials. Use the established local environment or GitHub secret mechanism.
- Treat uploaded diagnostics, screenshots, pairing details, and network identifiers as private user data. Redact them before copying into source files, tests, public issues, or pull requests; include only the minimum evidence needed to explain a fix.
- Keep issue diagnoses tied to the exact report and release. Clearly separate observed facts from hypotheses, and do not claim a root cause until evidence supports it.
- For a release, verify the version name/code, signing identity, generated artifacts, and release notes before publishing. Follow the repository release workflow and report publication separately from local build success.
