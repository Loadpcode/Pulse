package com.xraypulse.app.vpn

import com.xraypulse.app.data.local.ServerProfileDao
import com.xraypulse.app.data.local.ServerProfileEntity
import com.xraypulse.app.model.AppSettings

/**
 * Result of resolving which profile a VPN launch should use.
 */
sealed interface LaunchProfileResolution {
    data class Found(val profile: ServerProfileEntity) : LaunchProfileResolution

    /** The database has no profiles at all. */
    data object NoProfiles : LaunchProfileResolution

    /** Profiles exist, but none of the explicit targets (requested, last connected, selected) resolved. */
    data object NoAutoTarget : LaunchProfileResolution
}

object LaunchProfileResolver {

    /**
     * Always-on VPN and system restarts start the service without extras.
     * They must never connect to an arbitrary "first" server: only explicit
     * targets are allowed, otherwise the device silently tunnels through a
     * server the user never picked.
     */
    suspend fun resolve(
        dao: ServerProfileDao,
        requestedProfileId: Long,
        settings: AppSettings
    ): LaunchProfileResolution {
        val explicit = (if (requestedProfileId > 0L) dao.getById(requestedProfileId) else null)
            ?: settings.lastConnectedProfileId?.let { dao.getById(it) }
            ?: settings.selectedProfileId?.let { dao.getById(it) }
        if (explicit != null) return LaunchProfileResolution.Found(explicit)
        return if (dao.getAllOnce().isEmpty()) {
            LaunchProfileResolution.NoProfiles
        } else {
            LaunchProfileResolution.NoAutoTarget
        }
    }
}
