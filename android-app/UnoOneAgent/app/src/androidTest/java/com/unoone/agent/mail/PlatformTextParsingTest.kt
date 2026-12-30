package com.unoone.agent.mail

import com.unoone.agent.core.guiowl.OwlOutputCodec
import java.io.ByteArrayOutputStream
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test

/** Exercise the platform regex engine. Desktop java.util.regex accepts some malformed ICU patterns. */
class PlatformTextParsingTest {
    @Test fun imapAcceptsGreetingAndCountedHeadersWithoutOpeningANetworkConnection() {
        val header = "From: Example <demo@example.org>\r\nSubject: Hello\r\n\r\n"
        val response = "* OK ready\r\nU1 OK login\r\n* 1 EXISTS\r\nU2 OK [READ-ONLY] selected\r\n" +
            "* SEARCH 9\r\nU3 OK search\r\n* 1 FETCH (UID 9 FLAGS () INTERNALDATE \" 5-Jan-2026 08:00:00 +0530\" " +
            "BODY[HEADER.FIELDS (FROM SUBJECT)] {${header.length}}\r\n$header)\r\nU4 OK fetch\r\nU5 OK bye\r\n"
        val commands = ByteArrayOutputStream()
        val result = MailReader.read("mail.invalid", 993, "fixture", "fixture", 1) { _, _ ->
            object : Socket() {
                override fun setSoTimeout(timeout: Int) = Unit
                override fun getInputStream() = response.byteInputStream(Charsets.ISO_8859_1)
                override fun getOutputStream() = commands
            }
        }
        assertEquals("Hello", (result as MailReader.Result.Read).items.single().subject)
        assertTrue(commands.toString().contains("EXAMINE INBOX"))
        assertTrue(commands.toString().contains("BODY.PEEK["))
    }

    @Test fun owlEnvelopeCompilesOnAndroidAndStillRejectsTrailingData() {
        val output = "Action: Wait.\n<tool_call>{\"name\":\"mobile_use\",\"arguments\":{\"action\":\"wait\",\"time\":1}}</tool_call>"
        assertEquals("wait", OwlOutputCodec.decode(output).action)
        assertTrue(runCatching { OwlOutputCodec.decode(output + " trailing") }.isFailure)
    }
}
