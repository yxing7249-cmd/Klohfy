package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** v4.2.26: OTP pill, poll backoff, media position/dedupe. */
class Logic438Test {

    // ---- OTP extraction ----
    @Test fun otpKeywordBefore() {
        assertEquals("482913",
            OtpLogic.extract("Your OTP is 482913. Do not share it."))
        assertEquals("1234",
            OtpLogic.extract("1234 is your verification code"))
        assertEquals("987654",
            OtpLogic.extract("Use code 987654 to log in"))
        assertEquals("445566",
            OtpLogic.extract("Your one-time passcode: 445566"))
    }

    @Test fun otpGrouped() {
        assertEquals("123456",
            OtpLogic.extract("OTP: 123 456 valid for 10 minutes"))
        assertEquals("123456",
            OtpLogic.extract("Your code is 123-456"))
    }

    @Test fun otpNoKeywordNoCode() {
        assertNull(OtpLogic.extract("Your order 482913 has shipped"))
        assertNull(OtpLogic.extract("Meeting at 123456 street"))
        assertNull(OtpLogic.extract("Call 9876543210 now"))
        assertNull(OtpLogic.extract(""))
    }

    @Test fun otpRejectsMoneyPercentPhone() {
        assertNull(OtpLogic.extract("Your code applied: ₹123456 off"))
        assertNull(OtpLogic.extract(
            "Use code SAVE50 for fifty percent off on your next order 123456"))
        // 10-digit phone near keyword is not a 4-8 digit code
        assertNull(OtpLogic.extract("OTP sent to 9876543210"))
    }

    @Test fun otpFarKeywordIgnored() {
        val filler = "x".repeat(80)
        assertNull(OtpLogic.extract("OTP $filler 123456"))
    }

    @Test fun otpFirstFieldWins() {
        assertEquals("111222", OtpLogic.extractFrom(
            "Your OTP is 111222", "Your OTP is 333444"))
        assertEquals("333444", OtpLogic.extractFrom(
            "no code here", "Your OTP is 333444"))
        assertNull(OtpLogic.extractFrom("hello", "world"))
    }

    @Test fun otpEightDigit() {
        assertEquals("12345678",
            OtpLogic.extract("Security code: 12345678"))
    }

    // ---- Poll backoff ----
    @Test fun gateBackoff() {
        assertEquals(5000L, PollBackoffLogic.gateDelayMs(false, true, true))
        assertEquals(5000L, PollBackoffLogic.gateDelayMs(true, false, true))
        assertEquals(3000L, PollBackoffLogic.gateDelayMs(true, true, true))
        assertEquals(1000L, PollBackoffLogic.gateDelayMs(true, true, false))
    }

    @Test fun mediaBackoff() {
        // master/integration off, gate hidden: slow
        assertEquals(5000L, PollBackoffLogic.mediaDelayMs(false, true, false, true, false))
        assertEquals(5000L, PollBackoffLogic.mediaDelayMs(true, false, false, true, false))
        assertEquals(5000L, PollBackoffLogic.mediaDelayMs(true, true, true, true, false))
        // no session: 4s (transport notif refreshes instantly)
        assertEquals(4000L, PollBackoffLogic.mediaDelayMs(true, true, false, false, false))
        // art still missing: keep 1s retry
        assertEquals(1000L, PollBackoffLogic.mediaDelayMs(true, true, false, true, true))
        // steady session with art: 5s, callbacks carry changes
        assertEquals(5000L, PollBackoffLogic.mediaDelayMs(true, true, false, true, false))
    }

    @Test fun bannerBackoff() {
        assertEquals(60000L, PollBackoffLogic.bannerVerifyDelayMs(0))
        assertEquals(120000L, PollBackoffLogic.bannerVerifyDelayMs(1))
        assertEquals(120000L, PollBackoffLogic.bannerVerifyDelayMs(2))
        assertEquals(240000L, PollBackoffLogic.bannerVerifyDelayMs(3))
        assertEquals(240000L, PollBackoffLogic.bannerVerifyDelayMs(99))
    }

    // ---- Media position anchor ----
    @Test fun positionDerivesFromAnchor() {
        // Published at anchor 10_000 with position 60s, playing:
        // 30s later the card shows 90s with no republish.
        assertEquals(90_000L, MediaPositionLogic.currentMs(
            60_000, 10_000, 40_000, playing = true, durationMs = 200_000))
        // Paused never advances.
        assertEquals(60_000L, MediaPositionLogic.currentMs(
            60_000, 10_000, 40_000, playing = false, durationMs = 200_000))
        // No anchor (preview): position as-is.
        assertEquals(60_000L, MediaPositionLogic.currentMs(
            60_000, 0, 40_000, playing = true, durationMs = 200_000))
        // Clamped to duration.
        assertEquals(200_000L, MediaPositionLogic.currentMs(
            190_000, 10_000, 40_000, playing = true, durationMs = 200_000))
    }

    @Test fun signatureExcludesPosition() {
        val a = MediaPositionLogic.signature(
            "pkg", "t", "a", 200_000, true, false, "300x300")
        val b = MediaPositionLogic.signature(
            "pkg", "t", "a", 200_000, true, false, "300x300")
        assertEquals(a, b)
        // Play-state / track / art changes must republish.
        assert(a != MediaPositionLogic.signature(
            "pkg", "t", "a", 200_000, false, false, "300x300"))
        assert(a != MediaPositionLogic.signature(
            "pkg", "t2", "a", 200_000, true, false, "300x300"))
        assert(a != MediaPositionLogic.signature(
            "pkg", "t", "a", 200_000, true, false, "none"))
    }
}
