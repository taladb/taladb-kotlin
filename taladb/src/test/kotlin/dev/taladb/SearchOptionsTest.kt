package dev.taladb

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [Bm25Options] and [HybridOptions] against engine 0.13.4, which refuses a
 * negative `candidates` instead of ignoring it. A NaN or infinite double was
 * never valid: it serialises as a bare `NaN`/`Infinity` token, which is not
 * JSON. Both are now refused here, before the engine sees them.
 */
class SearchOptionsTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun negativeCandidatesAreRefused() {
        val error = assertThrows(IllegalArgumentException::class.java) { HybridOptions(candidates = -1) }
        assertTrue(error.message, error.message!!.contains("candidates"))
        assertThrows(IllegalArgumentException::class.java) { HybridOptions(candidates = Int.MIN_VALUE) }
    }

    @Test
    fun nonFiniteNumbersAreRefused() {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            val builders =
                listOf<Pair<String, () -> Any>>(
                    "k1" to { Bm25Options(k1 = bad) },
                    "b" to { Bm25Options(b = bad) },
                    "rrfK" to { HybridOptions(rrfK = bad) },
                    "textWeight" to { HybridOptions(textWeight = bad) },
                    "vectorWeight" to { HybridOptions(vectorWeight = bad) },
                    "k1" to { HybridOptions(bm25 = Bm25Options(k1 = bad)) },
                )
            for ((name, build) in builders) {
                val error = assertThrows("$name = $bad", IllegalArgumentException::class.java) { build() }
                assertTrue(error.message, error.message!!.contains(name))
            }
        }
    }

    @Test
    fun defaultOptionsSendNoKeysSoTheEngineDefaultsApply() {
        assertEquals(JsonObject(emptyMap()), HybridOptions().toJson())
        assertEquals(JsonObject(emptyMap()), Bm25Options().toJson())
    }

    @Test
    fun customOptionsSerialiseToTheEnginesKeys() {
        val options =
            HybridOptions(
                rrfK = 60.0,
                textWeight = 1.5,
                vectorWeight = 0.5,
                candidates = 0,
                bm25 = Bm25Options(k1 = 1.2, b = 0.75, stopwords = false),
            )
        assertEquals(
            JsonObject(
                mapOf(
                    "rrfK" to JsonPrimitive(60.0),
                    "textWeight" to JsonPrimitive(1.5),
                    "vectorWeight" to JsonPrimitive(0.5),
                    "candidates" to JsonPrimitive(0),
                    "k1" to JsonPrimitive(1.2),
                    "b" to JsonPrimitive(0.75),
                    "stopwords" to JsonPrimitive(false),
                ),
            ),
            options.toJson(),
        )
        assertEquals(
            """{"k1":1.2,"b":0.75,"stopwords":false}""",
            Bm25Options(k1 = 1.2, b = 0.75, stopwords = false).toJson().toString(),
        )
        // Zero and negative weights are finite, so they stay the engine's call.
        HybridOptions(textWeight = 0.0, vectorWeight = -1.0, rrfK = 0.0)
    }

    @Test
    fun validCustomOptionsAreAcceptedByTheEngine() =
        runBlocking {
            TalaDB.open(tmp.root.resolve("options.db")).use { db ->
                val docs = db.collection<Doc>("docs")
                docs.createFtsIndex("text")
                docs.createVectorIndex("embedding", dimensions = 2)
                docs.insertMany(
                    listOf(
                        Doc(title = "rust", text = "rust borrow checker", embedding = listOf(1f, 0f)),
                        Doc(title = "kotlin", text = "kotlin coroutines", embedding = listOf(0f, 1f)),
                    ),
                )

                val text = docs.searchText("text", "rust", topK = 5, options = Bm25Options(k1 = 1.2, b = 0.75))
                assertEquals(listOf("rust"), text.map { it.document.title })

                val hybrid =
                    docs.hybridSearch(
                        "text", "rust", "embedding", floatArrayOf(1f, 0f), topK = 2,
                        options =
                            HybridOptions(
                                rrfK = 60.0,
                                textWeight = 1.0,
                                vectorWeight = 1.0,
                                candidates = 10,
                                bm25 = Bm25Options(k1 = 1.2, b = 0.75, stopwords = true),
                            ),
                    )
                assertEquals("rust", hybrid.first().document.title)
            }
        }
}
