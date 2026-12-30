package com.unoone.agent.calendar

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.unoone.agent.di.DatabaseProvider
import com.unoone.agent.vaultbridge.VaultConnection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** NO real-provider mutation in CI/default instrumentation. This test inspects the receipt of a
 * probe the user already ran through the full native review UI, and never generates approval.
 * To run: user completes the UI support check, then explicitly supplies inspectCalendarProbe=true,
 * probeWorkflow and probeThread instrumentation arguments. No event/account auto-selection. */
@RunWith(AndroidJUnit4::class)
class CalendarProbeOptInDeviceTest {
    @Test fun inspectOnlyUserApprovedNativeUiProbeReceipt()=runBlocking {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue("Explicit user opt-in required; real phone pending",args.getString("inspectCalendarProbe")=="true")
        val workflow=checkNotNull(args.getString("probeWorkflow"))
        val thread=checkNotNull(args.getString("probeThread"))
        val context=ApplicationProvider.getApplicationContext<Context>()
        check(VaultConnection.isBridgeAllowed()) { "Unlock original encrypted vault; test never opens a plaintext substitute" }
        val epoch=VaultConnection.sessionEpoch(); val vault=VaultConnection.localVaultId()
        val guard={ check(VaultConnection.isBridgeAllowed() && VaultConnection.sessionEpoch()==epoch && VaultConnection.localVaultId()==vault) }
        val db=DatabaseProvider.getDatabase(context)
        val row=checkNotNull(db.calendarOperationDao().forWorkflow(workflow,thread))
        assertEquals("PROBE_QUALIFIED",row.state)
        assertEquals(CalendarProbePolicy.PURPOSE,org.json.JSONObject(row.expectedJson).getString("purpose"))
        val provider=NativeCalendarProvider(context)
        val result=NativeCalendarService(provider,RoomCalendarJournal(db)).reconcile(workflow,thread,guard)
        assertTrue(result is NativeCalendarResult.ProbeInspection)
        result as NativeCalendarResult.ProbeInspection
        assertTrue(result.exactOriginal); assertTrue(result.qualifiedReceipt)
        assertTrue(RoomCalendarProbeJournal(db).trustedReceipt(provider.identity()))
    }
}
