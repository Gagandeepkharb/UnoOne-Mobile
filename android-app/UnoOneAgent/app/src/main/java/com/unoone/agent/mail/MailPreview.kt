package com.unoone.agent.mail

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Never a command, a thread, a notification or a model input. Only current Home may receive it. */
internal object MailPreview {
    private val value=MutableStateFlow("")
    val text=value.asStateFlow()
    private var owner:Any?=null
    @Synchronized fun attach(token:Any) { owner=token;value.value="" }
    @Synchronized fun detach(token:Any) { if (owner===token) { owner=null; value.value="" } }
    @Synchronized fun dismiss() { value.value="" }
    @Synchronized fun publish(message:String):Boolean {
        if(owner==null) return false
        value.value=message
        return true
    }
}
