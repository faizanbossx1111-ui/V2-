package com.vg.aistudio.feature.models.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.vg.aistudio.core.designsystem.components.GlowingActionButton
import com.vg.aistudio.core.designsystem.components.LiquidGlassCard
import com.vg.aistudio.core.designsystem.components.VgStatusChip
import com.vg.aistudio.core.designsystem.diagnostics.VgDiagnosticsStore
import com.vg.aistudio.core.designsystem.theme.LocalVgPalette
import com.vg.aistudio.core.network.discovery.AiModelDiscoveryService
import com.vg.aistudio.core.network.model.ActiveAiConfig
import com.vg.aistudio.core.network.model.ActiveAiConfigStore
import com.vg.aistudio.core.network.model.AiModelCatalog
import com.vg.aistudio.core.network.model.AiProviderType
import com.vg.aistudio.core.security.SecureVault
import com.vg.aistudio.feature.models.router.SmartAiRouter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ProviderUiConfig(
    val provider: AiProviderType,
    val vaultKey: String,
    val apiKey: String = "",
    val selectedModel: String = "",
    val customBaseUrl: String = "",
    val customModelName: String = "",
    val isTesting: Boolean = false,
    val lastLatencyMs: Long? = null,
    val testStatus: String? = null,
    val testSuccess: Boolean? = null,
    val lastHttpCode: Int? = null
)

