package com.unoone.agent.execution

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import com.unoone.agent.accessibilitycontrol.AccessibilityControl
import com.unoone.agent.core.model.CanonicalToolRegistry
import com.unoone.agent.core.model.Result
import com.unoone.agent.core.model.ToolCall
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.phonecontrol.CalendarControl
import com.unoone.agent.phonecontrol.LaunchAttempt
import com.unoone.agent.phonecontrol.OcrControl
import com.unoone.agent.phonecontrol.PhoneControl
import com.unoone.agent.privacy.OfflineOnly
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.NoteEntity
import com.unoone.agent.task.NativeTaskFixture
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** Complements ActionExecutorToolCoverageTest. Tests the executor contract, not handset behavior. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = android.app.Application::class)
class ActionExecutorToolOutcomeTest {
    private lateinit var fixture: NativeTaskFixture
    private lateinit var db: UnoOneDatabase
    private lateinit var executor: ActionExecutor
    private lateinit var phone: PhoneControl
    private lateinit var ui: AccessibilityControl
    private val queries = mutableListOf<Pair<Long, Long>>()
    private var wasEnabled = false
    private var wasOffline = false

    @Before fun setUp() {
        fixture = NativeTaskFixture()
        // Force an absent network service, not the separate Offline Only policy gate.
        val context = object : ContextWrapper(fixture.context) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.CONNECTIVITY_SERVICE) null else super.getSystemService(name)
        }
        wasEnabled = AgentRuntimeGate.isEnabled()
        wasOffline = OfflineOnly.isOn(context)
        AgentRuntimeGate.setEnabled(true)
        OfflineOnly.set(context, false)
        db = Room.inMemoryDatabaseBuilder(context, UnoOneDatabase::class.java).allowMainThreadQueries().build()
        phone = mock()
        ui = mock()
        executor = ActionExecutor(context, db.noteDao(), db.skillDao(), db.memoryDao(), db.actionLogDao(),
            phone, OcrControl(context), ui,
            calendarAdapter = CalendarAdapter { start, end ->
                queries += start to end
                Result.Success(listOf(CalendarControl.CalendarEvent("Busy", ms("15:15"), ms("15:45"), "")))
            }, calendarDayClock = Clock.fixed(Instant.parse("2031-07-22T12:00:00Z"), ZoneOffset.UTC))
    }

    @After fun tearDown() {
        AgentRuntimeGate.setEnabled(wasEnabled)
        OfflineOnly.set(fixture.context, wasOffline)
        fixture.close()
        if (::db.isInitialized) db.close()
    }

    @Test fun namedContractsMatchRegistryExactlyOnce() {
        val tools = ActionExecutorToolOutcomeTest::class.java.declaredMethods
            .filter { it.isAnnotationPresent(Test::class.java) && "__" in it.name }
            .map { it.name.substringBefore("__") }
        assertEquals(CanonicalToolRegistry.names, tools.toSet())
        assertEquals(tools.size, tools.distinct().size)
    }

    private fun call(tool: String, args: JsonObjectBuilder.() -> Unit = {}): Result<String> = runBlocking {
        val request = ToolCall(tool, buildJsonObject(args))
        fixture.tool(request) { executor.executeTool(request) }
    }

    private fun success(result: Result<String>): String = when (result) {
        is Result.Success -> result.data
        is Result.Error -> throw AssertionError("Expected success, got $result")
    }

    private fun seed() = runBlocking {
        db.noteDao().insert(NoteEntity(title = "Alpha", content = "Plan"))
        db.noteDao().insert(NoteEntity(title = "Beta", content = "Review"))
    }
    private fun notes() = runBlocking { db.noteDao().allOnce() }
    private fun ms(time: String) = Instant.parse("2031-07-22T${time}:00Z").toEpochMilli()
    private fun foreground(pkg: String) {
        whenever(ui.isServiceEnabled()).thenReturn(true)
        whenever(ui.observeForegroundPackage()).thenReturn(pkg)
    }

    // Room: exact receipt and stored content.
    @Test fun create_note__persistsContent() {
        assertEquals(Result.Success("Note 'Alpha' saved."), call("create_note") {
            put("title", "Alpha"); put("content", "Plan"); put("tags", "work")
        })
        val row = notes().single()
        assertEquals(listOf("Alpha", "Plan", "work"), listOf(row.title, row.content, row.tags))
    }

    // Room: only the matching title and body are returned.
    @Test fun search_notes__filtersByContent() {
        seed()
        assertEquals(Result.Success("'Beta': Review"), call("search_notes") { put("query", "Review") })
    }

    // Room: one deletion, unrelated row survives.
    @Test fun delete_notes__keepsOtherRows() {
        seed()
        assertEquals(Result.Success("Deleted 1 note(s) matching 'Alpha'."), call("delete_notes") { put("query", "Alpha") })
        assertEquals("Beta", notes().single().title)
    }

    // Room: both seeded rows deleted and counted.
    @Test fun delete_all_notes__clearsRows() {
        seed()
        assertEquals(Result.Success("Deleted all notes (2)."), call("delete_all_notes"))
        assertTrue(notes().isEmpty())
    }

    // Room and host cache: staged JSON contains both titles.
    @Test fun export_data__stagesJsonInternally() {
        seed()
        val receipt = success(call("export_data"))
        assertTrue(receipt.startsWith("Exported to "))
        val file = File(receipt.removePrefix("Exported to "))
        assertEquals(File(fixture.context.cacheDir, "plaintext-export-staging").canonicalFile, file.canonicalFile.parentFile)
        try {
            val json = Json.parseToJsonElement(file.readText()).jsonObject
            assertEquals("UnoOne", json.getValue("app").jsonPrimitive.content)
            assertEquals(listOf("Alpha", "Beta"), json.getValue("notes").jsonArray.map {
                it.jsonObject.getValue("title").jsonPrimitive.content
            }.sorted())
        } finally { file.delete() }
    }

    // Local summarizer: exact highest-scoring source sentence.
    @Test fun summarize_text__extractsLead() {
        val lead = "Several engineers completed detailed architecture reviews today."
        assertEquals(Result.Success(lead), call("summarize_text") {
            put("text", "$lead We did it in the blue room. It was a day in the sun.")
        })
    }

    // Response payload preserved, not synthesized speech.
    @Test fun speak_response__returnsExactText() {
        assertEquals(Result.Success("Ready now."), call("speak_response") { put("text", "Ready now.") })
    }

    // Valid steps reach the missing-module refusal.
    @Test fun create_skill__noModuleNoDeployment() {
        assertEquals(Result.Error("Skills module not available"), call("create_skill") {
            put("name", "Plan"); put("steps", buildJsonArray { add("Review notes") })
        })
    }

    // Fake recorder receives duration; Room stores trimmed, tagged transcript.
    @Test fun voice_recording__savesTranscript() {
        val durations = mutableListOf<Int>()
        executor._recordVoiceNote = { durations += it; Result.Success("  Follow up  ") }
        assertEquals(Result.Success("Voice memo saved: Follow up"), call("voice_recording") { put("duration_seconds", 3) })
        assertEquals(listOf(3), durations)
        val row = notes().single()
        assertEquals(listOf("Follow up", "Follow up", "voice"), listOf(row.title, row.content, row.tags))
    }

    // Picker callback receives normalized format once.
    @Test fun prepare_document_fill__normalizesDocx() {
        val formats = mutableListOf<String>()
        executor._prepareDocumentFill = { formats += it }
        assertEquals(Result.Success("Opening the offline DOCX document picker."), call("prepare_document_fill") { put("format", "DOCX") })
        assertEquals(listOf("docx"), formats)
    }

    // No connectivity: search-specific refusal, no phone call or saved note.
    @Test fun web_search__offlineRefusal() {
        assertEquals(Result.Error("Offline — web search is unavailable. Connect to the internet and try again."),
            call("web_search") { put("query", "weather") })
        verifyNoInteractions(phone)
        assertTrue(notes().isEmpty())
    }

    // No connectivity: research refuses honestly and bridges to the universal local-app lane.
    @Test fun web_research__offlineRefusal() {
        assertEquals(Result.Error("I am offline, so I could not look that up. Connect to the internet and ask me again — or, right now, anything you have installed opens by name: just say \"open <app>\"."),
            call("web_research") { put("query", "weather") })
        verifyNoInteractions(phone)
        assertTrue(notes().isEmpty())
    }

    // Mock launch accepted but Accessibility off: no false foreground success.
    @Test fun open_chrome__unverifiedWithoutAccessibility() {
        whenever(phone.openChrome()).thenReturn(Result.Success(LaunchAttempt("com.android.chrome")))
        assertEquals(Result.Error("Chrome launch was requested, but UnoOne cannot verify it because Accessibility " +
            "access is off. Enable UnoOne Accessibility in Android Settings and try again."), call("open_chrome"))
        verify(phone).openChrome()
    }

    // Mock launch uses the package resolved from the friendly name.
    @Test fun open_app__resolvesGmail() {
        whenever(phone.openApp("com.google.android.gm")).thenReturn(Result.Success(LaunchAttempt("com.google.android.gm")))
        foreground("com.google.android.gm")
        assertEquals(Result.Success("Opened Gmail."), call("open_app") { put("app_name", "Gmail") })
        verify(phone).openApp("com.google.android.gm")
        verify(ui).observeForegroundPackage()
    }

    // Benign HTTPS URL reaches the mock phone unchanged.
    @Test fun open_url__passesHttpsUrl() {
        val url = "https://example.com/docs"
        whenever(phone.openUrl(url)).thenReturn(Result.Success(Unit))
        assertEquals(Result.Success("I asked the browser to open the link. Page loading is unverified."), call("open_url") { put("url", url) })
        verify(phone).openUrl(url)
    }

    // Mock camera failure propagated without claiming activation.
    @Test fun open_camera__propagatesRefusal() {
        whenever(phone.openCamera()).thenReturn(Result.Error("Cannot open camera"))
        assertEquals(Result.Error("Cannot open camera"), call("open_camera"))
        verify(phone).openCamera()
    }

    // Mock dialer receives number; no other phone call.
    @Test fun open_dialer__requestsDialerOnly() {
        whenever(phone.openDialer("2025550100")).thenReturn(Result.Success(Unit))
        assertEquals(Result.Success("Dialer requested. Check the number before calling."), call("open_dialer") { put("number", "2025550100") })
        verify(phone).openDialer("2025550100")
        verifyNoMoreInteractions(phone)
    }

    // Mock share sheet receives exact plain text.
    @Test fun share_text__passesTextToChooser() {
        whenever(phone.shareText("Lunch tomorrow")).thenReturn(Result.Success(Unit))
        assertEquals(Result.Success("Sharing menu requested. Nothing has been shared by UnoOne."), call("share_text") { put("text", "Lunch tomorrow") })
        verify(phone).shareText("Lunch tomorrow")
    }

    // Mock draft receives all fields; receipt instructs manual send.
    @Test fun draft_email__reviewRequired() {
        whenever(phone.draftEmail("a@example.com", "Plan", "Review")).thenReturn(Result.Success(LaunchAttempt("mail")))
        foreground("mail")
        assertEquals(Result.Success("Email app is in front. Check the draft and recipient before pressing Send."), call("draft_email") {
            put("to", "a@example.com"); put("subject", "Plan"); put("body", "Review")
        })
        verify(phone).draftEmail("a@example.com", "Plan", "Review")
        verifyNoMoreInteractions(phone)
    }

    // Legacy incomplete number refused before calling phone.
    @Test fun send_whatsapp__rejectsShortNumber() {
        assertEquals(Result.Error("Use a full WhatsApp number with country code."), call("send_whatsapp") {
            put("number", "123"); put("message", "Hello")
        })
        verifyNoInteractions(phone)
    }

    // Mock lookup returns one resolved number without messaging.
    @Test fun resolve_contact__returnsResolvedNumber() {
        whenever(phone.resolveContactName("Pat")).thenReturn(Result.Success("+12025550100"))
        assertEquals(Result.Success("+12025550100"), call("resolve_contact") { put("query", "Pat") })
        verify(phone).resolveContactName("Pat")
        verifyNoMoreInteractions(phone)
    }

    // Mock ambiguous lookup aborts before opening a draft.
    @Test fun draft_whatsapp_message__stopsOnAmbiguity() {
        val ambiguity = Result.Error("Ambiguous contact. Review and choose the exact recipient manually.")
        whenever(phone.resolveContactName("Pat")).thenReturn(ambiguity)
        assertEquals(ambiguity, call("draft_whatsapp_message") { put("contact_name", "Pat"); put("message", "Hello") })
        verify(phone).resolveContactName("Pat")
        verifyNoMoreInteractions(phone)
    }

    // Mock lookup then draft only; explicit no-send receipt.
    @Test fun send_prepared_whatsapp__draftOnly() {
        whenever(phone.resolveContactName("Pat")).thenReturn(Result.Success("+12025550100"))
        whenever(phone.sendWhatsAppMessage("+12025550100", "Hello")).thenReturn(Result.Success(LaunchAttempt("com.whatsapp")))
        foreground("com.whatsapp")
        assertEquals(Result.Success("WhatsApp is in front. Check the recipient and text. UnoOne did not press Send."),
            call("send_prepared_whatsapp") { put("contact_name", "Pat"); put("message", "Hello") })
        verify(phone).resolveContactName("Pat")
        verify(phone).sendWhatsAppMessage("+12025550100", "Hello")
        verifyNoMoreInteractions(phone)
    }

    // Fixed UTC clock and fake provider: one scoped event, exact day bounds.
    @Test fun check_calendar__queriesLocalDay() {
        val report = success(call("check_calendar"))
        assertTrue(report, report.startsWith("1 event(s) returned by the permitted local calendar provider for today (2031-07-22)"))
        assertTrue(report, report.endsWith("Other calendars may not be included."))
        assertEquals(listOf(ms("00:00") to Instant.parse("2031-07-23T00:00:00Z").toEpochMilli()), queries)
    }

    // Fake provider queried for requested hour; named overlap reported.
    @Test fun check_calendar_conflict__findsBusyInterval() {
        val report = success(call("check_calendar_conflict") {
            put("start_time", "2031-07-22T15:00:00Z"); put("end_time", "2031-07-22T16:00:00Z")
        })
        assertEquals(listOf(ms("15:00") to ms("16:00")), queries)
        assertTrue(report, report.startsWith("Found 1 conflict(s) for "))
        assertTrue(report, report.endsWith("Busy at 2031-07-22T15:15Z"))
    }

    // Mock foreground match required by test before accepting calendar receipt.
    @Test fun open_calendar__observesForeground() {
        whenever(phone.openCalendar()).thenReturn(Result.Success(LaunchAttempt("calendar")))
        foreground("calendar")
        assertEquals(Result.Success("Calendar opened."), call("open_calendar"))
        verify(phone).openCalendar()
        verify(ui).observeForegroundPackage()
    }

    // Missing endpoints require user input, no launch.
    @Test fun open_calendar_insert__refusesMissingTimes() {
        assertEquals(Result.Error("Action failed: NEEDS_USER: Calendar interval unresolved: Both start and end are required. Supply exact start/end and timezone."),
            call("open_calendar_insert") { put("title", "Plan") })
        verifyNoInteractions(phone)
    }

    // Mock insert gets exact milliseconds; draft-only receipt, no conflict read.
    @Test fun create_calendar_event__reviewOnly() {
        whenever(phone.openCalendarInsert("Plan", ms("15:00"), ms("16:00"))).thenReturn(Result.Success(LaunchAttempt("calendar")))
        foreground("calendar")
        val report = success(call("create_calendar_event") {
            put("title", "Plan"); put("start_time", "2031-07-22T15:00:00Z"); put("end_time", "2031-07-22T16:00:00Z")
        })
        assertTrue(report, report.startsWith("ACTION_VERIFIED: Calendar is in front. I requested a draft for 'Plan'"))
        assertTrue(report, report.endsWith("Review and save manually; no event persistence or invitation delivery was verified."))
        verify(phone).openCalendarInsert("Plan", ms("15:00"), ms("16:00"))
        verifyNoMoreInteractions(phone)
        assertTrue(queries.isEmpty())
    }

    // Legacy navigation selects mock scroll-up, not down.
    @Test fun system_control__routesScrollUp() {
        whenever(ui.scrollUp()).thenReturn(Result.Success(Unit))
        assertEquals(Result.Success("Scroll up requested; result unverified."), call("system_control") { put("action", "scroll_up") })
        verify(ui).scrollUp()
    }

    // Mock home dispatch leaves outcome unverified.
    @Test fun go_home__dispatchOnly() {
        whenever(ui.goHome()).thenReturn(Result.Success(Unit))
        assertEquals(Result.Success("Home dispatch requested; foreground outcome unverified."), call("go_home"))
        verify(ui).goHome()
    }

    // Mock back failure must not become success.
    @Test fun go_back__propagatesFailure() {
        whenever(ui.goBack()).thenReturn(Result.Error("Could not go back"))
        assertEquals(Result.Error("Could not go back"), call("go_back"))
        verify(ui).goBack()
    }

    // Mock notifications dispatch leaves outcome unverified.
    @Test fun open_notifications__dispatchOnly() {
        whenever(ui.openNotifications()).thenReturn(Result.Success(Unit))
        assertEquals(Result.Success("Notifications dispatch requested; foreground outcome unverified."), call("open_notifications"))
        verify(ui).openNotifications()
    }

    // Mock recents dispatch leaves outcome unverified.
    @Test fun open_recents__dispatchOnly() {
        whenever(ui.openRecents()).thenReturn(Result.Success(Unit))
        assertEquals(Result.Success("Recents dispatch requested; foreground outcome unverified."), call("open_recents"))
        verify(ui).openRecents()
    }

    // Atomic vertical scroll selects mock scroll-down.
    @Test fun scroll__routesDown() {
        whenever(ui.scrollDown()).thenReturn(Result.Success(Unit))
        assertEquals(Result.Success("Scroll down requested; result unverified."), call("scroll") { put("direction", "down") })
        verify(ui).scrollDown()
    }

    // The shared readIdentity checkNotNull currently surfaces Kotlin's default error via executeValidatedTool.
    // Deliberately pin this specific failure rather than accept arbitrary exceptions as safe refusals.
    private fun noIdentity(result: Result<String>) {
        assertNull(com.unoone.agent.accessibilitycontrol.UnoOneAccessibilityService.getInstance())
        assertEquals(Result.Error("Action failed: Screen access is unavailable. Check UnoOne Accessibility in phone settings or use Read screen."), result)
    }

    // No live accessibility service: shared read identity fails before text.
    @Test fun read_screen__noServiceNoText() {
        noIdentity(call("read_screen"))
    }

    // No live accessibility service: shared read identity fails before OCR.
    @Test fun ocr_screen__noServiceNoOcr() {
        noIdentity(call("ocr_screen"))
    }

    // No live accessibility service: shared read identity fails; no vision callback.
    @Test fun describe_scene__noServiceNoDescription() {
        executor._describeSceneWithVision = { _, _ -> throw AssertionError("Unexpected vision request") }
        noIdentity(call("describe_scene") { put("aspect", "buttons") })
    }

    private fun manualHandover(result: Result<String>) {
        assertEquals(Result.Error("Manual handover required: legacy node IDs have no current snapshot, package, " +
            "semantic or review binding. Use the grounded device action route."), result)
        verifyNoInteractions(ui, phone)
    }

    // Validator only: exact handover, no UI interaction.
    @Test fun click_accessibility_node__requiresHandover() {
        manualHandover(call("click_accessibility_node") { put("node_id", "legacy") })
    }

    // Validator only: exact handover, no UI interaction.
    @Test fun type_into_accessibility_node__requiresHandover() {
        manualHandover(call("type_into_accessibility_node") { put("node_id", "legacy"); put("text", "test") })
    }

    // Validator only: exact handover, no UI interaction.
    @Test fun long_press_accessibility_node__requiresHandover() {
        manualHandover(call("long_press_accessibility_node") { put("node_id", "legacy") })
    }
}
