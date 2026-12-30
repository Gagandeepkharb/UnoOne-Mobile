package com.unoone.agent.smartdeploy

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.util.Logger
import com.unoone.agent.languagepacks.LanguagePackManager
import com.unoone.agent.languagepacks.LanguagePackOperationResult
import com.unoone.agent.privacy.OfflineOnly
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Required voice packs use the same download, consent and activation checks as manual setup. */
object SmartDeployMobile {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val gate = PackSetupGate()
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()
    private val _phase = MutableStateFlow(Phase.IDLE)
    val phase: StateFlow<Phase> = _phase.asStateFlow()

    enum class Phase { IDLE, INSTALLING, DONE, DEFERRED, REVIEW, FAILED }

    private fun publish(phase: Phase, text: String? = null) {
        _status.value = text
        _phase.value = phase
    }

    fun autoInstallRequiredPacks(appContext: Context) {
        if (!AgentRuntimeGate.isEnabled() || _phase.value == Phase.DONE || !gate.begin()) return
        scope.launch {
            try {
                val manager = LanguagePackManager(appContext)
                val required = manager.catalog().packs.filter { it.required }
                if (required.isEmpty()) return@launch publish(Phase.REVIEW, PackSetupPolicy.REVIEW)
                for (pack in required) {
                    val state = manager.state(pack.id)
                    if (state?.verified == true) continue
                    if (state?.installed == true) return@launch publish(Phase.REVIEW, PackSetupPolicy.REVIEW)
                    if (!canTransfer(appContext)) return@launch publish(Phase.DEFERRED, PackSetupPolicy.WAIT)
                    publish(Phase.INSTALLING, "Setting up ${pack.displayName}…")
                    val result = manager.install(pack.id) { _, percent, _ ->
                        _status.value = "Setting up ${pack.displayName} · ${percent.coerceIn(0, 100)}%"
                    }
                    val verified = result is LanguagePackOperationResult.Success &&
                        manager.state(pack.id)?.verified == true
                    when (PackSetupPolicy.outcome(result, verified)) {
                        Phase.DONE -> Unit
                        Phase.REVIEW -> return@launch publish(Phase.REVIEW, PackSetupPolicy.REVIEW)
                        else -> return@launch publish(Phase.FAILED, PackSetupPolicy.FAILED)
                    }
                }
                publish(Phase.DONE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publish(Phase.FAILED, PackSetupPolicy.FAILED)
                Logger.e("SmartDeployMobile: required pack check failed", e)
            } finally {
                gate.finish()
            }
        }
    }

    private fun canTransfer(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return PackSetupPolicy.canStart(
            AgentRuntimeGate.isEnabled(), OfflineOnly.isOn(context),
            cm.isActiveNetworkMetered || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        )
    }
}
