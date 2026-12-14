# Test report: Project Evolve v0.3.0

Environment used for this report: a Linux sandbox with a JRE and the Kotlin 1.9.24 compiler (same version as the project), but no Android SDK/NDK,
no Gradle build and no phone. Nothing below was built into an APK, run through Gradle, or run on a device.
**This version is NOT confirmed to build, install or work until GitHub Actions builds it and the device tests below pass. v0.3.0 is not complete.**

## Correction recorded (pre-build review, 7 Dec 2026)
A manual review of the first v0.3.0 archive found a llama.cpp v1.0.0 API mismatch.
- File: `app/src/main/cpp/evolve_llama.cpp`, function `nativeLoad`
- Before: `mp.use_mmap = true;`
- After:  `mp.load_mode = LLAMA_LOAD_MODE_MMAP;`
- Why: in v1.0.0 `struct llama_model_params` no longer has a `use_mmap` member. It has `enum llama_load_mode load_mode`
  (`LLAMA_LOAD_MODE_MMAP = 1`). The library default is `LLAMA_LOAD_MODE_AUTO`, so setting MMAP explicitly keeps the original intent.
- No other source, Gradle, CMake or workflow change was made in this correction.

## Revision 3: recovery fixes (7 Dec 2026)
Scope: the six items requested after the inspection of Revision 2. llama.cpp (v1.0.0), the native bridge (`evolve_llama.cpp`, the corrected
`mp.load_mode = LLAMA_LOAD_MODE_MMAP;` line is untouched), the other screens and the Room schema are unchanged. CMake got exactly one added line (see "Native build" below).
Architecture: the same engine / manager / controller / ViewModel layers. The only structural change is that the file logic inside `ModelManager`
moved into a new plain-Kotlin class `ModelStore` (no Android classes) so it can be unit tested; `ModelManager` is now a thin Android wrapper.

### What changed, by requirement
**1. Restore the previously loaded model** (`LocalAiController.kt`)
- `load()` records the exact settings used on success (`loadedWith`: context length, threads); it is cleared on load failure, `unload()`, `deleteModel()` and when the swap unloads the model.
- `importModel()` records, before anything else, the installed model (`ModelFile`, with its id), whether the engine was Loaded, and those settings.
- The engine is unloaded only inside `beforeInstall`, which `ModelManager.import` calls after the copy fully succeeded and right before the swap.
  Cancelling or failing during the copy therefore never unloads the running model.
- The `finally` block runs `finishImport()` inside `withContext(NonCancellable)`, so it also runs when the import was cancelled.
  What it reports is decided by what is actually installed (comparing `ModelFile.id` before and after), not by how the coroutine ended:
  previous model still installed and the engine was unloaded by this import -> `reloadPrevious()`; a new model installed although the call did not return
  (cancelled at the last moment) -> "The new model was installed. Tap Load to use it." and no restore; nothing installed (rollback failed) -> only the store's own message.
- `reloadPrevious()` calls `engine.load` with the recorded settings and says "was reloaded" only if the engine really reports Loaded afterwards.
  A failed reload says the previous model is still stored but could not be reloaded. If the settings are unknown it says the model was unloaded and to tap Load.
  The reload does not repeat the memory-guidance check (that model was loaded moments earlier).
- `load()` and `deleteModel()` are refused with a message while an import is running.
- Unchanged by design: after a SUCCESSFUL replacement the engine stays unloaded and the user taps Load (as before).

**2. Model metadata that cannot disagree with the file** (`ModelStore.kt`, `ModelManager.kt`)
- New on-disk layout under `files/models/`: `current/` (`model.gguf` + `meta.properties` with name, id, size), `staging/` (import in progress), `previous/` (old model, only during the swap).
  The display name is no longer kept in SharedPreferences; it lives in the same directory as the file it describes, and a directory is moved with one rename, so file and name move together.
