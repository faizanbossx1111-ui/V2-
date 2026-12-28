package com.vg.aistudio.feature.chat.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.core.content.ContextCompat
import com.vg.aistudio.core.security.SecureVault
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Unified Dual-Mode Voice & Jarvis Call Engine:
 * - Android TextToSpeech with 5 tuned profiles (Jarvis, Atlas, Nova, Aria, Echo)
 * - API-safe AudioFocus handling (API 24–36+) for screen-recording & background safety
 * - Continuous SpeechRecognizer turn-taking with true barge-in interrupt
 */
@Singleton
class VgVoiceEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val secureVault: SecureVault
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var transcriptCallback: ((String) -> Unit)? = null
    private var bargeInCallback: (() -> Unit)? = null
    private var activeUtteranceId: String? = null

    private val _config = MutableStateFlow(loadSavedConfig())
    val config: StateFlow<VoiceConfig> = _config.asStateFlow()

    private val _liveState = MutableStateFlow(VoiceLiveState(speakerphoneEnabled = _config.value.speakerphoneEnabled))
    val liveState: StateFlow<VoiceLiveState> = _liveState.asStateFlow()

    init {
        initTts()
    }

    private fun loadSavedConfig(): VoiceConfig {
        val profile = secureVault.getSecret(KEY_PROFILE)
            ?.let { name -> VoiceProfile.entries.firstOrNull { it.name == name } }
            ?: VoiceProfile.JARVIS_CORE
        val lang = secureVault.getSecret(KEY_LANGUAGE)
            ?.let { name -> VoiceLanguage.entries.firstOrNull { it.name == name } }
            ?: VoiceLanguage.AUTO
        val pitch = secureVault.getSecret(KEY_PITCH)?.toFloatOrNull() ?: profile.defaultPitch
        val rate = secureVault.getSecret(KEY_RATE)?.toFloatOrNull() ?: profile.defaultRate
        val autoSpeak = secureVault.getSecret(KEY_AUTO_SPEAK)?.toBooleanStrictOrNull() ?: true
        val handsFree = secureVault.getSecret(KEY_HANDS_FREE)?.toBooleanStrictOrNull() ?: false
        val speaker = secureVault.getSecret(KEY_SPEAKERPHONE)?.toBooleanStrictOrNull() ?: true

        return VoiceConfig(
            selectedProfile = profile,
            pitch = pitch.coerceIn(0.5f, 2.0f),
            speechRate = rate.coerceIn(0.5f, 2.0f),
            language = lang,
            autoSpeakReplies = autoSpeak,
            handsFreeLiveMode = handsFree,
            speakerphoneEnabled = speaker
        )
    }

    private fun saveConfig(cfg: VoiceConfig) {
        secureVault.putSecret(KEY_PROFILE, cfg.selectedProfile.name)
        secureVault.putSecret(KEY_LANGUAGE, cfg.language.name)
        secureVault.putSecret(KEY_PITCH, cfg.pitch.toString())
        secureVault.putSecret(KEY_RATE, cfg.speechRate.toString())
        secureVault.putSecret(KEY_AUTO_SPEAK, cfg.autoSpeakReplies.toString())
        secureVault.putSecret(KEY_HANDS_FREE, cfg.handsFreeLiveMode.toString())
        secureVault.putSecret(KEY_SPEAKERPHONE, cfg.speakerphoneEnabled.toString())
    }

    private fun initTts() {
        runCatching {
            tts = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val installed = runCatching {
                        tts?.voices
                            ?.sortedBy { it.name }
                            ?.map { v ->
                                InstalledVoiceInfo(
                                    name = v.name,
                                    locale = v.locale?.toLanguageTag() ?: "default",
                                    isNetworkRequired = v.isNetworkConnectionRequired
                                )
                            }.orEmpty()
                    }.getOrDefault(emptyList())

                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            if (utteranceId != activeUtteranceId) return
                            _liveState.update {
                                it.copy(
                                    isSpeaking = true,
                                    callPhase = JarvisCallPhase.SPEAKING,
                                    rmsLevel = 0.72f,
                                    errorMessage = null
                                )
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            if (utteranceId != activeUtteranceId) return
                            abandonAudioFocus()
                            _liveState.update {
                                it.copy(
                                    isSpeaking = false,
                                    rmsLevel = 0f,
                                    callPhase = if (it.isCallModeActive) JarvisCallPhase.LISTENING else JarvisCallPhase.STANDBY
                                )
                            }
                            if ((_config.value.handsFreeLiveMode || _liveState.value.isCallModeActive) && transcriptCallback != null) {
                                mainHandler.post { startListening(transcriptCallback!!, bargeInCallback) }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            abandonAudioFocus()
                            _liveState.update {
                                it.copy(
                                    isSpeaking = false,
                                    rmsLevel = 0f,
                                    callPhase = JarvisCallPhase.STANDBY,
                                    errorMessage = "TTS playback failed — check installed voice packs."
                                )
                            }
                        }
                    })

                    _liveState.update {
                        it.copy(
                            isTtsReady = true,
                            installedVoices = installed,
                            statusMessage = "TTS Ready (${installed.size} installed voices)",
                            errorMessage = null
                        )
                    }
                    applyProfileToTts(_config.value)
                } else {
                    _liveState.update {
                        it.copy(
                            isTtsReady = false,
                            statusMessage = "TTS engine unavailable on this device",
                            errorMessage = "No TTS engine responded. Install or enable Google Speech Services."
                        )
                    }
                }
            }
        }.onFailure { ex ->
            _liveState.update {
                it.copy(
                    isTtsReady = false,
                    errorMessage = ex.message ?: "Unable to initialize TTS engine."
                )
            }
        }
    }

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun selectProfile(profile: VoiceProfile) {
        val updated = _config.value.copy(
            selectedProfile = profile,
            pitch = profile.defaultPitch,
            speechRate = profile.defaultRate
        )
        _config.value = updated
        saveConfig(updated)
        applyProfileToTts(updated)
    }

    fun setPitch(pitch: Float) {
        val updated = _config.value.copy(pitch = pitch.coerceIn(0.5f, 2.0f))
        _config.value = updated
        saveConfig(updated)
        tts?.setPitch(updated.pitch)
    }

    fun setSpeechRate(rate: Float) {
        val updated = _config.value.copy(speechRate = rate.coerceIn(0.5f, 2.0f))
        _config.value = updated
        saveConfig(updated)
        tts?.setSpeechRate(updated.speechRate)
    }

    fun setLanguage(language: VoiceLanguage) {
        val updated = _config.value.copy(language = language)
        _config.value = updated
        saveConfig(updated)
        applyProfileToTts(updated)
    }

    fun setAutoSpeakReplies(enabled: Boolean) {
        val updated = _config.value.copy(autoSpeakReplies = enabled)
        _config.value = updated
        saveConfig(updated)
    }

    fun setHandsFreeLiveMode(enabled: Boolean) {
        val updated = _config.value.copy(handsFreeLiveMode = enabled)
        _config.value = updated
        saveConfig(updated)
        if (!enabled && !_liveState.value.isCallModeActive) stopListening()
    }

    fun toggleSpeakerphone() {
        val next = !_config.value.speakerphoneEnabled
        val updated = _config.value.copy(speakerphoneEnabled = next)
        _config.value = updated
        saveConfig(updated)
        applySpeakerRouting(next)
        _liveState.update { it.copy(speakerphoneEnabled = next) }
    }

    fun setThinkingPhase() {
        _liveState.update { it.copy(callPhase = JarvisCallPhase.THINKING, isListening = false) }
    }

    fun startCallMode(onTranscript: (String) -> Unit, onBargeIn: () -> Unit) {
        transcriptCallback = onTranscript
        bargeInCallback = onBargeIn
        _liveState.update {
            it.copy(
                isCallModeActive = true,
                callPhase = JarvisCallPhase.LISTENING,
                errorMessage = null
            )
        }
        applySpeakerRouting(_config.value.speakerphoneEnabled)
        startListening(onTranscript, onBargeIn)
    }

    fun endCallMode() {
        stopAll()
        _liveState.update {
            it.copy(
                isCallModeActive = false,
                callPhase = JarvisCallPhase.STANDBY,
                statusMessage = "Jarvis Call ended"
            )
        }
    }

    private fun applySpeakerRouting(speakerEnabled: Boolean) {
        runCatching {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val targetType = if (speakerEnabled) {
                    android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                } else {
                    android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                }
                val device = am.availableCommunicationDevices.firstOrNull { it.type == targetType }
                if (device != null) {
                    am.setCommunicationDevice(device)
                }
            } else {
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = speakerEnabled
            }
        }
    }

    private fun requestAudioFocusSafe(): Boolean {
        return runCatching {
            val am = audioManager ?: return true
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setOnAudioFocusChangeListener { change ->
                        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                            stopSpeakingOnly(interrupted = true)
                        }
                    }
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                )
            }
            result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(true)
    }

    private fun abandonAudioFocus() {
        runCatching {
            val am = audioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        }
    }

    private fun applyProfileToTts(cfg: VoiceConfig) {
        val engine = tts ?: return
        runCatching {
            engine.setPitch(cfg.pitch)
            engine.setSpeechRate(cfg.speechRate)

            val targetLocale = when (cfg.language) {
                VoiceLanguage.AUTO -> Locale.getDefault()
                else -> Locale.forLanguageTag(cfg.language.localeTag)
            }
            val langResult = engine.setLanguage(targetLocale)
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.ENGLISH)
            }

            val matchingVoice = findBestVoice(engine.voices, cfg.selectedProfile, targetLocale)
            if (matchingVoice != null) {
                engine.voice = matchingVoice
                _liveState.update { it.copy(activeVoiceName = matchingVoice.name) }
            } else {
                _liveState.update {
                    it.copy(
                        activeVoiceName = "Fallback (${targetLocale.toLanguageTag()})",
                        statusMessage = "Exact voice pack not installed — tuned fallback active"
                    )
                }
            }
        }
    }

    private fun findBestVoice(
        voices: Set<Voice>?,
        profile: VoiceProfile,
        locale: Locale
    ): Voice? {
        if (voices.isNullOrEmpty()) return null
        val localeTag = locale.language.lowercase()
        val offline = voices.filter { !it.isNetworkConnectionRequired }
        val pool = offline.ifEmpty { voices.toList() }
        return pool.maxByOrNull { voice ->
            val lowerName = voice.name.lowercase()
            val localeBonus = if (voice.locale?.language?.lowercase() == localeTag) 20 else 0
            val keywordScore = profile.preferredKeywords.count { it in lowerName } * 10
            localeBonus + keywordScore
        }
    }

    fun speak(text: String, force: Boolean = false) {
        if (text.isBlank()) return
        if (!force && !_config.value.autoSpeakReplies && !_liveState.value.isCallModeActive) return
        val engine = tts
        if (engine == null || !_liveState.value.isTtsReady) {
            _liveState.update {
                it.copy(errorMessage = "TTS engine is not ready yet. Check device speech settings.")
            }
            return
        }

        requestAudioFocusSafe()
        applyProfileToTts(_config.value)
        val utteranceId = UUID.randomUUID().toString()
        activeUtteranceId = utteranceId
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    fun testVoice() {
        val profile = _config.value.selectedProfile
        val sample = when (_config.value.language) {
            VoiceLanguage.HINDI -> "नमस्ते, मैं ${profile.displayName} हूँ। आपका VG AI Studio वॉइस सिस्टम तैयार है।"
            VoiceLanguage.HINGLISH -> "Hello! Main ${profile.displayName} hoon. VG AI Studio voice system bilkul ready hai."
            VoiceLanguage.ENGLISH -> "Hello, I am ${profile.displayName}. VG AI Studio voice engine is online and calibrated."
            VoiceLanguage.AUTO -> "Hello! Main ${profile.displayName} hoon. VG AI Studio voice engine is online and calibrated."
        }
        speak(sample, force = true)
    }

    fun stopAll() {
        activeUtteranceId = null
        runCatching { tts?.stop() }
        abandonAudioFocus()
        stopListening()
        _liveState.update {
            it.copy(
                isSpeaking = false,
                isListening = false,
                callPhase = if (it.isCallModeActive) JarvisCallPhase.INTERRUPTED else JarvisCallPhase.STANDBY,
                rmsLevel = 0f
            )
        }
    }

    fun stopSpeakingOnly(interrupted: Boolean = false) {
        activeUtteranceId = null
        runCatching { tts?.stop() }
        abandonAudioFocus()
        _liveState.update {
            it.copy(
                isSpeaking = false,
                rmsLevel = 0f,
                callPhase = if (interrupted) JarvisCallPhase.INTERRUPTED else JarvisCallPhase.STANDBY
            )
        }
    }

    fun startListening(
        onTranscript: (String) -> Unit,
        onBargeIn: (() -> Unit)? = null
    ) {
        transcriptCallback = onTranscript
        if (onBargeIn != null) bargeInCallback = onBargeIn

        if (!hasRecordAudioPermission()) {
            _liveState.update {
                it.copy(
                    isListening = false,
                    callPhase = JarvisCallPhase.STANDBY,
                    errorMessage = "Microphone permission required. Tap Mic or grant access in All Permissions."
                )
            }
            return
        }

        // True barge-in: immediately stop AI speech & notify caller to cancel stale stream
        if (_liveState.value.isSpeaking) {
            stopSpeakingOnly(interrupted = true)
            bargeInCallback?.invoke()
        }

        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                _liveState.update {
                    it.copy(
                        isListening = false,
                        callPhase = JarvisCallPhase.STANDBY,
                        errorMessage = "Speech recognition service unavailable on this device."
                    )
                }
                return@post
            }

            if (speechRecognizer == null) {
                speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            _liveState.update {
                                it.copy(
                                    isListening = true,
                                    callPhase = JarvisCallPhase.LISTENING,
                                    statusMessage = "Listening…",
                                    errorMessage = null
                                )
                            }
                        }

                        override fun onBeginningOfSpeech() {
                            if (_liveState.value.isSpeaking) {
                                stopSpeakingOnly(interrupted = true)
                                bargeInCallback?.invoke()
                            }
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0.08f, 1f)
                            _liveState.update { it.copy(rmsLevel = normalized) }
                        }

                        override fun onBufferReceived(buffer: ByteArray?) = Unit
                        override fun onEndOfSpeech() {
                            _liveState.update { it.copy(isListening = false, rmsLevel = 0f) }
                        }

                        override fun onError(error: Int) {
                            val readable = describeSpeechError(error)
                            // Destroy poisoned recognizer instance on mic/screen-recorder lock contention (Bug #6)
                            if (error == SpeechRecognizer.ERROR_AUDIO ||
                                error == SpeechRecognizer.ERROR_CLIENT ||
                                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                            ) {
                                resetSpeechRecognizer()
                            }
                            _liveState.update {
                                it.copy(
                                    isListening = false,
                                    rmsLevel = 0f,
                                    callPhase = if (it.isCallModeActive) JarvisCallPhase.INTERRUPTED else JarvisCallPhase.STANDBY,
                                    statusMessage = readable,
                                    errorMessage = if (error == SpeechRecognizer.ERROR_NO_MATCH) null else readable
                                )
                            }
                        }

                        override fun onResults(results: Bundle?) {
                            val spoken = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()
                            _liveState.update {
                                it.copy(
                                    isListening = false,
                                    rmsLevel = 0f,
                                    lastTranscript = spoken,
                                    callPhase = if (!spoken.isNullOrBlank()) JarvisCallPhase.THINKING else JarvisCallPhase.STANDBY
                                )
                            }
                            if (!spoken.isNullOrBlank()) {
                                transcriptCallback?.invoke(spoken)
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) = Unit
                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    })
                }
            }

            val langTag = when (_config.value.language) {
                VoiceLanguage.AUTO -> Locale.getDefault().toLanguageTag()
                else -> _config.value.language.localeTag
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            runCatching { speechRecognizer?.startListening(intent) }
                .onFailure { ex ->
                    _liveState.update {
                        it.copy(
                            isListening = false,
                            callPhase = JarvisCallPhase.STANDBY,
                            errorMessage = ex.message ?: "Mic start failed — check audio focus or screen recorder."
                        )
                    }
                }
        }
    }

    fun stopListening() {
        mainHandler.post {
            runCatching { speechRecognizer?.stopListening() }
            _liveState.update { it.copy(isListening = false, rmsLevel = 0f) }
        }
    }

    private fun resetSpeechRecognizer() {
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    private fun describeSpeechError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error — another app or recorder may hold the mic."
        SpeechRecognizer.ERROR_CLIENT -> "Speech client busy — tap Mic again."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error during speech recognition."
        SpeechRecognizer.ERROR_NO_MATCH -> "No speech detected — tap Mic to speak again."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy — retrying shortly."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Listening timed out."
        else -> "Mic paused (code $code)"
    }

    companion object {
        private const val KEY_PROFILE = "voice_profile_id"
        private const val KEY_LANGUAGE = "voice_language_id"
        private const val KEY_PITCH = "voice_pitch"
        private const val KEY_RATE = "voice_speech_rate"
        private const val KEY_AUTO_SPEAK = "voice_auto_speak"
        private const val KEY_HANDS_FREE = "voice_hands_free_live"
        private const val KEY_SPEAKERPHONE = "voice_speakerphone_enabled"
    }
}
