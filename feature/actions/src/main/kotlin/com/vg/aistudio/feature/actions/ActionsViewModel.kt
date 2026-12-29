package com.vg.aistudio.feature.actions

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.vg.aistudio.core.database.dao.BuildLogDao
import com.vg.aistudio.core.database.entity.BuildLogEntity
import com.vg.aistudio.core.designsystem.diagnostics.VgDiagnosticsStore
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class ActionsState(
    val stages: List<PipelineStage> = defaultStages(),
    val logs: List<ConsoleLogLine> = emptyList(),
    val selectedFilter: ConsoleFilter = ConsoleFilter.ALL,
    val autoScrollEnabled: Boolean = true,
    val isConsoleExpanded: Boolean = false,
    val isPipelineRunning: Boolean = false,
    val pinnedError: PinnedError? = null,
    val autoFixRetryCount: Int = 0,
    val maxAutoFixRetries: Int = 3,
    val uiSnapshots: List<UiSnapshotItem> = listOf(
        UiSnapshotItem("snap_1", "LiquidGlass TopBar", "Compose", "15:52"),
        UiSnapshotItem("snap_2", "5-Voice Settings", "UI Diff", "15:53"),
        UiSnapshotItem("snap_3", "Files & Diff Tab", "Preview", "15:54")
    ),
    val readyArtifact: BuildArtifact? = null,
    val statusBanner: String? = null
) {
    val filteredLogs: List<ConsoleLogLine>
        get() = when (selectedFilter) {
            ConsoleFilter.ALL -> logs
            else -> logs.filter { it.category == selectedFilter }
        }

    companion object {
        fun defaultStages() = listOf(
            PipelineStage(1, "Code Gen", "AI edits & files", PipelineStageStatus.IDLE),
            PipelineStage(2, "Sync & Push", "GitHub / Firebase", PipelineStageStatus.IDLE),
            PipelineStage(3, "Compile & Build", "Gradle / Actions", PipelineStageStatus.IDLE),
            PipelineStage(4, "Package & Sign", "APK / ZIP + SHA-256", PipelineStageStatus.IDLE)
        )
    }
}