- `commit()` writes the details into `staging/` (temp file, flush to disk, rename), then: rename `current` -> `previous`, rename `staging` -> `current`, delete `previous`.
- `reconcile()` runs when `ModelManager` is created (`startupNotice`), i.e. before the controller reads `current()` and before anything can be shown or loaded:
  `staging` is always discarded; `current` missing + `previous` present -> `previous` is restored; `current` usable + `previous` present -> `previous` is deleted;
  missing, unreadable or stale details (size does not match the file) -> rewritten with the real size and the safe name `model.gguf` (a stale name is not trusted); a missing or non-GGUF model file is reported and nothing is deleted.
  `current()` never writes. The notice is shown through the existing message dialog on the Model screen.
- Not migrated: a model imported by an earlier test build at `files/models/model.gguf` is ignored and must be imported again (v0.3.0 has never been installed anywhere).

**3. Every critical rename, restore and delete is checked** (`ModelStore.kt`; `FileOps` interface)
- `rename` / `deleteTree` return values are checked everywhere. Failed set-aside -> import aborted, current model untouched. Failed install rename -> the previous model is renamed back; if THAT fails
  (`ModelRollbackFailedException`) nothing is deleted, the user is told the previous model is stored aside and will be restored at the next start, and the next start restores it.
- Failed startup restore: files are kept, a notice explains it, and new imports are refused with a message until the user deletes the stored model (so a failed restore can never be silently overwritten).
- A failed delete of `previous` after a successful swap is non-fatal (notice, cleaned up at next start). `delete()` removes `previous` first and stops with the current model untouched if that fails, so nothing is half deleted or resurrected.

**4. One installation or recovery at a time** (`ModelStore.kt`)
- A process-wide guard keyed by the models folder (not by `ModelStore` instance). `beginImport()` and `delete()` refuse with a message while another operation holds it; `reconcile()` is skipped (it does not wait),
  so a newly created `ModelManager` never touches files while an import is active and the main thread never blocks behind a long copy. The guard is released in `ImportSession.close()`, also on cancellation or error.
  A non-owner-based guard is used on purpose because the import suspends and may resume on another thread.

**5. Cancelled or interrupted replies** (`InferenceEngine.kt`, `LlamaCppEngine.kt`, `EvolveViewModel.kt`, new `ReplyMarker.kt`)
- New `GenerationInterruptedException`. In `LlamaCppEngine.generate`, a cancelled native result (rc 3) while the collector is still active now ends the flow with that exception
  (via `close(cause)`, after the tokens already sent) instead of a normal completion. Unload, Delete and model replacement all go through `engine.unload()`, so all three are covered.
- `EvolveViewModel.generateReply` tracks `completed`. A reply that did not complete (Stop, unload/delete/replacement, or an error) is stored only with the visible marker
  "[Reply interrupted before it finished]" appended; a normal reply is stored as before. An unload-type interruption also adds a short system notice. The marker is stripped when history is sent back to the model.
  No schema change.

**6. Tests and build wiring**
- New plain-JVM tests: `app/src/test/.../ModelStoreTest.kt` (28 tests), `ReplyMarkerTest.kt` (5). `app/build.gradle.kts` gets `testImplementation("junit:junit:4.13.2")`.
  The workflow gets a "Run unit tests" step AFTER the APK is built and uploaded (a test failure cannot hide the APK) and uploads the test reports.
- Test seams with unchanged defaults: `LocalAiController(app, scope, engine = LlamaCppEngine(), manager = ModelManager(app))` and `ModelManager(context, fs = RealFileOps)`.
- `docs/local-checks/` holds the local-only harness and stand-ins used below (not part of the app build).

### What was actually run (results)
All of the following ran in the sandbox with the real Kotlin 1.9.24 compiler:
- `ModelStore.kt`, `ReplyMarker.kt` compiled with `-Werror` (warnings as errors): clean.
- **33 unit tests, 33 passed** (ModelStoreTest 28, ReplyMarkerTest 5). They cover: first import and replace (name and file swap together); non-GGUF file; cancellation during the copy (current kept, partial copy removed, guard released);
  unknown size running out of storage; known size that cannot fit; write failure on a full disk vs. other read errors; copy shorter than reported; failed install rename with rollback; failed set-aside;
  failed rollback (previous preserved, restored on next start); non-fatal failure to delete the old copy; process killed after set-aside / after install / mid-copy (folder snapshotted at that instant, recovery run on the snapshot);
  missing, corrupt and stale metadata; missing or invalid model file (nothing deleted); name cleaning and Unicode round trip; failed startup restore (files kept, imports blocked until delete);
  delete failures; second store instance refused/skipped while an import is active; 8 threads racing to start an import (exactly 1 wins); different folders not blocking each other.
  IMPORTANT: they ran on a tiny local stand-in for JUnit (`docs/local-checks/junit-shim`), NOT on real JUnit, because Maven is not reachable from the sandbox.
  The tests use only `@Test/@Before/@After` and basic `Assert.*` calls, but compiling and passing under real JUnit 4.13.2 is unverified until CI runs.
