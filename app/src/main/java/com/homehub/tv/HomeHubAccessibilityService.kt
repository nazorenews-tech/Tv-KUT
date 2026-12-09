package com.homehub.tv

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

class HomeHubAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}
