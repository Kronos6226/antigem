package ai.antigem.ui.settings

import ai.antigem.ui.icons.StreamlineIcon
import ai.antigem.ui.icons.StreamlineIcons
import ai.antigem.i18n.L
import ai.antigem.ui.settings.search.searchableSetting

import ai.antigem.data.local.CleanupCategory
import ai.antigem.data.local.CleanupSafetyLevel
import ai.antigem.data.local.StorageCleanupManager
import ai.antigem.theme.ClaudeTerracotta
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

@Composable
fun StorageCleanupCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scan by remember { mutableStateOf<ai.antigem.data.local.CleanupScanResult?>(null) }
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { scan = StorageCleanupManager.scan(context) }
    Card(Modifier.fillMaxWidth().searchableSetting(SettingsSection.DATA_PROTECTION, L.settings.storageCleanup.title, hint = L.settings.storageCleanup.description), shape = RoundedCornerShape(14.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            StreamlineIcon(StreamlineIcons.CleaningServices, null, modifier = Modifier.size(24.dp), accentTint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(L.settings.storageCleanup.title, fontSize = 15.sp)
                Text(scan?.let { "${StorageCleanupManager.formatBytes(it.totalReclaimableBytes)} reclaimable" } ?: "Scanning storage…", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { scope.launch { scan = StorageCleanupManager.scan(context) } }) { StreamlineIcon(StreamlineIcons.Refresh, "Refresh", accentTint = MaterialTheme.colorScheme.primary) }
            Button(onClick = { open = true }, enabled = scan != null, shape = RoundedCornerShape(10.dp)) { Text("Clean") }
        }
    }
    if (open) StorageCleanupDialog(initial = scan?.categories.orEmpty(), onDismiss = { open = false }) {
        scope.launch {
            val result = StorageCleanupManager.clean(context, it)
            scan = StorageCleanupManager.scan(context)
            open = false
            Toast.makeText(context, "Freed ${StorageCleanupManager.formatBytes(result.freedBytes)}", Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun StorageCleanupDialog(initial: List<CleanupCategory>, onDismiss: () -> Unit, onClean: (Set<String>) -> Unit) {
    val selected = remember(initial) { mutableStateListOf<String>().apply { addAll(initial.filter { it.defaultSelected && it.fileCount > 0 }.map { it.id }) } }
    var confirm by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = { if (!working) onDismiss() }, title = { Text("Offload & Clean") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Choose disposable files to remove. Protected account, chat, notes, pet, app, and source files are excluded.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = selected.all { id -> initial.firstOrNull { it.id == id }?.safetyLevel == CleanupSafetyLevel.SAFE }, onClick = { selected.clear(); selected.addAll(initial.filter { it.safetyLevel == CleanupSafetyLevel.SAFE && it.fileCount > 0 }.map { it.id }) }, label = { Text("Safe Only") })
                FilterChip(selected = selected.size == initial.count { it.fileCount > 0 }, onClick = {
                    val allSelected = selected.size == initial.count { it.fileCount > 0 }
                    selected.clear()
                    if (!allSelected) selected.addAll(initial.filter { it.fileCount > 0 }.map { it.id })
                }, label = { Text("Select All") })
            }
            initial.forEach { category ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = category.id in selected, onCheckedChange = { if (it) selected.add(category.id) else selected.remove(category.id) }, enabled = category.fileCount > 0)
                    Column(Modifier.weight(1f)) {
                        Text(category.title, fontSize = 13.sp)
                        Text("${StorageCleanupManager.formatBytes(category.bytes)} · ${category.fileCount} files", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(category.safetyLevel.label(), fontSize = 10.sp, color = category.safetyLevel.color())
                }
            }
        }
    }, confirmButton = { Button(onClick = { confirm = true }, enabled = selected.isNotEmpty() && !working) { if (working) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Offload & Clean") } }, dismissButton = { TextButton(onClick = onDismiss, enabled = !working) { Text("Cancel") } })
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Confirm cleanup") }, text = { Text("Remove the selected files? This cannot be undone.") }, confirmButton = { Button(onClick = { confirm = false; working = true; onClean(selected.toSet()) }) { Text("Remove") } }, dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

private fun CleanupSafetyLevel.label(): String = when (this) { CleanupSafetyLevel.SAFE -> "Safe"; CleanupSafetyLevel.REBUILDABLE -> "Rebuildable"; CleanupSafetyLevel.OLD_FILES -> "Old files" }
private fun CleanupSafetyLevel.color(): Color = when (this) { CleanupSafetyLevel.SAFE -> Color(0xFF2E7D32); CleanupSafetyLevel.REBUILDABLE -> ClaudeTerracotta; CleanupSafetyLevel.OLD_FILES -> Color(0xFF8A5A00) }
