package com.unoone.agent.providers

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.activity.result.IntentSenderRequest
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE,application=android.app.Application::class)
class OAuthResolutionCorrelationTest {
    private class Registry: ActivityResultRegistry() {
        val launches=mutableListOf<Int>()
        override fun <I,O> onLaunch(requestCode: Int, contract: ActivityResultContract<I,O>, input: I, options: ActivityOptionsCompat?) { launches+=requestCode }
    }
    @Test fun latePendingIntentAIsNeverDecodedOrAcceptedAsFreshB() {
        val registry=Registry(); var current="A"; var profile=0; var decode=0; var failures=0
        val a=registerOAuthResolution(registry,"A",{ check(current=="A") },{ decode++; "WRITE" },{ profile++ },{ failures++ })
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val request=IntentSenderRequest.Builder(PendingIntent.getActivity(context,1,Intent("test"),PendingIntent.FLAG_IMMUTABLE).intentSender).build()
        a.launch(request); val oldCode=registry.launches.single()
        current="STOPPED"; a.unregister(); current="B"
        val b=registerOAuthResolution(registry,"B",{ check(current=="B") },{ decode++; "READ" },{ profile++ },{ failures++ })
        b.launch(request); val newCode=registry.launches.last()
        assertNotEquals(oldCode,newCode)
        registry.dispatchResult(oldCode,Activity.RESULT_OK,Intent())
        assertEquals(0,decode); assertEquals(0,profile); assertEquals("B",current)
        registry.dispatchResult(newCode,Activity.RESULT_OK,Intent())
        assertEquals(1,decode); assertEquals(1,profile)
        b.unregister()
    }
    @Test fun deferredSdkACannotLaunchOrBorrowBAndResultIsOneUse() {
        var current="A"; var launched=0; var accepted=0
        val a=OAuthCallbackRoute<String>({check(current=="A")}) { accepted++ }
        current="B"
        val b=OAuthCallbackRoute<String>({check(current=="B")}) { accepted++ }
        assertTrue(runCatching { a.resolution { launched++ } }.isFailure)
        assertTrue(runCatching { a.result("WRITE") }.isFailure)
        assertEquals(0,launched); assertEquals(0,accepted)
        b.result("READ"); assertEquals(1,accepted)
        assertTrue(runCatching { b.result("duplicate") }.isFailure)
        current="DISPOSED"
        assertTrue(runCatching { b.resolution { launched++ } }.isFailure)
        assertEquals(0,launched)
    }
}
