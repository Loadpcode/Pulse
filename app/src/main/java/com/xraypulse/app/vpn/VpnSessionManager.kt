package com.xraypulse.app.vpn

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.core.content.ContextCompat
import com.xraypulse.app.data.local.ServerProfileEntity
import com.xraypulse.app.model.VpnProtocol
import com.xraypulse.app.model.VpnSessionState
import com.xraypulse.app.model.VpnStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object VpnSessionManager {
    private const val MAX_LOG_LINES = 300
    private const val LOG_FLUSH_INTERVAL_MS = 500L
    private const val DISCONNECT_WATCHDOG_MS = 12_000L
    private const val ACTION_VPN_STATE_CHANGED = "com.xraypulse.app.vpn.ACTION_VPN_STATE_CHANGED"
    private const val ACTION_VPN_LOG = "com.xraypulse.app.vpn.ACTION_VPN_LOG"
    private const val EXTRA_STATUS = "status"
    private const val EXTRA_PROFILE_ID = "profile_id"
    private const val EXTRA_PROFILE_NAME = "profile_name"
    private const val EXTRA_PROTOCOL = "protocol"
    private const val EXTRA_ENDPOINT = "endpoint"
    private const val EXTRA_STARTED_AT = "started_at"
    private const val EXTRA_ERROR_MESSAGE = "error_message"
    private const val EXTRA_ERROR_NONCE = "error_nonce"
    private const val EXTRA_RX_BPS = "rx_bps"
    private const val EXTRA_TX_BPS = "tx_bps"
    private const val EXTRA_TOTAL_RX = "total_rx"
    private const val EXTRA_TOTAL_TX = "total_tx"
    private const val EXTRA_XRAY_VERSION = "xray_version"
    private const val EXTRA_LOG_LINES = "log_lines"
    private const val EXTRA_LOGS_SNAPSHOT = "logs_snapshot"

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val SENSITIVE_CONFIG_KEYS = setOf("id", "password", "pass", "privateKey", "psk")

    private val _state = MutableStateFlow(VpnSessionState())
    val state: StateFlow<VpnSessionState> = _state.asStateFlow()

    /** Per-second tunnel traffic, kept apart from the status-only session state. */
    data class TrafficStats(
        val rxBytesPerSec: Long = 0L,
        val txBytesPerSec: Long = 0L,
        val totalRxBytes: Long = 0L,
        val totalTxBytes: Long = 0L
    )

    private val _traffic = MutableStateFlow(TrafficStats())

    /**
     * Per-second traffic counters. Subscribers that only care about status
     * (screens, the tile) keep collecting [state], which no longer changes
     * every second while traffic flows.
     */
    val traffic: StateFlow<TrafficStats> = _traffic.asStateFlow()

    private val watchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var disconnectWatchdog: Job? = null

    /**
     * Grace period after which a stuck "Disconnecting…" state is forced to
     * DISCONNECTED. Kept as a var so tests can shorten it.
     */
    @Volatile
    internal var disconnectWatchdogTimeoutMs: Long = DISCONNECT_WATCHDOG_MS

    @Volatile
    private var vpnAppContext: Context? = null

    @Volatile
    private var mainAppContext: Context? = null

    /**
     * Mirrors the :vpn service's screen state (see XrayVpnService). Log batches
     * are not delivered while the screen is off: a subscribed UI receives a
     * full logs snapshot on subscribe anyway, and nothing else can display them.
     */
    @Volatile
    internal var screenInteractive: Boolean = true

    @Volatile
    private var mainReceiverRegistered = false

    fun initVpnProcess(context: Context) {
        vpnAppContext = context.applicationContext
    }

    fun initMainProcess(context: Context) {
        mainAppContext = context.applicationContext
        if (mainReceiverRegistered) return
        synchronized(this) {
            if (mainReceiverRegistered) return
            val appCtx = context.applicationContext
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    when (intent?.action) {
                        ACTION_VPN_LOG -> {
                            val lines = intent.getStringArrayListExtra(EXTRA_LOG_LINES) ?: return
                            appendLogLines(lines)
                        }

                        ACTION_VPN_STATE_CHANGED -> {
                            applyStateBundle(intent.extras)
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(ACTION_VPN_STATE_CHANGED)
                addAction(ACTION_VPN_LOG)
            }
            ContextCompat.registerReceiver(
                appCtx,
                receiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            mainReceiverRegistered = true
        }
    }

    // ------------------------------------------------------------------
    // Direct state channel (Messenger instead of broadcast)
    //
    // While the UI is visible it binds to the :vpn service (see
    // connectStateChannel) and per-second state updates travel over a
    // Messenger, skipping the system_server round trip and per-tick
    // broadcast scheduling. Broadcasts remain the fallback whenever no
    // subscriber is connected (background, tile-only, failed send).
    // ------------------------------------------------------------------

    private val stateSubscribers = ArrayList<Messenger>()

    @Volatile
    private var stateChannelConnection: ServiceConnection? = null

    @Volatile
    private var serviceStateMessenger: Messenger? = null

    @Volatile
    private var clientStateMessenger: Messenger? = null

    /** :vpn process: register a state-channel subscriber (the UI's Messenger). */
    fun registerStateSubscriber(messenger: Messenger) {
        synchronized(stateSubscribers) {
            if (!stateSubscribers.contains(messenger)) stateSubscribers.add(messenger)
        }
    }

    fun unregisterStateSubscriber(messenger: Messenger) {
        synchronized(stateSubscribers) { stateSubscribers.remove(messenger) }
    }

    /** :vpn process: drop all subscribers (service is going away). */
    fun clearStateSubscribers() {
        synchronized(stateSubscribers) { stateSubscribers.clear() }
    }

    /** Main process: bind to the VPN service and receive state over a Messenger. */
    fun connectStateChannel(context: Context) {
        if (stateChannelConnection != null) return
        val appCtx = context.applicationContext
        val client = Messenger(
            object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    when (msg.what) {
                        XrayVpnService.MSG_STATE_RESULT -> applyStateBundle(msg.data)
                        XrayVpnService.MSG_LOG_LINES -> appendLogLines(
                            msg.data.getStringArrayList(EXTRA_LOG_LINES).orEmpty()
                        )
                    }
                }
            }
        )
        clientStateMessenger = client
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                val messenger = service?.let { Messenger(it) } ?: return
                serviceStateMessenger = messenger
                runCatching {
                    val subscribe = Message.obtain(null, XrayVpnService.MSG_STATE_SUBSCRIBE)
                    subscribe.replyTo = client
                    messenger.send(subscribe)
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                // Канал состояния привязан только к работающему сервису, так
                // что этот колбэк срабатывает ровно при незапланированной
                // гибели процесса :vpn — UI не должен оставаться в «Подключено».
                val status = _state.value.status
                if (status == VpnStatus.CONNECTED || status == VpnStatus.CONNECTING) {
                    setError(appCtx.getString(com.xraypulse.app.R.string.error_vpn_process_died))
                }
            }
        }
        stateChannelConnection = conn
        // No AUTO_CREATE: the channel only attaches to an already running
        // service; otherwise broadcasts keep working as before.
        val bound = runCatching {
            appCtx.bindService(
                Intent(appCtx, XrayVpnService::class.java).apply { action = XrayVpnService.ACTION_STATE_CHANNEL },
                conn,
                0
            )
        }.getOrDefault(false)
        if (!bound) {
            stateChannelConnection = null
            serviceStateMessenger = null
            clientStateMessenger = null
        }
    }

    /** Main process: unsubscribe and unbind the state channel. */
    fun disconnectStateChannel(context: Context) {
        val conn = stateChannelConnection ?: return
        stateChannelConnection = null
        runCatching {
            val messenger = serviceStateMessenger
            val client = clientStateMessenger
            if (messenger != null && client != null) {
                val unsubscribe = Message.obtain(null, XrayVpnService.MSG_STATE_UNSUBSCRIBE)
                unsubscribe.replyTo = client
                messenger.send(unsubscribe)
            }
        }
        serviceStateMessenger = null
        clientStateMessenger = null
        runCatching { context.applicationContext.unbindService(conn) }
    }

    @Volatile
    private var pendingSyncConnection: ServiceConnection? = null

    fun syncFromRunningService(context: Context) {
        val appCtx = context.applicationContext
        pendingSyncConnection?.let { prev ->
            runCatching { appCtx.unbindService(prev) }
            pendingSyncConnection = null
        }
        val intent = Intent(appCtx, XrayVpnService::class.java).apply {
            action = XrayVpnService.ACTION_QUERY_STATE
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (pendingSyncConnection === this) {
                    pendingSyncConnection = null
                }
                runCatching { appCtx.unbindService(this) }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (pendingSyncConnection === this) {
                    pendingSyncConnection = null
                }
            }
        }
        pendingSyncConnection = conn
        runCatching {
            val bound = appCtx.bindService(intent, conn, 0)
            if (!bound) {
                pendingSyncConnection = null
            }
        }.onFailure {
            pendingSyncConnection = null
        }
    }

    /**
     * Applies an incoming cross-process state snapshot (from a broadcast or
     * the Messenger channel) to the local flows.
     */
    private fun applyStateBundle(bundle: Bundle?) {
        if (bundle == null) return
        val statusName = bundle.getString(EXTRA_STATUS) ?: return
        val status = runCatching { VpnStatus.valueOf(statusName) }.getOrNull() ?: return
        val profileId = bundle.getLong(EXTRA_PROFILE_ID, -1L).takeIf { it > 0L }
        val profileName = bundle.getString(EXTRA_PROFILE_NAME)
        val protocol = bundle.getString(EXTRA_PROTOCOL)?.let { name ->
            runCatching { VpnProtocol.valueOf(name) }.getOrNull()
        }
        val endpoint = bundle.getString(EXTRA_ENDPOINT)
        val startedAt = bundle.getLong(EXTRA_STARTED_AT, 0L)
        val errorMsg = bundle.getString(EXTRA_ERROR_MESSAGE)
        val errorNonce = bundle.getLong(EXTRA_ERROR_NONCE, currentErrorNonceFallback(status))
        val rxBps = bundle.getLong(EXTRA_RX_BPS, 0L)
        val txBps = bundle.getLong(EXTRA_TX_BPS, 0L)
        val totalRx = bundle.getLong(EXTRA_TOTAL_RX, 0L)
        val totalTx = bundle.getLong(EXTRA_TOTAL_TX, 0L)
        val xrayVersion = bundle.getString(EXTRA_XRAY_VERSION)
        val logsSnapshot = bundle.getStringArrayList(EXTRA_LOGS_SNAPSHOT)

        val prev = _state.value
        _state.update { current ->
            val resolvedLogs = if (!logsSnapshot.isNullOrEmpty() &&
                (current.logs.isEmpty() || logsSnapshot.size > current.logs.size)
            ) {
                logsSnapshot.takeLast(MAX_LOG_LINES)
            } else {
                current.logs
            }
            current.copy(
                status = status,
                activeProfileId = profileId ?: current.activeProfileId,
                activeProfileName = profileName ?: current.activeProfileName,
                activeProtocol = protocol ?: current.activeProtocol,
                activeEndpoint = endpoint ?: current.activeEndpoint,
                startedAtMillis = startedAt,
                errorMessage = errorMsg,
                errorNonce = if (errorNonce > 0L) errorNonce else current.errorNonce,
                xrayVersion = xrayVersion ?: current.xrayVersion,
                logs = resolvedLogs
            )
        }
        _traffic.value = TrafficStats(
            rxBytesPerSec = rxBps,
            txBytesPerSec = txBps,
            totalRxBytes = totalRx,
            totalTxBytes = totalTx
        )
        if (prev.status != status || (profileId != null && prev.activeProfileId != profileId)) {
            val appCtx = mainAppContext ?: return
            XrayQuickSettingsTileService.requestTileUpdate(appCtx)
        }
    }

    fun broadcastCurrentState(notifyTile: Boolean = false, includeLogs: Boolean = false) {
        val current = _state.value
        val data = buildStateData(current, includeLogs)
        // Prefer direct Messenger subscribers (main process UI): no
        // system_server round trip, no per-tick broadcast scheduling.
        val subscribers = synchronized(stateSubscribers) { stateSubscribers.toList() }
        if (subscribers.isNotEmpty()) {
            var allDelivered = true
            for (subscriber in subscribers) {
                val message = Message.obtain(null, XrayVpnService.MSG_STATE_RESULT)
                message.data = data
                val sent = runCatching { subscriber.send(message) }.isSuccess
                if (!sent) {
                    // Dead binder: drop the subscriber so later updates fall
                    // back to the broadcast path.
                    unregisterStateSubscriber(subscriber)
                }
                allDelivered = allDelivered && sent
            }
            if (allDelivered) {
                if (notifyTile) notifyTileUpdate()
                return
            }
        }
        val ctx = vpnAppContext ?: mainAppContext
        if (ctx != null && vpnAppContext != null) {
            val intent = Intent(ACTION_VPN_STATE_CHANGED).apply {
                setPackage(ctx.packageName)
                putExtras(data)
            }
            runCatching { ctx.sendBroadcast(intent) }
        }
        if (notifyTile) notifyTileUpdate()
    }

    private fun buildStateData(current: VpnSessionState, includeLogs: Boolean): Bundle {
        val traffic = _traffic.value
        return Bundle().apply {
            putString(EXTRA_STATUS, current.status.name)
            putLong(EXTRA_PROFILE_ID, current.activeProfileId ?: -1L)
            putString(EXTRA_PROFILE_NAME, current.activeProfileName)
            putString(EXTRA_PROTOCOL, current.activeProtocol?.name)
            putString(EXTRA_ENDPOINT, current.activeEndpoint)
            putLong(EXTRA_STARTED_AT, current.startedAtMillis)
            putString(EXTRA_ERROR_MESSAGE, current.errorMessage)
            putLong(EXTRA_ERROR_NONCE, current.errorNonce)
            putLong(EXTRA_RX_BPS, traffic.rxBytesPerSec)
            putLong(EXTRA_TX_BPS, traffic.txBytesPerSec)
            putLong(EXTRA_TOTAL_RX, traffic.totalRxBytes)
            putLong(EXTRA_TOTAL_TX, traffic.totalTxBytes)
            putString(EXTRA_XRAY_VERSION, current.xrayVersion)
            if (includeLogs && current.logs.isNotEmpty()) {
                putStringArrayList(EXTRA_LOGS_SNAPSHOT, ArrayList(current.logs))
            }
        }
    }

    private fun notifyTileUpdate() {
        val tileCtx = mainAppContext ?: vpnAppContext
        if (tileCtx != null) {
            XrayQuickSettingsTileService.requestTileUpdate(tileCtx)
        }
    }

    fun setXrayVersion(version: String) {
        _state.update { it.copy(xrayVersion = version) }
        broadcastCurrentState(notifyTile = false)
    }

    fun setConnecting(profile: ServerProfileEntity, configJson: String) {
        setConnecting(
            profileId = profile.id,
            profileName = profile.name,
            protocol = profile.protocol,
            endpoint = "${profile.address}:${profile.port}",
            configJson = configJson
        )
    }

    fun setConnecting(
        profileId: Long,
        profileName: String,
        protocol: VpnProtocol,
        endpoint: String,
        configJson: String
    ) {
        disconnectWatchdog?.cancel()
        _state.update {
            it.copy(
                status = VpnStatus.CONNECTING,
                activeProfileId = profileId,
                activeProfileName = profileName,
                activeProtocol = protocol,
                activeEndpoint = endpoint,
                errorMessage = null,
                rxBytesPerSec = 0L,
                txBytesPerSec = 0L,
                totalRxBytes = 0L,
                totalTxBytes = 0L,
                // The masked config preview is computed lazily by
                // updatePreviewConfig (the diagnostics screen refreshes it on
                // open); no config work on the connect path.
                lastGeneratedConfig = ""
            )
        }
        _traffic.value = TrafficStats()
        appendLog("Connecting to $profileName (${protocol.displayName} $endpoint)...")
        broadcastCurrentState(notifyTile = true)
    }

    fun setConnected() {
        disconnectWatchdog?.cancel()
        _state.update {
            it.copy(
                status = VpnStatus.CONNECTED,
                startedAtMillis = System.currentTimeMillis(),
                errorMessage = null
            )
        }
        appendLog("Tunnel established and active.")
        broadcastCurrentState(notifyTile = true)
    }

    fun setDisconnecting() {
        disconnectWatchdog?.cancel()
        _state.update { it.copy(status = VpnStatus.DISCONNECTING) }
        appendLog("Stopping VPN tunnel...")
        broadcastCurrentState(notifyTile = true)
        startDisconnectWatchdog()
    }

    /**
     * A disconnect must never leave the UI in "Disconnecting…" forever: if
     * the :vpn process died without cleanup, or its teardown is stuck in a
     * blocking native call, nothing would ever report DISCONNECTED. After
     * the grace period, force the state so the user is never stuck.
     */
    private fun startDisconnectWatchdog() {
        disconnectWatchdog?.cancel()
        disconnectWatchdog = watchdogScope.launch {
            delay(disconnectWatchdogTimeoutMs)
            if (_state.value.status == VpnStatus.DISCONNECTING) {
                appendLog("Disconnect timed out; forcing disconnected state")
                setDisconnected()
            }
        }
    }

    fun setDisconnected() {
        _state.update {
            it.copy(
                status = VpnStatus.DISCONNECTED,
                startedAtMillis = 0L,
                rxBytesPerSec = 0L,
                txBytesPerSec = 0L,
                errorMessage = null
            )
        }
        _traffic.value = TrafficStats()
        appendLog("Tunnel disconnected.")
        broadcastCurrentState(notifyTile = true)
    }

    fun setError(message: String) {
        disconnectWatchdog?.cancel()
        _state.update { current ->
            val nextNonce = maxOf(current.errorNonce + 1L, System.currentTimeMillis())
            current.copy(
                status = VpnStatus.ERROR,
                startedAtMillis = 0L,
                rxBytesPerSec = 0L,
                txBytesPerSec = 0L,
                errorMessage = message,
                errorNonce = nextNonce
            )
        }
        appendLog("ERROR: $message")
        broadcastCurrentState(notifyTile = true)
    }

    fun clearError() {
        if (_state.value.status != VpnStatus.ERROR) return
        _state.update { current ->
            current.copy(
                status = VpnStatus.DISCONNECTED,
                errorMessage = null
            )
        }
        broadcastCurrentState(notifyTile = true)
    }

    private fun currentErrorNonceFallback(status: VpnStatus): Long {
        return if (status == VpnStatus.ERROR) _state.value.errorNonce else 0L
    }

    fun updateTraffic(rxPerSec: Long, txPerSec: Long, totalRx: Long, totalTx: Long) {
        // Status-only subscribers must not be woken by the per-second ticks:
        // counters live in their own StateFlow and the cross-process broadcast
        // extras are filled from it (see broadcastCurrentState).
        _traffic.value = TrafficStats(
            rxBytesPerSec = rxPerSec.coerceAtLeast(0L),
            txBytesPerSec = txPerSec.coerceAtLeast(0L),
            totalRxBytes = totalRx.coerceAtLeast(0L),
            totalTxBytes = totalTx.coerceAtLeast(0L)
        )
        broadcastCurrentState()
    }

    fun updatePreviewConfig(configJson: String) {
        _state.update { it.copy(lastGeneratedConfig = maskConfigJson(configJson)) }
    }

    /**
     * The generated config is shown in the diagnostics screen; mask credential
     * values so secrets are not readable on screen or in screenshots.
     */
    private fun maskConfigJson(configJson: String): String {
        return runCatching {
            val root = org.json.JSONObject(configJson)
            maskSensitive(root)
            root.toString(2)
        }.getOrDefault(configJson)
    }

    private fun maskSensitive(node: org.json.JSONObject) {
        val keys = node.keys().asSequence().toList()
        for (key in keys) {
            val value = node.opt(key)
            when {
                value is org.json.JSONObject -> maskSensitive(value)
                value is org.json.JSONArray -> {
                    for (i in 0 until value.length()) {
                        val item = value.opt(i)
                        if (item is org.json.JSONObject) maskSensitive(item)
                    }
                }
                key in SENSITIVE_CONFIG_KEYS -> node.put(key, "\u2022\u2022\u2022")
            }
        }
    }

    // Log lines are buffered here and folded into the state at most twice a
    // second, so a burst of log lines causes one recomposition instead of many.
    private val pendingLogLines = mutableListOf<String>()

    fun appendLog(message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        val timestamp = synchronized(timeFormat) { timeFormat.format(Date()) }
        val line = "[$timestamp] $clean"
        val scheduleFlush = synchronized(pendingLogLines) {
            pendingLogLines.add(line)
            pendingLogLines.size == 1
        }
        if (scheduleFlush) {
            watchdogScope.launch {
                delay(LOG_FLUSH_INTERVAL_MS)
                flushPendingLogs()
            }
        }
    }

    /**
     * Delivers the buffered batch as one message: direct Messenger subscribers
     * (main-process UI) first, otherwise a single broadcast. Nothing is sent
     * while the screen is off. Log lines are only produced cross-process from
     * the :vpn service, so the broadcast path is skipped in the main process.
     */
    private fun flushPendingLogs() {
        val lines = synchronized(pendingLogLines) {
            if (pendingLogLines.isEmpty()) return
            val copy = pendingLogLines.toList()
            pendingLogLines.clear()
            copy
        }
        appendLogLines(lines)
        if (!screenInteractive) return
        val vpnCtx = vpnAppContext ?: return
        if (mainAppContext != null) return
        val subscribers = synchronized(stateSubscribers) { stateSubscribers.toList() }
        if (subscribers.isNotEmpty()) {
            var allDelivered = true
            for (subscriber in subscribers) {
                val message = Message.obtain(null, XrayVpnService.MSG_LOG_LINES)
                message.data = Bundle().apply {
                    putStringArrayList(EXTRA_LOG_LINES, ArrayList(lines))
                }
                val sent = runCatching { subscriber.send(message) }.isSuccess
                if (!sent) {
                    unregisterStateSubscriber(subscriber)
                }
                allDelivered = allDelivered && sent
            }
            if (allDelivered) return
        }
        val intent = Intent(ACTION_VPN_LOG).apply {
            setPackage(vpnCtx.packageName)
            putStringArrayListExtra(EXTRA_LOG_LINES, ArrayList(lines))
        }
        runCatching { vpnCtx.sendBroadcast(intent) }
    }

    /**
     * Folds incoming log lines (local or cross-process) into the state, keeping
     * the duplicate filter for status lines that can arrive twice: once from
     * the :vpn process state snapshot and once from this process's own
     * appendLog call.
     */
    private fun appendLogLines(lines: List<String>) {
        if (lines.isEmpty()) return
        _state.update { current ->
            var logs = current.logs
            for (line in lines) {
                val incomingBody = line.substringAfter("] ", line)
                val lastLine = logs.lastOrNull()
                val lastBody = lastLine?.substringAfter("] ", lastLine)
                val isDualProcessStatusDup = lastBody == incomingBody &&
                    (incomingBody.startsWith("Connecting to ") || incomingBody == "Stopping VPN tunnel...")
                if (!isDualProcessStatusDup) {
                    logs = (logs + line).takeLast(MAX_LOG_LINES)
                }
            }
            current.copy(logs = logs)
        }
    }

    fun clearLogs() {
        synchronized(pendingLogLines) { pendingLogLines.clear() }
        _state.update { it.copy(logs = emptyList()) }
    }
}
