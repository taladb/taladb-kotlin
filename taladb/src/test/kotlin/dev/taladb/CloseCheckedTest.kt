package dev.taladb

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [TalaDB.closeChecked] and the close path it shares with [TalaDB.close].
 *
 * A real close-time storage failure cannot be caused from a test: the engine
 * frees the handle and reports a failed final flush only when the disk fails
 * under it, and its C interface has no fault hook. So failures here are
 * simulated through [TalaDB.nativeClose]: the real native close still runs
 * and frees the handle, then the seam throws a [TalaDBException] shaped like
 * the one the JNI shim builds from `taladb_last_error`. Every simulated
 * message says "simulated", so it is never mistaken for a genuine failure.
 */
class CloseCheckedTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file get() = tmp.root.resolve("close.db")

    /** Counts native closes; when [fail] is set, throws after each real one. */
    private class CloseProbe(
        db: TalaDB,
        private val fail: Boolean,
    ) {
        val calls = AtomicInteger()
        private val real = db.nativeClose

        init {
            db.nativeClose = { pointer ->
                calls.incrementAndGet()
                real(pointer)
                if (fail) throw simulatedStorageFailure()
            }
        }
    }

    private suspend fun assertClosed(db: TalaDB) {
        assertTrue(db.isClosed)
        val notes = db.collection<Note>("notes")
        val operations =
            listOf<suspend () -> Unit>(
                { notes.count() },
                { notes.insert(Note(title = "late")) },
                { db.flush() },
                { db.userVersion() },
                { db.collectionNames() },
            )
        for (op in operations) {
            val error = runCatching { op() }.exceptionOrNull()
            assertTrue("expected IllegalStateException, got $error", error is IllegalStateException)
        }
    }

    @Test
    fun checkedCloseSucceedsAndClosesTheDatabase() =
        runBlocking {
            val db = TalaDB.open(file)
            db.collection<Note>("notes").insert(Note(title = "a"))
            val probe = CloseProbe(db, fail = false)

            db.closeChecked()

            assertEquals(1, probe.calls.get())
            assertClosed(db)
            TalaDB.open(file).use { assertEquals(1L, it.collection<Note>("notes").count()) }
        }

    @Test
    fun eventualDurabilityWritesSurviveCheckedCloseAndReopen() =
        runBlocking {
            val db = TalaDB.open(file, TalaDBConfig(flushEveryWrite = false))
            val notes = db.collection<Note>("notes")
            repeat(200) { notes.insert(Note(title = "n$it", stars = it)) }

            // No flush(): the final flush inside the close is what persists them.
            db.closeChecked()

            TalaDB.open(file).use { reopened ->
                val again = reopened.collection<Note>("notes")
                assertEquals(200L, again.count())
                assertEquals(199, again.findOne(buildJsonObject { put("title", "n199") })?.stars)
            }
        }

    @Test
    fun aFailedCheckedCloseThrowsTheEngineErrorAndLeavesTheDatabaseClosed() =
        runBlocking {
            val db = TalaDB.open(file, TalaDBConfig(flushEveryWrite = false))
            db.collection<Note>("notes").insert(Note(title = "a"))
            val probe = CloseProbe(db, fail = true)

            val error = runCatching { db.closeChecked() }.exceptionOrNull()

            assertTrue("expected TalaDBException, got $error", error is TalaDBException)
            assertEquals(TalaDBException.STORAGE, (error as TalaDBException).code)
            assertTrue(error.message, error.message!!.contains("simulated"))
            assertEquals(1, probe.calls.get())
            assertClosed(db)
            // The native handle was freed, so the file lock is released.
            TalaDB.open(file).use { assertEquals(1L, it.collection<Note>("notes").count()) }
        }

    @Test
    fun closingAgainAfterAFailedCheckedCloseFreesNothingAndThrowsNothing() =
        runBlocking {
            val db = TalaDB.open(file)
            val probe = CloseProbe(db, fail = true)

            runCatching { db.closeChecked() }
            db.closeChecked()
            db.close()
            db.closeChecked()

            assertEquals("the handle is freed exactly once", 1, probe.calls.get())
            assertClosed(db)
        }

    @Test
    fun closeStaysSilentWhenTheNativeCloseFails() =
        runBlocking {
            val db = TalaDB.open(file)
            val probe = CloseProbe(db, fail = true)

            db.close() // must not throw: close() keeps its 0.2 contract
            db.close()

            assertEquals(1, probe.calls.get())
            assertClosed(db)
        }

    @Test
    fun useStaysSilentWhenTheNativeCloseFails() =
        runBlocking {
            val db = TalaDB.open(file)
            val probe = CloseProbe(db, fail = true)
            db.use { it.collection<Note>("notes").insert(Note(title = "a")) }
            assertEquals(1, probe.calls.get())
            assertClosed(db)

            // A block's own exception is not replaced or decorated either.
            val other = TalaDB.open(file)
            CloseProbe(other, fail = true)
            val thrown = IllegalStateException("from the block")
            val error = runCatching { other.use { throw thrown } }.exceptionOrNull()
            assertSame(thrown, error)
            assertEquals(0, thrown.suppressed.size)
        }

    /**
     * The engine's error slot is per thread and outlives the call that set
     * it. The shim must read it only after `taladb_close`, which clears it
     * first — otherwise an earlier failed call on the same thread would make
     * a successful close throw. A single-thread dispatcher puts the failing
     * call and the close on the same OS thread.
     */
    @Test
    fun anEarlierEngineErrorOnTheSameThreadDoesNotLeakIntoTheClose() =
        runBlocking {
            val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
            try {
                val db = TalaDB.open(file, dispatcher = thread)
                val failed = runCatching { db.collection<Note>("notes").dropIndex("missing") }.exceptionOrNull()
                assertTrue("expected TalaDBException, got $failed", failed is TalaDBException)

                withContext(thread) { db.closeChecked() }

                assertTrue(db.isClosed)
            } finally {
                thread.close()
            }
        }

    @Test
    fun concurrentCloseAndOperationsFreeTheHandleOnce() =
        runBlocking {
            repeat(5) { round ->
                val db = TalaDB.open(tmp.root.resolve("race-$round.db"))
                val probe = CloseProbe(db, fail = false)
                val notes = db.collection<Note>("notes")
                val operations =
                    (0 until 32).map { i ->
                        async(Dispatchers.IO) { runCatching { notes.insert(Note(title = "n$i")) } }
                    }
                val closers =
                    (0 until 4).map { i ->
                        async(Dispatchers.IO) { runCatching { if (i % 2 == 0) db.closeChecked() else db.close() } }
                    }

                val closeFailures = closers.awaitAll().mapNotNull { it.exceptionOrNull() }
                val opFailures = operations.awaitAll().mapNotNull { it.exceptionOrNull() }

                assertEquals(closeFailures.toString(), 0, closeFailures.size)
                assertTrue(opFailures.toString(), opFailures.all { it is IllegalStateException })
                assertEquals("round $round", 1, probe.calls.get())
                assertClosed(db)
            }
        }

    @Test
    fun aFailedCheckedCloseStillEndsLiveQueriesAndReleasesTheFile() =
        runBlocking {
            val db = TalaDB.open(file)
            val notes = db.collection<Note>("notes")
            val started = Channel<Unit>(Channel.UNLIMITED)
            val ended = Channel<Throwable?>(Channel.UNLIMITED)
            repeat(3) {
                launch(Dispatchers.Default) {
                    ended.send(runCatching { notes.watch().collect { started.send(Unit) } }.exceptionOrNull())
                }
            }
            withTimeout(10_000) { repeat(3) { started.receive() } }
            CloseProbe(db, fail = true)

            val error = runCatching { db.closeChecked() }.exceptionOrNull()

            assertTrue("expected TalaDBException, got $error", error is TalaDBException)
            withTimeout(10_000) {
                repeat(3) {
                    val end = ended.receive()
                    assertTrue("expected IllegalStateException, got $end", end is IllegalStateException)
                }
            }
            // Neither the database nor a live query still holds the file.
            TalaDB.open(file).use { assertEquals(0L, it.collection<Note>("notes").count()) }
        }

    @Test
    fun aMigrationErrorStaysPrimaryWhenTheCloseAfterItFails() =
        runBlocking {
            var probe: CloseProbe? = null
            val boom = IllegalStateException("migration failed")
            val error =
                runCatching {
                    TalaDB.open(
                        file,
                        migrations =
                            listOf(
                                Migration(1) { db ->
                                    probe = CloseProbe(db, fail = true)
                                    throw boom
                                },
                            ),
                    )
                }.exceptionOrNull()

            assertSame(boom, error)
            assertEquals(1, boom.suppressed.size)
            val suppressed = boom.suppressed.single()
            assertTrue("expected TalaDBException, got $suppressed", suppressed is TalaDBException)
            assertEquals(TalaDBException.STORAGE, (suppressed as TalaDBException).code)
            assertEquals(1, probe!!.calls.get())

            // The failed open freed its handle: the file reopens, and the
            // migration runs again from the top.
            var ranAgain = false
            TalaDB.open(file, migrations = listOf(Migration(1) { ranAgain = true })).use {
                assertEquals(1L, it.userVersion())
            }
            assertTrue(ranAgain)
        }

    @Test
    fun aMigrationErrorCarriesNothingExtraWhenTheCloseSucceeds() =
        runBlocking {
            val boom = IllegalStateException("migration failed")
            val error = runCatching { TalaDB.open(file, migrations = listOf(Migration(1) { throw boom })) }.exceptionOrNull()
            assertSame(boom, error)
            assertEquals(0, boom.suppressed.size)
        }

    private companion object {
        fun simulatedStorageFailure() =
            TalaDBException(
                "simulated close-time flush failure (test seam, not a real storage error)",
                TalaDBException.STORAGE,
            )
    }
}
