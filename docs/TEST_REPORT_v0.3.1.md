# Test report: Project Evolve v0.3.1

**Bottom line.** The source changes for v0.3.1 are written, and the pure native logic plus the JNI bridge's control flow were
executed on a host and pass. **The Kotlin code was never compiled, no Gradle build ran, no APK exists, and nothing ran on a
device.** Nothing below should be read as "v0.3.1 works". It means "v0.3.1 is ready to be built and tried."

## 1. Environment this work was done in

| Needed | Available here |
|---|---|
| Network (GitHub clone, Maven, llama.cpp v1.0.0 headers) | **No** (DNS fails) |
| Git history of the real repo / branch `test/v0.3.0-validation` | **No.** The zip has no `.git`. A local baseline commit was made from the zip, see section 7 |
| Gradle, Android SDK, NDK, CMake | **No** |
| Kotlin compiler (`kotlinc`) | **No** |
| `g++` 13 | Yes |
| Real `llama.h`, real `jni.h` | **No** |
| Device / emulator / model file | **No** |

## 2. Root causes found (from reading the v0.3.0 source)

| # | Symptom | Root cause (file) | Evidence level |
|---|---|---|---|
| 1 | Chat does not scroll when swiping up | `LaunchedEffect(msgs.size, streaming?.length) { list.scrollToItem(last) }` in `ChatScreen` (`Screens.kt`) ran on **every streamed token** and snapped to the last item, undoing any scroll away from the bottom. It also aligned the *top* of a long reply to the top of the screen, so the end of a growing reply was not followed, and opening the keyboard shrank a non-reversed list from the bottom, hiding the newest messages. | Read in source. Not reproduced (no device). |
| 2 | `<think>` shown, "internal reasoning" in answers | Reasoning models write `<think>...</think>` before the answer. Nothing in the pipeline separated it: the raw token stream went to the UI and into the database, and from there back into later prompts. | Read in source. |
| 3 | Poor instruction following | Templates that already write BOS into their text (Llama 3, Gemma, Mistral style) were tokenized with `add_special=true`, so a **second** BOS was prepended. Also: stored history was not normalised (a stopped or failed reply leaves two user turns in a row; the 20-row window can start with an assistant turn), and stored replies with raw reasoning were fed back to the model. | Read in source; the double-BOS mechanism is well known but its effect on *these* models was not measured. |
| 4 | Replies take too long | (a) Reasoning models spend the reply budget on hidden thinking. (b) Every reply re-processes the whole history because a fresh context is created each time (no KV reuse). (c) A UI update with a full string copy per token. | (a)(c) read in source. (b) is **not fixed**, see section 6. |
| 5 | Stop / Unload feel stuck | The whole prompt was decoded in one `llama_decode` call, so Stop could not take effect until prompt processing finished; during hidden text there was no callback at all. | Read in source. |
| 6 | A bug in the app's token callback looked like a user cancel | A Kotlin exception in the callback was cleared in native code and reported as "cancelled". | Read in source. |

Reviewed and found **not** to need a change: GGUF validation and transactional import (`ModelStore`), model load/unload
paths (a failed replacement import already restores the previous model; `Load` is only offered while nothing is loaded),
per-reply context/sampler cleanup (RAII guard), native error propagation, file/DB work already off the main thread.

## 3. What changed

| File | Change |
|---|---|
| `app/src/main/cpp/evolve_text.h` (new) | Pure logic: UTF-8 split, `ReasoningGate`, `prompt_ends_in_open_think`, `empty_think_block_from_template`, `prompt_already_starts_with_added_token` |
| `app/src/main/cpp/evolve_llama.cpp` | Uses the above; chunked prompt processing (512) with Stop checks; heartbeats; callback exceptions become errors; null checks on JNI strings; one diagnostic log line per reply. `nativeGenerate`'s JNI signature is **unchanged** |
| `app/src/main/java/.../ai/ReasoningText.kt` (new) | Same rules as the native gate, for already-stored text |
| `.../ai/HistoryBuilder.kt` (new) | History normalisation and "drop oldest exchange" |
| `.../ai/StreamCoalescer.kt` (new) | At most one UI publish per 50 ms |
| `.../ai/LlamaCppEngine.kt` | Ignores empty heartbeat arrays; inference thread is a daemon |
| `.../EvolveViewModel.kt` | Uses the three classes; adds an honest notice when a reply finishes with no visible text |
| `.../ui/Screens.kt` | `ChatScreen` split into `ChatScreen` + stateless `ChatContent`; reversed list; scroll only on item-count change and only when pinned; "Latest ↓" button; stored replies shown without reasoning |
| `app/src/main/AndroidManifest.xml` | `windowSoftInputMode="adjustResize"` |
| `app/build.gradle.kts` | versionCode 6 / versionName 0.3.1; instrumentation test dependencies |
| `app/src/test/.../ReasoningTextTest.kt`, `HistoryBuilderTest.kt`, `StreamCoalescerTest.kt` (new) | Unit tests (not run) |
| `app/src/androidTest/.../ChatContentScrollTest.kt` (new) | Scroll regression tests (not run) |
| `app/src/main/cpp/host_tests/evolve_text_test.cpp` (new) | Host test for the header |
| `docs/local-checks/native-stubs/*` (new) | Stand-in headers + bridge harness |
| `README.md`, `CHANGELOG.md`, `docs/local-checks/README.md`, this file | Documentation |

