package com.xraypulse.app.data.repository

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.xraypulse.app.data.local.RoutingRuleDao
import com.xraypulse.app.data.local.RoutingRuleEntity
import com.xraypulse.app.data.local.ServerProfileDao
import com.xraypulse.app.data.local.ServerProfileEntity
import com.xraypulse.app.data.local.SettingsDataStore
import com.xraypulse.app.data.local.SubscriptionDao
import com.xraypulse.app.data.local.SubscriptionEntity
import com.xraypulse.app.data.parser.ShareUriParser
import com.xraypulse.app.data.xray.XrayConfigBuilder
import com.xraypulse.app.model.RoutingPreset
import com.xraypulse.app.model.AppLanguage
import com.xraypulse.app.model.VpnStatus
import com.xraypulse.app.model.AppSettings
import com.xraypulse.app.model.AppThemeMode
import com.xraypulse.app.model.InstalledAppInfo
import com.xraypulse.app.model.SplitTunnelMode
import com.xraypulse.app.vpn.LocalProxyState
import com.xraypulse.app.vpn.VpnPingClient
import com.xraypulse.app.vpn.VpnSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class ProfileRepository(
    private val profileDao: ServerProfileDao,
    private val subscriptionDao: SubscriptionDao,
    private val settingsDataStore: SettingsDataStore,
    private val vpnPingClient: VpnPingClient,
    // Needed to route our own OkHttp traffic through the local proxy while
    // the VPN is connected. Optional so tests can construct the repository
    // without an Android context.
    private val appContext: android.content.Context? = null
) {
    private val syncMutex = Mutex()
    private val dbMutationMutex = Mutex()

    /**
     * Test seam: when set, subscription sync reads its responses from here
     * instead of the real HTTP client, so 304 / validator handling can be
     * unit-tested without a server.
     */
    internal var subscriptionFetcher: (suspend (Request) -> okhttp3.Response)? = null

    private suspend fun existingProfileCount(subscriptionId: Long): Int =
        profileDao.getAllOnce().count { it.subscriptionId == subscriptionId }

    companion object {
        // Hard cap so a broken/huge subscription URL cannot exhaust memory.
        const val MAX_SUBSCRIPTION_BYTES: Long = 5L * 1024 * 1024
        // Marker message: localized by the UI layer when a subscription body
        // parses to zero recognizable servers.
        const val MSG_EMPTY_SUBSCRIPTION = "Subscription does not contain any recognizable servers"
    }
    /**
     * Direct client by default. The app package is excluded from the tunnel
     * (the Xray core needs that), so subscription sync normally reaches the
     * host directly, without riding the VPN. The local HTTP proxy endpoint is
     * only resolved so the request can be retried through the tunnel when the
     * direct attempt fails.
     *
     * Returns the client and whether the local proxy endpoint is available
     * for a fallback retry through the VPN.
     */
    private fun newHttpClient(): Pair<OkHttpClient, Boolean> {
        val endpoint = resolveProxyEndpoint()
        return buildHttpClient(endpoint) to (endpoint != null)
    }

    /**
     * Internal for tests: resolves the local proxy endpoint for sync traffic.
     * Relies on a direct liveness probe instead of the in-memory session
     * status: this process may have been started by WorkManager while the
     * tunnel is alive in :vpn, with the status broadcast not yet received.
     */
    internal fun resolveProxyEndpoint(): LocalProxyState.Endpoint? {
        val appCtx = appContext ?: return null
        return LocalProxyState.currentAlive(appCtx)
    }

    private fun buildHttpClient(endpoint: LocalProxyState.Endpoint?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
        if (endpoint != null) {
            builder.proxy(
                java.net.Proxy(
                    java.net.Proxy.Type.HTTP,
                    java.net.InetSocketAddress("127.0.0.1", endpoint.httpPort)
                )
            )
            builder.proxyAuthenticator { _, response ->
                // A second 407 means the secret is wrong (e.g. the endpoint
                // belongs to a different tunnel run): stop retrying so OkHttp
                // does not replay the request up to its limit.
                if (response.request.header("Proxy-Authorization") != null) null
                else response.request.newBuilder()
                    .header("Proxy-Authorization", okhttp3.Credentials.basic("pulse", endpoint.secret))
                    .build()
            }
        }
        return builder.build()
    }

    // Ping results are written straight to the DB, so a batch ping emits many
    // list updates in a row: sample() keeps recompositions to one per 250 ms.
    val profilesFlow: Flow<List<ServerProfileEntity>> = profileDao.observeAll().sample(250)
    val subscriptionsFlow: Flow<List<SubscriptionEntity>> = subscriptionDao.observeAll()

    suspend fun getProfileById(id: Long): ServerProfileEntity? = profileDao.getById(id)

    suspend fun getFirstProfileOrNull(): ServerProfileEntity? = profileDao.getAllOnce().firstOrNull()

    suspend fun importFromText(rawText: String): Int {
        val parsed = ShareUriParser.parseBulk(rawText, subscriptionId = null)
        if (parsed.isEmpty()) return 0
        val existingLocal = profileDao.getAllOnce().filter { it.subscriptionId == null }
        val baseOrder = (existingLocal.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val orderedParsed = parsed.mapIndexed { index, profile ->
            profile.copy(sortOrder = baseOrder + index)
        }
        orderedParsed
            .filter { it.allowInsecure && !XrayConfigBuilder.hasValidTlsPin(it) }
            .forEach {
                // Xray core removed insecure TLS; surface this immediately at
                // import time. A valid certificate pin is exempt: it replaces
                // normal validation entirely.
                com.xraypulse.app.vpn.VpnSessionManager.appendLog(
                    "Warning: profile '" + it.name + "' uses allowInsecure, which is not supported by the Xray core and will not connect"
                )
            }
        val insertedIds = profileDao.insertAll(orderedParsed)
        // Importing never changes the user's selected server: the imported
        // profiles appear in the list, the selection stays as the user set it.
        return insertedIds.size
    }

    suspend fun reorderProfiles(orderedIds: List<Long>) {
        if (orderedIds.isEmpty()) return
        profileDao.updateSortOrders(orderedIds)
    }

    suspend fun reorderSubscriptions(orderedIds: List<Long>) {
        if (orderedIds.isEmpty()) return
        subscriptionDao.updateSortOrders(orderedIds)
    }

    suspend fun addAndSyncSubscription(name: String, url: String): Result<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            runCatching {
                val cleanUrl = url.trim()
                require(cleanUrl.startsWith("https://", ignoreCase = true)) {
                    "Subscription URL must start with https://"
                }
                val displayName = name.trim().ifBlank {
                    runCatching { java.net.URI(cleanUrl).host ?: "Subscription" }.getOrDefault("Subscription")
                }
                // Новая карточка добавляется в конец списка: sortOrder идёт за
                // текущим максимумом, а не с нуля, иначе она обгонит карточки,
                // которые пользователь уже расставил вручную.
                val nextSortOrder = (subscriptionDao.getAllOnce().maxOfOrNull { it.sortOrder } ?: -1) + 1
                val subId = subscriptionDao.insert(
                    SubscriptionEntity(name = displayName, url = cleanUrl, sortOrder = nextSortOrder)
                )
                try {
                    syncSubscriptionInternal(subId, cleanUrl, displayName).getOrThrow()
                } catch (err: Throwable) {
                    // Неудачное добавление не должно оставлять пустую
                    // карточку: повторная попытка создала бы дубль.
                    runCatching { subscriptionDao.deleteById(subId) }
                    throw err
                }
            }
        }
    }

    suspend fun purgeLegacyTestSubscriptions() = withContext(Dispatchers.IO) {
        dbMutationMutex.withLock {
            val subs = subscriptionDao.getAllOnce()
            val testSubs = subs.filter {
                it.url.startsWith("dev://", ignoreCase = true) ||
                    it.name == "Test Subscription"
            }
            if (testSubs.isEmpty()) return@withContext
            testSubs.forEach { sub ->
                profileDao.deleteBySubscription(sub.id)
                subscriptionDao.deleteById(sub.id)
            }
            val selected = settingsDataStore.getOnce().selectedProfileId
            if (selected != null && profileDao.getById(selected) == null) {
                settingsDataStore.setSelectedProfileId(profileDao.getAllOnce().firstOrNull()?.id)
            }
        }
    }

    suspend fun syncSubscription(subscription: SubscriptionEntity): Result<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            syncSubscriptionInternal(subscription.id, subscription.url, subscription.name)
        }
    }

    suspend fun syncAllAutoSubscriptions(): Int = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            var updatedSubs = 0
            subscriptionDao.getAllOnce().forEach { sub ->
                if (sub.url.startsWith("https://", ignoreCase = true)) {
                    syncSubscriptionInternal(sub.id, sub.url, sub.name).onSuccess {
                        updatedSubs++
                    }
                }
            }
            updatedSubs
        }
    }

    suspend fun syncDueSubscriptions(
        intervalHours: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): Int = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val intervalMs = intervalHours.coerceIn(1, 168) * 3_600_000L
            var updatedSubs = 0
            subscriptionDao.getAllOnce().forEach { sub ->
                if (sub.url.startsWith("https://", ignoreCase = true) &&
                    (nowMillis - sub.lastUpdatedAt >= intervalMs)
                ) {
                    syncSubscriptionInternal(sub.id, sub.url, sub.name).onSuccess {
                        updatedSubs++
                    }
                }
            }
            updatedSubs
        }
    }

    suspend fun nextAutoUpdateDelayMs(
        intervalHours: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): Long? = withContext(Dispatchers.IO) {
        val intervalMs = intervalHours.coerceIn(1, 168) * 3_600_000L
        val httpsSubs = subscriptionDao.getAllOnce().filter {
            it.url.startsWith("https://", ignoreCase = true)
        }
        if (httpsSubs.isEmpty()) return@withContext null
        httpsSubs.minOf { sub ->
            val elapsed = (nowMillis - sub.lastUpdatedAt).coerceAtLeast(0L)
            (intervalMs - elapsed).coerceAtLeast(0L)
        }
    }

    suspend fun renameSubscription(subscriptionId: Long, newName: String) {
        val clean = newName.trim()
        if (clean.isNotEmpty()) {
            subscriptionDao.renameById(subscriptionId, clean)
        }
    }

    suspend fun deleteSubscription(subscriptionId: Long) = withContext(Dispatchers.IO) {
        dbMutationMutex.withLock {
            profileDao.deleteBySubscription(subscriptionId)
            subscriptionDao.deleteById(subscriptionId)
            val settings = settingsDataStore.getOnce()
            val selected = settings.selectedProfileId
            if (selected != null && profileDao.getById(selected) == null) {
                settingsDataStore.setSelectedProfileId(profileDao.getAllOnce().firstOrNull()?.id)
            }
            val lastConnected = settings.lastConnectedProfileId
            if (lastConnected != null && profileDao.getById(lastConnected) == null) {
                settingsDataStore.setLastConnectedProfileId(null)
            }
        }
    }

    suspend fun deleteProfile(profileId: Long) = withContext(Dispatchers.IO) {
        dbMutationMutex.withLock {
            // A deleted subscription server must come back on the next sync:
            // drop the subscription's conditional-request cache so the full
            // body is re-downloaded instead of answered with 304/unchanged.
            val profile = profileDao.getById(profileId)
            val subscriptionId = profile?.subscriptionId
            profileDao.deleteById(profileId)
            if (subscriptionId != null) {
                subscriptionDao.clearConditionalCache(subscriptionId)
            }
            val settings = settingsDataStore.getOnce()
            val selected = settings.selectedProfileId
            if (selected != null && profileDao.getById(selected) == null) {
                settingsDataStore.setSelectedProfileId(profileDao.getAllOnce().firstOrNull()?.id)
            }
            val lastConnected = settings.lastConnectedProfileId
            if (lastConnected != null && profileDao.getById(lastConnected) == null) {
                settingsDataStore.setLastConnectedProfileId(null)
            }
        }
    }

    /**
     * Real HTTP execution, VPN-first: the app package bypasses the tunnel, so
     * a direct request would hand the subscription host to the ISP and the
     * real IP to the subscription server while the VPN is connected. When the
     * local proxy endpoint is alive, the request rides the VPN first; only if
     * that fails is a single direct attempt made. Without a tunnel it is a
     * single direct request.
     */
    private suspend fun executeSubscriptionRequest(request: Request): okhttp3.Response {
        val (client, viaProxy) = newHttpClient()
        return executeWithVpnFallback(
            viaProxy = viaProxy,
            proxyCall = { client.newCall(request).execute() },
            directCall = { buildHttpClient(null).newCall(request).execute() }
        )
    }

    /**
     * Internal for tests: the VPN-then-direct transport policy for sync.
     */
    internal suspend fun executeWithVpnFallback(
        viaProxy: Boolean,
        proxyCall: suspend () -> okhttp3.Response,
        directCall: suspend () -> okhttp3.Response
    ): okhttp3.Response {
        if (!viaProxy) return directCall()
        return try {
            proxyCall()
        } catch (e: java.io.IOException) {
            // The published proxy endpoint refused the connection: the :vpn
            // process died without cleanup. Drop the stale state and retry
            // directly so the sync still succeeds.
            if (e is java.net.ConnectException) {
                appContext?.let { LocalProxyState.clear(it) }
            }
            VpnSessionManager.appendLog(
                "Subscription sync through the VPN failed (" + (e.message ?: e.javaClass.simpleName) + "); falling back to a direct request"
            )
            try {
                directCall()
            } catch (directError: java.io.IOException) {
                directError.addSuppressed(e)
                throw directError
            }
        }
    }

    private suspend fun syncSubscriptionInternal(
        subscriptionId: Long,
        url: String,
        fallbackName: String
    ): Result<Int> = runCatching {
        require(url.startsWith("https://", ignoreCase = true)) {
            "Subscription URL must start with https://"
        }
        val subscription = subscriptionDao.getById(subscriptionId)
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "XRayPulse/1.0 v2rayNG")
            .apply {
                // Conditional request: an unchanged subscription answers 304
                // and the whole parse + upsert pipeline below is skipped.
                subscription?.etag?.takeIf { it.isNotBlank() }?.let { header("If-None-Match", it) }
                subscription?.lastModified?.takeIf { it.isNotBlank() }?.let { header("If-Modified-Since", it) }
            }
            .build()
        val response = subscriptionFetcher?.invoke(request) ?: executeSubscriptionRequest(request)
        response.use { response ->
            if (response.code == 304) {
                // Not modified: nothing to parse or write, just refresh the
                // last-check time so schedule-based syncing stays aligned.
                subscriptionDao.getById(subscriptionId)?.let { existing ->
                    subscriptionDao.update(existing.copy(lastUpdatedAt = System.currentTimeMillis()))
                }
                VpnSessionManager.appendLog("Subscription \"$fallbackName\" unchanged (HTTP 304)")
                return@runCatching existingProfileCount(subscriptionId)
            }
            if (!response.isSuccessful) {
                error("HTTP ${response.code}")
            }
            val contentLength = response.body?.contentLength() ?: -1L
            require(contentLength <= MAX_SUBSCRIPTION_BYTES) {
                "Subscription too large: " + contentLength + " bytes (limit " + MAX_SUBSCRIPTION_BYTES + " bytes)"
            }
            val bodyBytes = response.body?.byteStream()?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var read: Int
                var total = 0
                while (input.read(buf).also { read = it } >= 0) {
                    total += read
                    if (total > MAX_SUBSCRIPTION_BYTES) {
                        error("Subscription exceeds the 5 MB limit")
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: ByteArray(0)
            val bodySha256 = java.security.MessageDigest.getInstance("SHA-256")
                .digest(bodyBytes)
                .joinToString("") { String.format("%02x", it) }
            if (subscription != null && subscription.bodySha256.isNotBlank() &&
                subscription.bodySha256 == bodySha256
            ) {
                // Identical body to the last successful sync: skip parsing and
                // the DB upsert, only refresh the time and store the (possibly
                // new) validators.
                subscriptionDao.getById(subscriptionId)?.let { existing ->
                    subscriptionDao.update(
                        existing.copy(
                            lastUpdatedAt = System.currentTimeMillis(),
                            etag = response.header("ETag").orEmpty(),
                            lastModified = response.header("Last-Modified").orEmpty()
                        )
                    )
                }
                VpnSessionManager.appendLog("Subscription \"$fallbackName\" body unchanged; sync skipped")
                return@runCatching existingProfileCount(subscriptionId)
            }
            // Parsing is CPU work on a potentially large list: keep it off IO.
            val profiles = withContext(Dispatchers.Default) {
                ShareUriParser.parseBulk(String(bodyBytes, Charsets.UTF_8), subscriptionId = subscriptionId)
            }
            if (profiles.isEmpty()) {
                // Never wipe existing profiles just because the source returned
                // content we could not recognize.
                error(ProfileRepository.MSG_EMPTY_SUBSCRIPTION)
            }
            val userInfo = parseSubscriptionUserInfo(response.header("Subscription-Userinfo"))
            val rawTitleHeader = response.header("Profile-Title")?.trim()
            val titleHeader = rawTitleHeader?.let { header ->
                if (header.startsWith("base64:", ignoreCase = true)) {
                    val encoded = header.substringAfter(":").trim()
                    runCatching {
                        val cleaned = encoded.replace('-', '+').replace('_', '/')
                        val padded = cleaned.padEnd((cleaned.length + 3) / 4 * 4, '=')
                        String(android.util.Base64.decode(padded, android.util.Base64.DEFAULT), java.nio.charset.StandardCharsets.UTF_8)
                    }.getOrNull()?.trim()
                } else {
                    header
                }
            }?.takeIf { it.isNotBlank() }

            applySyncedSubscriptionResult(
                subscriptionId = subscriptionId,
                fallbackName = fallbackName,
                profiles = profiles,
                titleHeader = titleHeader,
                uploadBytes = userInfo.upload,
                downloadBytes = userInfo.download,
                totalBytes = userInfo.total,
                expireTimestampSec = userInfo.expire,
                etag = response.header("ETag"),
                lastModifiedHeader = response.header("Last-Modified"),
                bodySha256 = bodySha256,
            )
        }
    }.onFailure { e ->
        // Surface sync failures in the in-app log on every path (manual
        // refresh, auto-sync and WorkManager); the manual UI path also
        // shows a notification with this error text.
        VpnSessionManager.appendLog(
            "Subscription \"" + fallbackName + "\" sync failed: " + (e.message ?: e.javaClass.simpleName)
        )
    }

    internal suspend fun applySyncedSubscriptionResult(
        subscriptionId: Long,
        fallbackName: String,
        profiles: List<ServerProfileEntity>,
        titleHeader: String? = null,
        uploadBytes: Long = 0L,
        downloadBytes: Long = 0L,
        totalBytes: Long = 0L,
        expireTimestampSec: Long = 0L,
        etag: String? = null,
        lastModifiedHeader: String? = null,
        bodySha256: String = ""
    ): Int = dbMutationMutex.withLock {
        val existing = subscriptionDao.getById(subscriptionId) ?: return@withLock 0
        if (profiles.isEmpty()) {
            // Refuse to apply an empty result: keep existing profiles intact.
            throw IllegalStateException(ProfileRepository.MSG_EMPTY_SUBSCRIPTION)
        }

        val previousProfiles = profileDao.getAllOnce().filter { it.subscriptionId == subscriptionId }
        val hasCustomOrdering = previousProfiles.any { it.sortOrder != 0 }
        val previousOrderByKey = previousProfiles.mapIndexed { idx, item ->
            profileOrderKey(item) to (if (hasCustomOrdering) item.sortOrder else idx)
        }.toMap()
        val selectedId = settingsDataStore.getOnce().selectedProfileId
        val selectedWasInThisSub = selectedId != null && previousProfiles.any { it.id == selectedId }
        val previousSelectedKey = previousProfiles.find { it.id == selectedId }?.let { profileOrderKey(it) }

        val nextBaseOrder = (previousOrderByKey.values.maxOrNull() ?: -1) + 1
        var appendCounter = 0
        val previousByKey = previousProfiles.associateBy { profileOrderKey(it) }
        val orderedProfiles = profiles.map { p ->
            val key = profileOrderKey(p)
            val preserved = previousOrderByKey[key]
            val previous = previousByKey[key]
            if (previous != null) {
                // Same server as before: keep its id, sort position and measured
                // latency so the UI and selection stay stable across syncs.
                p.copy(
                    id = previous.id,
                    sortOrder = preserved ?: previous.sortOrder,
                    latencyMs = previous.latencyMs,
                    updatedAt = previous.updatedAt
                )
            } else {
                p.copy(sortOrder = preserved ?: (nextBaseOrder + appendCounter++))
            }
        }

        val insertedIds = profileDao.upsertSubscriptionProfiles(subscriptionId, orderedProfiles)

        val shouldReplaceName = titleHeader != null &&
            (existing.name == fallbackName || existing.name == "Subscription")
        subscriptionDao.update(
            existing.copy(
                name = if (shouldReplaceName) titleHeader!! else existing.name,
                lastUpdatedAt = System.currentTimeMillis(),
                uploadBytes = uploadBytes,
                downloadBytes = downloadBytes,
                totalBytes = totalBytes,
                expireTimestampSec = expireTimestampSec,
                etag = etag.orEmpty(),
                lastModified = lastModifiedHeader.orEmpty(),
                bodySha256 = bodySha256
            )
        )

        if (selectedWasInThisSub) {
            val matchingIdx = previousSelectedKey?.let { key ->
                orderedProfiles.indexOfFirst { profileOrderKey(it) == key }
            } ?: -1
            if (matchingIdx >= 0 && insertedIds.isNotEmpty() && matchingIdx < insertedIds.size) {
                settingsDataStore.setSelectedProfileId(insertedIds[matchingIdx])
            } else {
                // Сервер исчез из подписки (или из базы): выбор сбрасываем явно
                // и сообщаем в журнал, а не молча подставляем первый сервер.
                settingsDataStore.setSelectedProfileId(null)
                VpnSessionManager.appendLog(
                    "ERROR: selected server disappeared from subscription \"$fallbackName\"; selection cleared"
                )
            }
        }
        // Adding or resyncing a subscription never auto-selects its servers:
        // the user's current choice is kept, or the selection stays empty
        // when the user has not picked a server.
        val lastConnected = settingsDataStore.getOnce().lastConnectedProfileId
        if (lastConnected != null && profileDao.getById(lastConnected) == null) {
            settingsDataStore.setLastConnectedProfileId(null)
        }
        orderedProfiles.size
    }

    private fun profileOrderKey(profile: ServerProfileEntity): String =
        // Имя не входит в ключ: переименование сервера в подписке не должно
        // разрывать его связь с пользовательским выбором и порядком.
        "${profile.protocol.name}|${profile.address}|${profile.port}|${profile.credential}"

    suspend fun testProfileLatency(profile: ServerProfileEntity): Long = withContext(Dispatchers.IO) {
        val settings = settingsDataStore.getOnce()
        val testConfig = XrayConfigBuilder.buildLatencyTestConfig(profile, settings)
        val latency = vpnPingClient.measureDelay(testConfig, profile.address, profile.port)
        profileDao.updateLatency(profile.id, latency)
        latency
    }

    private data class SubUserInfo(
        val upload: Long = 0L,
        val download: Long = 0L,
        val total: Long = 0L,
        val expire: Long = 0L
    )

    private fun parseSubscriptionUserInfo(header: String?): SubUserInfo {
        if (header.isNullOrBlank()) return SubUserInfo()
        val map = header.split(";").mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null
            else part.substring(0, idx).trim().lowercase() to (part.substring(idx + 1).trim().toLongOrNull() ?: 0L)
        }.toMap()
        return SubUserInfo(
            upload = map["upload"] ?: 0L,
            download = map["download"] ?: 0L,
            total = map["total"] ?: 0L,
            expire = map["expire"] ?: 0L
        )
    }
}

