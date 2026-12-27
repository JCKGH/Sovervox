package app.sovervox.assistant.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsHelperTest {
    @Test
    fun matchesAccentedNamesWithHighConfidence() {
        val (score, conf) = ContactsHelper.scoreCandidate("Cafe", "Café")
        assertEquals(100, score)
        assertEquals(MatchConfidence.HIGH, conf)

        val (firstScore, firstConf) = ContactsHelper.scoreCandidate("Cafe", "Café Fixture")
        assertTrue(firstScore >= 90)
        assertEquals(MatchConfidence.HIGH, firstConf)
    }

    @Test
    fun fuzzyMatchesMisspellingsWithFuzzyConfidenceSoAppAsksUser() {
        val (score, conf) = ContactsHelper.scoreCandidate("Cafi", "Café")
        assertTrue("Expected fuzzy match score > 0, got $score", score > 0)
        assertEquals(MatchConfidence.FUZZY, conf)

        val (phScore, phConf) = ContactsHelper.scoreCandidate("Kodelet", "Codelet")
        assertTrue("Expected phonetic/fuzzy match score > 0, got $phScore", phScore > 0)
        assertEquals(MatchConfidence.FUZZY, phConf)
    }

    @Test
    fun rejectsUnrelatedNames() {
        val (score, _) = ContactsHelper.scoreCandidate("Cafe", "North Depot")
        assertEquals(0, score)
    }

    @Test
    fun formatsFormattedAddressFromContactsProvider() {
        val formatted = ContactsHelper.formatPostalAddress(
            formatted = "123 Main St, Fairfax, VA 22030",
            street = null,
            poBox = null,
            neighborhood = null,
            city = null,
            region = null,
            postcode = null,
            country = null,
        )
        assertEquals("123 Main St, Fairfax, VA 22030", formatted)
    }

    @Test
    fun buildsAddressWhenDavxOnlyFillsComponentColumns() {
        val formatted = ContactsHelper.formatPostalAddress(
            formatted = "",
            street = "123 Main St\nApt 4",
            poBox = null,
            neighborhood = null,
            city = "Fairfax",
            region = "VA",
            postcode = "22030",
            country = "United States",
        )
        assertEquals("123 Main St Apt 4, Fairfax, VA 22030, United States", formatted)
    }

    @Test
    fun emptyAddressColumnsYieldEmptyString() {
        assertEquals(
            "",
            ContactsHelper.formatPostalAddress(null, null, null, null, null, null, null, null),
        )
    }

    @Test
    fun lookupJsonIncludesLabeledAddresses() {
        val json = ContactsHelper.lookupJson(
            listOf(
                ContactResult(
                    id = 7,
                    displayName = "Jane Doe",
                    phones = listOf("Mobile" to "+15551234567"),
                    emails = listOf("jane@example.com"),
                    addresses = listOf(
                        ContactAddress("Home", "123 Main St, Fairfax, VA 22030"),
                        ContactAddress("Work", "456 Office Way, Reston, VA 20190"),
                    ),
                    score = 100,
                    confidence = MatchConfidence.HIGH,
                ),
            ),
        )
        val item = org.json.JSONArray(json).getJSONObject(0)
        val addresses = item.getJSONArray("addresses")
        assertEquals(2, addresses.length())
        assertEquals("Home", addresses.getJSONObject(0).getString("label"))
        assertEquals("123 Main St, Fairfax, VA 22030", addresses.getJSONObject(0).getString("address"))
        assertEquals("Work", addresses.getJSONObject(1).getString("label"))

        val noAddress = org.json.JSONArray(
            ContactsHelper.lookupJson(
                listOf(
                    ContactResult(
                        id = 8,
                        displayName = "Phone Only",
                        phones = listOf("Mobile" to "+15557654321"),
                        emails = emptyList(),
                    ),
                ),
            ),
        ).getJSONObject(0)
        assertTrue(!noAddress.has("addresses"))
    }
}
