package ai.antigem.data.agent.agy

import android.content.Context
import ai.antigem.data.local.LocalEnvironmentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Native Antigravity OAuth and live quota access. It never writes the active OAuth token. */
object AgyQuotaHelper {
    private const val REDIRECT_URI = "http://localhost:43123/oauth-callback"
    private const val OAUTH_CONFIG_ERROR = "Configure ~/.gemini/agy-oauth-client.json (client_id, client_secret) to add accounts without switching"
    private const val EXPIRED_TOKEN_ERROR = "Add ~/.gemini/agy-oauth-client.json to refresh expired tokens"
    private const val SCOPE = "openid email profile https://www.googleapis.com/auth/aicode https://www.googleapis.com/auth/cclog https://www.googleapis.com/auth/cloud-platform https://www.googleapis.com/auth/experimentsandconfigs https://www.googleapis.com/auth/userinfo.email https://www.googleapis.com/auth/userinfo.profile"
    private const val API = "https://cloudcode-pa.googleapis.com/v1internal:"
    private val jsonMedia = "application/json".toMediaType()
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).writeTimeout(30, TimeUnit.SECONDS).build()

    data class AuthUrl(val url: String, val codeVerifier: String)
    data class OAuthClientConfig(val clientId: String, val clientSecret: String)
    data class ModelQuota(val id: String, val name: String, val remainingPercent: Int, val resetTime: String?)
    data class Quota(val remainingPercent: Int, val resetTime: String?, val model: String)
    data class AccountQuota(val email: String, val quota: Quota?, val error: String? = null)

    fun parseAuthorizationCode(input: String): String {
        val value = input.trim()
        if (!value.contains("code=")) return value
        val query = if (value.startsWith("http", ignoreCase = true)) {
            runCatching { java.net.URI(value).rawQuery.orEmpty() }.getOrElse { value.substringAfterLast('?') }
        } else value.substringAfterLast('?')
        val parameters = query.split('&').mapNotNull { part ->
            val key = part.substringBefore('=')
            val valuePart = part.substringAfter('=', "")
            runCatching {
                java.net.URLDecoder.decode(key, Charsets.UTF_8.name()) to
                    java.net.URLDecoder.decode(valuePart, Charsets.UTF_8.name())
            }.getOrNull()
        }.toMap()
        parameters["error"]?.let { throw IllegalArgumentException("Google returned: $it") }
        return parameters["code"].orEmpty()
    }

    fun pkceChallenge(verifier: String): String = Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.UTF_8))
    )

    fun loadOAuthClient(context: Context): OAuthClientConfig? {
        val geminiDir = File(LocalEnvironmentManager.getHomeDir(context), ".gemini")
        return listOf("agy-oauth-client.json", "oauth_client.json")
            .asSequence()
            .map { File(geminiDir, it) }
            .filter(File::isFile)
            .mapNotNull { file -> runCatching { parseOAuthClientConfig(file.readText()) }.getOrNull() }
            .firstOrNull()
    }

    internal fun parseOAuthClientConfig(json: String): OAuthClientConfig? = runCatching {
        JSONObject(json).let { obj ->
            val clientId = obj.optString("client_id").trim()
            val clientSecret = obj.optString("client_secret").trim()
            if (clientId.isBlank() || clientSecret.isBlank()) null else OAuthClientConfig(clientId, clientSecret)
        }
    }.getOrNull()

    fun buildSaveOnlyAuthUrl(context: Context): AuthUrl {
        val client = loadOAuthClient(context) ?: throw IllegalStateException(OAUTH_CONFIG_ERROR)
        return buildSaveOnlyAuthUrl(client.clientId)
    }

    internal fun buildSaveOnlyAuthUrl(clientId: String): AuthUrl {
        val verifier = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val codeVerifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifier)
        val query = listOf(
            "client_id" to clientId, "redirect_uri" to REDIRECT_URI, "response_type" to "code",
            "access_type" to "offline", "prompt" to "consent select_account", "scope" to SCOPE,
            "code_challenge" to pkceChallenge(codeVerifier), "code_challenge_method" to "S256",
            "state" to "uf_${System.currentTimeMillis()}"
        ).joinToString("&") { "${java.net.URLEncoder.encode(it.first, "UTF-8") }=${java.net.URLEncoder.encode(it.second, "UTF-8")}" }
        return AuthUrl("https://accounts.google.com/o/oauth2/v2/auth?$query", codeVerifier)
    }

    suspend fun finishSaveOnlyOAuth(context: Context, callbackUrlOrCode: String, codeVerifier: String): String = withContext(Dispatchers.IO) {
        val client = loadOAuthClient(context) ?: throw IllegalStateException(OAUTH_CONFIG_ERROR)
        val code = parseAuthorizationCode(callbackUrlOrCode).ifBlank { throw IllegalArgumentException("Could not find authorization code") }
        val body = FormBody.Builder().add("client_id", client.clientId).add("client_secret", client.clientSecret).add("code", code)
            .add("redirect_uri", REDIRECT_URI).add("grant_type", "authorization_code").add("code_verifier", codeVerifier).build()
        val response = http.newCall(Request.Builder().url("https://oauth2.googleapis.com/token").post(body).build()).execute().use { r ->
            val text = r.body?.string().orEmpty(); if (!r.isSuccessful) throw IllegalStateException(JSONObject(text).optString("error_description", "Token exchange failed")); JSONObject(text)
        }
        val refresh = response.optString("refresh_token").ifBlank { throw IllegalStateException("Token exchange returned no refresh token") }
        val email = jwtEmail(response.optString("id_token")) ?: throw IllegalStateException("Google token did not include an email address")
        val wrapper = JSONObject().put("token", JSONObject().put("access_token", response.optString("access_token"))
            .put("token_type", response.optString("token_type", "Bearer")).put("refresh_token", refresh)
            .put("expiry", java.time.Instant.now().plusSeconds(response.optLong("expires_in", 3599)).toString()).put("expires_in", response.optLong("expires_in", 3599)))
            .put("auth_method", "consumer").put("id_token_email", email)
        val safeName = email.lowercase().replace(Regex("[^a-z0-9@._-]+"), "_").ifBlank { "account" }
        val file = File(LocalEnvironmentManager.getHomeDir(context), ".gemini/antigem-accounts/$safeName.json")
        file.parentFile?.mkdirs()
        val old = if (file.isFile) runCatching { JSONObject(file.readText()) }.getOrNull() else null
        val now = System.currentTimeMillis()
        val record = JSONObject().put("name", old?.optString("name").orEmpty().ifBlank { email }).put("email", email)
            .put("savedAt", old?.optLong("savedAt", now) ?: now).put("usedAt", old?.optLong("usedAt", now) ?: now).put("token", wrapper)
        file.writeText(record.toString(2)); email
    }

    suspend fun fetchQuotas(context: Context): List<AccountQuota> = withContext(Dispatchers.IO) {
        val dir = File(LocalEnvironmentManager.getHomeDir(context), ".gemini/antigem-accounts")
        dir.listFiles { f -> f.isFile && f.extension.equals("json", true) }.orEmpty().map { file ->
            val raw = runCatching { JSONObject(file.readText()) }.getOrElse { return@map AccountQuota(file.nameWithoutExtension, null, "Invalid account file") }
            val email = raw.optString("email", file.nameWithoutExtension)
            val token = raw.optJSONObject("token")?.optJSONObject("token") ?: raw.optJSONObject("token")
            val access = token?.optString("access_token").orEmpty()
            val refresh = token?.optString("refresh_token").orEmpty()
            val client = loadOAuthClient(context)
            runCatching {
                val (quota, refreshed) = fetchQuota(access, token?.optString("expiry").orEmpty(), refresh, client)
                refreshed?.let { saveRefreshedAccessToken(file, raw, it) }
                AccountQuota(email, quota, null)
            }.getOrElse { AccountQuota(email, null, it.message ?: "Quota unavailable") }
        }
    }

    private data class RefreshedAccessToken(val value: String, val expiry: String, val expiresIn: Long)
    private class ApiHttpException(val status: Int, message: String) : IllegalStateException(message)

    private fun fetchQuota(accessToken: String, expiry: String, refreshToken: String, client: OAuthClientConfig?): Pair<Quota?, RefreshedAccessToken?> {
        val expired = accessToken.isBlank() || isExpired(expiry)
        val (token, refreshed) = if (expired) {
            val availableClient = client ?: error(EXPIRED_TOKEN_ERROR)
            refreshAccessToken(refreshToken, availableClient)
        } else {
            try {
                return fetchQuotaWithAccessToken(accessToken) to null
            } catch (e: ApiHttpException) {
                if (e.status != 401) throw e
                val availableClient = client ?: error(EXPIRED_TOKEN_ERROR)
                refreshAccessToken(refreshToken, availableClient)
            }
        }
        return fetchQuotaWithAccessToken(token) to refreshed
    }

    private fun refreshAccessToken(refreshToken: String, client: OAuthClientConfig): Pair<String, RefreshedAccessToken> {
        if (refreshToken.isBlank()) error("Missing refresh token")
        val response = postForm("https://oauth2.googleapis.com/token", FormBody.Builder().add("client_id", client.clientId).add("client_secret", client.clientSecret).add("refresh_token", refreshToken).add("grant_type", "refresh_token").build())
        val accessToken = response.optString("access_token").ifBlank { error("Token refresh returned no access token") }
        val expiresIn = response.optLong("expires_in", 3599)
        val expiry = java.time.Instant.now().plusSeconds(expiresIn).toString()
        val refreshed = RefreshedAccessToken(accessToken, expiry, expiresIn)
        return accessToken to refreshed
    }

    private fun fetchQuotaWithAccessToken(token: String): Quota? {
        val load = postApi(token, "loadCodeAssist", JSONObject().put("metadata", JSONObject().put("ideType", "ANTIGRAVITY")))
        val project = load.optString("cloudaicompanionProject")
        val models = postApi(token, "fetchAvailableModels", if (project.isBlank()) JSONObject() else JSONObject().put("project", project)).optJSONObject("models") ?: return null
        val quotas = models.keys().asSequence().mapNotNull { id -> models.optJSONObject(id)?.let { model -> val q = model.optJSONObject("quotaInfo") ?: return@mapNotNull null; ModelQuota(id, model.optString("displayName"), (q.optDouble("remainingFraction", 0.0) * 100).toInt().coerceIn(0, 100), q.optString("resetTime").takeIf(String::isNotBlank)) } }.toList()
        return lowestModelQuota(quotas)
    }

    private fun isExpired(expiry: String): Boolean {
        if (expiry.isBlank()) return false
        val instant = runCatching { java.time.Instant.parse(expiry) }.getOrNull()
            ?: expiry.toLongOrNull()?.let { epoch -> java.time.Instant.ofEpochMilli(epoch) }
            ?: return false
        return !instant.isAfter(java.time.Instant.now().plusSeconds(30))
    }

    private fun saveRefreshedAccessToken(file: File, raw: JSONObject, refreshed: RefreshedAccessToken) {
        val outer = raw.optJSONObject("token") ?: return
        val token = outer.optJSONObject("token") ?: outer
        token.put("access_token", refreshed.value).put("expiry", refreshed.expiry).put("expires_in", refreshed.expiresIn)
        file.writeText(raw.toString(2))
    }

    internal fun lowestModelQuota(models: List<ModelQuota>): Quota? = models.minByOrNull { it.remainingPercent }?.let { Quota(it.remainingPercent, it.resetTime, it.name) }
    private fun postForm(url: String, body: okhttp3.RequestBody): JSONObject = http.newCall(Request.Builder().url(url).post(body).build()).execute().use { r -> val text = r.body?.string().orEmpty(); if (!r.isSuccessful) error("HTTP ${r.code}"); JSONObject(text) }
    private fun postApi(token: String, method: String, payload: JSONObject): JSONObject = http.newCall(Request.Builder().url(API + method).header("Authorization", "Bearer $token").header("User-Agent", "antigravity").post(payload.toString().toRequestBody(jsonMedia)).build()).execute().use { r -> val text = r.body?.string().orEmpty(); if (!r.isSuccessful) throw ApiHttpException(r.code, "$method ${r.code}"); JSONObject(text) }
    private fun jwtEmail(token: String): String? = runCatching { val p = token.split('.')[1].replace('-', '+').replace('_', '/').let { it + "=".repeat((4 - it.length % 4) % 4) }; JSONObject(String(Base64.getDecoder().decode(p), Charsets.UTF_8)).optString("email").trim().takeIf(String::isNotBlank) }.getOrNull()
}
