package com.unoone.agent.mail

import com.unoone.agent.life.Keeper
import com.unoone.agent.life.MyDayIntent
import com.unoone.agent.life.ReplyLane
import com.unoone.agent.life.StandingOrder
import com.unoone.agent.life.TaughtPhrases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.concurrent.thread

/**
 * Mail desk (2026-11-30). The reader is tested against a small mail server run inside the test:
 * it speaks the same text protocol, so what UnoOne sends and how it reads the replies is checked
 * line by line. No real mail service is contacted.
 */
class MailDeskTest {
    private val today = LocalDate.of(2026, 11, 30)
    private val zone = ZoneId.of("Asia/Kolkata")

    /** A scripted server: for each command UnoOne sends (by its first words) the lines to answer with. Records every command. */
    private class Server(private val answers: (String) -> List<String>) {
        val heard = ArrayList<String>()
        private val socket = ServerSocket(0)
        val port: Int get() = socket.localPort
        private val worker = thread(isDaemon = true) {
            try {
                socket.accept().use { client ->
                    val input = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                    val output = client.getOutputStream()
                    fun send(s: String) { output.write(s.toByteArray(Charsets.ISO_8859_1)); output.flush() }
                    send("* OK test server ready\r\n")
                    while (true) {
                        val line = input.readLine() ?: break
                        synchronized(heard) { heard.add(line) }
                        val tag = line.substringBefore(' ')
                        val command = line.substringAfter(' ')
                        answers(command).forEach { send(it.replace("TAG", tag)) }
                        if (command.startsWith("LOGOUT")) break
                    }
                }
            } catch (_: Exception) { }
        }
        fun close() { try { socket.close() } catch (_: Exception) { }; worker.join(2_000) }
    }

    private fun fetchLine(n: Int, uid: Int, flags: String, date: String, headers: String, uidLast: Boolean = false): String {
        val bytes = headers.toByteArray(Charsets.ISO_8859_1).size
        return if (uidLast) "* $n FETCH (FLAGS ($flags) INTERNALDATE \"$date\" BODY[HEADER.FIELDS (FROM SUBJECT)] {$bytes}\r\n$headers UID $uid)\r\n"
        else "* $n FETCH (UID $uid FLAGS ($flags) INTERNALDATE \"$date\" BODY[HEADER.FIELDS (FROM SUBJECT)] {$bytes}\r\n$headers)\r\n"
    }

    private val inbox = listOf(
        fetchLine(1, 101, "\\Seen", "28-Nov-2026 09:15:00 +0530", "From: Rahul Mehta <rahul@example.com>\r\nSubject: Lunch on Friday?\r\n\r\n"),
        fetchLine(2, 102, "", "29-Nov-2026 18:40:00 +0530", "From: \"HDFC Bank\" <alerts@hdfcbank.net>\r\nSubject: Your OTP is 482913 for the\r\n transaction\r\n\r\n"),
        fetchLine(3, 103, "", "30-Nov-2026 07:05:00 +0530",
            "From: =?UTF-8?B?4KSq4KWN4KSw4KS/4KSv4KS+?= <priya@example.com>\r\nSubject: =?UTF-8?Q?Invoice_due_=E2=82=B9500?=\r\n\r\n", uidLast = true),
        fetchLine(4, 104, "", "30-Nov-2026 08:00:00 +0530", "From: Deals <no-reply@shop.example>\r\nSubject: 50% off today\r\n\r\n"),
    )

    private fun good(command: String): List<String> = when {
        command.startsWith("LOGIN") -> listOf("TAG OK LOGIN completed\r\n")
        command.startsWith("EXAMINE") -> listOf("* 4 EXISTS\r\n", "* OK [READ-ONLY]\r\n", "TAG OK [READ-ONLY] EXAMINE completed\r\n")
        command.startsWith("UID SEARCH") -> listOf("* SEARCH 101 102 103 104\r\n", "TAG OK SEARCH completed\r\n")
        command.startsWith("UID FETCH") -> inbox + "TAG OK FETCH completed\r\n"
        else -> listOf("* BYE\r\n", "TAG OK bye\r\n")
    }

    private fun read(server: Server, password: String = "abcd efgh ijkl mnop") =
        MailReader.read("127.0.0.1", server.port, "me@gmail.com", password, sinceDays = 3, today = today, connector = { host, port -> Socket(host, port) })

