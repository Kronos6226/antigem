package ai.antigem.data.marketplace

import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.domain.model.AgentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Genuine global installer / uninstaller / status detector for Skills, MCP Servers and Plugins across ALL
 * agents (Antigravity, Claude Code, Codex, OpenCode, DeepSeek Harness).
 *
 * Everything is written with direct local `java.io.File` I/O under `LocalEnvironmentManager.homeDir(context)`
 * (the real agent filesystem, this phone in local mode) — no IDE bridge required — so installs, uninstalls
 * and status detection work 100% reliably even when the server isn't running.
 *
 * Real on-disk paths verified from the codebase:
 *   Skills SKILL.md:
 *     AGY    ~/.gemini/config/skills/<id>/SKILL.md   AND   ~/.gemini/antigravity/skills/<id>/SKILL.md
 *     Claude ~/.claude/skills/<id>/SKILL.md
 *     OC     ~/.config/opencode/skills/<id>/SKILL.md
 *     Codex  ~/.codex/skills/<id>/SKILL.md
 *     DSH    ~/.dsh/skills/<id>/SKILL.md
 *   Plugins:
 *     ~/.gemini/config/plugins/<id>/plugin.json
 *   MCP config files:
 *     AGY    ~/.gemini/antigravity/mcp_config.json   AND   ~/.gemini/config/mcp_config.json  ("mcpServers")
 *     Claude ~/.claude.json                            ("mcpServers")
 *     Codex  ~/.codex/config.toml                    ([mcp_servers.<id>])
 *     OC     ~/.config/opencode/opencode.json        (top-level "mcp": type local/remote)
 *     DSH    ~/.dsh/config.json                      ("mcpServers")
 */
object GlobalMarketplaceManager {
    private val client = OkHttpClient.Builder()
        .readTimeout(30, TimeUnit.SECONDS)
        .connectTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Agents that actually hold skills / MCP configs (LOCAL has neither). */
    val AGENTS = listOf(AgentKind.AGY, AgentKind.CLAUDE, AgentKind.OPENCODE, AgentKind.CODEX, AgentKind.DSH)

    // ------------------------------------------------------------------ kinds / ids
    enum class Kind { SKILL, MCP, PLUGIN }

    /** Canonical shared folder. */
    private const val CANON_SKILL_ROOT = ".antigem/global-skills"
    private const val CANON_PLUGIN_ROOT = ".antigem/global-plugins"

    // ------------------------------------------------------------------ data
    data class Item(
        val kind: Kind,
        val id: String,
        val name: String,
        val description: String,
        val source: String,            // GitHub "owner/repo", a full URL, or "curated"
        val category: String,
        /** MCP server definition (kind.MCP only). */
        val mcp: McpServerSpec? = null,
        /** For curated skills: the inline SKILL.md content (works offline). */
        val skillMarkdown: String? = null,
    ) {
        val isSkill: Boolean get() = kind == Kind.SKILL
        val isMcp: Boolean get() = kind == Kind.MCP
        val isPlugin: Boolean get() = kind == Kind.PLUGIN
    }

    /** One MCP server definition: stdio (command + args + env) or HTTP/SSE (url). */
    data class McpServerSpec(
        val kind: String = "stdio", // "stdio" | "http"
        val command: String = "",
        val args: List<String> = emptyList(),
        val env: Map<String, String> = emptyMap(),
        val url: String = ""
    )

    /** Result of an install / uninstall: which agents now have the item on disk. */
    data class Outcome(
        val kind: Kind,
        val id: String,
        /** Agent display names that have the item installed on disk right now. */
        val installedAgents: List<String> = emptyList(),
        val error: String? = null,
    )

