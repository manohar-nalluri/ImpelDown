package com.impel.touchlock

/**
 * The three published APKs are built from one source tree. The capability ladder is defined only
 * by which components the temporary build recipe keeps in the manifest, so the settings screen
 * must derive its controls from the components actually declared in this package.
 */
object Variant {

    const val ACCESSIBILITY_SERVICE = "com.impel.touchlock.LockAccessibilityService"
    const val DEVICE_ADMIN_RECEIVER = "com.impel.touchlock.LockDeviceAdminReceiver"

    /** Lite and min drop the accessibility service. */
    fun showsAccessibility(declaredServices: Set<String>): Boolean =
        ACCESSIBILITY_SERVICE in declaredServices

    /** Min drops the device admin receiver too. */
    fun showsDeviceAdmin(declaredReceivers: Set<String>): Boolean =
        DEVICE_ADMIN_RECEIVER in declaredReceivers

    /**
     * Fallback for a failed PackageManager query. The published application IDs are part of the
     * ladder, so use them to keep full's real controls visible without inventing controls on
     * lite/min.
     */
    fun declaredServicesFallback(packageName: String): Set<String> =
        if (packageName.endsWith(".lite") || packageName.endsWith(".min")) emptySet()
        else setOf(ACCESSIBILITY_SERVICE)

    fun declaredReceiversFallback(packageName: String): Set<String> =
        if (packageName.endsWith(".min")) emptySet()
        else setOf(DEVICE_ADMIN_RECEIVER)
}
