package com.vg.aistudio.core.network.plugins

import com.vg.aistudio.core.network.model.ActiveAiConfig
import com.vg.aistudio.core.network.model.AiProviderType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Unified Registry & AI Tool Router for all 6 Core Plugins.
 * Shared across AI Chat, Jarvis Call Mode, Actions, Terminal, and Settings.
 * Zero artificial caps, zero login walls, Firebase strictly optional.
 */
@Singleton
class VgPluginRegistry @Inject constructor() {

    private val _plugins = MutableStateFlow(buildDefaultPlugins())
    val plugins: StateFlow<List<PluginEntry>> = _plugins.asStateFlow()

    // Idempotency cache preventing duplicate AI tool execution loops
    private val idempotencyCache = ConcurrentHashMap<String, ToolExecutionResult.Success>()

    fun syncActiveAiConfig(config: ActiveAiConfig) {
        if (config.provider != AiProviderType.GEMINI && config.appliedAtMs == 0L) return
        _plugins.update { list ->
            list.map { entry ->
                if (entry.id == CorePluginId.GEMINI_API && config.appliedAtMs > 0L) {
                    val hasCred = config.hasApiKey || entry.hasCredential
                    val nextState = resolvePluginState(
                        id = entry.id,
                        isEnabled = entry.isEnabled,
                        hasCredential = hasCred
                    )
                    entry.copy(
                        endpointUrl = config.baseUrl,
                        hasCredential = hasCred,
                        lastLatencyMs = config.latencyMs ?: entry.lastLatencyMs,
                        state = nextState,
                        healthMessage = when (nextState) {
                            PluginConnectionState.DISABLED -> "Disabled • Config synced (${config.modelId})"
                            PluginConnectionState.CONNECTED -> "Synced with Models Hub (${config.modelId})"
                            else -> "Needs API key in Models Hub"
                        }
                    )
                } else entry
            }
        }
    }

    fun setInstalledAndEnabled(id: CorePluginId, enabled: Boolean) {
        _plugins.update { list ->
            list.map { entry ->
                if (entry.id == id) {
                    val nextState = resolvePluginState(
                        id = id,
                        isEnabled = enabled,
                        hasCredential = entry.hasCredential
                    )
                    val nextMessage = when (nextState) {
                        PluginConnectionState.DISABLED -> if (entry.hasCredential) "Disabled (credentials saved)" else "Disabled"
                        PluginConnectionState.CONNECTED -> "Enabled & ready"
                        PluginConnectionState.NEEDS_CONFIG -> "Enabled • Needs credential/token"
                        else -> entry.healthMessage
                    }
                    entry.copy(
                        isEnabled = enabled,
                        state = nextState,
                        healthMessage = nextMessage
                    )
                } else entry
            }
        }
    }

    fun markConfigured(id: CorePluginId, endpointUrl: String, hasCredential: Boolean) {
        val cleanUrl = endpointUrl.trim().ifBlank { id.defaultEndpoint }
        _plugins.update { list ->
            list.map { entry ->
                if (entry.id == id) {
                    val nextState = resolvePluginState(
                        id = id,
                        isEnabled = entry.isEnabled,
                        hasCredential = hasCredential
                    )
                    val nextMessage = when {
                        nextState == PluginConnectionState.DISABLED && hasCredential -> "Disabled (credentials saved encrypted)"
                        nextState == PluginConnectionState.DISABLED -> "Disabled"
                        hasCredential -> "Credentials saved encrypted in Keystore"
                        id.isLocalBridgePlugin() -> "Local bridge ready"
                        else -> "Needs credential/token"
                    }
                    entry.copy(
                        endpointUrl = cleanUrl,
                        hasCredential = hasCredential,
                        state = nextState,
                        healthMessage = nextMessage
                    )
                } else entry
            }
        }
    }

