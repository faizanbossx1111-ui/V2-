package com.vg.aistudio.feature.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vg.aistudio.core.database.dao.ChatDao
import com.vg.aistudio.core.database.dao.LocalModelDao
import com.vg.aistudio.core.database.entity.ChatMessageEntity
import com.vg.aistudio.core.database.entity.ChatSessionEntity
import com.vg.aistudio.core.network.model.ActiveAiConfigStore
import com.vg.aistudio.core.network.model.AiModelCatalog
import com.vg.aistudio.core.network.plugins.VgPluginRegistry
import com.vg.aistudio.feature.chat.voice.JarvisCallPhase
import com.vg.aistudio.feature.chat.voice.VgVoiceEngine
import com.vg.aistudio.feature.chat.voice.VoiceConfig
import com.vg.aistudio.feature.chat.voice.VoiceLiveState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    val isLocal: Boolean = false
)

data class ChatUiItem(
    val id: Long,
    val role: String,
    val content: String,
    val isVoice: Boolean = false,
    val attachments: List<ChatAttachment> = emptyList(),
    val handoffTargets: List<MediaHandoffTarget> = emptyList(),
    val isError: Boolean = false
)

data class ChatState(
    val activeProvider: String = "Gemini",
    val activeModelId: String = "auto",
    val activeModel: String = "Auto — Adapts to your needs",
    val availableModels: List<ChatModelOption> = defaultCloudModels,
    val systemPrompt: String = "You are VG AI Studio assistant. Be concise, accurate, and never echo raw user prompts.",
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
    val messages: List<ChatUiItem> = listOf(
        ChatUiItem(
            id = 1,
            role = "assistant",
            content = "VG AI Studio ready. Tap Mic or Call Mode for hands-free Jarvis voice with true barge-in, or attach any photo/APK/ZIP/document for AI-first inspection."
        )
    )
) {
    companion object {
        val defaultCloudModels: List<ChatModelOption> =
            AiModelCatalog.referenceProfiles.map {
                ChatModelOption(it.id, it.displayName, it.provider.displayName)
            } + listOf(
                ChatModelOption("claude-sonnet-4-20250514", "Claude Sonnet 4", "Anthropic Claude"),
                ChatModelOption("deepseek-reasoner", "DeepSeek R1", "DeepSeek"),
                ChatModelOption("gpt-4.1-mini", "GPT-4.1 Mini", "OpenAI"),
                ChatModelOption("openrouter/auto", "OpenRouter Auto", "OpenRouter"),
                ChatModelOption("custom", "Custom Endpoint", "Custom Endpoint")
            )
    }
}

