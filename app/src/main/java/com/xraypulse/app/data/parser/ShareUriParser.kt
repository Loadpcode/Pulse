package com.xraypulse.app.data.parser

import android.util.Base64
import com.xraypulse.app.data.local.ServerProfileEntity
import com.xraypulse.app.model.SecurityType
import com.xraypulse.app.model.TransportType
import com.xraypulse.app.model.VpnProtocol
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

object ShareUriParser {

    private val embeddedProxyUriRegex =
        Regex("""(?i)(?:vless|vmess|trojan|hysteria2|hy2)://[^\s<>"]+""")

    fun parseBulk(rawInput: String, subscriptionId: Long? = null): List<ServerProfileEntity> {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return emptyList()

        val lines = if (containsSupportedScheme(trimmed)) {
            trimmed.lines()
        } else {
            // Try decoding Base64 subscription payload
            decodeBase64Safe(trimmed)?.lines() ?: trimmed.lines()
        }

        return lines.flatMap { line ->
            val candidate = line.trim()
            if (candidate.isBlank()) {
                emptyList()
            } else {
                val direct = parseSingle(candidate, subscriptionId)
                if (direct != null) {
                    listOf(direct)
                } else if (containsSupportedScheme(candidate)) {
                    embeddedProxyUriRegex.findAll(candidate).mapNotNull { match ->
                        val cleaned = cleanExtractedUri(match.value)
                        parseSingle(cleaned, subscriptionId)
                            ?: parseSingle(match.value, subscriptionId)
                    }.toList()
                } else {
                    emptyList()
                }
            }
        }
    }

    private fun cleanExtractedUri(raw: String): String {
        var s = raw.trimEnd(',', ';', '.', '>', '"', '\'')
        while (s.endsWith(')') && s.count { it == '(' } < s.count { it == ')' }) {
            s = s.dropLast(1)
        }
        while (s.endsWith(']') && s.count { it == '[' } < s.count { it == ']' }) {
            s = s.dropLast(1)
        }
        return s.trimEnd(',', ';', '.', '>', '"', '\'')
    }

    fun parseSingle(uriString: String, subscriptionId: Long? = null): ServerProfileEntity? {
        val raw = uriString.trim()
        return runCatching {
            when {
                raw.startsWith("vless://", ignoreCase = true) -> parseVless(raw, subscriptionId)
                raw.startsWith("vmess://", ignoreCase = true) -> parseVmess(raw, subscriptionId)
                raw.startsWith("trojan://", ignoreCase = true) -> parseTrojan(raw, subscriptionId)
                raw.startsWith("hysteria2://", ignoreCase = true) ||
                    raw.startsWith("hy2://", ignoreCase = true) -> parseHysteria2(raw, subscriptionId)
                else -> null
            }
        }.getOrNull()
    }

    fun toShareUri(profile: ServerProfileEntity): String {
        return when (profile.protocol) {
            VpnProtocol.VLESS -> buildVlessUri(profile)
            VpnProtocol.VMESS -> buildVmessUri(profile)
            VpnProtocol.TROJAN -> buildTrojanUri(profile)
            VpnProtocol.HYSTERIA2 -> buildHysteria2Uri(profile)
        }
    }

    private fun containsSupportedScheme(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("vless://") ||
            lower.contains("vmess://") ||
            lower.contains("trojan://") ||
            lower.contains("hysteria2://") ||
            lower.contains("hy2://")
    }

