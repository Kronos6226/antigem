package ai.antigem.ui.agents

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.codex.CodexAccounts
import ai.antigem.data.preferences.UsageFallbackManager
import ai.antigem.ui.icons.StreamlineIcon
import ai.antigem.ui.icons.StreamlineIcons
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

@Composable
fun CodexAccountsCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var accounts by remember { mutableStateOf<List<CodexAccounts.Account>>(emptyList()) }
    var usages by remember { mutableStateOf<Map<String, CodexAccounts.Usage>>(emptyMap()) }
    var activeKey by remember { mutableStateOf<String?>(null) }
    var login by remember { mutableStateOf<CodexAccounts.DeviceLogin?>(null) }
    var loginError by remember { mutableStateOf<String?>(null) }
    var polling by remember { mutableStateOf<Job?>(null) }
    var rename by remember { mutableStateOf<CodexAccounts.Account?>(null) }
    var newName by remember { mutableStateOf("") }
    fun refresh() = scope.launch { val active = CodexAccounts.syncCurrent(context); activeKey = active?.key; accounts = CodexAccounts.list(context); usages = accounts.associate { a -> a.key to (runCatching { CodexAccounts.fetchUsage(context, a, a.key == active?.key) }.getOrNull() ?: CodexAccounts.Usage(0, null, false)) } }
    LaunchedEffect(Unit) { refresh() }
    Card(modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .45f))) {
        Column(Modifier.padding(14.dp)) {
            Row { Text("Codex accounts", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)); IconButton(onClick = { refresh() }) { StreamlineIcon(StreamlineIcons.Refresh, "Refresh usage", tint = MaterialTheme.colorScheme.onSurface, accentTint = MaterialTheme.colorScheme.primary) } }
            val active = accounts.firstOrNull { it.key == activeKey }
            active?.let { a -> Text(a.label, fontSize = 18.sp, fontWeight = FontWeight.Bold); Text(a.email, fontSize = 12.sp); usages[a.key]?.let { u -> Spacer(Modifier.height(8.dp)); LinearProgressIndicator({ u.remainingPercent / 100f }, Modifier.fillMaxWidth()); Text("${u.remainingPercent}% remaining${u.resetAt?.let { " · resets ${Instant.ofEpochSecond(it)}" } ?: ""}", fontSize = 11.sp) } }
            Spacer(Modifier.height(10.dp))
            accounts.forEach { a -> Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) { Column(Modifier.weight(1f)) { Text(a.label, fontWeight = FontWeight.SemiBold); Text("${a.email} · ${usages[a.key]?.remainingPercent ?: 0}%", fontSize = 11.sp) }; if (a.key == activeKey) Text("Active", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp) else TextButton(onClick = { scope.launch { CodexAccounts.switchTo(context, a); refresh() } }) { StreamlineIcon(StreamlineIcons.SwitchAccount, null, tint = MaterialTheme.colorScheme.onSurface, accentTint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(4.dp)); Text("Switch") }; TextButton(onClick = { rename = a; newName = a.label }) { Text("Rename") }; IconButton(onClick = { scope.launch { CodexAccounts.removeAccount(context, a); refresh() } }) { StreamlineIcon(StreamlineIcons.Delete, "Remove", tint = MaterialTheme.colorScheme.error, accentTint = MaterialTheme.colorScheme.primary) } } }
            Spacer(Modifier.height(6.dp)); OutlinedButton(onClick = { scope.launch { loginError = null; login = CodexAccounts.startDeviceLogin(); polling?.cancel(); polling = launch { while (true) { when (val r = CodexAccounts.pollDeviceLogin(context, login!!)) { is CodexAccounts.PollResult.Saved -> { login = null; refresh(); break }; CodexAccounts.PollResult.Pending -> Unit }; delay(login?.intervalSeconds?.times(1000) ?: 1000) } } } }) { Text("Add Account (Device Login)") }
            login?.let { l -> Surface(Modifier.fillMaxWidth().padding(top = 8.dp), color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) { Column(Modifier.padding(10.dp)) { Text("Enter this code at ${l.verifyUrl}", fontSize = 12.sp); Text(l.userCode, fontSize = 22.sp, fontWeight = FontWeight.Bold); Row { Button(onClick = { clipboard.setText(AnnotatedString(l.userCode)); context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(l.verifyUrl))) }) { Text("Copy Code & Open Browser") }; TextButton(onClick = { polling?.cancel(); login = null }) { Text("Cancel") } } } } }
            loginError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { TextButton(onClick = { scope.launch { val a = accounts.firstOrNull { it.key != activeKey }; if (a != null) { CodexAccounts.switchTo(context, a); refresh() } } }) { Text("Switch next") }; TextButton(onClick = { refresh() }) { Text("Refresh usage") } }
        }
    }
    rename?.let { account -> androidx.compose.material3.AlertDialog(onDismissRequest = { rename = null }, title = { Text("Rename account") }, text = { OutlinedTextField(newName, { newName = it }, singleLine = true) }, confirmButton = { TextButton(onClick = { scope.launch { CodexAccounts.renameAccount(context, account, newName); rename = null; refresh() } }) { Text("Save") } }, dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } }) }
}

@Composable
fun UsageFallbackCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current; val state by UsageFallbackManager.state.collectAsState(); val scope = rememberCoroutineScope()
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .45f)) { Column(Modifier.padding(14.dp)) { Text("Usage Auto-Fallback", fontWeight = FontWeight.Bold); ToggleRow("Enable", state.enabled) { UsageFallbackManager.setEnabled(context, it) }; ToggleRow("Auto-AGY", state.autoAg) { UsageFallbackManager.setAutoAg(context, it) }; ToggleRow("Auto-Codex", state.autoCx) { UsageFallbackManager.setAutoCx(context, it) }; Text("Threshold: ${state.thresholdPercent}%"); Slider(state.thresholdPercent.toFloat(), { UsageFallbackManager.setThreshold(context, it.toInt()) }, valueRange = 5f..50f, steps = 44); ToggleRow("Background check (every 30 minutes)", state.backgroundEnabled) { UsageFallbackManager.setBackgroundEnabled(context, it) }; Button(onClick = { scope.launch { UsageFallbackManager.checkAndSwapAll(context) } }) { Text("Check & Swap Now") }; state.logs.take(5).forEach { Text("${it.message}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } } }
}

@Composable private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(label); androidx.compose.material3.Switch(checked, onChange) } }
