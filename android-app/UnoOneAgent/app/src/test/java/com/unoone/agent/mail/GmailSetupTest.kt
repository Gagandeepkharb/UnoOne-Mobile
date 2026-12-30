package com.unoone.agent.mail

import org.junit.Assert.assertEquals
import org.junit.Test

class GmailSetupTest {
    @Test fun pastedFourLetterGroupsWorkWithEitherGoogleDomain() {
        for (address in listOf("demo@gmail.com", "Alias@GoogleMail.com")) {
            assertEquals("abcdefghijklmnop", MailProviders.signInSecret(address, " abcd efgh ijkl mnop "))
            assertEquals("abcdefghijklmnop", MailProviders.signInSecret(address, "abcd\u00a0efgh\u202fijkl mnop"))
            assertEquals("abcdefghijklmnop", MailProviders.signInSecret(address, "abcdefghijklmnop"))
        }
    }

    @Test fun neverRewriteOtherProvidersOrArbitraryWhitespace() {
        for (address in listOf("demo@example.org", "demo@gmail.com.example.org")) {
            assertEquals("abcd efgh ijkl mnop", MailProviders.signInSecret(address, " abcd efgh ijkl mnop "))
        }
        for (value in listOf("demo with spaces", "abcd efgh\nijkl mnop", "abcd efgh ijkl mno!")) {
            assertEquals(value, MailProviders.signInSecret("demo@gmail.com", value))
        }
    }
}
