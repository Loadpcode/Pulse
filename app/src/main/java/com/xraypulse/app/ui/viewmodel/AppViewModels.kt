package com.xraypulse.app.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.xraypulse.app.AppContainer
import com.xraypulse.app.data.local.ServerProfileEntity
import com.xraypulse.app.data.local.SubscriptionEntity
import com.xraypulse.app.data.work.SubscriptionSyncScheduler
import com.xraypulse.app.data.xray.XrayConfigBuilder
import com.xraypulse.app.model.RoutingPreset
import com.xraypulse.app.model.AppLanguage
import com.xraypulse.app.model.AppSettings
import com.xraypulse.app.model.AppThemeMode
import com.xraypulse.app.model.ButtonShapeParams
import com.xraypulse.app.model.ConnectButtonShape
import com.xraypulse.app.model.InstalledAppInfo
import com.xraypulse.app.model.SplitTunnelMode
import com.xraypulse.app.model.VpnSessionState
import android.os.SystemClock
import com.xraypulse.app.vpn.VpnSessionManager
import com.xraypulse.app.vpn.XrayVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ConnectUiState(
    val session: VpnSessionState = VpnSessionState(),
    val settings: AppSettings = AppSettings(),
    val profiles: List<ServerProfileEntity> = emptyList(),
    val subscriptions: List<SubscriptionEntity> = emptyList(),
    val selectedProfile: ServerProfileEntity? = null,
    val testingProfileIds: Set<Long> = emptySet(),
    val isSyncing: Boolean = false,
    val syncingSubscriptionIds: Set<Long> = emptySet()
)

class ConnectViewModel(private val container: AppContainer) : ViewModel() {

    private val testingProfileIds = MutableStateFlow<Set<Long>>(emptySet())
    private val syncing = MutableStateFlow(false)
    private val syncingSubIds = MutableStateFlow<Set<Long>>(emptySet())

    // Ping cache: a successful measurement is reused for a few minutes, so
    // coming back to the screen (or re-opening the app) does not re-ping
    // every server immediately. profileId -> (latencyMs, sampledAtElapsed).
    private val pingCache = java.util.concurrent.ConcurrentHashMap<Long, Pair<Long, Long>>()
    private val pingJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()
    private var batchPingJob: Job? = null

    // Ignore log churn in ConnectUiState so only connection status, errors, or
    // metadata recompose ConnectScreen; per-second traffic moved to its own
    // VpnSessionManager.traffic flow and no longer touches the session state.
    private val structuralSessionFlow = VpnSessionManager.state
        .map { state -> state.copy(logs = emptyList(), lastGeneratedConfig = "") }
        .distinctUntilChanged()

