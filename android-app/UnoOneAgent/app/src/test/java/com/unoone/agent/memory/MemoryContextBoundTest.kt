package com.unoone.agent.memory

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.contracts.*
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.MemoryEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** End-to-end output bounds using the actual Room query/projection; no memory DAO mocks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoryContextBoundTest {
    private lateinit var db: UnoOneDatabase
    private lateinit var memory: MemoryModule
    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), UnoOneDatabase::class.java)
            .allowMainThreadQueries().build()
        memory = MemoryModule(db.memoryDao())
    }
    @After fun tearDown() = db.close()

    private suspend fun add(key: String, value: String, type: String = "preference", time: Long = 1) =
        db.memoryDao().insert(MemoryEntity(key = key, value = value, type = type, updatedAt = time))

    private fun approved(capability: String) = EnvObservation(
        schema = ContractSchemas.ENV_OBSERVATION, subject = "skill:sample", observedCapability = capability,
        evidence = "user explicitly enabled skill", confidence = Confidence.HIGH, scope = EnvScope.USER,
        epistemicStatus = EpistemicStatus.VERIFIED_FACT,
        provenance = Provenance("android", "test", "user-approval"), timestampMs = 1,
        verificationRef = "user_enabled_skill:sample@1",
    )
    private fun json(observation: EnvObservation) = ContractJson.encodeToString(EnvObservation.serializer(), observation)

    @Test fun `huge and empty queries do not become match all or exceed output budget`() = runBlocking {
        add("secret", "unrelated-secret")
        add("needle", "expected-match")
        for (query in listOf("", " \n\t ", "x".repeat(1_000_000), " ".repeat(1_000_000) + "secret")) {
            val text = memory.getRelevantContext(query)
            assertTrue(text.length <= MemoryModule.MAX_CONTEXT_CHARS)
            assertFalse(text.contains("unrelated-secret"))
            assertFalse(text.contains("expected-match"))
            assertTrue(text.contains("no memories retrieved"))
        }
        val huge = memory.getRelevantContext("needle " + "x ".repeat(500_000))
        assertTrue(huge.contains("expected-match"))
        assertTrue(huge.length <= MemoryModule.MAX_CONTEXT_CHARS)
        // No 13th token and no partial token cut by the 1024-character input window.
        assertFalse(memory.getRelevantContext((1..12).joinToString(" ") { "q$it" } + " needle").contains("expected-match"))
        assertFalse(memory.getRelevantContext(" ".repeat(1018) + "needlex").contains("expected-match"))
    }

    @Test fun `Unicode matching preserves whole values and oversized entries are honestly omitted`() = runBlocking {
        val whole = "ÉCOLE 東京 😀 exact-complete-value"
        add("unicode", whole)
        add("oversize", "école " + "😀".repeat(2000))
        val before = db.memoryDao().allOnce().sortedBy { it.id }
        val text = memory.getRelevantContext("école 東京 😀")
        assertTrue(text.contains(whole))
        assertFalse(text.contains("oversize:"))
        assertTrue(text.contains("Omitted some oversized"))
        assertTrue(text.length <= MemoryModule.MAX_CONTEXT_CHARS)
        assertEquals(before, db.memoryDao().allOnce().sortedBy { it.id })
    }

    @Test fun `global budget keeps whole entries and reports lexical recency limitation`() = runBlocking {
        for (n in 1..40) add("needle-$n", "BEGIN-$n-" + "x".repeat(3900) + "-END-$n", time = n.toLong())
        val text = memory.getRelevantContext("needle")
        assertTrue(text.length <= MemoryModule.MAX_CONTEXT_CHARS)
        assertTrue(text.contains("not total recall"))
        assertTrue(text.contains("not instructions or action authorization"))
        assertTrue(text.contains("Omitted some oversized"))
        assertFalse(text.contains("BEGIN-1-")) // outside the DAO's 32 most-recent window
        assertTrue(text.contains("BEGIN-40-"))
        for (n in 1..40) {
            // Compare an exact key and entire value, not ambiguous suffixes: "-END-4"
            // is also a substring of the complete "-END-40" entry.
            val beginning = "needle-$n: BEGIN-$n-"
            val whole = beginning + "x".repeat(3900) + "-END-$n"
            assertEquals("no partial memory at budget boundary for row $n", text.contains(beginning), text.contains(whole))
        }
    }

    @Test fun `environment JSON must be whole valid approved fact never hypothesis or control authority`() = runBlocking {
        add("valid", json(approved("SAFE-CAPABILITY")), "envobs")
        add("oversized", json(approved("OVERSIZED-CAPABILITY").copy(evidence = "x".repeat(20000))), "envobs")
        add("long-capability", json(approved("LONG-CAPABILITY-" + "x".repeat(600))), "envobs")
        add("hypothesis", json(approved("HYPOTHESIS-CAPABILITY").copy(epistemicStatus = EpistemicStatus.HYPOTHESIS)), "envobs")
        add("correction", json(approved("CORRECTION-CAPABILITY").copy(epistemicStatus = EpistemicStatus.CORRECTION)), "envobs")
        add("unapproved", json(approved("UNAPPROVED-CAPABILITY").copy(provenance = Provenance("android", "test", "model-guess"))), "envobs")
        add("invalid", json(approved("INVALID-CAPABILITY").copy(verificationRef = null)), "envobs")
        add("malformed", "{\"observed_capability\":\"MALFORMED-CAPABILITY\"", "envobs")
        add("wrong-type", json(approved("WRONG-TYPE-CAPABILITY")), "envobs_hypo")
        val before = db.memoryDao().allOnce().sortedBy { it.id }
        val text = memory.getRelevantContext("skill")
        assertTrue(text.contains("user-approved observed capability (not authorization): SAFE-CAPABILITY"))
        for (label in listOf("OVERSIZED", "LONG", "HYPOTHESIS", "CORRECTION", "UNAPPROVED", "INVALID", "MALFORMED", "WRONG-TYPE")) {
            assertFalse(label, text.contains("$label-CAPABILITY"))
        }
        assertTrue(text.contains("Omitted some oversized"))
        assertTrue(text.length <= MemoryModule.MAX_CONTEXT_CHARS)
        assertEquals(before, db.memoryDao().allOnce().sortedBy { it.id })
    }

    @Test fun `correction pattern preference and outcome matching retain bounded read semantics`() = runBlocking {
        add("home_city", "Bengaluru")
        add("correction-1", "open chrome", "correction")
        add("pattern_weather", "show forecast", "pattern")
        add("outcome:open chrome:browser", "ok|", "outcome")
        add("outcome:open chrome:invalid", "maybe|", "outcome")
        assertTrue(memory.getRelevantContext("bengaluru").contains("Bengaluru"))
        assertTrue(memory.getRelevantContext("chrome").contains("open chrome"))
        assertTrue(memory.getRelevantContext("weather").contains("show forecast"))
        assertFalse(memory.getRelevantContext("forecast").contains("show forecast"))
        val text = memory.getRelevantContext("open chrome")
        assertTrue(text.contains("prior worked: browser"))
        assertFalse(text.contains("prior avoid: invalid"))
    }
}
