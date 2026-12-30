package com.unoone.agent.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 1 (2026-11-16): one-time codes and account/card identifiers are masked AT CAPTURE.
 * The format lists below include every leak two independent adversarial reviews reported
 * against earlier drafts of this redaction.
 */
class NotificationRedactionTest {
    private fun r(pkg: String, title: String, text: String, label: String = "") =
        NotificationRedaction.redact(pkg, label, title, text)
    private val sms = "com.google.android.apps.messaging"

    private fun assertNoLeak(pkg: String, cases: Map<String, String>) {
        for ((text, secret) in cases) {
            val out = r(pkg, "AD-SENDER", text)
            assertFalse("leaked '$secret' from: $text → ${out.text}", out.text.contains(secret))
            assertTrue("no mask in: ${out.text}", out.text.contains(NotificationRedaction.MASK))
        }
    }

    @Test fun `one time codes - standard wordings`() = assertNoLeak(sms, mapOf(
        "482913 is your OTP for txn of Rs 2,000. Do not share." to "482913",
        "Your verification code is 7731" to "7731", "Use 904512 as your login code" to "904512",
        "OTP: 1234" to "1234", "One-time password 55667788 valid for 10 min" to "55667788",
        "G-482913 is your Google verification code" to "482913",
        "Your WhatsApp code: 482-913. Don't share this code" to "482-913",
        "Your Uber code is 4821. Never share this code." to "4821", "Use code 123456 to log in" to "123456",
        "Enter 482913 to verify your phone number" to "482913", "Your code is 482913" to "482913",
        "Your Signal code: 482913" to "482913", "Your confirmation code is 482913" to "482913",
        "OTP482913 for login" to "482913", "Your OTP is 482 913" to "482 913",
        "Use 123 456 as your verification code" to "123 456", "PIN: 4821 for your ATM card" to "4821",
        "Your mPIN is 4821" to "4821", "आपका कोड 482913 है" to "482913", "आपका ओटीपी 4829 है" to "4829",
        "Your OTP is ४८२९१३" to "४८२९१३", "verification code: AB12CD" to "AB12CD",
        "Your Swiggy one time code is 6612" to "6612",
    ))

    @Test fun `one time codes - separators, glue, scripts and letter codes (second review)`() = assertNoLeak(sms, mapOf(
        "Your OTP is 482.913" to "482.913", "Your OTP is 48-29-13" to "48-29-13", "Your OTP is 48 29 13" to "29",
        "Your OTP is 4 8 2 9 1 3" to "8 2", "Your OTP is 482  913" to "913", "Your OTP is 482–913" to "482–913",
        "Your OTP is 4829 13" to "13", "Your OTP is 123-4567" to "123", "Your OTP is 482913564" to "482913564",
        "482913is your OTP" to "482913", "OTP.482913" to "482913", "Your OTP no.482913" to "482913",
        "Your OTP is482913" to "482913", "G482913 is your Google verification code" to "482913",
        "Your OTP is A1B2C3" to "A1B2C3", "OTP: AB12CD" to "AB12CD", "Your code is A1B2" to "A1B2",
        "Your code is ABCDEF" to "ABCDEF", "Your code is ABC-DEF" to "ABC-DEF", "Your code is X7K9-PL2M" to "X7K9",
        "Your OTP is ৪৮২৯১৩" to "৪৮২৯১৩", "Your OTP is ٤٨٢٩١٣" to "٤٨٢٩١٣", "Your OTP is ４８２９１３" to "４８２９１３",
        "482913 is your Amazon security number" to "482913", "Use 482913 to log in to Paytm" to "482913",
        "Your temporary password is 482913" to "482913", "2FA token 482913" to "482913",
        "482913 to confirm your number" to "482913", "Zomato: 4821 is your login key" to "4821",
        "आपका पासवर्ड 482913 है" to "482913", "ओ.टी.पी 482913" to "482913",
        // a word ending in "rs" must not shield the code as if it were a currency marker
        "Dear customers 482913 is your OTP" to "482913", "OTP for fund transfers 482913" to "482913",
        "Use this OTP for your orders 482913" to "482913", "Hi Anders 4821 is your Uber code" to "4821",
    ))

    @Test fun `a code in the title is masked too`() {
        val out = r("com.whatsapp", "Your WhatsApp code 482-913", "Verification code 482913")
        assertFalse(out.title.contains("482")); assertFalse(out.text.contains("482913"))
    }

