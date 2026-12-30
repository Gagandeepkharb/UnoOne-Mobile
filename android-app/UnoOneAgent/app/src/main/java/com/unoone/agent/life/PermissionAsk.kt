package com.unoone.agent.life

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Asks for one Android permission at the moment a spoken or typed request needs it, from
 * wherever UnoOne is (2026-11-29). Before this the calendar permission could only be granted
 * from a button deep inside the Organizer, so "what's on my calendar" never worked by voice.
 * The system's own dialog is shown; UnoOne waits for the answer and then finishes the request.
 * Every way this can go is reported as what it was — never "refused" when nothing was shown.
 */
object PermissionAsk {
    enum class Outcome {
        GRANTED,
        /** The owner saw the question and said no. */
        REFUSED,
        /** Android no longer shows the question for this permission; the app's settings page was opened instead. */
        SWITCHED_OFF,
        /** The question could not be put on screen from here (phone locked, or UnoOne may not open screens from the background). */
        NOT_SHOWN
    }

    private val waiting = ConcurrentHashMap<String, CompletableDeferred<Outcome>>()

    fun has(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * Whether Android will let UnoOne put a screen up right now: it is the app in front, or the
     * owner has allowed it to draw over other apps. Otherwise a start is dropped without any error,
     * so nothing that depends on it may be reported as done.
     */
    fun canOpenScreens(context: Context): Boolean {
        val state = ActivityManager.RunningAppProcessInfo()
        // If the state cannot be read, assume UnoOne is not in front (the field starts at 0, which would read as "in front").
        if (runCatching { ActivityManager.getMyMemoryState(state) }.isFailure) state.importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_GONE
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        if (keyguard?.isKeyguardLocked == true) return false
        return state.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND || runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)
    }

    suspend fun request(context: Context, permission: String, timeoutMs: Long = 45_000L): Outcome {
        if (has(context, permission)) return Outcome.GRANTED
        // A standing order running by itself never puts a question on the screen.
        if (com.unoone.agent.background.AgentTaskRuntime.isUnattended()) return Outcome.NOT_SHOWN
        if (!canOpenScreens(context)) return Outcome.NOT_SHOWN
        // One fresh answer per request: an abandoned earlier wait can never answer this one.
        val answer = CompletableDeferred<Outcome>()
        waiting[permission] = answer
        try {
            val started = runCatching {
                context.startActivity(Intent(context, PermissionAskActivity::class.java)
                    .putExtra(EXTRA, permission).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            }.isSuccess
            if (!started) return Outcome.NOT_SHOWN
            // No answer in time means the question never reached the owner (or was left open): that is "not shown", not "refused".
            return withTimeoutOrNull(timeoutMs) { answer.await() } ?: if (has(context, permission)) Outcome.GRANTED else Outcome.NOT_SHOWN
        } finally {
            waiting.remove(permission, answer)
        }
    }

    internal fun answered(permission: String, outcome: Outcome) { waiting[permission]?.complete(outcome) }
    internal const val EXTRA = "permission"
}

/** See-through screen whose only job is to show the system permission dialog and report the answer. */
class PermissionAskActivity : Activity() {
    private var permission: String = ""
    private var askedAt = 0L
    private var reported = false
    private fun report(outcome: PermissionAsk.Outcome) { if (!reported) { reported = true; PermissionAsk.answered(permission, outcome) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permission = intent?.getStringExtra(PermissionAsk.EXTRA).orEmpty()
        askedAt = savedInstanceState?.getLong("askedAt") ?: 0L
        if (permission.isEmpty()) { finish(); return }
        if (PermissionAsk.has(this, permission)) { report(PermissionAsk.Outcome.GRANTED); finish(); return }
        if (savedInstanceState == null) { askedAt = SystemClock.elapsedRealtime(); requestPermissions(arrayOf(permission), 41) }
    }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); outState.putLong("askedAt", askedAt) }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when {
            PermissionAsk.has(this, permission) -> report(PermissionAsk.Outcome.GRANTED)
            // An interrupted dialog comes back empty: nobody answered.
            grantResults.isEmpty() -> report(PermissionAsk.Outcome.NOT_SHOWN)
            // Denied at once, with no question allowed any more: Android has stopped asking. Take the owner to the switch.
            SystemClock.elapsedRealtime() - askedAt < 600 && !shouldShowRequestPermissionRationale(permission) -> {
                val opened = runCatching {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
                report(if (opened) PermissionAsk.Outcome.SWITCHED_OFF else PermissionAsk.Outcome.REFUSED)
            }
            else -> report(PermissionAsk.Outcome.REFUSED)
        }
        finish()
    }
    override fun onDestroy() {
        // Closed without an answer (not a rotation): report what the system now says.
        if (isFinishing && permission.isNotEmpty())
            report(if (PermissionAsk.has(this, permission)) PermissionAsk.Outcome.GRANTED else PermissionAsk.Outcome.NOT_SHOWN)
        super.onDestroy()
    }
}
