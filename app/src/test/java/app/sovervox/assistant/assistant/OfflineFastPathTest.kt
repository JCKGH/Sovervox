package app.sovervox.assistant.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineFastPathTest {
    @Test
    fun matchesUnambiguousLocalCommands() {
        assertEquals(OfflineAction.Flashlight(true), OfflineFastPath.match("Turn on the flashlight"))
        assertEquals(OfflineAction.Flashlight(false), OfflineFastPath.match("flashlight off"))
        assertEquals(OfflineAction.SetTimer(300, null), OfflineFastPath.match("Set a timer for 5 minutes"))
        assertEquals(OfflineAction.SetTimer(90, "pasta"), OfflineFastPath.match("start a pasta timer for 1 minute and 30 seconds"))
        assertEquals(OfflineAction.SetAlarm(7, 30), OfflineFastPath.match("Set an alarm for 7:30 am"))
        assertEquals(OfflineAction.SetAlarm(19, 0), OfflineFastPath.match("Set alarm for 7 pm"))
        assertEquals(OfflineAction.Media("pause"), OfflineFastPath.match("pause music"))
        assertEquals(OfflineAction.Media("next"), OfflineFastPath.match("skip track"))
    }

    @Test
    fun rejectsAmbiguousOrCompoundUtterancesSoTheyGoToLlm() {
        assertNull(OfflineFastPath.match("Set a timer for 5 minutes and turn off the kitchen lights"))
        assertNull(OfflineFastPath.match("Call Mom"))
        assertNull(OfflineFastPath.match("What is on my screen?"))
        assertNull(OfflineFastPath.match("Remind me to buy milk tomorrow at 9am"))
        assertNull(OfflineFastPath.match("Set an alarm for 25:00"))
    }
}