@HiltViewModel
class AiProvidersViewModel @Inject constructor(
    private val secureVault: SecureVault,
    private val discoveryService: AiModelDiscoveryService,
    private val activeConfigStore: ActiveAiConfigStore,
    private val smartRouter: SmartAiRouter,
    private val diagnosticsStore: VgDiagnosticsStore
) : ViewModel() {

    private val managedProviders = listOf(
        AiProviderType.GEMINI to SecureVault.KEY_GEMINI_API,
        AiProviderType.ANTHROPIC to SecureVault.KEY_ANTHROPIC_API,
        AiProviderType.DEEPSEEK to SecureVault.KEY_DEEPSEEK_API,
        AiProviderType.OPENAI to SecureVault.KEY_OPENAI_API,
        AiProviderType.OPENROUTER to SecureVault.KEY_OPENROUTER_API,
        AiProviderType.CUSTOM to SecureVault.KEY_CUSTOM_API
    )

    private val autoVerifyJobs = mutableMapOf<AiProviderType, Job>()

    private val _providers = MutableStateFlow(loadInitial())
    val providers: StateFlow<List<ProviderUiConfig>> = _providers.asStateFlow()

    val activeConfig: StateFlow<ActiveAiConfig> = activeConfigStore.activeConfig

    private val _autoModeBanner = MutableStateFlow<String?>(null)
    val autoModeBanner: StateFlow<String?> = _autoModeBanner.asStateFlow()

    private val _isProbingAutoMode = MutableStateFlow(false)
    val isProbingAutoMode: StateFlow<Boolean> = _isProbingAutoMode.asStateFlow()

    private fun loadInitial(): List<ProviderUiConfig> = managedProviders.map { (provider, keyName) ->
        val savedModel = when (provider) {
            AiProviderType.OPENROUTER -> secureVault.getSecret(SecureVault.KEY_OPENROUTER_MODEL_ID)
            AiProviderType.CUSTOM -> secureVault.getSecret(SecureVault.KEY_CUSTOM_MODEL_NAME)
            else -> secureVault.getSecret("${SecureVault.KEY_MODEL_PREFIX}${provider.name}")
        } ?: AiModelCatalog.modelsFor(provider).firstOrNull()?.id.orEmpty()

        ProviderUiConfig(
            provider = provider,
            vaultKey = keyName,
            apiKey = secureVault.getSecret(keyName).orEmpty(),
            selectedModel = savedModel,
            customBaseUrl = if (provider == AiProviderType.CUSTOM) {
                secureVault.getSecret(SecureVault.KEY_CUSTOM_BASE_URL).orEmpty()
            } else {
                ""
            },
            customModelName = if (provider == AiProviderType.CUSTOM) {
                secureVault.getSecret(SecureVault.KEY_CUSTOM_MODEL_NAME).orEmpty()
            } else {
                ""
            }
        )
    }

    fun updateApiKey(provider: AiProviderType, value: String) {
        _providers.update { list ->
            list.map { if (it.provider == provider) it.copy(apiKey = value, testStatus = null, testSuccess = null) else it }
        }
        // Debounced Auto-Verify on API key paste/entry
        autoVerifyJobs[provider]?.cancel()
        val trimmed = value.trim()
        if (trimmed.length >= 12 && provider != AiProviderType.CUSTOM) {
            autoVerifyJobs[provider] = viewModelScope.launch {
                delay(650)
                val latest = _providers.value.firstOrNull { it.provider == provider } ?: return@launch
                testConnection(latest)
            }
        }
    }

    fun updateModel(provider: AiProviderType, modelId: String) {
        _providers.update { list -> list.map { if (it.provider == provider) it.copy(selectedModel = modelId) else it } }
    }

    fun updateCustomUrl(value: String) {
        _providers.update { list -> list.map { if (it.provider == AiProviderType.CUSTOM) it.copy(customBaseUrl = value) else it } }
    }

    fun updateCustomModelName(value: String) {
        _providers.update { list ->
            list.map { if (it.provider == AiProviderType.CUSTOM) it.copy(customModelName = value, selectedModel = value) else it }
        }
    }

    /**
     * Encrypts credentials in SecureVault AND broadcasts active provider/model/endpoint
     * to Chat, Voice/Jarvis, and Actions immediately without restarting the app.
     */
    fun saveAndApply(config: ProviderUiConfig) {
        val cleanKey = config.apiKey.trim()
        val cleanModel = config.selectedModel.trim().ifBlank {
            AiModelCatalog.modelsFor(config.provider).firstOrNull()?.id ?: "auto"
        }
        val cleanUrl = if (config.provider == AiProviderType.CUSTOM) {
            discoveryService.normalizeRestBaseUrl(config.customBaseUrl, config.provider.defaultBaseUrl)
        } else {
            config.provider.defaultBaseUrl
        }

        secureVault.putSecret(config.vaultKey, cleanKey)
        when (config.provider) {
            AiProviderType.OPENROUTER -> secureVault.putSecret(SecureVault.KEY_OPENROUTER_MODEL_ID, cleanModel)
            AiProviderType.CUSTOM -> {
                secureVault.putSecret(SecureVault.KEY_CUSTOM_BASE_URL, cleanUrl)
                secureVault.putSecret(SecureVault.KEY_CUSTOM_MODEL_NAME, config.customModelName.trim().ifBlank { cleanModel })
            }
            else -> secureVault.putSecret("${SecureVault.KEY_MODEL_PREFIX}${config.provider.name}", cleanModel)
        }

        val display = AiModelCatalog.bundledModels.firstOrNull { it.id == cleanModel }?.displayName ?: cleanModel
        activeConfigStore.applyConfig(
            provider = config.provider,
            modelId = cleanModel,
            displayName = display,
            baseUrl = cleanUrl,
            autoModeEnabled = smartRouter.isAutoModelEnabled(),
            latencyMs = config.lastLatencyMs
        )

        _providers.update { list ->
            list.map {
                if (it.provider == config.provider) {
                    it.copy(
                        testStatus = "Saved encrypted • Validating key live…",
                        testSuccess = null,
                        lastHttpCode = null
                    )
                } else it
            }
        }
        // Real-time live validation immediately on Save & Apply (Upgrade #14)
        testConnection(config.copy(apiKey = cleanKey, customBaseUrl = cleanUrl, selectedModel = cleanModel))
    }

    fun testConnection(config: ProviderUiConfig) {
        val diagSource = "API:${config.provider.name}"
        val validationError = discoveryService.validateKeyFormat(config.provider, config.apiKey)
        if (validationError != null) {
            diagnosticsStore.recordError(diagSource, validationError)
            _providers.update { list ->
                list.map {
                    if (it.provider == config.provider) it.copy(testStatus = validationError, testSuccess = false, lastHttpCode = null)
                    else it
                }
            }
            return
        }

        viewModelScope.launch {
            _providers.update { list ->
                list.map {
                    if (it.provider == config.provider) it.copy(isTesting = true, testStatus = "Validating key & latency…") else it
                }
            }
            val result = discoveryService.discoverModels(
                provider = config.provider,
                apiKey = config.apiKey.trim(),
                customBaseUrl = config.customBaseUrl.trim().takeIf { it.isNotBlank() }
            )
            if (result.error == null) {
                activeConfigStore.updateLatency(config.provider, result.latencyMs)
                diagnosticsStore.clearErrorsForSource(diagSource)
                _providers.update { list ->
                    list.map {
                        if (it.provider == config.provider) {
                            it.copy(
                                isTesting = false,
                                testSuccess = true,
                                lastHttpCode = result.httpCode ?: 200,
                                lastLatencyMs = result.latencyMs,
                                testStatus = "Valid & Connected • ${result.latencyMs}ms (${result.models.size} models)"
                            )
                        } else it
                    }
                }
            } else {
                val mappedStatus = when (result.httpCode) {
                    401, 403 -> "Invalid Key / Unauthorized (HTTP ${result.httpCode})"
                    429 -> "Rate Limit / Quota Exceeded (HTTP 429)"
                    null -> "Network Unreachable — ${result.error ?: "Unknown error"}"
                    else -> result.error ?: "HTTP ${result.httpCode}: Connection failed"
                }
                diagnosticsStore.recordError(diagSource, mappedStatus)
                _providers.update { list ->
                    list.map {
                        if (it.provider == config.provider) {
                            it.copy(
                                isTesting = false,
                                testSuccess = false,
                                lastHttpCode = result.httpCode,
                                testStatus = mappedStatus
                            )
                        } else it
                    }
                }
            }
        }
    }

    /**
     * Auto Mode: Probes all configured providers/endpoints and selects & applies
     * the healthiest, lowest-latency model in real time.
     */
    fun runAutoModeProbe() {
        viewModelScope.launch {
            _isProbingAutoMode.value = true
            _autoModeBanner.value = "Probing configured providers for lowest latency…"
            val configured = _providers.value.filter { it.apiKey.isNotBlank() || (it.provider == AiProviderType.CUSTOM && it.customBaseUrl.isNotBlank()) }
            if (configured.isEmpty()) {
                _isProbingAutoMode.value = false
                _autoModeBanner.value = "Add at least one API key (or Custom URL) to run Auto Mode."
                return@launch
            }

            val healthyLatencies = mutableMapOf<AiProviderType, Long>()
            for (cfg in configured) {
                val ping = discoveryService.pingEndpoint(
                    provider = cfg.provider,
                    apiKey = cfg.apiKey.trim(),
                    customBaseUrl = cfg.customBaseUrl.trim().takeIf { it.isNotBlank() }
                )
                if (ping.reachable) {
                    healthyLatencies[cfg.provider] = ping.latencyMs
                }
                _providers.update { list ->
                    list.map {
                        if (it.provider == cfg.provider) {
                            it.copy(
                                testSuccess = ping.reachable,
                                lastLatencyMs = if (ping.reachable) ping.latencyMs else it.lastLatencyMs,
                                testStatus = ping.diagnostic
                            )
                        } else it
                    }
                }
            }

            if (healthyLatencies.isEmpty()) {
                _autoModeBanner.value = "No configured providers responded. Check diagnostics below."
            } else {
                val winner = smartRouter.selectHealthiestLowestLatency(healthyLatencies)
                val winCfg = _providers.value.firstOrNull { it.provider == winner.provider }
                if (winCfg != null) {
                    smartRouter.setAutoModelEnabled(true)
                    saveAndApply(winCfg.copy(selectedModel = winner.modelId))
                    _autoModeBanner.value = winner.fallbackReason
                }
            }
            _isProbingAutoMode.value = false
        }
    }
}

