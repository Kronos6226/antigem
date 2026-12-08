package ai.antigem.data.codex

import android.content.Context
import ai.antigem.data.agent.codex.CodexBridgeClient
import ai.antigem.data.local.LocalEnvironmentManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Native Codex account vault. The active auth file is never changed by device-login. */
object CodexAccounts {
    private const val CLIENT_ID = "app_EMoamEEZ73f0CkXaXp7hrann"
    private const val VERIFY_URL = "https://auth.openai.com/codex/device"
    private const val VAULT = ".codex/antigem-accounts/profiles.json"
    private val jsonType = "application/json".toMediaType()
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).build()

    data class Account(val label: String, val email: String, val accountId: String, val plan: String, val authJson: String, val savedAt: Long, val usedAt: Long, val usage: Usage? = null) {
        val key get() = "${email.trim().lowercase()}|$accountId"
        val auth get() = JSONObject(authJson)
    }
    data class Usage(val remainingPercent: Int, val resetAt: Long?, val hasLimit: Boolean = true, val refreshed: Boolean = false)
    data class Claims(val email: String, val name: String, val plan: String, val accountId: String)
    data class DeviceLogin(val deviceAuthId: String, val userCode: String, val intervalSeconds: Long, val verifyUrl: String = VERIFY_URL)
    sealed class PollResult { data object Pending : PollResult(); data class Saved(val account: Account) : PollResult() }

    private fun home(context: Context) = LocalEnvironmentManager.getHomeDir(context)
    private fun vaultFile(context: Context) = File(home(context), VAULT)
    private fun authFile(context: Context) = File(home(context), ".codex/auth.json")

    suspend fun list(context: Context): List<Account> = withContext(Dispatchers.IO) {
        deduplicateAccounts(readArray(vaultFile(context)) + legacyAccounts(home(context))).also { writeVault(vaultFile(context), it) }
    }

    suspend fun syncCurrent(context: Context): Account? = withContext(Dispatchers.IO) {
        val auth = readObject(authFile(context)) ?: return@withContext null
        val claims = claims(auth)
        if (claims.email.isBlank() || claims.email == "unknown") return@withContext null
        val now = System.currentTimeMillis()
        val all = deduplicateAccounts(readArray(vaultFile(context)) + legacyAccounts(home(context)))
        val current = Account(claims.name.ifBlank { claims.email.substringBefore('@') }, claims.email, claims.accountId, claims.plan, auth.toString(), now, now)
        val merged = all.toMutableList()
        val index = merged.indexOfFirst { it.key == current.key }
        if (index >= 0) merged[index] = current.copy(label = merged[index].label.ifBlank { current.label }, savedAt = merged[index].savedAt)
        else merged += current
        writeVault(vaultFile(context), deduplicateAccounts(merged))
        current
    }

    suspend fun switchTo(context: Context, account: Account) = withContext(Dispatchers.IO) {
        syncCurrent(context)
        val target = File(authFile(context).parentFile ?: error("Codex directory unavailable"), "auth.json.tmp")
        target.parentFile?.mkdirs()
        target.writeText(account.authJson)
        if (!target.renameTo(authFile(context))) {
            authFile(context).delete()
            if (!target.renameTo(authFile(context))) error("Could not replace Codex auth.json")
        }
        val updated = list(context).map { if (it.key == account.key) it.copy(usedAt = System.currentTimeMillis()) else it }
        writeVault(vaultFile(context), updated)
        runCatching { CodexBridgeClient().status().getOrNull() }.getOrNull()?.takeIf { it.running }?.let { CodexBridgeClient().restart() }
    }

    suspend fun renameAccount(context: Context, account: Account, label: String) = withContext(Dispatchers.IO) { writeVault(vaultFile(context), list(context).map { if (it.key == account.key) it.copy(label = label.trim().ifBlank { it.label }) else it }) }
    suspend fun moveUp(context: Context, account: Account) = withContext(Dispatchers.IO) { val a = list(context).toMutableList(); val i = a.indexOfFirst { it.key == account.key }; if (i > 0) { val x = a.removeAt(i); a.add(i - 1, x); writeVault(vaultFile(context), a) } }
    suspend fun removeAccount(context: Context, account: Account) = withContext(Dispatchers.IO) { writeVault(vaultFile(context), list(context).filterNot { it.key == account.key }) }

    private suspend fun update(context: Context, match: (Account) -> Boolean, transform: (Account) -> Account) = withContext(Dispatchers.IO) { writeVault(vaultFile(context), list(context).map { if (match(it)) transform(it) else it }) }

    suspend fun startDeviceLogin(): DeviceLogin = withContext(Dispatchers.IO) {
        val body = JSONObject().put("client_id", CLIENT_ID).toString().toRequestBody(jsonType)
        val o = request(Request.Builder().url("https://auth.openai.com/api/accounts/deviceauth/usercode").post(body).build())
        DeviceLogin(o.getString("device_auth_id"), o.getString("user_code"), o.optLong("interval", 5).coerceAtLeast(4))
    }

    suspend fun pollDeviceLogin(context: Context, login: DeviceLogin, wait: Boolean = true): PollResult = withContext(Dispatchers.IO) {
        if (wait) delay(login.intervalSeconds * 1000)
        val body = JSONObject().put("device_auth_id", login.deviceAuthId).put("user_code", login.userCode).toString().toRequestBody(jsonType)
        val response = http.newCall(Request.Builder().url("https://auth.openai.com/api/accounts/deviceauth/token").post(body).build()).execute()
        val text = response.body?.string().orEmpty(); val o = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
        if (response.code == 403 || response.code == 404 || o.optJSONObject("error")?.optString("code") == "deviceauth_authorization_pending") return@withContext PollResult.Pending
        if (!response.isSuccessful) error(o.optJSONObject("error")?.optString("message") ?: "Device login failed (${response.code})")
        val code = o.optString("authorization_code").ifBlank { return@withContext PollResult.Pending }
        val form = FormBody.Builder().add("grant_type", "authorization_code").add("code", code).add("redirect_uri", "https://auth.openai.com/deviceauth/callback").add("client_id", CLIENT_ID).add("code_verifier", o.optString("code_verifier")).build()
        val token = request(Request.Builder().url("https://auth.openai.com/oauth/token").post(form).build())
        val idToken = token.getString("id_token"); val c = claims(JSONObject().put("tokens", JSONObject().put("id_token", idToken).put("access_token", token.optString("access_token")).put("refresh_token", token.optString("refresh_token")).put("account_id", "")))
        val auth = JSONObject().put("auth_mode", "chatgpt").put("OPENAI_API_KEY", JSONObject.NULL).put("tokens", JSONObject().put("id_token", idToken).put("access_token", token.optString("access_token")).put("refresh_token", token.optString("refresh_token")).put("oauth_provenance", JSONObject().put("issuer", "https://auth.openai.com").put("client_id", CLIENT_ID)).put("account_id", c.accountId)).put("last_refresh", java.time.Instant.now().toString())
        val now = System.currentTimeMillis(); val account = Account(c.name.ifBlank { c.email.substringBefore('@') }, c.email, c.accountId, c.plan, auth.toString(), now, now)
        writeVault(vaultFile(context), deduplicateAccounts(list(context) + account)); PollResult.Saved(account)
    }

    suspend fun fetchUsage(context: Context, account: Account, isActive: Boolean): Usage = withContext(Dispatchers.IO) {
        var auth = account.auth; var access = auth.optJSONObject("tokens")?.optString("access_token").orEmpty()
        var r = usageRequest(auth, access)
        var refreshed = false
        if (r.code == 401 && !isActive) { auth = refresh(auth); access = auth.getJSONObject("tokens").getString("access_token"); r = usageRequest(auth, access); refreshed = true; updateAuth(context, account, auth) }
        val text = r.body?.string().orEmpty(); if (!r.isSuccessful) error("Usage HTTP ${r.code}")
        worstWindowUsage(text).copy(refreshed = refreshed)
    }

    private fun usageRequest(auth: JSONObject, access: String) = Request.Builder().url("https://chatgpt.com/backend-api/wham/usage").header("Authorization", "Bearer $access").header("originator", "codex_cli_rs").apply { auth.optJSONObject("tokens")?.optString("account_id")?.takeIf { it.isNotBlank() }?.let { header("ChatGPT-Account-Id", it) } }.build().let(http::newCall).execute()
    private fun refresh(auth: JSONObject): JSONObject { val t = auth.getJSONObject("tokens"); val form = FormBody.Builder().add("client_id", CLIENT_ID).add("grant_type", "refresh_token").add("refresh_token", t.getString("refresh_token")).build(); val n = request(Request.Builder().url("https://auth.openai.com/oauth/token").post(form).build()); t.put("access_token", n.getString("access_token")); n.optString("id_token").takeIf { it.isNotBlank() }?.let { t.put("id_token", it) }; n.optString("refresh_token").takeIf { it.isNotBlank() }?.let { t.put("refresh_token", it) }; return auth }
    private suspend fun updateAuth(context: Context, account: Account, auth: JSONObject) = withContext(Dispatchers.IO) { writeVault(vaultFile(context), list(context).map { if (it.key == account.key) it.copy(authJson = auth.toString()) else it }) }

    internal fun parseJwtClaims(token: String): Claims { val p = token.split('.').getOrNull(1) ?: return Claims("", "", "", ""); return runCatching { val pad = p.replace('-', '+').replace('_', '/') + "=".repeat((4 - p.length % 4) % 4); claimsFromPayload(JSONObject(String(Base64.getDecoder().decode(pad), Charsets.UTF_8))) }.getOrDefault(Claims("", "", "", "")) }
    private fun claims(auth: JSONObject): Claims { val c = parseJwtClaims(auth.optJSONObject("tokens")?.optString("id_token").orEmpty()); return c.copy(accountId = auth.optJSONObject("tokens")?.optString("account_id").orEmpty().ifBlank { c.accountId }) }
    private fun claimsFromPayload(json: JSONObject): Claims { val a = json.optJSONObject("https://api.openai.com/auth") ?: JSONObject(); return Claims(json.optString("email"), json.optString("name"), a.optString("chatgpt_plan_type"), a.optString("chatgpt_account_id")) }
    internal fun deduplicateAccounts(accounts: List<Account>): List<Account> { val out = LinkedHashMap<String, Account>(); accounts.forEach { out[it.key] = it }; return out.values.toList() }
    internal fun worstWindowUsage(text: String): Usage { val rl = runCatching { JSONObject(text).optJSONObject("rate_limit") ?: JSONObject() }.getOrDefault(JSONObject()); val wins = listOfNotNull(rl.optJSONObject("primary_window"), rl.optJSONObject("secondary_window")); val limit = rl.optBoolean("limit_reached") || !rl.optBoolean("allowed", true); val worst = wins.maxByOrNull { it.optDouble("used_percent", 0.0) }; val used = if (limit) 100 else worst?.optDouble("used_percent", 0.0)?.toInt() ?: 0; return Usage((100 - used).coerceIn(0, 100), worst?.optLong("reset_at")?.takeIf { it > 0 }, true) }

    private fun legacyAccounts(home: File): List<Account> = listOf(File(home, "mini-apps/codex-switcher/data/profiles.json"), File(home, "mini-apps/usage-fallback/data/codex-profiles.json")).flatMap { readArray(it) }
    private fun readArray(file: File): List<Account> { val a = runCatching { JSONArray(file.readText()) }.getOrNull() ?: return emptyList(); return (0 until a.length()).mapNotNull { runCatching { val o = a.getJSONObject(it); val auth = o.optJSONObject("auth") ?: return@runCatching null; val c = claims(auth); Account(o.optString("label").ifBlank { c.name }, o.optString("email").ifBlank { c.email }, o.optString("accountId").ifBlank { c.accountId }, o.optString("plan").ifBlank { c.plan }, auth.toString(), o.optLong("added", System.currentTimeMillis()), o.optLong("used", 0)) }.getOrNull() } }
    private fun readObject(file: File) = runCatching { JSONObject(file.readText()) }.getOrNull()
    private fun writeVault(file: File, accounts: List<Account>) { file.parentFile?.mkdirs(); val tmp = File(file.parentFile, file.name + ".tmp"); val a = JSONArray(); accounts.forEach { a.put(JSONObject().put("key", it.key).put("label", it.label).put("email", it.email).put("accountId", it.accountId).put("plan", it.plan).put("auth", it.auth).put("added", it.savedAt).put("used", it.usedAt)) }; tmp.writeText(a.toString(2)); if (!tmp.renameTo(file)) error("Could not save Codex account vault") }
    private fun request(r: Request): JSONObject = http.newCall(r).execute().use { x -> val text = x.body?.string().orEmpty(); val o = runCatching { JSONObject(text) }.getOrDefault(JSONObject()); if (!x.isSuccessful) error(o.optString("error_description", o.optString("error", "HTTP ${x.code}"))); o }
}
