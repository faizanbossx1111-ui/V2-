package com.vg.aistudio.feature.settings.permissions

import androidx.compose.runtime.Immutable

enum class PermissionId(
    val title: String,
    val description: String,
    val isSpecial: Boolean,
    val isOptional: Boolean = false
) {
    MICROPHONE(
        title = "Microphone / Audio Record",
        description = "Live voice chat, Jarvis wake-listening & speech input.",
        isSpecial = false
    ),
    CAMERA_MEDIA(
        title = "Camera & Media / Storage",
        description = "Attach photos, documents, logs & local model files (API-aware).",
        isSpecial = false
    ),
    NOTIFICATIONS(
        title = "Notifications",
        description = "Build completion alerts, background tasks & diagnostics (API 33+).",
        isSpecial = false
    ),
    OVERLAY(
        title = "Display Over Other Apps",
        description = "Floating quick-assistant bubble & live debug HUD overlay.",
        isSpecial = true
    ),
    ACCESSIBILITY(
        title = "Accessibility Service",
        description = "Optional automation & on-screen context assistant hooks.",
        isSpecial = true,
        isOptional = true
    ),
    INSTALL_UNKNOWN_APPS(
        title = "Install Unknown Apps",
        description = "Install locally built APKs generated in the Actions pipeline.",
        isSpecial = true
    ),
    BATTERY_OPTIMIZATION(
        title = "Battery Optimization (Unrestricted)",
        description = "Prevent background builds, SSE streams & terminal tasks from dropping.",
        isSpecial = true
    ),
    LOCATION(
        title = "Location (Optional)",
        description = "Only used for optional weather & local context tools.",
        isSpecial = false,
        isOptional = true
    )
}

enum class PermissionStatus(val label: String) {
    GRANTED("Granted"),
    PENDING("Pending"),
    OPTIONAL_PENDING("Optional"),
    NOT_REQUIRED("Auto-Granted")
}

@Immutable
data class PermissionItemState(
    val id: PermissionId,
    val status: PermissionStatus,
    val runtimePermissions: List<String> = emptyList(),
    val apiNote: String = ""
) {
    val isSatisfied: Boolean
        get() = status == PermissionStatus.GRANTED || status == PermissionStatus.NOT_REQUIRED
}
