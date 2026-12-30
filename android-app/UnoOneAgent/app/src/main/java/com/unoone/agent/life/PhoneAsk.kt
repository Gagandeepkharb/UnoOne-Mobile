package com.unoone.agent.life

import java.time.LocalTime
import java.util.Locale

/**
 * Small things people ask a phone to do by voice all day (2026-11-29): the torch, an alarm, a
 * timer. Each is one fixed sentence shape handed to the phone's own clock or camera light —
 * no model, nothing online, nothing destructive. Pure and JVM-tested.
 */
object PhoneAsk {
    sealed class Ask {
        data class Torch(val on: Boolean) : Ask()
        /** [assumed] = no am/pm was said, so the next time that hour comes round was chosen and must be said back. */
        data class Alarm(val hour: Int, val minute: Int, val assumed: Boolean, val label: String?) : Ask()
        data class Timer(val seconds: Int) : Ask()
        /** PLAY, PAUSE, NEXT or PREVIOUS: the same keys a headset sends to whatever is playing. */
        data class Media(val key: String) : Ask()
        /** UP, DOWN, MUTE or UNMUTE for the media volume. */
        data class Volume(val change: String) : Ask()
        /** The dialler is opened with the number filled in; the owner presses call. */
        data class Call(val who: String) : Ask()
    }

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private const val LIGHT = "(?:flash\\s*light|torch|flash)"
    private val torchOn = rx("^(?:turn|switch|put)\\s+(?:on\\s+(?:the\\s+|my\\s+)?$LIGHT|(?:the\\s+|my\\s+)?$LIGHT\\s+on)$|^(?:the\\s+)?$LIGHT\\s+on$|^$LIGHT\\s+(?:on\\s+karo|jalao|chalu\\s+karo)$")
    private val torchOff = rx("^(?:turn|switch|put)\\s+(?:off\\s+(?:the\\s+|my\\s+)?$LIGHT|(?:the\\s+|my\\s+)?$LIGHT\\s+off)$|^(?:the\\s+)?$LIGHT\\s+off$|^$LIGHT\\s+(?:off\\s+karo|band\\s+karo|bujhao)$")
    private val alarm = rx("^(?:set|put|create|make|add)\\s+(?:an?\\s+|the\\s+|my\\s+)?alarm\\s+(?:for|at)\\s+(\\d{1,2})(?:[:.](\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?(?:\\s+(?:called|named)\\s+(.{1,40}))?$|" +
        "^wake\\s+me\\s+(?:up\\s+)?at\\s+(\\d{1,2})(?:[:.](\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?$")
    private val timer = rx("^(?:set|start|put|create|make)\\s+(?:an?\\s+|the\\s+)?timer\\s+(?:for|of)\\s+(.+)$|^(?:set|start)\\s+an?\\s+(.+?)\\s+timer$|^timer\\s+(?:for\\s+)?(.+)$")
    private val play = rx("^(?:play|resume|start|continue)(?:\\s+(?:the|my|some))?\\s+(?:music|song|songs|audio|playback|gaana|gaane)$|^(?:music|gaana)\\s+(?:chalao|bajao|chalu\\s+karo)$")
    private val pause = rx("^(?:pause|stop)(?:\\s+(?:the|my))?\\s+(?:music|song|audio|playback|video|gaana)$|^pause$|^(?:music|gaana)\\s+(?:band\\s+karo|roko)$")
    private val next = rx("^(?:next|skip)(?:\\s+(?:the|this))?\\s+(?:song|track|one)$|^(?:play\\s+)?(?:the\\s+)?next\\s+(?:song|track)$|^agla\\s+gaana$")
    private val previous = rx("^(?:previous|last)\\s+(?:song|track)$|^(?:play\\s+)?(?:the\\s+)?previous\\s+(?:song|track)$|^go\\s+back\\s+a\\s+(?:song|track)$|^pichla\\s+gaana$")
    private val louder = rx("^(?:turn|make)\\s+(?:it|the\\s+volume|volume)\\s+(?:up|louder)$|^(?:turn\\s+up|increase|raise)\\s+(?:the\\s+)?volume$|^volume\\s+up$|^louder$|^(?:awaaz|volume)\\s+badhao$")
    private val quieter = rx("^(?:turn|make)\\s+(?:it|the\\s+volume|volume)\\s+(?:down|quieter|lower)$|^(?:turn\\s+down|decrease|lower|reduce)\\s+(?:the\\s+)?volume$|^volume\\s+down$|^quieter$|^(?:awaaz|volume)\\s+(?:kam|dheere)\\s+karo$")
    private val mute = rx("^mute(?:\\s+(?:the\\s+)?(?:volume|sound|music|media))?$")
    private val unmute = rx("^unmute(?:\\s+(?:the\\s+)?(?:volume|sound|music|media))?$")
    private val call = rx("^(?:call|dial)\\s+(?:up\\s+)?(?:my\\s+)?([\\p{L}][\\p{L}\\p{M} .'-]{0,40}|\\+?[\\d ()-]{8,18})$|^([\\p{L}][\\p{L}\\p{M} .'-]{0,40}?)\\s+ko\\s+(?:call|phone)\\s+(?:karo|lagao|kar\\s+do)$")
    /** Words after "call" that are not a person: these sentences belong elsewhere. */
    private val notAPerson = rx("^(?:it|this|that|me|back|off|of|a|an|the|police|ambulance|emergency|911|100|112|108|someone|somebody|anyone|them|him|her|us|for|to|in|on|at|when|if|later|again|now|log|logs|history|center|centre|waiting|forwarding|tone|pad|number|up|" +
        "recording|recordings|settings|quality|drop|drops|volume|barring|option|options|by|stack|everyone|everybody|nobody|not|issue|problem)\\b|" +
        // "call Rahul on WhatsApp", "call mom and dad", "call Rahul back": more than a name, so not a plain call.
        "\\b(?:on|and|or|but|not|is|back|whatsapp|video|speaker|a\\s+friend)\\b|" +
        "\\b(?:later|tomorrow|tonight|today|now|again|after|before|when|if|at\\s+\\d|in\\s+\\d|duty|price|cost|rates?|charges?)\\b")
    private val part = rx("(\\d{1,3})\\s*(hours?|hrs?|h|minutes?|mins?|m|seconds?|secs?|s)\\b|\\b(half\\s+an\\s+hour|an\\s+hour|a\\s+minute)\\b")