    fun updateHealth(
        id: CorePluginId,
        state: PluginConnectionState,
        message: String,
        latencyMs: Long? = null
    ) {
        _plugins.update { list ->
            list.map { entry ->
                if (entry.id == id) {
                    val effectiveState = resolvePluginState(
                        id = id,
                        isEnabled = entry.isEnabled,
                        hasCredential = entry.hasCredential || state == PluginConnectionState.CONNECTED,
                        explicitError = state == PluginConnectionState.ERROR
                    )
                    val effectiveMessage = when {
                        effectiveState == PluginConnectionState.DISABLED && state == PluginConnectionState.CONNECTED ->
                            "Disabled (endpoint reachable)"
                        effectiveState == PluginConnectionState.DISABLED ->
                            "Disabled"
                        else -> message
                    }
                    entry.copy(
                        state = effectiveState,
                        healthMessage = effectiveMessage,
                        lastLatencyMs = latencyMs ?: entry.lastLatencyMs
                    )
                } else entry
            }
        }
    }

    fun disconnect(id: CorePluginId) {
        _plugins.update { list ->
            list.map { entry ->
                if (entry.id == id) {
                    entry.copy(
                        isEnabled = false,
                        hasCredential = false,
                        lastLatencyMs = null,
                        state = resolvePluginState(
                            id = id,
                            isEnabled = false,
                            hasCredential = false,
                            disconnected = true
                        ),
                        healthMessage = "Disconnected cleanly"
                    )
                } else entry
            }
        }
    }

    fun discoverEnabledTools(): List<PluginToolDescriptor> =
        _plugins.value
            .filter { it.isEnabled && it.state != PluginConnectionState.ERROR }
            .flatMap { it.tools }

    /**
     * Executes an authorized plugin tool with:
     * - Confirmation gate for external/destructive operations
     * - Idempotency deduplication
     * - Timeout guard so UI never freezes
     */
    suspend fun executeTool(
        request: ToolExecutionRequest,
        handler: suspend (PluginEntry, PluginToolDescriptor) -> String
    ): ToolExecutionResult {
        idempotencyCache[request.idempotencyKey]?.let { cached ->
            return cached.copy(deduplicated = true)
        }

        val owner = _plugins.value.firstOrNull { entry -> entry.tools.any { it.id == request.toolId } }
            ?: return ToolExecutionResult.Failed(request.toolId, "Tool not registered in any Core Plugin.")
        val tool = owner.tools.first { it.id == request.toolId }

        if (!owner.isEnabled || owner.state == PluginConnectionState.AVAILABLE) {
            return ToolExecutionResult.Failed(request.toolId, "${owner.id.displayName} plugin is disabled. Enable it in Plugins Hub.")
        }
        if (owner.state == PluginConnectionState.NEEDS_CONFIG) {
            return ToolExecutionResult.Failed(request.toolId, "${owner.id.displayName} needs configuration before running tools.")
        }
        if (tool.requiresConfirmation && !request.confirmed) {
            return ToolExecutionResult.ConfirmationRequired(
                toolId = request.toolId,
                reason = "${owner.id.displayName}: \"${tool.name}\" performs an external or destructive action. Explicit confirmation required."
            )
        }

        return try {
            val result = withTimeoutOrNull(request.timeoutMs.coerceIn(1_000L, 60_000L)) {
                handler(owner, tool)
            }
            if (result == null) {
                ToolExecutionResult.Failed(request.toolId, "Tool call timed out after ${request.timeoutMs}ms.")
            } else {
                val success = ToolExecutionResult.Success(toolId = request.toolId, output = result)
                idempotencyCache[request.idempotencyKey] = success
                success
            }
        } catch (ex: Throwable) {
            ToolExecutionResult.Failed(request.toolId, ex.message ?: "Tool execution failed.")
        }
    }

