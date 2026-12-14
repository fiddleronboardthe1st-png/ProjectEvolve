# Changelog

## v0.3.1 (source changes only: NOT yet built or run; see docs/TEST_REPORT_v0.3.1.md)
Fixes for problems seen on the device with v0.3.0.
- Chat scrolling: the list scrolled itself to the bottom on every streamed token, so scrolling up while a reply was
  being written was undone immediately. The list is now reversed (newest at the bottom edge), is scrolled by code only when
  a message is added or a reply starts/ends and the reader is at the bottom, and shows a "Latest" button after scrolling up.
  The latest message also stays in view when the keyboard opens. `windowSoftInputMode=adjustResize` set explicitly.
- Hidden reasoning (`<think>...</think>`) is no longer shown: removed while streaming (tag-split-safe) and when displaying
  or re-sending replies already stored by v0.3.0. If a model spends its whole reply length on reasoning, the app now says so.
- Duplicate BOS token removed: templates that already write BOS (Llama 3, Gemma, Mistral style) got a second one from the
  tokenizer. Templates that can switch reasoning off (an `enable_thinking` flag) are asked to, using the block text found in
  the template itself.
- History sent to the model is normalised (strict user/assistant alternation, starting with a user turn; stopped or failed
  replies no longer leave two user turns in a row).
- Stop/Unload now respond during prompt processing (chunked, 512 tokens) and during hidden reasoning (heartbeats).
- A throwing token callback is reported as an error instead of looking like a cancel; the native log line per reply
  (`adb logcat -s EvolveLlama`) now states the template used, tokens/s for prompt and generation, and why generation stopped.
- Streaming text reaches the UI at most every 50 ms instead of per token.
- New tests: 212 host checks for the pure native logic, 53 for the JNI bridge control flow (fake model), Kotlin unit tests,
  and an instrumented scroll test. Only the two native suites have been executed so far.
- Versions: versionCode 6, versionName 0.3.1. No storage format or package name changes.

## v0.3.0 (unverified: not built or run)
- Added llama.cpp (v1.0.0, CPU, arm64-v8a) with a JNI bridge and `InferenceEngine` abstraction
- Added Local model screen: GGUF import via document picker, load/unload/delete, status, settings
- Chat now streams real model output with Stop, error notices and context trimming; assistant replies stored with role "assistant"
- Raised minSdk 26 to 28; pinned NDK 27.2.12479018; workflow installs NDK/CMake
- Preserved: Home, Memory, Workspace, Evolution, navigation, Room schema (no migration needed)
- Model import is transactional: the new model is copied and verified first, then swapped in with directory renames; the model and its saved name always live in the same folder, so they cannot disagree. Interrupted swaps are repaired at start.
- If a replacement fails or is cancelled after the running model was unloaded, the previous model is reloaded with the exact settings it had, and the app only says so if the reload really succeeded
- Only one import / delete / recovery runs at a time; chat replies cut short by Unload, Delete, replacement, Stop or an error are saved with an "interrupted" marker instead of looking complete

## v0.2.2
- Real version label, UTF-8 byte size limit, workspace error dialog (device-tested by the user)
