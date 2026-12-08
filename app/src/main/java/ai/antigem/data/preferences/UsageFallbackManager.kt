package ai.antigem.data.preferences

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import ai.antigem.R
import ai.antigem.data.agent.agy.AgyQuotaHelper
import ai.antigem.data.codex.CodexAccounts
import ai.antigem.data.remote.AgyAccounts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/** Shared native usage fallback settings and the periodic account swap engine. */
object UsageFallbackManager {
    private const val PREFS = "usage_fallback_prefs"
    private const val LOG = "swap_log"
    private const val CHANNEL = "usage_fallback"
    private val scope = CoroutineScope(Dispatchers.IO + Job())
    private var ticker: Job? = null
    private val checking = AtomicBoolean(false)
    data class LogEntry(val at: Long, val message: String)
    data class State(val enabled: Boolean = true, val autoAg: Boolean = true, val autoCx: Boolean = true, val thresholdPercent: Int = 10, val agModel: String = "*", val backgroundEnabled: Boolean = true, val lastCheckMs: Long = 0, val logs: List<LogEntry> = emptyList())
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun init(context: Context) { load(context); if (_state.value.backgroundEnabled) startBackground(context) }
    private fun load(context: Context) { val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); val logs = p.getStringSet(LOG, emptySet()).orEmpty().mapNotNull { s -> val i = s.indexOf('|'); if (i <= 0) null else LogEntry(s.substring(0, i).toLongOrNull() ?: 0, s.substring(i + 1)) }.sortedByDescending { it.at }.take(40); _state.value = State(p.getBoolean("enabled", true), p.getBoolean("auto_ag", true), p.getBoolean("auto_cx", true), p.getInt("threshold", 10).coerceIn(5, 50), p.getString("ag_model", "*") ?: "*", p.getBoolean("background", true), p.getLong("last_check", 0), logs) }
    private fun save(context: Context, state: State) { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", state.enabled).putBoolean("auto_ag", state.autoAg).putBoolean("auto_cx", state.autoCx).putInt("threshold", state.thresholdPercent).putString("ag_model", state.agModel).putBoolean("background", state.backgroundEnabled).putLong("last_check", state.lastCheckMs).putStringSet(LOG, state.logs.map { "${it.at}|${it.message}" }.toSet()).apply(); _state.value = state }
    fun setEnabled(c: Context, v: Boolean) = save(c, _state.value.copy(enabled = v))
    fun setAutoAg(c: Context, v: Boolean) = save(c, _state.value.copy(autoAg = v))
    fun setAutoCx(c: Context, v: Boolean) = save(c, _state.value.copy(autoCx = v))
    fun setThreshold(c: Context, v: Int) = save(c, _state.value.copy(thresholdPercent = v.coerceIn(5, 50)))
    fun setAgModel(c: Context, v: String) = save(c, _state.value.copy(agModel = v.ifBlank { "*" }))
    fun setBackgroundEnabled(c: Context, v: Boolean) { save(c, _state.value.copy(backgroundEnabled = v)); if (v) startBackground(c) else ticker?.cancel() }
    fun startBackground(context: Context) { ticker?.cancel(); ticker = scope.launch { while (true) { delay(30 * 60 * 1000L); runCatching { checkAndSwapAll(context) } } } }

    suspend fun checkAndSwapAll(context: Context, allowSwap: Boolean = true): List<String> {
        if (!checking.compareAndSet(false, true)) return emptyList()
        try { val s = _state.value; if (!s.enabled && allowSwap) return emptyList(); val swaps = mutableListOf<String>(); if (s.autoAg) runCatching { checkAg(context, s, allowSwap, swaps) }; if (s.autoCx) runCatching { checkCodex(context, s, allowSwap, swaps) }; save(context, _state.value.copy(lastCheckMs = System.currentTimeMillis())); return swaps } finally { checking.set(false) }
    }
    private suspend fun checkAg(context: Context, s: State, allow: Boolean, swaps: MutableList<String>) { AgyAccounts.refresh(); val current = AgyAccounts.state.value?.current?.email?.lowercase().orEmpty(); val q = AgyQuotaHelper.fetchQuotas(context).mapNotNull { a -> a.quota?.let { a.email.lowercase() to it } }; val active = q.firstOrNull { it.first == current } ?: return; val best = q.maxByOrNull { it.second.remainingPercent } ?: return; if (active.second.remainingPercent <= s.thresholdPercent && best.first != active.first && best.second.remainingPercent > s.thresholdPercent && allow) { switchAgy(best.first); val m = "Antigravity: ${active.second.remainingPercent}% → ${best.second.remainingPercent}% (${best.first})"; record(context, m); swaps += m } }
    private suspend fun switchAgy(email: String) = suspendCancellableCoroutine<Unit> { c -> AgyAccounts.switchTo(email) { if (it == null) c.resume(Unit) else c.resumeWith(Result.failure(it)) } }
    private suspend fun checkCodex(context: Context, s: State, allow: Boolean, swaps: MutableList<String>) { val accounts = CodexAccounts.list(context); val active = CodexAccounts.syncCurrent(context) ?: return; val readings = accounts.mapNotNull { a -> runCatching { a to CodexAccounts.fetchUsage(context, a, a.key == active.key) }.getOrNull() }; val mine = readings.firstOrNull { it.first.key == active.key } ?: return; val best = readings.maxByOrNull { it.second.remainingPercent } ?: return; if (mine.second.remainingPercent <= s.thresholdPercent && best.first.key != mine.first.key && best.second.remainingPercent > s.thresholdPercent && allow) { CodexAccounts.switchTo(context, best.first); val m = "Codex: ${mine.second.remainingPercent}% → ${best.second.remainingPercent}% (${best.first.email})"; record(context, m); swaps += m } }
    private fun record(context: Context, message: String) { val next = _state.value.copy(logs = (listOf(LogEntry(System.currentTimeMillis(), message)) + _state.value.logs).take(40)); save(context, next); notify(context, message) }
    private fun notify(context: Context, message: String) { if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return; val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return; if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Usage fallback", NotificationManager.IMPORTANCE_DEFAULT)); nm.notify(message.hashCode(), NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notif_antigem).setContentTitle("Usage fallback switched account").setContentText(message).setAutoCancel(true).build()) }
}
