package dev.taladb

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The ways a 0.2.x app closes a database, written as that app wrote them.
 * These must keep compiling and behaving the same now that [TalaDB.closeChecked]
 * exists: `close()` stays a non-throwing `AutoCloseable.close` override.
 */
class CloseCompatibilityTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun closeIsStillAnAutoCloseableCloseUsableAsAReference() =
        runBlocking {
            val db = TalaDB.open(tmp.root.resolve("compat.db"))
            val resource: AutoCloseable = db
            val closer: (TalaDB) -> Unit = TalaDB::close

            closer(db)
            resource.close()

            assertTrue(db.isClosed)
        }

    @Test
    fun useAndTryFinallyStillCloseTheDatabase() =
        runBlocking {
            val file = tmp.root.resolve("compat.db")
            val used = TalaDB.open(file)
            used.use { it.collection<Note>("notes").insert(Note(title = "a")) }
            assertTrue(used.isClosed)

            val manual = TalaDB.open(file)
            try {
                assertEquals(1L, manual.collection<Note>("notes").count())
            } finally {
                manual.close()
            }
            assertTrue(manual.isClosed)
        }

    @Test
    fun eventualDurabilityThenFlushThenCloseStillPersists() =
        runBlocking {
            // The 0.2 way to make batched writes durable: flush, then close.
            val file = tmp.root.resolve("compat.db")
            TalaDB.open(file, TalaDBConfig(flushEveryWrite = false)).use { db ->
                repeat(50) { db.collection<Note>("notes").insert(Note(title = "n$it")) }
                db.flush()
            }
            TalaDB.open(file).use { assertEquals(50L, it.collection<Note>("notes").count()) }
        }
}
