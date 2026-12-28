package com.vg.aistudio.feature.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vg.aistudio.core.designsystem.components.VgGlassCard
import com.vg.aistudio.core.designsystem.components.VgScreenHeader
import com.vg.aistudio.core.designsystem.components.VgStatusChip
import com.vg.aistudio.core.designsystem.components.isHardwareBlurSupported
import com.vg.aistudio.core.designsystem.diagnostics.VgDiagnosticsSnapshot
import com.vg.aistudio.core.designsystem.diagnostics.VgDiagnosticsStore
import com.vg.aistudio.core.designsystem.theme.LocalVgPalette
import com.vg.aistudio.core.designsystem.theme.VgThemePalette
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class SettingsDiagnosticsViewModel @Inject constructor(
    private val diagnosticsStore: VgDiagnosticsStore
) : ViewModel() {
    val diagnostics: StateFlow<VgDiagnosticsSnapshot> = diagnosticsStore.state

    fun clearErrors() {
        diagnosticsStore.clearAllErrors()
    }

    fun clearResolved() {
        diagnosticsStore.clearResolved()
    }

    fun clearBuildSnapshots() {
        diagnosticsStore.clearBuildSnapshots()
    }

    fun buildReportText(snapshot: VgDiagnosticsSnapshot): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return buildString {
            appendLine("VG AI Studio Diagnostics Report")
            appendLine("Generated: ${fmt.format(Date())}")
            appendLine("Live Runtime Errors: ${snapshot.errorCount}")
            appendLine("Build Log Snapshots: ${snapshot.buildSnapshotCount}")
            appendLine()
            if (snapshot.liveRuntimeErrors.isNotEmpty()) {
                appendLine("=== LIVE RUNTIME ERRORS ===")
                snapshot.liveRuntimeErrors.forEach {
                    appendLine("[${fmt.format(Date(it.timestampMs))}] [${it.source}] ${it.message}")
                }
                appendLine()
            }
            if (snapshot.buildSnapshotErrors.isNotEmpty()) {
                appendLine("=== BUILD LOG SNAPSHOTS ===")
                snapshot.buildSnapshotErrors.forEach {
                    appendLine("[${fmt.format(Date(it.timestampMs))}] [${it.source}] ${it.message}")
                }
            }
            if (snapshot.liveRuntimeErrors.isEmpty() && snapshot.buildSnapshotErrors.isEmpty()) {
                appendLine("All systems healthy — 0 active errors.")
            }
        }
    }

    fun copyDiagnostics(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val report = buildReportText(diagnostics.value)
        cm.setPrimaryClip(ClipData.newPlainText("VG AI Studio Diagnostics", report))
        true
    }.getOrDefault(false)

    fun exportDiagnostics(context: Context): Boolean = runCatching {
        val report = buildReportText(diagnostics.value)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "VG AI Studio Diagnostics Report")
            putExtra(Intent.EXTRA_TEXT, report)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(shareIntent, "Export Diagnostics Report").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        true
    }.getOrDefault(false)
}