Not modified: Home, Memory, Workspace, Evolution, navigation, Room entities/DAO/schema, `ModelStore`, `ModelManager`,
`ModelSettings`, `LocalAiController`, `LlamaNative`, `CMakeLists.txt`, workflow, `ModelScreen`. No storage format change; package
name unchanged; no data is rewritten (old replies are only *displayed* without their reasoning block).

## 4. Results

### Passed (executed, with real output)
| Check | Result |
|---|---|
| `evolve_text.h` host test: `g++ -std=c++17 -Wall -Wextra -Werror`, run | **212 checks, 0 failed** |
| Same test against two deliberately broken copies of the header (mutation check) | Broke partial-tag holding: 76 failures. Broke BOS rule: 1 failure. The tests do detect those faults |
| JNI bridge control flow: the real `evolve_llama.cpp` compiled with `-Wall -Wextra` against **stand-in** headers, run against a scripted fake model | **53 checks, 0 failed**, no compiler warnings |
| Same harness against five deliberately broken copies of `evolve_llama.cpp` (no BOS de-dup / whole prompt in one batch / no heartbeats / never add empty-think / callback error treated as cancel) | Each caught (1, 4, 2, 1, 1 failures) |
| Bracket balance of every touched Kotlin file | Balanced. **This is not compilation** |

What the 53 bridge checks cover: multi-byte text split across tokens; hidden reasoning with tags split across tokens;
generation that ends inside reasoning (nothing shown, nothing invented, rc 0); a template that itself opens `<think>`;
Stop honoured while only hidden text is produced; Stop honoured between prompt chunks (1 chunk decoded, 0 tokens sampled);
chunk size never above 512; BOS appears exactly once for three template/vocab combinations; too-long prompt returns code 2
without decoding; unrecognised template and absent template fall back to ChatML; empty reasoning block appended only when
the template carries both the `enable_thinking` flag and the block text; callback exception returns error code 1 with a
message; missing callback method returns an error with a message.

During development two things failed and were fixed before the numbers above: the first version of the header did not
compile (non-copyable class), and the whitespace rule joined words around a mid-answer block ("One" + " Two" gave "OneTwo").
Both were found by these tests.

### Failed
None in the checks that were run.

### Not tested (code exists, nothing ran it)
- Kotlin compilation of any file (new or edited), including `Screens.kt`, `EvolveViewModel.kt`, `LlamaCppEngine.kt`
- Kotlin unit tests: the 3 new classes (`ReasoningTextTest`, `HistoryBuilderTest`, `StreamCoalescerTest`) and the existing `ModelStoreTest` / `ReplyMarkerTest` (no Kotlin compiler, no Gradle)
- The existing `docs/local-checks` Kotlin harness
- Scroll behaviour, keyboard behaviour, "Latest" button (`ChatContentScrollTest` was written, not run)
- Any Home / Memory / Workspace / Evolution / import regression check (those files are unmodified, but nothing was run)

### Blocked
| Item | Blocked by |
|---|---|
| Gradle build, `assembleDebug`, APK | No Gradle/SDK/network |
| C++ compile of `evolve_llama.cpp` against the **real** llama.cpp v1.0.0 and real `jni.h`; CMake/NDK build | No headers, no NDK, no network |
| Any inference on a real model: template recognition, output quality, tokens/s, memory | No model, no device |
| Instrumentation tests | No device/emulator |
| `git clone` of the real repository and branching from `test/v0.3.0-validation` | No network, no `.git` in the zip |

**Risk to flag.** The bridge was written to use only llama.cpp functions that `evolve_llama.cpp` already called in v0.3.0 (so no
new API surface was introduced), but that is an argument, not a compile. If CI reports a native compile error, it will be in
`evolve_llama.cpp`; the stand-in `llama.h` copies call-site signatures and cannot catch a mismatch with the real header.

