package com.unoone.agent.ui.screens
import android.content.Intent
import com.unoone.agent.mail.MailItem
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE,application=android.app.Application::class)
class TabAndReplyTest {
    @Test fun isolatedChromeTab() {
        val i=checkNotNull(PublicTab.request("café + #1 & 2"));assertEquals(Intent.ACTION_VIEW,i.action)
        assertEquals("com.android.chrome",i.`package`); assertTrue(i.hasExtra(PublicTab.SESSION));assertEquals("www.google.com",i.data!!.host)
        assertEquals("café + #1 & 2",i.data!!.getQueryParameter("q"));assertNull(PublicTab.request(""))
    }
    @Test fun replyNeverTakesDisplayNameAsAddressOrAutoFillsBody() {
        val item=MailItem(4,"other@example.org","valid@example.org","Meeting",0,true)
        val draft=checkNotNull(replySuggestion(item));assertEquals("valid@example.org",draft.to)
        assertEquals("Re: Meeting",draft.subject);assertEquals("",draft.body);assertNotNull(draft.error())
        assertNull(replySuggestion(item.copy(fromAddress="a@example.org,b@example.org")))
        assertNull(replySuggestion(item.copy(fromAddress="")))
    }
}
