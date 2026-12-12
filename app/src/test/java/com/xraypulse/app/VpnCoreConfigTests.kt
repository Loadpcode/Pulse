package com.xraypulse.app

import android.util.Base64
import com.xraypulse.app.data.local.RoutingRuleEntity
import com.xraypulse.app.data.parser.ShareUriParser
import com.xraypulse.app.data.xray.XrayConfigBuilder
import com.xraypulse.app.model.AppSettings
import com.xraypulse.app.model.RoutingPreset
import com.xraypulse.app.model.RuleAction
import com.xraypulse.app.model.RuleType
import com.xraypulse.app.model.SecurityType
import com.xraypulse.app.model.TransportType
import com.xraypulse.app.model.VpnProtocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VpnCoreConfigTests {

    @Test
    fun `parse vless reality vision uri and build xray json`() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@example.com:443" +
            "?type=tcp&security=reality&pbk=PUBLICKEY123&fp=chrome&sni=google.com" +
            "&sid=abcd&spx=%2F&flow=xtls-rprx-vision#Frankfurt-Reality"

        val parsed = ShareUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertEquals(VpnProtocol.VLESS, parsed.protocol)
        assertEquals("Frankfurt-Reality", parsed.name)
        assertEquals("example.com", parsed.address)
        assertEquals(443, parsed.port)
        assertEquals(SecurityType.REALITY, parsed.security)
        assertEquals("xtls-rprx-vision", parsed.flow)
        assertEquals("PUBLICKEY123", parsed.publicKey)

        val jsonStr = XrayConfigBuilder.buildFullConfig(
            profile = parsed,
            settings = AppSettings(routingPreset = RoutingPreset.BYPASS_RU, enableMux = true),
            customRules = listOf(
                RoutingRuleEntity(type = RuleType.DOMAIN, pattern = "domain:corp.local", action = RuleAction.DIRECT)
            )
        )
        val json = JSONObject(jsonStr)
        val proxyOutbound = json.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("vless", proxyOutbound.getString("protocol"))
        // Vision flow must automatically skip Mux
        assertTrue(!proxyOutbound.has("mux"))
        val reality = proxyOutbound.getJSONObject("streamSettings").getJSONObject("realitySettings")
        assertEquals("PUBLICKEY123", reality.getString("publicKey"))
        assertEquals("abcd", reality.getString("shortId"))
    }

    @Test
    fun `parse vmess base64 uri and round-trip`() {
        val vmessJson = """
            {"v":"2","ps":"Helsinki WS","add":"vmess.example.org","port":"8443","id":"aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee","aid":"0","scy":"aes-128-gcm","net":"ws","type":"none","host":"cdn.example.org","path":"/ws","tls":"tls","sni":"cdn.example.org","fp":"firefox"}
        """.trimIndent()
        val encoded = Base64.encodeToString(vmessJson.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP)
        val parsed = ShareUriParser.parseSingle("vmess://$encoded")
        assertNotNull(parsed)
        parsed!!
        assertEquals(VpnProtocol.VMESS, parsed.protocol)
        assertEquals("Helsinki WS", parsed.name)
        assertEquals(TransportType.WS, parsed.transport)
        assertEquals(SecurityType.TLS, parsed.security)
        assertEquals("/ws", parsed.path)

        val rebuilt = ShareUriParser.parseSingle(ShareUriParser.toShareUri(parsed))
        assertNotNull(rebuilt)
        assertEquals(parsed.address, rebuilt!!.address)
        assertEquals(parsed.port, rebuilt.port)
        assertEquals(parsed.credential, rebuilt.credential)
    }

    @Test
    fun `parse trojan and hysteria2 uris and build xray hysteria2 outbound`() {
        val trojan = ShareUriParser.parseSingle(
            "trojan://secretPass@tr.example.com:443?type=grpc&security=tls&serviceName=trgrpc&sni=tr.example.com#Trojan-gRPC"
        )
        assertNotNull(trojan)
        assertEquals(VpnProtocol.TROJAN, trojan!!.protocol)
        assertEquals(TransportType.GRPC, trojan.transport)
        assertEquals("trgrpc", trojan.serviceName)

        val hy2 = ShareUriParser.parseSingle(
            "hy2://hy2secret@hy.example.net:443?sni=hy.example.net&insecure=1&obfs=salamander&obfs-password=obfspass&mport=20000-30000&upmbps=30&downmbps=150#Hysteria2-Node"
        )
        assertNotNull(hy2)
        hy2!!
        assertEquals(VpnProtocol.HYSTERIA2, hy2.protocol)
        assertEquals("hy2secret", hy2.credential)
        assertEquals("obfspass", hy2.obfsPassword)
        assertEquals("20000-30000", hy2.portHopping)
        assertTrue(hy2.allowInsecure)

        val config = JSONObject(XrayConfigBuilder.buildFullConfig(hy2, AppSettings(), emptyList()))
        val outbound = config.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("hysteria", outbound.getString("protocol"))
        assertEquals(2, outbound.getJSONObject("settings").getInt("version"))
        val stream = outbound.getJSONObject("streamSettings")
        assertEquals("hysteria", stream.getString("network"))
        assertEquals("hy2secret", stream.getJSONObject("hysteriaSettings").getString("auth"))
        assertEquals("salamander", stream.getJSONObject("finalmask").getJSONArray("udp").getJSONObject(0).getString("type"))
        // up/down/udphop are ignored by the core: they must not be emitted,
        // speeds go to finalmask.quicParams, hopping to a udphop mask.
        val hysteriaSettings = stream.getJSONObject("hysteriaSettings")
        assertTrue(!hysteriaSettings.has("up"))
        assertTrue(!hysteriaSettings.has("down"))
        assertTrue(!hysteriaSettings.has("udphop"))
        val finalmask = stream.getJSONObject("finalmask")
        val udphop = finalmask.getJSONArray("udp").getJSONObject(1)
        assertEquals("udphop", udphop.getString("type"))
        assertEquals("20000-30000", udphop.getJSONObject("settings").getString("remotePorts"))
        val quicParams = finalmask.getJSONObject("quicParams")
        assertEquals("brutal", quicParams.getString("congestion"))
        assertEquals("30 mbps", quicParams.getString("brutalUp"))
        assertEquals("150 mbps", quicParams.getString("brutalDown"))
    }

    @Test
    fun `traffic settings wire fragment mux lan bypass and ipv6 into xray config`() {
        val vlessWs = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@ws.example.com:443?type=ws&security=tls&path=%2Fws#WS-Node"
        )!!
        val settings = AppSettings(
            enableFragment = true,
            fragmentPackets = "1-3",
            fragmentLength = "16-32",
            fragmentInterval = "5-15",
            enableMux = true,
            muxConcurrency = 12,
            muxXudpConcurrency = 8,
            bypassLan = false,
            enableIpv6 = false
        )

        val fullJson = JSONObject(XrayConfigBuilder.buildFullConfig(vlessWs, settings, emptyList()))
        assertEquals("UseIPv4", fullJson.getJSONObject("dns").getString("queryStrategy"))

        val outbounds = fullJson.getJSONArray("outbounds")
        val proxy = outbounds.getJSONObject(0)
        assertEquals("fragment", proxy.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
        assertEquals(12, proxy.getJSONObject("mux").getInt("concurrency"))
        assertEquals(8, proxy.getJSONObject("mux").getInt("xudpConcurrency"))

        var foundFragment = false
        for (i in 0 until outbounds.length()) {
            val item = outbounds.getJSONObject(i)
            if (item.getString("tag") == "fragment") {
                foundFragment = true
                val frag = item.getJSONObject("settings").getJSONObject("fragment")
                assertEquals("1-3", frag.getString("packets"))
                assertEquals("16-32", frag.getString("length"))
                assertEquals("5-15", frag.getString("interval"))
            }
        }
        assertTrue(foundFragment)

        val latencyJson = JSONObject(XrayConfigBuilder.buildLatencyTestConfig(vlessWs, settings))
        assertEquals(2, latencyJson.getJSONArray("outbounds").length())
    }

    @Test
    fun `hev socks5 tunnel yaml maintains valid column zero root keys when ipv6 is enabled`() {
        val payload = com.xraypulse.app.vpn.VpnLaunchPayload(
            profileId = 1L,
            profileName = "Test",
            protocol = VpnProtocol.VLESS,
            endpoint = "example.com:443",
            configJson = "{}",
            primaryDns = "1.1.1.1",
            secondaryDns = "8.8.8.8",
            socksPort = 10808,
            mtu = 1500,
            enableIpv6 = true,
            splitTunnelMode = com.xraypulse.app.model.SplitTunnelMode.DISABLED,
            splitTunnelPackages = emptySet()
        )

        val yaml = com.xraypulse.app.vpn.XrayVpnService.buildHevTunnelConfigYaml(payload)
        val lines = yaml.lines()
        assertTrue(lines.contains("tunnel:"))
        assertTrue(lines.contains("  mtu: 1500"))
        assertTrue(lines.contains("  ipv4: 198.18.0.1"))
        assertTrue(lines.contains("  ipv6: 'fd00::1'"))
        assertTrue(lines.contains("socks5:"))
        assertTrue(lines.contains("  port: 10808"))
        assertTrue(lines.contains("  address: 127.0.0.1"))
        assertTrue(lines.contains("misc:"))

        val ipv4OnlyYaml = com.xraypulse.app.vpn.XrayVpnService.buildHevTunnelConfigYaml(
            payload.copy(enableIpv6 = false, socksPort = 0)
        )
        val ipv4Lines = ipv4OnlyYaml.lines()
        // IPv6 is always routed into the TUN to prevent IPv6 leaks
        assertTrue(ipv4Lines.contains("  ipv6: 'fd00::1'"))
        assertTrue(ipv4Lines.contains("  port: 1024"))
        assertTrue(ipv4Lines.contains("  address: 127.0.0.1"))
    }

    @Test
    fun `hev yaml applies runtime port and local secret credentials`() {
        val payload = com.xraypulse.app.vpn.VpnLaunchPayload(
            profileId = 1L,
            profileName = "Test",
            protocol = VpnProtocol.VLESS,
            endpoint = "example.com:443",
            configJson = "{}",
            primaryDns = "1.1.1.1",
            secondaryDns = "8.8.8.8",
            socksPort = 10808,
            mtu = 1500,
            enableIpv6 = true,
            splitTunnelMode = com.xraypulse.app.model.SplitTunnelMode.DISABLED,
            splitTunnelPackages = emptySet()
        )

        // Runtime port and credentials must reach the hev config
        val withSecret = com.xraypulse.app.vpn.XrayVpnService.buildHevTunnelConfigYaml(
            payload.copy(socksPort = 24567),
            "abc123secret"
        )
        assertTrue(withSecret.contains("  port: 24567"))
        assertTrue(withSecret.contains("  username: pulse"))
        assertTrue(withSecret.contains("  password: abc123secret"))

        // Empty secret -> no credentials in yaml, port still applied
        val noSecret = com.xraypulse.app.vpn.XrayVpnService.buildHevTunnelConfigYaml(
            payload.copy(socksPort = 24567),
            ""
        )
        assertTrue(noSecret.contains("  port: 24567"))
        assertTrue(noSecret.lines().none { it.contains("username:") })
    }

    @Test
    fun `vpn launch store respects expected profile id`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val profile = com.xraypulse.app.data.local.ServerProfileEntity(
            id = 42L,
            name = "Main Node",
            protocol = VpnProtocol.VLESS,
            address = "vpn.example.org",
            port = 443,
            credential = "11111111-2222-3333-4444-555555555555"
        )
        com.xraypulse.app.vpn.VpnLaunchStore.write(context, profile, AppSettings(), "{}")

        assertNotNull(com.xraypulse.app.vpn.VpnLaunchStore.read(context, expectedProfileId = 42L))
        assertNotNull(com.xraypulse.app.vpn.VpnLaunchStore.read(context, expectedProfileId = -1L))
        assertEquals(null, com.xraypulse.app.vpn.VpnLaunchStore.read(context, expectedProfileId = 99L))
    }

    @Test
    fun `hysteria2 without speed params uses zero defaults`() {
        val hy2 = ShareUriParser.parseSingle(
            "hysteria2://secret@hy.example.net:443?sni=hy.example.net#Fast Node"
        )!!
        assertEquals(0, hy2.upMbps)
        assertEquals(0, hy2.downMbps)
        val hysteriaSettings = JSONObject(XrayConfigBuilder.buildFullConfig(hy2, AppSettings(), emptyList()))
            .getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("hysteriaSettings")
        assertTrue(!hysteriaSettings.has("up"))
        assertTrue(!hysteriaSettings.has("down"))
    }

    @Test
    fun `ipv6 host brackets stripped and spaces in name tolerated`() {
        val parsed = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@[2001:db8::1]:443?security=tls#My Node"
        )
        assertNotNull(parsed)
        parsed!!
        assertEquals("2001:db8::1", parsed.address)
        assertEquals("My Node", parsed.name)
    }

    @Test
    fun `xhttp mode and extra parsed and wired into xhttpSettings`() {
        val parsed = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@x.example.com:443?type=xhttp" +
                "&security=tls&path=%2Fx&mode=packet-up&extra=%7B%22maxConcurrency%22%3A8%7D#X"
        )!!
        assertEquals(TransportType.XHTTP, parsed.transport)
        assertEquals("packet-up", parsed.xhttpMode)
        val settings = JSONObject(XrayConfigBuilder.buildFullConfig(parsed, AppSettings(), emptyList()))
            .getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("xhttpSettings")
        assertEquals("packet-up", settings.getString("mode"))
        assertEquals(8, settings.getJSONObject("extra").getInt("maxConcurrency"))
    }

    @Test
    fun `kcp builds stream settings and quic h2 are rejected`() {
        val kcp = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@k.example.com:443?type=kcp&security=none&headerType=srtp#K"
        )!!
        assertEquals(TransportType.KCP, kcp.transport)
        val kcpSettings = JSONObject(XrayConfigBuilder.buildFullConfig(kcp, AppSettings(), emptyList()))
            .getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("kcpSettings")
        assertEquals("srtp", kcpSettings.getJSONObject("header").getString("type"))

        // H2 and QUIC transports are removed from the Xray core: parser must reject them.
        val h2 = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@h.example.com:443?type=h2" +
                "&security=tls&path=%2Fh&host=h.example.com#H"
        )
        assertTrue(h2 == null)
        val quic = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@q.example.com:443?type=quic&security=tls#Q"
        )
        assertTrue(quic == null)
    }

    @Test
    fun `config never contains allowInsecure even when requested`() {
        val parsed = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@tls.example.com:443?security=tls&allowInsecure=1#TLS-Insecure"
        )!!
        val configStr = XrayConfigBuilder.buildFullConfig(parsed, AppSettings(allowInsecureGlobal = true), emptyList())
        val tls = JSONObject(configStr)
            .getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("tlsSettings")
        assertTrue(!tls.has("allowInsecure"))
        assertTrue(!configStr.contains("allowInsecure"))
    }
  @Test
  fun `trojan credential is percent-decoded exactly once`() {
    val p = ShareUriParser.parseSingle(
      "trojan://a%2Bb%2Fc@pw.example.com:443?security=tls#PW"
    )
    assertNotNull(p)
    assertEquals("a+b/c", p!!.credential)
  }

  @Test
  fun `trojan credential keeps literal plus sign`() {
    val p = ShareUriParser.parseSingle(
      "trojan://a+b@pw.example.com:443?security=tls#PW"
    )
    assertNotNull(p)
    assertEquals("a+b", p!!.credential)
  }

  @Test
  fun `hysteria2 credential decodes percent escapes once`() {
    val p = ShareUriParser.parseSingle(
      "hysteria2://pass%25word@hy.example.com:443?sni=example.com#HY"
    )
    assertNotNull(p)
    assertEquals("pass%word", p!!.credential)
  }

  @Test
  fun `hev tunnel config enforces minimum mtu of 1280`() {
    val base = com.xraypulse.app.vpn.VpnLaunchPayload(
      profileId = 1L,
      profileName = "P",
      protocol = com.xraypulse.app.model.VpnProtocol.VLESS,
      endpoint = "a.example.com:443",
      configJson = "{}",
      primaryDns = "1.1.1.1",
      secondaryDns = "",
      socksPort = 10808,
      mtu = 1200,
      enableIpv6 = true,
      splitTunnelMode = com.xraypulse.app.model.SplitTunnelMode.DISABLED,
      splitTunnelPackages = emptySet()
    )
    val clamped = com.xraypulse.app.vpn.XrayVpnService.buildHevTunnelConfigYaml(base)
    assertTrue("mtu below 1280 must be raised, got: " + clamped, clamped.contains("mtu: 1280"))
    val kept = com.xraypulse.app.vpn.XrayVpnService.buildHevTunnelConfigYaml(base.copy(mtu = 1400))
    assertTrue("valid mtu must be kept", kept.contains("mtu: 1400"))
  }

  @Test
  fun `room type converters fall back to defaults for unknown stored values`() {
    val c = com.xraypulse.app.data.local.VpnTypeConverters()
    assertEquals(com.xraypulse.app.model.VpnProtocol.VLESS, c.toProtocol("NOT_A_PROTOCOL"))
    assertEquals(com.xraypulse.app.model.TransportType.TCP, c.toTransport("SOMETHING_ELSE"))
    assertEquals(com.xraypulse.app.model.SecurityType.TLS, c.toSecurity("GARBAGE"))
    assertEquals(com.xraypulse.app.model.RuleType.DOMAIN, c.toRuleType("GARBAGE"))
    assertEquals(com.xraypulse.app.model.RuleAction.PROXY, c.toRuleAction("GARBAGE"))
    // Known values still round-trip.
    assertEquals("WS", c.fromTransport(com.xraypulse.app.model.TransportType.WS))
    assertEquals(com.xraypulse.app.model.TransportType.WS, c.toTransport("WS"))
  }

  @Test
  fun `proxy outbound uses flat settings format for vless vmess trojan`() {
    val cases = listOf(
      "vless://11111111-2222-3333-4444-555555555555@flat.example.com:443?security=tls#FlatVless" to VpnProtocol.VLESS,
      "trojan://secret@flat.example.com:443?security=tls#FlatTrojan" to VpnProtocol.TROJAN
    )
    for ((uri, protocol) in cases) {
      val profile = ShareUriParser.parseSingle(uri)!!
      val json = JSONObject(
        XrayConfigBuilder.buildFullConfig(
          profile = profile,
          settings = AppSettings(),
          customRules = emptyList()
        )
      )
      val outbound = json.getJSONArray("outbounds").getJSONObject(0)
      assertEquals(protocol.name.lowercase(), outbound.getString("protocol"))
      val settings = outbound.getJSONObject("settings")
      assertTrue("settings must be flat (no vnext/servers)", !settings.has("vnext") && !settings.has("servers"))
      assertEquals("flat.example.com", settings.getString("address"))
      assertEquals(443, settings.getInt("port"))
    }

    val vmessJson = com.xraypulse.app.data.parser.ShareUriParser
      .parseSingle("vmess://" + Base64.encodeToString(
        ("{\"v\":\"2\",\"ps\":\"FlatVmess\",\"add\":\"flat.example.com\",\"port\":\"443\"," +
          "\"id\":\"11111111-2222-3333-4444-555555555555\",\"aid\":\"0\",\"net\":\"tcp\",\"type\":\"none\"," +
          "\"tls\":\"tls\"}").toByteArray(StandardCharsets.UTF_8),
        Base64.NO_WRAP
      ))!!
    val json = JSONObject(
      XrayConfigBuilder.buildFullConfig(
        profile = vmessJson,
        settings = AppSettings(),
        customRules = emptyList()
      )
    )
    val outbound = json.getJSONArray("outbounds").getJSONObject(0)
    assertEquals("vmess", outbound.getString("protocol"))
    val settings = outbound.getJSONObject("settings")
    assertTrue(!settings.has("vnext"))
    assertEquals("flat.example.com", settings.getString("address"))
    assertEquals("11111111-2222-3333-4444-555555555555", settings.getString("id"))
  }

    @Test
    fun `local http inbound is routed to proxy before any other rule`() {
        val profile = com.xraypulse.app.data.local.ServerProfileEntity(
            name = "Pin",
            protocol = VpnProtocol.VLESS,
            address = "pin.example.com",
            port = 443,
            credential = "11111111-2222-3333-4444-555555555555",
            security = SecurityType.TLS
        )
        val json = JSONObject(
            XrayConfigBuilder.buildFullConfig(
                profile = profile,
                settings = AppSettings(routingPreset = RoutingPreset.BYPASS_RU),
                customRules = emptyList()
            )
        )
        val rules = json.getJSONObject("routing").getJSONArray("rules")
        assertTrue(rules.length() >= 2)
        val first = rules.getJSONObject(0)
        assertEquals("proxy", first.getString("outboundTag"))
        assertEquals("http", first.getJSONArray("inboundTag").getString(0))
        // The geosite:ru direct rule must come after the app-internal rule
        val directIdx = (1 until rules.length()).indexOfFirst { idx ->
            val r = rules.getJSONObject(idx)
            r.optString("outboundTag") == "direct" && r.optJSONArray("domain") != null
        }
        assertTrue("expected a domain direct rule after the http-inbound rule", directIdx > 0)
    }

    @Test
    fun `plus signs in query params and fragment are preserved as plus`() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@example.com:443" +
            "?type=ws&security=tls&path=%2Fa+b%2Fc&serviceName=srv+1#Node+1"
        val parsed = ShareUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertEquals("/a+b/c", parsed.path)
        assertEquals("srv+1", parsed.serviceName)
        assertEquals("Node+1", parsed.name)
        assertEquals("ws", parsed.transport.value)
    }

    @Test
    fun `pinSHA256 param parses and lands in tlsSettings pinnedPeerCertSha256`() {
        val hexPin = "e8e2d387fdbffeb38e9c9065cf30a97ee23c0e3d32ee6f78ffae40966befccc9"
        val uri = "vless://11111111-2222-3333-4444-555555555555@example.com:443" +
            "?type=tcp&security=tls&pinSHA256=" + hexPin + "#Pinned"
        val parsed = ShareUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertEquals(hexPin, parsed.pinSha256)

        val json = JSONObject(
            XrayConfigBuilder.buildFullConfig(
                profile = parsed,
                settings = AppSettings(),
                customRules = emptyList()
            )
        )
        val tls = json.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("tlsSettings")
        assertEquals(hexPin, tls.getString("pinnedPeerCertSha256"))
    }

    @Test
    fun `hysteria2 base64 pin is converted to hex without allowInsecure`() {
        // 32-byte digest encoded as base64, as commonly found in share links
        val base64Pin = "6nR2GmJbC3fGgN0mJCUkm1xUKxjDqNRcbWczVCqtXcU="
        val uri = "hysteria2://letmein@example.com:443?sni=example.com&pinSHA256=" +
            java.net.URLEncoder.encode(base64Pin, "UTF-8") + "#Hy"
        val parsed = ShareUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertEquals(base64Pin, parsed.pinSha256)
        assertFalse("pinned profile must not require allowInsecure", parsed.allowInsecure)

        val json = JSONObject(
            XrayConfigBuilder.buildFullConfig(
                profile = parsed,
                settings = AppSettings(),
                customRules = emptyList()
            )
        )
        val tls = json.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("tlsSettings")
        val hexPin = tls.getString("pinnedPeerCertSha256")
        assertEquals(64, hexPin.length)
        assertTrue(hexPin.all { it.isDigit() || it in 'a'..'f' })
    }

    @Test
    fun `insecure profile fails launch validation on every path`() {
        val insecure = com.xraypulse.app.data.local.ServerProfileEntity(
            name = "Ins",
            protocol = VpnProtocol.VLESS,
            address = "i.example.com",
            port = 443,
            credential = "u",
            allowInsecure = true
        )
        val secure = insecure.copy(allowInsecure = false)
        assertEquals(
            XrayConfigBuilder.ERROR_INSECURE_TLS,
            XrayConfigBuilder.validateLaunchProfile(insecure)
        )
        assertEquals(null, XrayConfigBuilder.validateLaunchProfile(secure))
    }

    @Test
    fun `tls pins in hex colon and base64 formats all produce the same config value`() {
        val hexPin = "e8e2d387fdbffeb38e9c9065cf30a97ee23c0e3d32ee6f78ffae40966befccc9"
        val bytes = hexPin.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val base64Pin = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        val colonPin = hexPin.chunked(2).joinToString(":").uppercase()

        fun configFor(pin: String): String {
            val profile = com.xraypulse.app.data.local.ServerProfileEntity(
                name = "Pin",
                protocol = VpnProtocol.TROJAN,
                address = "pin.example.com",
                port = 443,
                credential = "password",
                security = SecurityType.TLS,
                pinSha256 = pin
            )
            return JSONObject(
                XrayConfigBuilder.buildFullConfig(
                    profile = profile,
                    settings = AppSettings(),
                    customRules = emptyList()
                )
            ).getJSONArray("outbounds").getJSONObject(0)
                .getJSONObject("streamSettings")
                .getJSONObject("tlsSettings")
                .getString("pinnedPeerCertSha256")
        }

        val fromHex = configFor(hexPin)
        val fromColon = configFor(colonPin)
        val fromBase64 = configFor(base64Pin)
        assertEquals(hexPin, fromHex)
        assertEquals("colon-separated uppercase hex must normalize to lowercase hex", hexPin, fromColon)
        assertEquals("base64 digest must convert to hex", hexPin, fromBase64)
    }

    @Test
    fun `hysteria2 insecure with pin passes validation and pins the config`() {
        val hexPin = "e8e2d387fdbffeb38e9c9065cf30a97ee23c0e3d32ee6f78ffae40966befccc9"
        val uri = "hy2://letmein@example.com:443?insecure=1&pinSHA256=" + hexPin + "#Hy"
        val parsed = ShareUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertTrue(parsed.allowInsecure)

        // A valid pin replaces certificate validation: the profile must launch
        assertEquals(null, XrayConfigBuilder.validateLaunchProfile(parsed))

        val json = JSONObject(
            XrayConfigBuilder.buildFullConfig(
                profile = parsed,
                settings = AppSettings(),
                customRules = emptyList()
            )
        )
        val tls = json.getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("tlsSettings")
        assertEquals(hexPin, tls.getString("pinnedPeerCertSha256"))
        assertFalse("allowInsecure must never reach the config", json.toString().contains("allowInsecure"))

        // The same profile without a pin is still rejected
        val noPin = parsed.copy(pinSha256 = "")
        assertEquals(
            XrayConfigBuilder.ERROR_INSECURE_TLS,
            XrayConfigBuilder.validateLaunchProfile(noPin)
        )
    }

    @Test
    fun `lan bypass uses inlined private cidrs instead of geoip private`() {
        val profile = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@lan.example.com:443?security=tls#Lan"
        )!!
        val config = XrayConfigBuilder.buildFullConfig(
            profile = profile,
            settings = AppSettings(routingPreset = RoutingPreset.GLOBAL, bypassLan = true),
            customRules = emptyList()
        )
        assertFalse("geoip:private must not be emitted", config.contains("geoip:private"))
        val rules = JSONObject(config).getJSONObject("routing").getJSONArray("rules")
        var found = false
        for (i in 0 until rules.length()) {
            val rule = rules.getJSONObject(i)
            val ip = rule.optJSONArray("ip") ?: continue
            val values = (0 until ip.length()).map { ip.getString(it) }
            if (values.contains("127.0.0.0/8") && values.contains("192.168.0.0/16") && values.contains("fc00::/7")) {
                found = true
                assertEquals("direct", rule.getString("outboundTag"))
            }
        }
        assertTrue("expected an inlined private CIDR direct rule", found)
    }

    @Test
    fun `domainStrategy is AsIs when no rule can match by ip`() {
        val profile = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@ds.example.com:443?security=tls#DS"
        )!!
        val routing = JSONObject(
            XrayConfigBuilder.buildFullConfig(
                profile = profile,
                settings = AppSettings(routingPreset = RoutingPreset.GLOBAL, bypassLan = false),
                customRules = listOf(
                    RoutingRuleEntity(type = RuleType.DOMAIN, pattern = "domain:corp.local", action = RuleAction.DIRECT)
                )
            )
        ).getJSONObject("routing")
        assertEquals("AsIs", routing.getString("domainStrategy"))
    }

    @Test
    fun `domainStrategy stays IPIfNonMatch when ip rules exist`() {
        val profile = ShareUriParser.parseSingle(
            "vless://11111111-2222-3333-4444-555555555555@ds2.example.com:443?security=tls#DS2"
        )!!
        // geoip:ru in the BYPASS_RU preset is an IP rule
        assertEquals(
            "IPIfNonMatch",
            JSONObject(
                XrayConfigBuilder.buildFullConfig(
                    profile = profile,
                    settings = AppSettings(routingPreset = RoutingPreset.BYPASS_RU, bypassLan = false),
                    customRules = emptyList()
                )
            ).getJSONObject("routing").getString("domainStrategy")
        )
        // a custom IP/CIDR rule also forces IPIfNonMatch
        assertEquals(
            "IPIfNonMatch",
            JSONObject(
                XrayConfigBuilder.buildFullConfig(
                    profile = profile,
                    settings = AppSettings(routingPreset = RoutingPreset.GLOBAL, bypassLan = false),
                    customRules = listOf(
                        RoutingRuleEntity(type = RuleType.IP_CIDR, pattern = "10.0.0.0/8", action = RuleAction.DIRECT)
                    )
                )
            ).getJSONObject("routing").getString("domainStrategy")
        )
        // bypassLan inlines private CIDRs, which are IP rules too
        assertEquals(
            "IPIfNonMatch",
            JSONObject(
                XrayConfigBuilder.buildFullConfig(
                    profile = profile,
                    settings = AppSettings(routingPreset = RoutingPreset.GLOBAL, bypassLan = true),
                    customRules = emptyList()
                )
            ).getJSONObject("routing").getString("domainStrategy")
        )
    }
}