    val sessionTrafficBytesFlow: StateFlow<Long> = VpnSessionManager.traffic
        .map { it.totalRxBytes + it.totalTxBytes }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = VpnSessionManager.traffic.value.let { it.totalRxBytes + it.totalTxBytes }
        )

    private data class CombineRight(
        val subscriptions: List<SubscriptionEntity>,
        val testingProfileIds: Set<Long>,
        val isSyncing: Boolean,
        val syncingSubIds: Set<Long>
    )

    val uiState: StateFlow<ConnectUiState> = combine(
        combine(
            structuralSessionFlow,
            container.settingsRepository.settingsFlow,
            container.profileRepository.profilesFlow
        ) { session, settings, profiles ->
            Triple(session, settings, profiles)
        },
        combine(
            container.profileRepository.subscriptionsFlow,
            testingProfileIds,
            syncing,
            syncingSubIds
        ) { subscriptions, pIds, isSyncing, subIds ->
            CombineRight(subscriptions, pIds, isSyncing, subIds)
        }
    ) { left, right ->
        val (session, settings, profiles) = left
        val selected = profiles.find { it.id == settings.selectedProfileId } ?: profiles.firstOrNull()
        ConnectUiState(
            session = session,
            settings = settings,
            profiles = profiles,
            subscriptions = right.subscriptions,
            selectedProfile = selected,
            testingProfileIds = right.testingProfileIds,
            isSyncing = right.isSyncing,
            syncingSubscriptionIds = right.syncingSubIds
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = ConnectUiState()
    )

    private val initialLaunchSyncDone = MutableStateFlow(false)
    private var lastForegroundSyncElapsedMs: Long = -1L

    init {
        viewModelScope.launch {
            container.profileRepository.purgeLegacyTestSubscriptions()
            val initialSettings = container.settingsRepository.getSettingsOnce()
            if (initialSettings.autoUpdateSubscriptions && initialSettings.autoUpdateOnLaunch) {
                lastForegroundSyncElapsedMs = SystemClock.elapsedRealtime()
                container.profileRepository.syncAllAutoSubscriptions()
            }
            initialLaunchSyncDone.value = true
        }
        // Scheduled auto-update runs in WorkManager: periodic, network-
        // constrained, and alive while the app UI is closed. The ViewModel
        // only (re)schedules it when the relevant settings change; manual and
        // on-launch syncs stay here.
        viewModelScope.launch {
            container.settingsRepository.settingsFlow
                .distinctUntilChanged { old, new ->
                    old.autoUpdateSubscriptions == new.autoUpdateSubscriptions &&
                        old.autoUpdateBySchedule == new.autoUpdateBySchedule &&
                        old.autoUpdateIntervalHours == new.autoUpdateIntervalHours
                }
                .collect { settings ->
                    SubscriptionSyncScheduler.scheduleFromSettings(container.appContext, settings)
                }
        }
    }

    fun onAppEnteredForeground() {
        viewModelScope.launch {
            initialLaunchSyncDone.first { it }
            val currentSettings = container.settingsRepository.getSettingsOnce()
            if (!currentSettings.autoUpdateSubscriptions || !currentSettings.autoUpdateOnLaunch) {
                return@launch
            }
            val nowElapsed = SystemClock.elapsedRealtime()
            val last = lastForegroundSyncElapsedMs
            if (last >= 0L && (nowElapsed - last) < FOREGROUND_SYNC_MIN_GAP_MS) {
                return@launch
            }
            lastForegroundSyncElapsedMs = nowElapsed
            container.profileRepository.syncAllAutoSubscriptions()
        }
    }

    companion object {
        private const val FOREGROUND_SYNC_MIN_GAP_MS = 3_000L
        private const val PING_CACHE_TTL_MS = 3 * 60_000L
    }

    private fun isPingFresh(profileId: Long): Boolean {
        val cached = pingCache[profileId] ?: return false
        return SystemClock.elapsedRealtime() - cached.second < PING_CACHE_TTL_MS
    }

    /** Cancels every running latency test (used when the UI leaves the screen). */
    fun cancelPings() {
        batchPingJob?.cancel()
        batchPingJob = null
        pingJobs.values.forEach { runCatching { it.cancel() } }
        pingJobs.clear()
    }

    override fun onCleared() {
        cancelPings()
        super.onCleared()
    }

    fun refreshSubscription(subscriptionId: Long?, onComplete: (Result<Int>) -> Unit = {}) {
        if (subscriptionId != null) {
            var acquired = false
            syncingSubIds.update { current ->
                if (subscriptionId in current) current
                else {
                    acquired = true
                    current + subscriptionId
                }
            }
            if (!acquired) return
        } else {
            if (syncing.value) return
            syncing.value = true
        }

        viewModelScope.launch {
            val current = uiState.value
            val targetSub = subscriptionId?.let { id ->
                current.subscriptions.find { it.id == id }
            } ?: current.subscriptions.firstOrNull()

            val result = if (targetSub != null) {
                container.profileRepository.syncSubscription(targetSub)
            } else {
                Result.success(0)
            }

            // Resynced servers may have changed: their cached pings are stale.
            if (targetSub != null) {
                current.profiles
                    .filter { it.subscriptionId == targetSub.id }
                    .forEach { pingCache.remove(it.id) }
            }
            if (subscriptionId != null) {
                syncingSubIds.update { it - subscriptionId }
            } else {
                syncing.value = false
            }
            onComplete(result)
        }
    }

    fun renameSubscription(subscriptionId: Long, newName: String) {
        viewModelScope.launch {
            container.profileRepository.renameSubscription(subscriptionId, newName)
        }
    }

    fun deleteProfile(profileId: Long) {
        viewModelScope.launch {
            container.profileRepository.deleteProfile(profileId)
        }
    }

    fun deleteSubscription(subscriptionId: Long) {
        viewModelScope.launch {
            container.profileRepository.deleteSubscription(subscriptionId)
        }
    }

    fun selectProfile(profileId: Long) {
        viewModelScope.launch {
            container.settingsRepository.setSelectedProfileId(profileId)
        }
    }

    fun reorderProfiles(orderedIds: List<Long>) {
        if (orderedIds.isEmpty()) return
        viewModelScope.launch {
            container.profileRepository.reorderProfiles(orderedIds)
        }
    }

    fun reorderSubscriptions(orderedIds: List<Long>) {
        if (orderedIds.isEmpty()) return
        viewModelScope.launch {
            container.profileRepository.reorderSubscriptions(orderedIds)
        }
    }

    fun startVpn(context: Context, profileId: Long) {
        val appContext = context.applicationContext
        cancelPings()
        viewModelScope.launch(Dispatchers.IO) {
            val settings = container.settingsRepository.getSettingsOnce()
            val profile = container.profileRepository.getProfileById(profileId)
                ?: container.profileRepository.getFirstProfileOrNull()
            if (profile == null) {
                VpnSessionManager.setError(appContext.getString(com.xraypulse.app.R.string.error_no_profile_selected))
                return@launch
            }
            // Xray core removed insecure TLS (allowInsecure): refuse to start with a
            // clear error on every launch path (app, tile, Always-on, restart).
            if (XrayConfigBuilder.validateLaunchProfile(profile) != null) {
                VpnSessionManager.setError(appContext.getString(com.xraypulse.app.R.string.error_insecure_tls_unsupported))
                return@launch
            }
            val customRules = container.routingRepository.getEnabledRulesOnce()
            val configJson = XrayConfigBuilder.buildFullConfig(profile, settings, customRules)
            com.xraypulse.app.vpn.VpnLaunchStore.write(appContext, profile, settings, configJson)
            // Start the service before anything else: the payload is on disk and
            // the service bring-up is the longest part of the connect.
            VpnSessionManager.setConnecting(profile, configJson)
            XrayVpnService.start(appContext, profile.id)
            viewModelScope.launch {
                container.settingsRepository.setLastConnectedProfileId(profile.id)
            }
        }
    }

    fun stopVpn(context: Context) {
        VpnSessionManager.setDisconnecting()
        XrayVpnService.stop(context.applicationContext)
    }

    fun testProfilePing(profile: ServerProfileEntity) {
        if (isPingFresh(profile.id)) return
        var acquired = false
        testingProfileIds.update { current ->
            if (profile.id in current) current
            else {
                acquired = true
                current + profile.id
            }
        }
        if (!acquired) return
        val job = viewModelScope.launch {
            try {
                val latency = container.profileRepository.testProfileLatency(profile)
                if (latency > 0L) {
                    pingCache[profile.id] = latency to SystemClock.elapsedRealtime()
                }
            } finally {
                testingProfileIds.update { it - profile.id }
                pingJobs.remove(profile.id)
            }
        }
        pingJobs[profile.id] = job
    }

    fun testSubscriptionPing(subscriptionId: Long?) {
        val targets = uiState.value.profiles.filter { it.subscriptionId == subscriptionId }
        if (targets.isEmpty()) return
        // A new batch replaces the running one, and fresh cache entries are
        // not measured again, so repeated calls stay cheap.
        batchPingJob?.cancel()
        batchPingJob = viewModelScope.launch {
            targets.chunked(4).forEach { batch ->
                batch.map { profile ->
                    async {
                        if (isPingFresh(profile.id)) return@async
                        var acquired = false
                        testingProfileIds.update { current ->
                            if (profile.id in current) current
                            else {
                                acquired = true
                                current + profile.id
                            }
                        }
                        if (acquired) {
                            try {
                                val latency = container.profileRepository.testProfileLatency(profile)
                                if (latency > 0L) {
                                    pingCache[profile.id] = latency to SystemClock.elapsedRealtime()
                                }
                            } finally {
                                testingProfileIds.update { it - profile.id }
                                pingJobs.remove(profile.id)
                            }
                        }
                    }
                }.awaitAll()
            }
        }
    }

    suspend fun importFromText(raw: String): Result<Int> {
        val trimmed = raw.trim()
        if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return container.profileRepository.addAndSyncSubscription(name = "", url = trimmed)
        }
        val parsedResult = runCatching { container.profileRepository.importFromText(trimmed) }
        val importedCount = parsedResult.getOrNull() ?: 0
        if (importedCount > 0) {
            return parsedResult
        }
        val embeddedUrl = EMBEDDED_SUB_URL_REGEX.find(trimmed)
            ?.value
            ?.trimEnd(',', ';', '.', ')', ']', '>', '"', '\'')
        return if (!embeddedUrl.isNullOrBlank()) {
            container.profileRepository.addAndSyncSubscription(name = "", url = embeddedUrl)
        } else {
            parsedResult
        }
    }
}

