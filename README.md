# Project Evolve v0.2.2

Android foundation for a fully local AI assistant (target: OPPO A3 Pro 5G, ARM64, Android 16).
Kotlin, Jetpack Compose, Room, Gradle. minSdk 26, targetSdk 34.

## What works in the code (not yet verified on a device, see Status)
- Home dashboard with honest AI status ("No model connected") and live counts
- Chat with input and Room-persisted history (replies are a fixed "no model connected" notice)
- Memory notes: create, view/edit, delete (Room)
- Workspace: create, edit, delete text files in the app's private folder only
- Evolution: log proposals and record Approve/Reject. This records a decision only; nothing is applied
- Bottom-bar navigation across all five screens, dark theme

## Placeholders / not included
- No AI model, no llama.cpp, no cloud inference, no code modification, no root access

## Build
- Android Studio: open this folder, let it sync, Run (or Build > Build APK).
- GitHub: push to a repo; the "Build debug APK" workflow runs automatically (or run it via Actions > Run workflow). Download the `ProjectEvolve-debug-apk` artifact. It uses Gradle 8.7 directly, so no wrapper is needed. Android Studio will offer to create one.
- Install: enable "install unknown apps" for your file manager, open the APK.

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
