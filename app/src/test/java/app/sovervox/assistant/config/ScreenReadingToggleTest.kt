package app.sovervox.assistant.config

import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenReadingToggleTest {

    @Test
    fun `screen reading is on by default so existing behaviour is unchanged`() {
        assertTrue(SovervoxConfig().screenReadingEnabled)
    }
}