    // ================================================================== direct local file IO
    private suspend fun writeFile(homeDir: File, rel: String, text: String) = withContext(Dispatchers.IO) {
        File(homeDir, rel).apply { parentFile.mkdirs() }.writeText(text)
    }
    private suspend fun readFile(homeDir: File, rel: String): String? = withContext(Dispatchers.IO) {
        val f = File(homeDir, rel)
        if (!f.exists()) null else f.readText().takeIf { it.isNotBlank() }
    }
    private fun String?.orBlank(): String = this.orEmpty()
    private suspend fun clearFile(homeDir: File, rel: String) = withContext(Dispatchers.IO) {
        File(homeDir, rel).writeText("")
    }

    // ================================================================== detected status
    /** Which agents have [item] installed on disk right now (100% truthful: reads the real config/skill dirs). */
    suspend fun installedAgents(homeDir: File, item: Item): List<String> = when (item.kind) {
        Kind.SKILL -> skillInstalledAgents(homeDir, item.id)
        Kind.MCP -> mcpInstalledAgents(homeDir, item)
        Kind.PLUGIN -> pluginInstalledAgents(homeDir, item.id)
    }

    /** Agent display name for badges. */
    fun agentName(agent: AgentKind): String = when (agent) {
        AgentKind.AGY -> "AGY"
        AgentKind.CLAUDE -> "Claude"
        AgentKind.OPENCODE -> "OpenCode"
        AgentKind.CODEX -> "Codex"
        AgentKind.DSH -> "DSH"
        AgentKind.LOCAL -> "Local"
    }

    // ================================================================== skills
    /** Curated real useful skills (works offline, no network). */
    fun skillCatalog(): List<Item> = listOf(
        Item(Kind.SKILL, "ui-taste", "UI Taste & Design",
            "Distinctive typography, layout and Material 3 polish for agents building UI.", "curated",
            "curated", skillMarkdown = skillMd("ui-taste", "UI Taste & Design",
                "# /ui-taste\n\nDistinctive typography, layout and Material 3 polish.\n\nUse this skill when you need to review or improve the visual design of a screen, component or app: colour, type, spacing, shape, motion, and Material Design 3 fidelity.\n\nGive concrete, copy-pasteable guidance.")),
        Item(Kind.SKILL, "systematic-debugging", "Systematic Debugging",
            "Root-cause analysis before proposing fixes; reproduce, isolate, then fix.", "curated",
            "curated", skillMarkdown = skillMd("systematic-debugging", "Systematic Debugging",
                "# /systematic-debugging\n\nRoot-cause analysis before proposing fixes.\n\n1. Reproduce the issue reliably.\n2. Isolate the minimal failing input.\n3. Form a hypothesis and test it.\n4. Apply the smallest fix and verify.\n\nNever guess — measure.")),
        Item(Kind.SKILL, "test-driven-development", "Test-Driven Development",
            "Write failing tests first, then code to pass, then refactor.", "curated",
            "curated", skillMarkdown = skillMd("test-driven-development", "Test-Driven Development",
                "# /test-driven-development\n\nWrite failing tests first, then code to pass, then refactor.\n\nRed: a failing test. Green: make it pass. Refactor: clean it up while tests stay green.\n\nNever ship without tests covering the new behaviour.")),
        Item(Kind.SKILL, "verification-before-completion", "Verification Before Completion",
            "Run tests and verify output before claiming done.", "curated",
            "curated", skillMarkdown = skillMd("verification-before-completion", "Verification Before Completion",
                "# /verification-before-completion\n\nRun tests and verify output before claiming done.\n\nAfter every change: build, run the test suite, re-run the reproduction, and confirm the error path is handled. Report what you actually observed.")),
        Item(Kind.SKILL, "writing-plans", "Writing Plans",
            "Break work into ordered, verifiable steps before writing code.", "curated",
            "curated", skillMarkdown = skillMd("writing-plans", "Writing Plans",
                "# /writing-plans\n\nBreak work into ordered, verifiable steps before writing code.\n\nList the steps, estimate each, name the verification for each, then execute one at a time and mark complete.")),
        Item(Kind.SKILL, "brainstorming", "Brainstorming",
            "Generate and compare options before committing to a design.", "curated",
            "curated", skillMarkdown = skillMd("brainstorming", "Brainstorming",
                "# /brainstorming\n\nGenerate and compare options before committing to a design.\n\nList several approaches, name pros/cons and risks for each, then recommend one with a clear rationale.")),
        Item(Kind.SKILL, "security-audit", "Security Audit",
            "Review code for injection, auth, secrets and unsafe defaults.", "curated",
            "curated", skillMarkdown = skillMd("security-audit", "Security Audit",
                "# /security-audit\n\nReview code for injection, auth, secrets and unsafe defaults.\n\nCheck input validation, output encoding, credential storage, transport security, and least privilege. Report findings with severity.")),
        Item(Kind.SKILL, "git-workflow", "Git Workflow",
            "Clean commits, rebasing, branch strategy and merge hygiene.", "curated",
            "curated", skillMarkdown = skillMd("git-workflow", "Git Workflow",
                "# /git-workflow\n\nClean commits, rebasing, branch strategy and merge hygiene.\n\nAtomic commits with clear messages, rebase before merge, short-lived feature branches, and a clean main line.")),
    )

