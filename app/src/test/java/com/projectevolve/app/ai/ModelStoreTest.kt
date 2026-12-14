package com.projectevolve.app.ai

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Plain JVM tests (no Android classes). They exercise the real file logic in ModelStore on a temp folder.
 * "Crash" tests copy the folder at the exact moment between two steps and run recovery on that copy, which is what
 * a process kill at that instant would leave behind.
 */
class ModelStoreTest {
    private lateinit var root: File
    private lateinit var scratch: File
    private var free = 10L * 1024 * 1024 * 1024  // 10 GB free unless a test lowers it

    @Before
    fun setUp() {
        scratch = Files.createTempDirectory("evolve-test").toFile()
        root = File(scratch, "models")
    }

    @After
    fun tearDown() {
        scratch.deleteRecursively()
    }

    // ---- helpers ------------------------------------------------------------------------------------------

    private fun store(fs: FileOps = RealFileOps, dir: File = root) =
        ModelStore(dir, { free }, fs, checkFreeEveryBytes = 1L * MB)

    private fun gguf(size: Int, fill: Int): ByteArray =
        ByteArray(size) { i -> if (i < 4) "GGUF"[i].code.toByte() else fill.toByte() }

    private fun install(s: ModelStore, name: String, data: ByteArray, declared: Long = data.size.toLong()): ModelFile =
        s.beginImport().use { session ->
            session.copy(ByteArrayInputStream(data), declared, { _, _ -> }, { })
            session.commit(name)
        }

    private fun installedBytes(dir: File = root): ByteArray = File(dir, "current/model.gguf").readBytes()

    private fun expectImportError(contains: String, block: () -> Unit) {
        try {
            block()
            fail("expected ModelImportException containing '$contains'")
        } catch (e: ModelImportException) {
            assertTrue("message was: ${e.message}", e.message!!.contains(contains))
        }
    }

    /** Runs the real operations but lets a test make chosen renames/deletes fail, or observe each successful rename. */
    private class FlakyOps(
        private val failRename: (File, File) -> Boolean = { _, _ -> false },
        private val failDelete: (File) -> Boolean = { false },
        private val afterRename: (File, File) -> Unit = { _, _ -> }
    ) : FileOps {
        override fun rename(from: File, to: File): Boolean {
            if (failRename(from, to)) return false
            val ok = RealFileOps.rename(from, to)
            if (ok) afterRename(from, to)
            return ok
        }

        override fun deleteTree(target: File): Boolean = if (failDelete(target)) false else RealFileOps.deleteTree(target)
    }

    private fun snapshot(name: String): File {
        val snap = File(scratch, name)
        root.copyRecursively(snap)
        return snap
    }