- **Mutation checks:** breaking the store on purpose made tests fail (no guard -> 2 failed; no rollback -> 1 failed; no startup restore -> 3 failed), so the tests do detect those faults.
- **Controller harness, 7 scenarios, all passed:** the REAL `LocalAiController`, `ModelManager` and `ModelStore` (all files in `ai/`, including `LlamaCppEngine.kt`, compiled together) driven against a FAKE `InferenceEngine`,
  with the real kotlinx-coroutines jar that ships inside the Kotlin compiler distribution and minimal stand-ins for the Android classes that I wrote myself (`docs/local-checks/android-stubs`).
  Scenarios: replace succeeds (engine left unloaded, no false message); cancel during the copy never unloads the running model; install fails after the unload -> previous model reloaded with its exact earlier settings
  (not the slider values changed afterwards) and honestly reported; the reload itself fails -> never claimed as restored; cancelled right after the unload -> previous model put back; rollback fails too -> no false claim, files kept,
  and a simulated next start restores the model before it is shown and does not auto-load it; delete refused during an import, and a second manager can neither recover nor delete while the import owns the files.
  Mutation checks on the controller (no restore -> 3 scenarios failed; reload with current sliders -> 1 failed; unload at import start -> 4 failed) show the harness detects those faults.
  Two early harness failures were mistakes in the harness itself (wrong baselines, a stub reporting 0 bytes free) and were fixed; no product code was changed because of them.

### Native build and CMake (host build, not the Android toolchain)
Run in the sandbox with CMake 4.5.1 and Ninja (from PyPI), the host GCC and a real `jni.h` (OpenJDK) plus a tiny stand-in for the NDK's `android/log.h`:
- CMake configure of our unmodified `app/src/main/cpp/CMakeLists.txt`: succeeded. `FetchContent` really cloned `https://github.com/ggml-org/llama.cpp.git` at `GIT_TAG v1.0.0`, so the tag exists. All our option names were accepted without error.
- First full build: all 70+ compile steps passed (llama.cpp v1.0.0 plus our `evolve_llama.cpp`, no warnings from our file) but **linking `libevolve_llama.so` FAILED**: llama.cpp is built as static libraries without position-independent code and cannot be linked into a shared library on this toolchain
  ("recompile with -fPIC"). The Android NDK's clang normally builds position-independent code by default, so this may not occur on the phone, but nothing in our CMake guaranteed it.
- Fix: one line in `CMakeLists.txt`, `set(CMAKE_POSITION_INDEPENDENT_CODE ON)`, placed before `FetchContent_MakeAvailable`. Harmless on Android, makes the build independent of the toolchain default.
- After the fix: configure + all 78 build steps + link succeeded. `libevolve_llama.so` (about 7.9 MB, x86_64, Release) exports exactly `Java_com_projectevolve_app_ai_LlamaNative_nativeLoad`, `nativeFree`, `nativeLastError`, `nativeGenerate`,
  matching the four `external fun` names in `LlamaNative.kt`. Its only unresolved non-libc symbol is `__android_log_print`, which Android's liblog provides.
- NOT covered by this: the real Android NDK 27.2.12479018 clang toolchain, arm64-v8a, API 28, the 16 KB page-size linker flag on that linker, the `log` library lookup, the arm64 CPU backend, CMake 3.22.1 itself (4.5.1 was used), the GitHub runner's NDK/CMake install, and any run of the library (no model was loaded or generated; no GGUF is available here). Only the GitHub Actions build can show those.

