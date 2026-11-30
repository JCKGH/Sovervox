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
}