    private fun parseVless(raw: String, subscriptionId: Long?): ServerProfileEntity? {
        val (uriPart, frag) = splitFragment(raw)
        val uri = URI(uriPart.replace(" ", "%20"))
        val host = uriHost(uri) ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val uuid = percentDecode(uri.rawUserInfo) ?: return null
        val query = parseQueryParams(uri.rawQuery)
        val name = decodeFragmentName(frag) ?: "$host:$port"

        val transport = mapTransport(query["type"])
        // QUIC and H2 transports were removed from the Xray core: reject such profiles
        // with a visible warning instead of producing a config that cannot connect.
        if (transport == TransportType.QUIC || transport == TransportType.H2) {
            com.xraypulse.app.vpn.VpnSessionManager.appendLog(
                "Warning: server uses transport removed from Xray (skipped)"
            )
            return null
        }
        val rawMode = query["mode"].orEmpty()
        // A VLESS link without a security parameter is plain: treating a
        // missing value as TLS produced a config that cannot connect.
        val security = mapSecurity(query["security"] ?: "none")
        val allowInsecure = query["allowInsecure"] == "1" || query["allowInsecure"].equals("true", true)

        return ServerProfileEntity(
            name = name,
            protocol = VpnProtocol.VLESS,
            address = host,
            port = port,
            credential = uuid,
            flow = query["flow"].orEmpty(),
            encryption = query["encryption"]?.ifBlank { "none" } ?: "none",
            transport = transport,
            hostHeader = query["host"].orEmpty(),
            path = query["path"].orEmpty(),
            serviceName = query["serviceName"].orEmpty(),
            grpcMode = if (transport == TransportType.XHTTP) "gun" else rawMode.ifBlank { "gun" },
            xhttpMode = if (transport == TransportType.XHTTP) rawMode else "",
            xhttpExtra = if (transport == TransportType.XHTTP) query["extra"].orEmpty() else "",
            headerType = query["headerType"]?.ifBlank { "none" } ?: "none",
            security = security,
            sni = query["sni"].orEmpty(),
            fingerprint = query["fp"]?.ifBlank { "chrome" } ?: "chrome",
            alpn = query["alpn"].orEmpty(),
            publicKey = query["pbk"].orEmpty(),
            shortId = query["sid"].orEmpty(),
            spiderX = query["spx"].orEmpty(),
            allowInsecure = allowInsecure,
            pinSha256 = query["pinSHA256"] ?: query["pin"] ?: "",
            subscriptionId = subscriptionId
        )
    }

    private fun parseVmess(raw: String, subscriptionId: Long?): ServerProfileEntity? {
        val encoded = raw.substringAfter("://").trim()
        val jsonText = decodeBase64Safe(encoded) ?: return null
        val json = JSONObject(jsonText)

        val host = json.optString("add").takeIf { it.isNotBlank() }?.trim('[', ']')?.takeIf { it.isNotBlank() } ?: return null
        val port = json.optString("port").toIntOrNull() ?: json.optInt("port", 443)
        val uuid = json.optString("id").takeIf { it.isNotBlank() } ?: return null
        val name = json.optString("ps").takeIf { it.isNotBlank() } ?: "$host:$port"

        val net = json.optString("net", "tcp")
        val tlsRaw = json.optString("tls", "")
        val security = when {
            tlsRaw.equals("reality", true) -> SecurityType.REALITY
            tlsRaw.equals("tls", true) -> SecurityType.TLS
            else -> SecurityType.NONE
        }

        val transport = mapTransport(net)
        // QUIC and H2 transports were removed from the Xray core: reject such profiles
        // with a visible warning instead of producing a config that cannot connect.
        if (transport == TransportType.QUIC || transport == TransportType.H2) {
            com.xraypulse.app.vpn.VpnSessionManager.appendLog(
                "Warning: server uses transport removed from Xray (skipped)"
            )
            return null
        }
        val rawPath = json.optString("path")
        val serviceName = if (transport == TransportType.GRPC) rawPath else ""

        return ServerProfileEntity(
            name = name,
            protocol = VpnProtocol.VMESS,
            address = host,
            port = port,
            credential = uuid,
            alterId = json.optString("aid").toIntOrNull() ?: json.optInt("aid", 0),
            cipher = json.optString("scy", "auto").ifBlank { "auto" },
            transport = transport,
            hostHeader = json.optString("host"),
            path = if (transport == TransportType.GRPC) "" else rawPath,
            serviceName = serviceName,
            headerType = json.optString("type", "none").ifBlank { "none" },
            security = security,
            sni = json.optString("sni").ifBlank { json.optString("host") },
            fingerprint = json.optString("fp", "chrome").ifBlank { "chrome" },
            alpn = json.optString("alpn"),
            allowInsecure = json.optBoolean("allowInsecure", false) ||
                json.optInt("allowInsecure", 0) == 1,
            pinSha256 = json.optString("pinSHA256").ifBlank { json.optString("pin") },
            subscriptionId = subscriptionId
        )
    }

