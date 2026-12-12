# Changelog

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
