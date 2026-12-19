package dev.updraft.android

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * The root of trust (docs/NATIVE-APPS-SPEC.md 3.2). Phase A0: an empty service. It asks the OS for no events
 * (see res/xml/accessibility_service_config.xml) and reads and does nothing. State masks arrive in A7, actions in A8.
 */
class UpdraftAccessibilityService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit
}
