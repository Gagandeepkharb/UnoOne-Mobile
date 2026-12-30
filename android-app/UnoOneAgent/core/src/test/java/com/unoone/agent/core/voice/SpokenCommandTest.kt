package com.unoone.agent.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenCommandTest {
    private val apps = listOf("WhatsApp" to "com.whatsapp", "YouTube" to "com.google.android.youtube", "Camera" to "com.android.camera",
        "Calendar" to "com.xiaomi.calendar", "Calendar" to "com.google.android.calendar", "Chrome" to "com.android.chrome", "Maps" to "com.google.android.apps.maps",
        "Settings" to "com.android.settings", "Gallery" to "com.miui.gallery", "Play Store" to "com.android.vending", "Instagram" to "com.instagram.android",
        "Amazon" to "in.amazon.mShop.android.shopping", "Mi Home" to "com.xiaomi.smarthome", "Amazon Music" to "com.amazon.mp3", "Notes" to "com.miui.notes")
        .map { SpokenCommand.App(it.second, it.first) }
    private fun pkg(name: String) = (SpokenCommand.find(name, apps) as? SpokenCommand.Found.One)?.app?.packageName

    @Test fun `the recogniser's full stop, politeness and the wake word are removed`() {
        assertEquals("Open WhatsApp", SpokenCommand.clean("Open WhatsApp."))
        assertEquals("open YouTube", SpokenCommand.clean("Please open YouTube."))
        assertEquals("open YouTube", SpokenCommand.clean("Can you please open YouTube?"))
        assertEquals("open WhatsApp", SpokenCommand.clean("open WhatsApp for me, please"))
        assertEquals("open Insta", SpokenCommand.clean("Hey UnoOne, open Insta"))
        assertEquals("what's the weather", SpokenCommand.clean("What's the weather?").lowercase())
    }
    @Test fun `a quoted exact value is left exactly as spoken`() {
        val exact = "type \"please wait.\" into \"Message\" in WhatsApp"
        assertEquals(exact, SpokenCommand.clean(exact))
    }
    @Test fun `everyday words for the fixed device actions`() {
        assertEquals("open camera", SpokenCommand.clean("Take a photo."))
        assertEquals("read screen", SpokenCommand.clean("Read the screen"))
        assertEquals("read screen", SpokenCommand.clean("What's on my screen?"))
        assertEquals("go home", SpokenCommand.clean("Go to the home screen."))
        assertEquals("go back", SpokenCommand.clean("Go back."))
        // One bare word is not turned into an action.
        assertEquals("Home", SpokenCommand.clean("Home")); assertEquals("Back", SpokenCommand.clean("Back"))
    }
    @Test fun `what is passed on keeps every word - only the wake word and the closing full stop go`() {
        assertEquals("draft WhatsApp to mom saying call me now", SpokenCommand.light("draft WhatsApp to mom saying call me now."))
        assertEquals("note that the plumber is coming now", SpokenCommand.light("Hey UnoOne, note that the plumber is coming now."))
        assertEquals("Can you confirm?", SpokenCommand.light("Can you confirm?"))
        assertEquals("Would you rather be rich or famous?", SpokenCommand.light("Would you rather be rich or famous?"))
        assertEquals("is the plumber coming?", SpokenCommand.light("is the plumber coming?"))
        assertEquals("please send the report, thanks", SpokenCommand.light("please send the report, thanks."))
    }
    @Test fun `a condition, a choice or X in Y is not a plain open`() {
        for (said in listOf("open camera unless it's dark", "open instagram if mom calls", "open whatsapp or telegram", "open youtube in chrome",
            "open settings to change wifi", "open maps without sound", "start recording when I say go", "use owl to open settings", "open gmail with chrome"))
            assertNull(said, SpokenCommand.openAsk(said))
    }
    @Test fun `open asks - sure for open and launch, loose for start and show`() {
        assertEquals(SpokenCommand.OpenAsk("camera", true), SpokenCommand.openAsk("open the camera"))
        assertEquals(SpokenCommand.OpenAsk("Mi Home", true), SpokenCommand.openAsk("open the Mi Home app"))
        assertEquals(SpokenCommand.OpenAsk("YouTube", false), SpokenCommand.openAsk("start YouTube"))
        assertEquals(SpokenCommand.OpenAsk("YouTube", true), SpokenCommand.openAsk("YouTube kholo"))
        assertNull(SpokenCommand.openAsk("open WhatsApp and message Rahul"))
        assertNull(SpokenCommand.openAsk("open wikipedia.org"))
        assertNull(SpokenCommand.openAsk("what is the weather"))
    }
    @Test fun `the app a spoken name means`() {
        assertEquals("com.whatsapp", pkg("what's app"))
        assertEquals("com.whatsapp", pkg("WhatsApp."))
        assertEquals("com.google.android.youtube", pkg("you tube"))
        assertEquals("com.google.android.apps.maps", pkg("google maps"))
        assertEquals("com.instagram.android", pkg("insta"))
        assertEquals("com.instagram.android", pkg("instagrm"))
        assertEquals("com.xiaomi.smarthome", pkg("mi home"))
        assertEquals("com.google.android.youtube", pkg("YouTube"))
        assertEquals("in.amazon.mShop.android.shopping", pkg("amazon"))
        assertEquals("com.android.vending", pkg("playstore"))
        assertEquals("com.miui.notes", pkg("notes"))
    }
    @Test fun `two apps with one name are reported as several, never guessed here`() {
        val found = SpokenCommand.find("calendar", apps)
        assertTrue(found is SpokenCommand.Found.Several && found.apps.size == 2)
    }
    @Test fun `a loose name that fits two apps is not found - never a pick`() {
        val two = apps + listOf(SpokenCommand.App("com.hdfc.bank", "HDFC Bank"), SpokenCommand.App("com.kotak.bank", "Kotak Bank"),
            SpokenCommand.App("com.google.play.games", "Play Games"), SpokenCommand.App("com.google.home", "Google Home"), SpokenCommand.App("com.mi.store", "Mi Store"))
        // 2026-12-20 owner closest-match law: genuine equal ties still fail closed, while a
        // strongest single prefix match ("whatsapp business" → WhatsApp) launches the closest.
        for (said in listOf("bank", "play", "home", "store", "amazon prime"))
            assertEquals(said, SpokenCommand.Found.None, SpokenCommand.find(said, two))
        assertEquals("com.whatsapp", (SpokenCommand.find("whatsapp business", two) as SpokenCommand.Found.One).app.packageName)
        // A name that fits exactly one still works.
        assertEquals("com.hdfc.bank", (SpokenCommand.find("hdfc", two) as SpokenCommand.Found.One).app.packageName)
    }
    @Test fun `an app that is not installed is not found, and a short sound matches nothing`() {
        assertEquals(SpokenCommand.Found.None, SpokenCommand.find("snapchat", apps))
        assertEquals(SpokenCommand.Found.None, SpokenCommand.find("ma", apps))
        assertEquals(SpokenCommand.Found.None, SpokenCommand.find("", apps))
    }
    @Test fun `refusals are said in plain words`() {
        // 2026-12-19 unification: the bounded-grammar refusal is gone (unmatched phrasings enter
        // the standard pipeline); what remains are the honest ambiguity/hazard wordings.
        assertEquals("anything else", SpokenCommand.plain("anything else"))
        assertTrue(SpokenCommand.plain("Protected credentials; do it manually").contains("passwords, payments, deleting or final sends"))
        assertTrue(!SpokenCommand.plain("Installed app is unavailable or unresolved").contains("unresolved"))
    }
    @Test fun `tidied sentences pass the device grammar that refused them before`() {
        // The old matching: the exact name under the icon, or the package, and nothing else.
        val resolver = VoiceAppResolver { n -> apps.singleOrNull { it.label.equals(n, true) || it.packageName == n }
            ?.let { AppResolution.Resolved(AppChoice(it.packageName, n)) } ?: AppResolution.Unavailable }
        val env = VoiceRouteEnvironment(true, 1L, 100L)
        for (heard in listOf("Open WhatsApp.", "Please open YouTube.", "Open the camera.", "Open Instagram.", "Launch Chrome.")) {
            // Durable invariant: the RAW form never executes — polite-prefixed raw unifies into
            // the standard pipeline (2026-12-19 owner harness), matched-but-unresolved raw still
            // clarifies honestly. The RUNTIME tidies before the grammar (coordinator), and the
            // tidied + resolved form routes natively (asserted last).
            val before = VoiceRouteCompiler.route(VoiceIngress("r", heard, 1L, 0L, null, null), env, resolver)
            assertTrue("$heard must not execute raw",
                before is VoiceRoute.Clarify || before is VoiceRoute.Standard)
            val tidy = SpokenCommand.clean(heard)
            val app = pkg(SpokenCommand.openAsk(tidy)!!.name)!!
            val after = VoiceRouteCompiler.route(VoiceIngress("r", "open \"$app\"", 1L, 0L, null, null), env, resolver)
            assertTrue("$heard opens now", after is VoiceRoute.Native && after.purpose.steps.single().app?.packageName == app)
        }
    }
}
