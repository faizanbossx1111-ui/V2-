package com.vg.aistudio.core.designsystem.diagnostics

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

@Immutable
data class RuntimeDiagnosticEntry(
    val id: Long,
    val source: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)

@Immutable
data class VgDiagnosticsSnapshot(
    val activeErrors: List<RuntimeDiagnosticEntry> = emptyList()
) {
    val errorCount: Int get() = activeErrors.size
    val isHealthy: Boolean get() = activeErrors.isEmpty()
}

/**
 * Single source of truth for active runtime errors displayed in Settings & diagnostics badges.
 * Replaces hardcoded/unbacked error counters (e.g. spurious "30+" markers).
 * Defaults to a clean healthy state (0 errors).
 */
@Singleton
class VgDiagnosticsStore @Inject constructor() {

    private var nextId = 1L
    private val _state = MutableStateFlow(VgDiagnosticsSnapshot())
    val state: StateFlow<VgDiagnosticsSnapshot> = _state.asStateFlow()

    fun recordError(source: String, message: String) {
        val cleanSource = source.trim().ifEmpty { "App" }
        val cleanMsg = message.trim()
        if (cleanMsg.isEmpty()) return
        _state.update { current ->
            val duplicateExists = current.activeErrors.any {
                it.source.equals(cleanSource, ignoreCase = true) && it.message == cleanMsg
            }
            if (duplicateExists) {
                current
            } else {
                val entry = RuntimeDiagnosticEntry(
                    id = nextId++,
                    source = cleanSource,
                    message = cleanMsg
                )
                current.copy(activeErrors = (listOf(entry) + current.activeErrors).take(50))
            }
        }
    }

    fun clearErrorsForSource(source: String) {
        _state.update { current ->
            current.copy(
                activeErrors = current.activeErrors.filterNot { it.source.equals(source, ignoreCase = true) }
            )
        }
    }

    fun dismissError(id: Long) {
        _state.update { current ->
            current.copy(activeErrors = current.activeErrors.filterNot { it.id == id })
        }
    }

    fun clearAllErrors() {
        _state.value = VgDiagnosticsSnapshot()
    }
}