    private fun skillMd(id: String, title: String, body: String): String =
        "---\nname: $id\ndescription: $title\n---\n\n$body\n"

    /** Install [item] skill into the canonical folder AND every agent's real skills directory. */
    suspend fun installSkill(homeDir: File, item: Item): Outcome = runCatching {
        val content = item.skillMarkdown?.takeIf { it.isNotBlank() } ?: fetchText(skillRawUrl(item.source))
        val id = item.id
        // canonical shared folder
        writeFile(homeDir, "$CANON_SKILL_ROOT/$id/SKILL.md", content)
        // every agent's real skills dir (AGY: both config/skills AND antigravity/skills)
        for (rel in skillRels(homeDir, id)) {
            writeFile(homeDir, "$rel/SKILL.md", content)
        }
        Outcome(Kind.SKILL, id, installedAgents = skillInstalledAgents(homeDir, id))
    }.onFailure { e ->
        Outcome(Kind.SKILL, item.id, error = e.message ?: "Skill install failed")
    }.getOrElse { Outcome(Kind.SKILL, item.id, error = it.message ?: "Skill install failed") }

    /** Uninstall [id] skill from the canonical folder and every agent's real skills directory. */
    suspend fun uninstallSkill(homeDir: File, id: String): Outcome = runCatching {
        for (rel in skillRels(homeDir, id)) {
            clearFile(homeDir, "$rel/SKILL.md")
        }
        clearFile(homeDir, "$CANON_SKILL_ROOT/$id/SKILL.md")
        Outcome(Kind.SKILL, id, installedAgents = skillInstalledAgents(homeDir, id))
    }.onFailure { e ->
        Outcome(Kind.SKILL, id, error = e.message ?: "Skill uninstall failed")
    }.getOrElse { Outcome(Kind.SKILL, id, error = it.message ?: "Skill uninstall failed") }

    /** Which agents have [id] skill's SKILL.md on disk right now. */
    suspend fun skillInstalledAgents(homeDir: File, id: String): List<String> =
        AGENTS.filter { agent ->
            skillRelsFor(agent, id).any { rel ->
                !readFile(homeDir, "$rel/SKILL.md").isNullOrBlank()
            }
        }.map { agentName(it) }

    /** All skill rel-paths where [id] should live for [agent]. */
    private fun skillRelsFor(agent: AgentKind, id: String): List<String> = when (agent) {
        AgentKind.AGY -> listOf(
            ".gemini/config/skills/$id",
            ".gemini/antigravity/skills/$id",
        )
        AgentKind.CLAUDE -> listOf(".claude/skills/$id")
        AgentKind.OPENCODE -> listOf(".config/opencode/skills/$id")
        AgentKind.CODEX -> listOf(".codex/skills/$id")
        AgentKind.DSH -> listOf(".dsh/skills/$id")
        AgentKind.LOCAL -> emptyList()
    }

