package com.prism.music

import android.os.Build
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.tryPerformAccessibilityChecks
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator

/**
 * Shared opt-in for automatic accessibility checks in Compose in-app tests (I93).
 *
 * Uses Compose's `ui-test-junit4-accessibility` (`enableAccessibilityChecks`, backed by Google's Accessibility Test
 * Framework [AccessibilityValidator], the same engine Espresso's `AccessibilityChecks` uses). Compose requires API 34+
 * for live accessibility checks, so calls on API 33 and below are a no-op rather than skipping the whole test.
 *
 * Opt in with one line: `compose.enablePrismAccessibilityChecks()`.
 * Once enabled, Compose runs the checks automatically on UI actions (`performClick`, `performTouchInput`, etc.); tests
 * that only inspect the screen can also call [checkPrismAccessibility] once the screen has settled.
 */
fun ComposeTestRule.enablePrismAccessibilityChecks(
    configure: (AccessibilityValidator) -> Unit = {},
) {
    if (Build.VERSION.SDK_INT < 34) return
    val validator = AccessibilityValidator().apply {
        setRunChecksFromRootView(true)
        setThrowExceptionFor(AccessibilityCheckResult.AccessibilityCheckResultType.ERROR)
        configure(this)
    }
    enableAccessibilityChecks(validator)
}

/** Runs the enabled accessibility checks once against the current root (no-op below API 34). */
fun ComposeTestRule.checkPrismAccessibility() {
    if (Build.VERSION.SDK_INT < 34) return
    onRoot().tryPerformAccessibilityChecks()
}