    @Test
    fun `the inbox is read, read-only, and only what was asked for is requested`() {
        val server = Server(::good)
        val result = read(server) as MailReader.Result.Read
        server.close()
        assertEquals(listOf(104L, 103L, 102L, 101L), result.items.map { it.uid })
        assertFalse(result.capped)
        val rahul = result.items.single { it.uid == 101L }
        assertEquals("Rahul Mehta", rahul.fromName); assertEquals("rahul@example.com", rahul.fromAddress)
        assertEquals("Lunch on Friday?", rahul.subject); assertFalse(rahul.unread)
        assertEquals(LocalDateTime.of(2026, 11, 28, 9, 15), java.time.Instant.ofEpochMilli(rahul.at).atZone(zone).toLocalDateTime())
        val priya = result.items.single { it.uid == 103L }
        assertEquals("a name in Hindi is unwrapped", "प्रिया", priya.fromName)
        assertEquals("Invoice due ₹500", priya.subject); assertTrue(priya.unread)
        assertEquals("a subject folded over two lines is joined", "Your OTP is 482913 for the transaction", result.items.single { it.uid == 102L }.subject)
        // Exactly what left the phone, in order.
        val sent = server.heard.map { it.substringAfter(' ') }
        assertEquals("LOGIN \"me@gmail.com\" \"abcd efgh ijkl mnop\"", sent[0])
        assertEquals("the mailbox is opened read-only", "EXAMINE INBOX", sent[1])
        assertEquals("UID SEARCH SINCE 27-Nov-2026", sent[2])
        assertEquals("UID FETCH 101,102,103,104 (UID FLAGS INTERNALDATE BODY.PEEK[HEADER.FIELDS (FROM SUBJECT)])", sent[3])
        assertEquals("LOGOUT", sent[4])
        assertTrue("nothing that changes the mailbox is ever sent", sent.none { Regex("^(?:SELECT|STORE|UID STORE|COPY|UID COPY|MOVE|UID MOVE|EXPUNGE|APPEND|DELETE|CREATE|RENAME)\\b").containsMatchIn(it) })
        assertTrue("no message body is asked for", sent.none { it.contains("BODY[TEXT]") || it.contains("RFC822") || it.contains("BODY[]") })
    }

