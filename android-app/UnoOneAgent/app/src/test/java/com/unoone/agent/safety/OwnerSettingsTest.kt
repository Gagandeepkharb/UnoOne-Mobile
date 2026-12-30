package com.unoone.agent.safety
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.model.RiskLevel
import com.unoone.agent.voice.SystemSttFallbackPolicy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE,application=android.app.Application::class)
class OwnerSettingsTest {
    @Test fun savedChoiceRevokedOnEdit() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        val p = c.getSharedPreferences("unoone_owner_autonomy",0)
        p.edit().clear().putBoolean("self_updates_enabled",true).commit()
        assertEquals("",OwnerAutonomy.selfNumber(c)); assertFalse(OwnerAutonomy.selfUpdatesEnabled(c))
        OwnerAutonomy.setSelfNumber(c,"+1 202 555 0123"); assertFalse(OwnerAutonomy.selfUpdatesEnabled(c))
        OwnerAutonomy.setSelfUpdatesEnabled(c,true); assertTrue(OwnerAutonomy.selfSendArmed(c,"12025550123"))
        for (bad in listOf("call 12025550123", "12025550123;", "12025550123 ext")) {
            assertFalse(OwnerAutonomy.selfSendArmed(c,bad))
            assertFalse(SelfSendLane.allowed(c,bad))
        }
        assertTrue(OwnerAutonomy.selfSendArmed(c,"+1 (202) 555-0123"))
        OwnerAutonomy.setSelfNumber(c,"12025550124"); assertFalse(OwnerAutonomy.selfUpdatesEnabled(c))
        OwnerAutonomy.setSelfNumber(c,""); assertFalse(OwnerAutonomy.selfUpdatesEnabled(c))
        OwnerAutonomy.setEnabled(c,true)
        for (tier in RiskLevel.entries) assertEquals(tier == RiskLevel.CONFIRM,OwnerAutonomy.trims(c,tier))
        OwnerAutonomy.setEnabled(c,false); assertFalse(OwnerAutonomy.trims(c,RiskLevel.CONFIRM))
    }
    @Test fun fallbackSettingRoundTrips() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        for (v in listOf(false,true,false)) {
            SystemSttFallbackPolicy.setEnabled(c,v); assertEquals(v,SystemSttFallbackPolicy.enabled(c))
        }
    }
    @Test fun readerIsOnByDefaultButCanNeverOverrideOfflineMode() {
        // 2026-12-19 owner directive: background answers via the bounded reader are the default
        // ("use the web on the backend and give us real info") — while the Offline only switch
        // still blocks every online tool regardless of the reader choice.
        val c = ApplicationProvider.getApplicationContext<Context>()
        val policy = com.unoone.agent.privacy.OfflineOnly
        c.getSharedPreferences("unoone_network",0).edit().clear().commit()
        assertTrue(policy.readerEnabled(c)); policy.setReader(c,false); assertFalse(policy.readerEnabled(c))
        policy.setReader(c,true); assertTrue(policy.readerEnabled(c))
        policy.set(c,true); assertTrue(policy.isOn(c)); assertTrue(policy.ONLINE_TOOLS.containsAll(listOf("web_search","open_url","web_research")))
    }
    @Test fun chromeReceivesOnlyOneEncodedQueryAndReceiptIsLimited() {
        val search = com.unoone.agent.phonecontrol.ChromeLookup
        assertEquals("com.android.chrome",search.PACKAGE)
        val query = "भारत & prices #2 + 50%"
        val url = requireNotNull(search.url(query)); assertEquals(url,search.fromSearchLink(url))
        assertEquals(query,java.net.URLDecoder.decode(url.removePrefix(search.PREFIX),"UTF-8"))
        assertNull(search.fromSearchLink("https://example.org/?q=hello")); assertNull(search.fromSearchLink(url+"&x=2"))
        assertNull(search.url("  ")); assertNull(search.url("line\nline")); assertTrue(search.RECEIPT.contains("not read or verified"))
    }
}
