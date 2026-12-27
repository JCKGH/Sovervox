package app.sovervox.assistant.system

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import app.sovervox.assistant.integrations.GeoPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
class MapsNavigationTest {
    private val place = GeoPlace("123 Main St, Fairfax, VA", 38.846223, -77.306374)

    @Test
    fun googleMapsGetsTurnByTurnNavigationScheme() {
        val intents = DeviceActions.mapsNavigationIntents(
            destinationQuery = "123 Main St, Fairfax, VA",
            place = place,
            mode = "driving",
            targetPackage = "com.google.android.apps.maps",
        )
        val first = intents.first()
        assertEquals(Intent.ACTION_VIEW, first.action)
        assertEquals("google.navigation", first.data?.scheme)
        assertTrue(first.data.toString().contains("q=38.846223,-77.306374"))
        assertTrue(first.data.toString().contains("mode=d"))
        assertEquals("com.google.android.apps.maps", first.`package`)
    }

    @Test
    fun googleMapsUsesEncodedAddressWithoutGeocodeAndMapsTravelModes() {
        val walking = DeviceActions.mapsNavigationIntents(
            destinationQuery = "1600 Amphitheatre Pkwy",
            place = null,
            mode = "walking",
            targetPackage = "com.google.android.apps.maps",
        ).first()
        assertEquals("google.navigation", walking.data?.scheme)
        assertTrue(walking.data.toString().contains("q=1600%20Amphitheatre%20Pkwy"))
        assertTrue(walking.data.toString().contains("mode=w"))

        val transit = DeviceActions.mapsNavigationIntents(
            destinationQuery = "Airport",
            place = null,
            mode = "transit",
            targetPackage = "com.google.android.apps.maps",
        ).first()
        assertTrue(transit.data.toString().contains("mode=r"))
    }

    @Test
    fun hereWeGoOnlyGetsHereSchemeWhenSelected() {
        val here = DeviceActions.mapsNavigationIntents(
            destinationQuery = "Home",
            place = place,
            mode = "transit",
            targetPackage = "com.here.app.maps",
        )
        assertEquals("here.directions", here.first().data?.scheme)
        assertEquals("com.here.app.maps", here.first().`package`)
        assertTrue(here.first().data.toString().contains("m=pt"))

        val googleTargetWithHereScheme = DeviceActions.mapsNavigationIntents(
            destinationQuery = "Home",
            place = place,
            mode = "driving",
            targetPackage = "com.google.android.apps.maps",
        )
        assertTrue(googleTargetWithHereScheme.none { it.data?.scheme == "here.directions" })
    }

    @Test
    fun systemDefaultLeavesGeoUnscopedForTheUsersDefaultMapsApp() {
        val intents = DeviceActions.mapsNavigationIntents(
            destinationQuery = "Home",
            place = place,
            mode = "driving",
            targetPackage = null,
        )
        assertTrue(intents.none { it.data?.scheme == "google.navigation" || it.data?.scheme == "here.directions" })
        val coordinateIntent = intents.first()
        assertEquals("geo", coordinateIntent.data?.scheme)
        assertNull(coordinateIntent.`package`)
        assertTrue(coordinateIntent.data.toString().startsWith("geo:38.846223,-77.306374"))
    }

    @Test
    fun otherMapsAppsReceiveScopedGeoIntent() {
        val osm = DeviceActions.mapsNavigationIntents(
            destinationQuery = "Home",
            place = place,
            mode = "bicycle",
            targetPackage = "net.osmand.plus",
        )
        assertEquals("geo", osm.first().data?.scheme)
        assertEquals("net.osmand.plus", osm.first().`package`)
    }

    @Test
    fun openMapsWithAmbiguousSystemDefaultLaunchesUnscopedGeoHost() {
        val app = RuntimeEnvironment.getApplication()
        val pm = shadowOf(app.packageManager)
        val google = ComponentName("com.google.android.apps.maps", "com.google.android.maps.MapsActivity")
        val organic = ComponentName("app.organicmaps", "app.organicmaps.SplashActivity")
        pm.addActivityIfNotPresent(google)
        pm.addActivityIfNotPresent(organic)
        val geoFilter = IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("geo")
        }
        pm.addIntentFilterForActivity(google, geoFilter)
        pm.addIntentFilterForActivity(organic, IntentFilter(geoFilter))
        // Simulate Android returning the ResolverActivity for the default-resolution probe while
        // queryIntentActivities still sees the installed geo handlers.
        val resolver = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "android"
                name = "com.android.internal.app.ResolverActivity"
            }
        }
        pm.addResolveInfoForIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")), resolver)

        var launched: Intent? = null
        val result = DeviceActions.openMaps(
            ctx = app,
            destinationQuery = "Home",
            place = place,
            mode = "driving",
            mapsPackage = "",
            launch = { launched = it },
        )
        assertTrue("openMaps should find a geo handler instead of erroring: $result", result.isSuccess)
        assertEquals("geo", launched?.data?.scheme)
        assertNull("ambiguous default must be left for Android's chooser", launched?.`package`)
    }
}