    @Test fun `the words around a code stay and currency amounts are kept`() {
        val out = r(sms, "AD-HDFCBK", "Never share your OTP with anyone. Your a/c is credited with Rs 25000 today")
        assertEquals("Never share your OTP with anyone. Your a/c is credited with Rs 25000 today", out.text)
        val amount = r(sms, "AD-BANK", "482913 is your OTP for txn of Rs 2,000.50 and ₹ 15000 fee, INR 99 tax, Rs.450 tip, ₹1840 total")
        for (kept in listOf("Rs 2,000.50", "₹ 15000", "INR 99", "Rs.450", "₹1840")) assertTrue(kept, amount.text.contains(kept))
        assertFalse(amount.text.contains("482913"))
    }

    @Test fun `ordinary messages are returned byte for byte`() {
        for (text in listOf("call me at 5", "Meeting moved to 1630 hrs", "Your order 4821 is out for delivery",
            "Flight 6E2045 departs 18:40", "Happy birthday! 2026 will be great", "One time offer: flat 5000 off on flights",
            "Enable 2FA on your account before the audit", "tracking number 603112345678", "call 9876543210 when free",
            "Deliver to pin code 560034 by 6pm", "Error code 5003 at 1630 hrs", "Use promo code SAVE20 for 20% off",
            "SD card 256GB in stock", "Get a gift card 500 off", "** 2024 goals **", "see you xx 2026",
            "  spaced   out\ttext\nwith lines  ", "Rahul: lunch at 1?", "")) {
            val out = r("com.whatsapp", "Amma", text)
            assertEquals(text, out.text); assertEquals("Amma", out.title); assertNull(text, out.reason)
        }
    }

    @Test fun `weak context masks only code shaped tokens - a booking keeps its details`() {
        val out = r("com.whatsapp", "Hotel", "Please confirm your booking for 2 guests on 18 Nov, room 12")
        assertEquals("Please confirm your booking for 2 guests on 18 Nov, room 12", out.text)
    }

    @Test fun `account and card identifiers are masked in any app`() {
        val out = r(sms, "AD-SBIINB", "A/c XX4821 debited Rs 4,500.00 on 16Nov. Avl bal Rs 12,345.")
        assertFalse(out.text.contains("4821")); assertTrue(out.text.contains("Rs 4,500.00")); assertTrue(out.text.contains("debited"))
        val cases = mapOf(
            "Card 4111 1111 1111 1111 used for Rs 500" to "1111", "Card 4111-1111-1111-1111 blocked" to "1111",
            "Card number 4821 charged" to "4821", "Account number 48213 opened" to "48213", "Acc 4821 debited Rs 500" to "4821",
            "Customer ID 48213" to "48213", "Card ending 9921 bill generated" to "9921", "a/c no. 12345678 credited" to "12345678",
            "card **** 9921" to "9921",
            // second review
            "Card no. ending 1234 used" to "1234", "Your card number ending with 9921 was charged" to "9921",
            "A/c no. ending 4821 credited" to "4821", "Account number is 123456789" to "123456789", "Acct. 12345 ok" to "12345",
            "A/C. 12345 ok" to "12345", "savings account (12345)" to "12345", "Ac 12345 ok" to "12345", "AC No 12345" to "12345",
            "Loan account no. LN12345" to "12345", "Customer ID: AB12345" to "12345", "A/c X4821 credited" to "4821",
            "A/c *4821 credited" to "4821", "A/c ...4821 credited" to "4821", "A/c XXXXXXXXXXXXXXXXXX4821" to "4821",
            "Pay to 4111111111111111 now" to "4111111111111111", "Card 3782 822463 10005 used" to "822463",
            "Card 4111.1111.1111.1111 used" to "1111", "Card 4111  1111  1111  1111 used" to "1111",
            "balance in XX4821 is low" to "4821",
        )
        for ((text, secret) in cases) {
            val masked = r("com.whatsapp", "Bank", text)
            assertFalse("identifier leaked from: $text → ${masked.text}", masked.text.contains(secret))
            assertTrue(text, masked.reason!!.contains("identifier"))
        }
        // amounts beside a label are not identifiers
        assertTrue(r("com.whatsapp", "Bank", "Card bill of Rs 1840 due 18 Nov").text.contains("Rs 1840"))
    }

    @Test fun `finance apps additionally lose long reference numbers but keep amounts`() {
        val leaks = mapOf("Txn 603112345678 of Rs 4,500 done" to "603112345678", "Ref.603112345678 logged" to "603112345678",
            "UPI Ref no.603112345678" to "603112345678", "UPI transfers 603112345678 logged" to "603112345678",
            "संदर्भ ६०३११२३४५६७८ दर्ज" to "६०३११२३४५६७८")
        for ((text, secret) in leaks) {
            val out = r("com.sbi.lotusintouch", "SBI", text)
            assertFalse("$text → ${out.text}", out.text.contains(secret)); assertTrue(out.reason!!.contains("finance"))
        }
        for (text in listOf("Rs 150000 credited", "INR 250000.00 received", "₹1840 due tomorrow", "Avl bal 1234567.89",
            "Electricity bill of Rs 1,840 is due on 18 Nov", "EMI of Rs. 4500 due"))
            assertEquals(text, r("com.phonepe.app", "PhonePe", text).text)
        // the same reference number in a non-finance app is left alone
        assertEquals("Txn 603112345678 done", r("com.whatsapp", "Rahul", "Txn 603112345678 done").text)
    }

