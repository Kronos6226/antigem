package ai.antigem.data.codex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexAccountsTest {
    @Test
    fun parsesCodexClaimsFromIdToken() {
        val token = TestJwt.token("""{"email":"a@example.com","name":"Ada","https://api.openai.com/auth":{"chatgpt_plan_type":"plus","chatgpt_account_id":"acct-1"}}""")
        val claims = CodexAccounts.parseJwtClaims(token)
        assertEquals("a@example.com", claims.email)
        assertEquals("Ada", claims.name)
        assertEquals("plus", claims.plan)
        assertEquals("acct-1", claims.accountId)
    }

    @Test
    fun deduplicatesProfilesByEmailAndAccountId() {
        val a = CodexAccounts.Account("First", "a@example.com", "acct-1", "", "{}", 1, 1)
        val b = a.copy(label = "Imported", authJson = "{\"new\":true}")
        val c = a.copy(email = "b@example.com", accountId = "acct-2")
        val result = CodexAccounts.deduplicateAccounts(listOf(a, b, c))
        assertEquals(2, result.size)
        assertEquals("Imported", result.first().label)
    }

    @Test
    fun calculatesWorstWindowAsHighestUsedPercent() {
        val usage = CodexAccounts.worstWindowUsage(
            """{"rate_limit":{"primary_window":{"used_percent":12,"reset_at":100},"secondary_window":{"used_percent":76,"reset_at":200}}}"""
        )
        assertEquals(24, usage.remainingPercent)
        assertEquals(200L, usage.resetAt)
        assertTrue(usage.hasLimit)
    }
}

private object TestJwt {
    fun token(payload: String): String {
        val enc = java.util.Base64.getUrlEncoder().withoutPadding()
        return "${enc.encodeToString("{}".toByteArray())}.${enc.encodeToString(payload.toByteArray())}.sig"
    }
}
