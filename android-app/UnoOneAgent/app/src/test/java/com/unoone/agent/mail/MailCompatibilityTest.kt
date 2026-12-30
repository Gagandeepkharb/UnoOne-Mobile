package com.unoone.agent.mail

import java.io.ByteArrayOutputStream
import java.net.Socket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MailCompatibilityTest {
    private val sent = ByteArrayOutputStream()
    private fun scripted(replies: String): MailReader.Result {
        sent.reset()
        val input = ("* OK hello\r\nU1 OK login\r\n" + replies).byteInputStream(Charsets.ISO_8859_1)
        return MailReader.read("mail.invalid", 993, "fixture", "fixture", 2,
            latest = requireNotNull(MailAsk.parse("read my latest email"))) { _, _ ->
            object : Socket() {
                override fun setSoTimeout(timeout: Int) = Unit
                override fun getInputStream() = input
                override fun getOutputStream() = sent
            }
        }
    }

    private fun check(replies: String): MailReader.Result {
        sent.reset()
        val input = ("* OK hello\r\nU1 OK login\r\n" + replies).byteInputStream(Charsets.ISO_8859_1)
        return MailReader.checkInbox("mail.invalid", 993, "fixture", "fixture") { _, _ ->
            object : Socket() {
                override fun setSoTimeout(timeout: Int) = Unit
                override fun getInputStream() = input
                override fun getOutputStream() = sent
            }
        }
    }

    @Test fun signInTestsMailboxAccessWithoutFetchingMessageHeaders() {
        for (count in listOf("0", "204821")) {
            assertTrue(check("* $count EXISTS\r\nU2 OK [READ-ONLY] done\r\nU3 OK bye\r\n") is MailReader.Result.Read)
            assertTrue(sent.toString().contains("EXAMINE INBOX"))
            assertTrue(sent.toString().contains("LOGOUT"))
            assertFalse(sent.toString().contains("SEARCH"))
            assertFalse(sent.toString().contains("FETCH"))
        }
    }

    @Test fun loginAloneCannotConnectAnUnverifiedInbox() {
        for (reply in listOf("U2 OK done\r\n", "* 12 EXISTS\r\nU2 NO access denied\r\n",
            "* 93201903613761 EXISTS\r\nU2 OK done\r\n", "* -6 EXISTS\r\nU2 OK done\r\n")) {
            assertEquals(MailReader.Result.Unreadable, check(reply))
        }
    }

    @Test fun confirmedEmptySkipsStarButNotFailedOrMissingReplies() {
        val empty = MailReader.Result.Read(emptyList(), false)
        assertEquals(empty, scripted("* 0 exists\r\nU2 OK done\r\nU3 OK bye\r\n"))
        assertFalse(sent.toString().contains("SEARCH"))
        assertTrue(sent.toString().contains("U3 LOGOUT"))
        assertEquals(MailReader.Result.Unreadable, scripted("* 0 EXISTS\r\nU2 NO denied\r\n"))
        assertEquals(empty, scripted("U2 OK done\r\n* SEARCH  \r\nU3 OK done\r\n"))
        for (row in listOf("", "* SEARCH +7\r\n", "* SEARCH\r\n* SEARCH 7\r\n")) {
            assertEquals(MailReader.Result.Unreadable, scripted("U2 OK done\r\n${row}U3 OK done\r\n"))
        }
    }

    private fun detail(response: String, size: Int = 5): MailDetail {
        val headers = "From: Sam <sam@example.org>\r\nSubject: Test\r\n\r\n"
        val result = scripted("* 1 EXISTS\r\nU2 OK done\r\n*  search 7 (MODSEQ 88)\r\nU3 OK done\r\n" +
            "*  1 FETCH  (FLAGS  () INTERNALDATE  \" 5-Jan-2026 08:00:00 +0530\" BODY[HEADER.FIELDS (FROM SUBJECT)] {${headers.length}}\r\n$headers UID 7)\r\nU4 OK done\r\n" +
            "* 1 FETCH (BODYSTRUCTURE (\"TEXT\" \"PLAIN\" NIL NIL NIL \"7BIT\" $size 1) UID 7)\r\nU5 OK done\r\n" +
            "* 1 fetch  ($response)  \r\nU6 OK done\r\nU7 OK bye\r\n")
        return requireNotNull((result as MailReader.Result.Read).detail)
    }

    @Test fun completeSectionOnly() {
        assertTrue("hello" in detail("body[1] {5}\r\nhello UID 7").display)
        assertTrue(detail("UID 7 BODY[1]<0> \"hello\"").available)
        assertTrue(sent.toString().contains("BODY.PEEK[1]<0.131072>"))
        for (bad in listOf("UID 7 BODY[1] {4}\r\nhell", "UID 7 BODY[1]<1> \"hello\"", "UID 8 BODY[1] \"hello\"",
            "UID 7 BODY[2] \"hello\"", "UID 7 BODY[1] hello", "UID 7 BODY[1] \"hello\" BODY[1]<0> \"hello\"",
            "\"UID\" 7 BODY[1] \"hello\"")) assertFalse(detail(bad).available)
    }

    @Test fun strictCharsetAndTransportPadding() {
        val part = MailParts.Text("1", " \"windows1252\" ", "QUOTED-PRINTABLE", false, 20)
        assertEquals("Café_€", MailText.decode("Caf=e9_= \t\r\n=80", part))
        assertEquals("Café", MailText.decode("Caf=C3=\n=A9", part.copy(charset = "utf_8")))
        for (bad in listOf("x=", "x= ", "x=xy", "x=\r", "x=C3")) assertNull(MailText.decode(bad, part.copy(charset = "UTF-8")))
    }

    @Test fun hiddenMarkupAndEntities() {
        val part = MailParts.Text("1", "utf8", "7bit", true, 50)
        assertEquals("2 < 3 — A", MailText.decode("<template><template>x</template>secret</template><script/src='x'>hide()</script>2 < 3 &mdash; &#X41;", part))
        assertNull(MailText.decode("visible<script>unfinished", part))
        assertNull(MailText.decode("visible<!--unfinished", part))
    }
}
