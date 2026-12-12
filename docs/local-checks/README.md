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