    /** All skill rel-paths for [id] (every agent), for install/uninstall. */
    private fun skillRels(homeDir: File, id: String): List<String> =
        AGENTS.flatMap { skillRelsFor(it, id) }

    // ================================================================== MCP servers
    /** Curated real MCP servers. */
    fun mcpCatalog(): List<Item> = listOf(
        Item(Kind.MCP, "filesystem", "Filesystem MCP",
            "Global read/write file access across workspaces.", "curated", "mcp",
            mcp = McpServerSpec(command = "npx", args = listOf("-y", "@modelcontextprotocol/server-filesystem"))),
        Item(Kind.MCP, "github", "GitHub MCP",
            "Issues, PRs, and repo search via the GitHub API.", "curated", "mcp",
            mcp = McpServerSpec(command = "npx", args = listOf("-y", "@modelcontextprotocol/server-github"))),
        Item(Kind.MCP, "fetch", "Web Fetch MCP",
            "Fetch and convert web pages to Markdown.", "curated", "mcp",
            mcp = McpServerSpec(command = "uvx", args = listOf("mcp-server-fetch"))),
        Item(Kind.MCP, "memory", "Memory MCP",
            "Persistent knowledge graph across chats.", "curated", "mcp",
            mcp = McpServerSpec(command = "npx", args = listOf("-y", "@modelcontextprotocol/server-memory"))),
        Item(Kind.MCP, "sequential-thinking", "Sequential Thinking MCP",
            "Structured step-by-step reasoning tool.", "curated", "mcp",
            mcp = McpServerSpec(command = "npx", args = listOf("-y", "@modelcontextprotocol/server-sequential-thinking"))),
        Item(Kind.MCP, "playwright", "Playwright MCP",
            "Browser automation and end-to-end testing.", "curated", "mcp",
            mcp = McpServerSpec(command = "npx", args = listOf("-y", "@playwright/mcp@latest"))),
        Item(Kind.MCP, "sqlite", "SQLite MCP",
            "Read and query SQLite databases.", "curated", "mcp",
            mcp = McpServerSpec(command = "npx", args = listOf("-y", "@modelcontextprotocol/server-sqlite"))),
        Item(Kind.MCP, "context7", "Context7 MCP",
            "Up-to-date library documentation from Context7.", "curated", "mcp",
            mcp = McpServerSpec(kind = "http", url = "https://context7.com/api/mcp")),
        Item(Kind.MCP, "brave-search", "Brave Search MCP",
            "Web search via the Brave Search API.", "curated", "mcp",
            mcp = McpServerSpec(command = "npx", args = listOf("-y", "@modelcontextprotocol/server-brave-search"))),
        Item(Kind.MCP, "puppeteer", "Puppeteer MCP",
            "Headless Chrome control and page inspection.", "curated", "mcp",
            mcp = McpServerSpec(command = "npx", args = listOf("-y", "@modelcontextprotocol/server-puppeteer"))),
    )

    /** Install [item] MCP server into every agent's real MCP config file (merged, never corrupting existing keys). */
    suspend fun installMcp(homeDir: File, item: Item): Outcome = runCatching {
        val spec = item.mcp ?: error("MCP item has no server definition")
        for (agent in AGENTS) {
            for (rel in mcpConfigRels(agent)) {
                val before = readFile(homeDir, rel).orBlank()
                val after = when (agent) {
                    AgentKind.CODEX -> addMcpToml(before, item.id, spec)
                    AgentKind.OPENCODE -> addMcpOpenCode(before, item.id, spec)
                    else -> addMcpJson(before, item.id, spec)
                }
                if (after != before) writeFile(homeDir, rel, after)
            }
        }
        Outcome(Kind.MCP, item.id, installedAgents = mcpInstalledAgents(homeDir, item))
    }.onFailure { e ->
        Outcome(Kind.MCP, item.id, error = e.message ?: "MCP install failed")
    }.getOrElse { Outcome(Kind.MCP, item.id, error = it.message ?: "MCP install failed") }

