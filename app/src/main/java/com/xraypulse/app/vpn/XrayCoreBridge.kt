package com.xraypulse.app.vpn

import android.content.Context
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File

class XrayCoreBridge(private val context: Context) {

    @Volatile
    private var initialized = false

    @Volatile
    private var controller: CoreController? = null

    // startCore и stopCore сериализуются общим lock: без него быстрое
    // переподключение оставляло стартующий startLoop наперегонки со stopLoop,
    // и ядро могло остаться работать при уже отключённом VPN.
    private val coreLock = Any()

    // Поколение контроллера: callback.shutdown срабатывает и при штатном
    // stopLoop, и при падении ядра. Поколение, для которого остановка была
    // запрошена нами, помечается в stopCore/startCore; shutdown чужого
    // поколения — незапланированная гибель ядра.
    @Volatile
    private var coreGeneration = 0L
    @Volatile
    private var intentionalStopGeneration = -1L

    fun ensureInitialized() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            runCatching {
                val assetDir = File(context.filesDir, "xray_assets").apply { mkdirs() }
                // Expected digests come from the tiny geo.sha256 manifest asset
                // written by CI, so connect-time never hashes the multi-MB
                // databases (falls back to hashing when the manifest is absent).
                GeoAssetManager.sync(context)
                Libv2ray.initCoreEnv(assetDir.absolutePath, "")
                val rawVersion = runCatching { Libv2ray.checkVersionX() }.getOrDefault("")
                val cleanVersion = rawVersion.substringBefore("(").trim()
                    .takeIf { it.isNotBlank() }
                    ?.let {
                        if (it.startsWith("Xray ", ignoreCase = true)) {
                            "xray-core " + it.substring(5).trim()
                        } else {
                            it
                        }
                    } ?: "xray-core 26.11.9"
                VpnSessionManager.setXrayVersion(cleanVersion)
                initialized = true
                VpnSessionManager.appendLog("Initialized $cleanVersion")
            }.onFailure { err ->
                val msg = "Core init failed: " + err.message
                VpnSessionManager.appendLog(msg)
                VpnSessionManager.setError(msg)
            }
        }
    }

    fun startCore(configJson: String, tunFd: Int = 0): Result<Unit> {
        ensureInitialized()
        return synchronized(coreLock) {
            runCatching {
                stopCore()
                val myGeneration = ++coreGeneration
                val callback = object : CoreCallbackHandler {
                    override fun startup(): Long {
                        VpnSessionManager.appendLog("Xray-core loop started")
                        return 0L
                    }

                    override fun shutdown(): Long {
                        VpnSessionManager.appendLog("Xray-core loop shutdown")
                        // Shutdown чужого поколения при активном туннеле — ядро
                        // погибло само: UI не должен продолжать показывать
                        // «Подключено».
                        if (myGeneration != intentionalStopGeneration &&
                            VpnSessionManager.state.value.status == com.xraypulse.app.model.VpnStatus.CONNECTED
                        ) {
                            VpnSessionManager.setError("Xray-core stopped unexpectedly")
                        }
                        return 0L
                    }

                    override fun onEmitStatus(status: Long, message: String?): Long {
                        if (!message.isNullOrBlank()) {
                            VpnSessionManager.appendLog("[core:$status] $message")
                        }
                        return 0L
                    }
                }
                val core = Libv2ray.newCoreController(callback)
                controller = core
                core.startLoop(configJson, tunFd)
            }
        }
    }

    fun stopCore() {
        synchronized(coreLock) {
            runCatching {
                intentionalStopGeneration = coreGeneration
                controller?.let { core ->
                    if (core.isRunning) {
                        core.stopLoop()
                    }
                }
            }.onFailure { err ->
                VpnSessionManager.appendLog("Core stop warning: ${err.message}")
            }
            controller = null
        }
    }

    fun isRunning(): Boolean = runCatching { controller?.isRunning == true }.getOrDefault(false)

    fun measureOutboundDelay(configJson: String, host: String, port: Int, testUrl: String = DEFAULT_TEST_URL): Long {
        ensureInitialized()
        // Only the real proxy-path delay counts: a plain TCP handshake to
        // host:port can succeed while the tunnel is broken, and reporting it
        // as latency would mark a non-working server as alive.
        return runCatching {
            Libv2ray.measureOutboundDelay(configJson, testUrl)
        }.getOrDefault(-1L)
    }

    companion object {
        const val DEFAULT_TEST_URL = "https://www.gstatic.com/generate_204"
    }
}
