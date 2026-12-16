// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import dot.vpn.payam.ui.AccountScreen
import dot.vpn.payam.ui.HomeScreen
import dot.vpn.payam.ui.RelayScreen
import dot.vpn.payam.ui.SettingsScreen
import dot.vpn.payam.ui.SplashLockup
import dot.vpn.payam.ui.theme.DotTheme
import dot.vpn.payam.ui.theme.DotVpnTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mobile.Mobile
import java.util.Locale

private enum class Tab { Home, Account, Relay, Settings }

class MainActivity : ComponentActivity() {
    private lateinit var store: Store
    private val scope: CoroutineScope = MainScope()
    private var invited by mutableStateOf(false)
    private var needsRelay by mutableStateOf(false)
    private var message by mutableStateOf<Int?>(null)
    private var themePref by mutableStateOf(ThemePref.SYSTEM)
    private var langPref by mutableStateOf(LangPref.SYSTEM)
    private var confirmUri by mutableStateOf<String?>(null)
    private var confirmAction by mutableStateOf(DeepLinkAction.Ignore)
    private var replacing by mutableStateOf(false)
    private var updateInfo by mutableStateOf<UpdateInfo?>(null)
    private var splashReady = false

    override fun attachBaseContext(newBase: Context) {
        val prefs = newBase.getSharedPreferences("dotvpn", MODE_PRIVATE)
        val lang = runCatching { LangPref.valueOf(prefs.getString("lang", LangPref.SYSTEM.name)!!) }
            .getOrDefault(LangPref.SYSTEM)
        super.attachBaseContext(applyLang(newBase, lang))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        splash.setKeepOnScreenCondition { !splashReady }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        store = Store(this)
        themePref = store.themePref
        langPref = store.langPref
        invited = store.config?.let { Mobile.configured(it) } == true
        if (invited) store.setupDone = true
        handleIncoming(intent?.dataString, fromIntent = true)
        setContent {
            val systemDark = isSystemInDarkTheme()
            val dark = when (themePref) {
                ThemePref.SYSTEM -> systemDark
                ThemePref.LIGHT -> false
                ThemePref.DARK -> true
            }
            val persian = when (langPref) {
                LangPref.FA -> true
                LangPref.EN -> false
                LangPref.SYSTEM -> resources.configuration.locales[0].language == "fa"
            }
            var showBrandSplash by remember { mutableStateOf(true) }
            LaunchedEffect(Unit) {
                // Dismiss the blank system SplashScreen as soon as Compose brand splash draws.
                splashReady = true
                delay(1400)
                showBrandSplash = false
            }
            DotVpnTheme(darkTheme = dark, persian = persian) {
                val view = LocalView.current
                SideEffect {
                    WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                Surface(Modifier.fillMaxSize()) {
                    if (showBrandSplash) {
                        SplashLockup()
                    } else {
                        AppRoot(
                            invited = invited,
                            replacing = replacing,
                            needsRelay = needsRelay,
                            message = message,
                            store = store,
                            onInvite = { importFrom(it, force = true) },
                            onRelay = { addRelayFrom(it, force = true) },
                            onSettingsInvite = { importFrom(it, force = false) },
                            onSettingsRelay = { addRelayFrom(it, force = true) },
                            onTheme = {
                                themePref = it
                                store.themePref = it
                            },
                            onLang = {
                                langPref = it
                                store.langPref = it
                                recreate()
                            },
                            onCrashReporting = {
                                store.crashReporting = it
                                (application as App).applyCrashReporting(it)
                            },
                            onReplaceAccount = {
                                replacing = true
                                message = null
                            },
                            onCancelReplace = { replacing = false },
                            onLogout = { logout() },
                            onExit = { finish() },
                        )
                    }
                    confirmUri?.let { uri ->
                        ConfirmDeepLinkDialog(
                            action = confirmAction,
                            onAccept = {
                                val u = uri
                                confirmUri = null
                                when (confirmAction) {
                                    DeepLinkAction.ConfirmReplace -> importFrom(u, force = true)
                                    DeepLinkAction.ConfirmRelay -> addRelayFrom(u, force = true)
                                    else -> Unit
                                }
                            },
                            onDismiss = { confirmUri = null },
                        )
                    }
                    updateInfo?.let { info ->
                        UpdateDialog(
                            info = info,
                            onDownload = {
                                val url = info.url
                                updateInfo = if (info.required) info else null
                                if (url.isNotBlank()) {
                                    runCatching {
                                        startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                                    }
                                }
                            },
                            onDismiss = { if (!info.required) updateInfo = null },
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncoming(intent.dataString, fromIntent = true)
    }

    override fun onStart() {
        super.onStart()
        checkAccount()
        checkUpdate()
    }

    override fun onDestroy() {
        scope.cancel()
        sweepReports(this)
        super.onDestroy()
    }

    private fun handleIncoming(text: String?, fromIntent: Boolean) {
        if (text.isNullOrBlank()) return
        val configured = store.config?.let { Mobile.configured(it) } == true
        when (val action = deepLinkAction(text, configured)) {
            DeepLinkAction.AutoApply -> {
                if (findInvite(text) != null) importFrom(text, force = true)
                else addRelayFrom(text, force = true)
            }
            DeepLinkAction.ConfirmReplace, DeepLinkAction.ConfirmRelay -> {
                confirmUri = text
                confirmAction = action
            }
            DeepLinkAction.Ignore -> Unit
        }
    }

    private fun importFrom(text: String?, force: Boolean) {
        val uri = findInvite(text) ?: return
        if (!force) {
            handleIncoming(text, fromIntent = false)
            return
        }
        scope.launch {
            try {
                var imported = withContext(Dispatchers.IO) { Mobile.importInvite(uri) }
                val relay = findRelayInvite(text)
                if (relay != null) {
                    imported = withContext(Dispatchers.IO) {
                        runCatching { Mobile.addRelay(imported, relay) }.getOrDefault(imported)
                    }
                }
                val cfg = withContext(Dispatchers.IO) {
                    runCatching { Mobile.normalizeConfig(imported) }.getOrDefault(imported)
                }
                store.config = cfg
                store.setupDone = true
                val blocked = relay == null && withContext(Dispatchers.IO) { Mobile.needsRelay(cfg) }
                needsRelay = blocked
                invited = !blocked
                replacing = false
                message = if (blocked) null else R.string.invite_saved
            } catch (_: Exception) {
                message = R.string.invite_bad
            }
        }
    }

    private fun addRelayFrom(text: String?, force: Boolean) {
        val cfg = store.config
        val relay = findRelayInvite(text) ?: text.orEmpty().trim()
        if (relay.isEmpty()) return
        if (cfg == null) {
            message = R.string.relay_bad
            return
        }
        if (!force && Mobile.configured(cfg)) {
            confirmUri = text
            confirmAction = DeepLinkAction.ConfirmRelay
            return
        }
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) { Mobile.addRelay(cfg, relay) }
            }.onSuccess {
                store.config = it
                needsRelay = false
                invited = true
                message = R.string.invite_saved
            }.onFailure { message = R.string.relay_bad }
        }
    }

    private fun logout() {
        val cfg = store.config ?: return
        scope.launch {
            if (DotvpnService.status.value !is VpnState.Off) DotvpnService.stop(this@MainActivity)
            val next = withContext(Dispatchers.IO) { runCatching { Mobile.logout(cfg) }.getOrNull() }
            store.config = next
            store.accountCache = null
            invited = false
            replacing = false
            needsRelay = false
            message = null
        }
    }

    private fun checkAccount() {
        val cfg = store.config ?: return
        scope.launch {
            val next = withContext(Dispatchers.IO) { runCatching { Mobile.validateAccount(cfg) }.getOrNull() }
            if (next == null || next == cfg || store.config != cfg) return@launch
            if (DotvpnService.status.value !is VpnState.Off) DotvpnService.stop(this@MainActivity)
            store.config = next
            store.accountCache = null
            invited = Mobile.configured(next)
            needsRelay = false
            message = R.string.invite_revoked
        }
    }

    private fun checkUpdate() {
        scope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching { parseUpdate(Mobile.update()) }.getOrDefault(UpdateInfo())
            }
            if (info.required || info.available) updateInfo = info
        }
    }

    companion object {
        fun applyLang(base: Context, pref: LangPref): Context {
            val tag = when (pref) {
                LangPref.EN -> "en"
                LangPref.FA -> "fa"
                LangPref.SYSTEM -> return base
            }
            val locale = Locale.forLanguageTag(tag)
            Locale.setDefault(locale)
            val config = Configuration(base.resources.configuration)
            config.setLocale(locale)
            return base.createConfigurationContext(config)
        }
    }
}

@Composable
private fun UpdateDialog(
    info: UpdateInfo,
    onDownload: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!info.required) onDismiss() },
        title = {
            Text(
                stringResource(
                    if (info.required) R.string.update_required_title else R.string.update_available,
                ),
            )
        },
        text = {
            Text(
                stringResource(
                    if (info.required) R.string.update_required_body else R.string.update_available_body,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onDownload) { Text(stringResource(R.string.update_download)) }
        },
        dismissButton = if (info.required) {
            null
        } else {
            {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.update_dismiss)) }
            }
        },
    )
}

