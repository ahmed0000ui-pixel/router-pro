package com.ahmed.routerpro.net

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ResolvedDeviceInfo(
    val ip: String,
    val bestName: String = "",
    val deviceType: String = "",
    val manufacturer: String = "",
    val source: String = ""
)

object UniversalDeviceResolver {

    @Volatile
    private var appContext: Context? = null

    fun bindContext(context: Context) {
        appContext = context.applicationContext
    }

    private val ipv4Regex = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")
    private val raopMacPrefixRegex = Regex("""^[0-9A-Fa-f]{12}@""")
    private val realmRegex = Regex("""(?i)realm\s*=\s*"([^"]{2,42})"""")

    private val mdnsServices = listOf(
        "_googlecast._tcp.local",
        "_androidtvremote2._tcp.local",
        "_airplay._tcp.local",
        "_raop._tcp.local",
        "_ipp._tcp.local",
        "_http._tcp.local",
        "_smb._tcp.local",
        "_workstation._tcp.local",
        "_device-info._tcp.local"
    )

    suspend fun resolveAll(
        context: Context? = null,
        ips: List<String>,
        gatewayIp: String,
        preloadedSsdp: Map<String, ResolvedDeviceInfo>? = null,
        preloadedMdns: Map<String, ResolvedDeviceInfo>? = null
    ): Map<String, ResolvedDeviceInfo> = withContext(Dispatchers.IO) {
        val cleanIps = ips
            .map { it.trim() }
            .filter { ipv4Regex.matches(it) && RouterDetector.isPrivateHost(it) }
            .distinct()

        if (cleanIps.isEmpty()) return@withContext emptyMap()

        val effectiveContext = context ?: appContext

        coroutineScope {
            val ssdpMap = preloadedSsdp ?: async { discoverSsdpDevices(timeoutMs = 2200) }.await()
            val mdnsMap = preloadedMdns ?: async { discoverMdnsBroadcast(effectiveContext, timeoutMs = 2000) }.await()

            val limiter = Semaphore(12)
            val results = cleanIps.map { ip ->
                async {
                    limiter.withPermit {
                        ip to resolveSingleIp(
                            ip = ip,
                            gatewayIp = gatewayIp.trim(),
                            ssdpInfo = ssdpMap[ip],
                            mdnsBroadcastInfo = mdnsMap[ip]
                        )
                    }
                }
            }.awaitAll()

            results.toMap()
        }
    }

    private suspend fun resolveSingleIp(
        ip: String,
        gatewayIp: String,
        ssdpInfo: ResolvedDeviceInfo?,
        mdnsBroadcastInfo: ResolvedDeviceInfo?
    ): ResolvedDeviceInfo = coroutineScope {
        val dnsDef = async { queryDnsPtr(ip, gatewayIp, port = 53, unicastFlag = false, timeoutMs = 750) }
        val mdnsUniDef = async { queryDnsPtr(ip, ip, port = 5353, unicastFlag = true, timeoutMs = 700) }
        val nbnsDef = async { queryNetBiosName(ip, timeoutMs = 700) }
        val portsDef = async { probePortsAndBanners(ip) }

        val dnsName = dnsDef.await()
        val mdnsUniName = mdnsUniDef.await()
        val nbnsName = nbnsDef.await()
        val probe = portsDef.await()

        val candidates = listOf(
            ssdpInfo?.bestName.orEmpty() to (ssdpInfo?.source.orEmpty().ifBlank { "SSDP" }),
            probe.friendlyName to probe.source,
            mdnsBroadcastInfo?.bestName.orEmpty() to "mDNS",
            mdnsUniName to "mDNS",
            nbnsName to "NetBIOS",
            dnsName to "DNS",
            probe.httpTitle to "HTTP"
        )

        val picked = candidates.firstOrNull { it.first.isNotBlank() }
        val manufacturer = ssdpInfo?.manufacturer.orEmpty().ifBlank { probe.manufacturer }
        val finalName = picked?.first.orEmpty()
        val finalSource = picked?.second.orEmpty().ifBlank { probe.source }

        val deviceType = when {
            ip == gatewayIp -> "راوتر"
            ssdpInfo?.deviceType?.isNotBlank() == true && ssdpInfo.deviceType != "جهاز متصل" -> ssdpInfo.deviceType
            else -> classifyDevice(
                name = finalName,
                manufacturer = manufacturer,
                server = probe.serverHeader,
                wwwAuth = probe.wwwAuthHeader,
                openPorts = probe.openPorts
            )
        }

        ResolvedDeviceInfo(
            ip = ip,
            bestName = finalName.ifBlank { manufacturer }.ifBlank { deviceType },
            deviceType = deviceType,
            manufacturer = manufacturer,
            source = finalSource
        )
    }

    // ---------------------------------------------------------
    // 1) DNS PTR (عبر الراوتر على 53 أو مباشرة على mDNS 5353)
    // ---------------------------------------------------------
    private fun queryDnsPtr(
        targetIp: String,
        resolverIp: String,
        port: Int,
        unicastFlag: Boolean,
        timeoutMs: Int
    ): String {
        if (resolverIp.isBlank() || !RouterDetector.isPrivateHost(resolverIp)) return ""
        val parts = targetIp.split(".")
        if (parts.size != 4) return ""
        val reverseName = "${parts[3]}.${parts[2]}.${parts[1]}.${parts[0]}.in-addr.arpa"
        val query = buildDnsQuery(reverseName, qType = 12, unicastResponse = unicastFlag)

        return runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val addr = InetAddress.getByName(resolverIp)
                socket.send(DatagramPacket(query, query.size, addr, port))
                val buf = ByteArray(1500)
                val pkt = DatagramPacket(buf, buf.size)
                socket.receive(pkt)
                val parsed = parseDnsPacket(buf, pkt.length)
                parsed.ptrs.map { cleanHostName(it) }.firstOrNull { it.isNotBlank() }.orEmpty()
            }
        }.getOrDefault("")
    }

    // ---------------------------------------------------------
    // 2) mDNS Multicast Discovery (iPhone / Mac / TV / Printers)
    // ---------------------------------------------------------
    fun discoverMdnsBroadcast(
        context: Context? = null,
        timeoutMs: Int = 2000
    ): Map<String, ResolvedDeviceInfo> {
        val map = ConcurrentHashMap<String, ResolvedDeviceInfo>()
        val effectiveContext = context ?: appContext
        val wifiManager = effectiveContext?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching {
            wifiManager?.createMulticastLock("routerpro_mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        try {
            DatagramSocket().use { socket ->
                val group = InetAddress.getByName("224.0.0.251")
                for (svc in mdnsServices) {
                    val q = buildDnsQuery(svc, qType = 12, unicastResponse = true)
                    runCatching { socket.send(DatagramPacket(q, q.size, group, 5353)) }
                }

                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (true) {
                    val remaining = (deadline - System.currentTimeMillis()).toInt()
                    if (remaining <= 0) break
                    socket.soTimeout = remaining
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(pkt)
                    } catch (_: SocketTimeoutException) {
                        break
                    } catch (_: Exception) {
                        break
                    }
                    val senderIp = pkt.address?.hostAddress ?: continue
                    if (!RouterDetector.isPrivateHost(senderIp)) continue

                    val parsed = parseDnsPacket(buf, pkt.length)
                    val ptrLabel = parsed.ptrs.map { cleanMdnsInstance(it) }.firstOrNull { it.isNotBlank() }.orEmpty()
                    val best = parsed.friendlyName.ifBlank { ptrLabel }.ifBlank { parsed.model }
                    if (best.isBlank()) continue

                    val prev = map[senderIp]
                    if (prev == null || (prev.bestName.length < best.length && parsed.friendlyName.isNotBlank())) {
                        map[senderIp] = ResolvedDeviceInfo(
                            ip = senderIp,
                            bestName = best,
                            manufacturer = parsed.model,
                            source = "mDNS"
                        )
                    }
                }
            }
        } catch (_: Exception) {
            // يتجاهل الخطأ بأمان لو الشبكة بتمنع الـ multicast
        } finally {
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
        return map
    }

    // ---------------------------------------------------------
    // 3) SSDP / UPnP (Smart TV / Console / Camera / Routers)
    // ---------------------------------------------------------
    suspend fun discoverSsdpDevices(timeoutMs: Int = 2200): Map<String, ResolvedDeviceInfo> {
        val locations = linkedMapOf<String, String>()
        runCatching {
            val stList = listOf("ssdp:all", "upnp:rootdevice")
            DatagramSocket().use { socket ->
                val target = InetAddress.getByName("239.255.255.250")
                for ((idx, st) in stList.withIndex()) {
                    val searchPayload = (
                        "M-SEARCH * HTTP/1.1\r\n" +
                            "HOST: 239.255.255.250:1900\r\n" +
                            "MAN: \"ssdp:discover\"\r\n" +
                            "MX: 2\r\n" +
                            "ST: $st\r\n\r\n"
                        ).toByteArray(StandardCharsets.UTF_8)
                    runCatching { socket.send(DatagramPacket(searchPayload, searchPayload.size, target, 1900)) }
                    if (idx == 0) delay(120)
                }

                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                val locRegex = Regex("""(?i)location\s*:\s*(http[^\r\n]+)""")

                while (true) {
                    val remaining = (deadline - System.currentTimeMillis()).toInt()
                    if (remaining <= 0) break
                    socket.soTimeout = remaining
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(pkt)
                    } catch (_: SocketTimeoutException) {
                        break
                    } catch (_: Exception) {
                        break
                    }
                    val ip = pkt.address?.hostAddress ?: continue
                    if (!RouterDetector.isPrivateHost(ip) || locations.containsKey(ip)) continue
                    val resp = String(buf, 0, pkt.length, StandardCharsets.UTF_8)
                    val loc = locRegex.find(resp)?.groupValues?.get(1)?.trim().orEmpty()
                    if (loc.isNotBlank()) {
                        locations[ip] = loc
                    }
                }
            }
        }

        if (locations.isEmpty()) return emptyMap()

        return coroutineScope {
            val limiter = Semaphore(8)
            locations.entries.map { (ip, locUrl) ->
                async {
                    limiter.withPermit {
                        val probe = fetchHttpLimited(locUrl, timeoutMs = 1500, maxBytes = 32_000)
                            ?: return@withPermit null
                        val friendly = extractXmlTag(probe.body, "friendlyName")
                        val manufacturer = extractXmlTag(probe.body, "manufacturer")
                        val model = extractXmlTag(probe.body, "modelName")
                        val label = when {
                            friendly.isNotBlank() -> friendly
                            model.isNotBlank() && manufacturer.isNotBlank() -> "$manufacturer $model"
                            model.isNotBlank() -> model
                            else -> manufacturer
                        }
                        if (label.isBlank()) return@withPermit null
                        ip to ResolvedDeviceInfo(
                            ip = ip,
                            bestName = label,
                            deviceType = classifyDevice(label, manufacturer, probe.server, probe.wwwAuth, emptySet()),
                            manufacturer = manufacturer,
                            source = "SSDP"
                        )
                    }
                }
            }.awaitAll().filterNotNull().toMap()
        }
    }

    // ---------------------------------------------------------
    // 4) NetBIOS Name Service (Windows PC / Laptop / NAS)
    // ---------------------------------------------------------
    private fun queryNetBiosName(ip: String, timeoutMs: Int): String {
        val packetBytes = ByteArray(50)
        packetBytes[0] = 0xA1.toByte()
        packetBytes[1] = 0xB2.toByte()
        packetBytes[5] = 0x01.toByte()
        packetBytes[12] = 0x20.toByte()
        packetBytes[13] = 'C'.code.toByte()
        packetBytes[14] = 'K'.code.toByte()
        for (i in 15..44) packetBytes[i] = 'A'.code.toByte()
        packetBytes[45] = 0x00.toByte()
        packetBytes[46] = 0x00.toByte()
        packetBytes[47] = 0x21.toByte()
        packetBytes[48] = 0x00.toByte()
        packetBytes[49] = 0x01.toByte()

        return runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.send(DatagramPacket(packetBytes, packetBytes.size, InetAddress.getByName(ip), 137))
                val buf = ByteArray(1024)
                val pkt = DatagramPacket(buf, buf.size)
                socket.receive(pkt)
                val len = pkt.length
                if (len < 57) return@use ""

                var pos = 12
                val qdCount = readU16(buf, 4)
                repeat(qdCount) {
                    pos = skipDnsName(buf, len, pos)
                    if (pos < 0 || pos + 4 > len) return@use ""
                    pos += 4
                }
                pos = skipDnsName(buf, len, pos)
                if (pos < 0 || pos + 11 > len) return@use ""
                pos += 10

                val numNames = buf[pos].toInt() and 0xFF
                pos++
                for (i in 0 until numNames) {
                    if (pos + 18 > len) break
                    val rawName = String(buf, pos, 15, StandardCharsets.US_ASCII).trim()
                    val suffix = buf[pos + 15].toInt() and 0xFF
                    val flags = readU16(buf, pos + 16)
                    val isGroup = (flags and 0x8000) != 0
                    pos += 18
                    if (!isGroup && suffix == 0x00 && rawName.length >= 2) {
                        return@use rawName
                    }
                }
                ""
            }
        }.getOrDefault("")
    }

    // ---------------------------------------------------------
    // 5) فحص البورتات + Google Cast + HTTP Title + 401 Realm
    // ---------------------------------------------------------
    private data class HttpProbe(
        val body: String,
        val server: String,
        val wwwAuth: String
    )

    private data class ProbeResult(
        val openPorts: Set<Int> = emptySet(),
        val friendlyName: String = "",
        val manufacturer: String = "",
        val httpTitle: String = "",
        val serverHeader: String = "",
        val wwwAuthHeader: String = "",
        val source: String = ""
    )

    private suspend fun probePortsAndBanners(ip: String): ProbeResult = coroutineScope {
        val ports = listOf(62078, 8008, 8009, 9100, 5555, 445, 139, 554, 80, 8080, 22, 53)
        val openSet = ports.map { port ->
            async { if (isPortOpen(ip, port, timeoutMs = 220)) port else null }
        }.awaitAll().filterNotNull().toSet()

        var friendly = ""
        var maker = ""
        var title = ""
        var server = ""
        var wwwAuth = ""
        var source = if (openSet.isNotEmpty()) "Port" else ""

        if (8008 in openSet) {
            fetchHttpLimited("http://$ip:8008/setup/eureka_info", timeoutMs = 1100, maxBytes = 12_000)
                ?.body
                ?.takeIf { it.isNotBlank() }
                ?.let { jsonText ->
                    runCatching {
                        val obj = JSONObject(jsonText)
                        val name = obj.optString("name").trim()
                        if (name.length >= 2) {
                            friendly = name
                            maker = "Google Cast"
                            source = "Cast"
                        }
                    }
                }
        }

        if (friendly.isBlank() && (80 in openSet || 8080 in openSet)) {
            val httpPort = if (80 in openSet) 80 else 8080
            fetchHttpLimited("http://$ip:$httpPort/", timeoutMs = 1000, maxBytes = 8_000)
                ?.let { http ->
                    server = http.server
                    wwwAuth = http.wwwAuth
                    val rawTitle = Regex(
                        """<title[^>]*>(.*?)</title>""",
                        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
                    ).find(http.body)?.groupValues?.get(1).orEmpty()
                    val cleaned = cleanXmlValue(rawTitle)
                    val badTitles = setOf("login", "index", "home", "welcome", "error", "404", "403", "401", "redirect", "loading")
                    if (cleaned.length in 2..42 && cleaned.lowercase(Locale.US) !in badTitles) {
                        title = cleaned
                    } else if (wwwAuth.isNotBlank()) {
                        val realm = realmRegex.find(wwwAuth)?.groupValues?.get(1).orEmpty().trim()
                        if (realm.length in 2..42 && realm.lowercase(Locale.US) !in badTitles) {
                            title = realm
                        }
                    }
                }
        }

        ProbeResult(
            openPorts = openSet,
            friendlyName = friendly,
            manufacturer = maker,
            httpTitle = title,
            serverHeader = server,
            wwwAuthHeader = wwwAuth,
            source = source
        )
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean =
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        }.getOrDefault(false)

    private fun fetchHttpLimited(
        urlStr: String,
        timeoutMs: Int = 1400,
        maxBytes: Int = 24_000
    ): HttpProbe? {
        val uri = runCatching { URI(urlStr) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!RouterDetector.isPrivateHost(uri.host)) return null

        var conn: HttpURLConnection? = null
        return runCatching {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                instanceFollowRedirects = false
                setRequestProperty("Connection", "close")
            }
            val code = conn!!.responseCode
            val server = conn!!.getHeaderField("Server").orEmpty()
            val wwwAuth = conn!!.getHeaderField("WWW-Authenticate").orEmpty()

            if (code == 401) {
                return@runCatching HttpProbe("", server, wwwAuth)
            }
            if (code !in 200..399) return@runCatching null

            val body = conn!!.inputStream.use { stream ->
                val buf = ByteArray(4096)
                val out = ByteArrayOutputStream()
                var total = 0
                while (total < maxBytes) {
                    val n = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
                out.toString(StandardCharsets.UTF_8.name())
            }
            HttpProbe(body, server, wwwAuth)
        }.getOrNull().also {
            runCatching { conn?.disconnect() }
        }
    }

    // ---------------------------------------------------------
    // DNS Packet Helpers (RFC 1035 + RFC 6762)
    // ---------------------------------------------------------
    private data class DnsParsed(
        val ptrs: List<String> = emptyList(),
        val friendlyName: String = "",
        val model: String = ""
    )

    private fun buildDnsQuery(domain: String, qType: Int, unicastResponse: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        if (unicastResponse) {
            out.write(0x00); out.write(0x00)
            out.write(0x00); out.write(0x00)
        } else {
            out.write(0x12); out.write(0x34)
            out.write(0x01); out.write(0x00)
        }
        out.write(0x00); out.write(0x01)
        repeat(6) { out.write(0x00) }

        val labels = domain.trim('.').split('.').filter { it.isNotEmpty() }
        for (label in labels) {
            val bytes = label.toByteArray(StandardCharsets.UTF_8)
            out.write(bytes.size and 0xFF)
            out.write(bytes)
        }
        out.write(0x00)
        out.write((qType ushr 8) and 0xFF)
        out.write(qType and 0xFF)
        out.write(if (unicastResponse) 0x80 else 0x00)
        out.write(0x01)
        return out.toByteArray()
    }

    private fun parseDnsPacket(data: ByteArray, len: Int): DnsParsed {
        if (len < 12) return DnsParsed()
        val qdCount = readU16(data, 4)
        val anCount = readU16(data, 6)
        val nsCount = readU16(data, 8)
        val arCount = readU16(data, 10)

        var pos = 12
        repeat(qdCount) {
            pos = skipDnsName(data, len, pos)
            if (pos < 0 || pos + 4 > len) return DnsParsed()
            pos += 4
        }

        val ptrs = mutableListOf<String>()
        var friendly = ""
        var model = ""
        val totalRr = anCount + nsCount + arCount

        repeat(totalRr) {
            pos = skipDnsName(data, len, pos)
            if (pos < 0 || pos + 10 > len) return DnsParsed(ptrs, friendly, model)
            val type = readU16(data, pos)
            val rdLen = readU16(data, pos + 8)
            val rdataStart = pos + 10
            val rdataEnd = rdataStart + rdLen
            if (rdataEnd > len) return DnsParsed(ptrs, friendly, model)

            when (type) {
                12 -> {
                    val name = readDnsName(data, len, rdataStart)
                    if (name.isNotBlank()) ptrs.add(name)
                }
                16 -> {
                    var tp = rdataStart
                    while (tp < rdataEnd) {
                        val tl = data[tp].toInt() and 0xFF
                        tp++
                        if (tl == 0 || tp + tl > rdataEnd) break
                        val kv = String(data, tp, tl, StandardCharsets.UTF_8)
                        tp += tl
                        val eq = kv.indexOf('=')
                        if (eq > 0) {
                            val k = kv.substring(0, eq).lowercase(Locale.US)
                            val v = kv.substring(eq + 1).trim()
                            if (v.isNotBlank()) {
                                if (friendly.isBlank() && (k == "fn" || k == "name")) friendly = v
                                if (model.isBlank() && (k == "md" || k == "model" || k == "ty")) model = v
                            }
                        }
                    }
                }
                33 -> {
                    if (rdLen > 6) {
                        val target = readDnsName(data, len, rdataStart + 6)
                        if (target.isNotBlank()) ptrs.add(target)
                    }
                }
            }
            pos = rdataEnd
        }
        return DnsParsed(ptrs, friendly, model)
    }

    private fun readU16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)

    private fun skipDnsName(data: ByteArray, len: Int, start: Int): Int {
        var pos = start
        var steps = 0
        while (pos < len && steps < 64) {
            val l = data[pos].toInt() and 0xFF
            if (l == 0) return pos + 1
            if ((l and 0xC0) == 0xC0) return if (pos + 2 <= len) pos + 2 else -1
            pos += 1 + l
            steps++
        }
        return -1
    }

    private fun readDnsName(data: ByteArray, len: Int, start: Int): String {
        var pos = start
        var jumps = 0
        val sb = StringBuilder()
        while (pos < len && jumps < 16) {
            val l = data[pos].toInt() and 0xFF
            if (l == 0) break
            if ((l and 0xC0) == 0xC0) {
                if (pos + 1 >= len) break
                val ptr = ((l and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF)
                if (ptr >= len) break
                pos = ptr
                jumps++
                continue
            }
            if ((l and 0xC0) != 0) break
            pos++
            if (pos + l > len) break
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(data, pos, l, StandardCharsets.UTF_8))
            pos += l
        }
        return sb.toString()
    }

    private fun cleanMdnsInstance(raw: String): String {
        val cut = raw.substringBefore("._").trim().replace(raopMacPrefixRegex, "")
        return cleanHostName(cut)
    }

    fun cleanHostName(raw: String): String {
        var name = raw.trim().trimEnd('.')
        val suffixes = listOf(".home.arpa", ".localdomain", ".local", ".lan", ".home", ".hgw", ".router")
        for (s in suffixes) {
            if (name.endsWith(s, ignoreCase = true)) {
                name = name.dropLast(s.length)
            }
        }
        val low = name.lowercase(Locale.US)
        if (name.length < 2 || ipv4Regex.matches(name)) return ""
        if (low.contains("in-addr") || low.startsWith("_")) return ""
        if (low in setOf("unknown", "localhost", "null", "none", "*")) return ""
        return name.take(48)
    }

    private fun extractXmlTag(xml: String, tag: String): String {
        val match = Regex(
            """<(?:\w+:)?$tag\b[^>]*>(.*?)</(?:\w+:)?$tag>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).find(xml) ?: return ""
        return cleanXmlValue(match.groupValues[1])
    }

    private fun cleanXmlValue(raw: String): String = raw
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .take(52)

    private fun classifyDevice(
        name: String,
        manufacturer: String,
        server: String,
        wwwAuth: String,
        openPorts: Set<Int>
    ): String {
        val blob = "$name $manufacturer $server $wwwAuth".lowercase(Locale.US)
        return when {
            62078 in openPorts || blob.contains("iphone") || blob.contains("ipad") -> "آيفون / iPad"
            blob.contains("macbook") || blob.contains("imac") -> "جهاز Mac"
            blob.contains("playstation") || blob.contains("ps4") || blob.contains("ps5") || blob.contains("xbox") -> "جهاز ألعاب"
            8008 in openPorts || 8009 in openPorts || blob.contains("chromecast") ||
                (blob.contains("samsung") && blob.contains("tv")) || blob.contains("webos") ||
                blob.contains("bravia") || blob.contains("smart tv") || blob.contains("android tv") -> "تلفاز ذكي"
            9100 in openPorts || blob.contains("printer") || blob.contains("deskjet") ||
                blob.contains("laserjet") || blob.contains("epson") || blob.contains("canon") -> "طابعة شبكية"
            554 in openPorts || blob.contains("camera") || blob.contains("hikvision") ||
                blob.contains("dahua") || blob.contains("ipcam") || blob.contains("nvr") || blob.contains("dvr") -> "كاميرا مراقبة"
            445 in openPorts || 139 in openPorts || blob.contains("desktop-") ||
                blob.contains("laptop-") || blob.contains("windows") -> "كمبيوتر Windows"
            blob.contains("redmi") || blob.contains("xiaomi") || blob.contains("realme") ||
                blob.contains("oppo") || blob.contains("samsung") || blob.contains("galaxy") ||
                blob.contains("vivo") || blob.contains("huawei") || blob.contains("honor") ||
                blob.contains("android") || 5555 in openPorts -> "هاتف أندرويد"
            53 in openPorts || blob.contains("router") || blob.contains("gateway") ||
                blob.contains("zte") || blob.contains("h188a") || blob.contains("dg8045") ||
                blob.contains("hg630") || blob.contains("hg633") || blob.contains("vn020") ||
                blob.contains("archer") || blob.contains("tp-link") || blob.contains("d-link") ||
                blob.contains("mikrotik") -> "راوتر / مقوّي"
            22 in openPorts -> "سيرفر / Linux"
            else -> "جهاز متصل"
        }
    }
}