### What was NOT run or verified
- No Gradle / Android Gradle Plugin build, no APK, no Android NDK build (only the host build above), no run of the real JUnit, no instrumented or on-device test, no model loaded and no inference run. v0.3.0 is not complete.
- `EvolveViewModel.kt` was not compiled at all (it needs Room, Compose and androidx); its edit was reviewed by eye only and uses the already compiled `ReplyMarker` and `GenerationInterruptedException`.
- The generation-interrupt path (`LlamaCppEngine` rc 3 -> `close(cause)` -> ViewModel marker) is compiled but has no automated test: it needs the native engine and Room. It relies on `close(cause)` delivering already
  sent tokens before the exception, which is standard channel behavior but unproven here.
- The Android stand-ins are my own from memory of the SDK; real `Cursor`, `StatFs`, `Context`, `ContentResolver` behavior is unverified. The bundled coroutines jar is older than the project's and prints "needs opt-in" warnings for APIs the existing code already used.
- Real-device behavior of rename, `fd.sync()` and force-stop is unverified. Rename durability is not forced to disk (no directory fsync): a force-stop is covered by the recovery rules, a power loss or kernel crash is not claimed to be.

### Known limitations and residual risks
- If the app dies between the two renames, the finished new copy is discarded and the previous model restored (deliberate: consistency over speed; the user re-imports).
- If a previous ViewModel's import is still finishing when a new one starts, the new `ModelManager` skips recovery (the guard is held) and its first `current()` read could briefly show no model until something refreshes it. Very narrow, not reproduced.
- Restoring after a rollback failure needs an app restart. Until then there is no usable model and imports are refused with an explanation.
- Pre-existing, unchanged: chat messages with role "system" (including the new interruption notice) are sent back to the model as assistant turns in history.
- Unchanged from Revision 2: the memory guard can still refuse a load that would have worked; thresholds (200 MB / 100 MB / 32 MB) are judgement calls.

## Revision 2: targeted import-safety and memory-guidance fixes (7 Dec 2026) - file layout and recovery details superseded by Revision 3
Only the three items below were changed. The `llama.cpp` version (v1.0.0), CMake, the workflow, other screens and the architecture are untouched,
and the corrected line `mp.load_mode = LLAMA_LOAD_MODE_MMAP;` in `evolve_llama.cpp` is kept as is.
Files changed: `ai/ModelManager.kt`, `ai/LocalAiController.kt`, this report.

### 1. Safe model replacement (`ModelManager.kt`, `LocalAiController.kt`)
- Before: the old `model.gguf` was deleted, then the new file was renamed in. If the rename failed, the previous model was gone.
  The running model was also unloaded at the very start of every import, even if the import then failed.
- Now: the new file is copied to `model.gguf.part`, flushed to disk (`fd.sync()`), and only then installed:
  `model.gguf` is renamed to `model.gguf.old`, `model.gguf.part` is renamed to `model.gguf`, then `model.gguf.old` is deleted.
  If the second rename fails the first is undone and the user is told the previous model was kept.
- New `recoverInterruptedImport()` runs when `ModelManager` is created (app start). If the app was killed mid-swap it restores `model.gguf.old`
  when `model.gguf` is missing, deletes a leftover `.old` when `model.gguf` exists, and deletes any stale `.part`.
- `delete()` now also removes `.old` and `.part`.
- A copy is rejected as incomplete if the document reported a size and fewer bytes were copied; the previous model is kept.
- `ModelManager.import(...)` gained a third parameter `beforeInstall: suspend () -> Unit` (default no-op). `LocalAiController.importModel`
  no longer calls `engine.unload()` first; it passes `beforeInstall = { engine.unload() }`, so the running model is unloaded only after the copy has
  fully succeeded, right before the swap. A failure or cancellation DURING THE COPY therefore leaves the previous model on disk and still loaded. A failure after the unload did NOT reload it in Revision 2; that gap is fixed in Revision 3.
  The call site now uses named arguments because a trailing lambda would otherwise bind to the new last parameter.

### 2. Storage handling during import (`ModelManager.kt`)
- Unknown size (document provider reports no size, or 0): no up-front check is possible, so free space is now re-checked every 16 MB while copying.
  The import stops with a clear message if free space falls below 100 MB.
- Known size: the existing up-front check (size + 200 MB free) is kept; the message now notes that the current model stays on disk during the copy,
  so both must fit.
