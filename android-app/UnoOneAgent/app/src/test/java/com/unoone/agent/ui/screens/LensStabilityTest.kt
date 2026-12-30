package com.unoone.agent.ui.screens

import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.core.net.toUri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE,application=android.app.Application::class)
class LensStabilityTest {
    @Test fun activityRecreationKeepsEditableTextAndReplyOriginButNotApproval() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val first=ViewModelProvider(activity.get())[DraftOwner::class.java]
        val item=MailDraft("to@example.org","Re: Hello","Typed body", MailAttachment("content://fixture/item".toUri(),"note.txt","text/plain"))
        first.open(MailDraft(),"work@example.org");first.edit(item)
        activity.recreate()
        val next=ViewModelProvider(activity.get())[DraftOwner::class.java]
        assertSame(first,next);assertEquals(item,next.current);assertEquals("work@example.org",next.source)
        next.open(MailDraft());assertEquals(item,next.current)
        assertFalse(MailReview(item,12,emptyList()).valid(item,13,true,true))
        activity.pause().stop().destroy();assertNull(next.current);assertNull(next.source)
    }
    @Test fun discardIsFinalAndDoesNotReopenOnLateCallback() {
        val owner=DraftOwner();owner.open();owner.discard();owner.edit(MailDraft(body="late callback"))
        assertNull(owner.current); assertNull(DraftOwner().current)
    }
}
