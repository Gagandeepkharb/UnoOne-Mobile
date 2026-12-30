package com.unoone.agent.languagepacks

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Ownership spans engine change, persistent selection, rollback and finally cleanup. */
class LanguageOperationGate {
    private val mutex = Mutex()
    suspend fun <T> run(onBegin: () -> Unit = {}, onFinish: () -> Unit = {}, action: suspend () -> T): T =
        mutex.withLock {
            try { onBegin(); action() } finally { onFinish() }
        }
}
