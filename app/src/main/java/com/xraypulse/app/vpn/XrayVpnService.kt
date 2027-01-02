package com.xraypulse.app.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.VpnService
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.xraypulse.app.MainActivity
import com.xraypulse.app.R
import com.xraypulse.app.XrayPulseApp
import com.xraypulse.app.model.SplitTunnelMode
import com.xraypulse.app.model.VpnStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.amnezia.awg.hevtunnel.TProxyService
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong

class XrayVpnService : VpnService() {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val tunnelMutex = Mutex()
    private val tunnelGeneration = AtomicLong(0L)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var hevJob: Job? = null
    private var xrayLogJob: Job? = null

    /** The in-flight startVpnTunnel coroutine, cancelled by stopVpnTunnel. */
    @Volatile
    private var connectJob: Job? = null

    /**
     * The parallel core start of the current connect. Not a child of
     * [connectJob], so a cancellation must await it before stopping the core,
     * or a still-running startCore would race the stop.
     */
    @Volatile
    private var activeCoreStart: kotlinx.coroutines.Deferred<Result<Unit>>? = null
    @Volatile
    private var intentionalStop = false
    private val queryBinder = Binder()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var lastUnderlyingNetwork: Network? = null

    // Battery: while the screen is off nothing can display the per-second
    // traffic counters or the Xray log, so stats are sampled but not published
    // and the log file is not polled (see startStatsPolling / startXrayLogTailing).
    @Volatile
    private var screenInteractive = true
    private var screenStateReceiver: BroadcastReceiver? = null

    // [rxPerSec, txPerSec, totalRx, totalTx] of the last sampled tick; pushed
    // to the UI immediately when the screen turns back on.
    @Volatile
    private var lastPublishedTraffic: LongArray? = null

    private val coreBridge: XrayCoreBridge
        get() = (application as XrayPulseApp).vpnCoreBridge

    override fun onCreate() {
        super.onCreate()
        VpnSessionManager.initVpnProcess(this)
        createNotificationChannel()
        registerNetworkCallbacks()
        screenInteractive = runCatching {
            getSystemService(PowerManager::class.java)?.isInteractive ?: true
        }.getOrDefault(true)
        VpnSessionManager.screenInteractive = screenInteractive
        registerScreenStateReceiver()
    }