- Write failures (`IOException`) are caught; if free space is under 32 MB the user gets an "ran out of storage" message, otherwise a "could not copy" message.
  Messages say whether the current model was left unchanged.
- Cleanup: the `finally` block still deletes `model.gguf.part` after any error or cancellation (cancellation is checked once per 1 MB chunk),
  and stale `.part` files from a killed app are removed on the next start. Constants are named: `STORAGE_MARGIN_BYTES` (200 MB),
  `MIN_FREE_WHILE_COPYING_BYTES` (100 MB), `OUT_OF_SPACE_BYTES` (32 MB). These thresholds are judgement calls, not measured values.

### 3. Memory estimate wording (`LocalAiController.kt`)
- The check itself is unchanged: it still refuses to load when (file size + 300 MB) is greater than Android's reported `availMem`.
- The 300 MB is now a named constant `LOAD_MARGIN_BYTES`, documented in code as an unmeasured placeholder.
- The code comment and the on-screen message no longer say the model "needs" that amount. They now say it is a rough, conservative guide, not a measurement,
  that the real working memory depends on the model and context length, that Android can still close the app for low memory even when the check passes,
  and that the check can also refuse a load that would have worked. Suggested actions: close other apps, smaller or lower-bit model, shorter context length.
- Not changed: the check still blocks the Load button's action when it triggers (there is no "load anyway" option).

### Checks done for Revision 2 (limited)
- (Outdated by Revision 3, where a Kotlin compiler was obtained.) No Kotlin compiler was available in the sandbox for Revision 2: **the Kotlin changes had not been compiled.** Only a brace/parenthesis balance check was run on the two edited files.
- A small Python model of the swap/recovery steps (a model of the logic, not evidence about the Kotlin code; replaced by real tests in Revision 3) was run for: success, failed second rename, and a crash after each rename,
  with and without a previous model. In every case where a previous model existed it was still usable afterwards.
- `evolve_llama.cpp` was re-checked with `g++ -fsyntax-only` against the real v1.0.0 headers: still passes. It was not modified in this revision.

## Verification done after the correction
Reference files were downloaded from the `v1.0.0` tag of ggml-org/llama.cpp (`include/llama.h`, `ggml/include/*.h`, root/ggml/src/vendor `CMakeLists.txt`, `src/llama-model.cpp`).
- Every llama.cpp / ggml symbol used by `evolve_llama.cpp` was checked against that `llama.h`/`ggml.h`, including argument lists:
  `llama_log_set`, `ggml_log_callback` + `GGML_LOG_LEVEL_*`, `llama_backend_init`, `llama_model_default_params`, `llama_model_params.n_gpu_layers`,
  `llama_model_params.load_mode`, `llama_model_load_from_file`, `llama_model_free`, `llama_chat_message`, `llama_chat_apply_template` (6 args),
  `llama_model_chat_template` (model, name), `llama_model_get_vocab`, `llama_tokenize` (7 args), `llama_context_default_params`,
  `llama_context_params.n_ctx/n_batch/n_ubatch/n_threads/n_threads_batch`, `llama_init_from_model`, `llama_free`,
  `llama_sampler_chain_init/_default_params/_add`, `llama_sampler_init_greedy/top_k/top_p/temp/dist`, `LLAMA_DEFAULT_SEED`,
  `llama_sampler_sample`, `llama_sampler_free`, `llama_batch_get_one` (2 args), `llama_decode`, `llama_vocab_is_eog`, `llama_token_to_piece` (6 args).
  Result: all present with matching signatures; `use_mmap` was the only mismatch found.
- `g++ -std=c++17 -fsyntax-only -Wall -Wextra` on the corrected `evolve_llama.cpp` against the REAL v1.0.0 headers: passes, no warnings.
  Same check on the previous code (with `use_mmap`) fails with "has no member named 'use_mmap'", so the check does catch this class of error.
  Limits of this check: it used the real OpenJDK `jni.h`, but a minimal stand-in for the NDK's `<android/log.h>`; it is a syntax/type check only (no compile, no link, no NDK).
