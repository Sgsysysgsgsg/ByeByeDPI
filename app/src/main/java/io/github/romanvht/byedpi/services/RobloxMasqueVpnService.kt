package io.github.romanvht.byedpi.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.mirrly.tgproxy.service.masque.MasqueIdentityStore
import com.mirrly.tgproxy.service.masque.MasqueNativeEngine
import com.mirrly.tgproxy.service.masque.MasquePhysicalNetworkMonitor
import com.mirrly.tgproxy.service.masque.MasqueServiceCallback
import com.mirrly.tgproxy.service.masque.MasqueSocketBinder
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.activities.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Dedicated Roblox-only Cloudflare WARP MASQUE tunnel.
 * This service does not start the legacy ByeDPI or HEV engines.
 */
class RobloxMasqueVpnService : VpnService(), MasqueServiceCallback {
    companion object {
        private const val TAG = "RobloxMasqueVPN"
        private const val CHANNEL = "roblox_warp_masque"
        private const val NOTIFICATION_ID = 4102
        const val ACTION_START = "io.github.romanvht.byedpi.masque.START"
        const val ACTION_STOP = "io.github.romanvht.byedpi.masque.STOP"
        const val ACTION_STATE = "com.eyad.robloxunblock.STATE"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_ERROR = "error"
        private const val ROBLOX_PACKAGE = "com.roblox.client"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val destroyed = AtomicBoolean(false)
    private val engineStarted = AtomicBoolean(false)
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var monitor: MasquePhysicalNetworkMonitor? = null
    private var startup: Job? = null
    private var telemetry: Job? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTunnel()
            ACTION_START, null -> {
                promoteForeground("Preparing secure Roblox connection…")
                if (startup?.isActive != true && telemetry?.isActive != true) startup = scope.launch { startTunnel() }
            }
        }
        return START_NOT_STICKY
    }

    private fun promoteForeground(message: String) {
        val notification = notification(message)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else startForeground(NOTIFICATION_ID, notification)
    }

    private fun notification(message: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(message)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Roblox WARP", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private suspend fun startTunnel() {
        try {
            check(packageManager.getApplicationInfo(ROBLOX_PACKAGE, 0) != null) { "Roblox is not installed" }
            val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
            val networkMonitor = MasquePhysicalNetworkMonitor(cm) { generation ->
                if (engineStarted.get()) {
                    runCatching { MasqueNativeEngine.nativeNotifyNetworkChanged(generation) }
                    runCatching { MasqueNativeEngine.nativeRequestRecovery() }
                }
            }
            monitor = networkMonitor
            networkMonitor.start()

            val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".take(96)
            var identity = MasqueIdentityStore.loadIdentityJson(this)
            var identityInfo = identity?.let { MasqueNativeEngine.inspectIdentity(it) }
            if (identity == null || identityInfo?.ok != true) {
                val registered = MasqueNativeEngine.registerFree(deviceName)
                check(registered.ok && !registered.identityJson.isNullOrBlank()) {
                    registered.error ?: "Cloudflare WARP registration failed"
                }
                identity = registered.identityJson
                identityInfo = registered
                check(MasqueIdentityStore.saveIdentityJson(this, identity!!)) { "Could not securely save WARP identity" }
            }

            val ip4 = identityInfo?.ipv4 ?: "172.16.0.2"
            val ip6 = identityInfo?.ipv6
            val builder = Builder()
                .setSession("RbxLink • Cloudflare WARP MASQUE")
                .setMtu(1280)
                .setBlocking(false)

            // Keep the MASQUE control/transport sockets on the physical network,
            // not on the VPN being created. The native engine additionally calls
            // protectAndBindSocket() for each socket and rebinds on network changes.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
                networkMonitor.currentUnderlyingNetwork()?.let { underlying ->
                    runCatching { builder.setUnderlyingNetworks(arrayOf(underlying)) }
                        .onFailure { Log.w(TAG, "Could not set underlying network", it) }
                }
            }

            builder
                .addAddress(InetAddress.getByName(ip4), 32)
                .addDnsServer("1.1.1.1")
                .addDnsServer("1.0.0.1")
                .addRoute("0.0.0.0", 0)
                .addAllowedApplication(ROBLOX_PACKAGE)
            if (!ip6.isNullOrBlank()) {
                builder.addAddress(InetAddress.getByName(ip6), 128)
                builder.addRoute("::", 0)
            }
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
            tun = builder.establish() ?: error("Android could not establish the VPN interface")

            val config = JSONObject().apply {
                put("transport", "auto")
                put("tlsFingerprint", "chrome155")
                put("congestionControl", "cubic")
                put("ipPolicy", "auto")
                put("mtu", 1280)
                put("allowLan", false)
                put("dnsMode", "standard")
            }.toString()

            val code = MasqueNativeEngine.nativeStartSession(
                identityJson = identity!!,
                configJson = config,
                tunFd = tun!!.fd,
                serviceCallback = this@RobloxMasqueVpnService
            )
            check(code == MasqueNativeEngine.START_OK) {
                val status = MasqueNativeEngine.getStatus()
                status.errorMessage ?: "MASQUE engine start failed (code=$code)"
            }
            engineStarted.set(true)
            runCatching { MasqueNativeEngine.nativeNotifyNetworkChanged(networkMonitor.currentGeneration()) }
            runCatching { MasqueNativeEngine.nativeRequestRecovery() }

            promoteForeground("Connecting to Cloudflare WARP…")
            telemetry = scope.launch {
                var connected = false
                val connectDeadline = android.os.SystemClock.elapsedRealtime() + 60_000L
                try {
                    while (isActive && !destroyed.get()) {
                        val status = MasqueNativeEngine.getStatus()
                        when (status.phase) {
                            "connected" -> {
                                if (!connected) {
                                    connected = true
                                    setMasqueRunning(true)
                                    broadcastState(true, null)
                                }
                                promoteForeground("WARP MASQUE connected • Roblox only")
                            }
                            "error" -> throw IllegalStateException(status.errorMessage ?: "WARP engine reported an error")
                            "disconnected" -> {
                                if (connected) throw IllegalStateException("WARP tunnel disconnected")
                                if (android.os.SystemClock.elapsedRealtime() > connectDeadline) {
                                    throw IllegalStateException(status.errorMessage ?: "WARP connection timed out")
                                }
                            }
                            else -> if (!connected && android.os.SystemClock.elapsedRealtime() > connectDeadline) {
                                throw IllegalStateException("WARP connection timed out")
                            }
                        }
                        delay(1000)
                    }
                } catch (t: Throwable) {
                    if (isActive && !destroyed.get()) failTunnel(t)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "WARP MASQUE startup failed", t)
            stopNativeAndTun()
            setMasqueRunning(false)
            broadcastState(false, t.message ?: "WARP startup failed")
            stopForeground(true)
            stopSelf()
        }
    }

    private fun broadcastState(running: Boolean, error: String?) {
        setMasqueRunning(running)
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName)
            .putExtra(EXTRA_RUNNING, running).putExtra(EXTRA_ERROR, error))
    }

    private fun stopTunnel() {
        startup?.cancel()
        telemetry?.cancel()
        stopNativeAndTun()
        broadcastState(false, null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun failTunnel(error: Throwable) {
        Log.e(TAG, "WARP tunnel stopped", error)
        stopNativeAndTun()
        broadcastState(false, error.message ?: "WARP tunnel failed")
        stopForeground(true)
        stopSelf()
    }

    private fun setMasqueRunning(running: Boolean) {
        getSharedPreferences("roblox_masque_state", MODE_PRIVATE)
            .edit().putBoolean("running", running).apply()
    }

    private fun stopNativeAndTun() {
        engineStarted.set(false)
        runCatching { MasqueNativeEngine.nativeStopSession() }
        runCatching { tun?.close() }
        tun = null
        monitor?.stop()
        monitor = null
    }

    override fun onRevoke() = stopTunnel()

    override fun onDestroy() {
        destroyed.set(true)
        setMasqueRunning(false)
        startup?.cancel()
        telemetry?.cancel()
        stopNativeAndTun()
        scope.cancel()
        super.onDestroy()
    }

    override fun protectAndBindSocket(fd: Int, expectedGeneration: Long, requireVpnProtection: Boolean): Int {
        val activeMonitor = monitor ?: return MasqueNativeEngine.BIND_REJECTED
        return MasqueSocketBinder.bind(fd, expectedGeneration, requireVpnProtection,
            { destroyed.get() }, activeMonitor, { socketFd -> protect(socketFd) })
    }

    override fun getUnderlyingFamilyMask(): Int = monitor?.familyMask() ?: 0
    override fun getUnderlyingNetworkGeneration(): Long = monitor?.currentGeneration() ?: 0L
    override fun resolveUnderlyingHost(host: String): Array<String> = monitor?.resolveHost(host) ?: emptyArray()
    override fun onIdentityRefreshed(portableJsonBytes: ByteArray): Boolean =
        MasqueIdentityStore.saveIdentityBytes(this, portableJsonBytes)
}
