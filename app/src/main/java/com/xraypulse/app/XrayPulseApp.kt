package com.xraypulse.app

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import com.xraypulse.app.data.local.AppDatabase
import com.xraypulse.app.data.local.SettingsDataStore
import com.xraypulse.app.data.repository.ProfileRepository
import com.xraypulse.app.data.repository.RoutingRepository
import com.xraypulse.app.data.local.SettingsSnapshot
import com.xraypulse.app.data.repository.SettingsRepository
import com.xraypulse.app.vpn.VpnPingClient
import com.xraypulse.app.vpn.VpnSessionManager
import com.xraypulse.app.vpn.XrayCoreBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

class AppContainer(application: Application) {
    val appContext: Context = application.applicationContext
    private val database by lazy { AppDatabase.getInstance(appContext) }
    private val settingsDataStore by lazy { SettingsDataStore(appContext) }
    val vpnPingClient by lazy { VpnPingClient(appContext) }

    val settingsRepository by lazy { SettingsRepository(settingsDataStore) }
    val profileRepository by lazy {
        ProfileRepository(
            profileDao = database.serverProfileDao(),
            subscriptionDao = database.subscriptionDao(),
            settingsDataStore = settingsDataStore,
            vpnPingClient = vpnPingClient,
            appContext = appContext
        )
    }
    val routingRepository by lazy {
        RoutingRepository(
            context = appContext,
            routingRuleDao = database.routingRuleDao()
        )
    }
}

class XrayPulseApp : Application() {
    lateinit var container: AppContainer
        private set

    val vpnCoreBridge: XrayCoreBridge by lazy { XrayCoreBridge(this) }

    override fun onCreate() {
        super.onCreate()
        installCrashCapture()
        if (isVpnProcess()) {
            VpnSessionManager.initVpnProcess(this)
        } else {
            VpnSessionManager.initMainProcess(this)
            container = AppContainer(this)
            // Keep the cross-process settings snapshot fresh for the :vpn
            // process (see SettingsSnapshot); the DataStore itself must stay
            // single-process.
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                container.settingsRepository.settingsFlow.collect {
                    SettingsSnapshot.write(this@XrayPulseApp, it)
                }
            }
        }
    }

    // Persists the stack trace of any uncaught exception so it can be inspected
    // later on the Logs screen (the app has no backend to report to).
    private fun installCrashCapture() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                File(filesDir, "last_crash.txt").writeText(
                    buildString {
                        appendLine("time: " + System.currentTimeMillis())
                        appendLine("thread: " + thread.name)
                        appendLine(Log.getStackTraceString(throwable))
                    }
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun isVpnProcess(): Boolean {
        val processName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            runCatching {
                File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n', '\r')
            }.getOrDefault("")
        }
        return processName.endsWith(":vpn")
    }
}
