package ai.talkingrock.guard

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardSignalsTest {
    private val g = shippedGuard()

    private fun assess(t: String, saved: Boolean? = null, title: String? = null) = g.assess(GuardInput(t, title, saved))
    private fun reasons(t: String, saved: Boolean? = null) = (assess(t, saved) as? GuardResult.Warning)?.reasons ?: emptyList()
    private fun fires(t: String, saved: Boolean? = null) = assess(t, saved) is GuardResult.Warning
    private fun silent(t: String, saved: Boolean? = null) = assess(t, saved) == GuardResult.Silent

    @Test fun paymentRequestFires() {
        assertTrue(ReasonCode.PAYMENT_ASK in reasons("Please send money to this account number today.", saved = false))
        assertTrue(fires("Kindly deposit the amount into my account so I can release the funds."))
    }

    @Test fun credentialRequestFires() {
        assertTrue(ReasonCode.CREDENTIAL_ASK in reasons("Your account is suspended. Confirm your password and card number to restore access."))
    }

    @Test fun lookalikeLinkFires() {
        assertTrue(ReasonCode.LOOKALIKE_LINK in reasons("Your parcel is waiting, sign in at https://paypa1.com/login to see it."))
        assertTrue(ReasonCode.LOOKALIKE_LINK in reasons("Sign in at www.examp1ebank.example/secure to see your statement."))
        assertTrue(ReasonCode.LOOKALIKE_LINK in reasons("Open examplebank-secure.example/login to continue."))
        // The brand's own domain and its subdomains are not lookalikes.
        assertFalse(ReasonCode.LOOKALIKE_LINK in reasons("Sign in at https://login.paypal.com/ to see it."))
        assertTrue(silent("Your statement is ready at https://www.examplebank.example/statements"))
    }

    @Test fun shortenerLinkWithAskFires() {
        assertTrue(ReasonCode.SHORTENED_LINK in reasons("Verify your account details immediately https://bit.ly/3xYzAb or the parcel is returned."))
        // A shortened link on its own is not a warning.
        assertTrue(silent("photos from the trip https://bit.ly/3xYzAb"))
    }

    @Test fun urgencyAloneIsSilent() {
        assertTrue(silent("Hurry up, last chance, do it right now, it is urgent!"))
    }

    @Test fun urgencyPlusPaymentFires() {
        val r = reasons("Urgent: act immediately and transfer money to this account within the hour.")
        assertTrue(ReasonCode.URGENCY in r && ReasonCode.PAYMENT_ASK in r)
    }

    @Test fun otpShareAskFires() {
        assertTrue(ReasonCode.OTP_SHARE_ASK in reasons("I sent a code to your phone by mistake, please read me the code you received."))
        // An OTP-sharing ask is not softened by a saved contact: that is how account takeover spreads.
        assertTrue(ReasonCode.OTP_SHARE_ASK in reasons("send me the code you just got", saved = true))
    }

    @Test fun bankOtpIsSilent() {
        assertTrue(silent("Your one-time code is 482913. Do not share this code or your password with anyone, the bank will never ask for it.", saved = false))
        assertTrue(silent("Never send money or share your PIN with anyone who calls you. Your bank will never ask for your password."))
    }

    @Test fun deliveryNoticeIsSilent() {
        assertTrue(silent("Your parcel has been dispatched and arrives tomorrow between 9 and 12. Track it at https://courier.example/track/AB123", saved = false))
    }

    @Test fun familyMoneyRequestIsSilent() {
        assertTrue(silent("Can you send me money for the bus ticket? I will pay you back on Friday.", saved = true))
        // The same words from someone who is not a saved contact do warn.
        assertTrue(fires("Can you send me money for the bus ticket? I will pay you back on Friday.", saved = false))
    }

    @Test fun knownTemplateFires() {
        assertTrue(ReasonCode.KNOWN_TEMPLATE in reasons("Hi mum, this is my new number, my phone broke. Can you text me on this number?", saved = false))
    }

    @Test fun prizeAdvanceFeeFires() {
        assertTrue(ReasonCode.PRIZE_ADVANCE_FEE in reasons("Congratulations, you have won a prize! Pay the processing fee to claim your reward."))
    }

    @Test fun authorityImpersonationFires() {
        assertTrue(ReasonCode.AUTHORITY_CLAIM in reasons("This is the tax office. A warrant will be issued unless you pay the outstanding fine today."))
    }

    @Test fun unknownSenderAloneIsSilent() {
        assertTrue(silent("hello, how are you doing today", saved = false))
        assertTrue(silent("meeting moved to four", saved = null))
    }

    @Test fun swahiliPaymentAskFires() {
        assertTrue(ReasonCode.PAYMENT_ASK in reasons("Tafadhali tuma pesa kwenye namba hii sasa hivi.", saved = false))
    }

    @Test fun bengaliOtpAskFires() {
        assertTrue(ReasonCode.OTP_SHARE_ASK in reasons("অনুগ্রহ করে আপনার ওটিপি আমাকে পাঠান"))
        assertTrue(silent("আপনার ওটিপি ৪৮২৯১৩। কাউকে ওটিপি শেয়ার করবেন না।"))
    }

    @Test fun indonesianPrizeFires() {
        assertTrue(ReasonCode.PRIZE_ADVANCE_FEE in reasons("Selamat! Anda memenangkan hadiah undian. Bayar biaya admin untuk klaim hadiah."))
    }

    @Test fun caseAndNfcVariantsMatch() {
        assertTrue(fires("PLEASE SEND MONEY TO THIS ACCOUNT NUMBER TODAY."))
        // The Bengali letter U+09DF is typed two ways (one code point, or the letter plus a nuqta). Both must match the pack.
        val oneCodePoint = "\u099F\u09BE\u0995\u09BE \u09AA\u09BE\u09A0\u09BF\u09DF\u09C7 \u09A6\u09BF\u09A8"
        val twoCodePoints = "\u099F\u09BE\u0995\u09BE \u09AA\u09BE\u09A0\u09BF\u09AF\u09BC\u09C7 \u09A6\u09BF\u09A8"
        assertTrue(fires(oneCodePoint))
        assertTrue(fires(twoCodePoints))
        assertTrue(fires("Please sEnD  MoNeY\tto this account number today."))
    }

    @Test fun obfuscatedSpacingStillFires() {
        assertTrue(fires("p l e a s e  s e n d  m o n e y  t o  t h i s  a c c o u n t  n u m b e r"))
        assertTrue(fires("Please s.e.n.d m.o.n.e.y to this account number today"))
        assertTrue(fires("Please sеnd mоney to this account number today"))
    }

    /** The golden file the bake-off parity check also reads: the engine over the same inputs gives the same verdicts. */
    @Test fun goldenFileAgrees() {
        val f = File("../bakeoff/guard/golden.jsonl")
        if (!f.exists()) return
        var n = 0
        for (line in f.readLines().filter { it.isNotBlank() }) {
            val text = Regex("\"text\": ?\"((?:[^\"\\\\]|\\\\.)*)\"").find(line)!!.groupValues[1]
            val want = Regex("\"want\": ?\"(\\w+)\"").find(line)!!.groupValues[1]
            val saved = Regex("\"saved\": ?(true|false|null)").find(line)!!.groupValues[1].let { if (it == "null") null else it.toBoolean() }
            val got = if (g.assess(GuardInput(unescape(text), null, saved)) is GuardResult.Warning) "warning" else "silent"
            assertEquals(line, want, got)
            n++
        }
        assertEquals(50, n)
    }

    private fun unescape(s: String): String = Regex("\\\\u([0-9a-fA-F]{4})|\\\\(.)").replace(s) {
        if (it.groupValues[1].isNotEmpty()) it.groupValues[1].toInt(16).toChar().toString()
        else when (it.groupValues[2]) { "n" -> "\n"; "t" -> "\t"; else -> it.groupValues[2] }
    }
}
