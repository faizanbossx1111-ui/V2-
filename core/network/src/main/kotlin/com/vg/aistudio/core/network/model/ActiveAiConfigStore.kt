package com.vg.aistudio.core.network.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

data class ActiveAiConfig(
    val provider: AiProviderType = AiProviderType.GEMINI,
    val modelId: String = "auto",
    val displayName: String = "Auto",
    val baseUrl: String = AiProviderType.GEMINI.defaultBaseUrl,
    val autoModeEnabled: Boolean = true,
    val latencyMs: Long? = null,
    val appliedAtMs: Long = 0L
)

/**
 * Single real-time broadcast store for the active provider, model, and endpoint.
 * Updated immediately when the user taps "Save & Apply Configuration" so Chat,
 * Voice/Jarvis, and Actions reflect changes without an app restart.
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
        latencyMs: Long? = null
    ) {
        _activeConfig.value = ActiveAiConfig(
            provider = provider,
            modelId = modelId.ifBlank { "auto" },
            displayName = displayName.ifBlank { modelId.ifBlank { "Auto" } },
            baseUrl = baseUrl.ifBlank { provider.defaultBaseUrl },
            autoModeEnabled = autoModeEnabled,
            latencyMs = latencyMs,
            appliedAtMs = System.currentTimeMillis()
        )
    }

    fun updateLatency(provider: AiProviderType, latencyMs: Long) {
        val current = _activeConfig.value
        if (current.provider == provider) {
            _activeConfig.value = current.copy(latencyMs = latencyMs)
        }
    }
}
