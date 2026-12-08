// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dot.vpn.payam.AdInfo
import dot.vpn.payam.DotvpnService
import dot.vpn.payam.R
import dot.vpn.payam.RelayInfo
import dot.vpn.payam.Store
import dot.vpn.payam.VpnState
import dot.vpn.payam.catalogRelays
import dot.vpn.payam.findRelayInvite
import dot.vpn.payam.parseAds
import dot.vpn.payam.parseRelays
import dot.vpn.payam.privateRelays
import dot.vpn.payam.ui.theme.DotTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mobile.Mobile

private enum class RelaySheet { Public, Private }

@Composable
fun RelayScreen(store: Store) {
    val c = DotTheme.colors
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by DotvpnService.status.collectAsState()
    val connected = state as? VpnState.Connected
    var relays by remember { mutableStateOf<List<RelayInfo>>(emptyList()) }
    var relayAd by remember { mutableStateOf<AdInfo?>(null) }
    var sheet by remember { mutableStateOf<RelaySheet?>(null) }
    var draft by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    var qrMsg by remember { mutableStateOf<Int?>(null) }
    var copied by remember { mutableStateOf("") }

    suspend fun reload() {
        val cfg = store.config ?: return
        withContext(Dispatchers.IO) { runCatching { parseRelays(Mobile.relays(cfg)) }.getOrNull() }
            ?.let { relays = it }
    }

    fun add(raw: String = draft) {
        val v = findRelayInvite(raw) ?: raw.trim()
        if (v.isEmpty()) return
        scope.launch {
            val cfg = store.config ?: return@launch
            val next = withContext(Dispatchers.IO) { runCatching { Mobile.addRelay(cfg, v) }.getOrNull() }
            if (next == null) {
                invalid = true
                qrMsg = R.string.relay_bad
            } else {
                store.config = next
                draft = ""
                invalid = false
                qrMsg = null
                reload()
            }
        }
    }

    /** Returns false when the relay could not be removed server-side (list is restored). */
    suspend fun remove(id: String): Boolean {
        val prev = relays
        relays = relays.filter { it.id != id }
        val cfg = store.config
        if (cfg == null) {
            relays = prev
            return false
        }
        val next = withContext(Dispatchers.IO) { runCatching { Mobile.removeRelay(cfg, id) }.getOrNull() }
        if (next == null) {
            relays = prev
            return false
        }
        store.config = next
        reload()
        return true
    }

    suspend fun restore(r: RelayInfo) {
        val link = r.invite.ifBlank { r.id }
        if (link.isBlank()) return
        if (relays.none { it.id == r.id }) relays = relays + r
        val cfg = store.config ?: return
        val next = withContext(Dispatchers.IO) { runCatching { Mobile.addRelay(cfg, link) }.getOrNull() }
            ?: return
        store.config = next
        reload()
    }

    fun copy(r: RelayInfo) {
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", r.invite))
        copied = r.id
        scope.launch {
            delay(1500)
            if (copied == r.id) copied = ""
        }
    }

    LaunchedEffect(Unit) { reload() }

    LaunchedEffect(connected?.relayId, connected?.viaRelayActive) {
        relayAd = null
        val rid = connected?.relayId.orEmpty()
        if (connected?.viaRelayActive != true || rid.isEmpty()) return@LaunchedEffect
        val cfg = store.config ?: return@LaunchedEffect
        val ads = withContext(Dispatchers.IO) {
            runCatching { parseAds(Mobile.ads(cfg, "relay", rid)) }.getOrNull()
        } ?: return@LaunchedEffect
        val homeIssuer = store.homeAdIssuer
        val homeRelay = store.homeAdRelayId.orEmpty()
        relayAd = ads.firstOrNull { !(it.issuer == homeIssuer && rid == homeRelay) }
    }

    val catalog = remember(relays) { relays.catalogRelays() }
    val mine = remember(relays) { relays.privateRelays() }
    val sheetSnackbar = remember { SnackbarHostState() }
    val undoLabel = stringResource(R.string.action_undo)

    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ScreenHeading(R.drawable.ic_relay, R.string.relay_title)

            DotRow(onClick = { sheet = RelaySheet.Public }) {
                CountBadge(catalog.size)
                Text(stringResource(R.string.relay_ours), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                DotChevron()
            }
            DotRow(onClick = { sheet = RelaySheet.Private }) {
                CountBadge(mine.size)
                Text(stringResource(R.string.relay_private), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                DotChevron()
            }

            Text(stringResource(R.string.relay_paste), style = MaterialTheme.typography.bodyMedium, color = c.fgMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                DotField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        invalid = false
                        qrMsg = null
                    },
                    placeholder = "dvr://",
                    modifier = Modifier.weight(1f),
                    onDone = { add() },
                )
                DotOutlinedButton(stringResource(R.string.action_add), { add() }, enabled = draft.isNotBlank())
            }
            if (invalid || qrMsg != null) {
                Text(
                    stringResource(qrMsg ?: R.string.relay_bad),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.danger,
                )
            }

            DotRow(
                onClick = {
                    runCatching {
                        ctx.startActivity(
                            android.content.Intent(
                                android.content.Intent.ACTION_VIEW,
                                android.net.Uri.parse("https://dotvpn.org/relay"),
                            ),
                        )
                    }
                },
            ) {
                Icon(
                    painterResource(R.drawable.ic_relay),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = c.fg,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.relay_web_title),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                    )
                    Text(
                        stringResource(R.string.relay_web_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.fgMuted,
                        maxLines = 2,
                    )
                }
                DotChevron()
            }
        }

        relayAd?.let {
            AdBanner(
                it,
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 12.dp),
            )
        }
    }

    sheet?.let { which ->
        val isPrivate = which == RelaySheet.Private
        val list = if (isPrivate) mine else catalog
        DotSheet(
            title = stringResource(if (isPrivate) R.string.relay_private else R.string.relay_ours),
            onDismiss = { sheet = null },
        ) {
            Box {
                Column(
                    Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (list.isEmpty()) {
                        EmptyPanel(
                            title = stringResource(
                                if (isPrivate) R.string.relay_private_empty else R.string.relay_empty,
                            ),
                        )
                    } else {
                        list.forEach { r ->
                            key(r.id) {
                                if (isPrivate) {
                                    val label = r.name.ifEmpty { r.id }
                                    SwipeDeleteRow(
                                        onRemoved = {
                                            scope.launch {
                                                if (!remove(r.id)) return@launch
                                                val result = sheetSnackbar.showSnackbar(
                                                    message = ctx.getString(R.string.item_removed, label),
                                                    actionLabel = undoLabel,
                                                    duration = SnackbarDuration.Short,
                                                )
                                                if (result == SnackbarResult.ActionPerformed) {
                                                    restore(r)
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        RelayRow(
                                            r = r,
                                            isPrivate = true,
                                            copied = copied == r.id,
                                            onCopy = { copy(r) },
                                        )
                                    }
                                } else {
                                    DotCard(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
                                        RelayRow(
                                            r = r,
                                            isPrivate = false,
                                            copied = false,
                                            onCopy = {},
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                SnackbarHost(
                    hostState = sheetSnackbar,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(8.dp),
                )
            }
        }
    }
}

@Composable
private fun RelayRow(r: RelayInfo, isPrivate: Boolean, copied: Boolean, onCopy: () -> Unit) {
    val c = DotTheme.colors
    val ok = r.health == "ok"
    val badge = when {
        isPrivate -> stringResource(R.string.relay_label_private)
        r.tier != "system" -> stringResource(R.string.relay_label_donated)
        else -> null
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Flag(r.country)
        Text(
            r.name.ifEmpty { r.id },
            style = MaterialTheme.typography.bodyLarge,
            color = c.fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (badge != null) {
            StatusPill(badge, PillTone.Neutral)
        }
        StatusPill(
            stringResource(if (ok) R.string.relay_label_good else R.string.relay_label_failed),
            if (ok) PillTone.Ok else PillTone.Bad,
        )
        if (isPrivate && r.invite.isNotEmpty()) {
            Text(
                stringResource(if (copied) R.string.action_copied else R.string.action_copy),
                style = MaterialTheme.typography.labelLarge,
                color = c.fgMuted,
                modifier = Modifier
                    .clickable(onClick = onCopy)
                    .padding(start = 4.dp, top = 6.dp, bottom = 6.dp),
            )
        }
    }
}