private val EMBEDDED_SUB_URL_REGEX = Regex("""(?i)\bhttps?://[^\s<>"]+""")

// Ключи конфига, значения которых — секреты (UUID VLESS/VMess, пароль Trojan,
// auth Hysteria2, пароль obfs). "noauth" — легитимное значение auth, не секрет.
private val CONFIG_SECRET_KEYS = listOf("id", "password", "auth")
private val CONFIG_SECRET_VALUES_TO_KEEP = setOf("noauth", "none", "auto")

/**
 * Маскирует секреты в JSON конфига для предпросмотра/копирования/шаринга:
 * наружу уходит только замаскированный текст, реальный конфиг живёт в
 * VpnSessionManager.lastGeneratedConfig.
 */
internal fun maskConfigSecrets(json: String): String {
    if (json.isBlank()) return json
    var masked = json
    for (key in CONFIG_SECRET_KEYS) {
        masked = masked.replace(Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"")) { match ->
            val value = match.groupValues[1]
            if (value.isBlank() || value.lowercase() in CONFIG_SECRET_VALUES_TO_KEEP) {
                match.value
            } else {
                val short = if (value.length <= 6) "••••••" else value.take(3) + "••••" + value.takeLast(3)
                match.value.replace(value, short)
            }
        }
    }
    return masked
}

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val xrayVersion: String = "xray-core 26.11.9",
    val previewConfigJson: String = "",
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val isLoadingApps: Boolean = false
)

