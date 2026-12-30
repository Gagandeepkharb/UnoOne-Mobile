package com.unoone.agent.phonecontrol

import com.unoone.agent.accessibilitycontrol.SelfRecipient
import com.unoone.agent.core.model.Result
import java.text.Normalizer

/** Per-request only. Resolve identity before considering numbers, never by provider row order. */
internal class ContactRecipient(query: String) {
    private val wanted = key(query)
    private val firstName = wanted.length >= 3 && wanted.all { it.isLetter() || it.category == CharCategory.NON_SPACING_MARK }
    private var identity: Long? = null
    private var ambiguous = false

    fun matches(display: String): Boolean {
        val name = key(display)
        return name == wanted || (firstName && name.startsWith("$wanted "))
    }

    fun consider(id: Long, display: String) {
        if (!matches(display)) return
        if (identity != null && identity != id) ambiguous = true
        identity = id
    }

    fun contact(): Result<Long> = when {
        ambiguous -> Result.Error("Several contacts match. Use the full saved name or the full number with country code.")
        else -> identity?.let { Result.Success(it) }
            ?: Result.Error("No matching contact. Use the saved name or the full number with country code.")
    }

    companion object {
        private val spaces = Regex("[\\p{Z}\\s]+")
        private fun key(text: String) = Normalizer.normalize(text.trim(), Normalizer.Form.NFC)
            .lowercase().replace(spaces, " ")
    }
}

/** A synced duplicate is harmless only within one aggregate contact and one destination. */
internal class ContactNumbers {
    private var destination: String? = null
    private var invalid = false
    private var multiple = false

    fun consider(raw: String?, normalized: String?) {
        val formatted = raw?.trim().orEmpty()
        // Reject extension/pause syntax even if the provider stripped it from NORMALIZED_NUMBER.
        val canonical = normalized?.takeIf { it.startsWith('+') }?.let(SelfRecipient::normalize)
        val explicit = formatted.takeIf { it.startsWith('+') }?.let(SelfRecipient::normalize)
        val digits = canonical ?: explicit
        if (digits == null || formatted.length > 64 || !plain.matches(formatted) ||
            (!normalized.isNullOrBlank() && canonical == null) ||
            (formatted.startsWith('+') && explicit != digits)) {
            invalid = true
            return
        }
        if (destination != null && destination != digits) multiple = true
        destination = digits
    }

    fun result(): Result<String> = when {
        multiple -> Result.Error("This contact has several numbers. Specify the full number with country code.")
        invalid || destination == null -> Result.Error("Could not verify one international number. Specify the full number with country code.")
        else -> Result.Success("+$destination")
    }

    private companion object {
        val plain = Regex("""\+?(?:[0-9]|\([0-9]+\))(?:[ .-]?(?:[0-9]|\([0-9]+\)))*""")
    }
}
