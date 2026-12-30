package com.unoone.agent.life

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Weather, answered as weather (2026-11-29). Before this, "tell me the weather" fell into the
 * general web search and came back as a list of web pages. Now a weather ask is recognised by
 * rule, the forecast comes from one free, keyless, account-less service, and the answer is one
 * spoken sentence. Pure and JVM-tested: no Android here, so the same rules can run on iPhone.
 */
object WeatherAsk {
    /** [dayOffset] 0 = today, 1 = tomorrow …; [week] = the next few days; [place] null = where the phone is. */
    data class Ask(val place: String?, val dayOffset: Int, val week: Boolean, val rainOnly: Boolean)

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private const val SUBJECT = "(?:weather(?:\\s+(?:forecast|report|update))?|forecast|temp(?:erature)?|mausam|mosam|mausum|मौसम|तापमान)"
    private const val DAYS = "monday|tuesday|wednesday|thursday|friday|saturday|sunday"
    /** Time words: read for the day, then set aside. */
    private const val PART = "(?:\\s+(?:morning|afternoon|evening|night))?"
    private val timeWords = rx("\\b(?:(?:for|on|by|during|over)\\s+)?(?:(?:the\\s+)?day\\s+after\\s+tomorrow$PART|today(?:'s)?$PART|tomorrow(?:'s)?$PART|tonight|right\\s+now|now|currently|" +
        "this\\s+(?:morning|afternoon|evening|week|weekend)|in\\s+the\\s+(?:morning|afternoon|evening)|at\\s+night|(?:the\\s+)?(?:weekend|week)|next\\s+few\\s+days|coming\\s+days|next\\s+\\d+\\s+days|" +
        "(?:this\\s+|next\\s+)?(?:$DAYS)$PART|" +
        // "kal ka weather", "aaj ka mausam": the joining word goes with the day, it is not a place.
        "(?:aaj|kal|abhi|parso[n]?)(?:\\s+(?:ka|ke|ki))?|is\\s+hafte|outside|here|bahar|yahan|yaha)\\b|(?:आज|कल|अभी|परसों)(?:\\s*(?:का|की|के))?")
    /** What is left once the place and the time are set aside must be one of these, whole. Anything else is not a weather ask. */
    private val frame = rx("^(?:(?:what(?:'s|\\s+is|\\s+will|\\s+are)?|whats|how(?:'s|\\s+is|\\s+will)?|hows|tell\\s+me(?:\\s+about)?|show(?:\\s+me)?|check|give\\s+me|get(?:\\s+me)?|any|kya|kaisa)\\s+)?" +
        "(?:the\\s+|a\\s+)?(?:current\\s+|local\\s+|weekly\\s+|latest\\s+)?$SUBJECT(?:\\s+(?:be|look|looking|going\\s+to\\s+be))?(?:\\s+like)?(?:\\s+(?:kaisa|kaise|kya))?(?:\\s+(?:hai|rahega|hoga|batao|bata\\s+do|बताओ|कैसा\\s+है))?$|" +
        "^(?:will|is|does)\\s+it\\s+(?:going\\s+to\\s+|gonna\\s+)?(?:be\\s+)?(?:rain(?:ing|y)?|snow(?:ing)?|hot|cold|sunny|cloudy|windy|humid)$|" +
        "^how\\s+(?:hot|cold|warm|humid)\\s+(?:is|will)\\s+it(?:\\s+be)?$|^(?:do|will|should)\\s+i\\s+(?:need|take|carry)\\s+(?:an|my|a)\\s+(?:umbrella|raincoat)$|" +
        "^(?:what(?:'s|\\s+is|\\s+are)\\s+the\\s+)?chances?\\s+of\\s+rain$|^(?:kya\\s+)?(?:baarish|barish|बारिश)\\s+(?:hogi|ho\\s+rahi\\s+hai|hone\\s+wali\\s+hai|होगी)(?:\\s+kya)?$")
    private val rain = rx("\\b(?:rain(?:ing|y)?|baarish|barish|umbrella|raincoat)\\b|बारिश")
    private const val NAME = "([\\p{L}][\\p{L}.'-]*(?:\\s+[\\p{L}][\\p{L}.'-]*){0,2})"
    /** "… in Pune", "… for New Delhi": a place after the ask. */
    private val placeAfter = rx("\\s+(?:in|at|for|near|around)\\s+$NAME$")
    /** "Mumbai weather", "Delhi ka mausam", "Pune mein mausam": a place before the ask. */
    private val placeBefore = rx("^([\\p{L}][\\p{L}.-]*(?:\\s+[\\p{L}][\\p{L}.-]*){0,2}?)(\\s+(?:ka|ke|ki|mein|me|mai|में|का|की))?\\s+(?=(?:weather|mausam|mosam|mausum|मौसम)\\b)")
    /**
     * Words that are never part of a place name. A remark ("nice weather today", "mom loves this
     * weather") must not be read as a place, both because the answer would be for somewhere else
     * and because the words would be sent to the place lookup.
     */
    private val notPlaceWords = ("nice hot cold bad good lovely great beautiful terrible awful pleasant warm cool rainy sunny cloudy foggy humid dry wet windy stormy fine perfect " +
        "horrible crazy weird strange extreme severe such so very too really quite pretty best worst safe crowded flooded clean dirty polluted big small favourite favorite " +
        "i we he she they you him her them it love loves hate hates like likes enjoy enjoys want wants need needs is are was were be been has have had do does did will would can could should " +
        "this that these those the a an my our your mom dad mum mummy papa home work office school college outside inside here there celsius fahrenheit kelvin degrees fever body room " +
        "nifty sensex tesla gold cricket match stock market sales no not never always with without and or but because if when while about of on fire called in at for to from " +
        "ka ke ki ko mein me mai aaj kal abhi what how tell show check give get any some am pm which wah kya " +
        "winter summer monsoon spring autumn garmi sardi barish baarish suhana holiday beach wedding picnic shaadi pyaar aam " +
        "january february march april may june july august september october november december boring growing dying far down under water " +
        "accuweather maps app").split(' ').toSet()
    private fun isPlaceName(name: String): Boolean =
        name.lowercase(Locale.ROOT).split(Regex("[\\s.'-]+")).filter { it.isNotEmpty() }.let { words -> words.isNotEmpty() && words.none { it in notPlaceWords } }
    /** Words that can stand where a place would, but are not one. */
    private val notAPlace = rx("^(?:the|a|an|my|our|your|this|that|what|whats|what's|how|hows|how's|is|it|any|some|tell|show|check|give|get|me|us|current|local|weekly|latest|normal|average|body|room|" +
        "kya|kaisa|mera|mere|aaj|kal|abhi|today|tomorrow|tonight|now|week|weekend|morning|evening|night|hour|hours|minute|minutes|while|general|sales|market|stock|budget|" +
        "home|work|office|school|college|mom|dad|celsius|fahrenheit|fever|ka|ke|ki|ko|mein|me|" +
        "$DAYS)(?:\\s.*)?$|.*\\b(?:hour|hours|minute|minutes|days?)$")
    /** Sentences that only mention weather: another lane owns them. */
    private val notMine = rx("^(?:please\\s+)?(?:open|launch|start|install|remember|remind|note|save|write|draft|send|share|message|text|email|search|find|create|add|set|schedule|teach|when\\s+i\\s+say|play|buy|order)\\b|" +
        "\\b(?:news|article|app|widget|channel|essay|poem|story|song|joke|history|report\\s+to)\\b")
    private fun squeeze(text: String) = text.replace(Regex("\\s+"), " ").trim()

