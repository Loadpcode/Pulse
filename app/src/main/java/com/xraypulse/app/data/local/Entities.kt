package com.xraypulse.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.xraypulse.app.model.RuleAction
import com.xraypulse.app.model.RuleType
import com.xraypulse.app.model.SecurityType
import com.xraypulse.app.model.TransportType
import com.xraypulse.app.model.VpnProtocol

@Entity(tableName = "server_profiles")
data class ServerProfileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val protocol: VpnProtocol,
    val address: String,
    val port: Int,
    // Credentials (UUID for VLESS/VMess, password/auth for Trojan/Hysteria2)
    val credential: String,
    val flow: String = "",
    val encryption: String = "none",
    val alterId: Int = 0,
    val cipher: String = "auto",
    // Transport
    val transport: TransportType = TransportType.TCP,
    val hostHeader: String = "",
    val path: String = "",
    val serviceName: String = "",
    val grpcMode: String = "gun",
    val xhttpMode: String = "auto",
    val xhttpExtra: String = "",
    val headerType: String = "none",
    // Security
    val security: SecurityType = SecurityType.TLS,
    val sni: String = "",
    val fingerprint: String = "chrome",
    val alpn: String = "",
    val publicKey: String = "",
    val shortId: String = "",
    val spiderX: String = "",
    val allowInsecure: Boolean = false,
    // Optional TLS certificate pin (see Xray tlsSettings.pinnedPeerCertSha256)
    val pinSha256: String = "",
    // Hysteria2 specific
    val upMbps: Int = 0,
    val downMbps: Int = 0,
    val obfsType: String = "",
    val obfsPassword: String = "",
    val portHopping: String = "",
    // Metadata
    val subscriptionId: Long? = null,
    val sortOrder: Int = 0,
    val latencyMs: Long? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "subscriptions")
data class SubscriptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val url: String,
    val lastUpdatedAt: Long = System.currentTimeMillis(),
    val uploadBytes: Long = 0L,
    val downloadBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val expireTimestampSec: Long = 0L,
    // Conditional-request validators and the digest of the last successful
    // body: an unchanged subscription answers 304 / matches the hash and the
    // whole parse + upsert pipeline is skipped.
    val etag: String = "",
    val lastModified: String = "",
    val bodySha256: String = "",
    // Порядок карточки в главном списке; новые подписки падают в конец.
    val sortOrder: Int = 0
)

@Entity(tableName = "routing_rules")
data class RoutingRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: RuleType,
    val pattern: String,
    val action: RuleAction,
    val enabled: Boolean = true,
    val note: String = ""
)
