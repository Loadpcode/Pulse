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
     * Sync-time read: the published endpoint is only trusted while the tunnel
     * is actually CONNECTED. Otherwise the state is a leftover from a killed
     * :vpn process, so the file is removed and null is returned.
     */
    @Synchronized
    fun currentForSync(context: Context, vpnConnected: Boolean): Endpoint? {
        if (!vpnConnected) {
            clear(context)
            return null
        }
        return current(context)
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
