package com.xraypulse.app.vpn

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * Cross-process handle of the per-launch local proxy inbound.
 *
 * The :vpn process publishes the current HTTP proxy endpoint (port + secret)
 * while a tunnel is connected; the main process uses it to route its own
 * OkHttp traffic (subscription sync) through the VPN instead of bypassing it.
 * The state is cleared on every teardown path.
 */
object LocalProxyState {
    private const val FILE_NAME = "local_proxy_state.json"
    // Safety bound: if the :vpn process dies without cleanup, the state
    // cannot stay trusted longer than a day.
    private const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    // Fast local probe: a loopback TCP connect either answers immediately or
    // the endpoint is dead.
    private const val LIVENESS_PROBE_TIMEOUT_MS = 300

    data class Endpoint(val httpPort: Int, val secret: String)

    @Synchronized
    fun publish(context: Context, httpPort: Int, secret: String) {
        runCatching {
            File(context.filesDir, FILE_NAME).writeText(
                JSONObject()
                    .put("httpPort", httpPort)
                    .put("secret", secret)
                    .put("publishedAt", System.currentTimeMillis())
                    .toString()
            )
        }
    }

    /**
     * Sync-time read with a direct liveness probe: the endpoint is only used
     * if something actually accepts connections on its port. A published
     * state whose :vpn process died fails the probe, and sync falls back to
     * a direct request.
     *
     * The file is intentionally NOT removed here: this process may have been
     * started from scratch by WorkManager while the tunnel is alive in :vpn
     * (its status broadcast may not have arrived yet), and teardown clears
     * the file itself.
     */
    @Synchronized
    fun currentAlive(context: Context): Endpoint? {
        val endpoint = current(context) ?: return null
        val alive = runCatching {
            java.net.Socket().use { socket ->
                socket.connect(
                    java.net.InetSocketAddress("127.0.0.1", endpoint.httpPort),
                    LIVENESS_PROBE_TIMEOUT_MS
                )
            }
            true
        }.getOrDefault(false)
        return if (alive) endpoint else null
    }

    @Synchronized
    fun clear(context: Context) {
        runCatching { File(context.filesDir, FILE_NAME).delete() }
    }

    @Synchronized
    fun current(context: Context): Endpoint? = runCatching {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) return null
        val json = JSONObject(file.readText())
        val port = json.optInt("httpPort", 0)
        val secret = json.optString("secret", "")
        val publishedAt = json.optLong("publishedAt", 0L)
        val fresh = publishedAt > 0L && System.currentTimeMillis() - publishedAt <= MAX_AGE_MS
        if (port in 1024..65535 && secret.isNotBlank() && fresh) Endpoint(port, secret) else null
    }.getOrNull()
}
