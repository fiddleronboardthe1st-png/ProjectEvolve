# Local checks (not part of the app build)

These files are what was used to run the recovery tests in a plain Linux sandbox where Gradle, the Android SDK and Maven are not available.
They are stand-ins, NOT real JUnit and NOT the real Android classes (written by hand), so passing here is not proof that the app builds or works on a phone.
The real checks are the GitHub Actions build, the Gradle unit tests, and the device tests listed in `docs/TEST_REPORT_v0.3.0.md`.

Needs a JRE and the Kotlin 1.9.24 compiler (`kotlinc`); `KC` below is the kotlinc folder. Run from the repository root.

    AI=app/src/main/java/com/projectevolve/app/ai
    T=app/src/test/java/com/projectevolve/app/ai

    # 1) unit tests on a tiny JUnit stand-in
    kotlinc $AI/ModelStore.kt $AI/ReplyMarker.kt $T/*.kt docs/local-checks/junit-shim/Shim.kt docs/local-checks/junit-shim/Runner.kt -d out1
    java -cp out1:$KC/lib/kotlin-stdlib.jar RunnerKt com.projectevolve.app.ai.ModelStoreTest com.projectevolve.app.ai.ReplyMarkerTest

    # 2) real controller / manager / store against a fake engine and stand-in Android classes
    kotlinc -cp $KC/lib/kotlinx-coroutines-core-jvm.jar docs/local-checks/android-stubs/*.kt $AI/*.kt docs/local-checks/ControllerHarness.kt -d out2
    java -cp out2:$KC/lib/kotlin-stdlib.jar:$KC/lib/kotlinx-coroutines-core-jvm.jar ControllerHarnessKt

## Native checks added in v0.3.1 (host only, no Android needed)

Two programs, both built with plain `g++` (C++17). Neither uses the real `llama.h` or the real `jni.h`.

1. **Pure native logic** (`app/src/main/cpp/evolve_text.h`): UTF-8 splitting, the hidden-reasoning gate, BOS de-duplication,
   template helpers. Real code, no stand-ins.
   ```
   cd app/src/main/cpp/host_tests
   g++ -std=c++17 -Wall -Wextra -Werror -I.. evolve_text_test.cpp -o /tmp/evolve_text_test && /tmp/evolve_text_test
   ```
2. **JNI bridge control flow** (`native-stubs/native_harness.cpp`): compiles the REAL `app/src/main/cpp/evolve_llama.cpp`
   against stand-in `jni.h` / `llama.h` / `android/log.h` (in `native-stubs/`) and runs `nativeGenerate` against a scripted
   fake model. The stand-in `llama.h` prototypes were copied from the call sites in the code, which the v0.3.0 report had
   compared with llama.cpp v1.0.0; they are not the real header, so this proves control flow, not API compatibility.
   ```
   g++ -std=c++17 -Wall -Wextra -Idocs/local-checks/native-stubs -Iapp/src/main/cpp \
       docs/local-checks/native-stubs/native_harness.cpp app/src/main/cpp/evolve_llama.cpp -o /tmp/native_harness && /tmp/native_harness
   ```
Neither can tell you anything about speed, memory, or what a real model writes. The Kotlin harness above was not re-run for
v0.3.1 (no Kotlin compiler was available).