class RoutingRepository(
    private val context: Context,
    private val routingRuleDao: RoutingRuleDao
) {
    suspend fun getEnabledRulesOnce(): List<RoutingRuleEntity> = routingRuleDao.getEnabledOnce()

    suspend fun loadLaunchableApps(): List<InstalledAppInfo> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
        resolveInfos
            .mapNotNull { info ->
                val appInfo = info.activityInfo?.applicationInfo ?: return@mapNotNull null
                val pkg = appInfo.packageName
                if (pkg == context.packageName) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                InstalledAppInfo(
                    packageName = pkg,
                    label = label,
                    isSystemApp = isSystem
                )
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }
}

class SettingsRepository(private val dataStore: SettingsDataStore) {
    val settingsFlow: Flow<AppSettings> = dataStore.settingsFlow

    suspend fun getSettingsOnce(): AppSettings = dataStore.getOnce()
    suspend fun setSelectedProfileId(id: Long?) = dataStore.setSelectedProfileId(id)
    suspend fun setLastConnectedProfileId(id: Long?) = dataStore.setLastConnectedProfileId(id)
    suspend fun setSplitTunnelMode(mode: SplitTunnelMode) = dataStore.setSplitTunnelMode(mode)
    suspend fun toggleSplitTunnelPackage(pkg: String) = dataStore.toggleSplitTunnelPackage(pkg)
    suspend fun setThemeMode(mode: AppThemeMode) = dataStore.setThemeMode(mode)
    suspend fun setDynamicColorEnabled(enabled: Boolean) = dataStore.setDynamicColorEnabled(enabled)
    suspend fun setAppLanguage(language: AppLanguage) = dataStore.setAppLanguage(language)
    suspend fun setMarqueeEnabled(enabled: Boolean) = dataStore.setMarqueeEnabled(enabled)
    suspend fun setBypassLan(bypass: Boolean) = dataStore.setBypassLan(bypass)
    suspend fun setRoutingPreset(preset: RoutingPreset) = dataStore.setRoutingPreset(preset)
    suspend fun setMtu(mtu: Int) = dataStore.setMtu(mtu)
    suspend fun setEnableIpv6(enabled: Boolean) = dataStore.setEnableIpv6(enabled)
    suspend fun setVerboseLogging(enabled: Boolean) = dataStore.setVerboseLogging(enabled)
    suspend fun setMuxSettings(enabled: Boolean, concurrency: Int, xudpConcurrency: Int) =
        dataStore.setMuxSettings(enabled, concurrency, xudpConcurrency)
    suspend fun setFragmentSettings(
        enabled: Boolean,
        packets: String,
        length: String,
        interval: String
    ) = dataStore.setFragmentSettings(enabled, packets, length, interval)
    suspend fun setAutoUpdateSettings(
        enabled: Boolean,
        onLaunch: Boolean,
        bySchedule: Boolean,
        intervalHours: Int
    ) = dataStore.setAutoUpdateSettings(enabled, onLaunch, bySchedule, intervalHours)
    suspend fun setCustomAccentColor(argb: Long?) = dataStore.setCustomAccentColor(argb)
    suspend fun setCustomBackgroundColor(argb: Long?) = dataStore.setCustomBackgroundColor(argb)
    suspend fun setConnectingRotationSpeed(degPerSec: Int) = dataStore.setConnectingRotationSpeed(degPerSec)
    suspend fun setConnectedRotationSpeed(degPerSec: Int) = dataStore.setConnectedRotationSpeed(degPerSec)
    suspend fun setConnectButtonShape(shape: com.xraypulse.app.model.ConnectButtonShape) =
        dataStore.setConnectButtonShape(shape)
    suspend fun setButtonShapeParams(params: com.xraypulse.app.model.ButtonShapeParams) =
        dataStore.setButtonShapeParams(params)
}
