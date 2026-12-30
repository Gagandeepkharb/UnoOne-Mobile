package com.unoone.agent.vault

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the threadId contract of TRANSCRIPT envelopes: an additive optional
 * field that is ABSENT from the payload when the turn has no thread, so
 * envelope readers that predate threads decode these records unchanged, and
 * PRESENT (the thread travels with every record) when the turn belongs to
 * the chat UI's history drawer.
 */
class VaultTranscriptThreadFieldTest {

    private fun payload(m: VaultRecordFactory.Mapped): kotlinx.serialization.json.JsonObject =
        kotlinx.serialization.json.Json.parseToJsonElement(m.content.decodeToString()).jsonObject

    @Test
    fun `a turn with no thread keeps the legacy payload byte-for-byte - no threadId key at all`() {
        val m = VaultRecordFactory.forTurn(
            recordId = "11111111-1111-4111-8111-111111111111",
            transactionId = "22222222-2222-4222-8222-222222222222",
            deviceId = "test-device",
            sessionId = "session-legacy",
            role = "user",
            content = "create note threadless",
            inputType = "text",
            createdAtIso = "2026-10-17T10:00:00Z",
            updatedAtIso = "2026-10-17T10:00:00Z",
        )
        val envelope = payload(m)
        assertFalse("null threadId must be OMITTED, never emitted as a key", envelope.containsKey("threadId"))
        assertEquals("session-legacy", envelope["sessionId"]!!.jsonPrimitive.content)
        assertEquals("user", envelope["role"]!!.jsonPrimitive.content)
        assertEquals("transcript", envelope["kind"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a threaded turn carries its threadId in the payload`() {
        val m = VaultRecordFactory.forTurn(
            recordId = "11111111-1111-4111-8111-111111111111",
            transactionId = "22222222-2222-4222-8222-222222222222",
            deviceId = "test-device",
            sessionId = "session-1",
            role = "assistant",
            content = "Done.",
            inputType = "voice",
            createdAtIso = "2026-10-17T10:00:00Z",
            updatedAtIso = "2026-10-17T10:00:00Z",
            threadId = "thread-42",
        )
        assertEquals("thread-42", payload(m)["threadId"]!!.jsonPrimitive.content)
    }

    @Test
    fun `threading changes nothing else in the canonical metadata`() {
        val legacy = VaultRecordFactory.forTurn(
            recordId = "11111111-1111-4111-8111-111111111111",
            transactionId = "22222222-2222-4222-8222-222222222222",
            deviceId = "test-device", sessionId = "s", role = "user", content = "c",
            inputType = "text", createdAtIso = "2026-10-17T10:00:00Z",
            updatedAtIso = "2026-10-17T10:00:00Z",
        )
        val threaded = VaultRecordFactory.forTurn(
            recordId = "11111111-1111-4111-8111-111111111111",
            transactionId = "22222222-2222-4222-8222-222222222222",
            deviceId = "test-device", sessionId = "s", role = "user", content = "c",
            inputType = "text", createdAtIso = "2026-10-17T10:00:00Z",
            updatedAtIso = "2026-10-17T10:00:00Z",
            threadId = "t",
        )
        assertEquals(legacy.fields.keys, threaded.fields.keys)
        // Everything except the content-derived hash is identical; the hash
        // tracks its own content in both records.
        val hashIndependent = legacy.fields.keys - "content_hash"
        assertTrue(
            hashIndependent.all { legacy.fields[it] == threaded.fields[it] },
        )
        assertEquals(VaultCrypto.sha256Hex(legacy.content), legacy.fields["content_hash"])
        assertEquals(VaultCrypto.sha256Hex(threaded.content), threaded.fields["content_hash"])
        assertTrue(legacy.content.decodeToString().contains("\"sessionId\":\"s\""))
    }
}