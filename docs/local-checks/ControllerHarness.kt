// LOCAL-ONLY harness. Runs the REAL LocalAiController + ModelManager + ModelStore against a fake InferenceEngine and
// minimal stand-ins for Android classes. It is NOT an on-device test and does not touch llama.cpp.
import android.app.ActivityManager
import android.app.Application
import android.content.ContentResolver
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import com.projectevolve.app.ai.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class FakeUri(val id: String) : Uri()
class Doc(val name: String, val size: Long, val open: () -> InputStream)

class MemPrefs : SharedPreferences {
    private val m = HashMap<String, Any?>()
    override fun getInt(key: String, def: Int) = (m[key] as? Int) ?: def
    override fun getFloat(key: String, def: Float) = (m[key] as? Float) ?: def
    override fun getString(key: String, def: String?) = (m[key] as? String) ?: def
    override fun edit() = object : SharedPreferences.Editor {
        override fun putInt(key: String, v: Int) = apply { m[key] = v }
        override fun putFloat(key: String, v: Float) = apply { m[key] = v }
        override fun putString(key: String, v: String?) = apply { m[key] = v }
        override fun remove(key: String) = apply { m.remove(key) }
        override fun apply() {}
    }
}

class FakeResolver(val docs: MutableMap<String, Doc>) : ContentResolver() {
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? {
        val d = docs[(uri as FakeUri).id]!!
        return object : Cursor {
            override fun moveToFirst() = true
            override fun getColumnIndex(name: String) = if (name == "_display_name") 0 else 1
            override fun isNull(i: Int) = i == 1 && d.size < 0
            override fun getString(i: Int) = d.name
            override fun getLong(i: Int) = d.size
            override fun close() {}
        }
    }
    override fun openInputStream(uri: Uri): InputStream? = docs[(uri as FakeUri).id]!!.open()
}

class FakeApp(private val dir: File, private val resolver: ContentResolver) : Application() {
    private val prefs = HashMap<String, MemPrefs>()
    override val filesDir: File get() = dir
    override val contentResolver: ContentResolver get() = resolver
    @Suppress("UNCHECKED_CAST")
    override fun <T> getSystemService(cls: Class<T>): T = ActivityManager() as T
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs.getOrPut(name) { MemPrefs() }
}

data class LoadCall(val path: String, val name: String, val ctx: Int, val threads: Int)

/** Records every call. Can fail a chosen load, and can hold unload() open after it has already unloaded. */
class FakeEngine : InferenceEngine {
    private val _state = MutableStateFlow<EngineState>(EngineState.Unloaded)
    override val state: StateFlow<EngineState> get() = _state
    val loads = ArrayList<LoadCall>()
    @Volatile var unloads = 0
    @Volatile var failLoadNumber = -1          // 1-based index of the load() call that should fail
    @Volatile var unloadHold: CompletableDeferred<Unit>? = null
    override suspend fun load(path: String, displayName: String, contextLength: Int, threads: Int) {
        loads += LoadCall(path, displayName, contextLength, threads)
        if (loads.size == failLoadNumber) { _state.value = EngineState.Failed("simulated load failure"); throw InferenceException("simulated load failure") }
        _state.value = EngineState.Loaded(displayName)
    }
    override fun generate(turns: List<ChatTurn>, params: GenerationParams): Flow<String> = emptyFlow()
    override suspend fun unload() {
        unloads++
        _state.value = EngineState.Unloaded
        unloadHold?.await()   // engine is already unloaded; the caller can still be cancelled while waiting
    }
    override fun cancelGeneration() {}
    override fun shutdown() {}
}

fun gguf(size: Int, fill: Int) = ByteArray(size) { i -> if (i < 4) "GGUF"[i].code.toByte() else fill.toByte() }

/** Serves [data] in 1 MB chunks and, if asked, stops after the first chunk until released. */
class GatedStream(private val data: ByteArray, private val gate: Boolean, val reached: CountDownLatch, val release: CountDownLatch) : InputStream() {
    private var pos = 0; private var gated = false
    override fun read(): Int = throw UnsupportedOperationException()
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (gate && pos > 0 && !gated) { gated = true; reached.countDown(); release.await(10, TimeUnit.SECONDS) }
        if (pos >= data.size) return -1
        val n = minOf(len, 1 shl 20, data.size - pos)
        System.arraycopy(data, pos, b, off, n); pos += n; return n
    }
}

