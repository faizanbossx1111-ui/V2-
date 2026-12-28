package com.vg.aistudio.feature.settings.permissions

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.core.content.ContextCompat

/**
 * API-safe permission evaluator and smart Settings intent router (API 24 through API 36+).
 */
object PermissionsHelper {

    fun cameraMediaRuntimePermissions(): List<String> {
        return buildList {
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.READ_MEDIA_AUDIO)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }
    }

    fun evaluateAll(context: Context): List<PermissionItemState> {
        return PermissionId.entries.map { id -> evaluate(context, id) }
    }

    fun evaluate(context: Context, id: PermissionId): PermissionItemState {
        return when (id) {
            PermissionId.MICROPHONE -> {
                val perms = listOf(Manifest.permission.RECORD_AUDIO)
                val granted = hasAllRuntime(context, perms)
                PermissionItemState(
                    id = id,
                    status = if (granted) PermissionStatus.GRANTED else PermissionStatus.PENDING,
                    runtimePermissions = perms,
                    apiNote = "Runtime (API 24+)"
                )
            }
            PermissionId.CAMERA_MEDIA -> {
                val perms = cameraMediaRuntimePermissions()
                val granted = hasAllRuntime(context, perms)
                val apiNote = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    "Granular Media (API 33+)"
                } else {
                    "Legacy Storage (API 24–32)"
                }
                PermissionItemState(
                    id = id,
                    status = if (granted) PermissionStatus.GRANTED else PermissionStatus.PENDING,
                    runtimePermissions = perms,
                    apiNote = apiNote
                )
            }
            PermissionId.NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val perms = listOf(Manifest.permission.POST_NOTIFICATIONS)
                    val granted = hasAllRuntime(context, perms)
                    PermissionItemState(
                        id = id,
                        status = if (granted) PermissionStatus.GRANTED else PermissionStatus.PENDING,
                        runtimePermissions = perms,
                        apiNote = "POST_NOTIFICATIONS (API 33+)"
                    )
                } else {
                    PermissionItemState(
                        id = id,
                        status = PermissionStatus.NOT_REQUIRED,
                        runtimePermissions = emptyList(),
                        apiNote = "Allowed by default on API ${Build.VERSION.SDK_INT}"
                    )
                }
            }
            PermissionId.OVERLAY -> {
                val granted = try {
                    Settings.canDrawOverlays(context)
                } catch (_: Throwable) {
                    false
                }
                PermissionItemState(
                    id = id,
                    status = if (granted) PermissionStatus.GRANTED else PermissionStatus.PENDING,
                    apiNote = "Special Settings (API 24+)"
                )
            }
            PermissionId.ACCESSIBILITY -> {
                val granted = isAppAccessibilityEnabled(context)
                PermissionItemState(
                    id = id,
                    status = when {
                        granted -> PermissionStatus.GRANTED
                        id.isOptional -> PermissionStatus.OPTIONAL_PENDING
                        else -> PermissionStatus.PENDING
                    },
                    apiNote = "System Accessibility Settings"
                )
            }
            PermissionId.INSTALL_UNKNOWN_APPS -> {
                val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    try {
                        context.packageManager.canRequestPackageInstalls()
                    } catch (_: Throwable) {
                        false
                    }
                } else {
                    true
                }
                PermissionItemState(
                    id = id,
                    status = when {
                        Build.VERSION.SDK_INT < Build.VERSION_CODES.O -> PermissionStatus.NOT_REQUIRED
                        granted -> PermissionStatus.GRANTED
                        else -> PermissionStatus.PENDING
                    },
                    apiNote = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        "Unknown Sources (API 26+)"
                    } else {
                        "Legacy Security Settings (API 24–25)"
                    }
                )
            }
            PermissionId.BATTERY_OPTIMIZATION -> {
                val granted = try {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                } catch (_: Throwable) {
                    false
                }
                PermissionItemState(
                    id = id,
                    status = if (granted) PermissionStatus.GRANTED else PermissionStatus.PENDING,
                    apiNote = "Unrestricted Background (API 24+)"
                )
            }
            PermissionId.LOCATION -> {
                val perms = listOf(Manifest.permission.ACCESS_COARSE_LOCATION)
                val granted = hasAllRuntime(context, perms)
                PermissionItemState(
                    id = id,
                    status = when {
                        granted -> PermissionStatus.GRANTED
                        else -> PermissionStatus.OPTIONAL_PENDING
                    },
                    runtimePermissions = perms,
                    apiNote = "Optional Context (API 24+)"
                )
            }
        }
    }

    private fun hasAllRuntime(context: Context, permissions: List<String>): Boolean {
        if (permissions.isEmpty()) return true
        return permissions.all { perm ->
            ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun isAppAccessibilityEnabled(context: Context): Boolean {
        return try {
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return false
            val enabled = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            enabled.any { info ->
                info.resolveInfo?.serviceInfo?.packageName == context.packageName
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Opens the exact Android Settings page for a special permission, with cascading
     * try/catch fallbacks to App Details and then top-level Settings.
     */
    fun openSpecialPermissionSettings(context: Context, id: PermissionId) {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val candidates = buildList {
            when (id) {
                PermissionId.OVERLAY -> {
                    add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkgUri))
                    add(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                }
                PermissionId.ACCESSIBILITY -> {
                    add(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
                PermissionId.INSTALL_UNKNOWN_APPS -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri))
                        add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
                    } else {
                        add(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    }
                }
                PermissionId.BATTERY_OPTIMIZATION -> {
                    add(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkgUri))
                    add(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
                else -> {
                    add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
                }
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
            add(Intent(Settings.ACTION_SETTINGS))
        }

        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return
            } catch (_: Throwable) {
                // Continue to next safe fallback
            }
        }
    }

    /**
     * Opens App Info so users on Android 13+ (API 33+) can tap
     * "⋮ -> Allow restricted settings" for sideloaded APKs before enabling Accessibility.
     */
    fun openAppInfoSettings(context: Context) {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val intents = listOf(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri),
            Intent(Settings.ACTION_SETTINGS)
        )
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return
            } catch (_: Throwable) {
                // Try next fallback
            }
        }
    }
}
