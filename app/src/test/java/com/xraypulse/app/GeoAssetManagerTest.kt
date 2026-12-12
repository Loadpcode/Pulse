package com.xraypulse.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.xraypulse.app.vpn.GeoAssetManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeoAssetManagerTest {

    private fun assetExists(context: Context, name: String): Boolean = runCatching {
        context.assets.open(name).use { it.read() >= 0 }
    }.getOrDefault(false)

    @Test
    fun `geo assets are extracted once and reused while the apk is unchanged`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // CI builds always bundle the real databases; local checkouts may not.
        assumeTrue("geoip.dat asset required", assetExists(context, "geoip.dat"))
        assumeTrue("geosite.dat asset required", assetExists(context, "geosite.dat"))

        val dir = File(context.filesDir, "xray_assets")
        dir.deleteRecursively()
        try {
            // First sync extracts both databases and writes the digest markers
            assertTrue(GeoAssetManager.sync(context))
            val marker = File(dir, "geoip.dat.sha256")
            assertTrue(marker.exists())
            assertTrue(marker.readText().trim().length == 64)

            val geoip = File(dir, "geoip.dat")
            val ts = geoip.lastModified()

            // Unchanged APK: the second sync must not re-extract (and must not
            // even open the bundled assets), so the file stays untouched.
            assertFalse(GeoAssetManager.sync(context))
            assertEquals(ts, geoip.lastModified())
            assertEquals(marker.readText(), File(dir, "geoip.dat.sha256").readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `changed digest or damaged state triggers an atomic re-extract`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assumeTrue("geoip.dat asset required", assetExists(context, "geoip.dat"))

        val dir = File(context.filesDir, "xray_assets")
        dir.deleteRecursively()
        try {
            assertTrue(GeoAssetManager.sync(context))
            val geoip = File(dir, "geoip.dat")
            val marker = File(dir, "geoip.dat.sha256")

            // A stale marker (as if a previous, different APK had extracted) or
            // a missing target forces re-extraction with the correct digest.
            marker.writeText("deadbeef".repeat(8))
            assertTrue(GeoAssetManager.sync(context))
            assertNotEquals("deadbeef".repeat(8), marker.readText())
            assertTrue(geoip.length() > 0L)

            geoip.delete()
            assertTrue(GeoAssetManager.sync(context))
            assertTrue(geoip.exists())
            assertFalse(GeoAssetManager.sync(context))
        } finally {
            dir.deleteRecursively()
        }
    }
}