    fun parse(input: String, today: LocalDate = LocalDate.now()): Ask? {
        val text = squeeze(input.replace('\u2019', '\'')).trimEnd('?', '.', '!', ' ')
        if (text.isEmpty() || text.length > 100) return null
        val low = text.lowercase(Locale.ROOT)
        if (notMine.containsMatchIn(low)) return null
        // The day is read from the whole sentence; then the time words are set aside.
        val week = rx("\\b(?:this\\s+week|next\\s+few\\s+days|coming\\s+days|next\\s+\\d+\\s+days|the\\s+week|weekend|is\\s+hafte)\\b").containsMatchIn(low)
        val offset = when {
            rx("\\bday\\s+after\\s+tomorrow\\b|\\bparso[n]?\\b|परसों").containsMatchIn(low) -> 2
            rx("\\btomorrow\\b|\\bkal\\b|कल").containsMatchIn(low) -> 1
            else -> DAYS.split('|').indexOfFirst { rx("\\b$it\\b").containsMatchIn(low) }.takeIf { it >= 0 }?.let { index ->
                val ahead = ((index + 1 - today.dayOfWeek.value) + 7) % 7
                // "next Monday" said on a Monday is a week away, not today.
                if (ahead == 0 && rx("\\bnext\\s+${DAYS.split('|')[index]}\\b").containsMatchIn(low)) 7 else ahead
            } ?: 0
        }
        var rest = squeeze(timeWords.replace(text, " "))
        val timeSaid = rest.length != text.length
        var place: String? = null
        placeAfter.find(rest)?.let { m ->
            val name = m.groupValues[1].trim()
            // A city the phone knows is a place whatever the word also means ("Nice"); any other name must not be an ordinary word.
            if (WeatherReport.known(name) != null || (!notAPlace.matches(name) && isPlaceName(name))) { place = name; rest = squeeze(rest.removeRange(m.range)) }
        }
        // A word in front of "weather" is a place only when it is a city the phone knows ("Mumbai
        // weather", "Delhi ka mausam"). Anything else in that position is a remark or a season
        // ("winter weather", "garmi ka mausam", "holiday weather"); other places are asked as "weather in …".
        if (place == null) placeBefore.find(rest)?.let { m ->
            val name = m.groupValues[1].trim()
            if (WeatherReport.known(name) != null) { place = name; rest = squeeze(rest.removeRange(m.range)) }
        }
        if (!frame.matches(rest)) return null
        // "what is weather", "what is a forecast": asking what the word means.
        if (place == null && !timeSaid && rx("^what(?:'s|\\s+is)\\s+(?:a\\s+)?(?:weather|temperature|forecast|mausam)$").matches(rest)) return null
        // "forecast for Tesla", "the sales forecast": a forecast with a place is weather only when weather is spoken of.
        if (place != null && !rx("weather|temp(?:erature)?|rain|mausam|mosam|mausum|मौसम|तापमान|बारिश|baarish|barish|umbrella|hot|cold|sunny|snow").containsMatchIn(low)) return null
        return Ask(place?.trim('.', ',', ' ')?.takeIf { it.length >= 2 }, offset, week, rain.containsMatchIn(low))
    }

