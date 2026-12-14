# Project Evolve v0.3.1

Android app hosting a fully local AI assistant (target: OPPO A3 Pro 5G, ARM64, Android 16).
Kotlin, Jetpack Compose, Room, llama.cpp (CPU). minSdk 28, targetSdk 34.

## STATUS: v0.3.1 source changes are NOT yet built or run
v0.3.1 fixes chat scrolling, visible `<think>` text and several inference-quality problems found on the device with
v0.3.0 (details: `CHANGELOG.md`). The changes were written in an environment with no Gradle, Android SDK or Kotlin
compiler, so the Kotlin and the JNI bridge have **not** been compiled against the real libraries, and nothing has run on
a device. Pure native logic and the bridge's control flow were executed on a host against a fake model. Read
`docs/TEST_REPORT_v0.3.1.md` before trusting any of it, and build it in CI first.

### About v0.3.0
`docs/TEST_REPORT_v0.3.0.md` was written before v0.3.0 had been built and says so. Since then the project owner has run
v0.3.0 on the device (the problems fixed in v0.3.1 were observed there). That report has not been updated and is kept as
history; it is not a record of device results.

## What v0.3.0 adds
- Real on-device inference through llama.cpp (pinned to release tag `v1.0.0`, MIT licence), CPU only, arm64-v8a
- Local model screen (Home > Local model): import a GGUF with the system file picker, see name/size/status, Load, Unload, Delete
- Chat streams real model output; Stop button cancels generation; replies are labelled "Local model", app notices are labelled "Notice"
- Settings: context length, max reply length, temperature, CPU threads
- The app declares no INTERNET permission, so inference cannot go online. Only the build downloads llama.cpp source.

## Layout
- `app/src/main/cpp/` : CMake build (downloads llama.cpp at build time) and the small JNI bridge `evolve_llama.cpp`
- `ai/InferenceEngine.kt` : engine interface. `LlamaCppEngine.kt` : backend. `LlamaNative.kt` : JNI declarations
- `ai/ModelStore.kt` : all model file logic (safe replace, recovery after an interrupted import, one-operation-at-a-time guard); plain Kotlin with unit tests
- `ai/ModelManager.kt` : Android wrapper around it. `ModelSettings.kt` : settings. `LocalAiController.kt` : glue (also puts the previous model back if a replacement fails)
- `ai/ReplyMarker.kt` : marks interrupted chat replies so a partial answer is never stored as a finished one
- `EvolveViewModel.kt` : chat flow (history, streaming, cancel, errors). UI never touches native code

## Using a model
1. Download a small quantized GGUF on the phone (for example a 1B to 3B instruct model in Q4). Weights are never bundled or committed.
2. Home > Local model > Import GGUF, choose the file (it is copied into app-private storage; the original stays where it was).
3. Tap Load, wait for "Local model loaded", then chat.
4. Unload frees the memory. Delete removes the imported copy.

## Build
- GitHub Actions: push, then run "Build debug APK" (needs internet to fetch llama.cpp; first build is slow, expect 10+ minutes). Artifact: `ProjectEvolve-debug-apk`.
- Android Studio: open the folder, sync (NDK 27.2.12479018 and CMake 3.22.1 are installed on demand).
- Native code is always built as Release, even in debug APKs, because unoptimised llama.cpp is unusably slow.
- Possible later speed-up (not enabled, untested): ARMv8.2 dot-product kernels via `-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod`.

## Known limits
- Only an in-memory check guards against too-large models; Android can still kill the app if memory runs out
- Prompt processing checks for cancellation between chunks; cancellation latency still depends on the current native operation
- Each reply re-reads the recent conversation (last 20 messages, trimmed to fit the context), so long chats get slower
- Chat template: the model's own template when llama.cpp recognises it, otherwise ChatML (may suit some models poorly)
- Partial replies are saved only when generation stops normally or is cancelled, not if the app is killed

## Changes in v0.2.2
- Home shows the real app version instead of a hard-coded label
- Workspace size limit now counts UTF-8 bytes, not characters
- Workspace save/delete failures are shown to the user instead of silently ignored

## Changes in v0.2.1 (static audit fixes)
- Workspace editor showed empty/stale content and saving could overwrite a file with blank text: content now loads before the dialog opens
- File names like "." or ".." could crash the app: names are sanitised, file I/O errors are caught, and files over 256 KB are not opened
- allowBackup disabled so notes/chats are not uploaded to cloud backup
- Keyboard no longer leaves an extra gap above the chat input
- Replaced deprecated icons and experimental Material3 components (Card onClick, AssistChip)

## Status
Source reviewed by reading only. NOT compiled, run, or tested on a device. Expect possible first-build fixes.
