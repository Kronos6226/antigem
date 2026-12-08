package ai.antigem.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManageSpaceCleanupPolicyTest {
    private val now = 20L * 24 * 60 * 60 * 1000
    private val old = now - 8L * 24 * 60 * 60 * 1000
    private val recent = now - 2L * 24 * 60 * 60 * 1000

    @Test
    fun protectedCredentialsAndPrivateDataAreNeverClassified() {
        listOf(
            ".codex/auth.json",
            ".codex/antigem-accounts/accounts.json",
            ".gemini/antigem-accounts/accounts.json",
            ".gemini/jetski-session.json",
            ".claude/settings.json",
            ".ssh/id_rsa",
            ".gitconfig",
            "shared_prefs/preferences.xml",
            "datastore/preferences.pb",
            "files/databases/app.db",
            "notes/note.txt",
            "pets/custom.json",
            "mini-apps/app/index.html",
            "projects/demo/src/Main.kt"
        ).forEach { assertNull("Must protect $it", ManageSpaceCleanupPolicy.classify(it, now, old)) }
    }

    @Test
    fun matchesTemporaryFilesAndOnlyLogsOlderThanSevenDays() {
        assertEquals(ManageSpaceCleanupPolicy.Category.APP_CACHE, ManageSpaceCleanupPolicy.classify("app-cache/webview/data", now, recent))
        assertEquals(ManageSpaceCleanupPolicy.Category.APP_CACHE, ManageSpaceCleanupPolicy.classify("app-code-cache/dex/item", now, recent))
        assertEquals(ManageSpaceCleanupPolicy.Category.TEMP, ManageSpaceCleanupPolicy.classify("files/usr/tmp/work.tmp", now, recent))
        assertEquals(ManageSpaceCleanupPolicy.Category.TEMP, ManageSpaceCleanupPolicy.classify("tmp/work.tmp", now, recent))
        assertEquals(ManageSpaceCleanupPolicy.Category.OLD_LOGS, ManageSpaceCleanupPolicy.classify("files/logs/agent.log", now, old))
        assertEquals(ManageSpaceCleanupPolicy.Category.OLD_LOGS, ManageSpaceCleanupPolicy.classify(".gemini/antigravity-cli/logs/old.log", now, old))
        assertEquals(ManageSpaceCleanupPolicy.Category.OLD_LOGS, ManageSpaceCleanupPolicy.classify(".codex/log/session.log", now, old))
        assertNull(ManageSpaceCleanupPolicy.classify("files/logs/recent.log", now, recent))
        assertNull(ManageSpaceCleanupPolicy.classify("files/usr/tmp/nested/.codex/auth.json", now, old))
    }

    @Test
    fun matchesOnlyExplicitRebuildableCachesAndBuildOutputs() {
        assertEquals(ManageSpaceCleanupPolicy.Category.PACKAGE_CACHES, ManageSpaceCleanupPolicy.classify("files/usr/var/cache/apt/archives/pkg.deb", now, recent))
        assertEquals(ManageSpaceCleanupPolicy.Category.PACKAGE_CACHES, ManageSpaceCleanupPolicy.classify(".npm/_cacache/index-v5/item", now, recent))
        assertEquals(ManageSpaceCleanupPolicy.Category.PACKAGE_CACHES, ManageSpaceCleanupPolicy.classify(".cache/pip/http/item", now, recent))
        assertEquals(ManageSpaceCleanupPolicy.Category.PACKAGE_CACHES, ManageSpaceCleanupPolicy.classify(".cache/go-build/item", now, recent))
        assertEquals(ManageSpaceCleanupPolicy.Category.BUILD_OUTPUTS, ManageSpaceCleanupPolicy.classify(".gradle/caches/modules/item", now, recent))
        assertEquals(ManageSpaceCleanupPolicy.Category.BUILD_OUTPUTS, ManageSpaceCleanupPolicy.classify("projects/demo/app/build/outputs/apk/app.apk", now, recent))
        assertNull(ManageSpaceCleanupPolicy.classify("projects/demo/app/src/main/App.kt", now, old))
    }
}
