package com.unoone.agent.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

/** Navigation-entry scoped: survives configuration changes without ever serializing mail. */
internal class DraftOwner : ViewModel() {
    var current by mutableStateOf<MailDraft?>(null)
        private set
    var source by mutableStateOf<String?>(null)
        private set
    fun open(initial: MailDraft = MailDraft(), from: String? = null) {
        if (current != null) return
        source = from
        current = initial
    }
    fun edit(value: MailDraft) { if (current != null) current = value }
    fun discard() { current = null; source = null }
    override fun onCleared() = discard()
}
