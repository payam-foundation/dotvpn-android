// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mobile.Mobile
import mobile.Protector

/**
 * Owns the TUN device and hands its descriptor to the Go client. Routing,
 * DNS and split tunnelling are configured here; the Go side only reads and
 * writes packets.
 */
class DotvpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var poll: Job? = null
    private var startJob: Job? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var attached = false
    @Volatile private var underlying: Network? = null

    override fun onCreate() {
        super.onCreate()
        active = this
        publishAlwaysOn()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stop()
            ACTION_REFRESH_ALWAYS_ON -> {
                publishAlwaysOn()
                // Probe only — leave a live or Failed session alone (Failed still owns UI).
                if (state.value is VpnState.Off) stopSelf()
            }
            else -> {
                // System always-on starts us without EXTRA_BY_APP (often a null intent).
                val byApp = intent?.getBooleanExtra(EXTRA_BY_APP, false) == true
                if (!byApp) {
                    alwaysOnState.value = true
                    Store(this).alwaysOnCached = true
                }
                connectAsync()
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Sample [isAlwaysOn] into the flow + cache.
     * Bare [isAlwaysOn]=false is untrusted on many OEMs, so sticky cache stays true
     * unless Secure (or an empty Always-on package) authoritatively says we are off.
     */
    private fun publishAlwaysOn() {
        val on = try {
            isAlwaysOn
        } catch (_: Exception) {
            return
        }
        val securePkg = runCatching {
            android.provider.Settings.Secure.getString(contentResolver, "always_on_vpn_app")
        }.getOrNull()
        val store = Store(this)
        val effective = on || securePkg == packageName
        if (effective) {
            alwaysOnState.value = true
            store.alwaysOnCached = true
            return
        }
        // Secure present and not us (including empty) clears the sticky cache.
        if (securePkg != null && securePkg != packageName) {
            alwaysOnState.value = false
            store.alwaysOnCached = false
            return
        }
        if (store.alwaysOnCached == true) {
            alwaysOnState.value = true
            return
        }
        alwaysOnState.value = false
    }

    private fun connectAsync() {
        startJob?.cancel()
        startJob = scope.launch {
            val store = Store(this@DotvpnService)
            var cfg = store.config
            if (cfg == null) {
                stop()
                return@launch
            }
            runCatching { Mobile.normalizeConfig(cfg) }.getOrNull()?.let { normalized ->
                if (normalized != cfg) {
                    store.config = normalized
                    cfg = normalized
                }
            }
            startForegroundCompat(getString(R.string.status_connecting))
            state.value = VpnState.Connecting
            publishAlwaysOn()
            try {
                withContext(Dispatchers.IO) {
                    Mobile.stop()
                    if (prepare(this@DotvpnService) != null) throw IllegalStateException("VPN permission revoked")
                    Mobile.start(cfg, store.dataDir, object : Protector {
                        override fun protect(fd: Long): Boolean = this@DotvpnService.protect(fd.toInt())
                    })
                }
            } catch (e: Exception) {
                if (!isActive) return@launch // user stopped while connecting: stop() already ran
                stop()
                state.value = VpnState.Failed(e.message ?: "start failed")
                return@launch
            }
            attached = false
            watchNetwork()
            poll?.cancel()
            poll = scope.launch {
                var lastConnected: VpnState.Connected? = null
                while (isActive) {
                    val s = parseStatus(Mobile.status())
                    // The system VPN (key icon, catch-all route) goes up only once
                    // the engine is connected, so other apps are not black-holed
                    // while we are still connecting.
                    if (s is VpnState.Connected && !attached) {
                        if (!attachTunnel(store)) {
                            stop()
                            state.value = VpnState.Failed("VPN permission revoked")
                            return@launch
                        }
                        publishAlwaysOn()
                    }
                    if (s is VpnState.Connected && s != lastConnected) {
                        notify(getString(R.string.notif_connected, s.carrier))
                        lastConnected = s
                    }
                    state.value = s
                    if (s is VpnState.Failed) {
                        stop()
                        return@launch
                    }
                    // Slower poll while connected to save battery; faster while connecting.
                    delay(if (s is VpnState.Connected) 2_500 else 1_000)
                }
            }
        }
    }

    /**
     * Reports physical network changes to the Go engine and tells Android which
     * network the VPN rides on. NOT_VPN keeps our own tunnel out of the
     * request; registerDefaultNetworkCallback would report the VPN itself.
     */
    private fun watchNetwork() {
        unwatchNetwork()
        val cm = getSystemService(ConnectivityManager::class.java)
        val tracker = NetworkTracker<Network> {
            underlying = it
            if (attached) setUnderlyingNetworks(arrayOf(it))
            scope.launch(Dispatchers.IO) { Mobile.networkChanged() }
        }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = tracker.onAvailable(network)
            override fun onLost(network: Network) = tracker.onLost(network)
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        cm.registerNetworkCallback(req, cb)
        netCallback = cb
    }

    /** Establishes the TUN and hands it to Go. False when the permission is gone or attach fails. */
    private suspend fun attachTunnel(store: Store): Boolean = withContext(Dispatchers.IO) {
        val pfd = build(store) ?: return@withContext false
        try {
            Mobile.attach(pfd.detachFd().toLong())
        } catch (e: Exception) {
            return@withContext false
        }
        attached = true
        underlying?.let { setUnderlyingNetworks(arrayOf(it)) }
        true
    }

    private fun unwatchNetwork() {
        netCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        netCallback = null
    }

    /** Fake DNS lives at 198.18.0.2 inside the Go stack; IPv6 goes to a blackhole. */
    private fun build(store: Store): ParcelFileDescriptor? {
        val b = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(MTU)
            .addAddress("198.18.0.1", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("198.18.0.2")
            .addAddress("fd00:198:18::1", 128)
            .addRoute("::", 0)
            .setBlocking(false)
        if (Build.VERSION.SDK_INT >= 29) {
            b.setMetered(false)
        }
        val apps = store.splitApps.filter { runCatching { packageManager.getPackageInfo(it, 0) }.isSuccess }
        when (store.splitMode) {
            SplitMode.ALL -> Unit
            SplitMode.ONLY -> if (apps.isEmpty()) b.addAllowedApplication(packageName) else apps.forEach(b::addAllowedApplication)
            SplitMode.EXCEPT -> apps.forEach(b::addDisallowedApplication)
        }
        return b.establish()
    }

    private fun stop() {
        startJob?.cancel()
        poll?.cancel()
        unwatchNetwork()
        scope.launch(Dispatchers.IO) { Mobile.stop() }
        // Status may still read "connecting" while the async Mobile.stop() lands.
        if (state.value !is VpnState.Failed) state.value = VpnState.Off
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onRevoke() = stop()

    override fun onDestroy() {
        if (active === this) active = null
        startJob?.cancel()
        poll?.cancel()
        unwatchNetwork()
        Mobile.stop()
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, DotvpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(text)
            .setContentIntent(open)
            .addAction(0, getString(R.string.notif_stop), stop)
            .setOngoing(true)
            .build()
    }

    private fun notify(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private fun startForegroundCompat(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val n = notification(text)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    companion object {
        const val ACTION_STOP = "dot.vpn.payam.STOP"
        /** Sample [isAlwaysOn] without connecting; used after returning from system VPN settings. */
        const val ACTION_REFRESH_ALWAYS_ON = "dot.vpn.payam.REFRESH_ALWAYS_ON"
        private const val EXTRA_BY_APP = "dot.vpn.payam.BY_APP"
        const val MTU = 1380
        private const val CHANNEL = "vpn"
        private const val NOTIF_ID = 1

        @Volatile private var active: DotvpnService? = null

        private val state = MutableStateFlow<VpnState>(VpnState.Off)
        val status: StateFlow<VpnState> get() = state

        private val alwaysOnState = MutableStateFlow<Boolean?>(null)
        /** Live Always-on flag from the VPN service (null until sampled). */
        val alwaysOn: StateFlow<Boolean?> get() = alwaysOnState

        /** Protect a socket when the VPN is up; no-op (true) when it is not. */
        fun protectFd(fd: Long): Boolean = active?.protect(fd.toInt()) ?: true

        /**
         * Always-on as reported by the live VpnService instance.
         * Null when the service is not running or the platform returns a non-positive reading
         * (false is not trustworthy on many devices — see [publishAlwaysOn]).
         */
        fun alwaysOnFromService(): Boolean? {
            val svc = active ?: return null
            return try {
                if (svc.isAlwaysOn) true else null
            } catch (_: Exception) {
                null
            }
        }

        /** Prefer live service; otherwise start a short probe so [alwaysOn] / cache update. */
        fun refreshAlwaysOn(ctx: Context) {
            val live = alwaysOnFromService()
            if (live == true) {
                alwaysOnState.value = true
                Store(ctx).alwaysOnCached = true
                return
            }
            if (Store(ctx).alwaysOnCached == true) {
                alwaysOnState.value = true
                return
            }
            runCatching {
                ctx.startService(Intent(ctx, DotvpnService::class.java).setAction(ACTION_REFRESH_ALWAYS_ON))
            }
        }

        fun start(ctx: Context) {
            ctx.startForegroundService(
                Intent(ctx, DotvpnService::class.java).putExtra(EXTRA_BY_APP, true),
            )
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, DotvpnService::class.java).setAction(ACTION_STOP))
        }
    }
}