    private fun parseTrojan(raw: String, subscriptionId: Long?): ServerProfileEntity? {
        val (uriPart, frag) = splitFragment(raw)
        val uri = URI(uriPart.replace(" ", "%20"))
        val host = uriHost(uri) ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val password = percentDecode(uri.rawUserInfo) ?: return null
        val query = parseQueryParams(uri.rawQuery)
        val name = decodeFragmentName(frag) ?: "$host:$port"

        val transport = mapTransport(query["type"])
        // QUIC and H2 transports were removed from the Xray core: reject such profiles
        // with a visible warning instead of producing a config that cannot connect.
        if (transport == TransportType.QUIC || transport == TransportType.H2) {
            com.xraypulse.app.vpn.VpnSessionManager.appendLog(
                "Warning: server uses transport removed from Xray (skipped)"
            )
            return null
        }
        val rawMode = query["mode"].orEmpty()
        val security = mapSecurity(query["security"] ?: "tls")
        val allowInsecure = query["allowInsecure"] == "1" || query["allowInsecure"].equals("true", true)

        return ServerProfileEntity(
            name = name,
            protocol = VpnProtocol.TROJAN,
            address = host,
            port = port,
            credential = password,
            transport = transport,
            hostHeader = query["host"].orEmpty(),
            path = query["path"].orEmpty(),
            serviceName = query["serviceName"].orEmpty(),
            grpcMode = if (transport == TransportType.XHTTP) "gun" else rawMode.ifBlank { "gun" },
            xhttpMode = if (transport == TransportType.XHTTP) rawMode else "",
            xhttpExtra = if (transport == TransportType.XHTTP) query["extra"].orEmpty() else "",
            headerType = query["headerType"]?.ifBlank { "none" } ?: "none",
            security = security,
            sni = query["sni"]?.ifBlank { host } ?: host,
            fingerprint = query["fp"]?.ifBlank { "chrome" } ?: "chrome",
            alpn = query["alpn"].orEmpty(),
            publicKey = query["pbk"].orEmpty(),
            shortId = query["sid"].orEmpty(),
            spiderX = query["spx"].orEmpty(),
            allowInsecure = allowInsecure,
            pinSha256 = query["pinSHA256"] ?: query["pin"] ?: "",
            subscriptionId = subscriptionId
        )
    }

    private fun parseHysteria2(raw: String, subscriptionId: Long?): ServerProfileEntity? {
        val normalized = if (raw.startsWith("hy2://", true)) {
            "hysteria2://" + raw.substring(6)
        } else raw
        val (uriPart, frag) = splitFragment(normalized)

        // Диапазон портов (host:443,5000-6000) невалиден для java.net.URI:
        // такие ссылки раньше молча пропускались. Разбираем authority
        // вручную, основным считаем первый порт, диапазон сохраняем в
        // portHopping.
        var portRange = ""
        val parseableUriPart = Regex("^hysteria2://(?:([^@/?#]*)@)?([^:/?#]+):([^/?#]+)(.*)$", RegexOption.DOT_MATCHES_ALL)
            .find(uriPart)
            ?.let { m ->
                val userInfo = m.groupValues[1]
                val host = m.groupValues[2]
                val portPart = m.groupValues[3]
                val rest = m.groupValues[4]
                if (portPart.contains(',') || portPart.contains('-')) {
                    portRange = portPart
                    val firstPort = portPart.substringBefore(',').substringBefore('-')
                        .filter { it.isDigit() }
                    "hysteria2://" +
                        (if (userInfo.isNotEmpty()) "$userInfo@" else "") +
                        host + ":" + firstPort + rest
                } else {
                    uriPart
                }
            } ?: uriPart

        val uri = URI(parseableUriPart.replace(" ", "%20"))
        val host = uriHost(uri) ?: return null
        val port = if (uri.port > 0) uri.port else 443
        val auth = percentDecode(uri.rawUserInfo) ?: return null
        val query = parseQueryParams(uri.rawQuery)
        val name = decodeFragmentName(frag) ?: "$host:$port"

        val insecure = query["insecure"] == "1" ||
            query["insecure"].equals("true", true) ||
            query["allowInsecure"] == "1"

        return ServerProfileEntity(
            name = name,
            protocol = VpnProtocol.HYSTERIA2,
            address = host,
            port = port,
            credential = auth,
            transport = TransportType.QUIC,
            security = SecurityType.TLS,
            sni = query["sni"]?.ifBlank { host } ?: host,
            alpn = query["alpn"]?.ifBlank { "h3" } ?: "h3",
            allowInsecure = insecure,
            pinSha256 = query["pinSHA256"] ?: query["pin"] ?: "",
            // 0 means "not set": the config builder then omits up/down entirely
            // and the server's own defaults apply.
            upMbps = query["upmbps"]?.toIntOrNull() ?: 0,
            downMbps = query["downmbps"]?.toIntOrNull() ?: 0,
            obfsType = query["obfs"].orEmpty(),
            obfsPassword = query["obfs-password"].orEmpty(),
            portHopping = query["mport"]?.takeIf { it.isNotBlank() } ?: portRange,
            subscriptionId = subscriptionId
        )
    }