class SettingsViewModel(private val container: AppContainer) : ViewModel() {
    private val previewJson = MutableStateFlow("")
    private val installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    private val isLoadingApps = MutableStateFlow(false)

    // Only observe core metadata needed for Settings UI so 1s VPN traffic ticks never recompose MainActivity/Theme
    private val coreMetadataFlow = VpnSessionManager.state
        .map { it.xrayVersion to it.lastGeneratedConfig }
        .distinctUntilChanged()

    val logsFlow: StateFlow<List<String>> = VpnSessionManager.state
        .map { it.logs }
        .distinctUntilChanged()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = VpnSessionManager.state.value.logs
        )

    val uiState: StateFlow<SettingsUiState> = combine(
        container.settingsRepository.settingsFlow,
        coreMetadataFlow,
        previewJson,
        installedApps,
        isLoadingApps
    ) { settings, coreMeta, json, apps, loadingApps ->
        SettingsUiState(
            settings = settings,
            xrayVersion = coreMeta.first,
            previewConfigJson = maskConfigSecrets(json.ifBlank { coreMeta.second }),
            installedApps = apps,
            isLoadingApps = loadingApps
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SettingsUiState()
    )

    fun setLanguage(lang: AppLanguage) {
        viewModelScope.launch { container.settingsRepository.setAppLanguage(lang) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch { container.settingsRepository.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setDynamicColorEnabled(enabled) }
    }

    fun setMarqueeEnabled(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setMarqueeEnabled(enabled) }
    }

    fun setBypassLan(bypass: Boolean) {
        viewModelScope.launch { container.settingsRepository.setBypassLan(bypass) }
    }

    fun setRoutingPreset(preset: RoutingPreset) {
        viewModelScope.launch { container.settingsRepository.setRoutingPreset(preset) }
    }

    fun setMtu(mtu: Int) {
        viewModelScope.launch { container.settingsRepository.setMtu(mtu) }
    }

    fun setEnableIpv6(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setEnableIpv6(enabled) }
    }

    fun setVerboseLogging(enabled: Boolean) {
        viewModelScope.launch { container.settingsRepository.setVerboseLogging(enabled) }
    }

    fun setMuxSettings(enabled: Boolean, concurrency: Int, xudpConcurrency: Int) {
        viewModelScope.launch {
            container.settingsRepository.setMuxSettings(enabled, concurrency, xudpConcurrency)
        }
    }

    fun setFragmentSettings(
        enabled: Boolean,
        packets: String,
        length: String,
        interval: String
    ) {
        viewModelScope.launch {
            container.settingsRepository.setFragmentSettings(enabled, packets, length, interval)
        }
    }

    fun setAutoUpdateSettings(
        enabled: Boolean,
        onLaunch: Boolean,
        bySchedule: Boolean,
        intervalHours: Int
    ) {
        viewModelScope.launch {
            container.settingsRepository.setAutoUpdateSettings(
                enabled = enabled,
                onLaunch = onLaunch,
                bySchedule = bySchedule,
                intervalHours = intervalHours
            )
        }
    }

    fun setCustomAccentColor(argb: Long?) {
        viewModelScope.launch { container.settingsRepository.setCustomAccentColor(argb) }
    }

    fun setCustomBackgroundColor(argb: Long?) {
        viewModelScope.launch { container.settingsRepository.setCustomBackgroundColor(argb) }
    }

    fun setConnectingRotationSpeed(degPerSec: Int) {
        viewModelScope.launch { container.settingsRepository.setConnectingRotationSpeed(degPerSec) }
    }

    fun setConnectedRotationSpeed(degPerSec: Int) {
        viewModelScope.launch { container.settingsRepository.setConnectedRotationSpeed(degPerSec) }
    }

    fun setConnectButtonShape(shape: ConnectButtonShape) {
        viewModelScope.launch { container.settingsRepository.setConnectButtonShape(shape) }
    }

    fun setButtonShapeParams(params: ButtonShapeParams) {
        viewModelScope.launch { container.settingsRepository.setButtonShapeParams(params) }
    }

    fun setSplitTunnelMode(mode: SplitTunnelMode) {
        viewModelScope.launch { container.settingsRepository.setSplitTunnelMode(mode) }
    }

    fun toggleSplitPackage(pkg: String) {
        viewModelScope.launch { container.settingsRepository.toggleSplitTunnelPackage(pkg) }
    }

    fun ensureAppsLoaded() {
        if (installedApps.value.isNotEmpty() || isLoadingApps.value) return
        viewModelScope.launch {
            isLoadingApps.value = true
            installedApps.value = container.routingRepository.loadLaunchableApps()
            isLoadingApps.value = false
        }
    }

    fun clearLogs() = VpnSessionManager.clearLogs()

    fun refreshConfigPreview() {
        viewModelScope.launch {
            val json = withContext(Dispatchers.Default) {
                val settings = container.settingsRepository.getSettingsOnce()
                val profile = settings.selectedProfileId?.let { container.profileRepository.getProfileById(it) }
                    ?: container.profileRepository.getFirstProfileOrNull()
                if (profile != null) {
                    val rules = container.routingRepository.getEnabledRulesOnce()
                    XrayConfigBuilder.buildFullConfig(profile, settings, rules)
                } else {
                    "{}"
                }
            }
            previewJson.value = json
            if (json != "{}") {
                VpnSessionManager.updatePreviewConfig(json)
            }
        }
    }
}

class AppViewModelFactory(private val container: AppContainer) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return when {
            modelClass.isAssignableFrom(ConnectViewModel::class.java) -> ConnectViewModel(container) as T
            modelClass.isAssignableFrom(SettingsViewModel::class.java) -> SettingsViewModel(container) as T
            else -> throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
        }
    }
}