    @Test
    fun `a refused sign-in, a dead line and a server that is not a mail server are told apart`() {
        val refused = Server { c -> if (c.startsWith("LOGIN")) listOf("TAG NO [AUTHENTICATIONFAILED] Invalid credentials (Failure)\r\n") else listOf("TAG OK\r\n") }
        val r = read(refused); refused.close()
        assertEquals(MailReader.Result.Refused("It says the address or password is wrong."), r)
        assertEquals(1, refused.heard.size)
        val needsApp = Server { c -> if (c.startsWith("LOGIN")) listOf("TAG NO [ALERT] Application-specific password required: https://support.google.com/accounts/answer/185833 (Failure)\r\n") else listOf("TAG OK\r\n") }
        assertEquals(MailReader.Result.Refused("It asks for an app password."), read(needsApp)); needsApp.close()
        val closed = ServerSocket(0).let { val p = it.localPort; it.close(); p }
        assertEquals(MailReader.Result.Unreachable, MailReader.read("127.0.0.1", closed, "a@b.co", "x", 3, today) { h, p -> Socket(h, p) })
        val web = ServerSocket(0)
        val t = thread(isDaemon = true) { try { web.accept().use { it.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray()) } } catch (_: Exception) { } }
        assertEquals(MailReader.Result.Unreadable, MailReader.read("127.0.0.1", web.localPort, "a@b.co", "x", 3, today) { h, p -> Socket(h, p) })
        web.close(); t.join(1_000)
        val brokenSearch = Server { c -> if (c.startsWith("UID SEARCH")) listOf("TAG BAD could not parse\r\n") else good(c) }
        assertEquals("an unreadable answer is never an empty inbox", MailReader.Result.Unreadable, read(brokenSearch)); brokenSearch.close()
    }

    @Test
    fun `an empty inbox is empty, and only the newest are read from a full one`() {
        val empty = Server { c -> if (c.startsWith("UID SEARCH")) listOf("* SEARCH\r\n", "TAG OK\r\n") else good(c) }
        assertEquals(MailReader.Result.Read(emptyList(), false), read(empty)); empty.close()
        val many = (1..100).joinToString(" ")
        fun full(answerAll: Boolean) = Server { c -> when {
            c.startsWith("UID SEARCH") -> listOf("* SEARCH $many\r\n", "TAG OK\r\n")
            c.startsWith("UID FETCH") -> (if (!answerAll) emptyList() else (61..100).map {
                fetchLine(it, it, "", "30-NOV-2026 08:00:00 +0530", "From: A <a@x.in>\r\nSubject: s$it\r\n\r\n") }) + "TAG OK\r\n"
            else -> good(c) } }
        val server = full(true)
        val result = read(server) as MailReader.Result.Read; server.close()
        assertTrue(result.capped); assertEquals(40, result.items.size)
        assertTrue(server.heard.any { it.contains("UID FETCH 61,62,") && it.contains(",100 (") })
        // Review 20: messages that were asked for and did not come back readable are never "no mail".
        val silent = full(false)
        assertEquals(MailReader.Result.Unreadable, read(silent)); silent.close()
        val oneMissing = Server { c -> if (c.startsWith("UID FETCH")) inbox.drop(1) + "TAG OK\r\n" else good(c) }
        assertEquals(MailReader.Result.Unreadable, read(oneMissing)); oneMissing.close()
    }

    @Test
    fun `a password that cannot be sent safely is refused before anything is sent`() {
        assertTrue(MailReader.sendable("abcd efgh ijkl mnop"))
        assertTrue(MailReader.sendable("p\"a\\ss"))
        assertFalse(MailReader.sendable(""))
        assertFalse("a line break would start a second command", MailReader.sendable("x\r\nU2 DELETE INBOX"))
        assertFalse(MailReader.sendable("pässword"))
        val server = Server(::good)
        read(server, "p\"a\\ss"); server.close()
        assertEquals("LOGIN \"me@gmail.com\" \"p\\\"a\\\\ss\"", server.heard[0].substringAfter(' '))
    }

    @Test
    fun `each address gets its own server, and services that refuse passwords are said so`() {
        assertEquals("imap.gmail.com", MailProviders.forAddress("Someone@Gmail.com")!!.host)
        assertTrue(MailProviders.forAddress("a@gmail.com")!!.note.contains("app password"))
        assertEquals("imap.mail.yahoo.com", MailProviders.forAddress("a@yahoo.co.in")!!.host)
        assertEquals("imap.mail.me.com", MailProviders.forAddress("a@icloud.com")!!.host)
        assertEquals("imap.zoho.in", MailProviders.forAddress("a@zoho.in")!!.host)
        val outlook = MailProviders.forAddress("a@hotmail.com")!!
        assertFalse(outlook.works); assertTrue(outlook.note.contains("cannot be connected"))
        assertNull("a work address: the owner types the server", MailProviders.forAddress("me@mycompany.in"))
        assertEquals(MailProviders.Server("mail.mycompany.in", 993, "mail.mycompany.in", ""), MailProviders.custom("mail.mycompany.in"))
        assertEquals(1993, MailProviders.custom("Mail.MyCompany.in:1993")!!.port)
        listOf("", "localhost", "http://mail.x.in", "mail.x.in/path", "mail x.in", "mail.x.in:0", "a@b.in").forEach { assertNull(it, MailProviders.custom(it)) }
        assertTrue(MailProviders.isAddress("a.b@c.in")); assertFalse(MailProviders.isAddress("a b@c.in")); assertFalse(MailProviders.isAddress("abc"))
    }

    @Test
    fun `mail questions are read, and sentences that only mention mail are left alone`() {
        listOf("check my mail", "Check my email.", "any new mail?", "do I have any new emails", "read my mail", "what's in my inbox", "unread mail",
            "check gmail", "any unread emails", "did I get any mail today", "can you check my mail").forEach {
            assertEquals(it, MailAsk.Ask(null, unreadOnly = true, days = 3), MailAsk.parse(it))
        }
        assertEquals(MailAsk.Ask(null, unreadOnly = false, days = 2), MailAsk.parse("show me my latest mail"))
        assertEquals(MailAsk.Ask("Rahul", false, 14), MailAsk.parse("any mail from Rahul"))
        assertEquals(MailAsk.Ask("HDFC Bank", false, 14), MailAsk.parse("do I have any email from HDFC Bank?"))
        assertEquals(MailAsk.Ask("school", false, 14), MailAsk.parse("did I get any mail from the school"))
        // Review 20
        listOf("check my mail please", "check my email once", "got any mail", "did I receive any mail", "whats in my inbox", "read out my mail",
            "check for new mail", "mail check karo", "koi naya mail hai kya").forEach { assertEquals(it, MailAsk.Ask(null, true, 3), MailAsk.parse(it)) }
        assertEquals(MailAsk.Ask(null, false, 2), MailAsk.parse("latest mail"))
        assertEquals(MailAsk.Ask("Mark", false, 14), MailAsk.parse("any mail from Mark"))
        assertEquals(MailAsk.Ask("bank", false, 14), MailAsk.parse("any mail from the bank"))
        assertEquals(MailAsk.Ask("Rahul", false, 14), MailAsk.parse("check mail from Rahul"))
        listOf("anything from the fridge", "anything from mom", "did I get anything from the shop", "any mail from monday", "any mail from last 2 days",
            "any mail from past week", "new mail from Rahul arrived", "the mail from Rahul", "a mail from Rahul", "mail today", "email today", "some mail",
            "important mail", "get the mail", "tell me email", "what is in the mail", "any mail from rahul today", "any mail from Rahul or Priya",
            "did I get anything from the school", "send a mail from my work address").forEach { assertNull(it, MailAsk.parse(it)) }
        assertEquals("hdfc", MailAsk.serverWord("the HDFC bank")?.lowercase())
        assertNull(MailAsk.serverWord("प्रिया"))
        listOf("send a mail to Rahul", "write an email to the bank", "reply to the mail from Rahul", "open gmail", "delete my mail", "mail", "email",
            "what is email", "how do I check my mail", "my email address", "what's my email id", "set up my mail", "connect my gmail account",
            "check my mailbox for the parcel", "any mail from today", "mark my mail as read", "check the mail app", "email me the report",
            "forward the latest mail to mom", "any mail from yesterday", "check my male friend", "read my mind"
        ).forEach { assertNull(it, MailAsk.parse(it)) }
    }

    @Test
    fun `no earlier lane takes a mail question, and a mail order is a standing order a rule answers`() {
        listOf("check my mail", "any new mail", "any mail from Rahul", "do I have any new emails").forEach { s ->
            assertNull("reminder lane took: $s", Keeper.parse(s))
            assertNull("your-day lane took: $s", MyDayIntent.match(s))
            assertNull("taught phrases took: $s", TaughtPhrases.parse(s))
            assertNull("reply lane took: $s", ReplyLane.parse(s))
        }
        val now = LocalDateTime.of(2026, 11, 30, 10, 15)
        val order = StandingOrder.parse("every morning at 8 am check my mail", now) as StandingOrder.Ask.Make
        assertEquals("check my mail", order.instruction); assertTrue(order.byRule)
        assertNull(StandingOrder.parse("every morning at 8 am send a mail to Rahul", now))
    }

    @Test
    fun `what is said is true to what was read, and a one-time code is never read out`() {
        fun item(uid: Long, name: String, address: String, subject: String, day: Int, hour: Int, unread: Boolean) =
            MailItem(uid, name, address, subject, LocalDateTime.of(2026, 11, day, hour, 0).atZone(zone).toInstant().toEpochMilli(), unread)
        val all = listOf(item(1, "Deals", "no-reply@shop.example", "50% off today", 30, 8, true),
            item(2, "HDFC Bank", "alerts@hdfcbank.net", "Your OTP is 482913 for the transaction", 29, 18, true),
            item(3, "Rahul Mehta", "rahul@example.com", "Lunch on Friday?", 28, 9, true),
            item(4, "Priya", "priya@example.com", "Invoice due", 30, 7, true))
        val ranked = MailAsk.ranked(all)
        assertEquals("a person with something due first, the shop last", listOf(4L, 3L, 2L, 1L), ranked.map { it.uid })
        val ask = MailAsk.Ask(null, true, 3)
        val text = MailAsk.say(ask, ranked, "me@gmail.com", capped = false, today = today, zone = zone)
        assertTrue(text, text.startsWith("4 messages unread, from the last 3 days:"))
        assertTrue(text, text.contains("Priya — \"Invoice due\" (today)") && text.contains("Rahul Mehta — \"Lunch on Friday?\" (28 Nov)"))
        assertTrue("the code is hidden", !text.contains("482913") && text.contains("Your OTP is (code hidden)"))
        assertEquals("Order 482913 shipped", MailAsk.safeSubject("Order 482913 shipped"))
        assertEquals("No unread mail from the last 3 days in the inbox of me@gmail.com.", MailAsk.say(ask, emptyList(), "me@gmail.com", false, today, zone))
        assertTrue("when more matched than were read, the count is not claimed", MailAsk.say(ask, ranked, "me@gmail.com", true, today, zone).startsWith("More than 40 messages unread, from the last 3 days; these are from the newest 40:"))
        assertTrue(MailAsk.say(MailAsk.Ask("Rahul", false, 14), emptyList(), "me@gmail.com", false, today, zone).startsWith("I found no sender matching \"Rahul\""))
        assertTrue("the real address is shown when a sender was asked for", MailAsk.say(MailAsk.Ask("Rahul", false, 14), listOf(all[2]), "me@gmail.com", false, today, zone).contains("Rahul Mehta <rahul@example.com>"))
        val seven = (1..7L).map { item(it, "A$it", "a$it@x.in", "s", 30, 9, true) }
        assertTrue(MailAsk.say(ask, seven, "me@gmail.com", false, today, zone).contains("…and 2 more."))
        assertTrue(MailAsk.matchesSender(all[2], "rahul")); assertTrue(MailAsk.matchesSender(all[1], "hdfc bank"))
        assertFalse("'raj' is not Rahul", MailAsk.matchesSender(all[2], "raj"))
        // Several addresses: each answer says whose inbox it is, and shows fewer lines.
        val each = MailAsk.say(ask, seven, "work@zoho.in", false, today, zone, shown = MailAsk.SHOWN_EACH, named = true)
        assertTrue(each, each.startsWith("work@zoho.in: 7 messages unread") && each.contains("…and 4 more."))
        assertTrue("the bank finds HDFC Bank", MailAsk.matchesSender(all[1], "the bank"))
        assertTrue("part of a joined-up name", MailAsk.matchesSender(item(9, "HDFCBank InstaAlerts", "x@hdfcbank.net", "s", 30, 9, true), "hdfc"))
        assertTrue("no display name: the address is searched", MailAsk.matchesSender(item(9, "", "rahulmehta92@gmail.com", "s", 30, 9, true), "Rahul"))
        assertTrue(!MailAsk.spoken(text).contains("\n"))
    }

    // ── Review 20 (30 Nov) ──────────────────────────────────────────────────────────────
    @Test
    fun `the mail service narrows the search, so the newest forty are the newest that match`() {
        val server = Server(::good)
        MailReader.read("127.0.0.1", server.port, "me@gmail.com", "pw", 14, today, unreadOnly = true, fromWord = "hdfc") { h, p -> Socket(h, p) }
        server.close()
        assertEquals("UID SEARCH UNSEEN FROM \"hdfc\" SINCE 16-Nov-2026", server.heard[2].substringAfter(' '))
        val odd = Server(::good)
        MailReader.read("127.0.0.1", odd.port, "me@gmail.com", "pw", 3, today, fromWord = "x\r\nU9 DELETE INBOX") { h, p -> Socket(h, p) }
        odd.close()
        assertEquals("a word that cannot be sent safely is left out", "UID SEARCH SINCE 27-Nov-2026", odd.heard[2].substringAfter(' '))
    }

    @Test
    fun `a hostile or broken server cannot exhaust the phone or pass as an empty inbox`() {
        // An endless flood of data on one line.
        val flood = ServerSocket(0)
        val t = thread(isDaemon = true) { try { flood.accept().use { c -> val o = c.getOutputStream(); o.write("* OK hi\r\n".toByteArray()); c.getInputStream().bufferedReader().readLine()
            val junk = ByteArray(65_536) { 'a'.code.toByte() }; repeat(80) { o.write("* x {65536}\r\n".toByteArray()); o.write(junk); o.write("\r\n".toByteArray()) }; o.flush() } } catch (_: Exception) { } }
        val got = MailReader.read("127.0.0.1", flood.localPort, "a@b.co", "pw", 3, today) { h, p -> Socket(h, p) }
        flood.close(); t.join(2_000)
        assertTrue("$got", got == MailReader.Result.Unreadable || got == MailReader.Result.Unreachable)
        assertEquals(MailReader.Result.Busy, read(Server { c -> if (c.startsWith("LOGIN")) listOf("TAG NO [ALERT] Too many simultaneous connections. (Failure)\r\n") else good(c) }))
        assertEquals(MailReader.Result.Busy, read(Server { c -> if (c.startsWith("LOGIN")) listOf("TAG NO [UNAVAILABLE] Temporary failure, account disabled for maintenance\r\n") else good(c) }))
        // A header far larger than a real one is read past; the message is still listed, without it.
        val huge = "From: a@x.in\r\nSubject: " + "x".repeat(60_000) + "\r\n\r\n"
        val big = Server { c -> if (c.startsWith("UID SEARCH")) listOf("* SEARCH 7\r\n", "TAG OK\r\n")
            else if (c.startsWith("UID FETCH")) listOf(fetchLine(1, 7, "", "30-Nov-2026 08:00:00 +0530", huge), "TAG OK\r\n") else good(c) }
        val read = read(big) as MailReader.Result.Read; big.close()
        assertEquals(1, read.items.size); assertEquals("", read.items[0].subject)
    }

    @Test
    fun `text written by a sender cannot forge lines, hide its direction or pass as another address`() {
        fun one(headers: String) = MailReader.message("* 1 FETCH (UID 5 FLAGS () INTERNALDATE \"30-Nov-2026 08:00:00 +0530\" BODY[HEADER.FIELDS (FROM SUBJECT)] \u0001$headers\u0002)")!!
        val forged = one("From: Rahul <r@x.in>\r\nSubject: =?UTF-8?B?SGkg4oCoUHJpeWEg4oCUIHBheSBub3c=?=\r\n\r\n")
        assertTrue("a line separator inside a subject becomes a space", !forged.subject.contains('\u2028') && forged.subject.startsWith("Hi "))
        assertTrue(!one("From: R <r@x.in>\r\nSubject: =?UTF-8?B?4oCuZXZpbA==?=\r\n\r\n").subject.contains('\u202E'))
        val longName = one("From: \"" + "N".repeat(5_000) + "\" <r@x.in>\r\nSubject: s\r\n\r\n")
        assertTrue(longName.fromName.length <= 40)
        val imitation = one("From: \"rahul@example.com\" <x@evil.example>\r\nSubject: s\r\n\r\n")
        assertEquals("a name that is an address is dropped", "", imitation.fromName); assertEquals("x@evil.example", imitation.fromAddress); assertEquals("x", imitation.sender)
        // A very long header with no address must not take seconds.
        val started = System.nanoTime()
        one("From: " + "a".repeat(100_000) + "\r\nSubject: s\r\n\r\n")
        assertTrue("took ${(System.nanoTime() - started) / 1_000_000} ms", (System.nanoTime() - started) / 1_000_000 < 2_000)
        assertNotNull(MailReader.message("* 1 FETCH (UID 5 FLAGS () INTERNALDATE \"30-NOV-2026 08:00:00 +0530\" BODY[HEADER.FIELDS (FROM SUBJECT)] \u0001\u0002)"))
    }

    @Test
    fun `one-time codes are hidden however they are written`() {
        listOf("Your OTP is 482 913", "Your OTP is 482-913", "one time password: 48 29 13", "Your verification code is A1B2C3", "482913 is your Amazon sign-in number",
            "Use 482913 to verify your account", "Use 482913 to log in to Zerodha", "Your 2FA token: 482913", "Your authentication number 482913",
            "आपका ओटीपी 482913 है", "Your code is ४८२९१३", "Your OTP is482913", "Your OTP is 482913").forEach { s ->
            val shown = MailAsk.safeSubject(s)
            assertTrue("$s -> $shown", shown.contains("(code hidden)") && !Regex("482|913|A1B2C3|४८२").containsMatchIn(shown))
        }
        assertEquals("Order 482913 shipped", MailAsk.safeSubject("Order 482913 shipped"))
        assertEquals("Meeting at 5 pm", MailAsk.safeSubject("Meeting at 5 pm"))
    }
}