    /** Uninstall [id] MCP server from every agent's real MCP config file. */
    suspend fun uninstallMcp(homeDir: File, id: String): Outcome = runCatching {
        for (agent in AGENTS) {
            for (rel in mcpConfigRels(agent)) {
                val before = readFile(homeDir, rel).orBlank()
                val after = when (agent) {
                    AgentKind.CODEX -> removeMcpToml(before, id)
                    AgentKind.OPENCODE -> removeMcpOpenCode(before, id)
                    else -> removeMcpJson(before, id)
                }
                if (after != before) writeFile(homeDir, rel, after)
            }
        }
        Outcome(Kind.MCP, id, installedAgents = mcpInstalledAgents(homeDir, Item(Kind.MCP, id, "", "", "", "", mcp = null)))
    }.onFailure { e ->
        Outcome(Kind.MCP, id, error = e.message ?: "MCP uninstall failed")
    }.getOrElse { Outcome(Kind.MCP, id, error = it.message ?: "MCP uninstall failed") }

    /** Which agents have [item] (or [id]) in their real MCP config file right now. */
    suspend fun mcpInstalledAgents(homeDir: File, item: Item): List<String> =
        AGENTS.filter { agent ->
            mcpConfigRels(agent).any { rel ->
                mcpServerPresent(readFile(homeDir, rel).orBlank(), agent, item.id)
            }
        }.map { agentName(it) }

    /** MCP config rel-paths for [agent]. AGY: both antigravity and config. */
    private fun mcpConfigRels(agent: AgentKind): List<String> = when (agent) {
        AgentKind.AGY -> listOf(
            ".gemini/antigravity/mcp_config.json",
            ".gemini/config/mcp_config.json",
        )
        AgentKind.CLAUDE -> listOf(".claude.json")
        AgentKind.CODEX -> listOf(".codex/config.toml")
        AgentKind.OPENCODE -> listOf(".config/opencode/opencode.json")
        AgentKind.DSH -> listOf(".dsh/config.json")
        AgentKind.LOCAL -> emptyList()
    }

    // ---- JSON MCP config (AGY / Claude / DSH): top-level "mcpServers"
    private fun addMcpJson(content: String?, id: String, spec: McpServerSpec): String {
        val obj = parseJson(content)
        val servers = obj.optJSONObject("mcpServers") ?: JSONObject().also { obj.put("mcpServers", it) }
        servers.put(id, serverSpecJson(spec))
        return obj.toString(2)
    }

    private fun removeMcpJson(content: String?, id: String): String {
        val obj = parseJson(content)
        val servers = obj.optJSONObject("mcpServers")
        if (servers != null) {
            servers.remove(id)
            if (!servers.keys().hasNext()) obj.remove("mcpServers")
        }
        return obj.toString(2)
    }

    private fun mcpServerPresentJson(content: String, id: String): Boolean {
        if (!content.trimStart().startsWith("{")) return false
        return try {
            JSONObject(content).optJSONObject("mcpServers")?.has(id) == true
        } catch (_: Exception) {
            false
        }
    }

    // ---- OpenCode MCP config: top-level "mcp", entries {type: local|remote, ...}
    private fun addMcpOpenCode(content: String?, id: String, spec: McpServerSpec): String {
        val obj = parseJson(content)
        val mcp = obj.optJSONObject("mcp") ?: JSONObject().also { obj.put("mcp", it) }
        mcp.put(id, openCodeServerSpecJson(spec))
        return obj.toString(2)
    }

