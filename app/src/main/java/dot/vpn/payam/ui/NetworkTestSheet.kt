// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dot.vpn.payam.DotvpnService
import dot.vpn.payam.R
import dot.vpn.payam.REPORT_ADDRESS
import dot.vpn.payam.Store
import dot.vpn.payam.VpnState
import dot.vpn.payam.hasMailApp
import dot.vpn.payam.reportIntent
import dot.vpn.payam.reportMail
import dot.vpn.payam.sweepReports
import dot.vpn.payam.ui.theme.DotTheme
import dot.vpn.payam.writeReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mobile.Mobile
import mobile.NetcheckStepListener
import mobile.Report
import org.json.JSONObject

private enum class NetPhase { Idle, Running, Done, Error }

private val stepKeys = listOf(
    "prepare" to R.string.netcheck_step_prepare,
    "meta" to R.string.netcheck_step_meta,
    "dns" to R.string.netcheck_step_dns,
    "control" to R.string.netcheck_step_control,
    "carriers" to R.string.netcheck_step_carriers,
    "destinations" to R.string.netcheck_step_destinations,
    "throughput" to R.string.netcheck_step_throughput,
    "finish" to R.string.netcheck_step_finish,
)

/**
 * Network test content inside Settings (navbar stays). Disconnects Dot VPN,
 * probes the ISP path, and offers email only when upload fails.
 */