@Composable
fun AiProvidersScreen(
    onBack: () -> Unit,
    viewModel: AiProvidersViewModel = hiltViewModel()
) {
    val providers by viewModel.providers.collectAsStateWithLifecycle()
    val activeConfig by viewModel.activeConfig.collectAsStateWithLifecycle()
    val autoModeBanner by viewModel.autoModeBanner.collectAsStateWithLifecycle()
    val isProbing by viewModel.isProbingAutoMode.collectAsStateWithLifecycle()
    val palette = LocalVgPalette.current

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
                Text("AI API Keys & Providers", style = MaterialTheme.typography.headlineSmall, color = palette.textPrimary)
                Text("Encrypted via Keystore • Works without Firebase", style = MaterialTheme.typography.labelSmall, color = palette.accent)
            }
        }
        Spacer(modifier = Modifier.height(8.dp))

        // Live Applied Summary & Auto-Mode Probe
        LiquidGlassCard(borderColor = palette.statusSuccess.copy(alpha = 0.50f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Active: ${activeConfig.provider.displayName} / ${activeConfig.modelId}",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = palette.textPrimary
                    )
                    Text(
                        text = activeConfig.latencyMs?.let { "Measured latency: ${it}ms" } ?: "Tap Save & Apply or Auto Mode to broadcast live",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                }
                VgStatusChip(label = "LIVE", color = palette.statusSuccess)
            }
            Spacer(modifier = Modifier.height(8.dp))
            GlowingActionButton(
                text = if (isProbing) "Probing Providers…" else "Auto Mode: Pick Lowest-Latency Healthy Model",
                icon = Icons.Rounded.AutoAwesome,
                onClick = { if (!isProbing) viewModel.runAutoModeProbe() },
                modifier = Modifier.fillMaxWidth()
            )
            autoModeBanner?.let { banner ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(banner, style = MaterialTheme.typography.labelSmall, color = palette.statusInfo)
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(providers, key = { it.provider.name }) { item ->
                ProviderConfigCard(
                    config = item,
                    isApplied = activeConfig.provider == item.provider && activeConfig.appliedAtMs > 0L,
                    onKeyChange = { viewModel.updateApiKey(item.provider, it) },
                    onModelChange = { viewModel.updateModel(item.provider, it) },
                    onCustomUrlChange = { viewModel.updateCustomUrl(it) },
                    onCustomModelNameChange = { viewModel.updateCustomModelName(it) },
                    onSaveAndApply = { viewModel.saveAndApply(item) },
                    onTest = { viewModel.testConnection(item) }
                )
            }
            item { Spacer(modifier = Modifier.height(14.dp)) }
        }
    }
}

