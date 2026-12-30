package com.unoone.agent.life

/**
 * Exact, whole-sentence asks for the owner's brief. Only a sentence that IS one of these asks
 * routes here; anything longer or different goes to the normal lanes. Pure, JVM-tested.
 */
object MyDayIntent {
    private fun rx(p: String) = Regex("^(?:please\\s+|hey\\s+|ok\\s+)?(?:$p)$", RegexOption.IGNORE_CASE)

    private val day = rx(
        "(?:what(?:'s|s| is)\\s+)?my\\s+day(?:\\s+like)?(?:\\s+today)?|what\\s+does\\s+my\\s+day\\s+look\\s+like(?:\\s+today)?|how(?:'s| is| does)\\s+my\\s+day(?:\\s+look(?:ing)?)?(?:\\s+today)?|" +
            "what(?:'s|s| is)\\s+on\\s+(?:for\\s+)?today|what\\s+do\\s+i\\s+have\\s+(?:on\\s+)?today|what(?:'s| is)\\s+my\\s+schedule(?:\\s+(?:for\\s+)?today)?|" +
            "(?:give\\s+me\\s+(?:a|my)\\s+|show\\s+(?:me\\s+)?(?:a|my)\\s+|my\\s+)(?:morning\\s+)?brief(?:ing)?|brief\\s+me|morning\\s+briefing|" +
            "(?:organi[sz]e|plan)\\s+my\\s+day|help\\s+me\\s+organi[sz]e\\s+my\\s+day|what\\s+needs\\s+my\\s+attention(?:\\s+today)?|catch\\s+me\\s+up|" +
            "what\\s+am\\s+i\\s+forgetting|aaj\\s+kya\\s+karna\\s+hai|mera\\s+din(?:\\s+batao)?|आज क्या करना है|मेरा दिन(?: बताओ)?")
    private val bills = rx(
        "what\\s+do\\s+i\\s+owe|what\\s+bills?\\s+(?:are|is)\\s+(?:due|pending)|what\\s+(?:are\\s+my\\s+bills|bills\\s+do\\s+i\\s+have)|" +
            "(?:any|my|show\\s+(?:me\\s+)?my|pending|upcoming)\\s+bills?(?:\\s+due)?|do\\s+i\\s+have\\s+any\\s+bills?(?:\\s+(?:due|to\\s+pay|pending))?|" +
            "which\\s+bills?\\s+(?:are|is)\\s+(?:due|pending)|kaun\\s*sa\\s+bill\\s+(?:dena|bharna)\\s+hai|कौन सा बिल भरना है")
    private val promises = rx(
        "what\\s+(?:did|have)\\s+i\\s+promised?|what\\s+did\\s+i\\s+(?:commit\\s+to|say\\s+i(?:'d| would)\\s+do)|(?:my|show\\s+(?:me\\s+)?my)\\s+promises|" +
            "what\\s+have\\s+i\\s+committed\\s+to|maine\\s+kya\\s+(?:promise|vaada)\\s+kiya")
    private val waiting = rx(
        "who(?:'s| is)\\s+waiting\\s+(?:on|for)\\s+(?:me|my\\s+reply)|who\\s+(?:needs|wants)\\s+a\\s+reply|who\\s+do\\s+i\\s+(?:need\\s+to|have\\s+to|owe\\s+a)\\s+reply(?:\\s+to)?|" +
            "who\\s+(?:should|must)\\s+i\\s+reply\\s+to|(?:is\\s+)?any(?:one|body)\\s+waiting\\s+(?:on|for)\\s+me|kisko\\s+reply\\s+karna\\s+hai")

    fun match(input: String): DayBrief.Kind? {
        val clean = input.trim().replace('\u2019', '\'').trimEnd('?', '.', '!').trim().replace(Regex("\\s+"), " ").replace(Regex("(?i)\\s+please$|^please[,]?\\s+"), "")
        if (clean.isEmpty() || clean.length > 80) return null
        return when {
            bills.matches(clean) -> DayBrief.Kind.BILLS
            promises.matches(clean) -> DayBrief.Kind.PROMISES
            waiting.matches(clean) -> DayBrief.Kind.WAITING
            day.matches(clean) -> DayBrief.Kind.DAY
            else -> null
        }
    }
}
