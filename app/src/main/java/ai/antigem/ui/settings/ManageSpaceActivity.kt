package ai.antigem.ui.settings

import ai.antigem.ui.icons.StreamlineIcon
import ai.antigem.ui.icons.StreamlineIcons

import android.app.ActivityManager
import android.app.usage.StorageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.storage.StorageManager
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.theme.ClaudeTerracotta
import ai.antigem.theme.GeminiTheme
import ai.antigem.theme.isSystemInDarkThemeRobust
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.Locale
import ai.antigem.i18n.L

/** Explicit path allowlist shared by scanning and deletion. Paths are relative to app-owned roots. */
internal object ManageSpaceCleanupPolicy {
    enum class Category { APP_CACHE, TEMP, OLD_LOGS, PACKAGE_CACHES, BUILD_OUTPUTS }

    fun classify(path: String, now: Long = System.currentTimeMillis(), modified: Long = now): Category? {
        val p = path.replace('\\', '/').trimStart('/')
        val parts = p.split('/').filter { it.isNotEmpty() }
        if (parts.any { it == ".claude" || it == ".ssh" || it == ".gitconfig" || it == "shared_prefs" || it == "datastore" || it == "databases" || it == ".git" }) return null
        if (parts.zipWithNext().any { (a, b) -> (a == ".codex" && (b == "auth.json" || b == "antigem-accounts")) || (a == ".gemini" && (b.startsWith("jetski-") || b == "antigem-accounts")) }) return null
        if (p.startsWith(".gemini/jetski-") || p.startsWith(".gemini/antigem-accounts") ||
            p.startsWith(".codex/auth.json") || p.startsWith(".codex/antigem-accounts") || p == ".gitconfig" ||
            p.startsWith("notes/") || p.startsWith("pets/") || p.startsWith("mini-apps/")) return null
        return when {
            p.startsWith("app-cache/") || p.startsWith("app-code-cache/") -> Category.APP_CACHE
            p.startsWith("files/usr/tmp/") || p.startsWith("tmp/") -> Category.TEMP
            p.startsWith("files/logs/") || p.startsWith(".gemini/antigravity-cli/logs/") || p.startsWith(".codex/log/") ->
                if (now - modified > 7L * 24 * 60 * 60 * 1000) Category.OLD_LOGS else null
            p.startsWith("files/usr/var/cache/apt/archives/") && p.endsWith(".deb") ||
                p.startsWith(".npm/_cacache/") || p.startsWith(".cache/pip/") || p.startsWith(".cache/go-build/") -> Category.PACKAGE_CACHES
            p.startsWith(".gradle/caches/") || Regex("^projects/[^/]+/app/build/").containsMatchIn(p) -> Category.BUILD_OUTPUTS
            else -> null
        }
    }
}

private data class CleanupFile(val file: File, val relativePath: String, val category: ManageSpaceCleanupPolicy.Category, val size: Long)
private data class CleanupCategory(val category: ManageSpaceCleanupPolicy.Category, val title: String, val safe: Boolean, val files: List<CleanupFile>) {
    val bytes get() = files.sumOf { it.size }
}

/** Walks only selected roots and never enters or deletes symlinks. */
private data class CleanupRoot(val category: ManageSpaceCleanupPolicy.Category, val title: String, val safe: Boolean, val paths: List<Pair<File, String>>)

