@file:OptIn(ExperimentalMaterial3Api::class)

package ai.antigem.ui.settings

import ai.antigem.ui.icons.StreamlineIcon
import ai.antigem.ui.icons.StreamlineIcons

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close as CloseIcon
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.marketplace.GlobalMarketplaceManager
import ai.antigem.data.marketplace.GlobalMarketplaceManager.Item
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.theme.ThemeManager
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.accent
import java.io.File
import kotlinx.coroutines.launch

@Composable
fun GlobalMarketplaceTab(
    onRefreshSkills: () -> Unit,
    onRefreshInstalledPlugins: () -> Unit,
    cardBg: Color,
    cardBorder: BorderStroke
) {
    val scope = rememberCoroutineScope()
    val manager = GlobalMarketplaceManager
    val context = androidx.compose.ui.platform.LocalContext.current
    val homeDir = LocalEnvironmentManager.getHomeDir(context)
    var selectedCategory by remember { mutableIntStateOf(-1) }
    var searchQuery by remember { mutableStateOf("") }
    var installing by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var customDialogKind by remember { mutableStateOf<GlobalMarketplaceManager.Kind?>(null) }

    val skills = remember { manager.skillCatalog() }
    val mcps = remember { manager.mcpCatalog() }
    val plugins = remember { manager.pluginCatalog() }
    val allItems = skills + mcps + plugins
    val visibleItems = (when (selectedCategory) {
        0 -> skills
        1 -> mcps
        2 -> plugins
        else -> allItems
    }).filter { searchQuery.isBlank() || it.name.contains(searchQuery, true) || it.id.contains(searchQuery, true) }
    val scheme = MaterialTheme.colorScheme

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GlobalSyncStrip(allItems.size, ThemeManager.current.name) { customDialogKind = kindForCategory(selectedCategory) }
        errorMessage?.takeIf { it.isNotBlank() }?.let { NoticeCard(it, scheme.error, Icons.Filled.Warning) { errorMessage = null } }
        statusMessage?.takeIf { it.isNotBlank() }?.let { NoticeCard(it, scheme.secondary, Icons.Filled.CheckCircle) { statusMessage = null } }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Search skills, MCPs and plugins") },
            leadingIcon = { StreamlineIcon(StreamlineIcons.Search, null, Modifier.size(19.dp), accentTint = MaterialTheme.colorScheme.primary) },
            trailingIcon = { if (searchQuery.isNotEmpty()) IconButton({ searchQuery = "" }) { StreamlineIcon(StreamlineIcons.Close, L.common.clear, Modifier.size(18.dp), accentTint = MaterialTheme.colorScheme.primary) } },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = scheme.surfaceContainerLow,
                focusedContainerColor = scheme.surfaceContainerLow,
                unfocusedBorderColor = scheme.outlineVariant,
                focusedBorderColor = scheme.primary
            )
        )
        CategoryRail(selectedCategory, listOf(allItems.size, skills.size, mcps.size, plugins.size)) { selectedCategory = it }

        if (visibleItems.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(if (searchQuery.isBlank()) "Nothing is available in this category yet." else "No marketplace items match your search.", color = scheme.onSurfaceVariant, fontSize = 13.sp)
            }
        } else {
            val listState = rememberLazyListState()
            val bounce = ai.antigem.ui.components.rememberBouncyLazyScroll(listState)
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().then(bounce.modifier),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                userScrollEnabled = bounce.userScrollEnabled,
                overscrollEffect = bounce.overscrollEffect
            ) {
                items(visibleItems, key = { it.kind.name + ":" + it.id }) { item ->
                    MarketplaceItemRow(
                        item, homeDir, manager, installing == item.id, cardBg, cardBorder,
                        onInstall = {
                            installing = item.id; errorMessage = null
                            scope.launch {
                                val outcome = when (item.kind) {
                                    GlobalMarketplaceManager.Kind.SKILL -> manager.installSkill(homeDir, item)
                                    GlobalMarketplaceManager.Kind.MCP -> manager.installMcp(homeDir, item)
                                    GlobalMarketplaceManager.Kind.PLUGIN -> manager.installPlugin(homeDir, item)
                                }
                                installing = null
                                if (!outcome.error.isNullOrBlank()) errorMessage = outcome.error
                                else { statusMessage = item.name + " installed for " + outcome.installedAgents.size + " agents"; onRefreshSkills(); onRefreshInstalledPlugins() }
                            }
                        },
                        onRemove = {
                            installing = item.id; errorMessage = null
                            scope.launch {
                                val outcome = when (item.kind) {
                                    GlobalMarketplaceManager.Kind.SKILL -> manager.uninstallSkill(homeDir, item.id)
                                    GlobalMarketplaceManager.Kind.MCP -> manager.uninstallMcp(homeDir, item.id)
                                    GlobalMarketplaceManager.Kind.PLUGIN -> manager.uninstallPlugin(homeDir, item.id)
                                }
                                installing = null
                                if (!outcome.error.isNullOrBlank()) errorMessage = outcome.error
                                else { statusMessage = item.name + " removed from every agent"; onRefreshSkills(); onRefreshInstalledPlugins() }
                            }
                        }
                    )
                }
            }
        }
    }

    customDialogKind?.let { kind ->
        CustomInstallDialog(kind, homeDir, manager, { customDialogKind = null }) {
            customDialogKind = null; statusMessage = "Added globally for every agent"; onRefreshSkills(); onRefreshInstalledPlugins()
        }
    }
}

