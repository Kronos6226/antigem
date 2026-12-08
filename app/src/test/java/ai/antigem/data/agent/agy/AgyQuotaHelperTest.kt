package ai.antigem.data.agent.agy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgyQuotaHelperTest {
    @Test
    fun parsesOAuthClientConfigurationAndRejectsIncompleteValues() {
        assertEquals(
            AgyQuotaHelper.OAuthClientConfig("client-id", "client-secret"),
            AgyQuotaHelper.parseOAuthClientConfig("{\"client_id\":\"client-id\",\"client_secret\":\"client-secret\"}")
        )
        assertNull(AgyQuotaHelper.parseOAuthClientConfig("{\"client_id\":\"client-id\"}"))
        assertNull(AgyQuotaHelper.parseOAuthClientConfig("not json"))
    }

    @Test
    fun saveOnlyAuthUrlIncludesConfiguredClientId() {
        val authUrl = AgyQuotaHelper.buildSaveOnlyAuthUrl("client-id")
        assertNotNull(authUrl.codeVerifier)
        assertTrue(authUrl.url.contains("client_id=client-id"))
    }

    @Test
    fun parsesCallbackUrlAndRawCode() {
        assertEquals("abc 123", AgyQuotaHelper.parseAuthorizationCode("http://localhost:43123/oauth-callback?code=abc+123&state=x"))
        assertEquals("raw-code", AgyQuotaHelper.parseAuthorizationCode("raw-code"))
    }

    @Test
    fun pkceChallengeUsesBase64UrlSha256() {
        assertEquals(
            "E9Melhoa2Oedc9DJqJ3Vb5M6hQ3VfQfV9VYVYJw3w7I",
            AgyQuotaHelper.pkceChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        )
    }

    @Test
    fun lowestModelQuotaReturnsMinimumAndReset() {
        val result = AgyQuotaHelper.lowestModelQuota(
            listOf(
                AgyQuotaHelper.ModelQuota("a", "A", 82, "later"),
                AgyQuotaHelper.ModelQuota("b", "B", 17, "soon"),
                AgyQuotaHelper.ModelQuota("c", "C", 44, null)
            )
        )
        assertEquals(17, result?.remainingPercent)
        assertEquals("soon", result?.resetTime)
        assertNull(AgyQuotaHelper.lowestModelQuota(emptyList()))
    }
}
