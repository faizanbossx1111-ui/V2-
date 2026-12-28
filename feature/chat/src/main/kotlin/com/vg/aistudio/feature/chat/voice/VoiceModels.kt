package com.vg.aistudio.feature.chat.voice

import androidx.compose.runtime.Immutable

enum class VoiceGender(val displayName: String) {
    MALE("Male"),
    FEMALE("Female"),
    GENERAL("General")
}

enum class VoiceLanguage(val displayName: String, val localeTag: String) {
    HINDI("Hindi", "hi-IN"),
    HINGLISH("Hinglish", "en-IN"),
    ENGLISH("English", "en-US"),
    AUTO("Auto", "")
}

enum class JarvisCallPhase(val label: String) {
    STANDBY("Idle"),
    LISTENING("Listening"),
    THINKING("Thinking"),
    SPEAKING("Speaking"),
    INTERRUPTED("Interrupted"),
    ERROR("Error")
}

enum class VoiceProfile(
    val displayName: String,
    val gender: VoiceGender,
    val tagline: String,
    val defaultPitch: Float,
    val defaultRate: Float,
    val preferredKeywords: List<String>
) {
    JARVIS_CORE(
        displayName = "Jarvis Core",
        gender = VoiceGender.MALE,
        tagline = "Male - Deep & Confident",
        defaultPitch = 0.80f,
        defaultRate = 0.98f,
        preferredKeywords = listOf("male", "en-gb", "in-m", "deep", "baritone")
    ),
    ATLAS_ASSISTANT(
        displayName = "Atlas Assistant",
        gender = VoiceGender.MALE,
        tagline = "Male - Fast & Technical",
        defaultPitch = 0.94f,
        defaultRate = 1.15f,
        preferredKeywords = listOf("male", "en-us", "technical", "clear")
    ),
    NOVA_LIVE(
        displayName = "Nova Live",
        gender = VoiceGender.FEMALE,
        tagline = "Female - Warm & Natural",
        defaultPitch = 1.06f,
        defaultRate = 1.00f,
        preferredKeywords = listOf("female", "warm", "hi-in", "en-in", "natural")
    ),
    ARIA_STUDIO(
        displayName = "Aria Studio",
        gender = VoiceGender.FEMALE,
        tagline = "Female - Crisp & Professional",
        defaultPitch = 1.14f,
        defaultRate = 1.05f,
        preferredKeywords = listOf("female", "en-us", "studio", "sfg", "tpd")
    ),
    ECHO_NEUTRAL(
        displayName = "Echo Neutral",
        gender = VoiceGender.GENERAL,
        tagline = "General - Balanced AI Tone",
        defaultPitch = 1.00f,
        defaultRate = 1.00f,
        preferredKeywords = listOf("neutral", "default", "en-in", "local")
    )
}

@Immutable
data class VoiceConfig(
    val selectedProfile: VoiceProfile = VoiceProfile.JARVIS_CORE,
    val pitch: Float = VoiceProfile.JARVIS_CORE.defaultPitch,
    val speechRate: Float = VoiceProfile.JARVIS_CORE.defaultRate,
    val language: VoiceLanguage = VoiceLanguage.AUTO,
    val autoSpeakReplies: Boolean = true,
    val handsFreeLiveMode: Boolean = false,
    val speakerphoneEnabled: Boolean = true
)

@Immutable
data class InstalledVoiceInfo(
    val name: String,
    val locale: String,
    val isNetworkRequired: Boolean
)

@Immutable
data class VoiceLiveState(
    val isTtsReady: Boolean = false,
    val isSpeaking: Boolean = false,
    val isListening: Boolean = false,
    val isCallModeActive: Boolean = false,
    val callPhase: JarvisCallPhase = JarvisCallPhase.STANDBY,
    val speakerphoneEnabled: Boolean = true,
    val rmsLevel: Float = 0f,
    val activeVoiceName: String = "System Default",
    val installedVoices: List<InstalledVoiceInfo> = emptyList(),
    val lastTranscript: String? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)