    fun parse(input: String, now: LocalTime = LocalTime.now()): Ask? {
        val text = input.trim().replace(Regex("\\s+"), " ").trimEnd('.', '!', '?', ' ')
        if (text.isEmpty() || text.length > 80) return null
        if (torchOn.matches(text)) return Ask.Torch(true)
        if (torchOff.matches(text)) return Ask.Torch(false)
        alarm.matchEntire(text)?.let { m ->
            val g = m.groupValues
            val wake = g[1].isEmpty()
            var hour = (if (wake) g[5] else g[1]).toIntOrNull() ?: return null
            val minute = (if (wake) g[6] else g[2]).toIntOrNull() ?: 0
            val half = (if (wake) g[7] else g[3]).lowercase(Locale.ROOT).replace(".", "")
            if (minute > 59 || hour > 23 || (half.isNotEmpty() && hour !in 1..12)) return null
            var assumed = false
            when {
                half == "am" -> if (hour == 12) hour = 0
                half == "pm" -> if (hour != 12) hour += 12
                // "Wake me up at 6" means the morning.
                wake && hour in 3..11 -> assumed = true
                hour in 1..12 -> {
                    // No am/pm: whichever of the two comes next on the clock.
                    assumed = true
                    val morning = LocalTime.of(hour % 12, minute); val evening = LocalTime.of(hour % 12 + 12, minute)
                    hour = when { now.isBefore(morning) -> morning.hour; now.isBefore(evening) -> evening.hour; else -> morning.hour }
                }
            }
            return Ask.Alarm(hour, minute, assumed, if (wake) null else g[4].trim().ifEmpty { null })
        }
        if (play.matches(text)) return Ask.Media("PLAY")
        if (pause.matches(text)) return Ask.Media("PAUSE")
        if (next.matches(text)) return Ask.Media("NEXT")
        if (previous.matches(text)) return Ask.Media("PREVIOUS")
        if (louder.matches(text)) return Ask.Volume("UP")
        if (quieter.matches(text)) return Ask.Volume("DOWN")
        if (mute.matches(text)) return Ask.Volume("MUTE")
        if (unmute.matches(text)) return Ask.Volume("UNMUTE")
        call.matchEntire(text)?.let { m ->
            val who = m.groupValues[1].ifEmpty { m.groupValues[2] }.trim()
            if (who.isNotEmpty() && !notAPerson.containsMatchIn(who) && who.split(' ').size <= 4) return Ask.Call(who)
        }
        timer.matchEntire(text)?.let { m ->
            val amount = m.groupValues.drop(1).first { it.isNotEmpty() }
            var seconds = 0L; var used = 0
            for (p in part.findAll(amount)) {
                used += p.value.length
                val words = p.groupValues[3].lowercase(Locale.ROOT)
                seconds += when {
                    words.startsWith("half") -> 1800L; words == "an hour" -> 3600L; words == "a minute" -> 60L
                    else -> p.groupValues[1].toLong() * when (p.groupValues[2].lowercase(Locale.ROOT).first()) { 'h' -> 3600L; 'm' -> 60L; else -> 1L }
                }
            }
            // Every word must have been a duration ("and" aside); otherwise it is not a plain timer ask.
            val rest = part.replace(amount, "").replace(rx("\\band\\b|,"), "").trim()
            if (used == 0 || rest.isNotEmpty() || seconds !in 1..86_400) return null
            return Ask.Timer(seconds.toInt())
        }
        return null
    }

    fun clock(hour: Int, minute: Int): String {
        val h = if (hour % 12 == 0) 12 else hour % 12
        return "$h:${minute.toString().padStart(2, '0')} ${if (hour < 12) "AM" else "PM"}"
    }
    fun length(seconds: Int): String {
        val h = seconds / 3600; val m = seconds % 3600 / 60; val s = seconds % 60
        return listOfNotNull(h.takeIf { it > 0 }?.let { "$it hour${if (it == 1) "" else "s"}" }, m.takeIf { it > 0 }?.let { "$it minute${if (it == 1) "" else "s"}" },
            s.takeIf { it > 0 }?.let { "$it second${if (it == 1) "" else "s"}" }).joinToString(" ")
    }
}