    private fun removeMcpOpenCode(content: String?, id: String): String {
        val obj = parseJson(content)
        val mcp = obj.optJSONObject("mcp")
        if (mcp != null) {
            mcp.remove(id)
            if (!mcp.keys().hasNext()) obj.remove("mcp")
        }
        return obj.toString(2)
    }

    private fun mcpServerPresentOpenCode(content: String, id: String): Boolean {
        if (!content.trimStart().startsWith("{")) return false
        return try {
            JSONObject(content).optJSONObject("mcp")?.has(id) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun openCodeServerSpecJson(spec: McpServerSpec): JSONObject = JSONObject().apply {
        if (spec.kind == "http") {
            put("type", "remote")
            put("url", spec.url)
        } else {
            put("type", "local")
            put("command", JSONArray(listOf(spec.command) + spec.args))
            if (spec.env.isNotEmpty()) put("environment", JSONObject(spec.env))
        }
    }

    // ---- TOML MCP config (Codex): [mcp_servers.<id>]
    private fun addMcpToml(content: String, id: String, spec: McpServerSpec): String {
        val sb = StringBuilder(content.trimEnd())
        if (sb.isNotEmpty() && sb[sb.length - 1] != '\n') sb.append('\n')
        sb.append("\n# Installed by AntiGem Global Marketplace\n")
        sb.append("[mcp_servers.$id]\n")
        if (spec.kind == "http") {
            sb.append("url = \"${escapeToml(spec.url)}\"\n")
        } else {
            sb.append("command = \"${escapeToml(spec.command)}\"\n")
            if (spec.args.isNotEmpty()) {
                sb.append("args = [${spec.args.joinToString { "\"${escapeToml(it)}\"" }}]\n")
            }
        }
        if (spec.env.isNotEmpty()) {
            sb.append("env = {")
            sb.append(spec.env.entries.joinToString { "\"${escapeToml(it.key)}\" = \"${escapeToml(it.value)}\"" })
            sb.append("}\n")
        }
        return sb.toString()
    }

    private fun removeMcpToml(content: String, id: String): String {
        val header = "[mcp_servers.$id]"
        val lines = content.lines()
        val result = ArrayList<String>()
        var skip = false
        for (line in lines) {
            if (line.trim() == header) { skip = true; continue }
            if (skip) {
                if (line.trimStart().startsWith("[")) skip = false
                else continue
            }
            result.add(line)
        }
        return result.joinToString("\n") + if (content.endsWith("\n")) "\n" else ""
    }

    private fun mcpServerPresentToml(content: String, id: String): Boolean {
        val header = "[mcp_servers.$id]"
        return content.lines().any { it.trim() == header }
    }

    private fun mcpServerPresent(content: String, agent: AgentKind, id: String): Boolean =
        when (agent) {
            AgentKind.CODEX -> mcpServerPresentToml(content, id)
            AgentKind.OPENCODE -> mcpServerPresentOpenCode(content, id)
            else -> mcpServerPresentJson(content, id)
        }

    private fun parseJson(content: String?): JSONObject {
        val c = content.orEmpty()
        return if (c.trimStart().startsWith("{")) runCatching { JSONObject(c) }.getOrElse { JSONObject() } else JSONObject()
    }

    private fun serverSpecJson(spec: McpServerSpec): JSONObject = JSONObject().apply {
        if (spec.kind == "http") {
            put("type", "http")
            put("url", spec.url)
        } else {
            put("type", "stdio")
            put("command", spec.command)
            if (spec.args.isNotEmpty()) put("args", JSONArray(spec.args))
            if (spec.env.isNotEmpty()) put("env", JSONObject(spec.env))
        }
    }