private fun scanCleanupFiles(context: Context, now: Long = System.currentTimeMillis()): List<CleanupCategory> {
    val home = File(context.filesDir, "home")
    val projectBuilds = File(home, "projects").listFiles().orEmpty()
        .filter { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }
        .mapNotNull { project -> File(project, "app/build").takeIf { it.isDirectory && !Files.isSymbolicLink(it.toPath()) }?.let { it to "projects/${project.name}/app/build" } }
    val roots = listOf(
        CleanupRoot(ManageSpaceCleanupPolicy.Category.APP_CACHE, "App & WebView Caches", true, listOf(context.cacheDir to "app-cache", context.codeCacheDir to "app-code-cache")),
        CleanupRoot(ManageSpaceCleanupPolicy.Category.TEMP, "Linux \$TMPDIR", true, listOf(File(context.filesDir, "usr/tmp") to "files/usr/tmp", File(home, "tmp") to "tmp")),
        CleanupRoot(ManageSpaceCleanupPolicy.Category.OLD_LOGS, "Old Logs (>7 days)", true, listOf(File(context.filesDir, "logs") to "files/logs", File(home, ".gemini/antigravity-cli/logs") to ".gemini/antigravity-cli/logs", File(home, ".codex/log") to ".codex/log")),
        CleanupRoot(ManageSpaceCleanupPolicy.Category.PACKAGE_CACHES, "Package Manager Caches", false, listOf(File(context.filesDir, "usr/var/cache/apt/archives") to "files/usr/var/cache/apt/archives", File(home, ".npm/_cacache") to ".npm/_cacache", File(home, ".cache/pip") to ".cache/pip", File(home, ".cache/go-build") to ".cache/go-build")),
        CleanupRoot(ManageSpaceCleanupPolicy.Category.BUILD_OUTPUTS, "Old Project Build Outputs & Gradle Caches", false, listOf(File(home, ".gradle/caches") to ".gradle/caches") + projectBuilds)
    )
    return roots.map { item ->
        val category = item.category
        val files = ArrayList<CleanupFile>()
        item.paths.forEach { (root, prefix) ->
            if (!root.exists() || Files.isSymbolicLink(root.toPath())) return@forEach
            runCatching {
                root.walkTopDown().onEnter { f -> !Files.isSymbolicLink(f.toPath()) }.forEach { f ->
                    if (f.isFile && !Files.isSymbolicLink(f.toPath())) {
                        val relative = "$prefix/${f.relativeTo(root).invariantSeparatorsPath}"
                        if (ManageSpaceCleanupPolicy.classify(relative, now, f.lastModified()) == category) files += CleanupFile(f, relative, category, f.length())
                    }
                }
            }
        }
        CleanupCategory(category, item.title, item.safe, files)
    }
}

class ManageSpaceActivity : ComponentActivity() {

    private val authPreferences: AuthPreferences by lazy { AuthPreferences(applicationContext) }