    private val pingMessenger: Messenger by lazy {
        Messenger(
            object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    if (msg.what == MSG_PING_REQUEST) {
                        val requestId = msg.arg1
                        val replyTo = msg.replyTo ?: return
                        val data = msg.data
                        val configJson = data.getString(EXTRA_PING_CONFIG).orEmpty()
                        val host = data.getString(EXTRA_PING_HOST).orEmpty()
                        val port = data.getInt(EXTRA_PING_PORT, 443)
                        serviceScope.launch {
                            val latency = if (configJson.isNotBlank() && host.isNotBlank() && port > 0) {
                                coreBridge.measureOutboundDelay(configJson, host, port)
                            } else {
                                -1L
                            }
                            val response = Message.obtain(null, MSG_PING_RESULT, requestId, 0).apply {
                                this.data = Bundle().apply {
                                    putLong(EXTRA_PING_LATENCY_MS, latency)
                                }
                            }
                            runCatching { replyTo.send(response) }
                        }
                    }
                }
            }
        )
    }

    /**
     * Endpoint of the main-process state channel: the UI subscribes with its
     * reply Messenger and then receives every state update directly, without
     * a broadcast through system_server (see VpnSessionManager.connectStateChannel).
     */
    private val stateMessenger: Messenger by lazy {
        Messenger(
            object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    when (msg.what) {
                        MSG_STATE_SUBSCRIBE -> {
                            val reply = msg.replyTo
                            if (reply != null) {
                                VpnSessionManager.registerStateSubscriber(reply)
                                // Push the current state right away so a freshly
                                // bound UI does not wait for the next tick.
                                VpnSessionManager.broadcastCurrentState(includeLogs = true)
                            }
                        }
                        MSG_STATE_UNSUBSCRIBE -> {
                            msg.replyTo?.let { VpnSessionManager.unregisterStateSubscriber(it) }
                        }
                    }
                }
            }
        )
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (intent?.action == ACTION_PING_SERVICE) {
            return pingMessenger.binder
        }
        if (intent?.action == ACTION_STATE_CHANNEL) {
            return stateMessenger.binder
        }
        if (intent?.action == ACTION_QUERY_STATE) {
            VpnSessionManager.broadcastCurrentState(includeLogs = true)
            return queryBinder
        }
        return super.onBind(intent)
    }

    override fun onRebind(intent: Intent?) {
        if (intent?.action == ACTION_QUERY_STATE) {
            VpnSessionManager.broadcastCurrentState(includeLogs = true)
        }
        super.onRebind(intent)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Enter foreground synchronously: startForegroundService() requires
        // startForeground() even when the launch payload is missing/unreadable.
        if (intent?.action == ACTION_STOP) {
            // Show "Disconnecting" right away instead of a second of "Connecting".
            startForegroundWithType(
                buildNotification(
                    title = getString(R.string.notif_disconnecting_title),
                    subtitle = getString(R.string.app_name)
                )
            )
        } else {
            startForegroundWithType(
                buildNotification(
                    title = getString(R.string.notif_connecting_title),
                    subtitle = getString(R.string.app_name)
                )
            )
        }
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpnTunnel()
                return START_NOT_STICKY
            }
            else -> {
                val requestedProfileId = intent?.getLongExtra(EXTRA_PROFILE_ID, -1L) ?: -1L
                startVpnTunnel(requestedProfileId)
                return START_STICKY
            }
        }
    }

    override fun onRevoke() {
        stopVpnTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        VpnSessionManager.clearStateSubscribers()
        intentionalStop = true
        unregisterScreenStateReceiver()
        unregisterNetworkCallbacks()
        LocalProxyState.clear(this)
        val currentStatus = VpnSessionManager.state.value.status
        val hadActiveSession = currentStatus != VpnStatus.ERROR && (
            vpnInterface != null ||
                coreBridge.isRunning() ||
                currentStatus != VpnStatus.DISCONNECTED
            )
        val iface = vpnInterface
        vpnInterface = null
        statsJob?.cancel()
        statsJob = null
        serviceScope.cancel()
        // Stop engines off the main thread: core stopLoop() can block for seconds.
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { TProxyService.TProxyStopService() }
            coreBridge.stopCore()
            runCatching { iface?.close() }
            if (hadActiveSession) {
                VpnSessionManager.setDisconnected()
            }
        }
        super.onDestroy()
    }

    private fun startVpnTunnel(requestedProfileId: Long) {
        val myGeneration = tunnelGeneration.incrementAndGet()
        val job = serviceScope.launch {
            var acquiredMutex = false
            try {
                tunnelMutex.withLock {
                    acquiredMutex = true
                    if (myGeneration != tunnelGeneration.get()) return@withLock

                    // System restarts (START_STICKY, Always-on VPN) start the service
                    // without extras, and the payload file is intentionally removed on
                    // user disconnect: rebuild the launch payload from the database
                    // instead of failing with "no profile selected".
                    val payload = VpnLaunchStore.read(this@XrayVpnService, requestedProfileId)
                        ?: rebuildPayloadFromDatabase(requestedProfileId)
                    if (payload == null) {
                        if (VpnSessionManager.state.value.status != VpnStatus.ERROR) {
                            VpnSessionManager.setError(getString(R.string.error_no_profile_selected))
                        }
                        stopSelf()
                        return@withLock
                    }

                    if (payload.splitTunnelMode == SplitTunnelMode.ONLY_SELECTED &&
                        payload.splitTunnelPackages.isEmpty()
                    ) {
                        VpnSessionManager.setError(getString(R.string.error_no_apps_selected))
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@withLock
                    }

                    // Random per-launch local credentials and ports: without auth any app
                    // on the device could use our loopback SOCKS/HTTP proxies.
                    val localSecret = newLocalSecret()
                    val effectiveSocksPort = findFreePort()
                    val effectiveHttpPort = findFreePort(exclude = effectiveSocksPort)
                    // Xray core writes its error log to a per-launch file in cacheDir;
                    // the tailer below streams new lines into the app log.
                    val xrayErrorLog = File(cacheDir, "xray_error.log")
                    runCatching {
                        xrayErrorLog.delete()
                        xrayErrorLog.createNewFile()
                    }
                    val runtimeConfigJson = patchRuntimeConfig(
                        payload.configJson,
                        socksPort = effectiveSocksPort,
                        httpPort = effectiveHttpPort,
                        secret = localSecret,
                        logFile = xrayErrorLog
                    )

                    VpnSessionManager.setConnecting(
                        profileId = payload.profileId,
                        profileName = payload.profileName,
                        protocol = payload.protocol,
                        endpoint = payload.endpoint,
                        configJson = payload.configJson
                    )

                    startForegroundWithType(
                        buildNotification(
                            title = getString(R.string.notif_connecting_title),
                            subtitle = "${payload.profileName} (${payload.protocol.displayName})"
                        )
                    )

                    intentionalStop = false

                    // Establish the new TUN before tearing down the previous run:
                    // closing the old interface first would open a window where
                    // app traffic leaves the device outside the tunnel while
                    // switching servers.
                    val tunStartedAtMs = System.currentTimeMillis()
                    val pfd = establishTun(payload)
                    VpnSessionManager.appendLog("TUN established in " + (System.currentTimeMillis() - tunStartedAtMs) + " ms")
                    if (pfd == null) {
                        if (VpnSessionManager.state.value.status != VpnStatus.ERROR) {
                            VpnSessionManager.setError("Failed to establish Android TUN interface.")
                        }
                        tearDownTunAndEngines()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@withLock
                    }

                    // Tear down any previous run cleanly before starting newly selected server
                    tearDownTunAndEngines()
                    previousHevJobJoin()

                    if (myGeneration != tunnelGeneration.get()) {
                        runCatching { pfd.close() }
                        tearDownTunAndEngines()
                        return@withLock
                    }
                    vpnInterface = pfd

                    // Xray runs purely on local SOCKS5/HTTP inbounds (tunFd = 0), so
                    // starting the core does not need the TUN fd.
                    val tunnelStartAtMs = System.currentTimeMillis()
                    val coreDeferred = serviceScope.async { coreBridge.startCore(runtimeConfigJson, 0) }
                        .also { activeCoreStart = it }
                    startXrayLogTailing(xrayErrorLog)

                    // hev-socks5-tunnel exclusively owns pfd.fd; the core only uses
                    // the local SOCKS/HTTP inbounds patched into runtimeConfigJson.
                    val coreResult = coreDeferred.await()
                    activeCoreStart = null
                    ensureActive()
                    VpnSessionManager.appendLog("Xray core started in " + (System.currentTimeMillis() - tunnelStartAtMs) + " ms total")
                    if (coreResult.isFailure) {
                        val msg = coreResult.exceptionOrNull()?.message ?: "Xray-core startup failed"
                        VpnSessionManager.setError(msg)
                        tearDownTunAndEngines()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@withLock
                    }

                    if (!waitForLocalSocksPort(effectiveSocksPort)) {
                        VpnSessionManager.appendLog("Local SOCKS port " + effectiveSocksPort + " never became ready")
                        VpnSessionManager.setError(getString(R.string.error_socks_port_timeout))
                        tearDownTunAndEngines()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@withLock
                    }
                    ensureActive()

                    if (myGeneration != tunnelGeneration.get()) {
                        tearDownTunAndEngines()
                        return@withLock
                    }

                    val hevConfigFile = writeHevTunnelConfig(payload.copy(socksPort = effectiveSocksPort), localSecret)
                    hevJob = serviceScope.launch {
                        runCatching {
                            VpnSessionManager.appendLog(
                                "Starting hev-socks5-tunnel (fd=${pfd.fd}, socks=127.0.0.1:$effectiveSocksPort, ipv6=${payload.enableIpv6})"
                            )
                            TProxyService.TProxyStartService(hevConfigFile.absolutePath, pfd.fd)
                        }.onFailure { err ->
                            VpnSessionManager.appendLog("hev-socks5-tunnel stopped: ${err.message}")
                            if (!intentionalStop && vpnInterface != null && myGeneration == tunnelGeneration.get()) {
                                killSwitchOnEngineFailure(err.message ?: "Tunnel engine failed")
                            }
                        }
                    }

                    // Confirm the tunnel engine actually came up before reporting CONNECTED;
                    // TProxyStartService failures are handled asynchronously in the job above.
                    var engineReady = false
                    val engineDeadline = System.currentTimeMillis() + 2000L
                    while (System.currentTimeMillis() < engineDeadline) {
                        ensureActive()
                        if (runCatching { TProxyService.TProxyGetStats() }.getOrNull() != null) {
                            engineReady = true
                            break
                        }
                        delay(50L)
                    }
                    if (!engineReady) {
                        VpnSessionManager.appendLog("Tunnel engine did not report stats within timeout")
                        VpnSessionManager.setError(getString(R.string.error_tunnel_engine_timeout))
                        tearDownTunAndEngines()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                        return@withLock
                    }

                    VpnSessionManager.setConnected()
                    VpnSessionManager.appendLog("Tunnel ready in " + (System.currentTimeMillis() - tunnelStartAtMs) + " ms")
                    // Tell the system which physical network carries the tunnel so
                    // Wi-Fi <-> mobile switches do not leave stale sockets.
                    lastUnderlyingNetwork?.let { net ->
                        runCatching { setUnderlyingNetworks(arrayOf(net)) }
                    }
                    // Publish the local proxy endpoint so the main process can route
                    // its own traffic (subscription sync) through the VPN.
                    LocalProxyState.publish(this@XrayVpnService, effectiveHttpPort, localSecret)
                    val notifManager = getSystemService(NotificationManager::class.java)
                    notifManager.notify(
                        NOTIFICATION_ID,
                        buildNotification(
                            title = getString(R.string.notif_connected_title),
                            subtitle = "${payload.profileName} • ${payload.protocol.displayName}"
                        )
                    )

                    startStatsPolling()
                }
            } catch (err: CancellationException) {
                if (acquiredMutex) {
                    withContext(NonCancellable) {
                        runCatching { activeCoreStart?.await() }
                        tearDownTunAndEngines()
                        previousHevJobJoin()
                    }
                }
                throw err
            }
        }
        connectJob = job
    }

    /**
     * Rebuilds the launch payload from the Room database and DataStore when
     * the on-disk payload is missing. Runs in the :vpn process; Room is
     * shared between processes and settings come from the cross-process
     * SettingsSnapshot file.
     */
    private suspend fun rebuildPayloadFromDatabase(requestedProfileId: Long): VpnLaunchPayload? = runCatching {
        val db = com.xraypulse.app.data.local.AppDatabase.getInstance(this)
        // Do not open DataStore here: it is single-process and this runs in
        // :vpn. The main process keeps a fresh snapshot on disk instead.
        val settings = com.xraypulse.app.data.local.SettingsSnapshot.read(this)
            ?: com.xraypulse.app.model.AppSettings()
        // Never auto-connect to an arbitrary "first" server: Always-on VPN
        // and system restarts only start with an explicitly chosen target.
        val profile = when (val resolution = LaunchProfileResolver.resolve(
            db.serverProfileDao(), requestedProfileId, settings
        )) {
            is LaunchProfileResolution.Found -> resolution.profile
            LaunchProfileResolution.NoProfiles -> return@runCatching null
            LaunchProfileResolution.NoAutoTarget -> {
                VpnSessionManager.setError(getString(R.string.error_no_profile_for_autoconnect))
                return@runCatching null
            }
        }
        if (com.xraypulse.app.data.xray.XrayConfigBuilder.validateLaunchProfile(profile) != null) {
            VpnSessionManager.setError(getString(R.string.error_insecure_tls_unsupported))
            return@runCatching null
        }
        val customRules = db.routingRuleDao().getEnabledOnce()
        val configJson = com.xraypulse.app.data.xray.XrayConfigBuilder
            .buildFullConfig(profile, settings, customRules)
        VpnLaunchPayload(
            profileId = profile.id,
            profileName = profile.name,
            protocol = profile.protocol,
            endpoint = "${profile.address}:${profile.port}",
            configJson = configJson,
            primaryDns = settings.primaryDns,
            secondaryDns = settings.secondaryDns,
            socksPort = settings.socksPort,
            mtu = settings.mtu,
            enableIpv6 = settings.enableIpv6,
            splitTunnelMode = settings.splitTunnelMode,
            splitTunnelPackages = settings.splitTunnelPackages
        )
    }.getOrNull()

    private fun establishTun(payload: VpnLaunchPayload): ParcelFileDescriptor? {
        return runCatching {
            val effectiveMtu = payload.mtu.coerceIn(1280, 9000)
            val builder = Builder()
                .setSession("XRay Pulse")
                .setMtu(effectiveMtu)
                .addAddress("198.18.0.1", 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(payload.primaryDns.ifBlank { "1.1.1.1" })

            if (payload.secondaryDns.isNotBlank()) {
                builder.addDnsServer(payload.secondaryDns)
            }

            // Always route IPv6 into the TUN as well: leaving ::/0 unrouted lets
            // apps bypass the tunnel over IPv6 (IPv6 leak).
            builder.addAddress("fd00::1", 126)
            builder.addRoute("::", 0)

            when (payload.splitTunnelMode) {
                SplitTunnelMode.DISABLED -> {
                    runCatching { builder.addDisallowedApplication(packageName) }
                }
                SplitTunnelMode.BYPASS_SELECTED -> {
                    runCatching { builder.addDisallowedApplication(packageName) }
                    payload.splitTunnelPackages.forEach { pkg ->
                        if (pkg != packageName) {
                            runCatching { builder.addDisallowedApplication(pkg) }
                        }
                    }
                }
                SplitTunnelMode.ONLY_SELECTED -> {
                    val allowed = payload.splitTunnelPackages.filter { it != packageName }
                    var addedCount = 0
                    if (allowed.isNotEmpty()) {
                        allowed.forEach { pkg ->
                            runCatching { builder.addAllowedApplication(pkg) }.onSuccess { addedCount++ }
                        }
                    }
                    if (addedCount == 0) {
                        // Empty list or no package could be allowed: tunneling everything
                        // in this mode would be dangerous and silent.
                        VpnSessionManager.setError(getString(R.string.error_no_apps_selected))
                        return@runCatching null
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                builder.setMetered(false)
            }

            builder.establish()
        }.onFailure { err ->
            VpnSessionManager.appendLog("TUN Builder error: ${err.message}")
        }.getOrNull()
    }

    private suspend fun previousHevJobJoin() {
        val job = hevJob ?: return
        withTimeoutOrNull(1500L) { job.join() }
        hevJob = null
    }

    /** Waits until the local SOCKS port accepts connections. False on timeout. */
    private suspend fun waitForLocalSocksPort(port: Int): Boolean {
        val deadline = System.currentTimeMillis() + 1500L
        while (System.currentTimeMillis() < deadline) {
            val ready = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 150)
                }
                true
            }.getOrDefault(false)
            if (ready) return true
            delay(30L)
        }
        return false
    }

    /**
     * Ask the kernel for a free ephemeral port instead of guessing, so we can
     * never collide with another app's listener. Retried if it clashes with
     * the already-picked SOCKS port.
     */
    private fun findFreePort(exclude: Int = -1): Int {
        repeat(10) {
            val socket = java.net.ServerSocket(0)
            val port = socket.localPort
            runCatching { socket.close() }
            if (port > 0 && port != exclude) return port
        }
        // Extremely unlikely fallback.
        return 20000 + SecureRandom().nextInt(20000)
    }

    private fun newLocalSecret(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        val sb = StringBuilder(48)
        for (b in bytes) sb.append("%02x".format(b))
        return sb.toString()
    }

    /**
     * Runtime patches applied to the launch config, parsing the JSON once:
     * local SOCKS/HTTP inbound auth (random per-launch credentials and ports)
     * and the Xray core "log.error" pointed at a per-launch file in cacheDir
     * (the tailer below streams new lines into the app log).
     */
    private fun patchRuntimeConfig(
        configJson: String,
        socksPort: Int,
        httpPort: Int,
        secret: String,
        logFile: File
    ): String {
        return runCatching {
            val root = org.json.JSONObject(configJson)
            val inbounds = root.optJSONArray("inbounds")
            if (inbounds != null) {
                for (i in 0 until inbounds.length()) {
                    val inbound = inbounds.getJSONObject(i)
                    val settings = inbound.optJSONObject("settings") ?: continue
                    when (inbound.optString("tag")) {
                        "socks" -> {
                            inbound.put("port", socksPort)
                            settings.put("auth", "password")
                            settings.put("accounts", org.json.JSONArray().put(org.json.JSONObject().put("user", "pulse").put("pass", secret)))
                        }
                        "http" -> {
                            inbound.put("port", httpPort)
                            settings.put("accounts", org.json.JSONArray().put(org.json.JSONObject().put("user", "pulse").put("pass", secret)))
                        }
                    }
                }
            }
            val log = root.optJSONObject("log") ?: org.json.JSONObject().also { root.put("log", it) }
            log.put("error", logFile.absolutePath)
            root.toString()
        }.onFailure {
            VpnSessionManager.appendLog("Failed to apply runtime config patches: " + it.message)
        }.getOrDefault(configJson)
    }

    /**
     * While the service runs, read newly appended bytes of the Xray error log
     * once per second and mirror them into the app log with an [xray] prefix.
     * Volume is capped per tick and rate-limited per minute window (the window
     * resets automatically, so tailing never stops for the rest of the session)
     * so debug logging cannot flood it; error/warn lines are never suppressed.
     */
    private fun startXrayLogTailing(logFile: File) {
        xrayLogJob?.cancel()
        xrayLogJob = serviceScope.launch {
            var offset = 0L
            var windowStartMs = 0L
            var windowAppendedBytes = 0L
            while (isActive) {
                delay(1000L)
                // Tailing only matters while something can display the log:
                // skip the file read while the screen is off. On screen-on the
                // accumulated chunk is read (volume is capped per tick).
                if (!screenInteractive) continue
                val nowMs = System.currentTimeMillis()
                if (nowMs - windowStartMs >= TAIL_RATE_WINDOW_MS) {
                    windowStartMs = nowMs
                    windowAppendedBytes = 0L
                }
                val appended = runCatching {
                    if (!logFile.exists()) return@runCatching ""
                    val length = logFile.length()
                    if (length < offset) offset = 0L // truncated or recreated
                    if (length == offset) return@runCatching ""
                    val toRead = (length - offset).coerceAtMost(MAX_TAIL_CHUNK_BYTES).toInt()
                    val bytes = ByteArray(toRead)
                    java.io.RandomAccessFile(logFile, "r").use { raf ->
                        raf.seek(offset)
                        val read = raf.read(bytes)
                        if (read <= 0) return@runCatching ""
                        offset += read
                        String(bytes, 0, read, Charsets.UTF_8)
                    }
                }.getOrDefault("")
                if (appended.isEmpty()) continue
                val overBudget = windowAppendedBytes > MAX_TAIL_WINDOW_BYTES
                windowAppendedBytes += emitXrayLogLines(appended, suppressRegular = overBudget)
            }
        }
    }

    private fun emitXrayLogLines(text: String, suppressRegular: Boolean): Int {
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        var emittedChars = 0
        var regularEmitted = 0
        var suppressed = 0
        for (line in lines) {
            // Errors, warnings and crashes are important: never suppress them.
            val important = line.contains("error", ignoreCase = true) ||
                line.contains("warn", ignoreCase = true) ||
                line.contains("exception", ignoreCase = true)
            if (!important) {
                val limit = if (suppressRegular) 0 else MAX_TAIL_LINES_PER_TICK
                if (regularEmitted >= limit) {
                    suppressed++
                    continue
                }
                regularEmitted++
            }
            VpnSessionManager.appendLog("[xray] " + line)
            emittedChars += line.length
        }
        if (suppressed > 0) {
            val note = if (suppressRegular) {
                "[xray] log tail rate limited; routine lines suppressed until the window resets"
            } else {
                "[xray] (" + suppressed + " routine lines suppressed)"
            }
            VpnSessionManager.appendLog(note)
            emittedChars += note.length
        }
        return emittedChars
    }

    private fun writeHevTunnelConfig(payload: VpnLaunchPayload, localSecret: String): File {
        val file = File(cacheDir, "hev-socks5-tunnel.yml")
        file.writeText(buildHevTunnelConfigYaml(payload, localSecret))
        return file
    }

    /**
     * Kill switch: движок туннеля (hev или ядро) погиб после подключения.
     * TUN остаётся поднятым до ручного отключения — трафик приложений
     * блокируется в мёртвом интерфейсе вместо того, чтобы уходить напрямую.
     * Гасим движки и поллеры, оставляем сервис и уведомление в состоянии
     * ошибки; повторное подключение или «Отключить» завершают сессию штатно.
     */
    private fun killSwitchOnEngineFailure(message: String) {
        VpnSessionManager.setError(message)
        VpnSessionManager.appendLog("Kill switch: TUN stays up so traffic cannot bypass the dead tunnel")
        activeCoreStart = null
        lastUnderlyingNetwork = null
        LocalProxyState.clear(this)
        statsJob?.cancel()
        statsJob = null
        xrayLogJob?.cancel()
        xrayLogJob = null
        serviceScope.launch {
            runCatching { TProxyService.TProxyStopService() }
            runCatching { coreBridge.stopCore() }
        }
        val notifManager = getSystemService(NotificationManager::class.java)
        notifManager.notify(
            NOTIFICATION_ID,
            buildNotification(
                title = getString(R.string.notif_kill_switch_title),
                subtitle = message
            )
        )
    }

    private fun startStatsPolling() {
        statsJob?.cancel()
        statsJob = serviceScope.launch {
            var lastSampleAtMs = System.currentTimeMillis()
            var lastRx = 0L
            var lastTx = 0L
            var initializedBaseline = false
            var lastEmittedSpeedNonZero = false
            while (isActive) {
                delay(1000L)
                // Ядро погибло при живом интерфейсе: переводим в ошибку и
                // включаем kill switch, иначе UI продолжал бы показывать
                // «Подключено» поверх нерабочего туннеля.
                if (VpnSessionManager.state.value.status == VpnStatus.CONNECTED &&
                    !coreBridge.isRunning()
                ) {
                    VpnSessionManager.appendLog("Xray core is no longer running while the tunnel is up")
                    killSwitchOnEngineFailure("Xray-core stopped unexpectedly")
                    return@launch
                }
                val hevStats = runCatching { TProxyService.TProxyGetStats() }.getOrNull()
                if (hevStats != null && hevStats.size >= 4) {
                    // TProxyGetStats returns monotonic cumulative session counters:
                    // [txPackets, txBytes, rxPackets, rxBytes]
                    val currTx = hevStats[1].coerceAtLeast(0L)
                    val currRx = hevStats[3].coerceAtLeast(0L)
                    val nowMs = System.currentTimeMillis()
                    val elapsedMs = (nowMs - lastSampleAtMs).coerceAtLeast(1L)
                    lastSampleAtMs = nowMs

                    val wasInitialized = initializedBaseline
                    val rxPerSec: Long
                    val txPerSec: Long
                    if (!wasInitialized || currRx < lastRx || currTx < lastTx) {
                        initializedBaseline = true
                        rxPerSec = 0L
                        txPerSec = 0L
                    } else {
                        rxPerSec = ((currRx - lastRx) * 1000L) / elapsedMs
                        txPerSec = ((currTx - lastTx) * 1000L) / elapsedMs
                    }
                    val totalsChanged = currRx != lastRx || currTx != lastTx
                    lastRx = currRx
                    lastTx = currTx
                    lastPublishedTraffic = longArrayOf(rxPerSec, txPerSec, currRx, currTx)
                    if (!screenInteractive) {
                        // Screen off: keep the counters local, do not wake the
                        // main process with a broadcast every second.
                        continue
                    }
                    if (!wasInitialized || totalsChanged || lastEmittedSpeedNonZero) {
                        VpnSessionManager.updateTraffic(
                            rxPerSec = rxPerSec,
                            txPerSec = txPerSec,
                            totalRx = currRx,
                            totalTx = currTx
                        )
                        lastEmittedSpeedNonZero = rxPerSec > 0L || txPerSec > 0L
                    }
                }
            }
        }
    }

    private fun stopVpnTunnel() {
        val myGeneration = tunnelGeneration.incrementAndGet()
        intentionalStop = true
        // Cancel an in-flight connect before taking the mutex: its engines are
        // torn down by its own cancellation handler, and it releases the mutex
        // instead of continuing to run against a dead generation.
        connectJob?.cancel()
        VpnSessionManager.setDisconnecting()
        serviceScope.launch {
            val stopped = withTimeoutOrNull(STOP_TEARDOWN_TIMEOUT_MS) {
                tunnelMutex.withLock {
                    if (myGeneration != tunnelGeneration.get()) return@withLock
                    // hev ещё держит fd TUN: сначала TProxyStopService(), и
                    // только потом close() — иначе дескриптор закрывается под
                    // работающим туннелем.
                    tearDownTunAndEngines(stopCore = false, stopTProxy = true)
                    previousHevJobJoin()
                    // The payload holds proxy credentials; do not keep it on disk while
                    // the VPN is not running.
                    runCatching { File(filesDir, "vpn_launch_payload.json").delete() }
                    // User-visible state first; the native stop calls below can
                    // block for seconds or hang.
                    VpnSessionManager.setDisconnected()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    // Run the core stop in its own coroutine and only wait a
                    // bounded time, so a wedged stopLoop cannot hang the
                    // disconnect. The mutex stays held while we wait, so a new
                    // startVpnTunnel cannot begin until the stop finished or we
                    // gave up waiting; on timeout the background job keeps
                    // stopping the old core.
                    val engineStopJob = serviceScope.launch {
                        runCatching { coreBridge.stopCore() }
                    }
                    withTimeoutOrNull(ENGINE_STOP_JOIN_TIMEOUT_MS) { engineStopJob.join() }
                    stopSelf()
                }
                true
            }
            if (stopped != true && myGeneration == tunnelGeneration.get()) {
                // Teardown did not finish in time: the mutex is held by a stuck
                // connect, or a native stop call never returned. Stop the
                // tunnel engine first (it owns the TUN fd), then close the TUN
                // so no traffic bypasses, force the final state and stop the
                // service instead of hanging in "Disconnecting…" forever.
                VpnSessionManager.appendLog("Disconnect teardown timed out; forcing stop")
                // Clear every published/shared piece of state before ending the process.
                runCatching { LocalProxyState.clear(this@XrayVpnService) }
                runCatching { File(filesDir, "vpn_launch_payload.json").delete() }
                runCatching { TProxyService.TProxyStopService() }
                runCatching { vpnInterface?.close() }
                vpnInterface = null
                VpnSessionManager.setDisconnected()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                // Best effort only: may block, but the service is already stopped.
                coreBridge.stopCore()
                // This service only ever runs in the :vpn process (see the
                // manifest). The user-visible state is already resolved and the
                // TUN is closed, so a wedged native call would only leave a dead
                // process with a stuck core in memory: end it.
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    /**
     * Fast teardown: stop the tunnel engine, close the TUN immediately (no
     * traffic can bypass while the rest winds down), cancel the pollers, and
     * only then stop the core, which can block for seconds. Callers that need
     * the user-visible disconnected state as early as possible pass
     * stopCore = false and stop the core themselves at the right point; the
     * same applies to stopTProxy for callers that run the native stops in
     * their own coroutine.
     */
    private fun tearDownTunAndEngines(stopCore: Boolean = true, stopTProxy: Boolean = true) {
        activeCoreStart = null
        lastUnderlyingNetwork = null
        lastPublishedTraffic = null
        LocalProxyState.clear(this)
        statsJob?.cancel()
        statsJob = null
        xrayLogJob?.cancel()
        xrayLogJob = null
        if (stopTProxy) runCatching { TProxyService.TProxyStopService() }
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        if (stopCore) coreBridge.stopCore()
    }

    private fun pushLatestTraffic() {
        lastPublishedTraffic?.let { t ->
            if (t.size == 4) VpnSessionManager.updateTraffic(t[0], t[1], t[2], t[3])
        }
    }

    private fun registerScreenStateReceiver() {
        if (screenStateReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenInteractive = false
                        VpnSessionManager.screenInteractive = false
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenInteractive = true
                        VpnSessionManager.screenInteractive = true
                        pushLatestTraffic()
                    }
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                this,
                receiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_SCREEN_ON)
                },
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            screenStateReceiver = receiver
        }.onFailure {
            VpnSessionManager.appendLog("Screen state receiver registration failed: " + it.message)
        }
    }

    private fun unregisterScreenStateReceiver() {
        val receiver = screenStateReceiver ?: return
        screenStateReceiver = null
        runCatching { unregisterReceiver(receiver) }
    }

    /**
     * Tracks the default network so the tunnel follows Wi-Fi <-> mobile
     * switches: without setUnderlyingNetworks the system may keep routing the
     * tunnel over the old network until its sockets time out, which shows up
     * as a frozen connection right after a network change.
     */
    private fun registerNetworkCallbacks() {
        if (networkCallback != null) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                updateUnderlyingNetworks(network)
            }

            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                updateUnderlyingNetworks(network)
            }
        }
        // registerDefaultNetworkCallback is available since API 24 (minSdk).
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
            networkCallback = callback
        }.onFailure {
            VpnSessionManager.appendLog("Network callback registration failed: " + it.message)
        }
    }

    private fun unregisterNetworkCallbacks() {
        val callback = networkCallback ?: return
        networkCallback = null
        lastUnderlyingNetwork = null
        getSystemService(ConnectivityManager::class.java)?.let { cm ->
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }

    private fun updateUnderlyingNetworks(network: Network) {
        if (VpnSessionManager.state.value.status != VpnStatus.CONNECTED) return
        if (network == lastUnderlyingNetwork) return
        lastUnderlyingNetwork = network
        runCatching {
            setUnderlyingNetworks(arrayOf(network))
            VpnSessionManager.appendLog("Default network changed: underlying networks updated")
        }.onFailure {
            VpnSessionManager.appendLog("setUnderlyingNetworks failed: " + it.message)
        }
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(title: String, subtitle: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, XrayVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_xr)
            .setColor(0xFF4F51FA.toInt())
            .setContentTitle(title)
            .setContentText(subtitle)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.action_disconnect), stopIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    companion object {
        const val ACTION_START = "com.xraypulse.app.vpn.START"
        const val ACTION_STOP = "com.xraypulse.app.vpn.STOP"
        const val ACTION_QUERY_STATE = "com.xraypulse.app.vpn.QUERY_STATE"
        const val ACTION_STATE_CHANNEL = "com.xraypulse.app.vpn.STATE_CHANNEL"
        const val MSG_STATE_SUBSCRIBE = 1003
        const val MSG_STATE_UNSUBSCRIBE = 1004
        const val MSG_STATE_RESULT = 1005
        const val MSG_LOG_LINES = 1006
        const val ACTION_PING_SERVICE = "com.xraypulse.app.vpn.PING_SERVICE"
        const val MSG_PING_REQUEST = 1001
        const val MSG_PING_RESULT = 1002
        const val EXTRA_PING_CONFIG = "extra_ping_config"
        const val EXTRA_PING_HOST = "extra_ping_host"
        const val EXTRA_PING_PORT = "extra_ping_port"
        const val EXTRA_PING_LATENCY_MS = "extra_ping_latency_ms"
        const val EXTRA_PROFILE_ID = "extra_profile_id"
        private const val CHANNEL_ID = "xray_pulse_vpn_channel"
        private const val NOTIFICATION_ID = 4201
        private const val STOP_TEARDOWN_TIMEOUT_MS = 5_000L
        private const val ENGINE_STOP_JOIN_TIMEOUT_MS = 2_500L
        private const val MAX_TAIL_CHUNK_BYTES = 128L * 1024L
        private const val MAX_TAIL_LINES_PER_TICK = 40
        private const val MAX_TAIL_WINDOW_BYTES = 2L * 1024L * 1024L
        private const val TAIL_RATE_WINDOW_MS = 60_000L

        internal fun buildHevTunnelConfigYaml(payload: VpnLaunchPayload, localSecret: String = ""): String {
            val effectiveMtu = payload.mtu.coerceIn(1280, 9000)
            val effectiveSocksPort = payload.socksPort.coerceIn(1024, 65535)
            return buildString {
                appendLine("tunnel:")
                appendLine("  mtu: $effectiveMtu")
                appendLine("  ipv4: 198.18.0.1")
                appendLine("  ipv6: 'fd00::1'")
                appendLine("socks5:")
                appendLine("  port: $effectiveSocksPort")
                appendLine("  address: 127.0.0.1")
                if (localSecret.isNotBlank()) {
                    appendLine("  username: pulse")
                    appendLine("  password: $localSecret")
                }
                appendLine("  udp: 'udp'")
                appendLine("misc:")
                appendLine("  task-stack-size: 81920")
            }
        }

        fun start(context: Context, profileId: Long) {
            val intent = Intent(context, XrayVpnService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PROFILE_ID, profileId)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, XrayVpnService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.startService(intent)
            }.onFailure {
                VpnSessionManager.setDisconnected()
            }
        }
    }
}
