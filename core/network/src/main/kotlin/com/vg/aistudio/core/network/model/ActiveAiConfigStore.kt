package com.vg.aistudio.core.network.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class ActiveAiConfig(
    val provider: AiProviderType = AiProviderType.GEMINI,
    val modelId: String = "auto",
    val displayName: String = "Auto — Adapts to your needs",
    val baseUrl: String = AiProviderType.GEMINI.defaultBaseUrl,
    val autoModeEnabled: Boolean = true,
    val conciseModeEnabled: Boolean = false,
    val latencyMs: Long? = null,
    val appliedAtMs: Long = 0L
)

/**
 * Single real-time broadcast store for the active provider, model, endpoint, and Concise Mode.
 * Updated immediately when the user selects or saves a model so Chat, Models Hub,
 * Voice/Jarvis, and Actions stay strictly in sync without an app restart.
 * Works completely without Firebase.
 */
@Singleton
class ActiveAiConfigStore @Inject constructor() {
    private val _activeConfig = MutableStateFlow(ActiveAiConfig())
    val activeConfig: StateFlow<ActiveAiConfig> = _activeConfig.asStateFlow()

    fun applyConfig(
        provider: AiProviderType,
        modelId: String,
        displayName: String = modelId,
        baseUrl: String = provider.defaultBaseUrl,
        autoModeEnabled: Boolean = false,
        conciseModeEnabled: Boolean = _activeConfig.value.conciseModeEnabled,
        latencyMs: Long? = null
    ) {
        _activeConfig.value = ActiveAiConfig(
            provider = provider,
            modelId = modelId.ifBlank { "auto" },
            displayName = displayName.ifBlank { modelId.ifBlank { "Auto" } },
            baseUrl = baseUrl.ifBlank { provider.defaultBaseUrl },
            autoModeEnabled = autoModeEnabled,
            conciseModeEnabled = conciseModeEnabled,
            latencyMs = latencyMs,
            appliedAtMs = System.currentTimeMillis()
        )
    }

    fun setConciseMode(enabled: Boolean) {
        _activeConfig.value = _activeConfig.value.copy(conciseModeEnabled = enabled)
    }

    fun updateLatency(provider: AiProviderType, latencyMs: Long) {
        val current = _activeConfig.value
        if (current.provider == provider) {
            _activeConfig.value = current.copy(latencyMs = latencyMs)
        }
    }
}