@Composable
private fun GlobalSyncStrip(itemCount: Int, themeName: String, onAddCustom: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(18.dp), color = scheme.surfaceContainerLow, border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.7f))) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Global marketplace", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface)
                    Text(itemCount.toString() + " items ready across 5 agents. Theme: " + themeName, fontSize = 12.sp, color = scheme.onSurfaceVariant)
                }
                TextButton(onClick = onAddCustom, modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current)) {
                    StreamlineIcon(StreamlineIcons.Add, null, Modifier.size(17.dp), accentTint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(4.dp)); Text("Add custom", fontWeight = FontWeight.SemiBold)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(AgentKind.AGY to "Antigravity", AgentKind.CLAUDE to "Claude", AgentKind.CODEX to "Codex", AgentKind.OPENCODE to "OpenCode", AgentKind.DSH to "DSH").forEach { (agent, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(Modifier.size(7.dp).background(agent.accent(), CircleShape))
                        Text(label, fontSize = 10.5.sp, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryRail(selected: Int, counts: List<Int>, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(scheme.surfaceContainerHigh, RoundedCornerShape(14.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        listOf("All", "Skills", "MCPs", "Plugins").forEachIndexed { index, label ->
            val category = index - 1
            val active = selected == category
            val fill by animateColorAsState(if (active) scheme.primary else Color.Transparent, label = "category-fill")
            Surface(onClick = { onSelect(category) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp), color = fill) {
                Text(label + " " + counts[index], Modifier.padding(vertical = 10.dp).fillMaxWidth(), textAlign = TextAlign.Center, fontSize = 12.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium, color = if (active) scheme.onPrimary else scheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MarketplaceItemRow(item: Item, homeDir: File, manager: GlobalMarketplaceManager, isBusy: Boolean, cardBg: Color, cardBorder: BorderStroke, onInstall: () -> Unit, onRemove: () -> Unit) {
    var installedAgents by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(item.id, item.kind) {
        installedAgents = when (item.kind) {
            GlobalMarketplaceManager.Kind.SKILL -> manager.skillInstalledAgents(homeDir, item.id)
            GlobalMarketplaceManager.Kind.MCP -> manager.mcpInstalledAgents(homeDir, item)
            GlobalMarketplaceManager.Kind.PLUGIN -> manager.pluginInstalledAgents(homeDir, item.id)
        }
    }
    val installed = installedAgents.isNotEmpty()
    val scheme = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(18.dp), color = cardBg.copy(alpha = 0.82f), border = BorderStroke(cardBorder.width, scheme.outlineVariant.copy(alpha = 0.7f))) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(item.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.description, fontSize = 12.5.sp, lineHeight = 17.sp, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                AnimatedContent(isBusy, label = "marketplace-action") { busy ->
                    if (busy) CircularProgressIndicator(Modifier.size(22.dp).semantics { contentDescription = L.common.installing }, strokeWidth = 2.5.dp, color = scheme.primary)
                    else if (installed) OutlinedButton(onClick = onRemove, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current), shape = RoundedCornerShape(10.dp)) { Text("Remove", fontSize = 12.sp, color = scheme.error) }
                    else Button(onClick = onInstall, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current), shape = RoundedCornerShape(10.dp), colors = ButtonDefaults.buttonColors(containerColor = scheme.primary)) { StreamlineIcon(StreamlineIcons.Download, null, Modifier.size(15.dp), accentTint = MaterialTheme.colorScheme.onPrimary); Spacer(Modifier.width(5.dp)); Text("Install", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
            if (installedAgents.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Installed on", fontSize = 10.5.sp, color = scheme.onSurfaceVariant)
                installedAgents.forEach { AgentPill(it) }
            }
        }
    }
}

@Composable
private fun AgentPill(name: String) {
    val agent = when (name) { "AGY" -> AgentKind.AGY; "Claude" -> AgentKind.CLAUDE; "Codex" -> AgentKind.CODEX; "OpenCode" -> AgentKind.OPENCODE; "DSH" -> AgentKind.DSH; else -> AgentKind.LOCAL }
    val color = agent.accent()
    Surface(shape = RoundedCornerShape(7.dp), color = color.copy(alpha = 0.13f)) {
        Row(Modifier.padding(horizontal = 7.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(6.dp).background(color, CircleShape)); Text(name, fontSize = 10.sp, fontWeight = FontWeight.Medium, color = color)
        }
    }
}

@Composable
private fun NoticeCard(text: String, color: Color, icon: ImageVector, onDismiss: () -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = color.copy(alpha = 0.11f), border = BorderStroke(1.dp, color.copy(alpha = 0.35f))) {
        Row(Modifier.fillMaxWidth().padding(11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(icon, null, tint = color, modifier = Modifier.size(18.dp))
            Text(text, fontSize = 12.5.sp, color = color, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
            IconButton(onClick = onDismiss, modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(28.dp)) { StreamlineIcon(StreamlineIcons.Close, L.common.dismiss, Modifier.size(16.dp), accentTint = color) }
        }
    }
}

@Composable
private fun CustomInstallDialog(initialKind: GlobalMarketplaceManager.Kind, homeDir: File, manager: GlobalMarketplaceManager, onDismiss: () -> Unit, onInstalled: () -> Unit) {
    val scope = rememberCoroutineScope()
    var activeKind by remember { mutableStateOf(if (initialKind == GlobalMarketplaceManager.Kind.MCP) initialKind else GlobalMarketplaceManager.Kind.PLUGIN) }
    var input by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var mcpType by remember { mutableStateOf("stdio") }
    var command by remember { mutableStateOf("") }
    var args by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var installing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scheme = MaterialTheme.colorScheme

    Dialog(onDismissRequest = { if (!installing) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.9f), RoundedCornerShape(22.dp), color = scheme.surface, tonalElevation = 8.dp) {
            Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { Text("Add to all agents", fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = scheme.onSurface); Text("Choose a source and add it to the global catalog.", fontSize = 12.sp, color = scheme.onSurfaceVariant) }
                    IconButton(onClick = onDismiss, enabled = !installing) { StreamlineIcon(StreamlineIcons.Close, L.common.close, accentTint = MaterialTheme.colorScheme.primary) }
                }
                Row(Modifier.fillMaxWidth().background(scheme.surfaceContainerLow, RoundedCornerShape(12.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(GlobalMarketplaceManager.Kind.PLUGIN to "GitHub skill / plugin", GlobalMarketplaceManager.Kind.MCP to "Custom MCP server").forEach { (kind, label) ->
                        val active = activeKind == kind
                        Surface(onClick = { if (!installing) { activeKind = kind; error = null } }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(9.dp), color = if (active) scheme.primary else Color.Transparent) {
                            Text(label, Modifier.padding(horizontal = 8.dp, vertical = 10.dp), textAlign = TextAlign.Center, fontSize = 11.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium, color = if (active) scheme.onPrimary else scheme.onSurfaceVariant)
                        }
                    }
                }
                if (activeKind != GlobalMarketplaceManager.Kind.MCP) {
                    OutlinedTextField(input, { input = it; error = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Paste owner/repo or URL") }, placeholder = { Text("owner/repository") })
                    Text("Use a public GitHub repository or a direct URL to its skill/plugin.", fontSize = 12.sp, color = scheme.onSurfaceVariant)
                } else {
                    OutlinedTextField(name, { name = it; error = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Server name") }, placeholder = { Text("filesystem") })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { FilterChip(mcpType == "stdio", { mcpType = "stdio" }, label = { Text("Command") }); FilterChip(mcpType == "http", { mcpType = "http" }, label = { Text("HTTP/SSE") }) }
                    if (mcpType == "stdio") {
                        OutlinedTextField(command, { command = it; error = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Command") }, placeholder = { Text("npx") })
                        OutlinedTextField(args, { args = it; error = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Arguments") })
                    } else OutlinedTextField(url, { url = it; error = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Paste server URL") }, placeholder = { Text("https://example.com/mcp") })
                }
                error?.let { Text(it, fontSize = 12.sp, color = scheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }) }
                Spacer(Modifier.weight(1f))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss, enabled = !installing) { Text(L.common.cancel) }; Spacer(Modifier.width(8.dp))
                    Button(onClick = {
                        if (installing) return@Button
                        val valid = if (activeKind == GlobalMarketplaceManager.Kind.MCP) name.isNotBlank() && ((mcpType == "stdio" && command.isNotBlank()) || (mcpType == "http" && url.startsWith("http"))) else input.isNotBlank()
                        if (!valid) { error = if (activeKind == GlobalMarketplaceManager.Kind.MCP) "Add a name and a valid command or URL." else "Paste a GitHub owner/repo or URL."; return@Button }
                        installing = true; error = null
                        scope.launch {
                            val outcome = when (activeKind) {
                                GlobalMarketplaceManager.Kind.SKILL -> manager.installCustomSkill(homeDir, input.trim())
                                GlobalMarketplaceManager.Kind.PLUGIN -> manager.installCustomPlugin(homeDir, input.trim())
                                GlobalMarketplaceManager.Kind.MCP -> {
                                    val spec = if (mcpType == "http") GlobalMarketplaceManager.McpServerSpec(kind = "http", url = url.trim()) else GlobalMarketplaceManager.McpServerSpec(command = command.trim(), args = args.trim().split(" ").filter { it.isNotEmpty() })
                                    manager.installCustomMcp(homeDir, name.trim().ifBlank { "custom-mcp" }, name.trim().ifBlank { "Custom MCP" }, spec)
                                }
                            }
                            installing = false
                            if (!outcome.error.isNullOrBlank()) error = "Couldn't fetch repository — check the URL and try again." else onInstalled()
                        }
                    }, enabled = !installing, modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current), colors = ButtonDefaults.buttonColors(containerColor = scheme.primary)) {
                        if (installing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = scheme.onPrimary) else Text(if (activeKind == GlobalMarketplaceManager.Kind.MCP) "Add server" else "Install", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

private fun kindForCategory(category: Int): GlobalMarketplaceManager.Kind = when (category) {
    0 -> GlobalMarketplaceManager.Kind.SKILL
    1 -> GlobalMarketplaceManager.Kind.MCP
    else -> GlobalMarketplaceManager.Kind.PLUGIN
}
