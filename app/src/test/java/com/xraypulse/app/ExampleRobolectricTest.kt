package com.xraypulse.app

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.xraypulse.app.data.local.SettingsDataStore
import com.xraypulse.app.model.ButtonShapeParams
import com.xraypulse.app.model.ConnectButtonShape
import com.xraypulse.app.model.VpnStatus
import com.xraypulse.app.ui.components.isAndroidTv
import com.xraypulse.app.ui.components.toComposeShape
import com.xraypulse.app.vpn.VpnSessionManager
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("XRay Pulse", appName)
  }

  @Test
  fun `main activity launches and handles connection error state without crashing`() {
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    shadowOf(Looper.getMainLooper()).idle()
    assertNotNull(controller.get())

    VpnSessionManager.setError("Connection failed")
    shadowOf(Looper.getMainLooper()).idle()
    assertEquals(VpnStatus.ERROR, VpnSessionManager.state.value.status)

    VpnSessionManager.setDisconnected()
    shadowOf(Looper.getMainLooper()).idle()
    controller.pause().stop().destroy()
  }

  @Test
  @Config(sdk = [34], qualifiers = "w1280dp-h800dp-land")
  fun `main activity launches cleanly in tablet landscape layout`() {
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    shadowOf(Looper.getMainLooper()).idle()
    assertNotNull(controller.get())
    controller.pause().stop().destroy()
  }

  @Test
  @Config(sdk = [34], qualifiers = "w960dp-h540dp-television-notouch")
  fun `main activity detects TV mode and launches cleanly`() {
    val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    shadowOf(Looper.getMainLooper()).idle()
    val activity = controller.get()
    assertNotNull(activity)
    assertTrue(activity.isAndroidTv())
    controller.pause().stop().destroy()
  }

  @Test
  fun `phone configuration is not falsely detected as TV`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertFalse(context.isAndroidTv())
  }

  @Test
  fun `vector xr splash and launcher drawables inflate cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertNotNull(androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_launcher_foreground))
    assertNotNull(androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_launcher_monochrome))
    assertNotNull(androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_splash_xr))
    assertNotNull(androidx.core.content.ContextCompat.getDrawable(context, R.drawable.tv_banner))
  }

  @Test
  fun `all material3 button shapes resolve and cache outlines across frames`() {
    val size = androidx.compose.ui.geometry.Size(148f, 148f)
    val density = androidx.compose.ui.unit.Density(1f)
    ConnectButtonShape.entries.forEach { shape ->
      val composeShape = shape.toComposeShape()
      assertNotNull(composeShape)
      val firstOutline = composeShape.createOutline(
        size = size,
        layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
        density = density
      )
      val secondOutline = composeShape.createOutline(
        size = size,
        layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
        density = density
      )
      assertNotNull(firstOutline)
      assertSame(firstOutline, secondOutline)
    }
  }

  @Test
  fun `visual settings persist in datastore`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val store = SettingsDataStore(context)

    store.setDynamicColorEnabled(false)
    store.setCustomAccentColor(0xFFFB7185L)
    store.setCustomBackgroundColor(0xFF0F172AL)
    store.setConnectingRotationSpeed(90)
    store.setConnectedRotationSpeed(180)
    store.setConnectButtonShape(ConnectButtonShape.COOKIE_6)
    val customParams = ButtonShapeParams(
      squirclePower = 6.2f,
      cookie6Depth = 0.14f,
      pillWidth = 0.88f,
      pillHeight = 0.50f
    )
    store.setButtonShapeParams(customParams)

    val saved = store.settingsFlow.first()
    assertEquals(false, saved.dynamicColorEnabled)
    assertEquals(0xFFFB7185L, saved.customAccentColorArgb)
    assertEquals(0xFF0F172AL, saved.customBackgroundColorArgb)
    assertEquals(90, saved.connectingRotationSpeed)
    assertEquals(180, saved.connectedRotationSpeed)
    assertEquals(ConnectButtonShape.COOKIE_6, saved.connectButtonShape)
    assertEquals(6.2f, saved.buttonShapeParams.squirclePower, 0.001f)
    assertEquals(0.14f, saved.buttonShapeParams.cookie6Depth, 0.001f)
    assertEquals(0.88f, saved.buttonShapeParams.pillWidth, 0.001f)

    // Custom parameters should still build valid cached outlines for all 10 M3 shapes
    assertEquals(10, ConnectButtonShape.entries.size)
    ConnectButtonShape.entries.forEach { shape ->
      val outline = shape.toComposeShape(customParams).createOutline(
        size = androidx.compose.ui.geometry.Size(120f, 120f),
        layoutDirection = androidx.compose.ui.unit.LayoutDirection.Ltr,
        density = androidx.compose.ui.unit.Density(1f)
      )
      assertNotNull(outline)
    }
  }

  @Test
  fun `vpn error increments errorNonce and persists until cleared`() {
    VpnSessionManager.clearError()
    VpnSessionManager.setError("Handshake timeout")
    val first = VpnSessionManager.state.value
    assertEquals(VpnStatus.ERROR, first.status)
    assertEquals("Handshake timeout", first.errorMessage)

    VpnSessionManager.setError("Handshake timeout")
    val second = VpnSessionManager.state.value
    assertEquals(VpnStatus.ERROR, second.status)
    assertEquals(true, second.errorNonce > first.errorNonce)

    VpnSessionManager.clearError()
    assertEquals(VpnStatus.DISCONNECTED, VpnSessionManager.state.value.status)
    assertEquals(null, VpnSessionManager.state.value.errorMessage)
  }

  @Test
  fun `quick settings tile drawable inflates cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val drawable = androidx.core.content.ContextCompat.getDrawable(context, R.drawable.ic_qs_xr)
    assertNotNull(drawable)
  }

  @Test
  fun `lastConnectedProfileId persists and clears in datastore`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val store = SettingsDataStore(context)

    store.setLastConnectedProfileId(42L)
    assertEquals(42L, store.settingsFlow.first().lastConnectedProfileId)

    store.setLastConnectedProfileId(null)
    assertEquals(null, store.settingsFlow.first().lastConnectedProfileId)
  }

  @Test
  fun `quick settings tile service is declared with bind permission and initializes cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val component = android.content.ComponentName(context, com.xraypulse.app.vpn.XrayQuickSettingsTileService::class.java)
    val serviceInfo = context.packageManager.getServiceInfo(component, android.content.pm.PackageManager.GET_META_DATA)
    assertEquals(android.Manifest.permission.BIND_QUICK_SETTINGS_TILE, serviceInfo.permission)

    val controller = Robolectric.buildService(com.xraypulse.app.vpn.XrayQuickSettingsTileService::class.java).create()
    val service = controller.get()
    assertNotNull(service)
    service.onStartListening()
    shadowOf(Looper.getMainLooper()).idle()
    service.onStopListening()
  }

  @Test
  fun `server profile sortOrder persists across updateSortOrders and observeAll`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    )
      .allowMainThreadQueries()
      .build()
    try {
      val dao = db.serverProfileDao()
      val id1 = dao.insert(
        com.xraypulse.app.data.local.ServerProfileEntity(
          name = "First",
          protocol = com.xraypulse.app.model.VpnProtocol.VLESS,
          address = "one.example.com",
          port = 443,
          credential = "11111111-1111-1111-1111-111111111111",
          sortOrder = 0
        )
      )
      val id2 = dao.insert(
        com.xraypulse.app.data.local.ServerProfileEntity(
          name = "Second",
          protocol = com.xraypulse.app.model.VpnProtocol.VLESS,
          address = "two.example.com",
          port = 443,
          credential = "22222222-2222-2222-2222-222222222222",
          sortOrder = 1
        )
      )
      val id3 = dao.insert(
        com.xraypulse.app.data.local.ServerProfileEntity(
          name = "Third",
          protocol = com.xraypulse.app.model.VpnProtocol.VLESS,
          address = "three.example.com",
          port = 443,
          credential = "33333333-3333-3333-3333-333333333333",
          sortOrder = 2
        )
      )

      dao.updateSortOrders(listOf(id3, id1, id2))
      val ordered = dao.observeAll().first()
      assertEquals(listOf(id3, id1, id2), ordered.map { it.id })
      assertEquals(listOf(0, 1, 2), ordered.map { it.sortOrder })
    } finally {
      db.close()
    }
  }

  @Test
  fun `database migration 1 to 6 adds sortOrder xhttp pin and sync columns safely`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val dbFile = context.getDatabasePath("migration_test.db")
    dbFile.delete()
    val sqlite = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
    sqlite.execSQL(
      """
      CREATE TABLE IF NOT EXISTS server_profiles (
        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
        name TEXT NOT NULL,
        protocol TEXT NOT NULL,
        address TEXT NOT NULL,
        port INTEGER NOT NULL,
        credential TEXT NOT NULL,
        flow TEXT NOT NULL,
        encryption TEXT NOT NULL,
        alterId INTEGER NOT NULL,
        cipher TEXT NOT NULL,
        transport TEXT NOT NULL,
        hostHeader TEXT NOT NULL,
        path TEXT NOT NULL,
        serviceName TEXT NOT NULL,
        grpcMode TEXT NOT NULL,
        headerType TEXT NOT NULL,
        security TEXT NOT NULL,
        sni TEXT NOT NULL,
        fingerprint TEXT NOT NULL,
        alpn TEXT NOT NULL,
        publicKey TEXT NOT NULL,
        shortId TEXT NOT NULL,
        spiderX TEXT NOT NULL,
        allowInsecure INTEGER NOT NULL,
        upMbps INTEGER NOT NULL,
        downMbps INTEGER NOT NULL,
        obfsType TEXT NOT NULL,
        obfsPassword TEXT NOT NULL,
        portHopping TEXT NOT NULL,
        subscriptionId INTEGER,
        latencyMs INTEGER,
        updatedAt INTEGER NOT NULL
      )
      """.trimIndent()
    )
    sqlite.execSQL(
      """
      CREATE TABLE IF NOT EXISTS subscriptions (
        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
        name TEXT NOT NULL,
        url TEXT NOT NULL,
        lastUpdatedAt INTEGER NOT NULL,
        uploadBytes INTEGER NOT NULL,
        downloadBytes INTEGER NOT NULL,
        totalBytes INTEGER NOT NULL,
        expireTimestampSec INTEGER NOT NULL
      )
      """.trimIndent()
    )
    sqlite.execSQL(
      """
      CREATE TABLE IF NOT EXISTS routing_rules (
        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
        type TEXT NOT NULL,
        pattern TEXT NOT NULL,
        action TEXT NOT NULL,
        enabled INTEGER NOT NULL,
        note TEXT NOT NULL
      )
      """.trimIndent()
    )
    sqlite.execSQL(
      """
      INSERT INTO server_profiles (
        name, protocol, address, port, credential, flow, encryption, alterId, cipher,
        transport, hostHeader, path, serviceName, grpcMode, headerType, security, sni,
        fingerprint, alpn, publicKey, shortId, spiderX, allowInsecure, upMbps, downMbps,
        obfsType, obfsPassword, portHopping, subscriptionId, latencyMs, updatedAt
      ) VALUES (
        'Legacy', 'VLESS', 'legacy.example.com', 443, '11111111-1111-1111-1111-111111111111',
        '', 'none', 0, 'auto', 'TCP', '', '', '', 'gun', 'none', 'TLS', '', 'chrome',
        '', '', '', '', 0, 50, 100, '', '', '', NULL, NULL, 1000
      )
      """.trimIndent()
    )
    sqlite.execSQL("PRAGMA user_version = 1")
    sqlite.close()

    val roomDb = androidx.room.Room.databaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java,
      "migration_test.db"
    )
      .addMigrations(
        com.xraypulse.app.data.local.AppDatabase.MIGRATION_1_2,
        com.xraypulse.app.data.local.AppDatabase.MIGRATION_2_3,
        com.xraypulse.app.data.local.AppDatabase.MIGRATION_3_4,
        com.xraypulse.app.data.local.AppDatabase.MIGRATION_4_5,
        com.xraypulse.app.data.local.AppDatabase.MIGRATION_5_6
      )
      .allowMainThreadQueries()
      .build()
    try {
      val list = roomDb.serverProfileDao().let { dao ->
        kotlinx.coroutines.runBlocking { dao.getAllOnce() }
      }
      assertEquals(1, list.size)
      assertEquals("Legacy", list.first().name)
      assertEquals(0, list.first().sortOrder)
      // MIGRATION_2_3 added the xhttp columns with empty defaults
      assertEquals("", list.first().xhttpMode)
      assertEquals("", list.first().xhttpExtra)
      // MIGRATION_3_4 added the pinSha256 column with an empty default
      assertEquals("", list.first().pinSha256)
      // MIGRATION_4_5 added the conditional-sync columns with empty defaults;
      // Room validates the full migrated schema (all tables) on first use.
      val subId = kotlinx.coroutines.runBlocking {
        roomDb.subscriptionDao().insert(
          com.xraypulse.app.data.local.SubscriptionEntity(name = "S", url = "https://example.com/s")
        )
      }
      val storedSub = kotlinx.coroutines.runBlocking { roomDb.subscriptionDao().getById(subId)!! }
      assertEquals("", storedSub.etag)
      assertEquals("", storedSub.lastModified)
      assertEquals("", storedSub.bodySha256)
      // MIGRATION_5_6 added the subscription card order column with 0 default
      assertEquals(0, storedSub.sortOrder)
    } finally {
      roomDb.close()
      dbFile.delete()
    }
  }

  @Test
  fun `auto update launch and schedule flags persist in datastore`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val store = SettingsDataStore(context)

    store.setAutoUpdateSettings(
      enabled = true,
      onLaunch = true,
      bySchedule = false,
      intervalHours = 6
    )
    val launchOnly = store.settingsFlow.first()
    assertTrue(launchOnly.autoUpdateSubscriptions)
    assertTrue(launchOnly.autoUpdateOnLaunch)
    assertFalse(launchOnly.autoUpdateBySchedule)
    assertEquals(6, launchOnly.autoUpdateIntervalHours)

    store.setAutoUpdateSettings(
      enabled = true,
      onLaunch = true,
      bySchedule = true,
      intervalHours = 24
    )
    val bothModes = store.settingsFlow.first()
    assertTrue(bothModes.autoUpdateSubscriptions)
    assertTrue(bothModes.autoUpdateOnLaunch)
    assertTrue(bothModes.autoUpdateBySchedule)
    assertEquals(24, bothModes.autoUpdateIntervalHours)
  }

  @Test
  fun `updating subscription timestamp shifts next scheduled auto-update delay`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    )
      .allowMainThreadQueries()
      .build()
    try {
      val repo = com.xraypulse.app.data.repository.ProfileRepository(
        profileDao = db.serverProfileDao(),
        subscriptionDao = db.subscriptionDao(),
        settingsDataStore = SettingsDataStore(context),
        vpnPingClient = com.xraypulse.app.vpn.VpnPingClient(context)
      )
      val now = 1_700_000_000_000L
      val twelveHoursMs = 12 * 3_600_000L
      val subId = db.subscriptionDao().insert(
        com.xraypulse.app.data.local.SubscriptionEntity(
          name = "Main Sub",
          url = "https://example.com/sub",
          lastUpdatedAt = now - twelveHoursMs - 60_000L
        )
      )

      // Due immediately before launch refresh
      assertEquals(0L, repo.nextAutoUpdateDelayMs(intervalHours = 12, nowMillis = now))

      // Simulate launch refresh completing at `now - 1_000L`, which shifts the timer forward
      val stored = db.subscriptionDao().getById(subId)!!
      db.subscriptionDao().update(stored.copy(lastUpdatedAt = now - 1_000L))

      val shiftedDelay = repo.nextAutoUpdateDelayMs(intervalHours = 12, nowMillis = now)
      assertEquals(twelveHoursMs - 1_000L, shiftedDelay)
    } finally {
      db.close()
    }
  }

  @Test
  fun `share utils builds ACTION_SEND chooser and extracts incoming share payloads`() {
    val vlessUri = "vless://11111111-1111-1111-1111-111111111111@example.com:443?type=tcp&security=tls#TestNode"
    val parsed = com.xraypulse.app.data.parser.ShareUriParser.parseSingle(vlessUri)!!
    val exported = com.xraypulse.app.data.parser.ShareUriParser.toShareUri(parsed)
    assertTrue(exported.startsWith("vless://"))
    assertTrue(exported.contains("TestNode"))

    val chooser = com.xraypulse.app.ui.components.ShareUtils.createShareTextIntent(
      text = exported,
      chooserTitle = "Share via",
      subject = parsed.name
    )
    assertEquals(android.content.Intent.ACTION_CHOOSER, chooser.action)
    @Suppress("DEPRECATION")
    val inner = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
    assertEquals(android.content.Intent.ACTION_SEND, inner.action)
    assertEquals("text/plain", inner.type)
    assertEquals(exported, inner.getStringExtra(android.content.Intent.EXTRA_TEXT))
    assertEquals("TestNode", inner.getStringExtra(android.content.Intent.EXTRA_SUBJECT))

    val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(android.content.Intent.EXTRA_TEXT, "  $vlessUri  ")
    }
    assertEquals(vlessUri, com.xraypulse.app.ui.components.ShareUtils.extractIncomingShareText(sendIntent))
    com.xraypulse.app.ui.components.ShareUtils.clearIncomingSharePayload(sendIntent)
    assertEquals(null, com.xraypulse.app.ui.components.ShareUtils.extractIncomingShareText(sendIntent))

    val viewIntent = android.content.Intent(
      android.content.Intent.ACTION_VIEW,
      android.net.Uri.parse("hy2://pass@host.example:443?sni=host.example#HyNode")
    )
    assertEquals(
      "hy2://pass@host.example:443?sni=host.example#HyNode",
      com.xraypulse.app.ui.components.ShareUtils.extractIncomingShareText(viewIntent)
    )

    val unsupportedViewIntent = android.content.Intent(
      android.content.Intent.ACTION_VIEW,
      android.net.Uri.parse("https://example.com/page")
    )
    assertEquals(null, com.xraypulse.app.ui.components.ShareUtils.extractIncomingShareText(unsupportedViewIntent))
  }

  @Test
  fun `main activity consumes incoming share intent cleanly and profileinstaller is bundled`() {
    assertNotNull(Class.forName("androidx.profileinstaller.ProfileInstaller"))
    assertNotNull(Class.forName("androidx.profileinstaller.ProfileInstallReceiver"))

    val shareUri = "vless://22222222-2222-2222-2222-222222222222@share.example.com:443?security=tls#SharedNode"
    val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
      type = "text/plain"
      putExtra(android.content.Intent.EXTRA_TEXT, shareUri)
    }
    val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
    shadowOf(Looper.getMainLooper()).idle()
    assertNotNull(controller.get())
    assertEquals(null, com.xraypulse.app.ui.components.ShareUtils.extractIncomingShareText(controller.get().intent))
    controller.pause().stop().destroy()
  }

  @Test
  fun `share uri parser extracts embedded uris from noisy messenger text and share utils caps oversized text`() {
    val sharedMessage = """
      My server config:
      Here it is -> vless://33333333-3333-3333-3333-333333333333@edge.example.com:443?type=tcp&security=tls#EdgeNode, thanks!
      Backup: hy2://pass@hy.example.com:8443?sni=hy.example.com#HyBackup
    """.trimIndent()

    val parsed = com.xraypulse.app.data.parser.ShareUriParser.parseBulk(sharedMessage)
    assertEquals(2, parsed.size)
    assertEquals("EdgeNode", parsed[0].name)
    assertEquals("HyBackup", parsed[1].name)

    val longLogs = (1..4000).joinToString("\n") { idx -> "Line $idx: xray handshake ok" }
    val cappedTail = com.xraypulse.app.ui.components.ShareUtils.capShareText(
      text = longLogs,
      maxChars = 1000,
      preferTail = true
    )
    assertTrue(cappedTail.length <= 1000)
    assertTrue(cappedTail.contains("Line 4000: xray handshake ok"))

    val cappedHead = com.xraypulse.app.ui.components.ShareUtils.capShareText(
      text = longLogs,
      maxChars = 1000,
      preferTail = false
    )
    assertTrue(cappedHead.length <= 1000)
    assertTrue(cappedHead.contains("Line 1: xray handshake ok"))
  }

  @Test
  fun `selector pill betweenness curve is zero on options and peaks smoothly mid-transition`() {
    assertEquals(0f, com.xraypulse.app.ui.components.computeSelectorPillBetweenness(0f), 0.001f)
    assertEquals(0f, com.xraypulse.app.ui.components.computeSelectorPillBetweenness(1f), 0.001f)
    assertEquals(0f, com.xraypulse.app.ui.components.computeSelectorPillBetweenness(2f), 0.001f)

    // Exact midpoint between two options peaks at 1.0
    assertEquals(1f, com.xraypulse.app.ui.components.computeSelectorPillBetweenness(0.5f), 0.001f)
    assertEquals(1f, com.xraypulse.app.ui.components.computeSelectorPillBetweenness(1.5f), 0.001f)

    // Quarter position lies smoothly in (0, 1)
    val quarter = com.xraypulse.app.ui.components.computeSelectorPillBetweenness(0.25f)
    assertEquals(0.5f, quarter, 0.001f)
  }

  @Test
  fun `syncing one subscription atomically replaces its rows and preserves selection on another subscription`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    )
      .allowMainThreadQueries()
      .build()
    try {
      val store = SettingsDataStore(context)
      val repo = com.xraypulse.app.data.repository.ProfileRepository(
        profileDao = db.serverProfileDao(),
        subscriptionDao = db.subscriptionDao(),
        settingsDataStore = store,
        vpnPingClient = com.xraypulse.app.vpn.VpnPingClient(context)
      )

      val subAId = db.subscriptionDao().insert(
        com.xraypulse.app.data.local.SubscriptionEntity(name = "Sub A", url = "https://example.com/a")
      )
      val subBId = db.subscriptionDao().insert(
        com.xraypulse.app.data.local.SubscriptionEntity(name = "Sub B", url = "https://example.com/b")
      )

      val aNode = com.xraypulse.app.data.local.ServerProfileEntity(
        name = "A-1",
        protocol = com.xraypulse.app.model.VpnProtocol.VLESS,
        address = "a1.example.com",
        port = 443,
        credential = "11111111-1111-1111-1111-111111111111",
        subscriptionId = subAId
      )
      val bNode = com.xraypulse.app.data.local.ServerProfileEntity(
        name = "B-1",
        protocol = com.xraypulse.app.model.VpnProtocol.VLESS,
        address = "b1.example.com",
        port = 443,
        credential = "22222222-2222-2222-2222-222222222222",
        subscriptionId = subBId
      )

      val aInsertedId = db.serverProfileDao().insert(aNode)
      val bInsertedId = db.serverProfileDao().insert(bNode)
      store.setSelectedProfileId(bInsertedId)

      // Sync Sub A with updated node list; Sub B's selected server MUST stay selected
      val aNew = aNode.copy(id = 0L, name = "A-2", address = "a2.example.com")
      val count = repo.applySyncedSubscriptionResult(
        subscriptionId = subAId,
        fallbackName = "Sub A",
        profiles = listOf(aNew)
      )
      assertEquals(1, count)
      assertEquals(bInsertedId, store.settingsFlow.first().selectedProfileId)

      val allProfiles = db.serverProfileDao().getAllOnce()
      assertTrue(allProfiles.none { it.id == aInsertedId })
      assertTrue(allProfiles.any { it.address == "a2.example.com" })

      // If Sub A is deleted before a slow sync commits, applySyncedSubscriptionResult must abort cleanly
      repo.deleteSubscription(subAId)
      val orphanedCount = repo.applySyncedSubscriptionResult(
        subscriptionId = subAId,
        fallbackName = "Sub A",
        profiles = listOf(aNode.copy(id = 0L, address = "orphan.example.com"))
      )
      assertEquals(0, orphanedCount)
      assertTrue(db.serverProfileDao().getAllOnce().none { it.address == "orphan.example.com" })
    } finally {
      db.close()
    }
  }

  @Test
  fun `vpn session manager setDisconnected clears stale errorMessage`() {
    VpnSessionManager.setError("Network unreachable")
    assertEquals(VpnStatus.ERROR, VpnSessionManager.state.value.status)
    assertEquals("Network unreachable", VpnSessionManager.state.value.errorMessage)

    VpnSessionManager.setDisconnected()
    assertEquals(VpnStatus.DISCONNECTED, VpnSessionManager.state.value.status)
    assertEquals(null, VpnSessionManager.state.value.errorMessage)
  }
  @Test
  fun `empty subscription sync fails and keeps existing profiles`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val store = SettingsDataStore(context)
    val repo = com.xraypulse.app.data.repository.ProfileRepository(
      db.serverProfileDao(),
      db.subscriptionDao(),
      store,
      com.xraypulse.app.vpn.VpnPingClient(context)
    )
    try {
      val subId = db.subscriptionDao().insert(
        com.xraypulse.app.data.local.SubscriptionEntity(name = "Sub", url = "https://example.com/sub")
      )
      val parsed = com.xraypulse.app.data.parser.ShareUriParser
        .parseBulk("vless://11111111-1111-1111-1111-111111111111@a.example.com:443?security=tls#Alpha")
      assertEquals(1, parsed.size)
      val alpha = parsed.first().copy(subscriptionId = subId)
      val alphaId = db.serverProfileDao().insertAll(listOf(alpha)).first()
      assertEquals(1, db.serverProfileDao().getAllOnce().size)

      val error = runCatching {
        repo.applySyncedSubscriptionResult(
          subscriptionId = subId,
          fallbackName = "Sub",
          profiles = emptyList()
        )
      }.exceptionOrNull()

      assertNotNull("empty sync must fail", error)
      assertEquals(
        com.xraypulse.app.data.repository.ProfileRepository.MSG_EMPTY_SUBSCRIPTION,
        error?.message
      )
      assertEquals("existing profile must survive a failed sync", 1, db.serverProfileDao().getAllOnce().size)
      assertEquals(alphaId, db.serverProfileDao().getAllOnce().first().id)
    } finally {
      db.close()
    }
  }

  @Test
  fun `subscription resync preserves profile ids latency and selection`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val store = SettingsDataStore(context)
    val repo = com.xraypulse.app.data.repository.ProfileRepository(
      db.serverProfileDao(),
      db.subscriptionDao(),
      store,
      com.xraypulse.app.vpn.VpnPingClient(context)
    )
    try {
      val subId = db.subscriptionDao().insert(
        com.xraypulse.app.data.local.SubscriptionEntity(name = "Sub", url = "https://example.com/sub")
      )
      val alphaUri = "vless://11111111-1111-1111-1111-111111111111@a.example.com:443?security=tls#Alpha"
      val betaUri = "vless://22222222-2222-2222-2222-222222222222@b.example.com:443?security=tls#Beta"
      val alpha = com.xraypulse.app.data.parser.ShareUriParser
        .parseBulk(alphaUri).first().copy(subscriptionId = subId)
      val alphaId = db.serverProfileDao().insertAll(listOf(alpha)).first()
      db.serverProfileDao().updateLatency(alphaId, 123L)
      store.setSelectedProfileId(alphaId)

      val resyncProfiles = com.xraypulse.app.data.parser.ShareUriParser
        .parseBulk(alphaUri + "\n" + betaUri)
        .map { it.copy(subscriptionId = subId) }
      val count = repo.applySyncedSubscriptionResult(
        subscriptionId = subId,
        fallbackName = "Sub",
        profiles = resyncProfiles
      )
      assertEquals(2, count)

      val after = db.serverProfileDao().getAllOnce()
      assertEquals(2, after.size)
      val alphaAfter = after.first { it.name == "Alpha" }
      assertEquals("id must be preserved for the same server", alphaId, alphaAfter.id)
      assertTrue("latency must be preserved", alphaAfter.latencyMs == 123L)
      assertEquals("selection must survive resync", alphaId, store.settingsFlow.first().selectedProfileId)
    } finally {
      db.close()
    }
  }

  @Test
  fun `local proxy state publishes reads and clears across processes`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals(null, com.xraypulse.app.vpn.LocalProxyState.current(context))

    com.xraypulse.app.vpn.LocalProxyState.publish(context, 45678, "secret123")
    val endpoint = com.xraypulse.app.vpn.LocalProxyState.current(context)
    assertNotNull(endpoint)
    assertEquals(45678, endpoint!!.httpPort)
    assertEquals("secret123", endpoint.secret)

    com.xraypulse.app.vpn.LocalProxyState.clear(context)
    assertEquals(null, com.xraypulse.app.vpn.LocalProxyState.current(context))
  }

  @Test
  fun `proxy endpoint is probed for liveness and never deleted by status`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val stateFile = java.io.File(context.filesDir, "local_proxy_state.json")

    // Dead port: probe fails, endpoint is not served, but the file is kept
    com.xraypulse.app.vpn.LocalProxyState.publish(context, 45678, "secret123")
    assertEquals(null, com.xraypulse.app.vpn.LocalProxyState.currentAlive(context))
    assertTrue("state file must survive a failed probe", stateFile.exists())

    // Live loopback listener: the endpoint is served and the file survives
    val server = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
    try {
      com.xraypulse.app.vpn.LocalProxyState.publish(context, server.localPort, "secret456")
      val endpoint = com.xraypulse.app.vpn.LocalProxyState.currentAlive(context)
      assertNotNull(endpoint)
      assertEquals(server.localPort, endpoint!!.httpPort)
      assertTrue("state file must survive a successful probe", stateFile.exists())
    } finally {
      server.close()
      com.xraypulse.app.vpn.LocalProxyState.clear(context)
    }
  }

  @Test
  fun `dead proxy endpoint resolves to direct client without exceptions`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    try {
      val repo = com.xraypulse.app.data.repository.ProfileRepository(
        db.serverProfileDao(),
        db.subscriptionDao(),
        SettingsDataStore(context),
        com.xraypulse.app.vpn.VpnPingClient(context),
        appContext = context
      )
      com.xraypulse.app.vpn.LocalProxyState.publish(context, 45679, "secret")
      // Dead endpoint: resolve must not throw, must go direct and keep the file
      assertEquals(null, repo.resolveProxyEndpoint())
      assertTrue(
        "state file must be kept for the still-alive :vpn process",
        java.io.File(context.filesDir, "local_proxy_state.json").exists()
      )
      com.xraypulse.app.vpn.LocalProxyState.clear(context)
    } finally {
      db.close()
    }
  }

  @Test
  fun `subscription sync falls back from direct to vpn and reports the final error`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    try {
      val repo = com.xraypulse.app.data.repository.ProfileRepository(
        db.serverProfileDao(),
        db.subscriptionDao(),
        SettingsDataStore(context),
        com.xraypulse.app.vpn.VpnPingClient(context)
      )
      val request = okhttp3.Request.Builder().url("https://example.com/sub").build()

      // VPN up: proxy first. The request rides the VPN, direct is not touched.
      var directTries = 0
      val viaVpn = repo.executeWithVpnFallback(
        viaProxy = true,
        proxyCall = {
          fakeSubscriptionResponse(request, 200, "")
        },
        directCall = {
          directTries++
          fakeSubscriptionResponse(request, 200, "")
        }
      )
      assertEquals(200, viaVpn.code)
      assertEquals(0, directTries)

      // VPN up, proxy attempt fails -> one direct fallback so the sync still
      // succeeds (e.g. a stale endpoint whose :vpn process died).
      var proxyTries = 0
      val recovered = repo.executeWithVpnFallback(
        viaProxy = true,
        proxyCall = {
          proxyTries++
          throw java.net.ConnectException("proxy endpoint dead")
        },
        directCall = {
          fakeSubscriptionResponse(request, 200, "")
        }
      )
      assertEquals(200, recovered.code)
      assertEquals(1, proxyTries)

      // Both paths fail: the direct error must reach the caller (with the
      // proxy failure attached) so the sync is reported as failed.
      var surfaced = false
      try {
        repo.executeWithVpnFallback(
          viaProxy = true,
          proxyCall = { throw java.net.ConnectException("proxy endpoint dead") },
          directCall = { throw java.net.SocketTimeoutException("direct unreachable") }
        )
      } catch (e: java.net.SocketTimeoutException) {
        surfaced = e.suppressed.any { it is java.net.ConnectException }
      }
      assertTrue("direct fallback failure must surface when the VPN attempt also fails", surfaced)

      // No VPN (no local proxy endpoint): a single direct attempt, no proxy try.
      var fallbackTries = 0
      val directOnly = repo.executeWithVpnFallback(
        viaProxy = false,
        proxyCall = {
          fallbackTries++
          fakeSubscriptionResponse(request, 200, "")
        },
        directCall = {
          fakeSubscriptionResponse(request, 200, "")
        }
      )
      assertEquals(0, fallbackTries)
      assertEquals(200, directOnly.code)
    } finally {
      db.close()
    }
  }
  @Test
  fun `launch profile resolver never falls back to an arbitrary server`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    try {
      val dao = db.serverProfileDao()
      val settings = com.xraypulse.app.model.AppSettings()

      // Empty database: nothing to connect to at all
      assertEquals(
        com.xraypulse.app.vpn.LaunchProfileResolution.NoProfiles,
        com.xraypulse.app.vpn.LaunchProfileResolver.resolve(dao, 0L, settings)
      )

      val insertedId = dao.insert(
        com.xraypulse.app.data.local.ServerProfileEntity(
          name = "Only",
          protocol = com.xraypulse.app.model.VpnProtocol.VLESS,
          address = "only.example.com",
          port = 443,
          credential = "11111111-1111-1111-1111-111111111111"
        )
      )

      // A server exists but no explicit target resolves: must NOT auto-pick it
      assertEquals(
        com.xraypulse.app.vpn.LaunchProfileResolution.NoAutoTarget,
        com.xraypulse.app.vpn.LaunchProfileResolver.resolve(dao, 0L, settings)
      )
      assertEquals(
        com.xraypulse.app.vpn.LaunchProfileResolution.NoAutoTarget,
        com.xraypulse.app.vpn.LaunchProfileResolver.resolve(dao, 999L, settings)
      )

      // Explicit requested id resolves
      val found = com.xraypulse.app.vpn.LaunchProfileResolver.resolve(dao, insertedId, settings)
      assertTrue(found is com.xraypulse.app.vpn.LaunchProfileResolution.Found)
      assertEquals(
        insertedId,
        (found as com.xraypulse.app.vpn.LaunchProfileResolution.Found).profile.id
      )

      // Selected profile resolves
      val viaSelected = com.xraypulse.app.vpn.LaunchProfileResolver.resolve(
        dao, 0L, settings.copy(selectedProfileId = insertedId)
      )
      assertTrue(viaSelected is com.xraypulse.app.vpn.LaunchProfileResolution.Found)
    } finally {
      db.close()
    }
  }

  @Test
  fun `settings snapshot round-trips launch-relevant fields`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val original = com.xraypulse.app.model.AppSettings(
      primaryDns = "9.9.9.9",
      mtu = 1400,
      bypassLan = false,
      splitTunnelMode = com.xraypulse.app.model.SplitTunnelMode.BYPASS_SELECTED,
      splitTunnelPackages = setOf("com.example.a", "com.example.b"),
      verboseLogging = true
    )

    com.xraypulse.app.data.local.SettingsSnapshot.write(context, original)
    val read = com.xraypulse.app.data.local.SettingsSnapshot.read(context)
    assertNotNull(read)
    read!!
    assertEquals("9.9.9.9", read.primaryDns)
    assertEquals(1400, read.mtu)
    assertEquals(false, read.bypassLan)
    assertEquals(com.xraypulse.app.model.SplitTunnelMode.BYPASS_SELECTED, read.splitTunnelMode)
    assertEquals(setOf("com.example.a", "com.example.b"), read.splitTunnelPackages)
    assertEquals(true, read.verboseLogging)

    com.xraypulse.app.data.local.SettingsSnapshot.write(
      context, com.xraypulse.app.model.AppSettings()
    )
  }

  @Test
  fun `syncing a subscription never auto-selects its servers`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val store = SettingsDataStore(context)
    val repo = com.xraypulse.app.data.repository.ProfileRepository(
      db.serverProfileDao(),
      db.subscriptionDao(),
      store,
      com.xraypulse.app.vpn.VpnPingClient(context)
    )
    try {
      // The DataStore delegate is a JVM-wide singleton, so a selection left by
      // another test could leak in: start from a clean, empty selection.
      store.setSelectedProfileId(null)
      assertEquals(null, store.settingsFlow.first().selectedProfileId)

      val subId = db.subscriptionDao().insert(
        com.xraypulse.app.data.local.SubscriptionEntity(name = "Sub", url = "https://example.com/sub")
      )
      val parsed = com.xraypulse.app.data.parser.ShareUriParser
        .parseBulk("vless://11111111-1111-1111-1111-111111111111@a.example.com:443?security=tls#Alpha")
        .map { it.copy(subscriptionId = subId) }

      // The user has not selected anything: sync must leave the selection empty
      val count = repo.applySyncedSubscriptionResult(subId, "Sub", parsed)
      assertEquals(1, count)
      assertEquals(null, store.settingsFlow.first().selectedProfileId)

      // The user selects a server from another source: sync of the subscription
      // must not override that choice
      val otherId = db.serverProfileDao().insert(
        com.xraypulse.app.data.local.ServerProfileEntity(
          name = "Local",
          protocol = com.xraypulse.app.model.VpnProtocol.VLESS,
          address = "local.example.com",
          port = 443,
          credential = "22222222-2222-2222-2222-222222222222"
        )
      )
      store.setSelectedProfileId(otherId)
      val resync = parsed.map { it.copy(id = 0L, address = "a2.example.com") }
      repo.applySyncedSubscriptionResult(subId, "Sub", resync)
      assertEquals(otherId, store.settingsFlow.first().selectedProfileId)

      // Cleanup: do not leak the selection into other tests
      store.setSelectedProfileId(null)
    } finally {
      db.close()
    }
  }

  @Test
  fun `disconnecting state never sticks - watchdog forces disconnected`() = runBlocking {
    val previousTimeout = VpnSessionManager.disconnectWatchdogTimeoutMs
    VpnSessionManager.disconnectWatchdogTimeoutMs = 100L
    try {
      VpnSessionManager.setDisconnecting()
      assertEquals(VpnStatus.DISCONNECTING, VpnSessionManager.state.value.status)

      kotlinx.coroutines.delay(600)
      assertEquals(VpnStatus.DISCONNECTED, VpnSessionManager.state.value.status)
    } finally {
      VpnSessionManager.disconnectWatchdogTimeoutMs = previousTimeout
      VpnSessionManager.setDisconnected()
    }
  }

  private fun fakeSubscriptionResponse(
    request: okhttp3.Request,
    code: Int,
    body: String = "",
    headers: Map<String, String> = emptyMap()
  ): okhttp3.Response {
    val builder = okhttp3.Response.Builder()
      .request(request)
      .protocol(okhttp3.Protocol.HTTP_1_1)
      .code(code)
      .message(if (code == 304) "Not Modified" else "OK")
    headers.forEach { (k, v) -> builder.header(k, v) }
    if (code != 304) {
      builder.body(body.toResponseBody("text/plain".toMediaTypeOrNull()))
    }
    return builder.build()
  }

  @Test
  fun `subscription 304 skips parsing and keeps profiles`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val store = SettingsDataStore(context)
    val repo = com.xraypulse.app.data.repository.ProfileRepository(
      db.serverProfileDao(),
      db.subscriptionDao(),
      store,
      com.xraypulse.app.vpn.VpnPingClient(context)
    )
    try {
      val subId = db.subscriptionDao().insert(
        com.xraypulse.app.data.local.SubscriptionEntity(name = "Sub", url = "https://example.com/sub")
      )
      val body = "vless://11111111-1111-1111-1111-111111111111@a.example.com:443?security=tls#Alpha"
      var respond304 = false
      var lastRequest: okhttp3.Request? = null
      repo.subscriptionFetcher = { request ->
        lastRequest = request
        if (respond304) {
          fakeSubscriptionResponse(request, 304)
        } else {
          fakeSubscriptionResponse(request, 200, body = body, headers = mapOf("ETag" to "\"v1\""))
        }
      }

      val first = repo.syncSubscription(db.subscriptionDao().getById(subId)!!)
      assertEquals(1, first.getOrThrow())
      assertEquals("\"v1\"", db.subscriptionDao().getById(subId)!!.etag)
      val profilesBefore = db.serverProfileDao().getAllOnce()
      assertEquals(1, profilesBefore.size)

      // 304: the fetcher was asked with the stored validator and nothing is
      // parsed or written, but the sync still reports success.
      respond304 = true
      val second = repo.syncSubscription(db.subscriptionDao().getById(subId)!!)
      assertEquals(1, second.getOrThrow())
      assertEquals("\"v1\"", lastRequest!!.header("If-None-Match"))
      val profilesAfter = db.serverProfileDao().getAllOnce()
      assertEquals(1, profilesAfter.size)
      assertEquals(profilesBefore.map { it.id }, profilesAfter.map { it.id })
    } finally {
      db.close()
    }
  }

  @Test
  fun `subscription with unchanged body skips the upsert and changed body preserves ids`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val db = androidx.room.Room.inMemoryDatabaseBuilder(
      context,
      com.xraypulse.app.data.local.AppDatabase::class.java
    ).allowMainThreadQueries().build()
    val store = SettingsDataStore(context)
    val repo = com.xraypulse.app.data.repository.ProfileRepository(
      db.serverProfileDao(),
      db.subscriptionDao(),
      store,
      com.xraypulse.app.vpn.VpnPingClient(context)
    )
    try {
      val subId = db.subscriptionDao().insert(
        com.xraypulse.app.data.local.SubscriptionEntity(name = "Sub", url = "https://example.com/sub")
      )
      val alphaUri = "vless://11111111-1111-1111-1111-111111111111@a.example.com:443?security=tls#Alpha"
      repo.subscriptionFetcher = { request ->
        fakeSubscriptionResponse(request, 200, body = alphaUri, headers = mapOf("ETag" to "\"v1\""))
      }
      assertEquals(1, repo.syncSubscription(db.subscriptionDao().getById(subId)!!).getOrThrow())
      val profilesBefore = db.serverProfileDao().getAllOnce()

      // Same body again (no 304): the digest matches, no parse/upsert happens,
      // only the validators are refreshed.
      repo.subscriptionFetcher = { request ->
        fakeSubscriptionResponse(request, 200, body = alphaUri, headers = mapOf("ETag" to "\"v2\""))
      }
      assertEquals(1, repo.syncSubscription(db.subscriptionDao().getById(subId)!!).getOrThrow())
      assertEquals("\"v2\"", db.subscriptionDao().getById(subId)!!.etag)
      val afterSameBody = db.serverProfileDao().getAllOnce()
      assertEquals(profilesBefore.map { it.id }, afterSameBody.map { it.id })

      // Changed body: profiles are updated and the existing id is preserved.
      val newBody = alphaUri + "\n" +
        "vless://22222222-2222-2222-2222-222222222222@b.example.com:443?security=tls#Beta"
      repo.subscriptionFetcher = { request ->
        fakeSubscriptionResponse(request, 200, body = newBody, headers = mapOf("ETag" to "\"v3\""))
      }
      assertEquals(2, repo.syncSubscription(db.subscriptionDao().getById(subId)!!).getOrThrow())
      val afterChange = db.serverProfileDao().getAllOnce()
      assertEquals(2, afterChange.size)
      assertEquals(profilesBefore.first().id, afterChange.first { it.name == "Alpha" }.id)
      assertEquals("\"v3\"", db.subscriptionDao().getById(subId)!!.etag)
    } finally {
      db.close()
    }
  }

}