@Composable
private fun ConfirmDeepLinkDialog(
    action: DeepLinkAction,
    onAccept: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = when (action) {
        DeepLinkAction.ConfirmReplace -> R.string.invite_confirm_replace_title
        else -> R.string.invite_confirm_relay_title
    }
    val body = when (action) {
        DeepLinkAction.ConfirmReplace -> R.string.invite_confirm_replace_body
        else -> R.string.invite_confirm_relay_body
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(body)) },
        confirmButton = {
            TextButton(onClick = onAccept) { Text(stringResource(R.string.action_accept)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun AppRoot(
    invited: Boolean,
    replacing: Boolean,
    needsRelay: Boolean,
    message: Int?,
    store: Store,
    onInvite: (String?) -> Unit,
    onRelay: (String) -> Unit,
    onSettingsInvite: (String?) -> Unit,
    onSettingsRelay: (String) -> Unit,
    onTheme: (ThemePref) -> Unit,
    onLang: (LangPref) -> Unit,
    onCrashReporting: (Boolean) -> Unit,
    onReplaceAccount: () -> Unit,
    onCancelReplace: () -> Unit,
    onLogout: () -> Unit,
    onExit: () -> Unit,
) {
    var tab by rememberSaveable { mutableStateOf(Tab.Home) }
    var overlayBack by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun selectTab(next: Tab) {
        if (replacing) onCancelReplace()
        // Reselecting Settings closes in-page overlays (network test) the way
        // desktop clears netcheck when the Settings tab is tapped again.
        if (next == Tab.Settings && tab == Tab.Settings) {
            overlayBack?.invoke()
        }
        tab = next
    }

    BackHandler(enabled = overlayBack != null || replacing || (invited && tab != Tab.Home)) {
        val dismiss = overlayBack
        when {
            dismiss != null -> dismiss()
            replacing -> onCancelReplace()
            tab != Tab.Home -> tab = Tab.Home
            else -> onExit()
        }
    }

    Scaffold(
        bottomBar = {
            // Keep the dock during account replace so it matches invite/netcheck.
            if (invited) {
                val c = DotTheme.colors
                // Lifted surface + hairline top edge so the dock reads apart from page bg.
                val dock = if (c.isLight) c.surface else c.surface2
                Column(Modifier.background(dock)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(c.border),
                    )
                    NavigationBar(
                        containerColor = dock,
                        contentColor = c.fg,
                        tonalElevation = 0.dp,
                        windowInsets = NavigationBarDefaults.windowInsets,
                    ) {
                        TabNav(Tab.Home, tab, R.drawable.ic_power, R.string.tab_home) { selectTab(Tab.Home) }
                        TabNav(Tab.Account, tab, R.drawable.ic_account, R.string.tab_account) { selectTab(Tab.Account) }
                        TabNav(Tab.Relay, tab, R.drawable.ic_relay, R.string.tab_relay) { selectTab(Tab.Relay) }
                        TabNav(Tab.Settings, tab, R.drawable.ic_settings, R.string.tab_settings) { selectTab(Tab.Settings) }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            when {
                replacing -> HomeScreen(
                    store = store,
                    invited = invited,
                    replacing = true,
                    needsRelay = needsRelay,
                    message = message,
                    onInvite = onInvite,
                    onRelay = onRelay,
                    onHomeAdIssuer = { issuer, relayId ->
                        store.homeAdIssuer = issuer
                        store.homeAdRelayId = relayId
                    },
                    onOverlayBack = { overlayBack = it },
                )
                !invited || tab == Tab.Home -> HomeScreen(
                    store = store,
                    invited = invited,
                    replacing = false,
                    needsRelay = needsRelay,
                    message = message,
                    onInvite = onInvite,
                    onRelay = onRelay,
                    onHomeAdIssuer = { issuer, relayId ->
                        store.homeAdIssuer = issuer
                        store.homeAdRelayId = relayId
                    },
                    onOverlayBack = { overlayBack = it },
                )
                tab == Tab.Account -> AccountScreen(
                    store = store,
                    onReplace = {
                        tab = Tab.Home
                        onReplaceAccount()
                    },
                    onLogout = onLogout,
                )
                tab == Tab.Relay -> RelayScreen(store = store)
                tab == Tab.Settings -> SettingsScreen(
                    store = store,
                    onTheme = onTheme,
                    onLang = onLang,
                    onCrashReporting = onCrashReporting,
                    onInvite = onSettingsInvite,
                    onRelay = onSettingsRelay,
                    onOverlayBack = { overlayBack = it },
                )
            }
        }
    }
}

@Composable
private fun RowScope.TabNav(id: Tab, current: Tab, icon: Int, label: Int, onClick: () -> Unit) {
    val c = DotTheme.colors
    NavigationBarItem(
        selected = current == id,
        onClick = onClick,
        icon = { Icon(painterResource(icon), contentDescription = null) },
        label = {
            Text(
                stringResource(label),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
        },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = c.fg,
            selectedTextColor = c.fg,
            // Dock is surface/surface2; pick the next step so the pill still reads.
            indicatorColor = if (c.isLight) c.surface2 else c.border,
            unselectedIconColor = c.fgMuted,
            unselectedTextColor = c.fgMuted,
            disabledIconColor = c.fgMuted.copy(alpha = 0.38f),
            disabledTextColor = c.fgMuted.copy(alpha = 0.38f),
        ),
    )
}