    private fun buildDefaultPlugins(): List<PluginEntry> = listOf(
        PluginEntry(
            id = CorePluginId.GITHUB,
            state = PluginConnectionState.DISABLED,
            isEnabled = false,
            capabilities = listOf("Repos & Branches", "Clone / Inspect", "Issues & PRs", "Actions Triggers"),
            tools = listOf(
                PluginToolDescriptor("github.inspect_repo", CorePluginId.GITHUB, "Inspect Repository", "Read branches, commits, and files", requiresConfirmation = false),
                PluginToolDescriptor("github.trigger_actions", CorePluginId.GITHUB, "Trigger Workflow", "Dispatch GitHub Actions build/CI run", requiresConfirmation = true),
                PluginToolDescriptor("github.push_changes", CorePluginId.GITHUB, "Push Changes", "Push commits/PRs to remote GitHub repo", requiresConfirmation = true)
            )
        ),
        PluginEntry(
            id = CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY,
            state = PluginConnectionState.DISABLED,
            isEnabled = false,
            capabilities = listOf("App Build Hooks", "Deploy Triggers", "Ops Diagnostics"),
            tools = listOf(
                PluginToolDescriptor("gcp.inspect_service", CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY, "Inspect Service", "Check Cloud Run/Antigravity status", requiresConfirmation = false),
                PluginToolDescriptor("gcp.deploy_app", CorePluginId.GOOGLE_CLOUD_ANTIGRAVITY, "Deploy App", "Trigger remote build & deploy", requiresConfirmation = true)
            )
        ),
        PluginEntry(
            id = CorePluginId.FIREBASE,
            state = PluginConnectionState.AVAILABLE,
            isEnabled = false,
            capabilities = listOf("Optional Cloud Sync", "Workspace Backup", "Ecosystem Validator"),
            tools = listOf(
                PluginToolDescriptor("firebase.validate_config", CorePluginId.FIREBASE, "Validate google-services.json", "Check optional Firebase config locally", requiresConfirmation = false),
                PluginToolDescriptor("firebase.sync_workspace", CorePluginId.FIREBASE, "Sync Workspace", "Backup non-secret workspace metadata", requiresConfirmation = true)
            )
        ),
        PluginEntry(
            id = CorePluginId.ANTIGRAVITY_SDK,
            state = PluginConnectionState.CONNECTED,
            isEnabled = true,
            capabilities = listOf("Agent Config", "Diagnostics", "Workflow Templates"),
            tools = listOf(
                PluginToolDescriptor("ag_sdk.diagnostics", CorePluginId.ANTIGRAVITY_SDK, "Run SDK Diagnostics", "Verify local agent templates & health", requiresConfirmation = false)
            )
        ),
        PluginEntry(
            id = CorePluginId.GEMINI_API,
            state = PluginConnectionState.NEEDS_CONFIG,
            isEnabled = true,
            capabilities = listOf("Dynamic Discovery", "Live Streaming", "Models Hub Sync"),
            tools = listOf(
                PluginToolDescriptor("gemini.list_models", CorePluginId.GEMINI_API, "List Available Models", "Query active Gemini API model catalog", requiresConfirmation = false),
                PluginToolDescriptor("gemini.run_prompt", CorePluginId.GEMINI_API, "Run Prompt", "Execute prompt via active model route", requiresConfirmation = false)
            )
        ),
        PluginEntry(
            id = CorePluginId.CHROME_DEVTOOLS,
            state = PluginConnectionState.CONNECTED,
            isEnabled = true,
            capabilities = listOf("DOM/UI Audit", "Console & Logs", "Automation Bridge"),
            tools = listOf(
                PluginToolDescriptor("devtools.handoff_logs", CorePluginId.CHROME_DEVTOOLS, "Handoff Telemetry", "Export sanitized console/perf summary", requiresConfirmation = false)
            )
        ),
        PluginEntry(
            id = CorePluginId.CHROME_BROWSER,
            state = PluginConnectionState.CONNECTED,
            isEnabled = true,
            capabilities = listOf("Custom Tabs OAuth", "Live URL Preview", "Web Handoff"),
            tools = listOf(
                PluginToolDescriptor("browser.open_url", CorePluginId.CHROME_BROWSER, "Open in Chrome / Browser", "Launch URL in Chrome Custom Tab with system fallback", requiresConfirmation = false),
                PluginToolDescriptor("browser.search_web", CorePluginId.CHROME_BROWSER, "Web Search Handoff", "Open sanitized search query in browser", requiresConfirmation = false)
            )
        )
    )
}