@Composable
private fun ProviderConfigCard(
    config: ProviderUiConfig,
    isApplied: Boolean,
    onKeyChange: (String) -> Unit,
    onModelChange: (String) -> Unit,
    onCustomUrlChange: (String) -> Unit,
    onCustomModelNameChange: (String) -> Unit,
    onSaveAndApply: () -> Unit,
    onTest: () -> Unit
) {
    val palette = LocalVgPalette.current
    var showKey by remember { mutableStateOf(false) }
    val catalogModels = remember(config.provider) {
        if (config.provider == AiProviderType.GEMINI) {
            AiModelCatalog.referenceProfiles + AiModelCatalog.modelsFor(AiProviderType.GEMINI)
                .filter { !it.isLegacy && AiModelCatalog.referenceProfiles.none { r -> r.id == it.id } }
                .take(4)
        } else {
            AiModelCatalog.modelsFor(config.provider).filter { !it.isLegacy }.take(6)
        }
    }

    LiquidGlassCard(
        borderColor = when {
            isApplied -> palette.statusSuccess.copy(alpha = 0.70f)
            config.testSuccess == true -> palette.statusSuccess.copy(alpha = 0.50f)
            config.testSuccess == false -> palette.statusError.copy(alpha = 0.60f)
            else -> null
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.Key, contentDescription = null, tint = if (isApplied) palette.statusSuccess else palette.primary)
                Text(config.provider.displayName, style = MaterialTheme.typography.titleMedium, color = palette.textPrimary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (config.testSuccess == true) {
                    VgStatusChip(label = "Verified Live (200 OK)", color = palette.statusSuccess)
                } else if (config.isTesting) {
                    VgStatusChip(label = "Verifying…", color = palette.statusInfo)
                } else if (isApplied) {
                    VgStatusChip(label = "Selected", color = palette.primary)
                }
                VgStatusChip(
                    label = if (config.apiKey.isNotBlank()) "Key Present (Encrypted)" else "No Key",
                    color = if (config.apiKey.isNotBlank()) palette.statusSuccess else palette.statusWarning
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (config.provider == AiProviderType.CUSTOM) {
            OutlinedTextField(
                value = config.customBaseUrl,
                onValueChange = onCustomUrlChange,
                label = { Text("Gateway Base URL (https:// or wss://)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = config.customModelName,
                onValueChange = onCustomModelNameChange,
                label = { Text("Custom Model Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
        }

        OutlinedTextField(
            value = config.apiKey,
            onValueChange = onKeyChange,
            label = { Text("API Key (Auto-Verifies on paste)") },
            singleLine = true,
            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(
                        imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (showKey) "Hide key" else "Show key"
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        if (config.provider != AiProviderType.CUSTOM) {
            Spacer(modifier = Modifier.height(6.dp))
            OutlinedTextField(
                value = config.selectedModel,
                onValueChange = onModelChange,
                label = { Text("Active / Custom Model ID (future-proof)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (catalogModels.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                catalogModels.forEach { model ->
                    FilterChip(
                        selected = config.selectedModel == model.id,
                        onClick = { onModelChange(model.id) },
                        label = { Text(model.displayName) }
                    )
                }
            }
        }

        config.testStatus?.let { status ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = status,
                style = MaterialTheme.typography.labelSmall,
                color = when {
                    config.testSuccess == true -> palette.statusSuccess
                    config.lastHttpCode == 429 || (config.testSuccess == false && config.lastHttpCode == null) -> palette.statusWarning
                    config.testSuccess == false -> palette.statusError
                    else -> palette.textSecondary
                }
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlowingActionButton(
                text = "Save & Apply",
                onClick = onSaveAndApply,
                icon = Icons.Rounded.Save,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = onTest,
                enabled = !config.isTesting,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.WifiTethering, contentDescription = null)
                Text(if (config.isTesting) " Testing…" else " Test & Latency")
            }
        }
    }
}