    private class ThrowingStream(private val data: ByteArray, private val failAfter: Int) : InputStream() {
        private var pos = 0
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= failAfter) throw IOException("simulated read/write failure")
            val n = minOf(len, failAfter - pos, data.size - pos)
            System.arraycopy(data, pos, b, off, n)
            pos += n
            return n
        }
    }

    // ---- normal install / replace -------------------------------------------------------------------------

    @Test
    fun firstImportInstallsModelAndName() {
        val data = gguf(3000, 7)
        val m = install(store(), "tiny-q4.gguf", data)
        val cur = store().current()
        assertNotNull(cur)
        assertEquals("tiny-q4.gguf", cur!!.name)
        assertEquals(data.size.toLong(), cur.sizeBytes)
        assertEquals(m.id, cur.id)
        assertTrue(data.contentEquals(installedBytes()))
        assertFalse(File(root, "staging").exists())
        assertFalse(File(root, "previous").exists())
    }

    @Test
    fun replacingSwapsModelAndNameTogether() {
        val a = gguf(2000, 1)
        val b = gguf(2500, 2)
        val ma = install(store(), "A.gguf", a)
        val mb = install(store(), "B.gguf", b)
        val cur = store().current()!!
        assertEquals("B.gguf", cur.name)
        assertEquals(2500L, cur.sizeBytes)
        assertNotEquals(ma.id, mb.id)
        assertEquals(mb.id, cur.id)
        assertTrue(b.contentEquals(installedBytes()))
        assertFalse(File(root, "previous").exists())
        assertFalse(File(root, "staging").exists())
    }

    // ---- failures keep the previous model -----------------------------------------------------------------

    @Test
    fun notGgufIsRejectedAndCurrentModelIsKept() {
        val a = gguf(2000, 1)
        val ma = install(store(), "A.gguf", a)
        expectImportError("not a GGUF") {
            install(store(), "bad.gguf", "NOPE-not-a-model".toByteArray())
        }
        assertEquals(ma, store().current())
        assertTrue(a.contentEquals(installedBytes()))
        assertFalse(File(root, "staging").exists())
    }

    @Test
    fun cancelDuringCopyKeepsCurrentModelCleansUpAndReleasesTheGuard() {
        val a = gguf(2000, 1)
        val ma = install(store(), "A.gguf", a)
        var chunks = 0
        try {
            store().beginImport().use { session ->
                session.copy(ByteArrayInputStream(gguf(5 * 1024 * 1024, 9)), -1L, { _, _ -> }) {
                    if (++chunks >= 3) throw CancellationException("user cancelled")
                }
                fail("copy should have been cancelled")
            }
        } catch (e: CancellationException) {
            // expected
        }
        assertEquals(ma, store().current())
        assertTrue(a.contentEquals(installedBytes()))
        assertFalse("partial copy must be removed", File(root, "staging").exists())
        // the guard was released, so another import can start
        install(store(), "C.gguf", gguf(1500, 3))
        assertEquals("C.gguf", store().current()!!.name)
    }

    @Test
    fun unknownSizeStopsCleanlyWhenStorageRunsOut() {
        val a = gguf(2000, 1)
        val ma = install(store(), "A.gguf", a)
        free = 50L * MB  // below the 100 MB floor used while copying
        expectImportError("Ran out of storage") {
            store().beginImport().use { session ->
                session.copy(ByteArrayInputStream(gguf(3 * 1024 * 1024, 5)), -1L, { _, _ -> }, { })
            }
        }
        assertEquals(ma, store().current())
        assertFalse(File(root, "staging").exists())
    }

    @Test
    fun knownSizeThatCannotFitIsRejectedBeforeCopying() {
        val ma = install(store(), "A.gguf", gguf(2000, 1))
        free = 10L * MB
        expectImportError("Not enough free storage") {
            store().beginImport().use { session ->
                session.copy(ByteArrayInputStream(gguf(1000, 5)), 50L * MB, { _, _ -> }, { })
            }
        }
        assertEquals(ma, store().current())
        assertFalse(File(root, "staging").exists())
    }

    @Test
    fun writeFailureOnAFullDiskIsReportedAsStorage() {
        val ma = install(store(), "A.gguf", gguf(2000, 1))
        free = 10L * MB  // under the 32 MB "out of space" threshold
        expectImportError("Ran out of storage") {
            store().beginImport().use { session ->
                session.copy(ThrowingStream(gguf(10_000, 4), 6_000), -1L, { _, _ -> }, { })
            }
        }
        assertEquals(ma, store().current())
        assertFalse(File(root, "staging").exists())
    }

    @Test
    fun readFailureWithPlentyOfSpaceIsReportedAsACopyError() {
        val ma = install(store(), "A.gguf", gguf(2000, 1))
        expectImportError("Could not copy the file") {
            store().beginImport().use { session ->
                session.copy(ThrowingStream(gguf(10_000, 4), 6_000), -1L, { _, _ -> }, { })
            }
        }
        assertEquals(ma, store().current())
        assertFalse(File(root, "staging").exists())
    }

    @Test
    fun copyShorterThanReportedIsRejected() {
        val ma = install(store(), "A.gguf", gguf(2000, 1))
        val data = gguf(3000, 6)
        expectImportError("incomplete") {
            store().beginImport().use { session ->
                session.copy(ByteArrayInputStream(data), data.size + 1000L, { _, _ -> }, { })
            }
        }
        assertEquals(ma, store().current())
        assertFalse(File(root, "staging").exists())
    }

    // ---- swap failures and rollback -----------------------------------------------------------------------

    @Test
    fun failedInstallRenameRollsBackAndKeepsThePreviousModel() {
        val a = gguf(2000, 1)
        val ma = install(store(), "A.gguf", a)
        val ops = FlakyOps(failRename = { from, to -> from.name == "staging" && to.name == "current" })
        expectImportError("previous model was kept") { install(store(ops), "B.gguf", gguf(2500, 2)) }
        assertEquals(ma, store().current())
        assertTrue(a.contentEquals(installedBytes()))
        assertFalse(File(root, "previous").exists())
        assertFalse(File(root, "staging").exists())
    }

    @Test
    fun failureToSetTheCurrentModelAsideLeavesItUntouched() {
        val a = gguf(2000, 1)
        val ma = install(store(), "A.gguf", a)
        val ops = FlakyOps(failRename = { from, to -> from.name == "current" && to.name == "previous" })
        expectImportError("It was not changed") { install(store(ops), "B.gguf", gguf(2500, 2)) }
        assertEquals(ma, store().current())
        assertTrue(a.contentEquals(installedBytes()))
        assertFalse(File(root, "staging").exists())
    }

    @Test
    fun failedRollbackKeepsTheOnlyUsableModelAndItIsRestoredNextStart() {
        val a = gguf(2000, 1)
        val ma = install(store(), "A.gguf", a)
        // Both ways of getting a directory named "current" fail: installing the new one AND putting the old one back.
        val ops = FlakyOps(failRename = { _, to -> to.name == "current" })
        try {
            install(store(ops), "B.gguf", gguf(2500, 2))
            fail("expected ModelRollbackFailedException")
        } catch (e: ModelRollbackFailedException) {
            assertTrue(e.message!!.contains("was not deleted"))
        }
        assertNull("no model is installed right now", store().current())
        assertTrue("previous model must be preserved", a.contentEquals(File(root, "previous/model.gguf").readBytes()))
        assertFalse(File(root, "staging").exists())
        // next start, with working file operations, restores it
        val notice = store().reconcile()
        assertNotNull(notice)
        assertTrue(notice!!.contains("restored"))
        assertEquals(ma, store().current())
        assertTrue(a.contentEquals(installedBytes()))
        assertFalse(File(root, "previous").exists())
    }

    @Test
    fun deletingThePreviousCopyAfterASuccessfulSwapMayFailWithoutFailingTheImport() {
        install(store(), "A.gguf", gguf(2000, 1))
        val b = gguf(2500, 2)
        val ops = FlakyOps(failDelete = { it.name == "previous" })
        val s = store(ops)
        val mb = s.beginImport().use { session ->
            session.copy(ByteArrayInputStream(b), b.size.toLong(), { _, _ -> }, { })
            val m = session.commit("B.gguf")
            assertNotNull("a non-fatal notice is expected", session.notice)
            m
        }
        assertEquals("B.gguf", store().current()!!.name)
        assertTrue(File(root, "previous").exists())
        val notice = store().reconcile()  // next start cleans the leftover
        assertNotNull(notice)
        assertFalse(File(root, "previous").exists())
        assertEquals(mb, store().current())
        assertTrue(b.contentEquals(installedBytes()))
    }

    // ---- interrupted replacement (process killed between steps) -------------------------------------------

    @Test
    fun killedAfterSettingTheOldModelAsideRestoresIt() {
        val a = gguf(2000, 1)
        val ma = install(store(), "A.gguf", a)
        var snap: File? = null
        val ops = FlakyOps(afterRename = { _, to -> if (to.name == "previous") snap = snapshot("killed-1") })
        install(store(ops), "B.gguf", gguf(2500, 2))
        val crashed = snap!!
        assertFalse(File(crashed, "current").exists())  // sanity: this is the half-swapped state
        assertTrue(File(crashed, "previous").exists())
        assertTrue(File(crashed, "staging").exists())

        val recovered = ModelStore(crashed, { free })
        val notice = recovered.reconcile()
        assertTrue(notice!!.contains("restored"))
        assertEquals(ma, recovered.current())
        assertTrue(a.contentEquals(installedBytes(crashed)))
        assertFalse(File(crashed, "previous").exists())
        assertFalse(File(crashed, "staging").exists())
    }

    @Test
    fun killedAfterInstallingTheNewModelKeepsTheNewModelWithItsOwnName() {
        install(store(), "A.gguf", gguf(2000, 1))
        val b = gguf(2500, 2)
        var snap: File? = null
        val ops = FlakyOps(afterRename = { from, to ->
            if (from.name == "staging" && to.name == "current") snap = snapshot("killed-2")
        })
        val newId = install(store(ops), "B.gguf", b).id
        val crashed = snap!!
        assertTrue(File(crashed, "previous").exists())  // sanity: the old copy had not been deleted yet

        val recovered = ModelStore(crashed, { free })
        assertNotNull(recovered.reconcile())
        val cur = recovered.current()!!
        assertEquals("B.gguf", cur.name)          // the name belongs to the installed file
        assertEquals(2500L, cur.sizeBytes)
        assertEquals(newId, cur.id)
        assertTrue(b.contentEquals(installedBytes(crashed)))
        assertFalse(File(crashed, "previous").exists())
        assertNull("recovery is idempotent", recovered.reconcile())
    }

    @Test
    fun killedMidCopyDiscardsThePartialFileAndKeepsTheCurrentModel() {
        val a = gguf(2000, 1)
        val ma = install(store(), "A.gguf", a)
        var snap: File? = null
        var chunks = 0
        store().beginImport().use { session ->
            session.copy(ByteArrayInputStream(gguf(4 * 1024 * 1024, 8)), -1L, { _, _ -> }) {
                if (++chunks == 3) snap = snapshot("killed-3")
            }
            session.commit("B.gguf")
        }
        val crashed = snap!!
        assertTrue(File(crashed, "staging/model.gguf").exists())  // sanity: a partial copy was on disk

        val recovered = ModelStore(crashed, { free })
        recovered.reconcile()
        assertEquals(ma, recovered.current())
        assertTrue(a.contentEquals(installedBytes(crashed)))
        assertFalse(File(crashed, "staging").exists())
    }

    // ---- metadata consistency -----------------------------------------------------------------------------

    @Test
    fun missingMetadataIsRepairedWithASafeNameAndTheRealSize() {
        install(store(), "A.gguf", gguf(2000, 1))
        assertTrue(File(root, "current/meta.properties").delete())
        val s = store()
        val notice = s.reconcile()
        assertTrue(notice!!.contains("name"))
        val cur = s.current()!!
        assertEquals("model.gguf", cur.name)
        assertEquals(2000L, cur.sizeBytes)
        assertTrue(cur.id.isNotEmpty())
        assertTrue(File(root, "current/meta.properties").isFile)
        assertNull(s.reconcile())
    }

    @Test
    fun corruptMetadataIsTreatedAsMissing() {
        install(store(), "A.gguf", gguf(2000, 1))
        File(root, "current/meta.properties").writeText("\u0000\u0001 garbage \\uZZZZ = =")
        val s = store()
        assertNotNull(s.reconcile())
        assertEquals("model.gguf", s.current()!!.name)
        assertEquals(2000L, s.current()!!.sizeBytes)
    }

    @Test
    fun staleMetadataThatDoesNotMatchTheFileIsNotTrusted() {
        install(store(), "A.gguf", gguf(2000, 1))
        File(root, "current/meta.properties").writeText("name=Other-Model.gguf\nid=old-id\nsize=123456\n")
        val s = store()
        assertNotNull(s.reconcile())
        val cur = s.current()!!
        assertEquals("model.gguf", cur.name)  // the stale name is NOT kept
        assertEquals(2000L, cur.sizeBytes)
        assertNotEquals("old-id", cur.id)
    }

    @Test
    fun aMissingOrInvalidModelFileIsReportedAndNothingIsDeleted() {
        install(store(), "A.gguf", gguf(2000, 1))
        assertTrue(File(root, "current/model.gguf").delete())
        val s = store()
        assertTrue(s.reconcile()!!.contains("missing or damaged"))
        assertNull(s.current())
        assertTrue(File(root, "current").exists())
        assertTrue(File(root, "current/meta.properties").exists())

        File(root, "current/model.gguf").writeBytes("XXXX-not-gguf".toByteArray())
        assertNull(store().current())
        assertTrue(File(root, "current/model.gguf").exists())
    }

    @Test
    fun namesAreCleanedAndUnicodeSurvivesARestart() {
        install(store(), "モデル-é.gguf", gguf(1000, 1))
        assertEquals("モデル-é.gguf", store().current()!!.name)
        install(store(), "a\nb\u0007c.gguf", gguf(1000, 2))
        assertEquals("abc.gguf", store().current()!!.name)
        install(store(), "   ", gguf(1000, 3))
        assertEquals("model.gguf", store().current()!!.name)
        install(store(), "x".repeat(400), gguf(1000, 4))
        assertEquals(255, store().current()!!.name.length)
    }

    // ---- failed recovery operations -----------------------------------------------------------------------

    @Test
    fun failedStartupRestoreKeepsTheFilesReportsItAndBlocksNewImportsUntilDeleted() {
        val a = gguf(2000, 1)
        install(store(), "A.gguf", a)
        assertTrue(File(root, "current").renameTo(File(root, "previous")))  // state left by a half-finished swap

        val ops = FlakyOps(failRename = { _, to -> to.name == "current" })
        val notice = store(ops).reconcile()
        assertTrue(notice!!.contains("could not be restored"))
        assertTrue(a.contentEquals(File(root, "previous/model.gguf").readBytes()))  // preserved, not deleted
        assertNull(store(ops).current())

        expectImportError("kept aside") { store(ops).beginImport() }
        assertTrue(a.contentEquals(File(root, "previous/model.gguf").readBytes()))

        store().delete()  // the user's explicit choice clears it
        assertFalse(File(root, "previous").exists())
        install(store(), "C.gguf", gguf(1500, 3))
        assertEquals("C.gguf", store().current()!!.name)
    }

    @Test
    fun deleteStopsWithoutHalfDeletingWhenThePreviousCopyCannotBeRemoved() {
        val a = gguf(2000, 1)
        val ma = install(store(), "A.gguf", a)
        File(root, "current").copyRecursively(File(root, "previous"))  // "swap finished, old copy still there"
        val ops = FlakyOps(failDelete = { it.name == "previous" })
        expectImportError("current model was kept") { store(ops).delete() }
        assertEquals(ma, store().current())
        assertTrue(a.contentEquals(installedBytes()))
        store().delete()
        assertNull(store().current())
        assertFalse(File(root, "previous").exists())
        assertFalse(File(root, "current").exists())
    }

    @Test
    fun deleteRemovesTheModelAndAnyLeftovers() {
        install(store(), "A.gguf", gguf(2000, 1))
        File(root, "staging").mkdirs()
        File(root, "staging/model.gguf").writeBytes(byteArrayOf(1, 2, 3))
        store().delete()
        assertNull(store().current())
        assertFalse(File(root, "staging").exists())
    }

    @Test
    fun aHealthyOrEmptyFolderNeedsNoRecoveryNotice() {
        assertNull(store().reconcile())
        install(store(), "A.gguf", gguf(2000, 1))
        assertNull(store().reconcile())
    }

    // ---- one operation at a time --------------------------------------------------------------------------

    @Test
    fun aSecondStoreCannotImportDeleteOrRecoverWhileAnImportIsActive() {
        val a = gguf(2000, 1)
        install(store(), "A.gguf", a)
        val first = store().beginImport()
        File(root, "staging/in-progress.bin").writeBytes(byteArrayOf(1, 2, 3))
        try {
            val second = store()  // a "newly created ModelManager" on the same folder
            expectImportError("already running") { second.beginImport() }
            expectImportError("already running") { second.delete() }
            assertNull("recovery is skipped, not run", second.reconcile())
            assertTrue("the active import's files must survive", File(root, "staging/in-progress.bin").exists())
            assertTrue(a.contentEquals(installedBytes()))
        } finally {
            first.close()
        }
        assertFalse(File(root, "staging").exists())
        install(store(), "B.gguf", gguf(1500, 2))  // the guard is free again
        assertEquals("B.gguf", store().current()!!.name)
    }

    @Test
    fun whenManyStartAtOnceExactlyOneImportWins() {
        val starters = 8
        val ready = CountDownLatch(starters)
        val go = CountDownLatch(1)
        val done = CountDownLatch(starters)
        val release = CountDownLatch(1)
        val wins = AtomicInteger()
        val refused = AtomicInteger()
        val unexpected = AtomicInteger()
        repeat(starters) {
            Thread {
                ready.countDown()
                go.await()
                try {
                    val session = store().beginImport()
                    wins.incrementAndGet()
                    done.countDown()
                    release.await()
                    session.close()
                } catch (e: ModelImportException) {
                    refused.incrementAndGet()
                    done.countDown()
                } catch (e: Throwable) {
                    unexpected.incrementAndGet()
                    done.countDown()
                }
            }.start()
        }
        ready.await()
        go.countDown()
        // wait until every thread has either won or been refused, while the winner still holds the guard
        done.await()
        assertEquals(1, wins.get())
        assertEquals(starters - 1, refused.get())
        assertEquals(0, unexpected.get())
        release.countDown()
        Thread.sleep(200)
        store().beginImport().close()  // free again
    }

    @Test
    fun differentFoldersDoNotBlockEachOther() {
        val one = store(dir = File(scratch, "one")).beginImport()
        val two = store(dir = File(scratch, "two")).beginImport()
        one.close()
        two.close()
    }
}