enum class SettingsCategory(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val detailNotes: String
) {
    ALL_PERMISSIONS(
        title = "All Permissions & Authorizations",
        subtitle = "Mic, Camera/Media, Notifications, Overlay, Accessibility, Battery",
        icon = Icons.Rounded.AdminPanelSettings,
        detailNotes = "Centralized API-safe permission manager with guided Allow All flow and live ON_RESUME refresh."
    ),
    PLUGINS_HUB(
        title = "Plugins Hub (6 Core Plugins)",
        subtitle = "GitHub, Cloud Antigravity, Firebase (opt), SDK, Gemini, DevTools",
        icon = Icons.Rounded.Extension,
        detailNotes = "Unified AI tool registry with encrypted Keystore credentials, Browse/Installed views, and zero artificial caps."
    ),
    APPEARANCE_GLASS(
        title = "Appearance & Liquid Glass",
        subtitle = "10 Themes, Morning/Night, Liquid vs Blur, Low/Med/High",
        icon = Icons.Rounded.Palette,
        detailNotes = "Hardware RenderEffect blur supported: ${if (isHardwareBlurSupported()) "YES (API 31+)" else "NO (Using graceful fallback)"}."
    ),
    AI_API_KEYS(
        title = "AI API Keys & Providers",
        subtitle = "Gemini, Claude, DeepSeek, OpenAI, OpenRouter, Custom",
        icon = Icons.Rounded.Key,
        detailNotes = "Separate encrypted API key field, show/hide toggle, model selector, and connection test per provider."
    ),
    LOCAL_MODELS(
        title = "Local Model Flasher & Manager",
        subtitle = "Import .gguf / .bin / .task / .tflite / .onnx / .zip",
        icon = Icons.Rounded.Memory,
        detailNotes = "Flash local models with SHA-256 verification, RAM/storage checks, and one-tap activation."
    ),
    AUTO_ROUTER(
        title = "Auto-Router & Fallback Rules",
        subtitle = "Auto Model toggle, Thinking Level & 429 recovery",
        icon = Icons.Rounded.SwapHoriz,
        detailNotes = "Smart task routing and automatic fallback on HTTP 429, timeout, or missing API keys."
    ),
    VOICE_JARVIS(
        title = "Voice & TTS Settings",
        subtitle = "5 voices, pitch, rate, live barge-in mode",
        icon = Icons.Rounded.Mic,
        detailNotes = "Select Jarvis Core, Atlas Assistant, Nova Live, Aria Studio, or Echo Neutral with live language switching."
    ),
    FIREBASE_ECOSYSTEM(
        title = "Firebase & Google Ecosystem",
        subtitle = "Zero-login sync, Injector Assistant & Cloud Run",
        icon = Icons.Rounded.Cloud,
        detailNotes = "Anonymous device workspace ID, google-services.json validator, Hindi checklist, and Google Cloud/AI Studio/DevTools cards."
    ),
    GITHUB_CICD(
        title = "GitHub & CI/CD Connections",
        subtitle = "PAT auth, Secret Leak Scanner & Actions YAML",
        icon = Icons.Rounded.Code,
        detailNotes = "Connect via encrypted GitHub PAT (no OAuth login wall), push files safely, and stream workflow runs to Actions tab."
    ),
    TERMINAL_PERMISSIONS(
        title = "Termux, Shizuku & Root Permissions",
        subtitle = "Tier 1/2/3 privileges & safety guardrail",
        icon = Icons.Rounded.Terminal,
        detailNotes = "Destructive commands ALWAYS trigger a mandatory Hindi confirmation dialog, even when Turbo mode is ON. Configure and test each execution tier directly inside the Terminal tab."
    ),
    SECURITY_SHA256(
        title = "Security & SHA-256 Guard",
        subtitle = "Keystore vault, SHA-256 verify & R8 hardening",
        icon = Icons.Rounded.Security,
        detailNotes = "All API keys, GitHub PATs, and Firebase configs are encrypted locally using Android Keystore + EncryptedSharedPreferences. Zero cloud sign-in required. Use Files & Git → Security Guard to generate/verify SHA-256 fingerprints for your own apps."
    ),
    APP_INFO_STORAGE(
        title = "App Info & Storage Manager",
        subtitle = "VG AI Studio • API 24–36+ • Multi-ABI",
        icon = Icons.Rounded.Info,
        detailNotes = "Version: 1.0.0 | Zero Sign-Up Architecture | Min SDK: Android 7.0 (API 24) | Compile/Target SDK: API 36 (Android 16+) | ABIs: arm64-v8a, armeabi-v7a, x86_64."
    )
}

private fun SettingsCategory.resolveAccent(palette: VgThemePalette): Color = when (this) {
    SettingsCategory.ALL_PERMISSIONS -> palette.statusSuccess
    SettingsCategory.PLUGINS_HUB -> palette.statusInfo
    SettingsCategory.APPEARANCE_GLASS -> palette.primary
    SettingsCategory.AI_API_KEYS -> palette.statusInfo
    SettingsCategory.LOCAL_MODELS -> palette.statusSuccess
    SettingsCategory.AUTO_ROUTER -> palette.statusWarning
    SettingsCategory.VOICE_JARVIS -> palette.secondary
    SettingsCategory.FIREBASE_ECOSYSTEM -> palette.statusSuccess
    SettingsCategory.GITHUB_CICD -> palette.statusInfo
    SettingsCategory.TERMINAL_PERMISSIONS -> palette.statusWarning
    SettingsCategory.SECURITY_SHA256 -> palette.statusSuccess
    SettingsCategory.APP_INFO_STORAGE -> palette.secondary
}