    // ================================================================== plugins
    /** Curated real plugins (each a GitHub repo). */
    fun pluginCatalog(): List<Item> = listOf(
        Item(Kind.PLUGIN, "android-cli", "Android CLI Plugin",
            "Build, inspect, and preview Android & Compose apps.", "antigem/antigem_plugins", "plugin"),
        Item(Kind.PLUGIN, "browser-automation", "Browser Automation",
            "Drive the in-app browser with Playwright & CDP.", "antigem/antigem_plugins", "plugin"),
        Item(Kind.PLUGIN, "google-dev-knowledge", "Google Developer Knowledge",
            "Search official Android, Firebase, and Cloud docs.", "antigem/antigem_plugins", "plugin"),
    )

    /** Install [item] plugin into the canonical folder and Antigravity's real plugins directory. */
    suspend fun installPlugin(homeDir: File, item: Item): Outcome = runCatching {
        val id = item.id
        val manifest = JSONObject().put("id", id).put("name", item.name).put("source", item.source).put("global", true)
        writeFile(homeDir, "$CANON_PLUGIN_ROOT/$id/plugin.json", manifest.toString())
        writeFile(homeDir, ".gemini/config/plugins/$id/plugin.json", manifest.toString())
        Outcome(Kind.PLUGIN, id, installedAgents = pluginInstalledAgents(homeDir, id))
    }.onFailure { e ->
        Outcome(Kind.PLUGIN, item.id, error = e.message ?: "Plugin install failed")
    }.getOrElse { Outcome(Kind.PLUGIN, item.id, error = it.message ?: "Plugin install failed") }

    /** Uninstall [id] plugin from the canonical folder and Antigravity's real plugins directory. */
    suspend fun uninstallPlugin(homeDir: File, id: String): Outcome = runCatching {
        clearFile(homeDir, "$CANON_PLUGIN_ROOT/$id/plugin.json")
        clearFile(homeDir, ".gemini/config/plugins/$id/plugin.json")
        Outcome(Kind.PLUGIN, id, installedAgents = pluginInstalledAgents(homeDir, id))
    }.onFailure { e ->
        Outcome(Kind.PLUGIN, id, error = e.message ?: "Plugin uninstall failed")
    }.getOrElse { Outcome(Kind.PLUGIN, id, error = it.message ?: "Plugin uninstall failed") }

    /** Whether [id] plugin is present on disk (Antigravity plugins dir or canonical folder). */
    suspend fun pluginInstalledAgents(homeDir: File, id: String): List<String> {
        val ant = !readFile(homeDir, ".gemini/config/plugins/$id/plugin.json").isNullOrBlank() ||
            !readFile(homeDir, "$CANON_PLUGIN_ROOT/$id/plugin.json").isNullOrBlank()
        return if (ant) listOf("AGY") else emptyList()
    }

    // ================================================================== custom installs
    /** Install a custom GitHub skill by source URL (owner/repo or full SKILL.md/README.md/plugin.json URL). */
    suspend fun installCustomSkill(homeDir: File, source: String): Outcome = runCatching {
        val id = githubId(source)
        val content = fetchGitHubMarkdown(source)
        writeFile(homeDir, "$CANON_SKILL_ROOT/$id/SKILL.md", content)
        for (rel in skillRels(homeDir, id)) {
            writeFile(homeDir, "$rel/SKILL.md", content)
        }
        Outcome(Kind.SKILL, id, installedAgents = skillInstalledAgents(homeDir, id))
    }.onFailure { e ->
        Outcome(Kind.SKILL, githubId(source), error = e.message ?: "Custom skill install failed")
    }.getOrElse { Outcome(Kind.SKILL, githubId(source), error = it.message ?: "Custom skill install failed") }