    companion object {
        fun getComponentName(context: Context): ComponentName {
            return ComponentName(context, ManageSpaceActivity::class.java)
        }

        fun isShieldEnabled(context: Context): Boolean {
            return try {
                val state = context.packageManager.getComponentEnabledSetting(getComponentName(context))
                state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                        state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
            } catch (_: Exception) {
                true
            }
        }

        fun setShieldEnabled(context: Context, enabled: Boolean) {
            try {
                val newState = if (enabled) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
                context.packageManager.setComponentEnabledSetting(
                    getComponentName(context),
                    newState,
                    PackageManager.DONT_KILL_APP
                )
            } catch (e: Exception) {
                android.util.Log.e("ManageSpaceActivity", "Failed to update ManageSpaceActivity enabled state: ${e.message}")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val initialThemeMode = remember { authPreferences.getThemeModeSync() }
            val themeMode by authPreferences.themeMode.collectAsState(initial = initialThemeMode)
            val isSystemDark = isSystemInDarkThemeRobust()
            val useDarkTheme = when (themeMode) {
                "DARK" -> true
                "LIGHT" -> false
                else -> isSystemDark
            }

            GeminiTheme(darkTheme = useDarkTheme) {
                ManageSpaceScreen(
                    onBack = { finish() },
                    onFactoryReset = {
                        val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                        am?.clearApplicationUserData()
                    }
                )
            }
        }
    }
}

@Composable
private fun ManageSpaceScreen(
    onBack: () -> Unit,
    onFactoryReset: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()

    var cacheBytes by remember { mutableLongStateOf(0L) }
    var totalDataBytes by remember { mutableLongStateOf(0L) }
    var isCalculating by remember { mutableStateOf(true) }
    var showResetConfirmation by remember { mutableStateOf(false) }
    var showResetPasswordDialog by remember { mutableStateOf(false) }
    var resetPasswordInput by remember { mutableStateOf("") }
    var cleanupCategories by remember { mutableStateOf<List<CleanupCategory>>(emptyList()) }
    var cleanupBusy by remember { mutableStateOf(true) }
    var showCleanupConfirmation by remember { mutableStateOf(false) }
    var cleanupResult by remember { mutableStateOf<String?>(null) }
    val cleanupSelected = remember { mutableStateMapOf<ManageSpaceCleanupPolicy.Category, Boolean>() }

    fun refreshCleanup() {
        scope.launch {
            cleanupBusy = true
            val scanned = withContext(Dispatchers.IO) { scanCleanupFiles(context) }
            cleanupCategories = scanned
            scanned.forEach { if (!cleanupSelected.containsKey(it.category)) cleanupSelected[it.category] = it.safe }
            cleanupBusy = false
        }
    }

    fun refreshSizes() {
        scope.launch(Dispatchers.IO) {
            isCalculating = true
            var cache = 0L
            var total = 0L
            var calculatedViaStats = false

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    val storageStatsManager = context.getSystemService(Context.STORAGE_STATS_SERVICE) as? StorageStatsManager
                    if (storageStatsManager != null) {
                        val stats = storageStatsManager.queryStatsForPackage(
                            StorageManager.UUID_DEFAULT,
                            context.packageName,
                            Process.myUserHandle()
                        )
                        cache = stats.cacheBytes
                        total = stats.dataBytes + stats.appBytes
                        calculatedViaStats = true
                    }
                } catch (e: Exception) {
                    android.util.Log.w("ManageSpaceActivity", "StorageStatsManager query failed: ${e.message}")
                }
            }

            if (!calculatedViaStats) {
                fun dirSize(dir: File?): Long {
                    if (dir == null || !dir.exists()) return 0L
                    var s = 0L
                    try {
                        dir.walkTopDown()
                            .onEnter { file ->
                                try {
                                    !java.nio.file.Files.isSymbolicLink(file.toPath())
                                } catch (_: Exception) {
                                    true
                                }
                            }
                            .forEach { file ->
                                try {
                                    if (file.isFile && !java.nio.file.Files.isSymbolicLink(file.toPath())) {
                                        s += file.length()
                                    }
                                } catch (_: Exception) {}
                            }
                    } catch (_: Exception) {}
                    return s
                }

                try {
                    cache = dirSize(context.cacheDir) + dirSize(context.codeCacheDir)
                    val dataDir = context.dataDir
                    total = if (dataDir != null && dataDir.exists()) {
                        dirSize(dataDir)
                    } else {
                        dirSize(context.filesDir) + cache
                    }
                } catch (_: Exception) {}
            }

            withContext(Dispatchers.Main) {
                cacheBytes = cache
                totalDataBytes = total
                isCalculating = false
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshSizes()
        refreshCleanup()
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding(),
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    StreamlineIcon(StreamlineIcons.ArrowBack, contentDescription = L.common.back, accentTint = MaterialTheme.colorScheme.primary)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = L.settings.manageSpaceActivity.antigemSpaceManager,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = L.settings.manageSpaceActivity.safeStorageAndDataLossProtection,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Storage Breakdown Card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(ClaudeTerracotta.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            StreamlineIcon(StreamlineIcons.Storage, contentDescription = null, modifier = Modifier.size(22.dp), accentTint = ClaudeTerracotta)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(L.settings.manageSpaceActivity.totalAppFootprint, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (isCalculating) L.settings.manageSpaceActivity.calculatingStorage else Formatter.formatFileSize(context, totalDataBytes),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = ClaudeTerracotta
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = L.settings.manageSpaceActivity.thisIncludesYourTermuxLinuxPackages,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                        lineHeight = 16.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StreamlineIcon(StreamlineIcons.CleaningServices, contentDescription = null, modifier = Modifier.size(22.dp), accentTint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("Offload & Clean Non-Required Files", fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text("Choose temporary or rebuildable files to remove. Protected app data and source files are excluded.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    if (cleanupBusy) Text("Scanning…", fontSize = 12.sp)
                    cleanupCategories.forEach { category ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Checkbox(checked = cleanupSelected[category.category] ?: category.safe, onCheckedChange = { cleanupSelected[category.category] = it })
                            Column(Modifier.weight(1f)) {
                                Text(category.title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text("${Formatter.formatFileSize(context, category.bytes)} · ${category.files.size} files · ${if (category.safe) "Safe" else "Rebuildable"}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    cleanupResult?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { showCleanupConfirmation = true }, enabled = !cleanupBusy && cleanupCategories.any { cleanupSelected[it.category] == true && it.files.isNotEmpty() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Offload & Clean Selected")
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Option 1: Safe Cache Cleanup
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        StreamlineIcon(StreamlineIcons.CleaningServices, contentDescription = null, modifier = Modifier.size(22.dp), accentTint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(L.settings.manageSpaceActivity.temporaryCache, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = L.settings.manageSpaceActivity.sizeFormatfilesize(Formatter.formatFileSize(context, cacheBytes)),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = L.settings.manageSpaceActivity.safeToClearRemovesTemporaryLogs,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                try {
                                    context.cacheDir.deleteRecursively()
                                    context.codeCacheDir.deleteRecursively()
                                } catch (_: Exception) {}
                                refreshSizes()
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(L.settings.manageSpaceActivity.clearTemporaryCache)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Option 2: Full Reset (Danger Zone with Confirmation)
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(22.dp))
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = L.settings.manageSpaceActivity.dangerZoneFactoryReset,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = L.settings.manageSpaceActivity.performsACompleteWipeOfAll,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { showResetConfirmation = true },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(L.settings.manageSpaceActivity.wipeAllAppData)
                    }
                }
            }
        }
    }

    if (showCleanupConfirmation) {
        val selectedCount = cleanupCategories.filter { cleanupSelected[it.category] == true }.sumOf { it.files.size }
        AlertDialog(
            onDismissRequest = { showCleanupConfirmation = false },
            title = { Text("Clean selected files?") },
            text = { Text("This will delete $selectedCount allowlisted files. Credentials, accounts, databases, notes, pets, mini-apps, and source files are protected.") },
            confirmButton = {
                Button(onClick = {
                    showCleanupConfirmation = false
                    scope.launch {
                        cleanupBusy = true
                        val before = cleanupCategories.filter { cleanupSelected[it.category] == true }.flatMap { it.files }
                        val freed = withContext(Dispatchers.IO) {
                            var total = 0L
                            before.forEach { entry ->
                                val path = entry.file.toPath()
                                var parent = entry.file.parentFile
                                var parentsAreReal = true
                                while (parent != null) {
                                    if (Files.isSymbolicLink(parent.toPath())) {
                                        parentsAreReal = false
                                        break
                                    }
                                    parent = parent.parentFile
                                }
                                if (parentsAreReal && !Files.isSymbolicLink(path) && entry.file.isFile &&
                                    ManageSpaceCleanupPolicy.classify(entry.relativePath, modified = entry.file.lastModified()) == entry.category) {
                                    val currentSize = entry.file.length()
                                    if (runCatching { entry.file.delete() }.getOrDefault(false)) total += currentSize
                                }
                            }
                            total
                        }
                        cleanupResult = "Freed ${String.format(Locale.US, "%.2f MB", freed / (1024.0 * 1024.0))}"
                        refreshSizes()
                        refreshCleanup()
                    }
                }) { Text("Clean") }
            },
            dismissButton = { TextButton(onClick = { showCleanupConfirmation = false }) { Text(L.common.cancel) } }
        )
    }

    if (showResetConfirmation) {
        AlertDialog(
            onDismissRequest = { showResetConfirmation = false },
            icon = { Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(L.settings.manageSpaceActivity.confirmFullReset, fontWeight = FontWeight.Bold) },
            text = { Text(L.settings.manageSpaceActivity.areYouSureYouWantTo) },
            confirmButton = {
                Button(
                    onClick = {
                        showResetConfirmation = false
                        resetPasswordInput = ""
                        showResetPasswordDialog = true
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(L.settings.manageSpaceActivity.proceedToConfirmation)
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirmation = false }) {
                    Text(L.common.cancel)
                }
            }
        )
    }

    if (showResetPasswordDialog) {
        val isMatch = resetPasswordInput.trim() == "iknowwhatiamdoing"  // i18n: keep (compared with what the user types)
        AlertDialog(
            onDismissRequest = {
                showResetPasswordDialog = false
                resetPasswordInput = ""
            },
            icon = {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(28.dp)
                )
            },
            title = {
                Text(
                    text = L.settings.manageSpaceActivity.confirmDestruction,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = L.settings.manageSpaceActivity.toConfirmAndPermanentlyWipeAll,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "iknowwhatiamdoing", // typed back and compared: never translated  // i18n: keep (compared with what the user types)
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = ClaudeTerracotta,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    OutlinedTextField(
                        value = resetPasswordInput,
                        onValueChange = { resetPasswordInput = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        isError = resetPasswordInput.isNotEmpty() && !isMatch
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isMatch) {
                            showResetPasswordDialog = false
                            resetPasswordInput = ""
                            onFactoryReset()
                        }
                    },
                    enabled = isMatch,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        disabledContainerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.3f)
                    ),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(L.settings.manageSpaceActivity.deleteEverything, fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = {
                        showResetPasswordDialog = false
                        resetPasswordInput = ""
                    },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(L.common.cancel)
                }
            },
            shape = RoundedCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.surface
        )
    }
}