- Tag `v1.0.0`: files were retrievable at that tag from raw.githubusercontent.com. (The GitHub API ref lookup was rate-limited, so it was not queried directly.)
- CMake options in `app/src/main/cpp/CMakeLists.txt` were checked by reading the v1.0.0 CMake files (CMake itself was not run):
  - Exist: `LLAMA_BUILD_COMMON`, `LLAMA_BUILD_TESTS`, `LLAMA_BUILD_EXAMPLES`, `LLAMA_BUILD_TOOLS`, `LLAMA_BUILD_SERVER`, `GGML_NATIVE`, `GGML_OPENMP`, `GGML_VULKAN`, `GGML_OPENCL`, `GGML_CPU_KLEIDIAI`, `BUILD_SHARED_LIBS`.
  - `LLAMA_CURL` is deprecated in v1.0.0 and ignored. The later host configure accepted it without any error and showed no warning for it. Left unchanged. Safe to remove later.
  - Not set by us, and default OFF when llama.cpp is a sub-project (`LLAMA_STANDALONE` is OFF under FetchContent): `LLAMA_BUILD_APP`, `LLAMA_BUILD_UI`, `LLAMA_BUILD_MTMD`.
  - `LLAMA_OPENSSL` defaults ON, but with `LLAMA_BUILD_COMMON=OFF` it is not referenced by the root CMake and cpp-httplib is only added when common is built.
  - The `llama` library target (`add_library(llama ...)`) exists and links `ggml` PUBLIC, matching our `target_link_libraries(... llama ...)`.
  - `vendor/` (hash, miniaudio, nlohmann, sheredom, stb) is always added by v1.0.0; whether it configures cleanly on the runner is only known from a real build.

## Earlier checks (unchanged)
- Brace/parenthesis balance check on all Kotlin and C++ files

## Failed
- None observed (nothing was built or executed)

## Untested (all required completion criteria)
1. Debug APK builds on GitHub Actions (CMake FetchContent of llama.cpp v1.0.0, NDK 27.2, full C++ compile and link)
2. APK installs; app launches
3. Existing screens (Home, Chat, Memory, Workspace, Evolution) still work
4. Model import via document picker, Load, status display
5. A real prompt produces a real reply with internet disabled
6. Chat persistence after restart (assistant rows are normal Room rows, schema unchanged)
7. Unload, delete, and error handling (invalid file, too-large model, low memory)
8. Performance, memory use, tokens/second on the Dimensity 6300
9. Revision 2 on a device: replace a model with a valid GGUF (old one gone afterwards, new one loads); pick a non-GGUF file while a model is loaded
   (error shown, old model still there and still loaded); cancel mid-import (old model intact, no `.part` file left); import with a nearly full storage;
   a provider that reports no size; force-stop the app during an import and confirm it starts with the previous model.
10. Revision 2: the new memory message text appears and reads clearly; behaviour near the memory limit on the real phone
11. Revision 3 on a device: with a model loaded, import another and cancel mid-copy (old model still loaded, no unload); import a non-GGUF file (old model still loaded and usable)
12. Revision 3 on a device: replace a loaded model with a valid one (old gone, new name shown, new one loads); force-stop the app during a large import, relaunch, check the previous model and its name are intact and no notice is wrong
13. Revision 3 on a device: Unload / Delete / replace while a reply is streaming, and Stop: the stored reply carries the "[Reply interrupted before it finished]" marker and a normal reply does not
14. Revision 3 on a device: startup notice dialog wording when a replacement was interrupted (hard to trigger by hand)

## Known risks to check first
- Anything that only shows up in a real compile/link or CMake configure (the checks above do not replace the build log).
- Gradle/AGP-only failures: `EvolveViewModel.kt` has never been compiled; the unit tests have not run under real JUnit; the new workflow test step has not run. (The `ai/` package was type-checked with Kotlin 1.9.24 against stand-ins, see Revision 3.) Rename-over-existing and `fd.sync()` behaviour on Android storage is expected but unverified.
- Chat template fallback behaviour at runtime (`llama_chat_apply_template` with the model's own template, then "chatml").
- NDK 27.2.12479018 / CMake 3.22.1 must be installable on the runner.
- CPU speed without dot-product kernels will be slower than possible; this is deliberate for the baseline.
