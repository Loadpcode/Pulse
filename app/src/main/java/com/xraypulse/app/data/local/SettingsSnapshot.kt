package com.xraypulse.app.data.local

import android.content.Context
import com.xraypulse.app.model.AppSettings
import com.xraypulse.app.model.RoutingPreset
import com.xraypulse.app.model.SplitTunnelMode
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cross-process settings handoff for the :vpn process.
 *
 * preferencesDataStore is single-process only, so the :vpn process must not
 * open the same DataStore file (stale reads, duplicate-store crashes).
 * Instead the main process writes a snapshot of the launch-relevant fields
 * (no secrets) to JSON after every settings change, and :vpn reads only that
 * file. Writes are atomic: tmp file + rename.
 */
object SettingsSnapshot {
    private const val FILE_NAME = "settings_snapshot.json"

    fun write(context: Context, settings: AppSettings) {
        runCatching {
            val json = JSONObject().apply {
                put("selectedProfileId", settings.selectedProfileId ?: -1L)
                put("lastConnectedProfileId", settings.lastConnectedProfileId ?: -1L)
                put("routingPreset", settings.routingPreset.name)
                put("splitTunnelMode", settings.splitTunnelMode.name)
                put("splitTunnelPackages", JSONArray(settings.splitTunnelPackages.toList()))
                put("primaryDns", settings.primaryDns)
                put("secondaryDns", settings.secondaryDns)
                put("socksPort", settings.socksPort)
                put("httpPort", settings.httpPort)
                put("enableMux", settings.enableMux)
                put("muxConcurrency", settings.muxConcurrency)
                put("muxXudpConcurrency", settings.muxXudpConcurrency)
                put("enableFragment", settings.enableFragment)
                put("fragmentPackets", settings.fragmentPackets)
                put("fragmentLength", settings.fragmentLength)
                put("fragmentInterval", settings.fragmentInterval)
                put("bypassLan", settings.bypassLan)
                put("mtu", settings.mtu)
                put("enableIpv6", settings.enableIpv6)
                put("verboseLogging", settings.verboseLogging)
            }
            val appDir = context.applicationContext.filesDir
            val target = File(appDir, FILE_NAME)
            val tmp = File(appDir, FILE_NAME + ".tmp")
            tmp.writeText(json.toString())
            if (!tmp.renameTo(target)) {
                target.writeText(json.toString())
                tmp.delete()
            }
        }
    }

    fun read(context: Context): AppSettings? = runCatching {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        if (!file.exists()) return null
        val json = JSONObject(file.readText())
        AppSettings(
            selectedProfileId = json.optLong("selectedProfileId", -1L).takeIf { it > 0L },
            lastConnectedProfileId = json.optLong("lastConnectedProfileId", -1L).takeIf { it > 0L },
            routingPreset = runCatching {
                RoutingPreset.valueOf(json.optString("routingPreset"))
            }.getOrDefault(RoutingPreset.BYPASS_LAN),
            splitTunnelMode = runCatching {
                SplitTunnelMode.valueOf(json.optString("splitTunnelMode"))
            }.getOrDefault(SplitTunnelMode.DISABLED),
            splitTunnelPackages = json.optJSONArray("splitTunnelPackages")?.let { arr ->
                (0 until arr.length()).mapNotNull { idx ->
                    arr.optString(idx).takeIf { it.isNotBlank() }
                }
            }.orEmpty().toSet(),
            primaryDns = json.optString("primaryDns", "1.1.1.1").ifBlank { "1.1.1.1" },
            secondaryDns = json.optString("secondaryDns", "8.8.8.8").ifBlank { "8.8.8.8" },
            socksPort = json.optInt("socksPort", 10808),
            httpPort = json.optInt("httpPort", 10809),
            enableMux = json.optBoolean("enableMux", false),
            muxConcurrency = json.optInt("muxConcurrency", 8),
            muxXudpConcurrency = json.optInt("muxXudpConcurrency", 8),
            enableFragment = json.optBoolean("enableFragment", false),
            fragmentPackets = json.optString("fragmentPackets", "tlshello").ifBlank { "tlshello" },
            fragmentLength = json.optString("fragmentLength", "10-20").ifBlank { "10-20" },
            fragmentInterval = json.optString("fragmentInterval", "10-20").ifBlank { "10-20" },
            bypassLan = json.optBoolean("bypassLan", true),
            mtu = json.optInt("mtu", 1500),
            enableIpv6 = json.optBoolean("enableIpv6", false),
            verboseLogging = json.optBoolean("verboseLogging", false)
        )
    }.getOrNull()
}
