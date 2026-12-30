package com.unoone.agent.assistant

/**
 * D3 (2026-11-15 owner digest round): the local commitment detector — "remind me what I
 * forgot". Pure, deterministic, read-only: it scans text the owner HERSELF wrote locally
 * (note bodies, saved memory values) for unconfirmed commitment phrasings and surfaces the
 * top few in the assistant digest. No model calls, nothing is created for the owner; the
 * digest line carries a copy-ready prefilled command ("Remind me to …") whose only job is
 * to open the EXISTING review dialog ([com.unoone.agent.ui.chat.OrganizerIntentPolicy] →
 * the reviewed reminder dialog), where a human still confirms date/time before any row is
 * saved. Dedupe is by key-word overlap against reminder titles that already exist on this
 * phone — a commitment that already has a reminder is NOT resurfaced (honest, no nagging
 * duplicates).
 */
object CommitmentDetector {
    /** Bounded resurfacing: the digest carries at most a few commitments, never a wall. */
    const val MAX_RESURFACED = 2
    const val MAX_COMMITMENT_TEXT = 160
    const val MAX_PREFILL_TITLE = 80

    /**
     * Commitment phrasings, in priority order (the first match in one sentence wins, so the
     * shown phrase is always the strongest). This is exactly the owner's list plus its
     * natural contraction forms.
     */
    val PHRASES = listOf(
        "don't forget", "do not forget",
        "remember to",
        "i will",
        "i'll",
        "need to",
        "todo", "to-do",
        "due by",
        "by tomorrow",
        "deadline",
    )

    /** One unconfirmed commitment found in the owner's own local writing. */
    data class Commitment(
        /** The owner's sentence, clipped — never invented, never summarized. */
        val text: String,
        /** The phrase that made it a commitment (shown so the match is checkable). */
        val phrase: String,
        /** Where it lives, e.g. `note 'Errands'` or `memory 'Errands'` — checkable origin. */
        val source: String,
        /**
         * Prefilled reminder title derived ONLY from the owner's own words in [text]
         * (the commitment marker words stripped). The review dialog lets the owner edit it.
         */
        val prefillTitle: String,
    )

    /** First commitment phrase inside [sentence], in priority order; null when none. */
    fun matchedPhrase(sentence: String): String? {
        val lower = sentence.lowercase(java.util.Locale.ROOT)
        return PHRASES.firstOrNull { lower.contains(it) }
    }

    /**
     * The owner's words only: the sentence carrying the phrase, with the phrase (and an
     * immediately following "to") stripped. Anything unclear becomes the raw sentence —
     * the review dialog is an edit surface, never a hallucination surface.
     */
    fun prefillTitle(text: String): String {
        val phrase = matchedPhrase(text) ?: return ""
        val lower = text.lowercase(java.util.Locale.ROOT)
        val at = text.indexOf(phrase, ignoreCase = true).takeIf { it >= 0 }
            ?: return ""
        val tailIndex = at + phrase.length
        val tail = if (lower.drop(tailIndex).trimStart().startsWith("to")) {
            text.substring(tailIndex).replaceFirst(
                Regex("(?i)^\\s*to\\b"), "")
        } else {
            text.substring(tailIndex)
        }
        return tail.trim()
            .trimEnd('.', '!', '?', ',', ';', ':')
            .trimStart(':', ',')
            .trim()
            .take(MAX_PREFILL_TITLE)
    }

    /**
     * Dedupe: is this commitment already tracked by an existing reminder title? Pure
     * key-word overlap (stopwords removed): tracked when they share ≥2 content words, or
     * are a single identical content word. "Pay the electricity bill by tomorrow" is
     * tracked by a reminder titled "pay electricity bill"; "buy milk" is NOT tracked by
     * "call the bank".
     */
    fun isTracked(commitmentText: String, reminderTitles: List<String>): Boolean {
        val tokens = tokenize(commitmentText)
        if (tokens.isEmpty()) return false
        return reminderTitles.any { title ->
            val titleTokens = tokenize(title)
            when {
                titleTokens.isEmpty() -> false
                tokens.size == 1 && titleTokens.size == 1 -> tokens.first() == titleTokens.first()
                else -> tokens.intersect(titleTokens.toSet()).size >= 2
            }
        }
    }

    private val STOPWORDS = setOf(
        "i", "me", "my", "we", "the", "a", "an", "to", "of", "on", "for", "with",
        "is", "are", "be", "do", "that", "this", "it", "at", "or", "and", "in",
    )

    /** Commitment marker words never count as shared content words in the dedupe. */
    private val MARKER_WORDS = PHRASES
        .map { it.replace("'", "").replace(" ", "") }
        .toSet()

    /** Same tokenizer both sides so the overlap is symmetric and testable. */
    fun tokenize(text: String): List<String> =
        Regex("[a-z0-9]+").findAll(text.lowercase(java.util.Locale.ROOT))
            .map { it.value }
            .filter { it !in STOPWORDS && it !in MARKER_WORDS }
            .toList()

    /**
     * Resurface the top [max] unconfirmed commitments from the owner's local writing.
     * Sources are (title, content) pairs in NEWEST-FIRST order for notes, then memories
     * (the caller bounds every read). A pair without a commitment phrase, blank content,
     * or one already covered by an existing reminder is skipped; duplicate commitment
     * sentences are collapsed.
     */
    fun resurface(
        notes: List<Pair<String, String>>,
        memories: List<Pair<String, String>>,
        reminderTitles: List<String>,
        max: Int = MAX_RESURFACED,
    ): List<Commitment> {
        if (max <= 0) return emptyList()
        val seenTexts = mutableSetOf<String>()
        val out = mutableListOf<Commitment>()
        for ((kind, entries) in listOf("note" to notes, "memory" to memories)) {
            for ((title, content) in entries) {
                if (out.size >= max) break
                val text = content.trim()
                if (text.isBlank()) continue
                val phrase = matchedPhrase(text) ?: continue
                if (isTracked(text, reminderTitles)) continue
                val shown = commitmentSentence(text).take(MAX_COMMITMENT_TEXT)
                if (shown.isBlank()) continue
                if (!seenTexts.add(shown.lowercase(java.util.Locale.ROOT).trim())) continue
                val origin = if (title.isBlank()) "on this phone"
                else "'${title.trim().take(DigestPolicy.MAX_SENDER)}'"
                // A stripped-away marker must never yield an empty command: the owner's own
                // sentence is still their words, never an invention.
                out.add(Commitment(
                    text = shown,
                    phrase = phrase,
                    source = "a $kind $origin",
                    prefillTitle = prefillTitle(text).ifBlank { shown.take(MAX_PREFILL_TITLE) },
                ))
            }
            if (out.size >= max) break
        }
        return out
    }

    /** The sentence that carries the commitment phrase (bounded) — never the whole body. */
    fun commitmentSentence(text: String): String {
        val cleaned = text.trim().replace('\n', ' ')
        val phrase = matchedPhrase(cleaned) ?: return cleaned.take(MAX_COMMITMENT_TEXT)
        val at = cleaned.indexOf(phrase, ignoreCase = true).takeIf { it >= 0 } ?: return cleaned.take(MAX_COMMITMENT_TEXT)
        var start = at
        while (start > 0 && cleaned[start - 1] !in listOf('.', '!', '?')) start--
        var end = at
        while (end < cleaned.length && cleaned[end] !in listOf('.', '!', '?')) end++
        return cleaned.substring(start, end).trim()
    }
}
