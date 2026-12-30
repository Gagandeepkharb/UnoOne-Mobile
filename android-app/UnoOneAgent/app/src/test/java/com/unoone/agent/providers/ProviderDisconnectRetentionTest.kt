package com.unoone.agent.providers

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.vaultbridge.VaultConnection
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** Actual service prepareBound/disconnect/discard; only encrypted store transport and vault
 * session are fixtures. Serialization/capacity and no-replay are exercised without Keystore/OAuth. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],manifest=Config.NONE,application=Application::class)
class ProviderDisconnectRetentionTest {
    private fun id()=UUID.randomUUID().toString()
    private fun review(bytes: Int): Review {
        val task=id(); val replica=id(); val reply=Reply("gmail-thread","<message@example.test>","<message@example.test>")
        val binding=ReplySourceBinding(id(),"original-thread",task,id(),id(),replica,1,1,1,"a@example.test","INBOX","incoming","a".repeat(64),reply)
        return Review(id(),task,binding.account,binding.folder,replica,System.currentTimeMillis(),
            ProviderMutation.SaveDraft(Draft(listOf("b@example.test"),"subject","x".repeat(bytes),reply)),binding)
    }
    private fun runCapacity(bytes: Int, count: Int) {
        val enabled=AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        val fields=listOf("session","sessionGeneration","bridgeAllowed").associateWith { name ->
            VaultConnection::class.java.getDeclaredField(name).apply { isAccessible=true }
        }
        val old=fields.mapValues { it.value.get(VaultConnection) }
        val sessionType=fields.getValue("session").type
        val vault=id()
        val fake=Mockito.mock(sessionType,Mockito.withSettings().defaultAnswer { invocation ->
            if(invocation.method.name=="getVaultId") vault else Mockito.RETURNS_DEFAULTS.answer(invocation)
        })
        fields.getValue("session").set(VaultConnection,fake)
        fields.getValue("sessionGeneration").set(VaultConnection,VaultConnection.sessionEpoch())
        fields.getValue("bridgeAllowed").set(VaultConnection,true)
        var persisted=providerJson.encodeToString(ProviderLocalState(vaultId=vault))
        fun reconnect() {
            val s=providerJson.decodeFromString<ProviderLocalState>(persisted)
            s.tokens=ProviderTokens("fixture-only", "a@example.test",READ_SCOPES.toSet(),Long.MAX_VALUE)
            persisted=providerJson.encodeToString(s)
        }
        val settings=Mockito.withSettings().defaultAnswer { invocation -> when(invocation.method.name) {
            "load" -> providerJson.decodeFromString<ProviderLocalState>(persisted)
            "save" -> {
                val s=invocation.arguments[0] as ProviderLocalState
                val serialized=providerJson.encodeToString(s)
                require(s.entries.size<=128 && s.discarded.size<=2048 && serialized.toByteArray().size<=1048576)
                persisted=serialized; null
            }
            else -> Mockito.RETURNS_DEFAULTS.answer(invocation)
        } }
        try {
            Mockito.mockConstruction(ProviderStore::class.java,settings).use {
                val service=ProviderService(ApplicationProvider.getApplicationContext<Context>())
                reconnect()
                val ticket=service.captureRequest()
                val first=review(bytes)
                service.prepareBound(ticket,first) {}
                repeat(count-1) { service.prepareBound(ticket,review(bytes)) {} }
                assertTrue(runCatching { service.prepareBound(ticket,review(bytes)) {} }.isFailure)
                // Retained attempted/unknown/verified controls; use an independent serialized state
                // so the capacity case really reached its bound first.
                val controls=listOf(CommitStatus.REJECTED,CommitStatus.VERIFIED,CommitStatus.NEEDS_RECONCILIATION).map { status ->
                    val r=review(1)
                    PreparedEntry(r,r.digest(),status,ProviderReceipt(r.operation_id,r.task_id,r.account,"known",r.container,status,1,"retain"))
                }
                // Local disconnect completes before optional SDK revocation. No remote OAuth exists
                // in this fixture; failure to initialize Google must not undo local invalidation.
                runCatching { service.disconnect {} }
                assertTrue(runCatching { ticket.checkActive() }.isFailure)
                assertTrue(service.view().prepared.all { it.status==CommitStatus.REJECTED && it.rejectedWithoutDispatch })
                assertNull(providerJson.decodeFromString<ProviderLocalState>(persisted).tokens)
                reconnect()
                assertEquals(count,service.discardUnattempted())
                val compacted=providerJson.decodeFromString<ProviderLocalState>(persisted)
                assertTrue(compacted.entries.isEmpty()); assertEquals(count,compacted.discarded.size)
                assertFalse(persisted.contains("source_binding")); assertFalse(persisted.contains("draft"))
                compacted.entries.addAll(controls)
                // Unknown legacy REJECTED without a receipt is not proof of no dispatch.
                compacted.entries+=PreparedEntry(review(1),"unknown",CommitStatus.REJECTED)
                persisted=providerJson.encodeToString(compacted)
                assertEquals(0,service.discardUnattempted())
                val fresh=service.captureRequest()
                assertTrue(runCatching { service.prepareBound(fresh,first) {} }.isFailure)
                service.prepareBound(fresh,review(bytes)) {}
                assertEquals(5,service.view().prepared.size)
                assertTrue(service.view().prepared.containsAll(controls))
                // A second actual disconnect sees attempted/unknown controls alongside one
                // new unattempted review. Only that new review may be compacted.
                runCatching { service.disconnect {} }
                assertTrue(runCatching { fresh.checkActive() }.isFailure)
                assertEquals(1,service.discardUnattempted())
                assertEquals(4,service.view().prepared.size)
                assertTrue(service.view().prepared.containsAll(controls))
                assertTrue(service.view().prepared.any { it.digest=="unknown" && !it.rejectedWithoutDispatch })
                service.stop()
            }
        } finally { fields.forEach { (name,field) -> field.set(VaultConnection,old[name]) }; AgentRuntimeGate.setEnabled(enabled) }
    }
    @Test fun entryCapacityDisconnectReconnectDiscardAndFreshPrepare()=runCapacity(1,128)
    @Test fun byteCapacityDisconnectReconnectDiscardAndFreshPrepare() {
        // A serialized source-bound 16 KiB review reaches byte capacity before entry capacity.
        // Calculate the exact fit from the same serializer, rather than assuming overhead.
        val sample=review(16000)
        val base=ProviderLocalState(vaultId=id(),tokens=ProviderTokens("fixture-only","a@example.test",READ_SCOPES.toSet(),Long.MAX_VALUE))
        var count=0
        while(true) {
            base.entries+=PreparedEntry(sample,sample.digest())
            if(providerJson.encodeToString(base).toByteArray().size>1048576) break
            count++
        }
        assertTrue(count<128)
        runCapacity(16000,count)
    }
}