    private fun buildVlessUri(p: ServerProfileEntity): String {
        val params = buildMap {
            put("type", p.transport.value)
            put("security", p.security.value)
            if (p.encryption.isNotBlank()) put("encryption", p.encryption)
            if (p.flow.isNotBlank()) put("flow", p.flow)
            if (p.sni.isNotBlank()) put("sni", p.sni)
            if (p.fingerprint.isNotBlank()) put("fp", p.fingerprint)
            if (p.alpn.isNotBlank()) put("alpn", p.alpn)
            if (p.hostHeader.isNotBlank()) put("host", p.hostHeader)
            if (p.path.isNotBlank()) put("path", p.path)
            if (p.serviceName.isNotBlank()) put("serviceName", p.serviceName)
            if (p.headerType.isNotBlank() && !p.headerType.equals("none", true)) {
                put("headerType", p.headerType)
            }
            if (p.transport == TransportType.XHTTP) {
                if (p.xhttpMode.isNotBlank()) put("mode", p.xhttpMode)
                if (p.xhttpExtra.isNotBlank()) put("extra", p.xhttpExtra)
            } else if (p.transport == TransportType.GRPC &&
                p.grpcMode.isNotBlank() && !p.grpcMode.equals("gun", true)
            ) {
                put("mode", p.grpcMode)
            }
            if (p.publicKey.isNotBlank()) put("pbk", p.publicKey)
            if (p.shortId.isNotBlank()) put("sid", p.shortId)
            if (p.spiderX.isNotBlank()) put("spx", p.spiderX)
            if (p.allowInsecure) put("allowInsecure", "1")
            if (p.pinSha256.isNotBlank()) put("pinSHA256", p.pinSha256)
        }
        return "vless://${urlEncode(p.credential)}@${formatHost(p.address)}:${p.port}?${encodeQuery(params)}#${urlEncode(p.name)}"
    }

