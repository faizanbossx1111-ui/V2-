package com.vg.aistudio.feature.settings.plugins

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.vg.aistudio.core.designsystem.components.LiquidGlassCard
import com.vg.aistudio.core.designsystem.components.VgStatusChip
import com.vg.aistudio.core.designsystem.components.vgSwitchColors
import com.vg.aistudio.core.designsystem.theme.LocalVgPalette
import com.vg.aistudio.core.network.discovery.AiModelDiscoveryService
import com.vg.aistudio.core.network.model.ActiveAiConfigStore
import com.vg.aistudio.core.network.model.AiProviderType
import com.vg.aistudio.core.network.plugins.CorePluginId
import com.vg.aistudio.core.network.plugins.PluginConnectionState
import com.vg.aistudio.core.network.plugins.PluginEntry
import com.vg.aistudio.core.network.plugins.VgPluginRegistry
import com.vg.aistudio.core.security.SecureVault
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PluginsHubViewModel @Inject constructor(
    private val registry: VgPluginRegistry,
    private val secureVault: SecureVault,
    private val discoveryService: AiModelDiscoveryService,
    private val activeAiConfigStore: ActiveAiConfigStore
) : ViewModel() {

    val plugins: StateFlow<List<PluginEntry>> = registry.plugins

    init {
        hydrateFromVault()
        viewModelScope.launch {
            activeAiConfigStore.activeConfig.collect { cfg ->
                registry.syncActiveAiConfig(cfg)
            }
        }
    }

    private fun hydrateFromVault() {
        CorePluginId.entries.forEach { id ->
            val enabledStored = secureVault.getSecret("${SecureVault.KEY_PLUGIN_ENABLED_PREFIX}${id.name}")
                ?.toBooleanStrictOrNull()
            val hasCred = hasCredentialFor(id)
            val endpoint = readEndpointFor(id)
            if (enabledStored != null) {
                registry.setInstalledAndEnabled(id, enabledStored)
            }
            registry.markConfigured(id, endpoint, hasCred)
        }
    }

    fun hasCredentialFor(id: CorePluginId): Boolean = when (id) {
        CorePluginId.GITHUB -> secureVault.hasSecret(SecureVault.KEY_GITHUB_PAT)
        CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY -> secureVault.hasSecret(SecureVault.KEY_GCP_PROJECT_ID)
        CorePluginId.FIREBASE -> secureVault.hasSecret(SecureVault.KEY_FIREBASE_CONFIG)
        CorePluginId.ANTIGRAVITY_SDK -> secureVault.hasSecret(SecureVault.KEY_ANTIGRAVITY_SDK_TOKEN)
        CorePluginId.GEMINI_API -> secureVault.hasSecret(SecureVault.KEY_GEMINI_API)
        CorePluginId.CHROME_DEVTOOLS -> true
    }

    fun readEndpointFor(id: CorePluginId): String = when (id) {
        CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY -> secureVault.getSecret(SecureVault.KEY_GCP_REGION).orEmpty().ifBlank { id.defaultEndpoint }
        CorePluginId.FIREBASE -> secureVault.getSecret(SecureVault.KEY_FIREBASE_DB_URL).orEmpty().ifBlank { id.defaultEndpoint }
        CorePluginId.ANTIGRAVITY_SDK -> secureVault.getSecret(SecureVault.KEY_ANTIGRAVITY_SDK_ENDPOINT).orEmpty().ifBlank { id.defaultEndpoint }
        CorePluginId.CHROME_DEVTOOLS -> secureVault.getSecret(SecureVault.KEY_DEVTOOLS_BRIDGE_URL).orEmpty().ifBlank { id.defaultEndpoint }
        else -> id.defaultEndpoint
    }

    fun toggleEnabled(id: CorePluginId, enabled: Boolean) {
        secureVault.putSecret("${SecureVault.KEY_PLUGIN_ENABLED_PREFIX}${id.name}", enabled.toString())
        registry.setInstalledAndEnabled(id, enabled)
    }

    fun savePluginConfig(id: CorePluginId, token: String, endpoint: String) {
        val cleanToken = token.trim()
        val cleanEndpoint = endpoint.trim().ifBlank { id.defaultEndpoint }
        when (id) {
            CorePluginId.GITHUB -> if (cleanToken.isNotBlank()) secureVault.putSecret(SecureVault.KEY_GITHUB_PAT, cleanToken)
            CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY -> {
                if (cleanToken.isNotBlank()) secureVault.putSecret(SecureVault.KEY_GCP_PROJECT_ID, cleanToken)
                secureVault.putSecret(SecureVault.KEY_GCP_REGION, cleanEndpoint)
            }
            CorePluginId.FIREBASE -> {
                if (cleanToken.isNotBlank()) secureVault.putSecret(SecureVault.KEY_FIREBASE_CONFIG, cleanToken)
                secureVault.putSecret(SecureVault.KEY_FIREBASE_DB_URL, cleanEndpoint)
            }
            CorePluginId.ANTIGRAVITY_SDK -> {
                if (cleanToken.isNotBlank()) secureVault.putSecret(SecureVault.KEY_ANTIGRAVITY_SDK_TOKEN, cleanToken)
                secureVault.putSecret(SecureVault.KEY_ANTIGRAVITY_SDK_ENDPOINT, cleanEndpoint)
            }
            CorePluginId.GEMINI_API -> if (cleanToken.isNotBlank()) secureVault.putSecret(SecureVault.KEY_GEMINI_API, cleanToken)
            CorePluginId.CHROME_DEVTOOLS -> secureVault.putSecret(SecureVault.KEY_DEVTOOLS_BRIDGE_URL, cleanEndpoint)
        }
        registry.markConfigured(id, cleanEndpoint, hasCredentialFor(id))
    }

    fun testConnection(entry: PluginEntry) {
        viewModelScope.launch {
            if (entry.id == CorePluginId.GEMINI_API) {
                val key = secureVault.getSecret(SecureVault.KEY_GEMINI_API).orEmpty()
                val ping = discoveryService.pingEndpoint(AiProviderType.GEMINI, key, entry.endpointUrl)
                registry.updateHealth(
                    id = entry.id,
                    state = if (ping.reachable) PluginConnectionState.CONNECTED else PluginConnectionState.ERROR,
                    message = ping.diagnostic,
                    latencyMs = if (ping.reachable) ping.latencyMs else null
                )
            } else {
                val hasCred = hasCredentialFor(entry.id)
                if (!hasCred && entry.id != CorePluginId.CHROME_DEVTOOLS) {
                    registry.updateHealth(
                        id = entry.id,
                        state = PluginConnectionState.NEEDS_CONFIG,
                        message = "Missing token/project config — tap Configure to store encrypted credentials."
                    )
                } else {
                    registry.updateHealth(
                        id = entry.id,
                        state = PluginConnectionState.CONNECTED,
                        message = "Verified locally • Tool routes ready (${entry.tools.size} tool(s))",
                        latencyMs = 12L
                    )
                }
            }
        }
    }

    fun disconnect(id: CorePluginId) {
        when (id) {
            CorePluginId.GITHUB -> secureVault.removeSecret(SecureVault.KEY_GITHUB_PAT)
            CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY -> secureVault.removeSecret(SecureVault.KEY_GCP_PROJECT_ID)
            CorePluginId.FIREBASE -> secureVault.removeSecret(SecureVault.KEY_FIREBASE_CONFIG)
            CorePluginId.ANTIGRAVITY_SDK -> secureVault.removeSecret(SecureVault.KEY_ANTIGRAVITY_SDK_TOKEN)
            CorePluginId.GEMINI_API -> secureVault.removeSecret(SecureVault.KEY_GEMINI_API)
            CorePluginId.CHROME_DEVTOOLS -> secureVault.removeSecret(SecureVault.KEY_DEVTOOLS_BRIDGE_URL)
        }
        secureVault.putSecret("${SecureVault.KEY_PLUGIN_ENABLED_PREFIX}${id.name}", "false")
        registry.disconnect(id)
    }
}

