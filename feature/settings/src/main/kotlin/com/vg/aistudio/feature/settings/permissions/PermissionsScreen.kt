package com.vg.aistudio.feature.settings.permissions

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vg.aistudio.core.designsystem.components.GlowingActionButton
import com.vg.aistudio.core.designsystem.components.LiquidGlassCard
import com.vg.aistudio.core.designsystem.components.VgStatusChip
import com.vg.aistudio.core.designsystem.theme.LocalVgPalette

@Composable
fun AllPermissionsScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = LocalVgPalette.current

    var permissionStates by remember { mutableStateOf(PermissionsHelper.evaluateAll(context)) }
    var guidedQueue by remember { mutableStateOf<List<PermissionId>>(emptyList()) }
    var statusBanner by remember { mutableStateOf<String?>(null) }
    var showAccessibilityGuide by remember { mutableStateOf(false) }

    fun refreshStates() {
        val updated = PermissionsHelper.evaluateAll(context)
        permissionStates = updated
        // Drop any special permissions from the guided queue that were just granted
        guidedQueue = guidedQueue.filter { queuedId ->
            updated.firstOrNull { it.id == queuedId }?.isSatisfied == false
        }
    }

    // Automatically re-check permission states on ON_RESUME so badges flip to Green immediately
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshStates()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val runtimeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        refreshStates()
        val pendingSpecials = permissionStates
            .filter { !it.isSatisfied && it.id.isSpecial && !it.id.isOptional }
            .map { it.id }
        if (guidedQueue.isEmpty() && pendingSpecials.isNotEmpty()) {
            guidedQueue = pendingSpecials
            statusBanner = "Runtime permissions checked. ${pendingSpecials.size} special authorization(s) ready to review."
        } else if (pendingSpecials.isEmpty()) {
            statusBanner = "All required permissions are up to date."
        }
    }

    val requiredItems = permissionStates.filterNot { it.id.isOptional }
    val grantedRequiredCount = requiredItems.count { it.isSatisfied }
    val allRequiredGranted = grantedRequiredCount == requiredItems.size
    val pendingRuntimeCount = permissionStates.count { !it.isSatisfied && !it.id.isSpecial && !it.id.isOptional }
    val pendingSpecialCount = permissionStates.count { !it.isSatisfied && it.id.isSpecial && !it.id.isOptional }

    fun startAllowAllFlow() {
        val pendingRuntime = permissionStates
            .filter { !it.isSatisfied && !it.id.isSpecial && !it.id.isOptional }
            .flatMap { it.runtimePermissions }
            .distinct()

        val pendingSpecials = permissionStates
            .filter { !it.isSatisfied && it.id.isSpecial && !it.id.isOptional }
            .map { it.id }

        if (pendingRuntime.isNotEmpty()) {
            guidedQueue = pendingSpecials
            statusBanner = "Requesting ${pendingRuntime.size} runtime permission(s)…"
            runtimeLauncher.launch(pendingRuntime.toTypedArray())
        } else if (pendingSpecials.isNotEmpty()) {
            guidedQueue = pendingSpecials
            statusBanner = "Open each system authorization below to finish setup."
        } else {
            guidedQueue = emptyList()
            statusBanner = "All required system authorizations are granted."
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = palette.textPrimary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "All Permissions",
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.textPrimary
                    )
                    Text(
                        text = "System authorizations • Android API ${Build.VERSION.SDK_INT}",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                }
                IconButton(onClick = { refreshStates() }) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Refresh permissions",
                        tint = palette.primary
                    )
                }
            }
        }

        // Summary / Hero Card
        item {
            val summaryColor = if (allRequiredGranted) palette.statusSuccess else palette.statusWarning
            LiquidGlassCard(borderColor = summaryColor.copy(alpha = 0.55f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(summaryColor.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (allRequiredGranted) Icons.Rounded.CheckCircle else Icons.Rounded.Security,
                                contentDescription = null,
                                tint = summaryColor,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "$grantedRequiredCount / ${requiredItems.size} Required Granted",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = palette.textPrimary
                            )
                            Text(
                                text = if (allRequiredGranted) {
                                    "All required authorizations are active."
                                } else {
                                    "$pendingRuntimeCount runtime • $pendingSpecialCount special pending"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = summaryColor
                            )
                        }
                    }
                    VgStatusChip(
                        label = if (allRequiredGranted) "HEALTHY" else "PENDING",
                        color = summaryColor
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                GlowingActionButton(
                    text = if (allRequiredGranted) "Re-Check All Permissions" else "Allow All / Grant Pending",
                    icon = Icons.Rounded.Security,
                    onClick = {
                        if (allRequiredGranted) refreshStates() else startAllowAllFlow()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                statusBanner?.let { banner ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = banner,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary
                    )
                }
            }
        }

        // Guided step banner for sequential special permissions (no infinite loops!)
        val nextGuided = guidedQueue.firstOrNull()
        if (nextGuided != null) {
            item {
                LiquidGlassCard(borderColor = palette.statusWarning.copy(alpha = 0.65f)) {
                    Text(
                        text = "Guided Setup • Next: ${nextGuided.title}",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = palette.statusWarning
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = nextGuided.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                PermissionsHelper.openSpecialPermissionSettings(context, nextGuided)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.primary,
                                contentColor = Color.White
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Open Settings")
                        }
                        OutlinedButton(
                            onClick = {
                                guidedQueue = guidedQueue.drop(1)
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Skip")
                        }
                    }
                }
            }
        }

        // Individual Permission Cards
        items(permissionStates, key = { it.id.name }) { item ->
            PermissionCard(
                item = item,
                onActionClick = {
                    if (item.id == PermissionId.ACCESSIBILITY && !item.isSatisfied && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        showAccessibilityGuide = true
                    } else if (item.id.isSpecial) {
                        PermissionsHelper.openSpecialPermissionSettings(context, item.id)
                    } else if (item.isSatisfied) {
                        PermissionsHelper.openSpecialPermissionSettings(context, item.id)
                    } else if (item.runtimePermissions.isNotEmpty()) {
                        runtimeLauncher.launch(item.runtimePermissions.toTypedArray())
                    }
                }
            )
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }

    if (showAccessibilityGuide) {
        AlertDialog(
            onDismissRequest = { showAccessibilityGuide = false },
            title = { Text("Enable Accessibility (Android 13+)") },
            text = {
                Text(
                    "For sideloaded APKs on Android 13–16+, Android may show 'Restricted setting':\n\n" +
                        "1. Tap 'Open App Info' below.\n" +
                        "2. Tap the ⋮ menu (top-right) → 'Allow restricted settings'.\n" +
                        "3. Return and tap 'Open Accessibility' → enable 'VG AI Studio Assistant'."
                )
            },
            confirmButton = {
                Button(onClick = {
                    showAccessibilityGuide = false
                    PermissionsHelper.openSpecialPermissionSettings(context, PermissionId.ACCESSIBILITY)
                }) {
                    Text("Open Accessibility")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        showAccessibilityGuide = false
                        PermissionsHelper.openAppInfoSettings(context)
                    }) {
                        Text("Open App Info")
                    }
                    TextButton(onClick = { showAccessibilityGuide = false }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }
}

@Composable
private fun PermissionCard(
    item: PermissionItemState,
    onActionClick: () -> Unit
) {
    val palette = LocalVgPalette.current
    val statusColor = when (item.status) {
        PermissionStatus.GRANTED, PermissionStatus.NOT_REQUIRED -> palette.statusSuccess
        PermissionStatus.PENDING -> palette.statusWarning
        PermissionStatus.OPTIONAL_PENDING -> palette.textMuted
    }
    val icon = permissionIcon(item.id)

    LiquidGlassCard(
        borderColor = statusColor.copy(alpha = if (item.isSatisfied) 0.50f else 0.38f)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(statusColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = item.id.title,
                    tint = statusColor,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = item.id.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = palette.textPrimary
                    )
                }
                Text(
                    text = item.id.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    VgStatusChip(label = item.status.label, color = statusColor)
                    if (item.apiNote.isNotBlank()) {
                        Text(
                            text = item.apiNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = palette.textMuted
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (item.isSatisfied) palette.statusSuccess.copy(alpha = 0.16f)
                        else palette.primary.copy(alpha = 0.22f)
                    )
                    .clickable(onClick = onActionClick)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (item.isSatisfied) "Manage" else "Grant",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (item.isSatisfied) palette.statusSuccess else palette.textPrimary
                )
            }
        }
    }
}

private fun permissionIcon(id: PermissionId): ImageVector = when (id) {
    PermissionId.MICROPHONE -> Icons.Rounded.Mic
    PermissionId.CAMERA_MEDIA -> Icons.Rounded.CameraAlt
    PermissionId.NOTIFICATIONS -> Icons.Rounded.NotificationsActive
    PermissionId.OVERLAY -> Icons.Rounded.Layers
    PermissionId.ACCESSIBILITY -> Icons.Rounded.AccessibilityNew
    PermissionId.INSTALL_UNKNOWN_APPS -> Icons.Rounded.InstallMobile
    PermissionId.BATTERY_OPTIMIZATION -> Icons.Rounded.BatteryChargingFull
    PermissionId.LOCATION -> Icons.Rounded.LocationOn
}
