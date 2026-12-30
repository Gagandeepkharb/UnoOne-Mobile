package com.unoone.agent.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.unoone.agent.life.LifeFacts

/**
 * Message cards (off by default): when a person asks you something in a chat, UnoOne shows one
 * card — who, and what they asked. Tapping it opens UnoOne; nothing is sent or answered for
 * you. Bounded so it can never become noise: one card per person per 30 minutes, six an hour
 * at most, never in quiet hours, and on a locked screen it shows no name and no message.
 */
object MessageCardPolicy {
    const val PER_SENDER_MS = 30 * 60 * 1000L
    const val PER_HOUR = 6
    /** Only a message that just arrived raises a card — never old ones read back from the shade. */
    const val FRESH_MS = 10 * 60 * 1000L
    const val TITLE = "Message cards"
    const val CAPTION = "On: when a person asks you something in a chat, UnoOne shows one card with who and what. " +
        "At most one per person per half hour and six an hour; never in quiet hours; nothing is sent for you."

    /** Times of earlier cards: per sender and overall. Pure state, kept in memory by the listener. */
    data class State(val bySender: Map<String, Long> = emptyMap(), val recent: List<Long> = emptyList())

    /** A card is due only for a person's question or request ([LifeFacts.looksLikeAsk]), within the bounds. */
    fun due(signal: LifeFacts.Signal, enabled: Boolean, quietHour: Boolean, state: State, now: Long): Boolean {
        if (!enabled || quietHour || now - signal.at !in 0..FRESH_MS || !LifeFacts.looksLikeAsk(signal)) return false
        val last = state.bySender[key(signal)]
        if (last != null && now - last in 0 until PER_SENDER_MS) return false
        return state.recent.count { now - it in 0 until 60 * 60 * 1000L } < PER_HOUR
    }

    fun after(signal: LifeFacts.Signal, state: State, now: Long): State =
        State(state.bySender.filterValues { now - it in 0 until PER_SENDER_MS } + (key(signal) to now), state.recent.filter { now - it in 0 until 60 * 60 * 1000L } + now)

    /** One person is one key however the notification writes them ("Rahul", "Rahul (2 messages)", "RAHUL  "). */
    fun key(signal: LifeFacts.Signal): String = java.text.Normalizer.normalize(LifeFacts.tidyTitle(signal.title), java.text.Normalizer.Form.NFC).lowercase().replace(Regex("\\s+"), " ")

    fun title(signal: LifeFacts.Signal): String = "${LifeFacts.tidyTitle(signal.title)} may need a reply"
    fun text(signal: LifeFacts.Signal): String = LifeFacts.tidyText(signal.text).take(160)
    const val LOCKED_TITLE = "A message may need a reply"
    const val LOCKED_TEXT = "Unlock to see who and what."
}

object MessageCards {
    private const val PREFS = "unoone_message_cards"
    private const val KEY = "enabled"
    private const val CHANNEL = "unoone_message_cards"
    @Volatile private var state = MessageCardPolicy.State()

    fun isOn(context: Context): Boolean = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    fun set(context: Context, on: Boolean) { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY, on) } }

    /** Called by the listener after a notification was stored. Never throws. */
    fun maybePost(context: Context, packageName: String, title: String, text: String, postedAt: Long, quietHour: Boolean) {
        runCatching {
            val signal = LifeFacts.Signal(packageName, title, text, postedAt)
            val now = System.currentTimeMillis()
            if (!MessageCardPolicy.due(signal, isOn(context), quietHour, state, now)) return
            if (android.os.Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "UnoOne message cards", NotificationManager.IMPORTANCE_HIGH))
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP) ?: return
            val tap = PendingIntent.getActivity(context, 4711, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val card = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(context.applicationInfo.icon)
                .setContentTitle(MessageCardPolicy.title(signal)).setContentText(MessageCardPolicy.text(signal))
                .setStyle(NotificationCompat.BigTextStyle().bigText(MessageCardPolicy.text(signal)))
                .setContentIntent(tap).setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(NotificationCompat.Builder(context, CHANNEL).setSmallIcon(context.applicationInfo.icon)
                    .setContentTitle(MessageCardPolicy.LOCKED_TITLE).setContentText(MessageCardPolicy.LOCKED_TEXT).build())
                .build()
            NotificationManagerCompat.from(context).notify(("card:" + MessageCardPolicy.key(signal)).hashCode(), card)
            state = MessageCardPolicy.after(signal, state, now)
            android.util.Log.i("UnoOneCards", "message card posted")
        }
    }
}