## 5. Device test plan (needed before calling v0.3.1 done)

Build `fix/v0.3.1` in CI, install, then:

1. **Scrolling.** Build up a long chat (about 30 messages; short replies are fine). Swipe through to the very first message: every message is reachable.
2. **No yank.** Send a prompt that makes a long reply. While it streams, swipe up and stop: the view must stay where you left it and a "Latest ↓" button must appear. Tap it: the newest text is at the bottom. Scroll back down by hand while streaming: the list follows again.
3. **Following.** Send a prompt and do not touch the screen: the end of the growing reply stays visible.
4. **Keyboard.** Tap the message field: the latest message and the input stay visible, nothing is covered. Rotate / dismiss keyboard.
5. **Reasoning.** Load a reasoning-capable model (e.g. a Qwen3 or DeepSeek-R1-distill GGUF). Ask a question: no `<think>`, no reasoning text appears. Old v0.3.0 replies that contained `<think>` now show without it. If the model burns the whole reply length thinking, a Notice about it appears instead of an empty bubble.
6. **Diagnostics.** `adb logcat -s EvolveLlama` after each reply. Record from the `generate:` line: `template=[...]` (is it "model template"?), `bos_deduped`, `empty_think_added`, `prompt_opened_think`, prompt tok/s, generation tok/s, `stop=`. If it says "ChatML fallback" for a model that should have its own template, that model's template is not supported by llama.cpp's built-in applier: report the model name.
7. **Stop.** With a ~1500-token history, press Stop right after sending: it must react within a second or two (before: only after the whole prompt was processed). Also Unload during a reply.
8. **Regression.** Home, Memory create/edit, Workspace create/edit, Evolution propose/approve, Local model import/load/unload/delete, restart app and confirm model and chat persist.
9. **Performance baseline** (v0.3.0 vs v0.3.1 on the same model, same prompt): time to first visible token and generation tok/s from the log line; and for thread count 2 / 3 / 4 in settings. Nothing here has been measured, so no speed-up is claimed.

## 6. Known issues and proposals not implemented

Not implemented on purpose (each would be a risky blind change from this environment):

- **Re-processing the history every reply** (largest remaining latency cost). Fix: keep one context across turns and reuse the matching KV prefix. Needs llama.cpp's memory/KV API as it exists in the pinned v1.0.0 and on-device measurement.
- **ARMv8.2 dot-product kernels.** The build does not enable them (deliberately, per v0.3.0 notes). The Dimensity 6300's A76/A55 cores have them, so this is probably the biggest throughput lever, but it would crash older arm64 phones with SIGILL unless guarded. Try as a CI experiment and measure.
- **Thread count.** Default stays at min(cores, 4). The chip is 2 big + 6 little cores; the best value is a measurement (step 9), not a guess.
- **Repetition control.** No repetition penalty in the sampler (its API signature has changed between llama.cpp versions; unverified). If repeats persist after the BOS/template fixes, add it with the real header at hand.
- **Special tokens in user text.** The prompt is tokenized with special-token parsing on, so a user message that literally contains e.g. `<|im_end|>` is interpreted as a control token. Fixing it needs segment-wise tokenization.
- **Unsupported reasoning formats.** Only `<think>...</think>` is handled. Models with other conventions (e.g. channel-based formats) are not.
- A reply that legitimately discusses the literal text `<think>` would have that part hidden.
- Reasoning is switched off only for templates that advertise `enable_thinking` **and** contain the empty-block text; for other reasoning models it is hidden but still costs tokens (and the notice appears if it eats the whole budget).
- The whole chat table is still loaded and re-queried on insert (list rendering is lazy). Fine for hundreds of messages; revisit if history grows into the thousands.
- `LlamaCppEngine` never closes its single-thread dispatcher (now a daemon thread, so it cannot hold the process open).
- The v0.3.0 report (`docs/TEST_REPORT_v0.3.0.md`) is unchanged and still describes the pre-build state.

## 7. Git state

The zip contained no repository. In this sandbox a repo was created from the zip contents:
- `baseline-from-zip`: one commit, the unmodified zip (stands in for `test/v0.3.0-validation`; **assumes your branch tip equals the zip**)
- `fix/v0.3.1`: the v0.3.1 changes on top

The commit hash therefore exists only here. To get it onto the real repository, check out `test/v0.3.0-validation`, create
`fix/v0.3.1`, and apply `ProjectEvolve-v0.3.1.patch` with `git am`. `main` and all other branches/tags are untouched.