    private fun buildVmessUri(p: ServerProfileEntity): String {
        val obj = JSONObject().apply {
            put("v", "2")
            put("ps", p.name)
            put("add", p.address)
            put("port", p.port.toString())
            put("id", p.credential)
            put("aid", p.alterId.toString())
            put("scy", p.cipher)
            put("net", p.transport.value)
            put("type", p.headerType)
            put("host", p.hostHeader)
            put("path", if (p.transport == TransportType.GRPC) p.serviceName else p.path)
            put("tls", if (p.security == SecurityType.NONE) "" else p.security.value)
            put("sni", p.sni)
            put("alpn", p.alpn)
            put("fp", p.fingerprint)
            if (p.pinSha256.isNotBlank()) put("pinSHA256", p.pinSha256)
        }
        val b64 = Base64.encodeToString(obj.toString().toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        return "vmess://$b64"
    }

    private fun buildTrojanUri(p: ServerProfileEntity): String {
        val params = buildMap {
            put("type", p.transport.value)
            put("security", p.security.value)
            if (p.sni.isNotBlank()) put("sni", p.sni)
            if (p.fingerprint.isNotBlank()) put("fp", p.fingerprint)
            if (p.alpn.isNotBlank()) put("alpn", p.alpn)
            if (p.hostHeader.isNotBlank()) put("host", p.hostHeader)
            if (p.path.isNotBlank()) put("path", p.path)
            if (p.serviceName.isNotBlank()) put("serviceName", p.serviceName)
            if (p.headerType.isNotBlank() && !p.headerType.equals("none", true)) {
                put("headerType", p.headerType)
            }
            if (p.transport == TransportType.GRPC &&
                p.grpcMode.isNotBlank() && !p.grpcMode.equals("gun", true)
            ) {
                put("mode", p.grpcMode)
            }
            if (p.transport == TransportType.XHTTP) {
                // Без mode/extra ссылка Trojan+XHTTP при повторном импорте
                // теряет настройки транспорта.
                if (p.xhttpMode.isNotBlank() && !p.xhttpMode.equals("auto", true)) {
                    put("mode", p.xhttpMode)
                }
                if (p.xhttpExtra.isNotBlank()) put("extra", p.xhttpExtra)
            }
            if (p.publicKey.isNotBlank()) put("pbk", p.publicKey)
            if (p.shortId.isNotBlank()) put("sid", p.shortId)
            if (p.spiderX.isNotBlank()) put("spx", p.spiderX)
            if (p.allowInsecure) put("allowInsecure", "1")
            if (p.pinSha256.isNotBlank()) put("pinSHA256", p.pinSha256)
        }
        return "trojan://${urlEncode(p.credential)}@${formatHost(p.address)}:${p.port}?${encodeQuery(params)}#${urlEncode(p.name)}"
    }

    private fun buildHysteria2Uri(p: ServerProfileEntity): String {
        val params = buildMap {
            if (p.sni.isNotBlank()) put("sni", p.sni)
            if (p.allowInsecure) put("insecure", "1")
            if (p.pinSha256.isNotBlank()) put("pinSHA256", p.pinSha256)
            if (p.obfsType.isNotBlank()) put("obfs", p.obfsType)
            if (p.obfsPassword.isNotBlank()) put("obfs-password", p.obfsPassword)
            if (p.portHopping.isNotBlank()) put("mport", p.portHopping)
            if (p.upMbps > 0) put("upmbps", p.upMbps.toString())
            if (p.downMbps > 0) put("downmbps", p.downMbps.toString())
        }
        return "hysteria2://${urlEncode(p.credential)}@${formatHost(p.address)}:${p.port}?${encodeQuery(params)}#${urlEncode(p.name)}"
    }

    /**
     * java.net.URI throws on raw spaces anywhere in the URI (most often in the
     * #name fragment). Split the fragment off manually at the first '#', and
     * percent-encode spaces in the remaining URI part.
     */
    private fun splitFragment(raw: String): Pair<String, String?> {
        val idx = raw.indexOf('#')
        return if (idx < 0) raw to null else raw.substring(0, idx) to raw.substring(idx + 1)
    }

    private fun uriHost(uri: URI): String? =
        uri.host?.trim('[', ']')?.takeIf { it.isNotBlank() }

    private fun decodeFragmentName(frag: String?): String? =
        frag?.let { percentDecode(it) }?.trim()?.takeIf { it.isNotBlank() }

    /**
     * Decodes a percent-encoded part of a share URI exactly once.
     *
     * Uses [URI.rawUserInfo] (still percent-encoded) instead of [URI.userInfo]
     * (already decoded by java.net.URI), so a "%25" in the source is never
     * decoded twice, and unlike URLDecoder it does NOT turn "+" into a space
     * (credentials and query values legitimately contain literal plus signs).
     */
    private fun percentDecode(raw: String?): String? {
        val encoded = raw?.takeIf { it.isNotBlank() } ?: return null
        if (!encoded.contains('%')) return encoded
        return runCatching {
            val out = java.io.ByteArrayOutputStream()
            var i = 0
            while (i < encoded.length) {
                val c = encoded[i]
                if (c == '%' && i + 2 < encoded.length) {
                    val code = encoded.substring(i + 1, i + 3).toIntOrNull(16)
                    if (code != null && code >= 0) {
                        out.write(code)
                        i += 3
                        continue
                    }
                }
                out.write(c.toString().toByteArray(StandardCharsets.UTF_8))
                i++
            }
            out.toString("UTF-8")
        }.getOrDefault(encoded)
    }

    private fun mapTransport(value: String?): TransportType {
        return when (value?.lowercase()) {
            "ws", "websocket" -> TransportType.WS
            "grpc" -> TransportType.GRPC
            "httpupgrade" -> TransportType.HTTPUPGRADE
            "xhttp", "splithttp" -> TransportType.XHTTP
            "quic" -> TransportType.QUIC
            "kcp", "mkcp" -> TransportType.KCP
            "h2", "http" -> TransportType.H2
            else -> TransportType.TCP
        }
    }

    private fun mapSecurity(value: String?): SecurityType {
        return when (value?.lowercase()) {
            "reality" -> SecurityType.REALITY
            "none", "" -> SecurityType.NONE
            else -> SecurityType.TLS
        }
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        // Same percent-decoding as the credential part: URLDecoder would turn
        // "+" into a space and break path, extra, serviceName, etc.
        return rawQuery.split("&")
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) null
                else (percentDecode(pair.substring(0, idx)) ?: pair.substring(0, idx)) to
                    (percentDecode(pair.substring(idx + 1)) ?: pair.substring(idx + 1))
            }.toMap()
    }

    private fun encodeQuery(params: Map<String, String>): String {
        return params.entries.joinToString("&") { (k, v) ->
            "${urlEncode(k)}=${urlEncode(v)}"
        }
    }

    private fun formatHost(host: String): String =
        if (host.contains(":") && !host.startsWith("[")) "[$host]" else host

    private fun urlEncode(value: String): String =
        runCatching { URLEncoder.encode(value, "UTF-8").replace("+", "%20") }.getOrDefault(value)

    private fun decodeBase64Safe(encoded: String): String? {
        val cleaned = encoded.replace('-', '+').replace('_', '/').replace("\n", "").replace("\r", "")
        val padded = cleaned.padEnd((cleaned.length + 3) / 4 * 4, '=')
        return runCatching {
            val bytes = Base64.decode(padded, Base64.DEFAULT)
            String(bytes, StandardCharsets.UTF_8)
        }.getOrNull()
    }
}
