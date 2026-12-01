package app.sovervox.assistant.integrations

import app.sovervox.assistant.llm.OpenAiClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class IntegrationsTest {
    @Test
    fun nextcloudBuildsAndCompletesVtodoIcs() {
        val now = ZonedDateTime.of(2026, 11, 27, 15, 0, 0, 0, ZoneOffset.UTC)
        val ics = NextcloudCalDavClient.buildVtodoIcs(
            uid = "sovervox-123",
            summary = "Buy milk, eggs",
            dueIso = "2026-11-28T10:00:00Z",
            notes = "Whole milk",
            nowUtc = now,
        )
        assertTrue(ics.contains("BEGIN:VTODO"))
        assertTrue(ics.contains("UID:sovervox-123"))
        assertTrue(ics.contains("SUMMARY:Buy milk\\, eggs"))
        assertTrue(ics.contains("DUE:20261128T100000Z"))
        assertTrue(ics.contains("STATUS:NEEDS-ACTION"))

        val done = NextcloudCalDavClient.markVtodoCompleted(ics, now.plusHours(1))
        assertTrue(done.contains("STATUS:COMPLETED"))
        assertTrue(done.contains("PERCENT-COMPLETE:100"))
        assertTrue(done.contains("COMPLETED:20261127T160000Z"))
    }

    @Test
    fun nextcloudParsesPropfindAndReportXml() {
        val propfind = """
            <d:multistatus xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
              <d:response>
                <d:href>/remote.php/dav/calendars/alice/personal/</d:href>
                <d:propstat><d:prop>
                  <d:displayname>Personal</d:displayname>
                  <c:supported-calendar-component-set><c:comp name="VEVENT"/></c:supported-calendar-component-set>
                </d:prop></d:propstat>
              </d:response>
              <d:response>
                <d:href>/remote.php/dav/calendars/alice/reminders/</d:href>
                <d:propstat><d:prop>
                  <d:displayname>Reminders</d:displayname>
                  <c:supported-calendar-component-set><c:comp name="VTODO"/></c:supported-calendar-component-set>
                </d:prop></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()
        val lists = NextcloudCalDavClient.parseTaskListsFromPropfind(propfind)
        assertEquals(1, lists.size)
        assertEquals("Reminders", lists[0].name)

        val report = """
            <d:multistatus xmlns:d="DAV:" xmlns:cal="urn:ietf:params:xml:ns:caldav">
              <d:response>
                <d:href>/remote.php/dav/calendars/alice/reminders/item1.ics</d:href>
                <d:propstat><d:prop>
                  <cal:calendar-data>BEGIN:VCALENDAR
BEGIN:VTODO
UID:uid-1
SUMMARY:Pay electric bill
STATUS:NEEDS-ACTION
DUE:20261129T180000Z
END:VTODO
END:VCALENDAR</cal:calendar-data>
                </d:prop></d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()
        val tasks = NextcloudCalDavClient.parseTasksFromReport(report)
        assertEquals(1, tasks.size)
        assertEquals("uid-1", tasks[0].uid)
        assertEquals("Pay electric bill", tasks[0].summary)
    }

    @Test
    fun homeAssistantListsAndCallsServices() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setBody(
                    """
                    [
                      {"entity_id":"light.kitchen","state":"off","attributes":{"friendly_name":"Kitchen Lights"}},
                      {"entity_id":"switch.coffee","state":"on","attributes":{"friendly_name":"Coffee Maker"}}
                    ]
                    """.trimIndent(),
                ),
            )
            server.enqueue(MockResponse().setBody("""[{"entity_id":"light.kitchen","state":"on"}]"""))

            val ha = HomeAssistantClient(OpenAiClient.defaultHttpClient())
            val found = ha.listEntities(server.url("").toString(), "tok", query = "kitchen", domain = "light").getOrThrow()
            assertEquals(1, found.size)
            assertEquals("light.kitchen", found[0].entityId)

            val call = HomeServiceCall.parse("light", "turn_on", "light.kitchen", """{"brightness_pct":80}""")
            val called = ha.callService(server.url("").toString(), "tok", call).getOrThrow()
            assertTrue(called.contains("light.turn_on"))
            val req = server.takeRequest()
            assertEquals("/api/states", req.path)
            val svcReq = server.takeRequest()
            assertEquals("/api/services/light/turn_on", svcReq.path)
            assertTrue(svcReq.body.readUtf8().contains("brightness_pct"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun calDavHrefResolverAllowsSameOriginAndRejectsCrossOriginExfiltration() {
        val ok = NextcloudCalDavClient.resolveSameOriginHref(
            "https://cloud.example.com",
            "/remote.php/dav/calendars/alice/tasks/item1.ics",
        )
        assertEquals("https://cloud.example.com/remote.php/dav/calendars/alice/tasks/item1.ics", ok)

        val sameFull = NextcloudCalDavClient.resolveSameOriginHref(
            "https://cloud.example.com:443/",
            "https://cloud.example.com/remote.php/dav/calendars/alice/tasks/",
        )
        assertEquals("https://cloud.example.com/remote.php/dav/calendars/alice/tasks/", sameFull)

        val evilHost = runCatching {
            NextcloudCalDavClient.resolveSameOriginHref("https://cloud.example.com", "https://attacker.example.org/steal")
        }
        assertTrue(evilHost.isFailure)

        val downgradeScheme = runCatching {
            NextcloudCalDavClient.resolveSameOriginHref("https://cloud.example.com", "http://cloud.example.com/remote.php/dav/")
        }
        assertTrue(downgradeScheme.isFailure)
    }
}
