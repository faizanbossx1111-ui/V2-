package com.vg.aistudio.core.network.plugins

import kotlinx.serialization.Serializable

@Serializable
enum class CorePluginId(
    val displayName: String,
    val tagline: String,
    val category: String,
    val isOptional: Boolean = false,
    val defaultEndpoint: String = ""
) {
    GITHUB(
        displayName = "GitHub",
        tagline = "Repos, clone/inspect, branches, issues/PRs & Actions workflow triggers",
        category = "Source & CI/CD",
        defaultEndpoint = "https://api.github.com/"
    ),
    GOOGLE_CLOUD_ANTIGRAVITY(
        displayName = "Google Cloud: Antigravity Apps",
        tagline = "Build, deploy & operational hooks for Antigravity apps",
        category = "Cloud & Deploy",
        defaultEndpoint = "https://run.googleapis.com/"
    ),
    FIREBASE(
        displayName = "Firebase",
        tagline = "Optional cloud workspace sync, prototype & backup ecosystem",
        category = "Optional Sync",
        isOptional = true,
        defaultEndpoint = "https://firebase.googleapis.com/"
    ),
    ANTIGRAVITY_SDK(
        displayName = "Google Antigravity SDK",
        tagline = "Agent/SDK configuration, diagnostics & workflow templates",
        category = "Agent SDK",
        defaultEndpoint = "https://antigravity.google/"
    ),
    GEMINI_API(
        displayName = "Gemini API",
        tagline = "Direct model & shell workflow binding synced with Models Hub",
        category = "AI Models",
        defaultEndpoint = "https://generativelanguage.googleapis.com/"
    ),
    CHROME_DEVTOOLS(
        displayName = "Chrome DevTools",
        tagline = "Debugging, inspection, automation bridge & telemetry handoff",
        category = "Debug & QA",
        defaultEndpoint = "http://127.0.0.1:9222/"
    )
}

@Serializable
enum class PluginConnectionState(val label: String) {
    AVAILABLE("Available"),
    INSTALLED("Installed"),
    CONNECTED("Connected"),
    NEEDS_CONFIG("Needs Config"),
    ERROR("Error")
}

data class PluginToolDescriptor(
    val id: String,
    val pluginId: CorePluginId,
    val name: String,
    val description: String,
    val requiresConfirmation: Boolean = false
)

data class PluginEntry(
    val id: CorePluginId,
    val state: PluginConnectionState,
    val isEnabled: Boolean,
    val endpointUrl: String = id.defaultEndpoint,
    val hasCredential: Boolean = false,
    val lastLatencyMs: Long? = null,
    val healthMessage: String? = null,
    val capabilities: List<String> = emptyList(),
    val tools: List<PluginToolDescriptor> = emptyList()
)

data class ToolExecutionRequest(
    val toolId: String,
    val idempotencyKey: String,
    val params: Map<String, String> = emptyMap(),
    val confirmed: Boolean = false,
    val timeoutMs: Long = 10_000L
)

sealed interface ToolExecutionResult {
    data class Success(val toolId: String, val output: String, val deduplicated: Boolean = false) : ToolExecutionResult
    data class ConfirmationRequired(val toolId: String, val reason: String) : ToolExecutionResult
    data class Failed(val toolId: String, val error: String) : ToolExecutionResult
}
