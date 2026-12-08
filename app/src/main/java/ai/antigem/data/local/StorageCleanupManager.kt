package ai.antigem.data.local

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.text.DecimalFormat

enum class CleanupSafetyLevel { SAFE, REBUILDABLE, OLD_FILES }

data class CleanupCategory(
    val id: String,
    val title: String,
    val description: String,
    val safetyLevel: CleanupSafetyLevel,
    val defaultSelected: Boolean,
    val bytes: Long,
    val fileCount: Int
)

data class CleanupScanResult(
    val categories: List<CleanupCategory>,
    val totalReclaimableBytes: Long
)

data class CleanupExecutionResult(
    val freedBytes: Long,
    val deletedFiles: Int,
    val skippedCount: Int
)

/** Finds and removes disposable files without traversing user data, credentials, databases, or project sources. */
object StorageCleanupManager {
    private const val SEVEN_DAYS = 7L * 24 * 60 * 60 * 1000
    private const val THIRTY_DAYS = 30L * 24 * 60 * 60 * 1000
    private val protectedNames = setOf(
        ".claude", ".ssh", ".gitconfig", "shared_prefs", "datastore", "databases",
        "mini-apps", "pets"
    )

    private data class Candidate(val file: File, val bytes: Long)
    private data class Definition(
        val id: String,
        val title: String,
        val description: String,
        val safetyLevel: CleanupSafetyLevel,
        val defaultSelected: Boolean,
        val candidates: (Context, Long) -> List<Candidate>
    )

