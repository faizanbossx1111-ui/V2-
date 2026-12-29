package com.vg.aistudio.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vg.aistudio.core.database.dao.ChatDao
import com.vg.aistudio.core.database.dao.LocalModelDao
import com.vg.aistudio.core.database.entity.ChatMessageEntity
import com.vg.aistudio.core.database.entity.ChatSessionEntity
import com.vg.aistudio.core.designsystem.diagnostics.VgDiagnosticsStore
import com.vg.aistudio.core.network.chat.ChatTurn
import com.vg.aistudio.core.network.chat.LiveChatResult
import com.vg.aistudio.core.network.chat.MultiProviderChatClient
import com.vg.aistudio.core.network.model.ActiveAiConfigStore
import com.vg.aistudio.core.network.model.AiModelCatalog
import com.vg.aistudio.core.network.model.AiProviderType
import com.vg.aistudio.core.network.plugins.VgPluginRegistry
import com.vg.aistudio.core.security.SecureVault
import com.vg.aistudio.feature.chat.voice.JarvisCallPhase
import com.vg.aistudio.feature.chat.voice.VgVoiceEngine
import com.vg.aistudio.feature.chat.voice.VoiceConfig
import com.vg.aistudio.feature.chat.voice.VoiceLiveState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ChatModelOption(
    val id: String,
    val label: String,
    val provider: String,
    val providerType: AiProviderType = AiProviderType.GEMINI,
    val isLocal: Boolean = false
)

data class ChatUiItem(
    val id: Long,
    val role: String,
    val content: String,
    val isVoice: Boolean = false,
    val attachments: List<ChatAttachment> = emptyList(),
    val handoffTargets: List<MediaHandoffTarget> = emptyList(),
    val isError: Boolean = false,
    val retryPrompt: String? = null,
    val failedModelId: String? = null,
    val metaLabel: String? = null
)

data class ChatState(
    val activeProviderType: AiProviderType = AiProviderType.GEMINI,
    val activeProvider: String = AiProviderType.GEMINI.displayName,
    val activeModelId: String = "auto",
    val activeModel: String = "Auto — Adapts to your needs",
    val availableModels: List<ChatModelOption> = defaultCloudModels,
    val conciseModeEnabled: Boolean = false,
    val systemPrompt: String = "You are VG AI Studio assistant. Be accurate, technical, and respect conversation context.",
    val inputText: String = "",
    val isSending: Boolean = false,
    val isJarvisListening: Boolean = false,
    val isSpeaking: Boolean = false,
    val isCallModeActive: Boolean = false,
    val callPhase: JarvisCallPhase = JarvisCallPhase.STANDBY,
    val speakerphoneEnabled: Boolean = true,
    val voiceLevel: Float = 0f,
    val voiceError: String? = null,
    val activeVoiceName: String = "Jarvis Core",
    val attachments: List<ChatAttachment> = emptyList(),
    val rawPassThroughEnabled: Boolean = false,
    val lastHandoffNotice: String? = null,
    val messages: List<ChatUiItem> = emptyList()
) {
    companion object {
        val defaultCloudModels: List<ChatModelOption> =
            AiModelCatalog.referenceProfiles.map {
                ChatModelOption(it.id, it.displayName, it.provider.displayName, it.provider)
            } + listOf(
                ChatModelOption("claude-sonnet-4-20250514", "Claude Sonnet 4", "Anthropic Claude", AiProviderType.ANTHROPIC),
                ChatModelOption("deepseek-reasoner", "DeepSeek R1", "DeepSeek", AiProviderType.DEEPSEEK),
                ChatModelOption("deepseek-chat", "DeepSeek V3", "DeepSeek", AiProviderType.DEEPSEEK),
                ChatModelOption("gpt-4.1-mini", "GPT-4.1 Mini", "OpenAI", AiProviderType.OPENAI),
                ChatModelOption("openrouter/auto", "OpenRouter Auto", "OpenRouter", AiProviderType.OPENROUTER),
                ChatModelOption("custom", "Custom Endpoint", "Custom Endpoint", AiProviderType.CUSTOM)
            )
    }
}

