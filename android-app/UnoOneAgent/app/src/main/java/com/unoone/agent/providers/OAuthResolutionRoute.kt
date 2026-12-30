package com.unoone.agent.providers

import android.app.Activity
import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts

/** A distinct registry key AND callback closure for each original attempt. No mutable
 * current-attempt lookup can associate a previous PendingIntent result with a successor. */
internal fun <T> registerOAuthResolution(registry: ActivityResultRegistry, nonce: String,
    checkOriginal: ()->Unit, decode: (Intent?)->T, accept: (T)->Unit, failure: ()->Unit): ActivityResultLauncher<IntentSenderRequest> =
    registry.register("unoone-google-$nonce",ActivityResultContracts.StartIntentSenderForResult()) { result ->
        try {
            checkOriginal()
            check(result.resultCode==Activity.RESULT_OK)
            val value=decode(result.data)
            checkOriginal(); accept(value)
        } catch(_:Exception) { failure() }
    }

/** Shared by both SDK direct-return and resolution-return paths; checked BEFORE launch/accept. */
internal class OAuthCallbackRoute<T>(private val checkOriginal: ()->Unit, private val accept: (T)->Unit) {
    private val delivered=java.util.concurrent.atomic.AtomicBoolean(false)
    fun resolution(launch: ()->Unit) { checkOriginal(); check(!delivered.get()); launch() }
    fun result(value: T) { checkOriginal(); check(delivered.compareAndSet(false,true)); accept(value) }
}