    @Test fun `third review - realistic bank and code formats`() {
        val leaks = mapOf(
            "A/c:50100123456789 credited by Rs.5000" to "50100123456789", "A/C-50100123456789 credited" to "50100123456789",
            "Acct:XX4821 debited" to "4821", "Sbi: Rs.500 debited A/cX4821" to "4821", "Card:4111111111111111 blocked" to "4111111111111111",
            "NEFT to account of RAHUL 12345678901 done" to "12345678901", "Your card with last 4 digits 4821 is blocked" to "4821",
            "Your O.T.P. is 482913" to "482913", "Your OneTimePassword is 482913" to "482913",
            "Your ride PIN code 4821 share with driver" to "4821", "Txn of 500 INR. 482913 is your OTP" to "482913",
            "Your OTP for txn of 5000 Rs 482913 valid 5 min" to "482913", "Aadhaar card 1234 5678 9012 linked" to "5678",
            "Aadhaar 1234 5678 9012 linked" to "5678", "A/c 123456 78901 credited" to "78901",
            "Your login OTP is:482913.Do not share" to "482913",
        )
        for ((text, secret) in leaks) {
            val out = r(sms, "AD-BANK", text)
            assertFalse("leaked '$secret' from: $text → ${out.text}", out.text.contains(secret))
        }
        // glued tokens keep their words
        assertEquals("Your login OTP is:••••.Do not share", r(sms, "X", "Your login OTP is:482913.Do not share").text)
        assertTrue(r(sms, "X", "A/c:50100123456789 credited by Rs.5000").text.endsWith("credited by Rs.5000"))
    }

    @Test fun `third review - meaning is never destroyed`() {
        // the sender line stays readable even when the message mentions a password
        val sender = r("com.whatsapp", "+91 98765 43210", "what's the wifi password?")
        assertEquals("+91 98765 43210", sender.title)
        // capital status words survive; only a capital token directly after a code word is a code
        for ((text, kept) in mapOf(
            "Txn of Rs 5,000 DECLINED due to wrong PIN" to "Rs 5,000 DECLINED",
            "Your card ending 4821 is BLOCKED. Reset PIN at branch" to "is BLOCKED.",
            "Rs 5000 DEBITED from a/c XX4821. Never share OTP" to "Rs 5000 DEBITED from a/c",
            "Password reset FAILED for user RAHUL" to "reset FAILED for user RAHUL",
            "Paid 1500 to Rahul, balance Rs 15. Never share UPI PIN" to "Paid 1500 to Rahul, balance Rs 15.",
            "Use coupon code: DIWALI20 for 20% off" to "code: DIWALI20 for 20% off",
            "Delivery to PIN code: 560034 by 16 Nov" to "PIN code: 560034 by 16 Nov",
        )) assertTrue("$text → ${r(sms, "AD-X", text).text}", r(sms, "AD-X", text).text.contains(kept))
        // "never share your OTP" advice alone does not turn a balance alert into a code message
        assertEquals("Avl bal Rs 12,345 as of today. Do not share your OTP with anyone",
            r(sms, "AD-X", "Avl bal Rs 12,345 as of today. Do not share your OTP with anyone").text)
    }

    @Test fun `finance pin matches the app manager list`() {
        assertTrue(com.unoone.agent.safety.FinanceApps.isFinancial("net.one97.paytm"))
        assertTrue(com.unoone.agent.safety.FinanceApps.isFinancial("com.x.y", "My Bank"))
        assertFalse(com.unoone.agent.safety.FinanceApps.isFinancial("com.whatsapp", "WhatsApp"))
    }

    @Test fun `redaction stays fast on hostile input of any shape`() {
        val shapes = listOf("code " + "1 ".repeat(20_000), "x".repeat(40_000) + "4821", "a/c" + " ".repeat(40_000) + "1",
            "otp " + "9".repeat(40_000), "card " + "no ".repeat(20_000), "*".repeat(40_000), "4111 ".repeat(10_000))
        val start = System.nanoTime()
        for (s in shapes) { r(sms, s.take(160), s.take(300)); r("com.sbi.app", "t", s) }
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("took $ms ms", ms < 3_000)
    }
}