class Rig(val fsOps: FileOps = RealFileOps, val dir: File = Files.createTempDirectory("rig").toFile()) {
    val docs = HashMap<String, Doc>()
    val app = FakeApp(dir, FakeResolver(docs))
    val engine = FakeEngine()
    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val manager = ModelManager(app, fsOps)
    val ai = LocalAiController(app, scope, engine, manager)
    fun doc(id: String, name: String, data: ByteArray, size: Long = data.size.toLong()): FakeUri {
        docs[id] = Doc(name, size) { ByteArrayInputStream(data) }; return FakeUri(id)
    }
    fun waitUntil(what: String, ms: Long = 8000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) { if (System.currentTimeMillis() > end) throw AssertionError("timed out waiting for: $what"); Thread.sleep(10) }
    }
    private fun importJob(): Job? {
        val f = LocalAiController::class.java.getDeclaredField("importJob"); f.isAccessible = true
        return f.get(ai) as Job?
    }
    fun joinImport() { runBlocking { withTimeout(10_000) { importJob()?.join() } } }
    fun importAndWait(uri: Uri) { ai.importModel(uri); joinImport() }
    fun loadAndWait() {
        ai.load()
        try { waitUntil("model loaded") { engine.state.value is EngineState.Loaded } }
        catch (e: AssertionError) { throw AssertionError("${e.message} | modelFile=${ai.modelFile.value} message=${ai.message.value} engine=${engine.state.value} loads=${engine.loads}") }
    }
    fun close() { scope.cancel(); dir.deleteRecursively() }
}

var failures = 0
fun check(name: String, cond: Boolean, detail: () -> String = { "" }) { if (!cond) { failures++; println("   CHECK FAILED: $name ${detail()}") } }
fun scenario(name: String, body: () -> Unit) {
    val before = failures
    try { body() } catch (e: Throwable) { failures++; println("   EXCEPTION: $e") }
    println((if (failures == before) "PASS  " else "FAIL  ") + name)
}

