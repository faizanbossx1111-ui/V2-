package com.vg.aistudio.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent

/**
 * Minimal, crash-safe AccessibilityService for VG AI Studio (API 24 through API 36+).
 * Declaring this exported service with BIND_ACCESSIBILITY_SERVICE ensures VG AI Studio
 * appears under Android Settings -> Accessibility -> Installed apps.
 */
class VgAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        runCatching {
            val currentInfo = serviceInfo ?: AccessibilityServiceInfo()
            currentInfo.eventTypes =
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_CLICKED
            currentInfo.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            currentInfo.notificationTimeout = 100L
            currentInfo.flags =
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            serviceInfo = currentInfo
            isConnected = true
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentional lightweight hook; user-approved context actions run on demand only.
    }

    override fun onInterrupt() {
        // Safe no-op on system interrupt.
    }

    override fun onDestroy() {
        isConnected = false
        super.onDestroy()
    }

    companion object {
        @Volatile
        var isConnected: Boolean = false
            private set
    }
}