@Composable
fun SettingsScreen(
    onOpenModelsRouter: () -> Unit = {},
    onOpenAiProviders: () -> Unit = {},
    onOpenLocalModels: () -> Unit = {},
    onOpenAutoRouter: () -> Unit = {},
    onOpenVoiceSettings: () -> Unit = {},
    onOpenFirebaseEcosystem: () -> Unit = {},
    onOpenGitHubControl: () -> Unit = {},
    onOpenAllPermissions: () -> Unit = {},
    onOpenPluginsHub: () -> Unit = {},
    diagnosticsViewModel: SettingsDiagnosticsViewModel = hiltViewModel()
) {
    var selectedCategory by remember { mutableStateOf<SettingsCategory?>(null) }
    val palette = LocalVgPalette.current
    val context = LocalContext.current
    val diagnostics by diagnosticsViewModel.diagnostics.collectAsStateWithLifecycle()

    when (val active = selectedCategory) {
        SettingsCategory.APPEARANCE_GLASS -> {
            AppearanceSettingsScreen(onBack = { selectedCategory = null })
        }
        null -> {
            val healthColor = if (diagnostics.isHealthy) palette.statusSuccess else palette.statusError
            val healthBadge = if (diagnostics.isHealthy) "0 errors" else "${diagnostics.errorCount} errors"
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(modifier = Modifier.height(8.dp))
                VgScreenHeader(
                    title = "Settings",
                    subtitle = "${SettingsCategory.entries.size} modular screens • Zero-login workspace",
                    icon = Icons.Rounded.Settings,
                    badgeText = healthBadge,
                    badgeColor = healthColor
                )
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    if (!diagnostics.isHealthy || diagnostics.buildSnapshotCount > 0) {
                        item {
                            val cardBorder = if (!diagnostics.isHealthy) palette.statusError else palette.statusWarning
                            VgGlassCard(borderColor = cardBorder.copy(alpha = 0.55f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (!diagnostics.isHealthy) {
                                            "${diagnostics.errorCount} live runtime error(s)"
                                        } else {
                                            "0 live runtime errors"
                                        },
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (!diagnostics.isHealthy) palette.statusError else palette.statusSuccess
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(
                                            onClick = {
                                                val ok = diagnosticsViewModel.copyDiagnostics(context)
                                                Toast.makeText(
                                                    context,
                                                    if (ok) "Diagnostics copied" else "Copy failed",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.ContentCopy,
                                                contentDescription = "Copy diagnostics",
                                                tint = palette.textSecondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        IconButton(
                                            onClick = { diagnosticsViewModel.exportDiagnostics(context) },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Share,
                                                contentDescription = "Export diagnostics",
                                                tint = palette.textSecondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                                if (diagnostics.liveRuntimeErrors.isNotEmpty()) {
                                    diagnostics.liveRuntimeErrors.take(3).forEach { entry ->
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = "• [${entry.source}] ${entry.message}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = palette.textSecondary
                                        )
                                    }
                                }
                                if (diagnostics.buildSnapshotCount > 0) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = "${diagnostics.buildSnapshotCount} build log snapshot(s) (excluded from live error count)",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.statusWarning
                                    )
                                    diagnostics.buildSnapshotErrors.take(2).forEach { entry ->
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = "• [${entry.source}] ${entry.message}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = palette.textMuted
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Clear Resolved",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.primary,
                                        modifier = Modifier.clickable { diagnosticsViewModel.clearResolved() }
                                    )
                                    if (diagnostics.buildSnapshotCount > 0) {
                                        Text(
                                            text = "Clear Build Logs",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = palette.statusWarning,
                                            modifier = Modifier.clickable { diagnosticsViewModel.clearBuildSnapshots() }
                                        )
                                    }
                                    Text(
                                        text = "Dismiss all",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = palette.statusError,
                                        modifier = Modifier.clickable { diagnosticsViewModel.clearErrors() }
                                    )
                                }
                            }
                        }
                    }
                    items(SettingsCategory.entries) { category ->
                        val accent = category.resolveAccent(palette)
                        VgGlassCard(
                            modifier = Modifier.clickable {
                                when (category) {
                                    SettingsCategory.ALL_PERMISSIONS -> onOpenAllPermissions()
                                    SettingsCategory.PLUGINS_HUB -> onOpenPluginsHub()
                                    SettingsCategory.AI_API_KEYS -> onOpenAiProviders()
                                    SettingsCategory.LOCAL_MODELS -> onOpenLocalModels()
                                    SettingsCategory.AUTO_ROUTER -> onOpenAutoRouter()
                                    SettingsCategory.VOICE_JARVIS -> onOpenVoiceSettings()
                                    SettingsCategory.FIREBASE_ECOSYSTEM -> onOpenFirebaseEcosystem()
                                    SettingsCategory.GITHUB_CICD -> onOpenGitHubControl()
                                    else -> selectedCategory = category
                                }
                            },
                            borderColor = accent.copy(alpha = 0.42f)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = category.icon,
                                    contentDescription = category.title,
                                    tint = accent,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = category.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = palette.textPrimary
                                    )
                                    Text(
                                        text = category.subtitle,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = palette.textSecondary
                                    )
                                }
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = "Open",
                                    tint = palette.textMuted
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
        else -> {
            SettingsSubPage(
                category = active,
                onBack = { selectedCategory = null },
                onOpenModelsRouter = onOpenModelsRouter
            )
        }
    }
}

@Composable
private fun SettingsSubPage(
    category: SettingsCategory,
    onBack: () -> Unit,
    onOpenModelsRouter: () -> Unit
) {
    val palette = LocalVgPalette.current
    val accent = category.resolveAccent(palette)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = palette.textPrimary
                )
            }
            Text(
                text = category.title,
                style = MaterialTheme.typography.headlineSmall,
                color = palette.textPrimary
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        VgGlassCard(borderColor = accent.copy(alpha = 0.5f)) {
            Text(
                text = category.subtitle,
                style = MaterialTheme.typography.titleMedium,
                color = accent
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = category.detailNotes,
                style = MaterialTheme.typography.bodyLarge,
                color = palette.textPrimary
            )
            if (category == SettingsCategory.APP_INFO_STORAGE) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VgStatusChip(label = "Device API ${Build.VERSION.SDK_INT}", color = palette.statusSuccess)
                    VgStatusChip(
                        label = if (isHardwareBlurSupported()) "RenderEffect ON" else "Fallback Blur",
                        color = palette.primary
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .clickable { onOpenModelsRouter() }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = palette.accent)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open Smart Model Catalog & Discovery →", color = palette.accent)
                }
            }
        }
    }
}