    /** "my city is Pune" / "set my weather city to Pune": the place used when none is named and the phone's position is not known. */
    private const val SHORT_NAME = "([\\p{L}][\\p{L}.'-]*(?:\\s+[\\p{L}][\\p{L}.'-]*){0,2}?)"
    private val homeCity = rx("^(?:my\\s+(?:weather\\s+)?city\\s+is\\s+$SHORT_NAME|set\\s+my\\s+(?:weather\\s+)?city\\s+to\\s+$SHORT_NAME|use\\s+$SHORT_NAME\\s+for\\s+(?:the\\s+|my\\s+)?weather)$")
    /** Only a name is taken: "my city is beautiful", "my city is not safe", "use chrome for the weather" are not a city. */
    fun homeCity(input: String): String? = homeCity.matchEntire(squeeze(input).trimEnd('.', '!', ' '))?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
        ?.takeIf { WeatherReport.known(it) != null || (isPlaceName(it) && !notAPlace.matches(it) && !rx("(?:ing|ed)$").containsMatchIn(it)) }
        ?.takeIf { !rx("^(?:chrome|google|celsius|fahrenheit|metric|imperial|wifi|data|gps|location)$").matches(it) }
}

object WeatherReport {
    data class Day(val date: LocalDate, val code: Int, val high: Double, val low: Double, val rainChance: Int?)
    data class Now(val temp: Double, val feels: Double?, val humidity: Int?, val code: Int, val wind: Double?)
    data class Forecast(val now: Now?, val days: List<Day>)
    data class Place(val name: String, val region: String?, val country: String?, val lat: Double, val lon: Double,
        val population: Long? = null, val kind: String? = null) {
        val label: String get() = listOfNotNull(name, region?.takeIf { it.isNotBlank() && !it.equals(name, true) }).joinToString(", ")
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull
    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonArray?.numAt(i: Int): Double? = (this?.getOrNull(i) as? JsonPrimitive)?.doubleOrNull

    /** First place the service found for a spoken name; India is preferred when several share it. */
    fun parsePlaces(body: String): List<Place> = runCatching {
        val results = (json.parseToJsonElement(body) as JsonObject)["results"] as? JsonArray ?: return emptyList()
        results.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            Place(o.str("name") ?: return@mapNotNull null, o.str("admin1"), o.str("country_code"),
                o.num("latitude") ?: return@mapNotNull null, o.num("longitude") ?: return@mapNotNull null,
                o.num("population")?.toLong(), o.str("feature_code"))
        }
    }.getOrDefault(emptyList())