sealed interface ChatIntent {
    data class UpdateInput(val text: String) : ChatIntent
    data object SendMessage : ChatIntent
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
    private val pluginRegistry: VgPluginRegistry
) : ViewModel() {

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state.asStateFlow()

    val voiceConfig: StateFlow<VoiceConfig> = voiceEngine.config
    val voiceLiveState: StateFlow<VoiceLiveState> = voiceEngine.liveState

    private var currentSessionId: Long? = null
    private var activeResponseJob: Job? = null
    private var lastRequestFingerprint: String? = null
    private var lastRequestTimestampMs: Long = 0L

    init {
        // Sync active provider/model live from Prompt 2's ActiveAiConfigStore
        viewModelScope.launch {
            activeConfigStore.activeConfig.collect { cfg ->
                if (cfg.appliedAtMs > 0L) {
                    _state.update {
                        it.copy(
                            activeProvider = cfg.provider.displayName,
                            activeModelId = cfg.modelId,
                            activeModel = cfg.displayName
                        )
                    }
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
            is ChatIntent.SelectModelOption -> _state.update {
                it.copy(
                    activeProvider = intent.option.provider,
                    activeModelId = intent.option.id,
                    activeModel = intent.option.label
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
                    it.copy(
                        lastHandoffNotice = "Audited handoff queued → ${intent.target.label} (from AI inspection)"
                    )
                }
            }
            ChatIntent.SendMessage -> sendMessage(_state.value.inputText, fromVoice = false)
        }
    }

    private fun toggleJarvisVoice() {
        val live = voiceEngine.liveState.value
        if (live.isListening) {
            voiceEngine.stopListening()
        } else {
            voiceEngine.startListening(
                onTranscript = { spoken -> sendMessage(spoken, fromVoice = true) },
                onBargeIn = { activeResponseJob?.cancel() }
            )
        }
    }

    private fun startCallMode() {
        voiceEngine.startCallMode(
            onTranscript = { spoken -> sendMessage(spoken, fromVoice = true) },
            onBargeIn = { activeResponseJob?.cancel() }
        )
    }

    private fun sendMessage(rawText: String, fromVoice: Boolean) {
        val currentAttachments = _state.value.attachments
        val text = rawText.trim()

        // Allow Photo+Keyword AND Photo-only submission cleanly (Bug #14)
        if (text.isEmpty() && currentAttachments.isEmpty()) return

        // Deterministic request deduplication (prevents accidental double-taps / runaway echo loops)
        val fingerprint = "${text}|${currentAttachments.joinToString(",") { it.uriString }}"
        val now = System.currentTimeMillis()
        if (fingerprint == lastRequestFingerprint && (now - lastRequestTimestampMs) < 900L) {
            return
        }
        lastRequestFingerprint = fingerprint
        lastRequestTimestampMs = now

        // Cancel any stale in-flight assistant stream/job
        activeResponseJob?.cancel()
        if (voiceEngine.liveState.value.isSpeaking) {
            voiceEngine.stopSpeakingOnly(interrupted = true)
        }

        val displayUserText = when {
            text.isNotEmpty() -> text
            currentAttachments.size == 1 -> "Analyze attached ${currentAttachments.first().kind.label}: ${currentAttachments.first().displayName}"
            else -> "Analyze ${currentAttachments.size} attached file(s)"
        }

        val userItem = ChatUiItem(
            id = System.nanoTime(),
            role = "user",
            content = displayUserText,
            isVoice = fromVoice,
            attachments = currentAttachments
        )

        val snapshotProvider = _state.value.activeProvider
        val snapshotModel = _state.value.activeModel
        val snapshotRawPass = _state.value.rawPassThroughEnabled

        _state.update {
            it.copy(
                inputText = if (fromVoice) it.inputText else "",
                attachments = if (fromVoice) it.attachments else emptyList(),
                isSending = true,
                messages = it.messages + userItem
            )
        }
        if (fromVoice || _state.value.isCallModeActive) {
            voiceEngine.setThinkingPhase()
        }

        activeResponseJob = viewModelScope.launch {
            // Brief yield so barge-in / rapid cancel can preempt cleanly
            delay(120)

            val mediaAnalysis = if (currentAttachments.isNotEmpty()) {
                MediaFirstRouter.analyzeBeforeRouting(
                    attachments = currentAttachments,
                    userKeyword = text,
                    rawPassThrough = snapshotRawPass
                )
            } else {
                null
            }

            // Produce structured, non-echo assistant response honoring role separation
            val replyText = buildAssistantResponse(
                provider = snapshotProvider,
                model = snapshotModel,
                userPrompt = text,
                mediaAnalysis = mediaAnalysis
            )

            val replyItem = ChatUiItem(
                id = System.nanoTime() + 1,
                role = "assistant",
                content = replyText,
                handoffTargets = mediaAnalysis?.recommendedHandoffs.orEmpty()
            )

            _state.update {
                it.copy(
                    isSending = false,
                    messages = it.messages + replyItem
                )
            }

            if (fromVoice || _state.value.isCallModeActive || voiceEngine.config.value.autoSpeakReplies) {
                voiceEngine.speak(replyText)
            }

            // Persist both user & assistant turns with strict role separation
            val sessionId = currentSessionId ?: chatDao.insertSession(
                ChatSessionEntity(
                    title = displayUserText.take(40),
                    providerId = snapshotProvider,
                    modelId = snapshotModel
                )
            ).also { currentSessionId = it }

            chatDao.insertMessage(
                ChatMessageEntity(
                    sessionId = sessionId,
                    role = "user",
                    content = displayUserText,
                    isVoiceTranscript = fromVoice
                )
            )
            chatDao.insertMessage(
                ChatMessageEntity(
                    sessionId = sessionId,
                    role = "assistant",
                    content = replyText,
                    isVoiceTranscript = false
                )
            )
        }
    }

    private fun buildAssistantResponse(
        provider: String,
        model: String,
        userPrompt: String,
        mediaAnalysis: MediaAnalysisResult?
    ): String {
        if (mediaAnalysis != null) {
            val handoffs = if (mediaAnalysis.recommendedHandoffs.isNotEmpty()) {
                "\nRecommended handoffs: ${mediaAnalysis.recommendedHandoffs.joinToString(" • ") { it.label }}"
            } else ""
            return "[$provider • $model]\n${mediaAnalysis.summary}$handoffs"
        }

        val lower = userPrompt.lowercase()
        return when {
            lower == "hi" || lower == "hello" || lower == "namaste" ->
                "Hello! $model is ready. Ask a coding question, start Jarvis Call Mode, or attach a file/screenshot for AI inspection."
            "status" in lower || "ping" in lower -> {
                val toolsCount = pluginRegistry.discoverEnabledTools().size
                "Active route: $provider / $model. Voice engine: ${_state.value.activeVoiceName}. Enabled plugin tools: $toolsCount. Zero-login local vault active."
            }
            else ->
                "[$provider • $model] Ready to process your request under role-separated system context. Connect a verified API key in Settings → AI API Keys for live cloud streaming, or activate a local model in Local Flasher."
        }
    }
}
