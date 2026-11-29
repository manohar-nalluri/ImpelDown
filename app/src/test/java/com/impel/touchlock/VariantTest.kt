package com.impel.touchlock

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The published APKs share one source tree; the ladder is defined only by which components the
 * build recipe keeps in the manifest. Settings must not offer a control for a component that is
 * not declared in this variant.
 */
class VariantTest {

    private val services = setOf(
        "com.impel.touchlock.BubbleService",
        "com.impel.touchlock.LockAccessibilityService"
    )
    private val receivers = setOf(
        "com.impel.touchlock.SleepTimerReceiver",
        "com.impel.touchlock.BootReceiver",
        "com.impel.touchlock.LockDeviceAdminReceiver"
    )

    @Test
    fun fullVariantOffersEveryControl() {
        assertTrue(Variant.showsAccessibility(services))
        assertTrue(Variant.showsDeviceAdmin(receivers))
    }

    @Test
    fun liteVariantHidesOnlyAccessibility() {
        assertFalse(Variant.showsAccessibility(services - Variant.ACCESSIBILITY_SERVICE))
        assertTrue(Variant.showsDeviceAdmin(receivers))
    }

    @Test
    fun minVariantHidesBothOptionalControls() {
        assertFalse(Variant.showsAccessibility(services - Variant.ACCESSIBILITY_SERVICE))
        assertFalse(Variant.showsDeviceAdmin(receivers - Variant.DEVICE_ADMIN_RECEIVER))
    }

    @Test
    fun packageNameFallbackKeepsFullControlsAndHidesVariantControls() {
        val full = "com.impel.touchlock"
        val lite = "com.impel.impeldown.lite"
        val min = "com.impel.impeldown.min"

        assertTrue(Variant.showsAccessibility(Variant.declaredServicesFallback(full)))
        assertTrue(Variant.showsDeviceAdmin(Variant.declaredReceiversFallback(full)))
        assertFalse(Variant.showsAccessibility(Variant.declaredServicesFallback(lite)))
        assertTrue(Variant.showsDeviceAdmin(Variant.declaredReceiversFallback(lite)))
        assertFalse(Variant.showsAccessibility(Variant.declaredServicesFallback(min)))
        assertFalse(Variant.showsDeviceAdmin(Variant.declaredReceiversFallback(min)))
    }
}
