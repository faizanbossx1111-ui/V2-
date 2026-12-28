package com.vg.aistudio.feature.chat

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vg.aistudio.core.designsystem.components.VgGlassCard
import com.vg.aistudio.core.designsystem.components.VgScreenHeader
import com.vg.aistudio.core.designsystem.components.VgStatusChip
import com.vg.aistudio.core.designsystem.components.liquidGlass
import com.vg.aistudio.core.designsystem.theme.LocalVgPalette
import com.vg.aistudio.core.designsystem.theme.VgObsidian
import com.vg.aistudio.feature.chat.voice.JarvisCallPhase

@Composable
fun ChatScreen(
    onVoiceActivityChanged: (active: Boolean, level: Float) -> Unit = { _, _ -> },
    viewModel: ChatViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val palette = LocalVgPalette.current
    val context = LocalContext.current
    var showModelMenu by remember { mutableStateOf(false) }
    var pendingCallModeAfterPermission by remember { mutableStateOf(false) }
    var pendingHandoff by remember { mutableStateOf<Pair<MediaHandoffTarget, String>?>(null) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (pendingCallModeAfterPermission) {
                pendingCallModeAfterPermission = false
                viewModel.onIntent(ChatIntent.StartCallMode)
            } else {
                viewModel.onIntent(ChatIntent.ToggleJarvisVoice)
            }
        } else {
            pendingCallModeAfterPermission = false
        }
    }

    val attachLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val attachment = MediaFirstRouter.resolveAttachment(context, uri)
            viewModel.onIntent(ChatIntent.AttachMedia(attachment))
        }
    }

    fun requestMicThen(startCall: Boolean) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            if (startCall) viewModel.onIntent(ChatIntent.StartCallMode)
            else viewModel.onIntent(ChatIntent.ToggleJarvisVoice)
        } else {
            pendingCallModeAfterPermission = startCall
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(state.isJarvisListening, state.isSpeaking, state.voiceLevel) {
        onVoiceActivityChanged(state.isJarvisListening || state.isSpeaking, state.voiceLevel)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))
        VgScreenHeader(
            title = "AI Chat",
            subtitle = "Voice: ${state.activeVoiceName} • Media-First",
            icon = Icons.Rounded.AutoAwesome,
            badgeText = state.activeProvider,
            badgeColor = palette.primary
        )

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.horizontalScroll(rememberScrollState())
        ) {
            val phaseColor = when (state.callPhase) {
                JarvisCallPhase.LISTENING, JarvisCallPhase.SPEAKING -> palette.statusSuccess
                JarvisCallPhase.THINKING -> palette.statusInfo
                JarvisCallPhase.INTERRUPTED -> palette.statusWarning
                JarvisCallPhase.ERROR -> palette.statusError
                JarvisCallPhase.STANDBY -> palette.secondary
            }
            VgStatusChip(
                label = when {
                    state.isCallModeActive -> "Call • ${state.callPhase.label}"
                    state.isJarvisListening -> "Listening"
                    state.isSpeaking -> "Speaking"
                    state.isSending -> "Thinking"
                    else -> "Jarvis Standby"
                },
                color = phaseColor
            )
            // Dedicated Call Mode Toggle Pill (Upgrade #21)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (state.isCallModeActive) palette.statusError.copy(alpha = 0.20f)
                        else palette.statusSuccess.copy(alpha = 0.18f)
                    )
                    .clickable {
                        if (state.isCallModeActive) viewModel.onIntent(ChatIntent.EndCallMode)
                        else requestMicThen(startCall = true)
                    }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (state.isCallModeActive) Icons.Rounded.CallEnd else Icons.Rounded.Call,
                    contentDescription = if (state.isCallModeActive) "End Call Mode" else "Start Call Mode",
                    tint = if (state.isCallModeActive) palette.statusError else palette.statusSuccess,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (state.isCallModeActive) "End Call" else "Call Mode",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (state.isCallModeActive) palette.statusError else palette.statusSuccess
                )
            }
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(palette.primary.copy(alpha = 0.16f))
                        .clickable { showModelMenu = true }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.activeModel,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.primary
                    )
                    Icon(
                        imageVector = Icons.Rounded.ArrowDropDown,
                        contentDescription = "Select Model",
                        tint = palette.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                DropdownMenu(
                    expanded = showModelMenu,
                    onDismissRequest = { showModelMenu = false }
                ) {
                    state.availableModels.forEach { option ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (option.isLocal) "📱 ${option.label}" else "☁️ ${option.label} (${option.provider})"
                                )
                            },
                            onClick = {
                                viewModel.onIntent(ChatIntent.SelectModelOption(option))
                                showModelMenu = false
                            }
                        )
                    }
                }
            }
            // Concise / No-Fluff Mode Toggle Pill (Upgrade #15)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (state.conciseModeEnabled) palette.statusSuccess.copy(alpha = 0.22f)
                        else palette.textMuted.copy(alpha = 0.16f)
                    )
                    .clickable { viewModel.onIntent(ChatIntent.ToggleConciseMode) }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (state.conciseModeEnabled) "Concise ON" else "Concise",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (state.conciseModeEnabled) palette.statusSuccess else palette.textSecondary
                )
            }
        }

        // Live Jarvis Call Control Strip
        if (state.isCallModeActive) {
            Spacer(modifier = Modifier.height(8.dp))
            VgGlassCard(borderColor = palette.statusSuccess.copy(alpha = 0.55f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Jarvis Call Active • ${state.callPhase.label}",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = palette.statusSuccess
                        )
                        Text(
                            text = "Speak anytime to interrupt AI (true barge-in).",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textSecondary
                        )
                    }
                    IconButton(onClick = { viewModel.onIntent(ChatIntent.ToggleSpeakerphone) }) {
                        Icon(
                            imageVector = if (state.speakerphoneEnabled) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                            contentDescription = "Toggle Speakerphone",
                            tint = if (state.speakerphoneEnabled) palette.statusSuccess else palette.statusWarning
                        )
                    }
                }
            }
        }

        // Actionable Voice / Permission error banner
        state.voiceError?.let { err ->
            Spacer(modifier = Modifier.height(6.dp))
            VgGlassCard(borderColor = palette.statusWarning.copy(alpha = 0.55f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.statusWarning,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { viewModel.onIntent(ChatIntent.DismissVoiceError) },
                        modifier = Modifier.size(22.dp)
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "Dismiss", tint = palette.statusWarning, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }

        state.lastHandoffNotice?.let { notice ->
            Spacer(modifier = Modifier.height(6.dp))
            Text(notice, style = MaterialTheme.typography.labelSmall, color = palette.statusSuccess)
        }

        Spacer(modifier = Modifier.height(10.dp))
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(state.messages, key = { it.id }) { msg ->
                val isUser = msg.role == "user"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                ) {
                    VgGlassCard(
                        modifier = Modifier.fillMaxWidth(0.90f),
                        borderColor = when {
                            msg.isError -> palette.statusError.copy(alpha = 0.70f)
                            isUser -> palette.primary.copy(alpha = 0.55f)
                            else -> null
                        }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = when {
                                    isUser && msg.isVoice -> "You (Voice)"
                                    isUser -> "You"
                                    msg.isError -> msg.metaLabel ?: "API Error"
                                    msg.metaLabel != null -> msg.metaLabel
                                    else -> "VG Studio • ${state.activeVoiceName}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = when {
                                    msg.isError -> palette.statusError
                                    isUser -> palette.primary
                                    else -> palette.secondary
                                }
                            )
                            if (!isUser && !msg.isError) {
                                IconButton(
                                    onClick = { viewModel.onIntent(ChatIntent.SpeakMessage(msg.content)) },
                                    modifier = Modifier.size(24.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = "Speak reply",
                                        tint = palette.accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                        if (msg.attachments.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                msg.attachments.forEach { att ->
                                    VgStatusChip(label = "${att.kind.label}: ${att.displayName}", color = palette.accent)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = msg.content,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (msg.isError) palette.statusError else palette.textPrimary
                        )
                        if (msg.isError && msg.retryPrompt != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.horizontalScroll(rememberScrollState())
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(palette.statusWarning.copy(alpha = 0.20f))
                                        .clickable { viewModel.onIntent(ChatIntent.RetryMessage(msg.retryPrompt)) }
                                        .padding(horizontal = 12.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "Retry Request",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = palette.statusWarning
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(palette.statusInfo.copy(alpha = 0.20f))
                                        .clickable {
                                            viewModel.onIntent(ChatIntent.SwitchModelAndRetry(msg.retryPrompt, msg.failedModelId))
                                        }
                                        .padding(horizontal = 12.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "Switch Model & Retry",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = palette.statusInfo
                                    )
                                }
                            }
                        }
                        // Explicit auditable handoff chips from AI Media-First inspection
                        if (msg.handoffTargets.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                msg.handoffTargets.forEach { target ->
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .background(palette.statusInfo.copy(alpha = 0.16f))
                                            .clickable {
                                                pendingHandoff = target to msg.content
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = "→ ${target.label}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = palette.statusInfo
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (state.attachments.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.attachments.forEach { att ->
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(palette.accent.copy(alpha = 0.16f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${att.kind.label}: ${att.displayName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.accent
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Remove attachment",
                            tint = palette.accent,
                            modifier = Modifier
                                .size(14.dp)
                                .clickable { viewModel.onIntent(ChatIntent.RemoveAttachment(att.uriString)) }
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .liquidGlass(shape = RoundedCornerShape(24.dp))
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { attachLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AttachFile,
                    contentDescription = "Attach photo, APK, ZIP, or file",
                    tint = palette.accent
                )
            }
            // Dedicated 44dp touch target for Mic (Bug #13 fix)
            IconButton(
                onClick = { requestMicThen(startCall = false) },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        if (state.isJarvisListening) palette.statusSuccess.copy(alpha = 0.25f)
                        else palette.secondary.copy(alpha = 0.20f)
                    )
            ) {
                Icon(
                    imageVector = if (state.isJarvisListening) Icons.Rounded.GraphicEq else Icons.Rounded.Mic,
                    contentDescription = "Jarvis Voice (Barge-in)",
                    tint = if (state.isJarvisListening) palette.statusSuccess else palette.secondary
                )
            }
            if (state.isSpeaking) {
                Spacer(modifier = Modifier.width(4.dp))
                IconButton(
                    onClick = { viewModel.onIntent(ChatIntent.StopSpeaking) },
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(palette.statusError.copy(alpha = 0.22f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = "Interrupt / Stop",
                        tint = palette.statusError,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
            OutlinedTextField(
                value = state.inputText,
                onValueChange = { viewModel.onIntent(ChatIntent.UpdateInput(it)) },
                placeholder = { Text(if (state.attachments.isNotEmpty()) "Add keyword or send..." else "Ask VG AI Studio...") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent
                ),
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(palette.primary)
                    .clickable { viewModel.onIntent(ChatIntent.SendMessage) },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "Send",
                    tint = VgObsidian,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
    }

    pendingHandoff?.let { (target, payloadSummary) ->
        AlertDialog(
            onDismissRequest = { pendingHandoff = null },
            title = { Text("Confirm Handoff → ${target.label}") },
            text = {
                Text(
                    "Forward this AI-inspected summary to ${target.label}?\n\n" +
                        payloadSummary.take(400)
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.onIntent(ChatIntent.TriggerHandoff(target, payloadSummary))
                    pendingHandoff = null
                }) {
                    Text("Confirm & Forward")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingHandoff = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}