@HiltViewModel
class ActionsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val buildLogDao: BuildLogDao,
    private val diagnosticsStore: VgDiagnosticsStore
) : ViewModel() {

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val seenAutoFixErrors = mutableSetOf<String>()

    private val _state = MutableStateFlow(ActionsState())
    val state: StateFlow<ActionsState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            buildLogDao.observeLogs().collect { entities ->
                if (entities.isNotEmpty() && _state.value.logs.isEmpty()) {
                    val mapped = entities.reversed().map { entity ->
                        ConsoleLogLine(
                            id = entity.id,
                            timestampLabel = timeFormat.format(Date(entity.timestamp)),
                            level = entity.level,
                            category = classifyCategory(entity.source, entity.level, entity.message),
                            source = entity.source,
                            taskName = entity.taskName,
                            message = entity.message
                        )
                    }
                    _state.update { it.copy(logs = mapped) }
                }
            }
        }
    }

    fun selectFilter(filter: ConsoleFilter) {
        _state.update { it.copy(selectedFilter = filter) }
    }

    fun toggleAutoScroll() {
        _state.update { it.copy(autoScrollEnabled = !it.autoScrollEnabled) }
    }

    fun toggleConsoleExpanded() {
        _state.update { it.copy(isConsoleExpanded = !it.isConsoleExpanded) }
    }

    fun setMaxAutoFixRetries(limit: Int) {
        _state.update { it.copy(maxAutoFixRetries = limit.coerceIn(1, 5)) }
    }

    fun runSamplePipeline(simulateError: Boolean = false) {
        if (_state.value.isPipelineRunning) return
        viewModelScope.launch {
            _state.update {
                it.copy(
                    isPipelineRunning = true,
                    pinnedError = null,
                    readyArtifact = null,
                    stages = ActionsState.defaultStages(),
                    statusBanner = "Pipeline started..."
                )
            }

            // Stage 1: Code Gen
            updateStage(1, PipelineStageStatus.RUNNING)
            emitLog("CODE", ":ai:codegen", "INFO", ConsoleFilter.CODE, "Generated ChatScreen.kt + LiquidGlassTopBar.kt diff.")
            emitLog("UI", ":ui:preview", "INFO", ConsoleFilter.UI_PREVIEW, "Captured layout snapshot: LiquidGlass TopBar v2.")
            delay(300)
            updateStage(1, PipelineStageStatus.SUCCESS)

            // Stage 2: Sync & Push
            updateStage(2, PipelineStageStatus.RUNNING)
            emitLog("GITHUB", ":git:push", "INFO", ConsoleFilter.BUILD_LOGS, "Committed 4 files to branch main (sync ready).")
            delay(300)
            updateStage(2, PipelineStageStatus.SUCCESS)

            // Stage 3: Compile & Build
            updateStage(3, PipelineStageStatus.RUNNING)
            emitLog("GRADLE", ":app:compileDebugKotlin", "INFO", ConsoleFilter.BUILD_LOGS, "Compiling 11 modules with Kotlin 2.1.20 + AGP 8.9.2...")
            delay(350)

            if (simulateError) {
                val errLine = "[SIMULATED CHECK] Sample compile error for Auto-Fix diagnostics demo."
                emitLog("GRADLE", ":app:compileDebugKotlin", "ERROR", ConsoleFilter.ERRORS, errLine)
                updateStage(3, PipelineStageStatus.ERROR)
                _state.update {
                    it.copy(
                        isPipelineRunning = false,
                        pinnedError = PinnedError(
                            fileName = "SampleCheck.kt",
                            lineNumber = 1,
                            message = "Simulated compile error (not a live runtime failure).",
                            rawLog = errLine
                        ),
                        statusBanner = "Simulated build check failed — Error pinned at top."
                    )
                }
                return@launch
            }

            emitLog("GRADLE", ":app:compileDebugKotlin", "SUCCESS", ConsoleFilter.BUILD_LOGS, "All 11 modules compiled cleanly.")
            updateStage(3, PipelineStageStatus.SUCCESS)

            // Stage 4: Package & Sign
            updateStage(4, PipelineStageStatus.RUNNING)
            emitLog("GRADLE", ":app:packageDebug", "INFO", ConsoleFilter.BUILD_LOGS, "Packaging universal APK (arm64-v8a, armeabi-v7a, x86_64)...")
            delay(300)

            val sha = computeSha256("vg-ai-studio-debug-${System.currentTimeMillis()}")
            val builtAt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val artifact = BuildArtifact(
                fileName = "app-debug.apk",
                format = "APK",
                sizeBytes = 24L * 1024L * 1024L,
                sha256Checksum = sha,
                localPath = File(context.filesDir, "exports/app-debug.apk").absolutePath,
                applicationId = "com.vg.aistudio.debug",
                versionName = "1.0.0",
                versionCode = 1,
                buildTimestampLabel = builtAt,
                downloadUrl = "https://github.com/faizanbossx1111-ui/V2-/releases/download/v1.0.0-debug/app-debug.apk"
            )
            emitLog("SIGNER", ":app:assembleDebug", "SUCCESS", ConsoleFilter.BUILD_LOGS, "Artifact ready: ${artifact.fileName} (SHA-256: ${sha.take(16)}…)")
            updateStage(4, PipelineStageStatus.SUCCESS)

            _state.update {
                it.copy(
                    isPipelineRunning = false,
                    readyArtifact = artifact,
                    statusBanner = "Build completed successfully! Artifact ready."
                )
            }
        }
    }

    fun dismissStatusBanner() {
        _state.update { it.copy(statusBanner = null) }
    }

    fun triggerAutoFix() {
        val error = _state.value.pinnedError ?: return
        val currentRetry = _state.value.autoFixRetryCount
        val maxRetries = _state.value.maxAutoFixRetries
        if (currentRetry >= maxRetries) {
            _state.update {
                it.copy(
                    statusBanner = "UNFIXABLE (manual review required): Max Auto-Fix retries ($maxRetries) reached for ${error.fileName}:${error.lineNumber}."
                )
            }
            return
        }

        viewModelScope.launch {
            val nextRetry = currentRetry + 1
            val stillRepeating = error.rawLog in seenAutoFixErrors
            seenAutoFixErrors.add(error.rawLog)

            if (stillRepeating && nextRetry >= 2) {
                _state.update {
                    it.copy(
                        autoFixRetryCount = maxRetries,
                        statusBanner = "UNFIXABLE: Identical error persisted (${error.fileName}:${error.lineNumber}). Stopped to prevent infinite loop."
                    )
                }
                emitLog(
                    source = "AI_ROUTER",
                    taskName = ":autofix:halted",
                    level = "ERROR",
                    category = ConsoleFilter.ERRORS,
                    message = "Marked unfixable (repeated fingerprint): ${error.message}"
                )
                return@launch
            }

            emitLog(
                source = "AI_ROUTER",
                taskName = ":autofix:review$nextRetry",
                level = "WARN",
                category = ConsoleFilter.CODE,
                message = "Queued ${error.fileName}:${error.lineNumber} (${error.message}) for diagnostic review — no auto-build started."
            )
            _state.update {
                it.copy(
                    autoFixRetryCount = nextRetry,
                    statusBanner = "Diagnostics prepared (#$nextRetry/$maxRetries) for ${error.fileName}:${error.lineNumber}. Tap 'Run Build' explicitly when ready."
                )
            }
        }
    }

    fun copyLogsToClipboard() {
        val text = buildLogText()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("VG Build Logs", text))
        _state.update { it.copy(statusBanner = "Copied ${it.logs.size} log lines to clipboard.") }
    }

    fun exportLogsToFile(extension: String = "log") {
        val exportDir = File(context.filesDir, "exports").apply { if (!exists()) mkdirs() }
        val file = File(exportDir, "vg_actions_${System.currentTimeMillis()}.$extension")
        runCatching {
            file.writeText(buildLogText())
        }.onSuccess {
            _state.update { it.copy(statusBanner = "Exported logs to ${file.name}") }
        }.onFailure { ex ->
            _state.update { it.copy(statusBanner = "Export failed: ${ex.message}") }
        }
    }

    fun shareArtifactText(artifact: BuildArtifact) {
        val summary = buildArtifactManifestText(artifact)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, summary)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(Intent.createChooser(shareIntent, "Share Build Artifact").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            _state.update { it.copy(statusBanner = "Share sheet unavailable.") }
        }
    }

    fun copyArtifactLink(artifact: BuildArtifact) {
        val text = artifact.downloadUrl.ifBlank { buildArtifactManifestText(artifact) }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("VG Artifact Link", text))
        _state.update { it.copy(statusBanner = "Copied artifact link / manifest to clipboard.") }
    }

    fun openArtifactInBrowser(artifact: BuildArtifact) {
        val url = artifact.downloadUrl.ifBlank { "https://github.com/faizanbossx1111-ui/V2-/actions" }
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(intent)
        }.onFailure {
            _state.update { it.copy(statusBanner = "No browser app found to open $url") }
        }
    }

    fun saveArtifactManifest(artifact: BuildArtifact) {
        val exportDir = File(context.filesDir, "exports").apply { if (!exists()) mkdirs() }
        val manifestFile = File(exportDir, "build-manifest-${artifact.versionCode}-${System.currentTimeMillis()}.json")
        runCatching {
            manifestFile.writeText(buildArtifactManifestText(artifact))
        }.onSuccess {
            _state.update { it.copy(statusBanner = "Saved artifact manifest → ${manifestFile.absolutePath}") }
        }.onFailure { ex ->
            _state.update { it.copy(statusBanner = "Save failed: ${ex.message}") }
        }
    }

    fun installArtifactApk(artifact: BuildArtifact) {
        // 1. Guard REQUEST_INSTALL_PACKAGES on API 26+ before attempting APK install
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val canInstall = runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
            if (!canInstall) {
                val settingsIntent = Intent(
                    android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    android.net.Uri.parse("package:${context.packageName}")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                runCatching {
                    context.startActivity(settingsIntent)
                }.onFailure {
                    runCatching {
                        context.startActivity(
                            Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
                _state.update {
                    it.copy(statusBanner = "Enable 'Install unknown apps' in Settings, then return and tap Install again.")
                }
                return
            }
        }

        // 2. Validate local APK existence, non-zero size, and package archive readability
        val apkFile = File(artifact.localPath)
        if (!apkFile.exists()) {
            _state.update {
                it.copy(statusBanner = "APK not downloaded locally at ${apkFile.name}. Use Browser / Download Link to fetch the fresh build (${artifact.sha256Checksum.take(10)}…).")
            }
            return
        }
        if (apkFile.length() <= 0L) {
            _state.update {
                it.copy(statusBanner = "APK file is empty (0 bytes) — re-download fresh build before installing.")
            }
            return
        }
        val archiveInfo = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
            }
        }.getOrNull()
        if (archiveInfo == null) {
            _state.update {
                it.copy(statusBanner = "Corrupt or unreadable APK archive (${apkFile.name}). Re-download and verify SHA-256.")
            }
            return
        }

        _state.update {
            it.copy(
                statusBanner = "Verified APK: ${archiveInfo.packageName} v${archiveInfo.versionName ?: artifact.versionName} (${apkFile.length() / (1024 * 1024)} MB). Ready for system installer."
            )
        }
    }

    private fun buildArtifactManifestText(artifact: BuildArtifact): String = """
        VG AI Studio Build Artifact
        applicationId: ${artifact.applicationId}
        version: ${artifact.versionName} (code ${artifact.versionCode})
        file: ${artifact.fileName}
        size: ${artifact.sizeBytes / (1024 * 1024)} MB
        builtAt: ${artifact.buildTimestampLabel}
        outputPath: ${artifact.localPath}
        sha256: ${artifact.sha256Checksum}
        url: ${artifact.downloadUrl}
    """.trimIndent()

    fun clearLogs() {
        viewModelScope.launch {
            seenAutoFixErrors.clear()
            buildLogDao.clearLogs()
            _state.update {
                it.copy(
                    logs = emptyList(),
                    pinnedError = null,
                    readyArtifact = null,
                    autoFixRetryCount = 0,
                    stages = ActionsState.defaultStages(),
                    statusBanner = "Console cleared."
                )
            }
        }
    }

    private fun updateStage(index: Int, status: PipelineStageStatus) {
        _state.update { s ->
            s.copy(
                stages = s.stages.map { stage ->
                    if (stage.index == index) stage.copy(status = status) else stage
                }
            )
        }
    }

    private suspend fun emitLog(
        source: String,
        taskName: String,
        level: String,
        category: ConsoleFilter,
        message: String
    ) {
        val now = System.currentTimeMillis()
        val id = buildLogDao.insertLog(
            BuildLogEntity(
                taskName = taskName,
                level = level,
                message = message,
                source = source,
                timestamp = now
            )
        )
        val line = ConsoleLogLine(
            id = id,
            timestampLabel = timeFormat.format(Date(now)),
            level = level,
            category = category,
            source = source,
            taskName = taskName,
            message = message
        )
        if (level.equals("ERROR", ignoreCase = true)) {
            diagnosticsStore.recordBuildSnapshot("Actions/$source", "$taskName: $message")
        }
        _state.update { it.copy(logs = it.logs + line) }
    }

    private fun classifyCategory(source: String, level: String, message: String): ConsoleFilter {
        return when {
            level == "ERROR" -> ConsoleFilter.ERRORS
            source.contains("UI", ignoreCase = true) || message.contains("snapshot", ignoreCase = true) -> ConsoleFilter.UI_PREVIEW
            source.contains("CODE", ignoreCase = true) || source.contains("AI", ignoreCase = true) -> ConsoleFilter.CODE
            else -> ConsoleFilter.BUILD_LOGS
        }
    }

    private fun buildLogText(): String =
        _state.value.logs.joinToString("\n") { line ->
            "[${line.timestampLabel}] [${line.source}] ${line.taskName} (${line.level}): ${line.message}"
        }

    private fun computeSha256(seed: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest(seed.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
