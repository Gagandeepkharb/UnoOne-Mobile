package com.unoone.agent.life

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class QuickAnswersTest {
    private val sunday = LocalDate.of(2026, 11, 29)
    private val ist = ZoneId.of("Asia/Kolkata")
    private fun at(date: LocalDate, hour: Int, minute: Int = 0) = date.atTime(hour, minute).atZone(ist).toInstant().toEpochMilli()

    // ── Weather ──
    @Test fun `weather asks in the words people use`() {
        for (said in listOf("what's the weather", "tell me the weather", "weather", "how's the weather today", "will it rain today", "is it raining",
            "do I need an umbrella", "aaj mausam kaisa hai", "how hot is it", "temperature outside", "what is the forecast", "show me the weather", "check the weather for tomorrow", "weather update", "tell me about the weather"))
            assertNotNull(said, WeatherAsk.parse(said, sunday))
        assertEquals(WeatherAsk.Ask("Mumbai", 1, false, false), WeatherAsk.parse("weather in Mumbai tomorrow", sunday))
        // A place before the ask is the place asked about, never dropped for local weather.
        for ((said, place) in listOf("Mumbai weather" to "Mumbai", "Delhi weather today" to "Delhi", "mumbai ka weather kaisa hai" to "mumbai",
            "Delhi mein aaj mausam kaisa hai" to "Delhi", "New Delhi weather" to "New Delhi", "temperature in London" to "London", "what is the temperature in manali" to "manali", "temp in manali" to "manali", "what's the temperature in manali right now" to "manali", "what's the weather like in Pune tomorrow" to "Pune"))
            assertEquals(said, place, WeatherAsk.parse(said, sunday)?.place)
        assertEquals("Delhi", WeatherAsk.parse("Delhi ka mausam", sunday)!!.place)
        assertEquals("New Delhi", WeatherAsk.parse("what's the weather in New Delhi?", sunday)!!.place)
        assertNull(WeatherAsk.parse("what's the weather like today", sunday)!!.place)
        assertNull(WeatherAsk.parse("weather for the weekend", sunday)!!.place)
        assertTrue(WeatherAsk.parse("weather this week in Pune", sunday)!!.week)
        assertEquals(5, WeatherAsk.parse("will it rain on Friday", sunday)!!.dayOffset)
        assertTrue(WeatherAsk.parse("will it rain tomorrow", sunday)!!.rainOnly)
    }
    @Test fun `review 14 - things that are not a weather ask, or would send non-places online`() {
        for (said in listOf("what is the normal body temperature", "my temperature is 101 what should I do", "where is my umbrella", "buy an umbrella", "play baarish",
            "what's the sales forecast for Q3", "what temperature is a fever in babies", "India's GDP forecast", "my CPU temperature", "will it rain in an hour",
            "London temperature", "what is the temperature of the sun", "rain rain go away", "is it cold war history", "weather the storm", "how is the weather channel doing"))
            assertNull(said, WeatherAsk.parse(said, sunday))
        assertEquals("Pune", WeatherAsk.homeCity("my city is Pune")); assertEquals("New Delhi", WeatherAsk.homeCity("set my weather city to New Delhi"))
        assertNull(WeatherAsk.homeCity("my name is Pune")); assertNull(WeatherAsk.homeCity("use chrome"))
    }
    @Test fun `sentences that only mention weather are left to their own lanes`() {
        for (said in listOf("open the weather app", "remind me to check the weather at 6", "note that the weather was lovely", "news about the weather",
            "write a poem about rain", "send mom the weather", "what is the capital of France", "remember that I like cold weather", ""))
            assertNull(said, WeatherAsk.parse(said, sunday))
    }
    @Test fun `the forecast is read and said in one short answer`() {
        val body = """{"current":{"temperature_2m":30.4,"apparent_temperature":33.1,"relative_humidity_2m":33,"weather_code":3,"wind_speed_10m":9.7},
            "daily":{"time":["2026-11-29","2026-11-30","2026-12-01"],"weather_code":[3,63,0],"temperature_2m_max":[30.8,30.0,29.4],
            "temperature_2m_min":[22.0,19.3,18.1],"precipitation_probability_max":[0,80,null]}}"""
        val forecast = WeatherReport.parseForecast(body)!!
        assertEquals("Pune now: 30°, feels like 33°, cloudy. High 31°, low 22°. Rain is unlikely (0% chance).",
            WeatherReport.say(WeatherAsk.Ask(null, 0, false, false), "Pune", forecast, sunday))
        assertEquals("Tomorrow in Pune: rain, high 30°, low 19°. Rain is likely (80% chance) — take an umbrella.",
            WeatherReport.say(WeatherAsk.Ask(null, 1, false, false), "Pune", forecast, sunday))
        assertTrue(WeatherReport.say(WeatherAsk.Ask(null, 2, false, false), "Pune", forecast, sunday).endsWith("No rain is forecast."))
        assertTrue(WeatherReport.say(WeatherAsk.Ask(null, 5, false, false), "Pune", forecast, sunday).contains("does not reach that day"))
        assertTrue(WeatherReport.say(WeatherAsk.Ask(null, 0, false, true), "Pune", forecast, sunday).startsWith("Rain is unlikely"))
        assertEquals(4, WeatherReport.say(WeatherAsk.Ask(null, 0, true, false), "Pune", forecast, sunday).lines().size)
        val unknown = WeatherReport.parseForecast("""{"daily":{"time":["2026-11-30"],"temperature_2m_max":[30.0],"temperature_2m_min":[19.0]}}""")!!
        assertTrue(WeatherReport.say(WeatherAsk.Ask(null, 1, false, false), "Pune", unknown, sunday).endsWith("The chance of rain was not reported."))
    }
    @Test fun `a broken or empty answer from the service is not turned into weather`() {
        assertNull(WeatherReport.parseForecast("<html>busy</html>"))
        assertNull(WeatherReport.parseForecast("{}"))
        assertTrue(WeatherReport.parsePlaces("{\"generationtime_ms\":1}").isEmpty())
    }
    @Test fun `a place name prefers the owner's country, and the position sent is rounded`() {
        val found = WeatherReport.parsePlaces("""{"results":[{"name":"Salem","latitude":44.9,"longitude":-123.0,"country_code":"US","admin1":"Oregon"},
            {"name":"Salem","latitude":11.65,"longitude":78.16,"country_code":"IN","admin1":"Tamil Nadu"}]}""")
        assertEquals("Salem, Tamil Nadu", WeatherReport.pickPlace(found, "IN", "salem")!!.label)
        assertNull("a place of unknown size outside the home country is not guessed", WeatherReport.pickPlace(found, null, "Salem"))
        assertTrue(WeatherReport.forecastUrl(18.51957, 73.85535).contains("latitude=18.5&longitude=73.9&"))
    }

    // ── Calendar ──
    @Test fun `calendar asks and the day they mean`() {
        fun day(said: String) = CalendarAsk.parse(said, sunday)
        for (said in listOf("check my calendar", "what's on my calendar today", "do I have any meetings today", "any events today", "read my calendar",
            "am I free today", "what meetings do I have", "show my calendar", "calendar")) assertEquals(said, CalendarAsk.Ask(sunday, 1), day(said))
        assertEquals(CalendarAsk.Ask(sunday.plusDays(1), 1), day("what meetings do I have tomorrow"))
        assertEquals(CalendarAsk.Ask(LocalDate.of(2026, 12, 4), 1), day("am I free on Friday"))
        assertEquals(CalendarAsk.Ask(LocalDate.of(2026, 12, 5), 1), day("what's on my calendar on 5th December"))
        assertEquals(CalendarAsk.Ask(LocalDate.of(2027, 1, 3), 1), day("any meetings on January 3"))
        assertEquals(CalendarAsk.Ask(sunday, 7), day("what's on my calendar this week"))
        assertEquals(CalendarAsk.Ask(LocalDate.of(2026, 11, 30), 7), day("do I have meetings next week"))
        assertEquals(CalendarAsk.Ask(sunday.plusDays(2), 1), day("meetings day after tomorrow"))
    }
    @Test fun `review 14 - general questions and unreadable days never read the calendar`() {
        for (said in listOf("What events led to World War 2?", "what is the IPL schedule", "what's the train schedule to Pune", "is there anything I can do for a headache",
            "is there anything to eat", "do I have anything to worry about", "tell me a joke about meetings", "my meeting went badly", "Meeting Rahul at 5 tomorrow",
            "what is my meeting room wifi password", "read my appointment letter", "what meetings did I have yesterday", "what meetings did I have last week",
            "what meetings do I have next month", "what meetings do I have in December", "what meetings do I have on the 5th", "any meetings on 30 feb",
            "when is my next meeting", "events near me", "any events in Pune this weekend", "schedule", "agenda for the board meeting", "open calendar"))
            assertNull(said, CalendarAsk.parse(said, sunday))
        // "next weekend" said on a Saturday is the one after, not today.
        assertEquals(CalendarAsk.Ask(LocalDate.of(2026, 12, 5), 2), CalendarAsk.parse("am I free next weekend", LocalDate.of(2026, 11, 28)))
        assertEquals(CalendarAsk.Ask(LocalDate.of(2026, 12, 5), 2), CalendarAsk.parse("any meetings this weekend", LocalDate.of(2026, 11, 30)))
    }
    @Test fun `changing the calendar or just mentioning a meeting is not a read`() {
        for (said in listOf("add a meeting tomorrow at 5", "schedule a meeting with Rahul", "cancel my meeting", "open my calendar", "remind me about the meeting",
            "I have a meeting at 5", "note that the meeting went well", "tell Rahul that the meeting is at 5", "how do I share a calendar", "what is a calendar"))
            assertNull(said, CalendarAsk.parse(said, sunday))
    }
    @Test fun `events are listed with their times, and an empty day says where it looked`() {
        val events = listOf(CalendarAsk.Event("Standup", at(sunday.plusDays(1), 10), at(sunday.plusDays(1), 10, 30), false),
            CalendarAsk.Event("Dentist", at(sunday.plusDays(1), 15), at(sunday.plusDays(1), 16), false))
        assertEquals("You have 2 things tomorrow.\n10:00 AM — Standup\n3:00 PM — Dentist",
            CalendarAsk.say(CalendarAsk.Ask(sunday.plusDays(1), 1), events, sunday, ist))
        assertEquals("Nothing is on your calendar today. (I looked in the calendars on this phone.)",
            CalendarAsk.say(CalendarAsk.Ask(sunday, 1), emptyList(), sunday, ist))
        val many = (1..15).map { CalendarAsk.Event("E$it", at(sunday, 8) + it * 60_000L, at(sunday, 9), false) }
        assertTrue(CalendarAsk.say(CalendarAsk.Ask(sunday, 1), many, sunday, ist).endsWith("…and 3 more."))
        assertTrue(CalendarAsk.spoken(CalendarAsk.say(CalendarAsk.Ask(sunday, 1), many, sunday, ist)).endsWith("The rest is on screen."))
    }
    @Test fun `an all-day event belongs to its own date only, in India and west of UTC`() {
        val utc = ZoneId.of("UTC")
        val monday = sunday.plusDays(1)
        val holiday = CalendarAsk.Event("Holiday", monday.atStartOfDay(utc).toInstant().toEpochMilli(), monday.plusDays(1).atStartOfDay(utc).toInstant().toEpochMilli(), true)
        val late = CalendarAsk.Event("Late call", at(monday, 23), at(monday, 23, 30), false)
        val rows = listOf(holiday, late)
        for (zone in listOf(ist, ZoneId.of("America/Los_Angeles"), utc)) {
            assertEquals("$zone monday", listOf("Holiday"), QuickAnswers.inWindow(rows, CalendarAsk.Ask(monday, 1), zone).filter { it.allDay }.map { it.title })
            assertTrue("$zone sunday", QuickAnswers.inWindow(rows, CalendarAsk.Ask(sunday, 1), zone).none { it.allDay })
            assertTrue("$zone tuesday", QuickAnswers.inWindow(rows, CalendarAsk.Ask(monday.plusDays(1), 1), zone).none { it.allDay })
        }
        assertEquals(listOf("Holiday", "Late call"), QuickAnswers.inWindow(rows, CalendarAsk.Ask(monday, 1), ist).map { it.title })
        assertTrue(CalendarAsk.say(CalendarAsk.Ask(sunday, 7), QuickAnswers.inWindow(rows, CalendarAsk.Ask(sunday, 7), ist), sunday, ist).contains("Mon 30 Nov, all day — Holiday"))
    }

    // ── The phone itself ──
    @Test fun `torch, alarm, timer, music, volume and call`() {
        val noon = LocalTime.of(12, 0)
        assertEquals(PhoneAsk.Ask.Torch(true), PhoneAsk.parse("turn on the flashlight", noon))
        assertEquals(PhoneAsk.Ask.Torch(false), PhoneAsk.parse("switch the torch off", noon))
        assertEquals(PhoneAsk.Ask.Alarm(6, 0, false, null), PhoneAsk.parse("set an alarm for 6 am", noon))
        assertEquals(PhoneAsk.Ask.Alarm(18, 30, false, null), PhoneAsk.parse("set an alarm for 6:30 pm", noon))
        assertEquals(PhoneAsk.Ask.Alarm(18, 0, true, null), PhoneAsk.parse("set an alarm for 6", noon))
        assertEquals(PhoneAsk.Ask.Alarm(6, 0, true, null), PhoneAsk.parse("wake me up at 6", LocalTime.of(22, 0)))
        assertEquals(PhoneAsk.Ask.Alarm(6, 0, true, null), PhoneAsk.parse("wake me up at 6", noon))
        assertEquals(PhoneAsk.Ask.Alarm(0, 15, false, null), PhoneAsk.parse("set alarm for 12:15 am", noon))
        assertEquals(PhoneAsk.Ask.Timer(600), PhoneAsk.parse("set a timer for 10 minutes", noon))
        assertEquals(PhoneAsk.Ask.Timer(5430), PhoneAsk.parse("timer for 1 hour 30 minutes and 30 seconds", noon))
        assertEquals(PhoneAsk.Ask.Timer(1800), PhoneAsk.parse("start a timer for half an hour", noon))
        assertEquals(PhoneAsk.Ask.Media("PLAY"), PhoneAsk.parse("play music", noon))
        assertEquals(PhoneAsk.Ask.Media("NEXT"), PhoneAsk.parse("next song", noon))
        assertEquals(PhoneAsk.Ask.Volume("UP"), PhoneAsk.parse("volume up", noon))
        assertEquals(PhoneAsk.Ask.Call("mom"), PhoneAsk.parse("call mom", noon))
        assertEquals(PhoneAsk.Ask.Call("Rahul Sharma"), PhoneAsk.parse("Call Rahul Sharma.", noon))
        assertEquals("6:05 AM", PhoneAsk.clock(6, 5)); assertEquals("12:00 PM", PhoneAsk.clock(12, 0))
        assertEquals("1 hour 30 minutes", PhoneAsk.length(5400))
    }
    @Test fun `review 14 - names that begin like other words are still people, and talk about phones is not a call`() {
        for (who in listOf("Himanshu", "Meera", "Usha", "Megha aunty", "Logan", "Anita", "Thea", "Onkar", "Ifran"))
            assertEquals(who, PhoneAsk.Ask.Call(who), PhoneAsk.parse("call $who"))
        for (said in listOf("phone battery draining fast", "phone case price", "ring size chart", "call of duty", "call Rahul later", "call mom tomorrow", "call mom at 5",
            "call center number", "dial tone", "mute the phone", "set an alarm for 7 for tomorrow", "set an alarm for 6 am for weekdays", "resume", "next"))
            assertNull(said, PhoneAsk.parse(said, LocalTime.of(12, 0)))
        assertEquals(PhoneAsk.Ask.Alarm(7, 0, false, "gym"), PhoneAsk.parse("set an alarm for 7 am called gym", LocalTime.of(12, 0)))
    }
    @Test fun `near misses are not phone actions`() {
        for (said in listOf("set an alarm for 25", "set an alarm for 6:75", "set an alarm for 13 pm", "timer for a while", "timer for 10 apples",
            "play despacito on youtube", "call it a day", "call me later", "call the police", "call back", "turn on the lights", "what is a torch",
            "remind me to call mom", "stop", "next", "set a timer"))
            assertNull(said, PhoneAsk.parse(said))
    }

    // ── Review 18 (30 Nov) ──────────────────────────────────────────────────────────────
    @Test fun `a remark about the weather is not a place lookup`() {
        val day = LocalDate.of(2026, 11, 30)
        listOf("nice weather today", "hot weather today", "bad weather", "lovely weather", "good weather", "mom loves this weather",
            "Rahul hates weather", "I hate this weather", "what is weather", "what is temperature", "what is a forecast",
            "forecast for Tesla", "forecast for gold", "every morning weather is so foggy").forEach {
            val got = WeatherAsk.parse(it, day)
            assertTrue("$it -> $got", got == null || got.place == null)
        }
        listOf("what's the weather like at home", "what's the weather like at work", "weather for mom", "check the temperature for fever",
            "temperature in celsius").forEach { assertNull(it, WeatherAsk.parse(it, day)?.place) }
    }
    @Test fun `hinglish day words are a day, never a place`() {
        val day = LocalDate.of(2026, 11, 30)
        listOf("kal ka weather" to 1, "aaj ka mausam" to 0, "kal ka mausam kaisa rahega" to 1, "parso ka mausam" to 2, "abhi ka weather" to 0).forEach { (said, offset) ->
            val got = WeatherAsk.parse(said, day)
            assertNotNull(said, got); assertNull(said, got!!.place); assertEquals(said, offset, got.dayOffset)
        }
        assertEquals("delhi", WeatherAsk.parse("delhi ka mausam", day)!!.place!!.lowercase())
        assertEquals("Mumbai", WeatherAsk.parse("Mumbai weather", day)!!.place)
        val t = WeatherAsk.parse("weather in new delhi tomorrow morning", day)!!
        assertEquals("new delhi", t.place); assertEquals(1, t.dayOffset)
        assertNotNull(WeatherAsk.parse("weather tomorrow morning", day))
        assertEquals("next Monday said on a Monday is a week away", 7, WeatherAsk.parse("will it rain next monday", day)!!.dayOffset)
    }
    @Test fun `indian names come from the phone's own table and look-alikes abroad are not picked`() {
        assertEquals("Bengaluru, Karnataka", WeatherReport.known("Bangalore")!!.label)
        assertEquals("Mumbai, Maharashtra", WeatherReport.known("bombay")!!.label)
        assertEquals("Panaji, Goa", WeatherReport.known("Goa")!!.label)
        assertEquals("Manali, Himachal Pradesh", WeatherReport.known("manali")!!.label)
        assertNull(WeatherReport.known("Nice"))
        // What the service really returns for "Goa" and "Dubai" (30 Nov 2026).
        val goa = WeatherReport.parsePlaces("""{"results":[{"name":"Genoa","latitude":44.4,"longitude":8.9,"country_code":"IT","feature_code":"PPLA","population":580097},
            {"name":"Goa","latitude":13.7,"longitude":123.5,"country_code":"PH","feature_code":"PPLA3","population":20936}]}""")
        assertEquals("never the look-alike", "Goa", WeatherReport.pickPlace(goa, "IN", "goa")!!.name)
        val dubai = WeatherReport.parsePlaces("""{"results":[{"name":"Dubai","latitude":25.1,"longitude":55.3,"country_code":"AE","feature_code":"PPLA","population":3790000},
            {"name":"Dubai","latitude":30.0,"longitude":100.0,"country_code":"CN","feature_code":"MT"},
            {"name":"Dubai","latitude":26.0,"longitude":80.0,"country_code":"IN","feature_code":"PPL","population":2139}]}""")
        assertEquals("the city, not a village of the same name at home", "AE", WeatherReport.pickPlace(dubai, "IN", "Dubai")!!.country)
        val mountain = WeatherReport.parsePlaces("""{"results":[{"name":"Chrome","latitude":-45.0,"longitude":168.0,"country_code":"NZ","feature_code":"MT"}]}""")
        assertNull(WeatherReport.pickPlace(mountain, "IN", "chrome"))
        val hyd = WeatherReport.parsePlaces("""{"results":[{"name":"Hyderābād","latitude":25.4,"longitude":68.4,"country_code":"PK","feature_code":"PPLA2","population":1921275},
            {"name":"Hyderabad","latitude":17.4,"longitude":78.5,"country_code":"IN","feature_code":"PPLA","population":6993262}]}""")
        assertEquals("IN", WeatherReport.pickPlace(hyd, "IN", "hyderabad")!!.country)
    }
    @Test fun `only a name changes the saved city`() {
        listOf("my city is beautiful", "my city is flooded", "my city is the best", "my city is not safe", "my city is too crowded", "my city is on fire",
            "use chrome for the weather", "use celsius for the weather", "use it").forEach { assertNull(it, WeatherAsk.homeCity(it)) }
        assertEquals("Pune", WeatherAsk.homeCity("use Pune for weather"))
        assertEquals("Pune", WeatherAsk.homeCity("my city is Pune"))
        assertEquals("New Delhi", WeatherAsk.homeCity("set my weather city to New Delhi"))
    }
    @Test fun `talk about calls is not a call, and names survive tidying`() {
        listOf("call recording", "call settings", "call quality is bad", "call drop issue", "call volume", "call barring", "call by value", "call stack",
            "call everyone", "call nobody", "call Rahul on WhatsApp", "call mom and dad", "call Rahul back", "call not Rahul but Priya").forEach {
            assertTrue(it, PhoneAsk.parse(it) !is PhoneAsk.Ask.Call)
        }
        assertEquals(PhoneAsk.Ask.Call("mom"), PhoneAsk.parse("call mom"))
        assertEquals("call Zara", com.unoone.agent.core.voice.SpokenCommand.clean("call Zara"))
        assertEquals("open Now", com.unoone.agent.core.voice.SpokenCommand.clean("open Now"))
        assertEquals("Zara ko call karo", com.unoone.agent.core.voice.SpokenCommand.clean("Zara ko call karo"))
        assertEquals("call mom", com.unoone.agent.core.voice.SpokenCommand.clean("call mom please"))
        assertEquals("open camera", com.unoone.agent.core.voice.SpokenCommand.clean("open camera now"))
    }
    @Test fun `a date read as next year says the year`() {
        val today = LocalDate.of(2026, 11, 30)
        assertTrue(CalendarAsk.dayLabel(LocalDate.of(2027, 11, 29), today).endsWith("2027"))
        assertTrue(!CalendarAsk.dayLabel(LocalDate.of(2026, 12, 5), today).contains("2026"))
    }

    // ── Review 19 ───────────────────────────────────────────────────────────────────────
    @Test fun `a word in front of weather is a place only when it is a city the phone knows`() {
        val day = LocalDate.of(2026, 11, 30)
        listOf("winter weather", "holiday weather", "summer weather", "garmi ka mausam", "wedding weather", "sardi ka mausam", "beach weather",
            "picnic weather", "barish ka mausam", "shaadi ka mausam", "weather in december", "pm weather", "am pune weather").forEach {
            val got = WeatherAsk.parse(it, day)
            assertTrue("$it -> $got", got == null || got.place == null || got.place.equals("pune", true))
        }
        assertEquals("London", WeatherAsk.parse("London weather", day)!!.place)
        assertEquals("New York", WeatherAsk.parse("weather in New York", day)!!.place)
        listOf("my city is boring", "my city is growing", "my city is far", "use accuweather for the weather").forEach { assertNull(it, WeatherAsk.homeCity(it)) }
    }
    @Test fun `a home town of unknown size is not lost to a small namesake abroad`() {
        val rampur = WeatherReport.parsePlaces("""{"results":[{"name":"Rampur","latitude":28.8,"longitude":79.0,"country_code":"IN","feature_code":"PPL"},
            {"name":"Rampur","latitude":36.0,"longitude":-80.0,"country_code":"US","feature_code":"PPL","population":40}]}""")
        assertEquals("IN", WeatherReport.pickPlace(rampur, "IN", "Rampur")!!.country)
        val district = WeatherReport.parsePlaces("""{"results":[{"name":"Wedding","latitude":52.5,"longitude":13.4,"country_code":"DE","feature_code":"PPLX","population":86000}]}""")
        assertNull("a district of a city is not a town", WeatherReport.pickPlace(district, "IN", "wedding"))
    }
}
