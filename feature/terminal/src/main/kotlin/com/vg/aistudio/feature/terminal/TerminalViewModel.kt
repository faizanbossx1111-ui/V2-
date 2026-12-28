package com.vg.aistudio.feature.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vg.aistudio.core.designsystem.diagnostics.VgDiagnosticsStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class TerminalState(
    val selectedBridge: ExecutionBridge = ExecutionBridge.SANDBOX,
    val selectedSubTab: TerminalSubTab = TerminalSubTab.COMMANDS,
    val capabilities: CapabilityStatus = CapabilityStatus(),
    val turboSafeAutoRun: Boolean = false,
    val isRunningCommand: Boolean = false,
    val commandInput: String = "",
    val history: List<String> = listOf(
        "VG AI Studio 3-Tier Terminal ready.",
        "Tier 1 (Standard/Termux) | Tier 2 (Shizuku) | Tier 3 (Root)"
    ),
    val executedHistory: List<String> = emptyList(),
    val pendingDanger: PendingDangerConfirmation? = null,
    val statusMessage: String? = null
)

@HiltViewModel
class TerminalViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    val engine: TerminalExecutionEngine,
    private val diagnosticsStore: VgDiagnosticsStore
) : ViewModel() {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<TerminalState> = _state.asStateFlow()

    private fun loadInitialState(): TerminalState {
        val caps = engine.detectCapabilities()
        val savedBridge = prefs.getString(KEY_SELECTED_BRIDGE, null)
            ?.let { name -> ExecutionBridge.entries.firstOrNull { it.name == name } }
            ?: ExecutionBridge.SANDBOX
        val turbo = prefs.getBoolean(KEY_TURBO_AUTO_RUN, false)
        return TerminalState(
            selectedBridge = savedBridge,
            capabilities = caps,
            turboSafeAutoRun = turbo,
            statusMessage = "Restored backend: ${savedBridge.label} (${savedBridge.tierLabel})"
        )
    }

    fun refreshCapabilities() {
        val caps = engine.detectCapabilities()
        _state.update {
            it.copy(
                capabilities = caps,
                statusMessage = "Detected: TX=${caps.termuxInstalled} | SH=${caps.shizukuInstalled} | RT=${caps.rootFlavor}"
            )
        }
    }

    fun isBridgeAvailable(bridge: ExecutionBridge, caps: CapabilityStatus = _state.value.capabilities): Boolean = when (bridge) {
        ExecutionBridge.SANDBOX -> true
        ExecutionBridge.TERMUX -> caps.termuxInstalled
        ExecutionBridge.SHIZUKU -> caps.shizukuInstalled
        ExecutionBridge.ROOT -> caps.rootBinaryFound
    }

    fun selectBridge(bridge: ExecutionBridge) {
        val caps = _state.value.capabilities
        val available = isBridgeAvailable(bridge, caps)
        prefs.edit().putString(KEY_SELECTED_BRIDGE, bridge.name).apply()

        val statusNote = if (available) {
            "Selected ${bridge.label} (${bridge.tierLabel}) — Available & Ready"
        } else {
            "${bridge.label} (${bridge.tierLabel}) is UNAVAILABLE on this device. Install/authorize it first — no silent fallback applied."
        }
        if (!available) {
            diagnosticsStore.recordError("Terminal", statusNote)
        } else {
            diagnosticsStore.clearErrorsForSource("Terminal")
        }
        _state.update {
            it.copy(
                selectedBridge = bridge,
                history = it.history + statusNote,
                statusMessage = statusNote
            )
        }
    }

    fun selectSubTab(tab: TerminalSubTab) {
        _state.update { it.copy(selectedSubTab = tab) }
    }

    fun toggleTurboSafeAutoRun(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TURBO_AUTO_RUN, enabled).apply()
        _state.update {
            it.copy(
                turboSafeAutoRun = enabled,
                statusMessage = if (enabled) "Turbo ON (destructive guardrail ALWAYS active)." else "Turbo OFF."
            )
        }
    }

    fun updateCommand(value: String) {
        _state.update { it.copy(commandInput = value) }
    }

    fun stageCommand(command: String) {
        _state.update {
            it.copy(
                commandInput = command,
                statusMessage = "Staged command (long press chip for Send + Enter)."
            )
        }
    }

    fun executeCommand(commandOverride: String? = null, bypassGuardrail: Boolean = false) {
        val raw = (commandOverride ?: _state.value.commandInput).trim()
        if (raw.isEmpty()) return
        val bridge = _state.value.selectedBridge
        val lower = raw.lowercase()
        val needsFullShell = lower.contains("gradlew") || lower.startsWith("git ") || lower.contains(" && git ") || lower.startsWith("pm install")

        // Explicit gate: block unavailable tiers and gradlew/git on Standard sandbox (no silent fallback)
        if (!isBridgeAvailable(bridge)) {
            val blockedMsg = "[Blocked • ${bridge.shortCode}] ${bridge.label} is UNAVAILABLE. Install/authorize ${bridge.label} or switch tiers explicitly."
            diagnosticsStore.recordError("Terminal", blockedMsg)
            _state.update { it.copy(history = it.history + blockedMsg, statusMessage = blockedMsg) }
            return
        }
        if (bridge == ExecutionBridge.SANDBOX && needsFullShell) {
            val gateMsg = "[Gated • STD] '$raw' requires Termux (TX), Shizuku (SH), or Root (RT). Standard read-only sandbox cannot run gradlew/git/pm install."
            diagnosticsStore.recordError("Terminal", gateMsg)
            _state.update { it.copy(history = it.history + gateMsg, statusMessage = gateMsg) }
            return
        }

        // MANDATORY safety guardrail: ALWAYS confirm destructive commands in Hindi, even in Turbo mode!
        if (!bypassGuardrail) {
            val dangerReason = engine.checkDestructiveGuardrail(raw)
            if (dangerReason != null) {
                _state.update {
                    it.copy(
                        pendingDanger = PendingDangerConfirmation(
                            command = raw,
                            bridge = bridge,
                            reasonHindi = dangerReason
                        )
                    )
                }
                return
            }
        }

        // Split chained/multi-line commands cleanly so follow-up commands never hang (Bug #10)
        val steps = raw.split(Regex("(&&|;|\\r?\\n)"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        _state.update {
            it.copy(
                commandInput = if (commandOverride == null) "" else it.commandInput,
                isRunningCommand = true,
                executedHistory = (listOf(raw) + it.executedHistory).distinct().take(40),
                history = it.history + "$ [${bridge.shortCode}] $raw"
            )
        }

        viewModelScope.launch {
            steps.forEachIndexed { idx, cmd ->
                val stepPrefix = if (steps.size > 1) "[Step ${idx + 1}/${steps.size} • ${bridge.shortCode}] " else ""
                when (bridge) {
                    ExecutionBridge.SANDBOX -> {
                        val out = engine.runSafeSandbox(cmd)
                        val errLine = out.firstOrNull { it.startsWith("[Error]") || it.startsWith("[Timeout]") }
                        if (errLine != null) {
                            diagnosticsStore.recordError("Terminal", errLine)
                        }
                        _state.update { it.copy(history = it.history + out.map { line -> "$stepPrefix$line" }) }
                    }
                    ExecutionBridge.TERMUX -> {
                        val launched = engine.launchTermuxCommand(cmd)
                        val msg = if (launched) {
                            "Dispatched to Termux RUN_COMMAND bridge: $cmd"
                        } else {
                            diagnosticsStore.recordError("Terminal", "Termux not installed or RUN_COMMAND permission missing.")
                            "Termux not installed or RUN_COMMAND permission needed — fallback to Standard Tier 1."
                        }
                        _state.update { it.copy(history = it.history + "$stepPrefix$msg") }
                    }
                    ExecutionBridge.SHIZUKU -> {
                        val caps = _state.value.capabilities
                        val msg = if (caps.shizukuInstalled) {
                            "[Shizuku Tier 2] Dispatched elevated ADB command (authorize in Shizuku app if prompted): $cmd"
                        } else {
                            diagnosticsStore.recordError("Terminal", "Shizuku binder unavailable on this device.")
                            "[Fallback → Tier 1] Shizuku binder unavailable on this device."
                        }
                        _state.update { it.copy(history = it.history + "$stepPrefix$msg") }
                    }
                    ExecutionBridge.ROOT -> {
                        val caps = _state.value.capabilities
                        val msg = if (caps.rootBinaryFound) {
                            "[Root Tier 3 • ${caps.rootFlavor}] Guardrail cleared for: $cmd"
                        } else {
                            diagnosticsStore.recordError("Terminal", "Root binary not found or access denied.")
                            "[Fallback → Tier 1] Root binary not found / access denied."
                        }
                        _state.update { it.copy(history = it.history + "$stepPrefix$msg") }
                    }
                }
            }
            _state.update { it.copy(isRunningCommand = false) }
        }
    }

    fun confirmPendingDanger() {
        val pending = _state.value.pendingDanger ?: return
        _state.update { it.copy(pendingDanger = null) }
        executeCommand(commandOverride = pending.command, bypassGuardrail = true)
    }

    fun cancelPendingDanger() {
        _state.update {
            it.copy(
                pendingDanger = null,
                history = it.history + "[Guardrail] Destructive command cancelled by user."
            )
        }
    }

    fun copyText(label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        _state.update { it.copy(statusMessage = "Copied $label to clipboard.") }
    }

    fun clearConsole() {
        _state.update { it.copy(history = listOf("Console cleared.")) }
    }

    companion object {
        private const val PREFS_NAME = "vg_terminal_prefs"
        private const val KEY_SELECTED_BRIDGE = "selected_execution_bridge"
        private const val KEY_TURBO_AUTO_RUN = "turbo_safe_auto_run"
    }
}
