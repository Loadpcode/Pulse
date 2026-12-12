package com.xraypulse.app.vpn

import android.content.Context
import java.io.File

/**
 * Extracts the Xray geo databases (geoip.dat / geosite.dat) from the APK into
 * filesDir/xray_assets.
 *
 * Fast path: CI writes a tiny geo.sha256 asset with the checksums of the
 * bundled databases, so the expected digest comes from a file of a few dozen
 * bytes instead of reading and hashing the multi-megabyte .dat assets on every
 * VPN start. When that manifest is absent (local builds), the bundled asset is
 * hashed directly, as before. Re-extraction happens only when the expected
 * digest changes (new APK) or the marker/target is missing, and the new file
 * is published atomically (tmp + rename) so a crash mid-write can never leave
 * a truncated geo database behind.
 */
object GeoAssetManager {

    /** Returns true when at least one database file was (re)extracted. */
    fun sync(context: Context): Boolean {
        val assetDir = File(context.filesDir, "xray_assets").apply { mkdirs() }
        val checksums = bundledChecksums(context)
        var extracted = extractIfChanged(context, "geoip.dat", File(assetDir, "geoip.dat"), checksums["geoip.dat"])
        if (extractIfChanged(context, "geosite.dat", File(assetDir, "geosite.dat"), checksums["geosite.dat"])) {
            extracted = true
        }
        return extracted
    }

    /** sha256sum-style manifest written by CI: "<sha256>  geoip.dat" per line. */
    private fun bundledChecksums(context: Context): Map<String, String> = runCatching {
        context.assets.open("geo.sha256").use { input ->
            input.bufferedReader(Charsets.UTF_8).readLines().mapNotNull { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size == 2 && parts[0].length == 64 &&
                    parts[0].all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
                ) {
                    parts[1] to parts[0].lowercase()
                } else {
                    null
                }
            }.toMap()
        }
    }.getOrDefault(emptyMap())

    /** Returns true when the target file was (re)extracted. */
    private fun extractIfChanged(context: Context, assetName: String, target: File, bundledSha: String?): Boolean {
        val marker = File(target.parentFile, target.name + ".sha256")
        val expectedSha = bundledSha ?: assetSha256(context, assetName)
        // Re-extract when the bundled asset changed (new APK) or the marker is
        // gone, so geoip/geosite never stay stale after an app update.
        if (target.exists() && target.length() > 0L &&
            expectedSha != null && marker.exists() &&
            marker.readText().trim() == expectedSha
        ) return false
        val tmp = File(target.parentFile, target.name + ".tmp")
        try {
            context.assets.open(assetName).use { input ->
                tmp.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            if (tmp.length() <= 0L) throw java.io.IOException("extracted file is empty")
            // Atomic publish: rename replaces the old file in one step.
            if (!tmp.renameTo(target)) {
                tmp.inputStream().use { ins -> target.outputStream().use { ins.copyTo(it) } }
                tmp.delete()
            }
            expectedSha?.let { marker.writeText(it) }
            return true
        } catch (err: Exception) {
            tmp.delete()
            target.delete()
            // Do not swallow: missing geoip/geosite breaks routing rules
            // (geoip:ru) and the core fails to start with an unclear error.
            throw java.io.IOException("Failed to extract $assetName from assets: " + err.message)
        }
    }

    private fun assetSha256(context: Context, assetName: String): String? = runCatching {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        context.assets.open(assetName).use { input ->
            val buf = ByteArray(8192)
            var read: Int
            while (input.read(buf).also { read = it } >= 0) {
                digest.update(buf, 0, read)
            }
        }
        digest.digest().joinToString("") { String.format("%02x", it) }
    }.getOrNull()
}
