package com.unoone.agent.phonecontrol

/** Google is the search engine. Chrome is the only browser for this handoff. */
object ChromeLookup {
    const val PACKAGE = "com.android.chrome"
    const val PREFIX = "https://www.google.com/search?q="
    const val RECEIPT = "Chrome is in front. I requested a Google search, but I have not read or verified the results."
    fun url(query: String): String? {
        val q = query.trim()
        if (q.length !in 1..500 || q.any { it.isISOControl() }) return null
        return PREFIX + java.net.URLEncoder.encode(q, "UTF-8")
    }
    fun fromSearchLink(link: String): String? {
        if (!link.startsWith(PREFIX)) return null
        val encoded = link.removePrefix(PREFIX)
        if (encoded.length > 6000 || encoded.any { it == '&' || it == '#' }) return null
        return runCatching { url(java.net.URLDecoder.decode(encoded, "UTF-8")) }.getOrNull()
    }
}