sealed interface ChatIntent {
    data class UpdateInput(val text: String) : ChatIntent
    data object SendMessage : ChatIntent
    data class RetryMessage(val prompt: String) : ChatIntent
    data class SwitchModelAndRetry(val prompt: String, val failedModelId: String?) : ChatIntent
    data object ToggleConciseMode : ChatIntent
    data object ToggleJarvisVoice : ChatIntent
    data object StartCallMode : ChatIntent
    data object EndCallMode : ChatIntent
    data object ToggleSpeakerphone : ChatIntent
    data class SpeakMessage(val text: String) : ChatIntent
    data object StopSpeaking : ChatIntent
    data object DismissVoiceError : ChatIntent
    data class SelectModelOption(val option: ChatModelOption) : ChatIntent
    data class AttachMedia(val attachment: ChatAttachment) : ChatIntent
    data class RemoveAttachment(val uriString: String) : ChatIntent
    data class TriggerHandoff(val target: MediaHandoffTarget, val summary: String) : ChatIntent
}

@HiltViewModel
class ChatViewModel @Inject constructor(
    private val chatDao: ChatDao,
    private val localModelDao: LocalModelDao,
    private val voiceEngine: VgVoiceEngine,
    private val activeConfigStore: ActiveAiConfigStore,
    private val pluginRegistry: VgPluginRegistry,
    private val chatClient: MultiProviderChatClient,
    private val secureVault: SecureVault,
    private val diagnosticsStore: VgDiagnosticsStore
) : ViewModel() {

    private val _state = MutableStateFlow(
        ChatState(
            conciseModeEnabled = secureVault.getSecret(SecureVault.KEY_CONCISE_MODE)?.toBooleanStrictOrNull() ?: false
        )
    )
    val state: StateFlow<ChatState> = _state.asStateFlow()

    val voiceConfig: StateFlow<VoiceConfig> = voiceEngine.config
    val voiceLiveState: StateFlow<VoiceLiveState> = voiceEngine.liveState

    private var currentSessionId: Long? = null
    private var activeResponseJob: Job? = null
    private var lastRequestFingerprint: String? = null
    private var lastRequestTimestampMs: Long = 0L

    init {
        activeConfigStore.setConciseMode(_state.value.conciseModeEnabled)
        val initialProvider = activeConfigStore.activeConfig.value.provider
        val hasInitialKey = apiKeyFor(initialProvider).isNotBlank() || initialProvider == AiProviderType.CUSTOM
        val welcomeMsg = if (hasInitialKey) {
            "Connected vault ready for ${initialProvider.displayName}. Auto Mode will dynamically discover the healthiest available model."
        } else {
            "No API key saved yet for ${initialProvider.displayName}. Open Settings → AI API Keys to add your encrypted key."
        }
        _state.update {
            it.copy(
                messages = listOf(
                    ChatUiItem(id = 1L, role = "assistant", content = welcomeMsg)
                )
            )
        }

        // Single StateFlow source of truth synced with Models Hub & Settings
        viewModelScope.launch {
            activeConfigStore.activeConfig.collect { cfg ->
                _state.update {
                    it.copy(
                        activeProviderType = cfg.provider,
                        activeProvider = cfg.provider.displayName,
                        activeModelId = cfg.modelId,
                        activeModel = cfg.displayName,
                        conciseModeEnabled = cfg.conciseModeEnabled
                    )
                }
            }
        }
        viewModelScope.launch {
            localModelDao.observeModels().collect { localModels ->
                val localOptions = localModels.map { model ->
                    ChatModelOption(
                        id = "local::${model.id}",
                        label = if (model.isActive) "Local: ${model.name} (Active)" else "Local: ${model.name}",
                        provider = "Local",
                        providerType = AiProviderType.LOCAL,
                        isLocal = true
                    )
                }
                _state.update { it.copy(availableModels = ChatState.defaultCloudModels + localOptions) }
            }
        }
        viewModelScope.launch {
            voiceEngine.config.collect { cfg ->
                _state.update { it.copy(activeVoiceName = cfg.selectedProfile.displayName) }
            }
        }
        viewModelScope.launch {
            voiceEngine.liveState.collect { live ->
                _state.update {
                    it.copy(
                        isJarvisListening = live.isListening,
                        isSpeaking = live.isSpeaking,
                        isCallModeActive = live.isCallModeActive,
                        callPhase = live.callPhase,
                        speakerphoneEnabled = live.speakerphoneEnabled,
                        voiceLevel = live.rmsLevel,
                        voiceError = live.errorMessage
                    )
                }
            }
        }
    }

    fun onIntent(intent: ChatIntent) {
        when (intent) {
            is ChatIntent.UpdateInput -> _state.update { it.copy(inputText = intent.text) }
            ChatIntent.ToggleConciseMode -> {
                val next = !_state.value.conciseModeEnabled
                secureVault.putSecret(SecureVault.KEY_CONCISE_MODE, next.toString())
                activeConfigStore.setConciseMode(next)
                _state.update { it.copy(conciseModeEnabled = next) }
            }
            ChatIntent.ToggleJarvisVoice -> toggleJarvisVoice()
            ChatIntent.StartCallMode -> startCallMode()
            ChatIntent.EndCallMode -> {
                activeResponseJob?.cancel()
                voiceEngine.endCallMode()
            }
            ChatIntent.ToggleSpeakerphone -> voiceEngine.toggleSpeakerphone()
            is ChatIntent.SpeakMessage -> voiceEngine.speak(intent.text, force = true)
            ChatIntent.StopSpeaking -> {
                activeResponseJob?.cancel()
                voiceEngine.stopSpeakingOnly(interrupted = true)
            }
            ChatIntent.DismissVoiceError -> _state.update { it.copy(voiceError = null) }
            is ChatIntent.SelectModelOption -> {
                val providerType = intent.option.providerType
                val baseUrl = if (providerType == AiProviderType.CUSTOM) {
                    secureVault.getSecret(SecureVault.KEY_CUSTOM_BASE_URL).orEmpty().ifBlank { providerType.defaultBaseUrl }
                } else {
                    providerType.defaultBaseUrl
                }
                // Persist & broadcast immediately so Models Hub, Settings & Chat stay strictly synced (Bug #3)
                when (providerType) {
                    AiProviderType.OPENROUTER -> secureVault.putSecret(SecureVault.KEY_OPENROUTER_MODEL_ID, intent.option.id)
                    AiProviderType.CUSTOM -> secureVault.putSecret(SecureVault.KEY_CUSTOM_MODEL_NAME, intent.option.id)
                    AiProviderType.LOCAL -> Unit
                    else -> secureVault.putSecret("${SecureVault.KEY_MODEL_PREFIX}${providerType.name}", intent.option.id)
                }
                activeConfigStore.applyConfig(
                    provider = providerType,
                    modelId = intent.option.id,
                    displayName = intent.option.label,
                    baseUrl = baseUrl,
                    autoModeEnabled = intent.option.id == "auto",
                    conciseModeEnabled = _state.value.conciseModeEnabled
                )
            }
            is ChatIntent.AttachMedia -> _state.update {
                val exists = it.attachments.any { a -> a.uriString == intent.attachment.uriString }
                if (exists) it else it.copy(attachments = it.attachments + intent.attachment)
            }
            is ChatIntent.RemoveAttachment -> _state.update {
                it.copy(attachments = it.attachments.filterNot { a -> a.uriString == intent.uriString })
            }
            is ChatIntent.TriggerHandoff -> {
                _state.update {
                    it.copy(lastHandoffNotice = "Audited handoff queued → ${intent.target.label} (from AI inspection)")
                }
            }
            is ChatIntent.RetryMessage -> sendMessage(intent.prompt, fromVoice = false, isRetry = true)
            is ChatIntent.SwitchModelAndRetry -> {
                val excluded = listOfNotNull(intent.failedModelId).toSet()
                sendMessage(intent.prompt, fromVoice = false, isRetry = true, excludeModels = excluded)
            }
            ChatIntent.SendMessage -> sendMessage(_state.value.inputText, fromVoice = false, isRetry = false)
        }
    }

    private fun toggleJarvisVoice() {
        val live = voiceEngine.liveState.value
        if (live.isListening) {
            voiceEngine.stopListening()
        } else {
            voiceEngine.startListening(
                onTranscript = { spoken -> sendMessage(spoken, fromVoice = true, isRetry = false) },
                onBargeIn = { activeResponseJob?.cancel() }
            )
        }
    }

    private fun startCallMode() {
        voiceEngine.startCallMode(
            onTranscript = { spoken -> sendMessage(spoken, fromVoice = true, isRetry = false) },
            onBargeIn = { activeResponseJob?.cancel() }
        )
    }

    private fun apiKeyFor(provider: AiProviderType): String = when (provider) {
        AiProviderType.GEMINI -> secureVault.getSecret(SecureVault.KEY_GEMINI_API)
        AiProviderType.ANTHROPIC -> secureVault.getSecret(SecureVault.KEY_ANTHROPIC_API)
        AiProviderType.DEEPSEEK -> secureVault.getSecret(SecureVault.KEY_DEEPSEEK_API)
        AiProviderType.OPENAI -> secureVault.getSecret(SecureVault.KEY_OPENAI_API)
        AiProviderType.GROQ -> secureVault.getSecret(SecureVault.KEY_GROQ_API)
        AiProviderType.OPENROUTER -> secureVault.getSecret(SecureVault.KEY_OPENROUTER_API)
        AiProviderType.MISTRAL -> secureVault.getSecret(SecureVault.KEY_MISTRAL_API)
        AiProviderType.XAI -> secureVault.getSecret(SecureVault.KEY_XAI_API)
        AiProviderType.CUSTOM -> secureVault.getSecret(SecureVault.KEY_CUSTOM_API)
        AiProviderType.LOCAL -> null
    }.orEmpty()

    private fun sendMessage(
        rawText: String,
        fromVoice: Boolean,
        isRetry: Boolean,
        excludeModels: Set<String> = emptySet()
    ) {
        val currentAttachments = if (isRetry) emptyList() else _state.value.attachments
        val text = rawText.trim()
        if (text.isEmpty() && currentAttachments.isEmpty()) return

        // Deterministic deduplication (skip when user explicitly taps Retry / Switch Model)
        val fingerprint = "$text|${currentAttachments.joinToString(",") { it.uriString }}"
        val now = System.currentTimeMillis()
        if (!isRetry && fingerprint == lastRequestFingerprint && (now - lastRequestTimestampMs) < 900L) {
            return
        }
        lastRequestFingerprint = fingerprint
        lastRequestTimestampMs = now

        // Cancel any stale in-flight turn immediately
        activeResponseJob?.cancel()
        if (voiceEngine.liveState.value.isSpeaking) {
            voiceEngine.stopSpeakingOnly(interrupted = true)
        }

        val displayUserText = when {
            text.isNotEmpty() -> text
            currentAttachments.size == 1 -> "Analyze attached ${currentAttachments.first().kind.label}: ${currentAttachments.first().displayName}"
            else -> "Analyze ${currentAttachments.size} attached file(s)"
        }

        val mediaAnalysis = if (currentAttachments.isNotEmpty()) {
            MediaFirstRouter.analyzeBeforeRouting(
                attachments = currentAttachments,
                userKeyword = text,
                rawPassThrough = _state.value.rawPassThroughEnabled
            )
        } else null

        val promptForApi = if (mediaAnalysis != null) {
            "${mediaAnalysis.summary}\n\nUser request: ${text.ifBlank { "Inspect and summarize this attachment." }}"
        } else {
            displayUserText
        }

        val userItem = ChatUiItem(
            id = System.nanoTime(),
            role = "user",
            content = displayUserText,
            isVoice = fromVoice,
            attachments = currentAttachments
        )

        val snapshotCfg = activeConfigStore.activeConfig.value
        val provider = snapshotCfg.provider
        val requestedModelId = if (excludeModels.isNotEmpty()) "auto" else snapshotCfg.modelId
        val conciseOn = _state.value.conciseModeEnabled
        val effectiveSystemPrompt = buildString {
            append(_state.value.systemPrompt)
            append(" Enabled plugin tools: ")
            append(pluginRegistry.discoverEnabledTools().size)
            append(".")
            if (conciseOn) {
                append(" CONCISE MODE: Skip greetings, model-name repetition, and filler. Return direct answers, diffs, or code first.")
            }
        }

        // Preserve proper role ordering (exclude error bubbles and initial welcome banner)
        val historyTurns = _state.value.messages
            .filter { !it.isError && it.id != 1L && (it.role == "user" || it.role == "assistant") }
            .takeLast(12)
            .map { ChatTurn(it.role, it.content) } + ChatTurn("user", promptForApi)

        _state.update {
            it.copy(
                inputText = if (fromVoice || isRetry) it.inputText else "",
                attachments = if (fromVoice || isRetry) it.attachments else emptyList(),
                isSending = true,
                messages = if (isRetry) it.messages else it.messages + userItem
            )
        }
        if (fromVoice || _state.value.isCallModeActive) {
            voiceEngine.setThinkingPhase()
        }

        activeResponseJob = viewModelScope.launch {
            val apiKey = apiKeyFor(provider)
            val customBaseUrl = if (provider == AiProviderType.CUSTOM) {
                secureVault.getSecret(SecureVault.KEY_CUSTOM_BASE_URL)
            } else null

            val result = chatClient.sendChat(
                provider = provider,
                apiKey = apiKey,
                requestedModelId = requestedModelId,
                systemPrompt = effectiveSystemPrompt,
                turns = historyTurns,
                customBaseUrl = customBaseUrl,
                excludeModels = excludeModels
            )

            when (result) {
                is LiveChatResult.Success -> {
                    diagnosticsStore.clearErrorsForSource("Chat:${provider.name}")
                    activeConfigStore.updateLatency(provider, result.latencyMs)
                    if (result.fallbackFromModelId != null || excludeModels.isNotEmpty()) {
                        activeConfigStore.applyConfig(
                            provider = result.provider,
                            modelId = result.resolvedModelId,
                            displayName = result.resolvedModelId,
                            baseUrl = customBaseUrl ?: result.provider.defaultBaseUrl,
                            autoModeEnabled = true,
                            conciseModeEnabled = conciseOn,
                            latencyMs = result.latencyMs
                        )
                    }
                    val fallbackNote = result.fallbackFromModelId?.let { " (auto-switched from $it)" }.orEmpty()
                    val replyItem = ChatUiItem(
                        id = System.nanoTime() + 1,
                        role = "assistant",
                        content = result.text,
                        handoffTargets = mediaAnalysis?.recommendedHandoffs.orEmpty(),
                        metaLabel = "${result.provider.displayName} • ${result.resolvedModelId} • ${result.latencyMs}ms$fallbackNote"
                    )
                    _state.update { it.copy(isSending = false, messages = it.messages + replyItem) }
                    if (fromVoice || _state.value.isCallModeActive || voiceEngine.config.value.autoSpeakReplies) {
                        voiceEngine.speak(result.text)
                    }
                    persistTurn(displayUserText, result.text, fromVoice, provider.displayName, result.resolvedModelId)
                }
                is LiveChatResult.Failure -> {
                    // NO MOCK/FALLBACK REPLIES! Surface exact HTTP status, reason & Switch Model + Retry actions.
                    val codeLabel = result.httpCode?.let { "HTTP $it" } ?: "Network/Config Error"
                    val telemetry = buildString {
                        append("[${result.provider.displayName} • ${result.resolvedModelId} • $codeLabel • ${result.latencyMs}ms] ")
                        append(result.message)
                        result.truncatedBody?.let { append(" | Body: $it") }
                    }
                    diagnosticsStore.recordError("Chat:${provider.name}", telemetry)

                    val errorText = buildString {
                        append(result.message)
                        result.truncatedBody?.let { append("\nDetails: $it") }
                    }
                    val errorItem = ChatUiItem(
                        id = System.nanoTime() + 1,
                        role = "assistant",
                        content = errorText,
                        isError = true,
                        retryPrompt = displayUserText,
                        failedModelId = result.resolvedModelId,
                        metaLabel = "${result.provider.displayName} • ${result.resolvedModelId} • $codeLabel"
                    )
                    _state.update { it.copy(isSending = false, messages = it.messages + errorItem) }
                }
            }
        }
    }

    private suspend fun persistTurn(
        userText: String,
        assistantText: String,
        fromVoice: Boolean,
        providerName: String,
        modelId: String
    ) {
        runCatching {
            val sessionId = currentSessionId ?: chatDao.insertSession(
                ChatSessionEntity(
                    title = userText.take(40),
                    providerId = providerName,
                    modelId = modelId
                )
            ).also { currentSessionId = it }

            chatDao.insertMessage(
                ChatMessageEntity(sessionId = sessionId, role = "user", content = userText, isVoiceTranscript = fromVoice)
            )
            chatDao.insertMessage(
                ChatMessageEntity(sessionId = sessionId, role = "assistant", content = assistantText, isVoiceTranscript = false)
            )
        }
    }

    override fun onCleared() {
        activeResponseJob?.cancel()
        voiceEngine.releaseResources()
        super.onCleared()
    }
}