    private fun plain(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /**
     * The place the owner meant, or none. The lookup service returns look-alikes ("Goa" → Genoa),
     * mountains and airports, so: only a town or city whose name IS what was said; the largest of
     * those; the home country's one wins unless it is a village beside a far larger namesake
     * ("Dubai"); a place of unknown size counts only in the home country.
     */
    fun pickPlace(found: List<Place>, homeCountry: String?, said: String): Place? {
        val wanted = plain(said)
        // Towns, cities and capitals only: not a district of a city, a ruin, a mountain or an airport.
        val towns = found.filter { (it.kind == null || it.kind == "PPL" || it.kind == "PPLC" || it.kind.startsWith("PPLA")) && plain(it.name) == wanted }
        val home = towns.filter { homeCountry != null && it.country.equals(homeCountry, true) }.maxByOrNull { it.population ?: 0L }
        val largest = towns.filter { (it.population ?: 0L) > 0L }.maxByOrNull { it.population ?: 0L }
        return when {
            home == null -> largest
            largest == null || largest === home -> home
            // A home town of unknown size still wins over a small namesake abroad; only a real city abroad beats it.
            (home.population ?: 0L) == 0L -> if ((largest.population ?: 0L) > 100_000L) largest else home
            else -> if ((home.population ?: 0L) * 20 >= (largest.population ?: 0L)) home else largest
        }
    }

    /**
     * Indian cities, their older names, and states (answered for the capital, which is named in
     * the answer), kept on the phone. The lookup service does not know "Bangalore", "Bombay" or
     * "Panaji" and gives another country's town for them; with this table nothing is looked up.
     */
    private val knownIndia: Map<String, Place> = buildMap {
        fun add(names: String, label: String, region: String, lat: Double, lon: Double) =
            names.split('|').forEach { put(it, Place(label, region, "IN", lat, lon)) }
        add("delhi|new delhi|dilli", "Delhi", "Delhi", 28.6, 77.2)
        add("mumbai|bombay", "Mumbai", "Maharashtra", 19.1, 72.9)
        add("kolkata|calcutta", "Kolkata", "West Bengal", 22.6, 88.4)
        add("chennai|madras", "Chennai", "Tamil Nadu", 13.1, 80.3)
        add("bengaluru|bangalore|bengalooru", "Bengaluru", "Karnataka", 13.0, 77.6)
        add("hyderabad", "Hyderabad", "Telangana", 17.4, 78.5)
        add("pune|poona", "Pune", "Maharashtra", 18.5, 73.9)
        add("ahmedabad|amdavad", "Ahmedabad", "Gujarat", 23.0, 72.6)
        add("surat", "Surat", "Gujarat", 21.2, 72.8)
        add("jaipur", "Jaipur", "Rajasthan", 26.9, 75.8)
        add("lucknow", "Lucknow", "Uttar Pradesh", 26.8, 80.9)
        add("kanpur", "Kanpur", "Uttar Pradesh", 26.4, 80.3)
        add("nagpur", "Nagpur", "Maharashtra", 21.1, 79.1)
        add("indore", "Indore", "Madhya Pradesh", 22.7, 75.9)
        add("bhopal", "Bhopal", "Madhya Pradesh", 23.3, 77.4)
        add("patna", "Patna", "Bihar", 25.6, 85.1)
        add("vadodara|baroda", "Vadodara", "Gujarat", 22.3, 73.2)
        add("ludhiana", "Ludhiana", "Punjab", 30.9, 75.9)
        add("agra", "Agra", "Uttar Pradesh", 27.2, 78.0)
        add("nashik|nasik", "Nashik", "Maharashtra", 20.0, 73.8)
        add("varanasi|banaras|benares|kashi", "Varanasi", "Uttar Pradesh", 25.3, 83.0)
        add("srinagar|kashmir", "Srinagar", "Jammu and Kashmir", 34.1, 74.8)
        add("jammu", "Jammu", "Jammu and Kashmir", 32.7, 74.9)
        add("leh|ladakh", "Leh", "Ladakh", 34.2, 77.6)
        add("amritsar", "Amritsar", "Punjab", 31.6, 74.9)
        add("chandigarh", "Chandigarh", "Chandigarh", 30.7, 76.8)
        add("guwahati|gauhati", "Guwahati", "Assam", 26.1, 91.7)
        add("bhubaneswar|bhubaneshwar", "Bhubaneswar", "Odisha", 20.3, 85.8)
        add("thiruvananthapuram|trivandrum|kerala", "Thiruvananthapuram", "Kerala", 8.5, 76.9)
        add("kochi|cochin|ernakulam", "Kochi", "Kerala", 9.9, 76.3)
        add("kozhikode|calicut", "Kozhikode", "Kerala", 11.3, 75.8)
        add("coimbatore", "Coimbatore", "Tamil Nadu", 11.0, 77.0)
        add("madurai", "Madurai", "Tamil Nadu", 9.9, 78.1)
        add("mysuru|mysore", "Mysuru", "Karnataka", 12.3, 76.6)
        add("mangaluru|mangalore", "Mangaluru", "Karnataka", 12.9, 74.9)
        add("visakhapatnam|vizag|vishakhapatnam", "Visakhapatnam", "Andhra Pradesh", 17.7, 83.2)
        add("vijayawada", "Vijayawada", "Andhra Pradesh", 16.5, 80.6)
        add("tirupati", "Tirupati", "Andhra Pradesh", 13.6, 79.4)
        add("panaji|panjim|goa", "Panaji", "Goa", 15.5, 73.8)
        add("puducherry|pondicherry|pondy", "Puducherry", "Puducherry", 11.9, 79.8)
        add("gurugram|gurgaon", "Gurugram", "Haryana", 28.5, 77.0)
        add("noida", "Noida", "Uttar Pradesh", 28.5, 77.4)
        add("ghaziabad", "Ghaziabad", "Uttar Pradesh", 28.7, 77.4)
        add("faridabad", "Faridabad", "Haryana", 28.4, 77.3)
        add("thane", "Thane", "Maharashtra", 19.2, 73.0)
        add("navi mumbai", "Navi Mumbai", "Maharashtra", 19.0, 73.0)
        add("dehradun", "Dehradun", "Uttarakhand", 30.3, 78.0)
        add("rishikesh", "Rishikesh", "Uttarakhand", 30.1, 78.3)
        add("haridwar", "Haridwar", "Uttarakhand", 29.9, 78.2)
        add("shimla|simla", "Shimla", "Himachal Pradesh", 31.1, 77.2)
        add("manali", "Manali", "Himachal Pradesh", 32.2, 77.2)
        add("ranchi", "Ranchi", "Jharkhand", 23.3, 85.3)
        add("raipur", "Raipur", "Chhattisgarh", 21.3, 81.6)
        add("jodhpur", "Jodhpur", "Rajasthan", 26.3, 73.0)
        add("udaipur", "Udaipur", "Rajasthan", 24.6, 73.7)
        add("rajkot", "Rajkot", "Gujarat", 22.3, 70.8)
        add("darjeeling", "Darjeeling", "West Bengal", 27.0, 88.3)
        add("gangtok|sikkim", "Gangtok", "Sikkim", 27.3, 88.6)
        add("shillong", "Shillong", "Meghalaya", 25.6, 91.9)
        add("imphal", "Imphal", "Manipur", 24.8, 93.9)
        add("ooty|udhagamandalam", "Ooty", "Tamil Nadu", 11.4, 76.7)
        add("prayagraj|allahabad", "Prayagraj", "Uttar Pradesh", 25.4, 81.8)
        add("jabalpur", "Jabalpur", "Madhya Pradesh", 23.2, 79.9)
        add("gwalior", "Gwalior", "Madhya Pradesh", 26.2, 78.2)
        add("meerut", "Meerut", "Uttar Pradesh", 29.0, 77.7)
        // Cities abroad that people ask about by name alone ("London weather").
        fun far(names: String, label: String, country: String, lat: Double, lon: Double) =
            names.split('|').forEach { put(it, Place(label, country, null, lat, lon)) }
        far("london", "London", "United Kingdom", 51.5, -0.1)
        far("new york|new york city|nyc", "New York", "United States", 40.7, -74.0)
        far("san francisco", "San Francisco", "United States", 37.8, -122.4)
        far("los angeles", "Los Angeles", "United States", 34.1, -118.2)
        far("chicago", "Chicago", "United States", 41.9, -87.6)
        far("toronto", "Toronto", "Canada", 43.7, -79.4)
        far("paris", "Paris", "France", 48.9, 2.4)
        far("berlin", "Berlin", "Germany", 52.5, 13.4)
        far("dubai", "Dubai", "United Arab Emirates", 25.2, 55.3)
        far("abu dhabi", "Abu Dhabi", "United Arab Emirates", 24.5, 54.4)
        far("doha", "Doha", "Qatar", 25.3, 51.5)
        far("riyadh", "Riyadh", "Saudi Arabia", 24.7, 46.7)
        far("singapore", "Singapore", "Singapore", 1.3, 103.8)
        far("hong kong", "Hong Kong", "China", 22.3, 114.2)
        far("tokyo", "Tokyo", "Japan", 35.7, 139.7)
        far("bangkok", "Bangkok", "Thailand", 13.8, 100.5)
        far("kuala lumpur", "Kuala Lumpur", "Malaysia", 3.1, 101.7)
        far("sydney", "Sydney", "Australia", -33.9, 151.2)
        far("melbourne", "Melbourne", "Australia", -37.8, 145.0)
        far("kathmandu", "Kathmandu", "Nepal", 27.7, 85.3)
        far("colombo", "Colombo", "Sri Lanka", 6.9, 79.9)
        far("dhaka", "Dhaka", "Bangladesh", 23.8, 90.4)
    }
    fun known(said: String): Place? = knownIndia[plain(said)]

    fun parseForecast(body: String): Forecast? = runCatching {
        val root = json.parseToJsonElement(body) as JsonObject
        val current = root["current"] as? JsonObject
        val now = current?.let { c ->
            val temp = c.num("temperature_2m") ?: return@let null
            Now(temp, c.num("apparent_temperature"), c.num("relative_humidity_2m")?.roundToInt(),
                c.num("weather_code")?.roundToInt() ?: -1, c.num("wind_speed_10m"))
        }
        val daily = root["daily"] as? JsonObject
        val times = daily?.get("time") as? JsonArray
        val days = times?.indices?.mapNotNull { i ->
            val date = runCatching { LocalDate.parse((times[i] as JsonPrimitive).content) }.getOrNull() ?: return@mapNotNull null
            Day(date, (daily["weather_code"] as? JsonArray).numAt(i)?.roundToInt() ?: -1,
                (daily["temperature_2m_max"] as? JsonArray).numAt(i) ?: return@mapNotNull null,
                (daily["temperature_2m_min"] as? JsonArray).numAt(i) ?: return@mapNotNull null,
                (daily["precipitation_probability_max"] as? JsonArray).numAt(i)?.roundToInt())
        }.orEmpty()
        if (now == null && days.isEmpty()) null else Forecast(now, days)
    }.getOrNull()

    /** WMO weather codes, in plain words. */
    fun words(code: Int): String = when (code) {
        0 -> "clear sky"; 1 -> "mostly clear"; 2 -> "partly cloudy"; 3 -> "cloudy"
        45, 48 -> "foggy"; 51, 53, 55 -> "drizzle"; 56, 57 -> "freezing drizzle"
        61 -> "light rain"; 63 -> "rain"; 65 -> "heavy rain"; 66, 67 -> "freezing rain"
        71, 73, 75, 77 -> "snow"; 80 -> "light showers"; 81 -> "showers"; 82 -> "heavy showers"
        85, 86 -> "snow showers"; 95 -> "thunderstorms"; 96, 99 -> "thunderstorms with hail"
        else -> "conditions not reported"
    }
    private fun isWet(code: Int) = code in 51..67 || code in 80..82 || code in 95..99
    private fun deg(v: Double) = "${v.roundToInt()}°"
    private fun dayName(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "Today"; today.plusDays(1) -> "Tomorrow"
        else -> date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
    }
    private fun rainLine(day: Day): String = when {
        day.rainChance == null -> when { isWet(day.code) -> "Rain is expected."; day.code < 0 -> "The chance of rain was not reported."; else -> "No rain is forecast." }
        day.rainChance >= 60 -> "Rain is likely (${day.rainChance}% chance) — take an umbrella."
        day.rainChance >= 30 -> "Rain is possible (${day.rainChance}% chance)."
        else -> "Rain is unlikely (${day.rainChance}% chance)."
    }

    /** One answer, short enough to be spoken. Says plainly when the asked day is not in the forecast. */
    fun say(ask: WeatherAsk.Ask, place: String, forecast: Forecast, today: LocalDate): String {
        if (ask.week) {
            val lines = forecast.days.take(7).map { d ->
                "${dayName(d.date, today)}: ${words(d.code)}, ${deg(d.high)} / ${deg(d.low)}" + (d.rainChance?.let { ", rain $it%" } ?: "")
            }
            return if (lines.isEmpty()) "I reached the weather service but it gave no forecast for $place." else "$place, next days.\n" + lines.joinToString("\n")
        }
        val day = forecast.days.firstOrNull { it.date == today.plusDays(ask.dayOffset.toLong()) }
        if (ask.dayOffset > 0) {
            day ?: return "The forecast for $place does not reach that day yet. Ask me for this week instead."
            val head = "${dayName(day.date, today)} in $place: ${words(day.code)}, high ${deg(day.high)}, low ${deg(day.low)}."
            return "$head ${rainLine(day)}"
        }
        val now = forecast.now
        val head = if (now != null) {
            val feels = now.feels?.takeIf { kotlin.math.abs(it - now.temp) >= 2 }?.let { ", feels like ${deg(it)}" }.orEmpty()
            "$place now: ${deg(now.temp)}$feels, ${words(now.code)}."
        } else "$place today: ${day?.let { words(it.code) } ?: "conditions not reported"}."
        val range = day?.let { " High ${deg(it.high)}, low ${deg(it.low)}." }.orEmpty()
        val rain = day?.let { " " + rainLine(it) }.orEmpty()
        return if (ask.rainOnly && day != null) "${rainLine(day)} $head$range".trim() else "$head$range$rain"
    }

    fun placesUrl(name: String): String =
        "https://geocoding-api.open-meteo.com/v1/search?count=10&language=en&format=json&name=" + java.net.URLEncoder.encode(name, "UTF-8")
    /** Coordinates are rounded to about 11 km before they leave the phone. */
    fun forecastUrl(lat: Double, lon: Double): String = String.format(Locale.US,
        "https://api.open-meteo.com/v1/forecast?latitude=%.1f&longitude=%.1f&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=7", lat, lon)

    const val PROVIDER = "Open-Meteo"
    const val WHICH_PLACE = "Which city? Say, for example, \"weather in Pune\". I will remember it for next time."
    const val NO_NET = "I can't reach the weather service right now. Check the internet and ask again."
}
