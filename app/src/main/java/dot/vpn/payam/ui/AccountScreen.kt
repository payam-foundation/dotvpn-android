// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dot.vpn.payam.AccountInfo
import dot.vpn.payam.BuildConfig
import dot.vpn.payam.R
import dot.vpn.payam.Store
import dot.vpn.payam.accountHasDetails
import dot.vpn.payam.daysUntil
import dot.vpn.payam.formatByteAmount
import dot.vpn.payam.formatQuotaPair
import dot.vpn.payam.isFreePlan
import dot.vpn.payam.parseAccount
import dot.vpn.payam.quotaUsedFraction
import dot.vpn.payam.ui.theme.DotTheme
import dot.vpn.payam.ui.theme.DotType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mobile.Mobile
import java.time.Instant

private const val PREMIUM_URL = "https://dotvpn.org/premium"

@Composable
fun AccountScreen(store: Store, onReplace: () -> Unit, onLogout: () -> Unit) {
    val c = DotTheme.colors
    val ctx = LocalContext.current
    val persian = ctx.resources.configuration.locales[0].language == "fa"
    var account by remember {
        mutableStateOf(store.accountCache?.let { runCatching { parseAccount(it) }.getOrNull() })
    }
    var refreshed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val cfg = store.config
        if (cfg == null) {
            store.accountCache = null
            account = AccountInfo()
            refreshed = true
            return@LaunchedEffect
        }
        val cached = store.accountCache?.let { runCatching { parseAccount(it) }.getOrNull() }
        if (cached != null && accountHasDetails(cached)) account = cached

        val result = withContext(Dispatchers.IO) {
            runCatching { Mobile.account(cfg) }
        }
        result.onSuccess { raw ->
            val parsed = parseAccount(raw)
            if (accountHasDetails(parsed)) {
                store.accountCache = raw
                account = parsed
            } else if (raw.trim() == "{}") {
                // Older control with no account payload — keep cache if we have one.
                if (account == null) account = AccountInfo()
            }
        }.onFailure { err ->
            if (err.message == "auth") {
                store.accountCache = null
                account = AccountInfo()
            } else if (account == null) {
                account = cached ?: AccountInfo()
            }
        }
        refreshed = true
    }

    val a = account ?: AccountInfo()
    val loaded = refreshed
    val hasAccount = accountHasDetails(a)
    val dash = "—"
    val showMeteredQuota = hasAccount && a.quotaLimit > 0
    val used = (a.quotaLimit - a.quotaRemaining).coerceAtLeast(0)
    val usageText = when {
        !hasAccount -> dash
        a.quotaLimit <= 0 -> stringResource(R.string.account_unlimited)
        else -> formatQuotaPair(used, a.quotaLimit, persian)
    }
    val remainingText = when {
        !hasAccount -> dash
        a.quotaLimit <= 0 -> stringResource(R.string.account_unlimited)
        else -> stringResource(R.string.account_remaining, formatByteAmount(a.quotaRemaining, persian))
    }
    val resetText = runCatching { Instant.parse(a.quotaReset).epochSecond }.getOrNull()
        ?.let { daysLeft(it) }
        ?.let { stringResource(R.string.account_reset_in, it) }
    val planName = a.packageName.trim().ifEmpty { dash }
    val planValue = when {
        a.expires > 0 && a.expires * 1000 < System.currentTimeMillis() ->
            "$planName · ${stringResource(R.string.account_ended)}"
        a.expires > 0 -> daysLeft(a.expires)?.let { "$planName · ${stringResource(R.string.account_ends_in, it)}" } ?: planName
        else -> planName
    }
    val devices = when {
        !hasAccount -> dash
        a.maxDevices > 0 -> stringResource(R.string.account_devices_of, a.devicesUsed, a.maxDevices)
        else -> "${a.devicesUsed}/∞"
    }
    val showUpgrade = hasAccount && isFreePlan(a.packageName)

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ScreenHeading(R.drawable.ic_account, R.string.account_title)

        if (a.disabled) {
            Text(stringResource(R.string.account_disabled), style = MaterialTheme.typography.bodyMedium, color = c.danger)
        }
        if (loaded && !hasAccount) {
            Text(stringResource(R.string.account_unavailable), style = MaterialTheme.typography.bodyMedium, color = c.fgMuted)
        }

        DotCard {
            AccountRow(stringResource(R.string.account_name), a.name.trim().ifEmpty { dash })
            DividerLine()
            AccountRow(stringResource(R.string.account_plan), planValue)
            DividerLine()
            if (showMeteredQuota) {
                UsageRow(
                    label = stringResource(R.string.account_usage),
                    value = usageText,
                    fraction = quotaUsedFraction(a.quotaRemaining, a.quotaLimit),
                )
                if (resetText != null) {
                    DividerLine()
                    AccountRow(stringResource(R.string.account_reset), resetText)
                }
            } else {
                AccountRow(stringResource(R.string.account_quota), remainingText)
            }
            DividerLine()
            AccountRow(stringResource(R.string.account_devices), devices)
        }

        if (showUpgrade) {
            DotButton(
                stringResource(R.string.account_upgrade),
                onClick = {
                    runCatching {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PREMIUM_URL)))
                    }
                },
                Modifier.fillMaxWidth(),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DotOutlinedButton(stringResource(R.string.account_logout), onLogout, Modifier.weight(1f))
            DotButton(stringResource(R.string.replace_account), onReplace, Modifier.weight(1f))
        }

        Text(
            stringResource(R.string.version_fmt, BuildConfig.VERSION_NAME),
            style = DotType.mono,
            color = c.fgMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AccountRow(label: String, value: String) {
    val c = DotTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = c.fgMuted, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = c.fg, textAlign = TextAlign.End)
    }
}

@Composable
private fun UsageRow(label: String, value: String, fraction: Float) {
    val c = DotTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = c.fgMuted, modifier = Modifier.weight(1f))
        QuotaRing(fraction = fraction, modifier = Modifier.size(28.dp))
        Text(value, style = MaterialTheme.typography.bodyLarge, color = c.fg, textAlign = TextAlign.End)
    }
}

@Composable
private fun QuotaRing(fraction: Float, modifier: Modifier = Modifier) {
    val c = DotTheme.colors
    val sweep = (fraction.coerceIn(0f, 1f) * 360f)
    Canvas(modifier) {
        val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        val pad = stroke.width / 2f
        val arcSize = Size(size.width - stroke.width, size.height - stroke.width)
        val topLeft = Offset(pad, pad)
        drawArc(
            color = c.border,
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = stroke,
        )
        if (sweep > 0f) {
            drawArc(
                color = c.fg,
                startAngle = -90f,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = stroke,
            )
        }
    }
}

/** Whole days remaining, rounded up like the desktop; zero once the moment has passed. */
private fun daysLeft(unixSec: Long): Int? = daysUntil(unixSec)?.let { if (it < 0) 0 else it + 1 }