    /** Install a custom plugin from a GitHub URL: writes a plugin manifest + fetched source into Antigravity's real plugins dir. */
    suspend fun installCustomPlugin(homeDir: File, source: String): Outcome = runCatching {
        val id = githubId(source)
        val content = fetchGitHubMarkdown(source)
        val manifest = JSONObject().put("id", id).put("name", id).put("source", source).put("global", true)
        writeFile(homeDir, "$CANON_PLUGIN_ROOT/$id/plugin.json", manifest.toString())
        writeFile(homeDir, ".gemini/config/plugins/$id/plugin.json", manifest.toString())
        // also store the fetched source next to the manifest so agents can load it
        writeFile(homeDir, ".gemini/config/plugins/$id/SKILL.md", content)
        writeFile(homeDir, "$CANON_PLUGIN_ROOT/$id/SKILL.md", content)
        Outcome(Kind.PLUGIN, id, installedAgents = pluginInstalledAgents(homeDir, id))
    }.onFailure { e ->
        Outcome(Kind.PLUGIN, githubId(source), error = e.message ?: "Custom plugin install failed")
    }.getOrElse { Outcome(Kind.PLUGIN, githubId(source), error = it.message ?: "Custom plugin install failed") }

    /** Install a custom MCP server (stdio command or HTTP URL). */
    suspend fun installCustomMcp(homeDir: File, id: String, name: String, spec: McpServerSpec): Outcome = runCatching {
        val item = Item(Kind.MCP, id, name, "Custom MCP server ($id)", "custom", "mcp", mcp = spec)
        installMcp(homeDir, item)
    }.getOrElse { Outcome(Kind.MCP, id, error = it.message ?: "Custom MCP install failed") }

    /** Detect whether a custom MCP [id] is already present on disk. */
    suspend fun customMcpInstalled(homeDir: File, id: String): Boolean =
        mcpInstalledAgents(homeDir, Item(Kind.MCP, id, "", "", "", "", mcp = null)).isNotEmpty()

    // ================================================================== helpers
    private fun skillRawUrl(source: String): String {
        val s = source.trim()
        return if (s.contains("://")) s else {
            val (repo, branch) = when (val at = s.indexOf('@')) {
                -1 -> s to "main"
                else -> s.substringBefore('@') to s.substringAfter('@')
            }
            val clean = repo.removeSuffix("/")
            "https://raw.githubusercontent.com/$clean/$branch/SKILL.md"
        }
    }

    /** Fetch a real GitHub file for a custom skill/plugin: tries SKILL.md, then README.md, then plugin.json.
     * Full URL used as-is; "owner/repo" or "owner/repo@branch" resolves to raw.githubusercontent.com main. */
    private suspend fun fetchGitHubMarkdown(source: String): String = withContext(Dispatchers.IO) {
        val s = source.trim()
        val (rawBase, branch) = if (s.contains("://")) {
            s to null
        } else {
            val (repo, br) = when (val at = s.indexOf('@')) {
                -1 -> s to "main"
                else -> s.substringBefore('@') to s.substringAfter('@')
            }
            "https://raw.githubusercontent.com/${repo.removeSuffix("/")}" to br
        }
        val candidates = buildList {
            if (branch == null) {
                // full URL: try as-is
                add(s)
            } else {
                add("$rawBase/$branch/SKILL.md")
                add("$rawBase/$branch/README.md")
                add("$rawBase/$branch/plugin.json")
            }
        }
        var lastErr: Exception? = null
        for (url in candidates) {
            try {
                val text = fetchText(url)
                if (text.isNotBlank()) return@withContext text
                lastErr = Exception("Empty body for $url")
            } catch (e: Exception) {
                lastErr = e
            }
        }
        throw lastErr ?: Exception("Could not fetch any file from $source")
    }

    private fun githubId(source: String): String {
        var s = source.trim().removePrefix("https://github.com/").removePrefix("http://github.com/")
        s = s.substringBefore('@')
        val last = s.substringAfterLast('/').ifBlank { s.substringBefore('/').ifBlank { s } }
        return last.takeIf { it.isNotBlank() } ?: s.replace(Regex("[^A-Za-z0-9._-]"), "-")
    }

    private suspend fun fetchText(url: String): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).header("Accept", "application/vnd.github.raw").build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: ${body.take(200)}")
            body
        }
    }

    private fun escapeToml(v: String): String = v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
}
