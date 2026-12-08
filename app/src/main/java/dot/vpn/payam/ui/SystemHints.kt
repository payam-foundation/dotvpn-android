// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.VpnManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dot.vpn.payam.DotvpnService
import dot.vpn.payam.Store

/**
 * True when Dot VPN is the system Always-on VPN app (the kill-switch path).
 * Null only when we have never been able to sample the flag.
 *
 * Modern Android hides Settings.Secure.ALWAYS_ON_VPN_APP from third-party apps.
 * The reliable signal is [VpnService.isAlwaysOn], cached after each sample.
 */
fun alwaysOnVpnStatus(ctx: Context): Boolean? {
    // True from the live service is authoritative; false only after Connected.
    DotvpnService.alwaysOnFromService()?.let { live ->
        Store(ctx).alwaysOnCached = live
        return live
    }
    if (DotvpnService.alwaysOn.value == true) return true
    Store(ctx).alwaysOnCached?.let { return it }

    val fromSecure = secureAlwaysOn(ctx)
    if (fromSecure != null) {
        Store(ctx).alwaysOnCached = fromSecure
        return fromSecure
    }

    val fromVm = vpnManagerPackage(ctx)
    if (!fromVm.isNullOrEmpty()) {
        val on = fromVm == ctx.packageName
        Store(ctx).alwaysOnCached = on
        return on
    }
    return DotvpnService.alwaysOn.value
}

/**
 * API 33+ package from VpnManager, or null when unavailable.
 * Empty string means the OS reports no Always-on VPN.
 */
private fun vpnManagerPackage(ctx: Context): String? {
    if (Build.VERSION.SDK_INT < 33) return null
    return try {
        val vm = ctx.getSystemService(VpnManager::class.java) ?: return null
        val m = vm.javaClass.getMethod("getAlwaysOnVpnPackage")
        (m.invoke(vm) as? String).orEmpty()
    } catch (_: Exception) {
        null
    }
}

private fun vpnManagerLockdown(ctx: Context): Boolean? {
    if (Build.VERSION.SDK_INT < 33) return null
    return try {
        val vm = ctx.getSystemService(VpnManager::class.java) ?: return null
        val m = vm.javaClass.getMethod("isAlwaysOnVpnLockdownEnabled")
        m.invoke(vm) as? Boolean
    } catch (_: Exception) {
        null
    }
}

private fun secureAlwaysOn(ctx: Context): Boolean? {
    val key = "always_on_vpn_app"
    val pkg = readSecureString(ctx, key) ?: return null
    return if (pkg.isEmpty()) false else pkg == ctx.packageName
}

/** Best-effort Secure read; some OEMs redact getString for third-party apps. */
private fun readSecureString(ctx: Context, key: String): String? {
    try {
        val direct = Settings.Secure.getString(ctx.contentResolver, key)
        if (direct != null) return direct
    } catch (_: Exception) {
        // fall through
    }
    // getStringForUser (hidden) sometimes still returns the value.
    return try {
        val uid = android.os.Process.myUid() / 100_000
        val m = Settings.Secure::class.java.getMethod(
            "getStringForUser",
            android.content.ContentResolver::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
        )
        m.invoke(null, ctx.contentResolver, key, uid) as? String
    } catch (_: Exception) {
        null
    }
}

/** True when Always-on lockdown ("Block connections without VPN") is on for our app. */
fun alwaysOnLockdown(ctx: Context): Boolean {
    if (alwaysOnVpnStatus(ctx) != true) return false
    vpnManagerLockdown(ctx)?.let { return it }
    return try {
        Settings.Secure.getInt(ctx.contentResolver, "always_on_vpn_lockdown", 0) == 1
    } catch (_: Exception) {
        false
    }
}

fun batteryUnrestricted(ctx: Context): Boolean {
    val pm = ctx.getSystemService(PowerManager::class.java) ?: return true
    return pm.isIgnoringBatteryOptimizations(ctx.packageName)
}

fun notificationsNeedPrompt(ctx: Context): Boolean {
    if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return true
    if (Build.VERSION.SDK_INT >= 33) {
        val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) return true
    }
    return false
}