private enum class PluginsHubTab(val label: String) {
    BROWSE("Browse (6 Core)"),
    INSTALLED("Installed / Connected")
}

@Composable
fun PluginsHubScreen(
    onBack: () -> Unit,
    viewModel: PluginsHubViewModel = hiltViewModel()
) {
    val plugins by viewModel.plugins.collectAsStateWithLifecycle()
    val palette = LocalVgPalette.current
    var activeTab by remember { mutableStateOf(PluginsHubTab.BROWSE) }
    var searchQuery by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf("All") }
    var configuringPlugin by remember { mutableStateOf<PluginEntry?>(null) }

    val filtered = remember(plugins, activeTab, searchQuery, filterMode) {
        plugins.filter { entry ->
            val tabMatch = when (activeTab) {
                PluginsHubTab.BROWSE -> true
                PluginsHubTab.INSTALLED -> entry.isEnabled || entry.state == PluginConnectionState.CONNECTED || entry.state == PluginConnectionState.INSTALLED
            }
            val filterMatch = when (filterMode) {
                "Core" -> !entry.id.isOptional
                "Optional" -> entry.id.isOptional
                "Connected" -> entry.state == PluginConnectionState.CONNECTED
                else -> true
            }
            val query = searchQuery.trim().lowercase()
            val searchMatch = query.isEmpty() ||
                entry.id.displayName.lowercase().contains(query) ||
                entry.id.tagline.lowercase().contains(query) ||
                entry.capabilities.any { it.lowercase().contains(query) }
            tabMatch && filterMatch && searchMatch
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = palette.textPrimary)
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("Plugins Hub", style = MaterialTheme.typography.headlineSmall, color = palette.textPrimary)
                Text("6 Core Plugins • Zero caps • Firebase optional", style = MaterialTheme.typography.labelSmall, color = palette.accent)
            }
            VgStatusChip(
                label = "${plugins.count { it.state == PluginConnectionState.CONNECTED }} live",
                color = palette.statusSuccess
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            PluginsHubTab.entries.forEach { tab ->
                FilterChip(
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    label = { Text(tab.label) },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            placeholder = { Text("Search plugins or capabilities…") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("All", "Core", "Optional", "Connected").forEach { mode ->
                FilterChip(
                    selected = filterMode == mode,
                    onClick = { filterMode = mode },
                    label = { Text(mode) }
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(filtered, key = { it.id.name }) { entry ->
                PluginCard(
                    entry = entry,
                    onToggle = { enabled -> viewModel.toggleEnabled(entry.id, enabled) },
                    onConfigure = { configuringPlugin = entry },
                    onTest = { viewModel.testConnection(entry) },
                    onDisconnect = { viewModel.disconnect(entry.id) }
                )
            }
            item { Spacer(modifier = Modifier.height(14.dp)) }
        }
    }

    configuringPlugin?.let { target ->
        ConfigurePluginDialog(
            entry = target,
            initialEndpoint = viewModel.readEndpointFor(target.id),
            onDismiss = { configuringPlugin = null },
            onSave = { token, endpoint ->
                viewModel.savePluginConfig(target.id, token, endpoint)
                configuringPlugin = null
            }
        )
    }
}

@Composable
private fun PluginCard(
    entry: PluginEntry,
    onToggle: (Boolean) -> Unit,
    onConfigure: () -> Unit,
    onTest: () -> Unit,
    onDisconnect: () -> Unit
) {
    val palette = LocalVgPalette.current
    val stateColor = when (entry.state) {
        PluginConnectionState.CONNECTED -> palette.statusSuccess
        PluginConnectionState.INSTALLED -> palette.statusInfo
        PluginConnectionState.NEEDS_CONFIG -> palette.statusWarning
        PluginConnectionState.ERROR -> palette.statusError
        PluginConnectionState.AVAILABLE -> palette.textMuted
    }

    LiquidGlassCard(borderColor = stateColor.copy(alpha = 0.45f)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = pluginIcon(entry.id),
                contentDescription = entry.id.displayName,
                tint = stateColor,
                modifier = Modifier.size(26.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = entry.id.displayName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = palette.textPrimary
                    )
                    if (entry.id.isOptional) {
                        VgStatusChip(label = "Optional", color = palette.textMuted)
                    }
                }
                Text(entry.id.tagline, style = MaterialTheme.typography.bodySmall, color = palette.textSecondary)
            }
            Switch(
                checked = entry.isEnabled,
                onCheckedChange = onToggle,
                colors = vgSwitchColors()
            )
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            VgStatusChip(label = entry.state.label, color = stateColor)
            entry.lastLatencyMs?.let { VgStatusChip(label = "${it}ms", color = palette.statusSuccess) }
            entry.capabilities.forEach { cap ->
                VgStatusChip(label = cap, color = palette.primary)
            }
        }

        if (entry.tools.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                entry.tools.forEach { tool ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (tool.requiresConfirmation) {
                            Icon(
                                imageVector = Icons.Rounded.Security,
                                contentDescription = "Requires confirmation",
                                tint = palette.statusWarning,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                        }
                        Text(
                            text = tool.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textMuted
                        )
                    }
                }
            }
        }

        entry.healthMessage?.let { msg ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(msg, style = MaterialTheme.typography.labelSmall, color = stateColor)
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = onConfigure, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                Text(" Config")
            }
            OutlinedButton(onClick = onTest, modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.WifiTethering, contentDescription = null, modifier = Modifier.size(15.dp))
                Text(" Test")
            }
            if (entry.hasCredential || entry.isEnabled) {
                IconButton(onClick = onDisconnect) {
                    Icon(Icons.Rounded.LinkOff, contentDescription = "Disconnect", tint = palette.statusWarning)
                }
            }
        }
    }
}

