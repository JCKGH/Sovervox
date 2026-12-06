package app.sovervox.assistant.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceConfirmParserTest {
    @Test
    fun plainApprovalsAndDeclinesParse() {
        assertEquals(true, VoiceConfirm.parse("yes"))
        assertEquals(true, VoiceConfirm.parse("Yeah, go ahead"))
        assertEquals(true, VoiceConfirm.parse("okay"))
        assertEquals(true, VoiceConfirm.parse("sure, do it"))
        assertEquals(true, VoiceConfirm.parse("yes, send it"))
        assertEquals(false, VoiceConfirm.parse("no"))
        assertEquals(false, VoiceConfirm.parse("cancel"))
        assertEquals(false, VoiceConfirm.parse("nope"))
    }

    @Test
    fun negationsContainingActionVerbsDecline() {
        // Regression: the approve list used to match "send"/"call" inside a refusal.
        assertEquals(false, VoiceConfirm.parse("no, don't send it"))
        assertEquals(false, VoiceConfirm.parse("don't call her"))
        assertEquals(false, VoiceConfirm.parse("do not send"))
        assertEquals(false, VoiceConfirm.parse("dont call")) // STT often drops the apostrophe
        assertEquals(false, VoiceConfirm.parse("wait, not yet"))
    }

    @Test
    fun declinesWinOverMixedApprovals() {
        assertEquals(false, VoiceConfirm.parse("yes... no, cancel"))
        assertEquals(false, VoiceConfirm.parse("don't do it"))
    }

    @Test
    fun indecisionKeepsTheCardUp() {
        assertNull(VoiceConfirm.parse(""))
        assertNull(VoiceConfirm.parse("maybe later"))
        assertNull(VoiceConfirm.parse("hmm"))
    }
}
