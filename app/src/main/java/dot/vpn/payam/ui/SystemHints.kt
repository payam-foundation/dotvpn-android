// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** True when Dot VPN is the always-on VPN app; null when the OS won't tell us. */
fun alwaysOnVpnStatus(ctx: Context): Boolean? {
    return try {
        val pkg = Settings.Secure.getString(ctx.contentResolver, "always_on_vpn_app")
        when {
            pkg == null -> null
            pkg.isEmpty() -> false
            else -> pkg == ctx.packageName
        }
    } catch (_: SecurityException) {
        null
    } catch (_: Exception) {
        null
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
