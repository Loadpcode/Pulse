package com.xraypulse.app.data.xray

import com.xraypulse.app.data.local.RoutingRuleEntity
import com.xraypulse.app.data.local.ServerProfileEntity
import com.xraypulse.app.model.AppSettings
import com.xraypulse.app.model.RoutingPreset
import com.xraypulse.app.model.RuleType
import com.xraypulse.app.model.SecurityType
import com.xraypulse.app.model.TransportType
import com.xraypulse.app.model.VpnProtocol
import org.json.JSONArray
import org.json.JSONObject

object XrayConfigBuilder {

    /**
     * Marker returned when a profile cannot be launched because it uses
     * allowInsecure, which the Xray core no longer supports. Callers localize
     * it via R.string.error_insecure_tls_unsupported. The saved global
     * allowInsecureGlobal value is intentionally ignored everywhere.
     */
    const val ERROR_INSECURE_TLS = "error_insecure_tls_unsupported"

    /**
     * LAN / link-local / reserved ranges, inlined instead of the geoip:private
     * tag: the core then never needs the private list from geoip.dat (which the
     * CI pipeline no longer bundles), and the most common bypass rule works
     * without a database decode. Mirrors the v2fly "private" geoip list.
     */
    val PRIVATE_CIDRS = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8",
        "169.254.0.0/16", "172.16.0.0/12", "192.168.0.0/16", "198.18.0.0/15",
        "224.0.0.0/4", "240.0.0.0/4",
        "fc00::/7", "fe80::/10"
    )

    /**
     * True when the profile carries at least one usable certificate pin.
     * A pin replaces normal certificate validation in Xray, so a pinned
     * self-signed server (common Hysteria2 setup: insecure=1&pinSHA256=…)
     * is safe to launch even though allowInsecure is set on the profile —
     * allowInsecure itself never reaches the generated config.
     */
    fun hasValidTlsPin(profile: ServerProfileEntity): Boolean {
        return normalizeTlsPins(profile.pinSha256).isNotEmpty()
    }

    /**
     * Single launch-time validation used by every start path (app, Quick
     * Settings tile, Always-on VPN, system restart).
     */
    fun validateLaunchProfile(profile: ServerProfileEntity): String? {
        return if (profile.allowInsecure && !hasValidTlsPin(profile)) ERROR_INSECURE_TLS else null
    }

    fun buildFullConfig(
        profile: ServerProfileEntity,
        settings: AppSettings,
        customRules: List<RoutingRuleEntity>
    ): String {
        val root = JSONObject()

        root.put("log", JSONObject().apply {
            put("loglevel", if (settings.verboseLogging) "debug" else "warning")
        })

        root.put("stats", JSONObject())

        root.put("policy", JSONObject().apply {
            put("levels", JSONObject().apply {
                put("0", JSONObject().apply {
                    put("statsUserUplink", true)
                    put("statsUserDownlink", true)
                })
            })
            put("system", JSONObject().apply {
                put("statsOutboundUplink", true)
                put("statsOutboundDownlink", true)
            })
        })

        root.put("dns", JSONObject().apply {
            put("queryStrategy", if (settings.enableIpv6) "UseIP" else "UseIPv4")
            put("servers", JSONArray().apply {
                put(settings.primaryDns.ifBlank { "1.1.1.1" })
                put(settings.secondaryDns.ifBlank { "8.8.8.8" })
            })
        })

        root.put("inbounds", JSONArray().apply {
            put(JSONObject().apply {
                put("tag", "socks")
                put("port", settings.socksPort)
                put("listen", "127.0.0.1")
                put("protocol", "socks")
                put("settings", JSONObject().apply {
                    put("auth", "noauth")
                    put("udp", true)
                    put("userLevel", 8)
                })
                put("sniffing", JSONObject().apply {
                    put("enabled", true)
                    put("destOverride", JSONArray(listOf("http", "tls", "quic")))
                    put("routeOnly", false)
                })
            })
            put(JSONObject().apply {
                put("tag", "http")
                put("port", settings.httpPort)
                put("listen", "127.0.0.1")
                put("protocol", "http")
                put("settings", JSONObject().apply {
                    put("userLevel", 8)
                })
                put("sniffing", JSONObject().apply {
                    put("enabled", true)
                    put("destOverride", JSONArray(listOf("http", "tls", "quic")))
                    put("routeOnly", false)
                })
            })
        })

        root.put("outbounds", JSONArray().apply {
            put(buildProxyOutbound(profile, settings))
            put(JSONObject().apply {
                put("tag", "direct")
                put("protocol", "freedom")
            })
            if (settings.enableFragment) {
                put(buildFragmentOutbound(settings))
            }
            put(JSONObject().apply {
                put("tag", "block")
                put("protocol", "blackhole")
            })
        })

        root.put("routing", buildRouting(settings.routingPreset, customRules, settings.bypassLan))

        return root.toString(2)
    }

    fun buildLatencyTestConfig(
        profile: ServerProfileEntity,
        settings: AppSettings
    ): String {
        val root = JSONObject()
        root.put("log", JSONObject().apply { put("loglevel", "none") })
        root.put("outbounds", JSONArray().apply {
            put(buildProxyOutbound(profile, settings))
            if (settings.enableFragment) {
                put(buildFragmentOutbound(settings))
            }
        })
        return root.toString()
    }

    private fun buildFragmentOutbound(settings: AppSettings): JSONObject {
        return JSONObject().apply {
            put("tag", "fragment")
            put("protocol", "freedom")
            put("settings", JSONObject().apply {
                put("fragment", JSONObject().apply {
                    put("packets", settings.fragmentPackets.ifBlank { "tlshello" })
                    put("length", settings.fragmentLength.ifBlank { "10-20" })
                    put("interval", settings.fragmentInterval.ifBlank { "10-20" })
                })
            })
        }
    }

    /**
     * Xray-core expects TLS pins as SHA-256 hex fingerprints
     * ("pinnedPeerCertSha256", comma-separated, case-insensitive; the check
     * overrides normal certificate validation, so a pinned profile connects
     * without allowInsecure). Share links usually carry the pin as base64 of
     * the digest instead: convert that to hex. Values that are neither valid
     * hex nor a 32-byte base64 digest are dropped.
     */
    private fun normalizeTlsPins(raw: String): String {
        return raw.split(",")
            .mapNotNull { part ->
                val value = part.trim()
                if (value.isEmpty()) return@mapNotNull null
                // OpenSSL / Hysteria share the colon-separated hex format; Xray
                // also strips ":" before decoding (transport_security.go).
                val compact = value.replace(":", "")
                if (compact.length == 64 && compact.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
                    return@mapNotNull compact.lowercase()
                }
                val decoded = runCatching {
                    android.util.Base64.decode(
                        compact.replace('-', '+').replace('_', '/'),
                        android.util.Base64.DEFAULT
                    )
                }.getOrNull()
                if (decoded != null && decoded.size == 32) {
                    decoded.joinToString("") { "%02x".format(it) }
                } else {
                    null
                }
            }
            .joinToString(",")
    }

    private fun buildProxyOutbound(
        profile: ServerProfileEntity,
        settings: AppSettings
    ): JSONObject {
        val outbound = JSONObject()
        outbound.put("tag", "proxy")

        when (profile.protocol) {
            VpnProtocol.VLESS -> {
                outbound.put("protocol", "vless")
                // Flat settings format: the nested "vnext"/"users" form was
                // removed from Xray-core main; v26.11.9 accepts both.
                outbound.put("settings", JSONObject().apply {
                    put("address", profile.address)
                    put("port", profile.port)
                    put("id", profile.credential)
                    put("encryption", profile.encryption.ifBlank { "none" })
                    if (profile.flow.isNotBlank()) {
                        put("flow", profile.flow)
                    }
                    put("level", 8)
                })
                outbound.put("streamSettings", buildStandardStreamSettings(profile, settings))
            }

            VpnProtocol.VMESS -> {
                outbound.put("protocol", "vmess")
                // Flat settings format (alterId was removed from the core).
                outbound.put("settings", JSONObject().apply {
                    put("address", profile.address)
                    put("port", profile.port)
                    put("id", profile.credential)
                    put("security", profile.cipher.ifBlank { "auto" })
                    put("level", 8)
                })
                outbound.put("streamSettings", buildStandardStreamSettings(profile, settings))
            }

            VpnProtocol.TROJAN -> {
                outbound.put("protocol", "trojan")
                // Flat settings format: the nested "servers" form was removed
                // from Xray-core main; v26.11.9 accepts both.
                outbound.put("settings", JSONObject().apply {
                    put("address", profile.address)
                    put("port", profile.port)
                    put("password", profile.credential)
                    put("level", 8)
                })
                outbound.put("streamSettings", buildStandardStreamSettings(profile, settings))
            }

            VpnProtocol.HYSTERIA2 -> {
                outbound.put("protocol", "hysteria")
                outbound.put("settings", JSONObject().apply {
                    put("version", 2)
                    put("address", profile.address)
                    put("port", profile.port)
                })
                outbound.put("streamSettings", buildHysteria2StreamSettings(profile, settings))
            }
        }

        val skipMux = profile.protocol == VpnProtocol.HYSTERIA2 ||
            profile.flow.contains("vision", ignoreCase = true)
        if (settings.enableMux && !skipMux) {
            outbound.put("mux", JSONObject().apply {
                put("enabled", true)
                put("concurrency", settings.muxConcurrency.coerceIn(1, 128))
                if (settings.muxXudpConcurrency > 0) {
                    put("xudpConcurrency", settings.muxXudpConcurrency.coerceIn(1, 128))
                }
            })
        }

        return outbound
    }

    private fun buildStandardStreamSettings(
        profile: ServerProfileEntity,
        settings: AppSettings
    ): JSONObject {
        val stream = JSONObject()
        stream.put("network", profile.transport.value)
        stream.put("security", profile.security.value)
        if (settings.enableFragment && profile.transport != TransportType.QUIC) {
            stream.put("sockopt", JSONObject().apply {
                put("dialerProxy", "fragment")
            })
        }

        val effectiveSni = profile.sni.ifBlank {
            profile.hostHeader.ifBlank { profile.address }
        }

        when (profile.security) {
            SecurityType.TLS -> {
                stream.put("tlsSettings", JSONObject().apply {
                    put("serverName", effectiveSni)
                    if (profile.fingerprint.isNotBlank()) {
                        put("fingerprint", profile.fingerprint)
                    }
                    if (profile.alpn.isNotBlank()) {
                        put("alpn", JSONArray(profile.alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }))
                    }
                    val tlsPin = normalizeTlsPins(profile.pinSha256)
                    if (tlsPin.isNotEmpty()) {
                        put("pinnedPeerCertSha256", tlsPin)
                    }
                })
            }

            SecurityType.REALITY -> {
                stream.put("realitySettings", JSONObject().apply {
                    put("serverName", effectiveSni)
                    put("fingerprint", profile.fingerprint.ifBlank { "chrome" })
                    put("publicKey", profile.publicKey)
                    put("shortId", profile.shortId)
                    if (profile.spiderX.isNotBlank()) {
                        put("spiderX", profile.spiderX)
                    }
                })
            }

            SecurityType.NONE -> Unit
        }

        when (profile.transport) {
            TransportType.TCP -> {
                if (profile.headerType.equals("http", ignoreCase = true)) {
                    stream.put("tcpSettings", JSONObject().apply {
                        put("header", JSONObject().apply {
                            put("type", "http")
                            if (profile.hostHeader.isNotBlank() || profile.path.isNotBlank()) {
                                put("request", JSONObject().apply {
                                    put("path", JSONArray(listOf(profile.path.ifBlank { "/" })))
                                    if (profile.hostHeader.isNotBlank()) {
                                        put("headers", JSONObject().apply {
                                            put("Host", JSONArray(listOf(profile.hostHeader)))
                                        })
                                    }
                                })
                            }
                        })
                    })
                }
            }

            TransportType.WS -> {
                stream.put("wsSettings", JSONObject().apply {
                    put("path", profile.path.ifBlank { "/" })
                    if (profile.hostHeader.isNotBlank()) {
                        put("headers", JSONObject().apply {
                            put("Host", profile.hostHeader)
                        })
                    }
                })
            }

            TransportType.GRPC -> {
                stream.put("grpcSettings", JSONObject().apply {
                    put("serviceName", profile.serviceName.ifBlank { profile.path })
                    put("multiMode", profile.grpcMode.equals("multi", ignoreCase = true))
                })
            }

            TransportType.HTTPUPGRADE -> {
                stream.put("httpupgradeSettings", JSONObject().apply {
                    put("path", profile.path.ifBlank { "/" })
                    if (profile.hostHeader.isNotBlank()) {
                        put("host", profile.hostHeader)
                    }
                })
            }

            TransportType.XHTTP -> {
                stream.put("xhttpSettings", JSONObject().apply {
                    put("path", profile.path.ifBlank { "/" })
                    if (profile.hostHeader.isNotBlank()) {
                        put("host", profile.hostHeader)
                    }
                    put("mode", profile.xhttpMode.ifBlank { "auto" })
                    val extraJson = profile.xhttpExtra.trim()
                    if (extraJson.isNotEmpty()) {
                        runCatching { JSONObject(extraJson) }.getOrNull()?.let { put("extra", it) }
                    }
                })
            }

            TransportType.KCP -> {
                stream.put("kcpSettings", JSONObject().apply {
                    put("mtu", 1350)
                    put("tti", 50)
                    put("uplinkCapacity", 12)
                    put("downlinkCapacity", 100)
                    put("congestion", false)
                    put("readBufferSize", 1)
                    put("writeBufferSize", 1)
                    put("header", JSONObject().apply {
                        put("type", profile.headerType.ifBlank { "none" })
                    })
                })
            }

            // TransportType.H2 / QUIC: transports removed from the Xray core, they are
            // rejected at import time and never reach the config builder for new profiles.
            else -> Unit
        }

        return stream
    }

    private fun buildHysteria2StreamSettings(
        profile: ServerProfileEntity,
        settings: AppSettings
    ): JSONObject {
        val stream = JSONObject()
        stream.put("network", "hysteria")
        stream.put("security", "tls")

        // v26.11.9 HysteriaConfig only understands version/auth/(udpIdleTimeout/masquerade):
        // "up"/"down"/"udphop" inside hysteriaSettings are silently ignored.
        stream.put("hysteriaSettings", JSONObject().apply {
            put("version", 2)
            put("auth", profile.credential)
        })

        val effectiveSni = profile.sni.ifBlank { profile.address }
        stream.put("tlsSettings", JSONObject().apply {
            put("serverName", effectiveSni)
            val alpnList = if (profile.alpn.isNotBlank()) {
                profile.alpn.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            } else {
                listOf("h3")
            }
            put("alpn", JSONArray(alpnList))
            val hysteria2Pin = normalizeTlsPins(profile.pinSha256)
            if (hysteria2Pin.isNotEmpty()) {
                put("pinnedPeerCertSha256", hysteria2Pin)
            }
        })

        // Per the v26.11.9 schema (infra/conf/transport_finalmask.go):
        // - QUIC speeds -> finalmask.quicParams with brutal congestion (brutalUp/brutalDown)
        // - port hopping -> finalmask.udp mask of type "udphop" with remotePorts
        val quicParams = JSONObject().apply {
            if (profile.upMbps > 0 || profile.downMbps > 0) {
                put("congestion", "brutal")
            }
            if (profile.upMbps > 0) put("brutalUp", "${profile.upMbps} mbps")
            if (profile.downMbps > 0) put("brutalDown", "${profile.downMbps} mbps")
        }
        val udpMasks = JSONArray()
        if (profile.obfsType.equals("salamander", ignoreCase = true) && profile.obfsPassword.isNotBlank()) {
            udpMasks.put(JSONObject().apply {
                put("type", "salamander")
                put("settings", JSONObject().apply {
                    put("password", profile.obfsPassword)
                })
            })
        }
        if (profile.portHopping.isNotBlank()) {
            udpMasks.put(JSONObject().apply {
                put("type", "udphop")
                put("settings", JSONObject().apply {
                    put("mode", "intervalremote")
                    put("interval", 30)
                    put("remotePorts", profile.portHopping)
                })
            })
        }
        if (udpMasks.length() > 0 || quicParams.length() > 0) {
            stream.put("finalmask", JSONObject().apply {
                if (udpMasks.length() > 0) put("udp", udpMasks)
                if (quicParams.length() > 0) put("quicParams", quicParams)
            })
        }

        return stream
    }

    private fun buildRouting(
        preset: RoutingPreset,
        customRules: List<RoutingRuleEntity>,
        bypassLan: Boolean = true
    ): JSONObject {
        val rules = JSONArray()
        var hasIpRule = false

        // App-internal traffic must always follow the proxy: the local HTTP
        // inbound is used for subscription sync, and a direct rule that matches
        // the subscription host (e.g. geosite:ru) must not send it around the
        // tunnel. This rule is intentionally first.
        rules.put(JSONObject().apply {
            put("type", "field")
            put("inboundTag", JSONArray(listOf("http")))
            put("outboundTag", "proxy")
        })

        // Always apply enabled user custom rules first (highest priority)
        val activeRules = customRules.filter { it.enabled && it.pattern.isNotBlank() }
        for (rule in activeRules) {
            rules.put(JSONObject().apply {
                put("type", "field")
                when (rule.type) {
                    RuleType.DOMAIN -> put("domain", JSONArray(listOf(rule.pattern.trim())))
                    RuleType.IP_CIDR -> {
                        put("ip", JSONArray(listOf(rule.pattern.trim())))
                        hasIpRule = true
                    }
                }
                put("outboundTag", rule.action.outboundTag)
            })
        }

        if (bypassLan) {
            hasIpRule = true
            rules.put(JSONObject().apply {
                put("type", "field")
                put("ip", JSONArray(PRIVATE_CIDRS))
                put("outboundTag", "direct")
            })
        }

        when (preset) {
            RoutingPreset.GLOBAL, RoutingPreset.BYPASS_LAN, RoutingPreset.CUSTOM -> Unit
            RoutingPreset.BYPASS_RU -> {
                hasIpRule = true
                rules.put(JSONObject().apply {
                    put("type", "field")
                    put("ip", JSONArray(listOf("geoip:ru")))
                    put("outboundTag", "direct")
                })
                rules.put(JSONObject().apply {
                    put("type", "field")
                    put("domain", JSONArray(listOf("geosite:category-ru", "regexp:.*\\.ru$")))
                    put("outboundTag", "direct")
                })
            }
        }

        return JSONObject().apply {
            // IPIfNonMatch makes the core resolve every domain that no rule
            // matched, which delays the first connection. When nothing can
            // match by IP there is nothing to resolve: AsIs answers from the
            // domain rules alone.
            put("domainStrategy", if (hasIpRule) "IPIfNonMatch" else "AsIs")
            put("rules", rules)
        }
    }
}