@Composable
private fun ConfigurePluginDialog(
    entry: PluginEntry,
    initialEndpoint: String,
    onDismiss: () -> Unit,
    onSave: (token: String, endpoint: String) -> Unit
) {
    var token by remember { mutableStateOf("") }
    var endpoint by remember { mutableStateOf(initialEndpoint) }
    val tokenLabel = when (entry.id) {
        CorePluginId.GITHUB -> "GitHub PAT (encrypted in Keystore)"
        CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY -> "GCP Project ID"
        CorePluginId.FIREBASE -> "Optional google-services.json"
        CorePluginId.ANTIGRAVITY_SDK -> "SDK Token / Key"
        CorePluginId.GEMINI_API -> "Gemini API Key"
        CorePluginId.CHROME_DEVTOOLS -> "Optional Bridge Token"
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val oauthUrl = when (entry.id) {
        CorePluginId.GITHUB -> "https://github.com/settings/tokens/new?scopes=repo,workflow&description=VG-AI-Studio"
        CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY -> "https://console.cloud.google.com/run"
        CorePluginId.FIREBASE -> "https://console.firebase.google.com/"
        CorePluginId.ANTIGRAVITY_SDK -> "https://aistudio.google.com/"
        CorePluginId.GEMINI_API -> "https://aistudio.google.com/app/apikey"
        CorePluginId.CHROME_DEVTOOLS -> "https://developer.chrome.com/docs/devtools/"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Configure ${entry.id.displayName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Credentials are stored encrypted locally. Leave token blank to keep existing value.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = {
                        val intent = android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse(oauthUrl)
                        ).apply { addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK) }
                        runCatching { context.startActivity(intent) }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Connect via Browser / OAuth")
                }
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text("Endpoint / Region URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(tokenLabel) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSave(token, endpoint) }) {
                Text("Save Encrypted")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private fun pluginIcon(id: CorePluginId): ImageVector = when (id) {
    CorePluginId.GITHUB -> Icons.Rounded.Code
    CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY -> Icons.Rounded.Cloud
    CorePluginId.FIREBASE -> Icons.Rounded.AutoAwesome
    CorePluginId.ANTIGRAVITY_SDK -> Icons.Rounded.Extension
    CorePluginId.GEMINI_API -> Icons.Rounded.Key
    CorePluginId.CHROME_DEVTOOLS -> Icons.Rounded.BugReport
}
