// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam.ui

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dot.vpn.payam.BypassEntry
import dot.vpn.payam.ClientSettings
import dot.vpn.payam.DNS_PRESETS
import dot.vpn.payam.DotvpnService
import dot.vpn.payam.LangPref
import dot.vpn.payam.R
import dot.vpn.payam.SELECTABLE_CARRIERS
import dot.vpn.payam.Store
import dot.vpn.payam.ThemePref
import dot.vpn.payam.VpnState
import dot.vpn.payam.InvitePayload
import dot.vpn.payam.carrierEnabled
import dot.vpn.payam.classifyInvitePayload
import dot.vpn.payam.parseEntries
import dot.vpn.payam.parseEntry
import dot.vpn.payam.parseRelays
import dot.vpn.payam.parseSettings
import dot.vpn.payam.settingsPatch
import dot.vpn.payam.toggleCarrier
import dot.vpn.payam.ui.theme.DotTheme
import dot.vpn.payam.ui.theme.DotType
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mobile.Mobile

private enum class SettingsTab(val label: Int) {
    App(R.string.settings_app),
    Connection(R.string.settings_connection),
    Dns(R.string.settings_dns_page),
    Bypass(R.string.settings_bypass),
    Apps(R.string.settings_apps),
}

/**
 * Theme, language and crash-reporting choices are saved to [store] here, then reported through
 * [onTheme], [onLang] and [onCrashReporting] so the host can restyle, relocalize or start Sentry.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    store: Store,
    onTheme: (ThemePref) -> Unit,
    onLang: (LangPref) -> Unit,
    onCrashReporting: (Boolean) -> Unit,
    onInvite: (String?) -> Unit = {},
    onRelay: (String) -> Unit = {},
    onOverlayBack: ((() -> Unit)?) -> Unit = {},
) {
    val ctx = LocalContext.current
    val c = DotTheme.colors
    val scope = rememberCoroutineScope()
    val lock = remember { Mutex() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var settings by remember { mutableStateOf(ClientSettings()) }
    var theme by remember { mutableStateOf(store.themePref) }
    var lang by remember { mutableStateOf(store.langPref) }
    var crashOn by remember { mutableStateOf(store.crashReporting) }
    var reportOpen by remember { mutableStateOf(false) }
    var netcheckOpen by remember { mutableStateOf(false) }
    var dnsDraft by remember { mutableStateOf("") }
    var bypassDraft by remember { mutableStateOf("") }
    var bypassQuery by remember { mutableStateOf("") }
    var bypassErr by remember { mutableStateOf<Int?>(null) }
    var bypassMsg by remember { mutableStateOf<Int?>(null) }
    var clearBypassOpen by remember { mutableStateOf(false) }
    var alwaysOn by remember { mutableStateOf<Boolean?>(null) }
    var batteryOk by remember { mutableStateOf(true) }
    var needNotif by remember { mutableStateOf(false) }
    val vpn by DotvpnService.status.collectAsState()
    var pending by remember { mutableStateOf(false) }
    // After the user opens system VPN settings from Kill switch, treat Always-on as on.
    // Platforms hide Secure.ALWAYS_ON_VPN_APP and often report isAlwaysOn=false even when
    // the toggles are enabled; the system-started-service path covers cold starts.
    var killSwitchSettingsOpened by remember { mutableStateOf(false) }

    fun refreshSystemHints() {
        DotvpnService.refreshAlwaysOn(ctx)
        // Returning from system VPN settings: re-sample only. Do not force sticky
        // true — the user may have left Always-on off.
        if (killSwitchSettingsOpened) killSwitchSettingsOpened = false
        alwaysOn = alwaysOnVpnStatus(ctx)
        batteryOk = batteryUnrestricted(ctx)
        needNotif = notificationsNeedPrompt(ctx)
    }

    val alwaysOnFlow by DotvpnService.alwaysOn.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) refreshSystemHints()
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    LaunchedEffect(Unit) { refreshSystemHints() }
    LaunchedEffect(alwaysOnFlow, vpn) {
        alwaysOn = alwaysOnVpnStatus(ctx)
    }

    DisposableEffect(netcheckOpen) {
        if (netcheckOpen) onOverlayBack { netcheckOpen = false } else onOverlayBack(null)
        onDispose { onOverlayBack(null) }
    }
    BackHandler(enabled = netcheckOpen) { netcheckOpen = false }

    fun markPending() {
        if (vpn !is VpnState.Off) pending = true
    }
    LaunchedEffect(vpn) {
        if (vpn is VpnState.Off || vpn is VpnState.Connecting) pending = false
    }

    suspend fun persistSync(patch: String): Boolean = lock.withLock {
        val cfg = store.config ?: return@withLock false
        val applied = withContext(Dispatchers.IO) {
            runCatching {
                val next = Mobile.applySettings(cfg, patch)
                next to parseSettings(Mobile.settings(next))
            }.getOrNull()
        } ?: return@withLock false
        store.config = applied.first
        settings = applied.second
        markPending()
        true
    }

    fun persist(patch: String) {
        scope.launch { persistSync(patch) }
    }

    fun addBypass() {
        val parsed = parseEntries(bypassDraft)
        if (parsed.ok.isEmpty()) {
            bypassErr = R.string.routing_invalid
            return
        }
        bypassErr = if (parsed.bad.isNotEmpty()) R.string.routing_partial else null
        bypassDraft = parsed.bad.joinToString("\n")
        val domains = settings.directDomains.toMutableSet()
        val cidrs = settings.directCidrs.toMutableSet()
        parsed.ok.forEach {
            when (it) {
                is BypassEntry.Domain -> domains.add(it.value)
                is BypassEntry.Cidr -> cidrs.add(it.value)
            }
        }
        persist(settingsPatch(directDomains = domains.toList(), directCidrs = cidrs.toList()))
    }

    suspend fun removeBypass(v: String): Boolean {
        val prev = settings
        val domains = settings.directDomains.filter { it != v }
        val cidrs = settings.directCidrs.filter { it != v }
        settings = settings.copy(directDomains = domains, directCidrs = cidrs)
        if (!persistSync(settingsPatch(directDomains = domains, directCidrs = cidrs))) {
            settings = prev
            return false
        }
        return true
    }

    suspend fun restoreBypass(v: String) {
        val domains = settings.directDomains.toMutableList()
        val cidrs = settings.directCidrs.toMutableList()
        when (parseEntry(v)) {
            is BypassEntry.Cidr -> if (v !in cidrs) cidrs.add(v)
            else -> if (v !in domains) domains.add(v)
        }
        settings = settings.copy(directDomains = domains, directCidrs = cidrs)
        persistSync(settingsPatch(directDomains = domains, directCidrs = cidrs))
    }

    fun applyDns() {
        val v = dnsDraft.trim()
        if (v.isNotEmpty()) persist(settingsPatch(dnsPreset = "custom", dns = v))
    }

    suspend fun handleQr(raw: String?) {
        bypassMsg = null
        when (val payload = classifyInvitePayload(raw)) {
            is InvitePayload.Account -> onInvite(payload.uri)
            is InvitePayload.Relay -> {
                val relay = payload.uri
                val cfg = store.config
                val existing = if (cfg != null) {
                    withContext(Dispatchers.IO) {
                        runCatching { parseRelays(Mobile.relays(cfg)) }.getOrNull().orEmpty()
                    }
                } else {
                    emptyList()
                }
                val id = relay.removePrefix("dvr://")
                val dup = existing.any { it.invite == relay || it.id == id || it.invite.endsWith(id) }
                if (dup) {
                    bypassMsg = R.string.relay_already
                } else {
                    onRelay(relay)
                }
            }
            InvitePayload.Unrecognized -> if (!raw.isNullOrBlank()) bypassMsg = R.string.qr_unrecognized
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch { handleQr(readQrPayload(ctx, uri)) }
    }

    LaunchedEffect(Unit) {
        val cfg = store.config ?: return@LaunchedEffect
        withContext(Dispatchers.IO) { runCatching { parseSettings(Mobile.settings(cfg)) }.getOrNull() }
            ?.let { settings = it }
    }
    LaunchedEffect(settings.dns) { dnsDraft = settings.dns }

    val bypassEntries = settings.directDomains + settings.directCidrs
    val filteredBypass = remember(bypassEntries, bypassQuery) {
        val q = bypassQuery.trim().lowercase()
        if (q.isEmpty()) bypassEntries else bypassEntries.filter { it.lowercase().contains(q) }
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val undoLabel = stringResource(R.string.action_undo)

    if (netcheckOpen) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            NetworkTestPage(store = store)
        }
        return
    }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ScreenHeading(R.drawable.ic_settings, R.string.settings_title)

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SettingsTab.entries.forEachIndexed { i, t ->
                val on = i == tab
                Text(
                    stringResource(t.label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (on) c.fg else c.fgMuted,
                    modifier = Modifier
                        .border(1.dp, if (on) c.fg else c.border, DotPill)
                        .clip(DotPill)
                        .background(if (on) c.surface2 else c.bg)
                        .clickable(role = Role.Tab) { tab = i }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        when (SettingsTab.entries[tab]) {
            SettingsTab.Apps -> AppsSettingsPanel(store, ::markPending, Modifier.weight(1f))

            else -> Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                when (SettingsTab.entries[tab]) {
                    SettingsTab.App -> {
                        DotCard {
                            Text(stringResource(R.string.settings_theme), style = MaterialTheme.typography.bodyLarge)
                            Segmented(
                                options = listOf(
                                    stringResource(R.string.theme_system),
                                    stringResource(R.string.theme_light),
                                    stringResource(R.string.theme_dark),
                                ),
                                selected = ThemePref.entries.indexOf(theme),
                                onSelect = { i ->
                                    val v = ThemePref.entries[i]
                                    theme = v
                                    store.themePref = v
                                    onTheme(v)
                                },
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        DotCard {
                            Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.bodyLarge)
                            val systemLabel = stringResource(R.string.lang_system_fmt, deviceLanguageLabel())
                            val enLabel = stringResource(R.string.lang_en)
                            val faLabel = stringResource(R.string.lang_fa)
                            val langValue = when (lang) {
                                LangPref.SYSTEM -> systemLabel
                                LangPref.EN -> enLabel
                                LangPref.FA -> faLabel
                            }
                            DotDropdown(
                                value = langValue,
                                options = listOf(
                                    systemLabel to {
                                        lang = LangPref.SYSTEM
                                        store.langPref = LangPref.SYSTEM
                                        onLang(LangPref.SYSTEM)
                                    },
                                    enLabel to {
                                        lang = LangPref.EN
                                        store.langPref = LangPref.EN
                                        onLang(LangPref.EN)
                                    },
                                    faLabel to {
                                        lang = LangPref.FA
                                        store.langPref = LangPref.FA
                                        onLang(LangPref.FA)
                                    },
                                ),
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                        DotCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
                            SettingToggleRow(
                                title = stringResource(R.string.crash_reporting),
                                hint = stringResource(R.string.crash_reporting_hint),
                                checked = crashOn,
                                onCheckedChange = { on ->
                                    crashOn = on
                                    store.crashReporting = on
                                    onCrashReporting(on)
                                },
                            )
                        }

                        DotCard {
                            Text(stringResource(R.string.settings_scan_qr), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(R.string.settings_scan_qr_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.fgMuted,
                                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                DotOutlinedButton(
                                    stringResource(R.string.scan_qr),
                                    onClick = {
                                        GmsBarcodeScanning.getClient(ctx).startScan()
                                            .addOnSuccessListener { barcode ->
                                                scope.launch { handleQr(barcode.rawValue) }
                                            }
                                    },
                                    Modifier.weight(1f),
                                )
                                DotOutlinedButton(
                                    stringResource(R.string.settings_scan_gallery),
                                    onClick = {
                                        gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                    },
                                    Modifier.weight(1f),
                                )
                            }
                            bypassMsg?.let {
                                Text(
                                    stringResource(it),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (it == R.string.relay_already || it == R.string.qr_unrecognized) c.danger else c.fgMuted,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }

                        val killStatus = when (alwaysOn) {
                            true -> stringResource(R.string.always_on_status_on)
                            false -> stringResource(R.string.always_on_status_off)
                            null -> null
                        }
                        LinkRow(
                            title = stringResource(R.string.kill_switch),
                            status = killStatus,
                            hint = stringResource(R.string.kill_switch_hint),
                        ) {
                            killSwitchSettingsOpened = true
                            open(ctx, Intent(Settings.ACTION_VPN_SETTINGS))
                        }
                        LinkRow(
                            title = stringResource(R.string.battery_opt),
                            status = stringResource(
                                if (batteryOk) R.string.battery_opt_status_ok else R.string.battery_opt_status_restricted,
                            ),
                            hint = stringResource(
                                if (batteryOk) R.string.battery_opt_hint_ok else R.string.battery_opt_hint,
                            ),
                        ) {
                            // Request dialog only helps when still restricted; once unrestricted
                            // it no-ops, so open the system list so the user can turn it back on.
                            if (batteryOk) {
                                open(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            } else {
                                val req = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                                    .setData(Uri.parse("package:${ctx.packageName}"))
                                if (!open(ctx, req)) {
                                    open(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                }
                            }
                        }
                        if (needNotif) {
                            LinkRow(stringResource(R.string.notifications_perm), stringResource(R.string.notifications_perm_hint)) {
                                open(
                                    ctx,
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName),
                                )
                            }
                        }
                        LinkRow(stringResource(R.string.netcheck_title), stringResource(R.string.netcheck_entry_hint)) {
                            netcheckOpen = true
                        }
                        LinkRow(stringResource(R.string.report_title), stringResource(R.string.report_entry_hint)) {
                            reportOpen = true
                        }
                    }

                    SettingsTab.Connection -> {
                        DotCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
                            SettingToggleRow(
                                title = stringResource(R.string.settings_use_relays),
                                hint = stringResource(R.string.settings_use_relays_hint),
                                checked = settings.useRelays,
                                onCheckedChange = {
                                    settings = settings.copy(useRelays = it)
                                    persist(settingsPatch(useRelays = it))
                                },
                            )
                        }
                        DotCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
                            SettingToggleRow(
                                title = stringResource(R.string.settings_shaping),
                                hint = stringResource(R.string.settings_shaping_hint),
                                checked = settings.shaping,
                                enabled = settings.useRelays,
                                onCheckedChange = {
                                    settings = settings.copy(shaping = it)
                                    persist(settingsPatch(shaping = it))
                                },
                            )
                        }
                        DotCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
                            SettingToggleRow(
                                title = stringResource(R.string.settings_fragment),
                                hint = stringResource(R.string.settings_fragment_hint),
                                checked = settings.fragment,
                                onCheckedChange = {
                                    settings = settings.copy(fragment = it)
                                    persist(settingsPatch(fragment = it))
                                },
                            )
                        }
                        DotCard {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(stringResource(R.string.settings_carriers), style = MaterialTheme.typography.labelLarge)
                                    Text(
                                        stringResource(R.string.settings_carriers_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = c.fgMuted,
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    SELECTABLE_CARRIERS.forEach { kind ->
                                        ProtocolChip(
                                            label = kind,
                                            selected = carrierEnabled(settings.carriers, kind),
                                            onClick = {
                                                val next = toggleCarrier(settings.carriers, kind)
                                                settings = settings.copy(carriers = next)
                                                persist(settingsPatch(carriers = next))
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    SettingsTab.Dns -> {
                        DotCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)) {
                            Text(stringResource(R.string.settings_dns_preset), style = MaterialTheme.typography.bodyLarge)
                            DotDropdown(
                                value = dnsLabel(settings.dnsPreset),
                                options = DNS_PRESETS.map { p ->
                                    dnsLabel(p) to {
                                        val custom = if (p == "custom") dnsDraft.ifBlank { settings.dns } else null
                                        settings = settings.copy(dnsPreset = p)
                                        persist(settingsPatch(dnsPreset = p, dns = custom))
                                    }
                                },
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            if (settings.dnsPreset == "custom") {
                                Row(
                                    Modifier
                                        .padding(top = 12.dp)
                                        .fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    DotField(
                                        value = dnsDraft,
                                        onValueChange = { dnsDraft = it },
                                        placeholder = stringResource(R.string.dns_custom_hint),
                                        modifier = Modifier.weight(1f),
                                        onDone = ::applyDns,
                                    )
                                    DotOutlinedButton(
                                        stringResource(R.string.done),
                                        ::applyDns,
                                        enabled = dnsDraft.isNotBlank(),
                                    )
                                }
                            }
                            DividerLine(
                                Modifier.padding(
                                    top = if (settings.dnsPreset == "custom") 28.dp else 12.dp,
                                ),
                            )
                            SettingToggleRow(
                                title = stringResource(R.string.settings_doh),
                                hint = stringResource(R.string.settings_doh_hint),
                                checked = settings.doh,
                                onCheckedChange = {
                                    settings = settings.copy(doh = it)
                                    persist(settingsPatch(doh = it))
                                },
                            )
                        }
                    }

                    SettingsTab.Bypass -> {
                        DotCard {
                            Text(stringResource(R.string.routing_title), style = MaterialTheme.typography.titleMedium)
                            Text(
                                stringResource(R.string.routing_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.fgMuted,
                                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                            )
                            Text(stringResource(R.string.routing_add), style = MaterialTheme.typography.labelLarge)
                            DotField(
                                value = bypassDraft,
                                onValueChange = { bypassDraft = it },
                                placeholder = stringResource(R.string.routing_placeholder),
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                singleLine = false,
                                minLines = 2,
                            )
                            DotButton(
                                stringResource(R.string.action_add),
                                ::addBypass,
                                Modifier.fillMaxWidth().padding(top = 12.dp),
                                enabled = bypassDraft.isNotBlank(),
                            )
                            bypassErr?.let {
                                Text(
                                    stringResource(it),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = c.danger,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }

                        if (bypassEntries.isEmpty()) {
                            DotCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 20.dp)) {
                                Text(
                                    stringResource(R.string.routing_empty),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = c.fgMuted,
                                )
                            }
                        } else {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.routing_list_title),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                TextButton(onClick = { clearBypassOpen = true }) {
                                    Text(stringResource(R.string.routing_clear_all))
                                }
                            }
                            DotTextField(
                                value = bypassQuery,
                                onValueChange = { bypassQuery = it },
                                placeholder = stringResource(R.string.routing_search),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                filteredBypass.forEach { v ->
                                    key(v) {
                                        SwipeDeleteRow(
                                            onRemoved = {
                                                scope.launch {
                                                    if (!removeBypass(v)) return@launch
                                                    val result = snackbarHostState.showSnackbar(
                                                        message = ctx.getString(R.string.item_removed, v),
                                                        actionLabel = undoLabel,
                                                        duration = SnackbarDuration.Short,
                                                    )
                                                    if (result == SnackbarResult.ActionPerformed) {
                                                        restoreBypass(v)
                                                    }
                                                }
                                            },
                                        ) {
                                            Text(
                                                v,
                                                style = DotType.mono,
                                                color = c.fg,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.fillMaxWidth(),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    SettingsTab.Apps -> Unit
                }
            }
        }


        if (pending) {
            DotCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                Text(stringResource(R.string.settings_apply_next), style = MaterialTheme.typography.bodyMedium, color = c.fgMuted)
            }
        }
    }
    SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(16.dp),
    )
    }

    if (reportOpen) ReportSheet(onDismiss = { reportOpen = false })

    if (clearBypassOpen) {
        AlertDialog(
            onDismissRequest = { clearBypassOpen = false },
            title = { Text(stringResource(R.string.routing_clear_confirm_title)) },
            text = { Text(stringResource(R.string.routing_clear_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        clearBypassOpen = false
                        persist(settingsPatch(directDomains = emptyList(), directCidrs = emptyList()))
                    },
                ) { Text(stringResource(R.string.routing_clear_all)) }
            },
            dismissButton = {
                TextButton(onClick = { clearBypassOpen = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

}

@Composable
internal fun LinkRow(
    title: String,
    hint: String? = null,
    status: String? = null,
    onClick: () -> Unit,
) {
    DotRow(onClick = onClick) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                buildAnnotatedString {
                    append(title)
                    if (status != null) {
                        append(": ")
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = DotTheme.colors.fg)) {
                            append(status)
                        }
                    }
                },
                style = MaterialTheme.typography.bodyLarge,
            )
            if (!hint.isNullOrEmpty()) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = DotTheme.colors.fgMuted,
                )
            }
        }
        DotChevron()
    }
}

@Composable
private fun dnsLabel(preset: String): String = stringResource(
    when (preset) {
        "google" -> R.string.dns_google
        "quad9" -> R.string.dns_quad9
        "custom" -> R.string.dns_custom
        else -> R.string.dns_cloudflare
    },
)

private fun open(ctx: Context, intent: Intent): Boolean =
    runCatching { ctx.startActivity(intent); true }.getOrDefault(false)

/** Device UI language (not the in-app override), for "System (English)" labels. */
private fun deviceLanguageLabel(): String {
    val tag = Resources.getSystem().configuration.locales[0]?.language.orEmpty()
    return when (tag) {
        "fa" -> "فارسی"
        "en" -> "English"
        else -> Locale.forLanguageTag(tag).getDisplayName(Locale.ENGLISH).ifBlank { tag.ifBlank { "English" } }
    }
}
