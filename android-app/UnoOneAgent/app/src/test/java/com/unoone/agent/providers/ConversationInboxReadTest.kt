package com.unoone.agent.providers

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URL
import java.security.cert.Certificate
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

/** Actual ProviderService -> GoogleHttpAdapter paths with a deterministic test-only transport.
 * No fake inbox in production, no live account, and no assertion of real provider qualification. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ConversationInboxReadTest {
    private val account = "owner@example.test"
    private class Fixture {
        val opened = mutableListOf<String>()
        val reserved = mutableListOf<String>()
        var adapters = 0
        var stopOnMessage = false
        var failMessage: String? = null
        var missingScope = false
        fun response(url: String): JsonObject {
            val id = URL(url).path.substringAfterLast('/')
            if(id == "messages") return buildJsonObject {
                put("messages", buildJsonArray { (1..5).forEach { n -> add(buildJsonObject { put("id", "m$n") }) } })
                put("nextPageToken", "must-not-follow")
            }
            return buildJsonObject {
                put("id", id); put("threadId", "thread-$id"); put("labelIds", buildJsonArray { add("INBOX") })
                put("payload", buildJsonObject {
                    put("mimeType", "text/plain")
                    put("headers", buildJsonArray {
                        listOf("From" to "sender@example.test", "Subject" to "Subject $id", "Message-ID" to "<$id@example.test>").forEach { (name,value) ->
                            add(buildJsonObject { put("name",name); put("value",value) })
                        }
                    })
                    put("body", buildJsonObject { put("data", Base64.getUrlEncoder().encodeToString("Message body $id".toByteArray())) })
                })
            }
        }
        fun open(url: String): HttpsURLConnection {
            opened += url
            return object : HttpsURLConnection(URL(url)) {
                override fun getResponseCode(): Int {
                    if(stopOnMessage && URL(url).path.endsWith("/m1")) GlobalTaskCancellation.cancelAll()
                    return if(failMessage != null && URL(url).path.endsWith("/$failMessage")) 404 else 200
                }
                override fun getInputStream() = response(url).toString().byteInputStream()
                override fun getContentLengthLong() = -1L
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun connect() { error("No live network") }
                override fun getCipherSuite() = "TEST"
                override fun getLocalCertificates(): Array<Certificate>? = null
                override fun getServerCertificates(): Array<Certificate> = emptyArray()
            }
        }
        fun service() = ProviderService(ApplicationProvider.getApplicationContext<Context>()) { authority ->
            adapters++
            GoogleHttpAdapter("test-token", "owner@example.test", if(missingScope) emptySet() else READ_SCOPES.toSet(),
                authority=authority, sessionEpoch={1L}, openConnection=::open,
                egressAuthorization={ url,_,_ -> reserved += url })
        }
    }
    private fun enabled(block: () -> Unit) {
        val before=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        try { block() } finally { AgentRuntimeGate.setEnabled(before) }
    }
    @Test fun actualListAndFiveReadsOfferNativeRowsWithoutTypedIds() = enabled {
        val fixture=Fixture(); val service=fixture.service()
        try {
            val inbox=service.readInbox(service.captureRequest(),account)
            assertEquals(5,inbox.rows.size); assertTrue(inbox.more)
            assertEquals(6,fixture.opened.size); assertEquals(fixture.opened,fixture.reserved)
            assertTrue(fixture.opened.first().contains("maxResults=5"))
            assertTrue(fixture.opened.none { it.contains("pageToken=") || it.contains("/threads/") || it.contains("/attachments/") })
            // The same native row-selection function used by the UI/controller; no input UUID.
            val selected=ProviderMailContent.selectedInboxRow(inbox,inbox.rows[2].id,account)
            assertEquals("Subject m3",selected.subject); assertEquals("Message body m3",selected.body)
            assertThrows(Exception::class.java) { ProviderMailContent.selectedInboxRow(inbox,"not-listed",account) }
            assertThrows(Exception::class.java) { ProviderMailContent.selectedInboxRow(inbox,"m3","other@example.test") }
        } finally { service.stop() }
    }
    @Test fun partialReadIsLabelledAndUnreadableRowCannotBeSelected() = enabled {
        val fixture=Fixture().apply { failMessage="m2" }; val service=fixture.service()
        try {
            val inbox=service.readInbox(service.captureRequest(),account)
            val row=inbox.rows.single { it.id=="m2" }
            assertNull(row.source); assertTrue(row.warning.isNotBlank())
            assertThrows(Exception::class.java) { ProviderMailContent.selectedInboxRow(inbox,row.id,account) }
            assertEquals(4,inbox.rows.count { it.source!=null })
        } finally { service.stop() }
    }
    @Test fun everyReadRetainsScopeAndEgressChecks() = enabled {
        val fixture=Fixture().apply { missingScope=true }; val service=fixture.service()
        try {
            assertThrows(Exception::class.java) { service.readInbox(service.captureRequest(),account) }
            assertTrue(fixture.opened.isEmpty()); assertTrue(fixture.reserved.isEmpty())
        } finally { service.stop() }
    }
    @Test fun nativeExpectedAccountRefusesMislabellingBeforeTransport() = enabled {
        val fixture=Fixture(); val service=fixture.service()
        try {
            assertThrows(IllegalArgumentException::class.java) { service.readInbox(service.captureRequest(),"different@example.test") }
            assertTrue(fixture.opened.isEmpty()); assertTrue(fixture.reserved.isEmpty())
        } finally { service.stop() }
    }
    @Test fun stopInBatchCannotMintAuthorityForNextMessage() = enabled {
        val fixture=Fixture().apply { stopOnMessage=true }; val service=fixture.service()
        try {
            assertThrows(IllegalStateException::class.java) { service.readInbox(service.captureRequest(),account) }
            assertEquals(2,fixture.opened.size) // one list + first message, never message 2
            assertEquals(2,fixture.adapters)
        } finally { service.stop() }
    }
    @Test fun originalRootCapturedBeforeQueuedBatchRejectsGlobalStop() = runTest {
        val before=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        val fixture=Fixture(); val service=fixture.service()
        try {
            val root=service.captureRequest()
            val queue=CompletableDeferred<Unit>()
            val work=async { queue.await(); runCatching { service.readInbox(root,account) } }
            runCurrent(); GlobalTaskCancellation.cancelAll(); queue.complete(Unit); runCurrent()
            assertTrue(work.await().isFailure); assertEquals(0,fixture.adapters); assertTrue(fixture.opened.isEmpty())
        } finally { service.stop(); AgentRuntimeGate.setEnabled(before) }
    }
    @Test fun childCompletionDoesNotRenewOrConsumeRootAndStopRevokesDescendants() = enabled {
        val root=ProviderDispatchAuthority()
        val first=root.child(); first.close(); root.checkActive()
        val second=root.child(); root.close()
        assertThrows(IllegalStateException::class.java) { second.checkActive() }
        assertThrows(IllegalStateException::class.java) { root.child() }
        second.close()
    }
}