@Composable
fun NetworkTestPage(store: Store) {
    val ctx = LocalContext.current
    val c = DotTheme.colors
    val scope = rememberCoroutineScope()
    val vpn by DotvpnService.status.collectAsState()

    var phase by remember { mutableStateOf(NetPhase.Idle) }
    var progress by remember { mutableFloatStateOf(0f) }
    var stepIdx by remember { mutableIntStateOf(0) }
    var err by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<Report?>(null) }
    var uploaded by remember { mutableStateOf(false) }
    val configured = !store.config.isNullOrBlank()
    val animProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(280),
        label = "netcheck-progress",
    )

    val sent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        sweepReports(ctx)
    }

    // Nudge the bar within the current real step only — never invent ahead.
    LaunchedEffect(phase, stepIdx) {
        if (phase != NetPhase.Running) return@LaunchedEffect
        while (isActive && phase == NetPhase.Running) {
            delay(900)
            val ceiling = ((stepIdx + 0.85f) / stepKeys.size).coerceAtMost(0.96f)
            if (progress < ceiling) progress = (progress + 0.015f).coerceAtMost(ceiling)
        }
    }

    fun markStep(name: String, status: String) {
        val idx = stepKeys.indexOfFirst { it.first == name }
        if (idx < 0) return
        // Only move forward so out-of-order callbacks cannot rewind the list.
        if (idx >= stepIdx) stepIdx = idx
        val base = (stepIdx + if (status == "running") 0.25f else 0.9f) / stepKeys.size
        progress = base.coerceIn(progress, 0.96f)
    }

    fun email(r: Report) {
        if (!hasMailApp(ctx)) {
            err = ctx.getString(R.string.report_no_mail, REPORT_ADDRESS)
            phase = NetPhase.Error
            return
        }
        val uri = writeReport(ctx, r.id, r.blob)
        try {
            sent.launch(reportIntent(ctx, reportMail(r.id, r.armor), uri))
        } catch (_: ActivityNotFoundException) {
            err = ctx.getString(R.string.report_no_mail, REPORT_ADDRESS)
            phase = NetPhase.Error
        }
    }

    fun run() {
        if (!configured) {
            err = ctx.getString(R.string.netcheck_need_invite)
            phase = NetPhase.Error
            return
        }
        if (alwaysOnVpnLive(ctx)) {
            err = ctx.getString(R.string.netcheck_always_on)
            phase = NetPhase.Error
            return
        }
        val cfg = store.config ?: return
        phase = NetPhase.Running
        err = null
        done = null
        uploaded = false
        progress = 0.06f
        stepIdx = 0
        scope.launch {
            val prep = runCatching {
                withContext(Dispatchers.IO) {
                    if (vpn is VpnState.Connecting || vpn is VpnState.Connected) {
                        DotvpnService.stop(ctx)
                        val deadline = System.currentTimeMillis() + 12_000
                        while (System.currentTimeMillis() < deadline) {
                            val s = DotvpnService.status.value
                            if (s is VpnState.Off || s is VpnState.Failed) break
                            delay(120)
                        }
                    }
                    if (DotvpnService.status.value is VpnState.Connecting ||
                        DotvpnService.status.value is VpnState.Connected
                    ) {
                        error(ctx.getString(R.string.netcheck_disconnect))
                    }
                    if (alwaysOnVpnLive(ctx)) {
                        error(ctx.getString(R.string.netcheck_always_on))
                    }
                }
            }
            if (prep.isFailure) {
                err = prep.exceptionOrNull()?.message ?: "failed"
                phase = NetPhase.Error
                return@launch
            }
            // Stay on prepare until Go reports the first real step — avoids a
            // jump from prepare straight to control when early checks are fast.
            markStep("prepare", "ok")
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    Mobile.runNetcheck(
                        cfg,
                        store.dataDir,
                        "",
                        object : NetcheckStepListener {
                            override fun onStep(json: String?) {
                                val o = runCatching { JSONObject(json ?: return) }.getOrNull() ?: return
                                scope.launch { markStep(o.optString("name"), o.optString("status")) }
                            }
                        },
                    )
                }
            }
            result.onSuccess { r ->
                progress = 1f
                stepIdx = stepKeys.lastIndex
                done = r
                uploaded = r.uploaded
                phase = NetPhase.Done
            }.onFailure { e ->
                err = e.message ?: "failed"
                phase = NetPhase.Error
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ScreenHeading(R.drawable.ic_settings, R.string.netcheck_title)
        Text(
            stringResource(R.string.netcheck_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = c.fgMuted,
        )
        Text(
            stringResource(R.string.netcheck_privacy),
            style = MaterialTheme.typography.bodySmall,
            color = c.fgMuted,
        )

        AnimatedContent(
            targetState = phase,
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
            label = "netcheck-phase",
        ) { p ->
            when (p) {
                NetPhase.Idle -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DotButton(
                        text = stringResource(R.string.netcheck_run),
                        onClick = { run() },
                        enabled = configured,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!configured) {
                        Text(
                            stringResource(R.string.netcheck_need_invite),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.danger,
                        )
                    }
                }
                NetPhase.Running -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    ProbeScan()
                    ProgressTrack(progress = animProgress)
                    Text(
                        stringResource(stepKeys[stepIdx.coerceIn(stepKeys.indices)].second),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        color = c.fg,
                    )
                    stepKeys.forEachIndexed { i, (_, label) ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(if (i == stepIdx) 7.dp else 6.dp)
                                    .clip(CircleShape)
                                    .background(if (i <= stepIdx) c.fg else c.off),
                            )
                            Text(
                                stringResource(label),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (i <= stepIdx) c.fg else c.fgMuted,
                                fontWeight = if (i == stepIdx) FontWeight.Medium else FontWeight.Normal,
                            )
                        }
                    }
                }
                NetPhase.Done -> Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    DotCard(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp)) {
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            HopMark(
                                HopState.Connected,
                                stringResource(R.string.netcheck_done_short),
                                size = 64.dp,
                            )
                            Text(
                                stringResource(R.string.netcheck_done_short),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = c.fg,
                            )
                            Text(
                                stringResource(R.string.netcheck_thanks),
                                style = MaterialTheme.typography.bodyMedium,
                                color = c.fgMuted,
                            )
                        }
                    }
                    if (!uploaded) {
                        Text(
                            stringResource(R.string.netcheck_upload_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.fgMuted,
                        )
                        DotButton(
                            text = stringResource(R.string.netcheck_email),
                            onClick = { done?.let { email(it) } },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    DotOutlinedButton(
                        text = stringResource(R.string.netcheck_run_again),
                        onClick = {
                            phase = NetPhase.Idle
                            done = null
                            err = null
                            progress = 0f
                            stepIdx = 0
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                NetPhase.Error -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, c.danger.copy(alpha = 0.35f), DotRadius)
                            .clip(DotRadius)
                            .background(c.danger.copy(alpha = 0.06f))
                            .padding(16.dp),
                    ) {
                        Text(err.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = c.danger)
                    }
                    if (alwaysOnVpnLive(ctx)) {
                        DotOutlinedButton(
                            text = stringResource(R.string.netcheck_open_vpn_settings),
                            onClick = {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(Settings.ACTION_VPN_SETTINGS)
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    DotButton(
                        text = stringResource(R.string.netcheck_run),
                        onClick = {
                            phase = NetPhase.Idle
                            err = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun ProbeScan() {
    val c = DotTheme.colors
    val spin = rememberInfiniteTransition(label = "probe-scan")
    Row(
        Modifier.fillMaxWidth().height(36.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        repeat(7) { i ->
            val wave by spin.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(1350, delayMillis = i * 110, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "tick-$i",
            )
            val h = when {
                wave < 0.18f -> 0.22f + wave / 0.18f * 0.63f
                wave < 0.36f -> 0.85f + (wave - 0.18f) / 0.18f * 0.15f
                wave < 0.58f -> 1f - (wave - 0.36f) / 0.22f * 0.55f
                else -> 0.45f - (wave - 0.58f) / 0.42f * 0.23f
            }.coerceIn(0.2f, 1f)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .height((36.dp * h))
                    .clip(CircleShape)
                    .background(
                        when {
                            wave in 0.12f..0.4f -> c.fg
                            wave in 0.4f..0.62f -> c.fgMuted
                            else -> c.off
                        },
                    ),
            )
        }
    }
}

@Composable
private fun ProgressTrack(progress: Float) {
    val c = DotTheme.colors
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(CircleShape)
            .background(c.border),
    ) {
        val w = maxWidth * progress.coerceIn(0.04f, 1f)
        Box(
            Modifier
                .height(4.dp)
                .width(w)
                .clip(CircleShape)
                .background(c.fg),
        )
    }
}
