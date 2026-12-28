package com.vg.aistudio.core.designsystem.diagnostics

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

enum class DiagnosticCategory(val label: String) {
    LIVE_RUNTIME("Runtime"),
    BUILD_SNAPSHOT("Build Log")
}

@Immutable
data class RuntimeDiagnosticEntry(
    val id: Long,
    val source: String,
    val message: String,
    val category: DiagnosticCategory = DiagnosticCategory.LIVE_RUNTIME,
    val isResolved: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

@Immutable
data class VgDiagnosticsSnapshot(
    val activeErrors: List<RuntimeDiagnosticEntry> = emptyList()
) {
    val liveRuntimeErrors: List<RuntimeDiagnosticEntry>
        get() = activeErrors.filter { it.category == DiagnosticCategory.LIVE_RUNTIME && !it.isResolved }
    val buildSnapshotErrors: List<RuntimeDiagnosticEntry>
        get() = activeErrors.filter { it.category == DiagnosticCategory.BUILD_SNAPSHOT && !it.isResolved }
    val errorCount: Int get() = liveRuntimeErrors.size
    val buildSnapshotCount: Int get() = buildSnapshotErrors.size
    val isHealthy: Boolean get() = liveRuntimeErrors.isEmpty()
}

/**
 * Single source of truth separating live runtime errors from static build/compile log snapshots.
 * Defaults to a clean healthy state (0 live runtime errors).
 */
@Singleton
class VgDiagnosticsStore @Inject constructor() {

    private var nextId = 1L
    private val _state = MutableStateFlow(VgDiagnosticsSnapshot())
    val state: StateFlow<VgDiagnosticsSnapshot> = _state.asStateFlow()

    fun recordError(
        source: String,
        message: String,
        category: DiagnosticCategory = DiagnosticCategory.LIVE_RUNTIME
    ) {
        val cleanSource = source.trim().ifEmpty { "App" }
        val cleanMsg = message.trim()
        if (cleanMsg.isEmpty()) return
        _state.update { current ->
            val duplicateExists = current.activeErrors.any {
                !it.isResolved &&
                    it.category == category &&
                    it.source.equals(cleanSource, ignoreCase = true) &&
                    it.message == cleanMsg
            }
            if (duplicateExists) {
                current
            } else {
                val entry = RuntimeDiagnosticEntry(
                    id = nextId++,
                    source = cleanSource,
                    message = cleanMsg,
                    category = category
                )
                current.copy(activeErrors = (listOf(entry) + current.activeErrors).take(50))
            }
        }
    }

    fun recordBuildSnapshot(source: String, message: String) {
        recordError(source = source, message = message, category = DiagnosticCategory.BUILD_SNAPSHOT)
    }

    fun clearErrorsForSource(source: String) {
        _state.update { current ->
            current.copy(
                activeErrors = current.activeErrors.filterNot {
                    it.source.equals(source, ignoreCase = true) && it.category == DiagnosticCategory.LIVE_RUNTIME
                }
            )
        }
    }

    fun dismissError(id: Long) {
        _state.update { current ->
            current.copy(activeErrors = current.activeErrors.filterNot { it.id == id })
        }
    }

    fun clearResolved() {
        _state.update { current ->
            current.copy(activeErrors = current.activeErrors.filterNot { it.isResolved })
        }
    }

    fun clearBuildSnapshots() {
        _state.update { current ->
            current.copy(activeErrors = current.activeErrors.filterNot { it.category == DiagnosticCategory.BUILD_SNAPSHOT })
        }
    }

    fun clearAllErrors() {
        _state.value = VgDiagnosticsSnapshot()
    }
}
