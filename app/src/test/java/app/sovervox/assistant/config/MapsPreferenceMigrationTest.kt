package app.sovervox.assistant.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MapsPreferenceMigrationTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val configFile get() = File(app.filesDir, "sovervox_config.json")

    @Test
    fun newInstallUsesSystemDefaultMapsApp() {
        val cfg = SovervoxConfig()
        assertEquals("", cfg.preferredMapsPackage)
        assertFalse(cfg.preferredMapsPackageExplicit)
    }

    @Test
    fun legacyImplicitHereDefaultMigratesToSystemDefault() {
        configFile.parentFile?.mkdirs()
        configFile.writeText("""{"preferredMapsPackage":"com.here.app.maps"}""")
        val cfg = ConfigStore.load(app)
        assertEquals("", cfg.preferredMapsPackage)
        assertFalse(cfg.preferredMapsPackageExplicit)
    }

    @Test
    fun explicitHereSelectionSurvivesReload() {
        ConfigStore.save(
            app,
            SovervoxConfig(preferredMapsPackage = "com.here.app.maps", preferredMapsPackageExplicit = true),
        )
        val cfg = ConfigStore.load(app)
        assertEquals("com.here.app.maps", cfg.preferredMapsPackage)
        assertTrue(cfg.preferredMapsPackageExplicit)
    }

    @Test
    fun explicitGoogleMapsSelectionSurvivesReload() {
        ConfigStore.save(
            app,
            SovervoxConfig(preferredMapsPackage = "com.google.android.apps.maps", preferredMapsPackageExplicit = true),
        )
        val cfg = ConfigStore.load(app)
        assertEquals("com.google.android.apps.maps", cfg.preferredMapsPackage)
        assertTrue(cfg.preferredMapsPackageExplicit)
    }
}