    suspend fun scan(context: Context): CleanupScanResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val categories = definitions.map { definition ->
            val candidates = runCatching { definition.candidates(context, now) }.getOrDefault(emptyList())
            CleanupCategory(
                id = definition.id,
                title = definition.title,
                description = definition.description,
                safetyLevel = definition.safetyLevel,
                defaultSelected = definition.defaultSelected,
                bytes = candidates.sumOf { it.bytes },
                fileCount = candidates.size
            )
        }
        CleanupScanResult(categories, categories.sumOf { it.bytes })
    }

    suspend fun clean(context: Context, selectedCategoryIds: Set<String>): CleanupExecutionResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        var freed = 0L
        var deleted = 0
        var skipped = 0
        definitions.filter { it.id in selectedCategoryIds }.forEach { definition ->
            runCatching { definition.candidates(context, now) }.getOrDefault(emptyList()).forEach { candidate ->
                val file = candidate.file
                if (!isAllowedFile(file) || !isRegularFile(file) || !isWithinAllowedRoot(file)) {
                    skipped++
                } else if (runCatching { file.delete() }.getOrDefault(false)) {
                    freed += candidate.bytes
                    deleted++
                } else {
                    skipped++
                }
            }
        }
        CleanupExecutionResult(freed, deleted, skipped)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        val group = (Math.log(bytes.toDouble()) / Math.log(1024.0)).toInt().coerceIn(0, units.lastIndex)
        val value = bytes / Math.pow(1024.0, group.toDouble())
        return "${DecimalFormat("#,##0.#").format(value)} ${units[group]}"
    }

    private val definitions = listOf(
        Definition("app_caches", "App & Image Caches", "Temporary app and WebView cache files", CleanupSafetyLevel.SAFE, true) { context, _ ->
            listFiles(context.cacheDir, recursive = true) + listFiles(context.codeCacheDir, recursive = true) +
                listOf(File(context.filesDir, "webview"), File(context.filesDir, "app_webview"), context.getDir("webview", Context.MODE_PRIVATE))
                    .flatMap { listFiles(it, true) }
                    .filterNot { it.file.name == " pak_log" || it.file.name == "LOCK" || it.file.name.endsWith(".lock") }
        },
        Definition("tmp_files", "Temp Files (\$TMPDIR)", "Temporary files that can be recreated", CleanupSafetyLevel.SAFE, true) { context, now ->
            (listFiles(LocalEnvironmentManager.getTmpDir(context), true) + listFiles(File(LocalEnvironmentManager.getHomeDir(context), "tmp"), true))
                .filter { it.file.name.endsWith(".tmp", true) || it.file.name.endsWith(".part", true) || it.file.parentFile?.name == "tmp" }
                .filter { now - it.file.lastModified() >= 60 * 60 * 1000L }
        },
        Definition("old_logs", "Old Logs & Diagnostics (>7 days)", "Developer and crash logs older than seven days", CleanupSafetyLevel.SAFE, true) { context, now ->
            val roots = listOf(
                File(context.filesDir, "logs"),
                File(LocalEnvironmentManager.getHomeDir(context), ".gemini/antigravity-cli/logs"),
                File(LocalEnvironmentManager.getHomeDir(context), ".codex/log")
            )
            roots.flatMap { listFiles(it, true) }.filter { file ->
                (file.file.name.endsWith(".log", true) || file.file.name.matches(Regex(".+\\.log\\..+"))) && now - file.file.lastModified() > SEVEN_DAYS
            }
        },
        Definition("pkg_caches", "Package Manager Caches", "Downloaded packages that package managers can fetch again", CleanupSafetyLevel.REBUILDABLE, false) { context, _ ->
            listOf(
                File(context.filesDir, "usr/var/cache/apt/archives"),
                File(LocalEnvironmentManager.getHomeDir(context), ".npm/_cacache"),
                File(LocalEnvironmentManager.getHomeDir(context), ".cache/pip"),
                File(LocalEnvironmentManager.getHomeDir(context), ".cache/go-build"),
                File(LocalEnvironmentManager.getHomeDir(context), ".cache/yarn"),
                File(LocalEnvironmentManager.getHomeDir(context), ".local/share/pnpm/store")
            ).flatMap { listFiles(it, true) }.filter { it.file.name.endsWith(".deb", true) || !it.file.name.startsWith(".") }
        },
        Definition("build_artifacts", "Project Build & Gradle Caches", "Rebuildable Gradle and project build output", CleanupSafetyLevel.REBUILDABLE, false) { context, _ ->
            val home = LocalEnvironmentManager.getHomeDir(context)
            val projects = File(home, "projects").listFilesNoLinks().orEmpty().filter { it.isDirectory }
            listFiles(File(home, ".gradle/caches"), true) + listFiles(File(home, ".gradle/daemon"), true) +
                projects.flatMap { listFiles(File(it, "app/build"), true) + listFiles(File(it, "build"), true) }
        },
        Definition("old_backups_tails", "Old Stale Backups & Archives (>30 days)", "Old exported backup archives; active chats are never scanned", CleanupSafetyLevel.OLD_FILES, false) { _, now ->
            val backupDir = File(StoragePaths.defaultBackupDir)
            listFiles(backupDir, false).filter { file ->
                file.file.isFile && file.file.name.matches(Regex("(?i)(chats_backup|backup|export).*\\.(zip|tar|gz|tgz|7z)$")) && now - file.file.lastModified() > THIRTY_DAYS
            }
        }
    )

    private fun listFiles(root: File, recursive: Boolean): List<Candidate> {
        if (!isAllowedRoot(root)) return emptyList()
        val result = ArrayList<Candidate>()
        fun visit(dir: File) {
            if (!isAllowedDirectory(dir)) return
            dir.listFilesNoLinks().orEmpty().forEach { child ->
                if (isRegularFile(child) && isAllowedFile(child)) result += Candidate(child, child.length().coerceAtLeast(0))
                else if (recursive && isAllowedDirectory(child)) visit(child)
            }
        }
        if (isRegularFile(root)) result += Candidate(root, root.length().coerceAtLeast(0)) else visit(root)
        return result
    }

    private fun isRegularFile(file: File): Boolean = runCatching { Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)
    private fun isAllowedDirectory(file: File): Boolean = isAllowedRoot(file) && runCatching { Files.isDirectory(file.toPath(), LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)
    private fun isAllowedRoot(file: File): Boolean = runCatching {
        val parts = file.absolutePath.split('/').filter { it.isNotEmpty() }
        parts.none { it in protectedNames } && !parts.zipWithNext().any { (parent, name) ->
            (parent == ".gemini" && (name.startsWith("jetski-") || name == "antigem-accounts")) ||
                (parent == ".codex" && (name == "auth.json" || name == "antigem-accounts"))
        }
    }.getOrDefault(false)
    private fun isAllowedFile(file: File): Boolean = isAllowedRoot(file) && file.name !in protectedNames && !file.name.endsWith(".lock", true) && !file.name.equals("LOCK", true)
    private fun isWithinAllowedRoot(file: File): Boolean = isAllowedRoot(file) && runCatching { !Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
    private fun File.listFilesNoLinks(): Array<File>? = runCatching { listFiles()?.filter { !Files.isSymbolicLink(it.toPath()) }?.toTypedArray() }.getOrNull()
}