fun main() {
    scenario("replace succeeds: new model installed, engine left unloaded, no false messages") {
        val r = Rig()
        r.importAndWait(r.doc("a", "A.gguf", gguf(2000, 1)))
        r.ai.updateSettings(ModelSettings(contextLength = 2048, threads = 3)); r.loadAndWait()
        r.importAndWait(r.doc("b", "B.gguf", gguf(2500, 2)))
        check("B installed", r.ai.modelFile.value?.name == "B.gguf")
        check("engine unloaded", r.engine.state.value is EngineState.Unloaded)
        check("no restore attempted", r.engine.loads.size == 1)
        check("no message", r.ai.message.value == null, { "was: ${r.ai.message.value}" })
        r.close()
    }

    scenario("cancel during the copy never unloads the running model") {
        val r = Rig()
        r.importAndWait(r.doc("a", "A.gguf", gguf(2000, 1))); r.loadAndWait()
        val unloadsBefore = r.engine.unloads
        val reached = CountDownLatch(1); val release = CountDownLatch(1)
        r.docs["b"] = Doc("B.gguf", -1) { GatedStream(gguf(5 shl 20, 2), true, reached, release) }
        r.ai.importModel(FakeUri("b"))
        check("copy reached the gate", reached.await(5, TimeUnit.SECONDS))
        r.ai.cancelImport(); release.countDown()
        r.joinImport()
        check("engine never unloaded by the cancelled import", r.engine.unloads == unloadsBefore, { "unloads=${r.engine.unloads} before=$unloadsBefore" })
        check("still loaded", r.engine.state.value is EngineState.Loaded)
        check("model A still installed", r.ai.modelFile.value?.name == "A.gguf")
        check("no partial copy left", !File(r.dir, "models/staging").exists())
        r.close()
    }

    scenario("install fails after unload: previous model reloaded with its EXACT settings, honestly reported") {
        val a = gguf(2000, 1)
        val fail = FlakyOpsFail { from, to -> from.name == "staging" && to.name == "current" }
        fail.armed = false
        val r = Rig(fail)
        r.importAndWait(r.doc("a", "A.gguf", a))
        r.ai.updateSettings(ModelSettings(contextLength = 3072, threads = 3)); r.loadAndWait()
        r.ai.updateSettings(ModelSettings(contextLength = 1024, threads = 1))   // changed AFTER loading
        val unloadsBefore = r.engine.unloads
        fail.armed = true
        r.importAndWait(r.doc("b", "B.gguf", gguf(2500, 2)))
        check("unloaded once for the swap", r.engine.unloads == unloadsBefore + 1)
        check("reloaded", r.engine.loads.size == 2, { "loads=${r.engine.loads}" })
        val last = r.engine.loads.last()
        check("same model path", last.path == r.manager.path)
        check("same name", last.name == "A.gguf")
        check("exact context and threads, not the new slider values", last.ctx == 3072 && last.threads == 3, { "$last" })
        check("engine Loaded", r.engine.state.value is EngineState.Loaded)
        check("message says reloaded and kept", r.ai.message.value?.contains("was reloaded") == true && r.ai.message.value?.contains("previous model was kept") == true, { r.ai.message.value ?: "null" })
        check("A still installed, bytes intact", r.ai.modelFile.value?.name == "A.gguf" && a.contentEquals(File(r.manager.path).readBytes()))
        r.close()
    }

    scenario("restore itself fails: never claims it was restored") {
        val fail = FlakyOpsFail { from, to -> from.name == "staging" && to.name == "current" }
        fail.armed = false
        val r = Rig(fail)
        r.importAndWait(r.doc("a", "A.gguf", gguf(2000, 1))); r.loadAndWait()
        fail.armed = true
        r.engine.failLoadNumber = 2
        r.importAndWait(r.doc("b", "B.gguf", gguf(2500, 2)))
        val msg = r.ai.message.value ?: ""
        check("not reported as reloaded", !msg.contains("was reloaded"), { msg })
        check("tells the user it could not be reloaded", msg.contains("could not be reloaded"), { msg })
        check("engine is not Loaded", r.engine.state.value !is EngineState.Loaded)
        check("previous model still stored", r.ai.modelFile.value?.name == "A.gguf")
        r.close()
    }

    scenario("cancelled right after the unload: previous model is put back") {
        val r = Rig()
        r.importAndWait(r.doc("a", "A.gguf", gguf(2000, 1)))
        r.ai.updateSettings(ModelSettings(contextLength = 2560, threads = 2)); r.loadAndWait()
        r.engine.unloadHold = CompletableDeferred()
        val unloadsBefore = r.engine.unloads
        r.ai.importModel(r.doc("b", "B.gguf", gguf(2500, 2)))
        r.waitUntil("unload started") { r.engine.unloads == unloadsBefore + 1 }
        r.ai.cancelImport()
        r.joinImport()
        r.waitUntil("restore to finish") { r.engine.loads.size == 2 }
        check("A still installed (the swap never ran)", r.ai.modelFile.value?.name == "A.gguf")
        check("reloaded with exact settings", r.engine.loads.last().ctx == 2560 && r.engine.loads.last().threads == 2, { "${r.engine.loads.last()}" })
        check("engine Loaded again", r.engine.state.value is EngineState.Loaded)
        r.close()
    }

    scenario("rollback fails too: nothing is claimed restored, files kept, next start restores the model") {
        val a = gguf(2000, 1)
        val dir = Files.createTempDirectory("rig2").toFile()
        val r = Rig(FlakyOpsFail { _, to -> to.name == "current" }, dir)
        r.importAndWait(r.doc("a", "A.gguf", a))
        // the failing ops also block the very first install, so install A with real ops first
        r.close()
        val r0 = Rig(RealFileOps, dir); r0.importAndWait(r0.doc("a", "A.gguf", a)); r0.loadAndWait()
        r0.scope.cancel()
        val r1 = Rig(FlakyOpsFail { _, to -> to.name == "current" }, dir)
        r1.loadAndWait()
        r1.importAndWait(r1.doc("b", "B.gguf", gguf(2500, 2)))
        val msg = r1.ai.message.value ?: ""
        check("no false reload claim", !msg.contains("was reloaded"), { msg })
        check("explains the model was not deleted", msg.contains("not deleted"), { msg })
        check("no model installed right now", r1.ai.modelFile.value == null)
        check("previous bytes preserved on disk", a.contentEquals(File(dir, "models/previous/model.gguf").readBytes()))
        r1.scope.cancel()
        // "next app start" with working file operations
        val r2 = Rig(RealFileOps, dir)
        check("startup restored the model before showing it", r2.ai.modelFile.value?.name == "A.gguf" && a.contentEquals(File(r2.manager.path).readBytes()))
        check("startup notice shown", r2.ai.message.value?.contains("restored") == true, { r2.ai.message.value ?: "null" })
        check("engine is not auto-loaded", r2.engine.state.value is EngineState.Unloaded)
        r2.close()
    }

    scenario("delete / load are refused while an import is running") {
        val r = Rig()
        r.importAndWait(r.doc("a", "A.gguf", gguf(2000, 1)))
        val reached = CountDownLatch(1); val release = CountDownLatch(1)
        r.docs["b"] = Doc("B.gguf", -1) { GatedStream(gguf(5 shl 20, 2), true, reached, release) }
        r.ai.importModel(FakeUri("b")); check("copy started", reached.await(5, TimeUnit.SECONDS))
        r.ai.deleteModel()
        check("delete refused with a message", r.ai.message.value?.contains("Wait for the import") == true, { r.ai.message.value ?: "null" })
        check("A untouched", r.ai.modelFile.value?.name == "A.gguf" && File(r.manager.path).exists())
        // a second manager (e.g. a new view model) can neither recover nor delete while the import owns the files
        val other = ModelManager(r.app)
        check("second manager skipped recovery", other.startupNotice == null)
        check("second manager's delete refused", try { other.delete(); false } catch (e: ModelImportException) { true })
        check("staging still there", File(r.dir, "models/staging").exists())
        release.countDown(); r.joinImport()
        check("import then completed", r.ai.modelFile.value?.name == "B.gguf")
        r.close()
    }

    println(if (failures == 0) "\nALL CONTROLLER SCENARIOS PASSED" else "\n$failures CHECK(S) FAILED")
    System.exit(if (failures == 0) 0 else 1)
}

class FlakyOpsFail(private val failRename: (File, File) -> Boolean) : FileOps {
    @Volatile var armed = true
    override fun rename(from: File, to: File): Boolean = if (armed && failRename(from, to)) false else RealFileOps.rename(from, to)
    override fun deleteTree(target: File): Boolean = RealFileOps.deleteTree(target)
}
