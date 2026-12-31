package com.ahmed.routerpro.net

import android.content.Context
import android.net.wifi.WifiManager
import com.ahmed.routerpro.model.ConnectedDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object DeviceNameResolver {

    private data class ResolvedInfo(
        val name: String,
        val priority: Int
    )

    // أولويات اختيار الاسم (الأعلى يكسب)
    private const val PRIO_FRIENDLY = 5   // Google Cast / Samsung / Roku / UPnP / mDNS TXT fn=
    private const val PRIO_HOST = 4       // mDNS / Router DNS PTR / NetBIOS
    private const val PRIO_TITLE = 3      // عنوان صفحة HTTP المحلية
    private const val PRIO_VENDOR = 2     // اسم الشركة المصنّعة من MAC
    private const val PRIO_PORT = 1       // تخمين نوع الجهاز من المنافذ المفتوحة

    private val mdnsServices = listOf(
        "_googlecast._tcp.local",
        "_airplay._tcp.local",
        "_androidtvremote2._tcp.local",
        "_device-info._tcp.local",
        "_ipp._tcp.local",
        "_printer._tcp.local",
        "_hap._tcp.local",
        "_smb._tcp.local",
        "_workstation._tcp.local"
    )

    private val ignoredNetbios = setOf(
        "WORKGROUP", "MSHOME", "__MSBROWSE__", "LOCALHOST", "*"
    )

    suspend fun enrichDevices(
        context: Context,
        devices: List<ConnectedDevice>,
        gatewayIp: String,
        nicknames: Map<String, String> = emptyMap(),
        knownIds: Set<String> = emptySet(),
        onProgress: (Float) -> Unit = {}
    ): List<ConnectedDevice> = withContext(Dispatchers.IO) {
        if (devices.isEmpty()) {
            onProgress(1f)
            return@withContext devices
        }

        val nameMap = ConcurrentHashMap<String, ResolvedInfo>()
        val macMap = ConcurrentHashMap<String, String>()

        val lock = runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.createMulticastLock("router_pro_mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        try {
            // 1) بث عام mDNS + SSDP UPnP مرة واحدة للشبكة كلها (سريع جداً)
            coroutineScope {
                val mdnsJob = async { runMdnsBroadcastDiscovery(nameMap) }
                val ssdpJob = async { runSsdpDiscovery(nameMap) }
                mdnsJob.await()
                ssdpJob.await()
            }
            onProgress(0.35f)

            // 2) فحص كل جهاز على حدة (على دفعات لتفادي الضغط على الشبكة)
            val targets = devices.filter { !it.isRouter }
            var done = 0
            targets.chunked(5).forEach { chunk ->
                coroutineScope {
                    chunk.map { dev ->
                        async {
                            resolveSingleDevice(dev, gatewayIp, nameMap, macMap)
                        }
                    }.awaitAll()
                }
                done += chunk.size
                val ratio = if (targets.isNotEmpty()) done.toFloat() / targets.size else 1f
                onProgress(0.35f + ratio * 0.65f)
            }
        } finally {
            runCatching { if (lock?.isHeld == true) lock.release() }
        }

        onProgress(1f)
        return@withContext devices.map { dev ->
            if (dev.isRouter) return@map dev

            val foundMac = dev.mac.ifBlank { macMap[dev.ip].orEmpty() }
            val existingIsRealName = isMeaningfulName(dev.hostName, dev.ip)

            val best = nameMap[dev.ip]?.name
            val resolvedName = when {
                !best.isNullOrBlank() && (!existingIsRealName || (nameMap[dev.ip]?.priority ?: 0) >= PRIO_HOST) -> best
                existingIsRealName -> dev.hostName
                foundMac.isNotBlank() && isRandomizedMac(foundMac) -> "هاتف / جهاز (MAC خاص)"
                else -> "جهاز غير معروف"
            }

            dev.copy(
                hostName = resolvedName,
                mac = foundMac,
                nickname = dev.nickname.ifBlank { nicknames[foundMac].orEmpty() },
                isKnown = dev.isKnown || (foundMac.isNotBlank() && knownIds.contains(foundMac))
            )
        }
    }

    private fun resolveSingleDevice(
        dev: ConnectedDevice,
        gatewayIp: String,
        nameMap: ConcurrentHashMap<String, ResolvedInfo>,
        macMap: ConcurrentHashMap<String, String>
    ) {
        val ip = dev.ip

        // أ) سؤال الراوتر نفسه عبر DNS PTR (port 53)
        queryPtrDns(gatewayIp, 53, ip, nameMap, PRIO_HOST)

        // ب) سؤال الجهاز نفسه عبر mDNS Unicast PTR (port 5353)
        queryPtrDns(ip, 5353, ip, nameMap, PRIO_HOST)

        // ج) NetBIOS (كمبيوترات Windows، لابتوبات، سيرفرات، بعض الشاشات + MAC الحقيقي)
        val (nbName, nbMac) = queryNetBios(ip)
        if (!nbMac.isNullOrBlank() && dev.mac.isBlank()) {
            macMap[ip] = nbMac
        }
        if (!nbName.isNullOrBlank()) {
            putCandidate(nameMap, ip, nbName, PRIO_HOST)
        }

        // د) الاسم العكسي من أندرويد (Reverse DNS)
        runCatching {
            val canon = InetAddress.getByName(ip).canonicalHostName
            val cleaned = cleanHostName(canon, ip)
            if (!cleaned.isNullOrBlank()) {
                putCandidate(nameMap, ip, cleaned, PRIO_HOST)
            }
        }

        // هـ) الشركة المصنعة من الـ MAC (لو مش عشوائي)
        val effectiveMac = dev.mac.ifBlank { macMap[ip].orEmpty() }
        if (effectiveMac.isNotBlank()) {
            vendorFromMac(effectiveMac)?.let { vendor ->
                putCandidate(nameMap, ip, vendor, PRIO_VENDOR)
            }
        }

        // و) فحص نقاط معلومات الشاشات الذكية والراوترات الفرعية (لو لسه مفيش اسم عالي الأولوية)
        if ((nameMap[ip]?.priority ?: 0) < PRIO_FRIENDLY) {
            probeSmartEndpoints(ip)?.let { (n, prio) ->
                putCandidate(nameMap, ip, n, prio)
            }
        }

        // ز) تخمين نوع الجهاز من المنافذ المفتوحة كخيار أخير مفيد
        if ((nameMap[ip]?.priority ?: 0) < PRIO_VENDOR) {
            probeDeviceTypeByPorts(ip)?.let { label ->
                putCandidate(nameMap, ip, label, PRIO_PORT)
            }
        }
    }

    private fun putCandidate(
        map: ConcurrentHashMap<String, ResolvedInfo>,
        ip: String,
        rawName: String,
        priority: Int
    ) {
        val name = rawName.trim().take(42)
        if (!isMeaningfulName(name, ip)) return
        map.compute(ip) { _, current ->
            if (current == null || priority > current.priority) {
                ResolvedInfo(name, priority)
            } else {
                current
            }
        }
    }

    private fun isMeaningfulName(name: String, ip: String): Boolean {
        val n = name.trim()
        if (n.length < 2) return false
        if (n == ip) return false
        val low = n.lowercase(Locale.US)
        return low !in setOf(
            "جهاز متصل", "جهاز غير معروف", "unknown", "localhost",
            "local", "in-addr.arpa", "login", "index", "home",
            "404", "403", "error", "redirect", "document", "untitled"
        ) && !low.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))
    }

    private fun cleanHostName(raw: String?, ip: String): String? {
        if (raw.isNullOrBlank()) return null
        val c = raw.trim()
            .trimEnd('.')
            .removeSuffix(".local")
            .removeSuffix(".home")
            .removeSuffix(".lan")
            .removeSuffix(".localdomain")
            .trim()
        return if (isMeaningfulName(c, ip)) c else null
    }

    private fun runMdnsBroadcastDiscovery(nameMap: ConcurrentHashMap<String, ResolvedInfo>) {
        runCatching {
            val socket = MulticastSocket().apply { soTimeout = 350 }
            val group = InetAddress.getByName("224.0.0.251")
            try {
                for (svc in mdnsServices) {
                    val query = buildDnsQuery(svc, qType = 12, recursionDesired = false, unicastFlag = true)
                    socket.send(DatagramPacket(query, query.size, group, 5353))
                }
                val buf = ByteArray(2048)
                val deadline = System.currentTimeMillis() + 1400L
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                        val senderIp = packet.address?.hostAddress
                        parseDnsPacket(buf, packet.length, senderIp, nameMap, PRIO_FRIENDLY)
                    } catch (_: Exception) {
                        // انتهاء مهلة الاستقبال
                    }
                }
            } finally {
                runCatching { socket.close() }
            }
        }
    }

    private fun queryPtrDns(
        serverIp: String,
        port: Int,
        targetIp: String,
        nameMap: ConcurrentHashMap<String, ResolvedInfo>,
        priority: Int
    ) {
        val parts = targetIp.split(".")
        if (parts.size != 4) return
        val ptrName = "${parts[3]}.${parts[2]}.${parts[1]}.${parts[0]}.in-addr.arpa"

        runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = 450
                val query = buildDnsQuery(
                    name = ptrName,
                    qType = 12,
                    recursionDesired = (port == 53),
                    unicastFlag = (port == 5353)
                )
                val dest = InetAddress.getByName(serverIp)
                socket.send(DatagramPacket(query, query.size, dest, port))

                val buf = ByteArray(1536)
                val resp = DatagramPacket(buf, buf.size)
                socket.receive(resp)
                parseDnsPacket(buf, resp.length, targetIp, nameMap, priority)
            }
        }
    }

    private fun buildDnsQuery(
        name: String,
        qType: Int,
        recursionDesired: Boolean,
        unicastFlag: Boolean
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(if (recursionDesired) 0x12 else 0x00)
        out.write(if (recursionDesired) 0x34 else 0x00)
        out.write(if (recursionDesired) 0x01 else 0x00)
        out.write(0x00)
        out.write(0x00); out.write(0x01) // QDCOUNT = 1
        out.write(0x00); out.write(0x00) // ANCOUNT
        out.write(0x00); out.write(0x00) // NSCOUNT
        out.write(0x00); out.write(0x00) // ARCOUNT
        for (label in name.split(".")) {
            val bytes = label.toByteArray(Charsets.UTF_8)
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0x00)
        out.write((qType shr 8) and 0xFF)
        out.write(qType and 0xFF)
        out.write(if (unicastFlag) 0x80 else 0x00)
        out.write(0x01) // IN class
        return out.toByteArray()
    }

    private fun parseDnsPacket(
        buf: ByteArray,
        length: Int,
        senderIp: String?,
        nameMap: ConcurrentHashMap<String, ResolvedInfo>,
        defaultPriority: Int
    ) {
        if (length < 12) return
        val qdCount = u16(buf, 4)
        val totalRr = u16(buf, 6) + u16(buf, 8) + u16(buf, 10)
        var pos = 12

        repeat(qdCount) {
            if (pos >= length) return
            val (_, next) = readDnsName(buf, length, pos)
            pos = next + 4
        }

        val aRecordIps = mutableListOf<String>()
        val hostNamesFound = mutableListOf<String>()
        var friendlyFromTxt: String? = null
        var instanceFromPtr: String? = null

        repeat(totalRr) {
            if (pos >= length) return
            val (rrName, afterName) = readDnsName(buf, length, pos)
            if (afterName + 10 > length) return
            val type = u16(buf, afterName)
            val rdLen = u16(buf, afterName + 8)
            val rdata = afterName + 10
            if (rdata + rdLen > length) return

            when (type) {
                1 -> { // A record
                    if (rdLen == 4) {
                        val ip = "${buf[rdata].toInt() and 0xFF}.${buf[rdata + 1].toInt() and 0xFF}.${buf[rdata + 2].toInt() and 0xFF}.${buf[rdata + 3].toInt() and 0xFF}"
                        aRecordIps.add(ip)
                        cleanHostName(rrName, ip)?.let { host ->
                            hostNamesFound.add(host)
                            putCandidate(nameMap, ip, host, PRIO_HOST)
                        }
                    }
                }
                12 -> { // PTR record
                    val (target, _) = readDnsName(buf, length, rdata)
                    if (rrName.lowercase(Locale.US).endsWith(".in-addr.arpa")) {
                        val rev = rrName.removeSuffix(".in-addr.arpa").removeSuffix(".IN-ADDR.ARPA")
                        val octets = rev.split(".")
                        if (octets.size == 4) {
                            val ip = octets.reversed().joinToString(".")
                            cleanHostName(target, ip)?.let { putCandidate(nameMap, ip, it, PRIO_HOST) }
                        }
                    } else if (target.contains("._")) {
                        val instance = target.substringBefore("._").trim()
                        if (instance.length >= 2 && !instance.startsWith("_")) {
                            instanceFromPtr = instance
                        }
                    }
                }
                16 -> { // TXT record
                    var tPos = rdata
                    while (tPos < rdata + rdLen) {
                        val sLen = buf[tPos].toInt() and 0xFF
                        tPos++
                        if (sLen <= 0 || tPos + sLen > rdata + rdLen) break
                        val kv = String(buf, tPos, sLen, Charsets.UTF_8)
                        tPos += sLen
                        when {
                            kv.startsWith("fn=", ignoreCase = true) -> friendlyFromTxt = kv.substring(3).trim()
                            kv.startsWith("ty=", ignoreCase = true) && friendlyFromTxt.isNullOrBlank() -> friendlyFromTxt = kv.substring(3).trim()
                            kv.startsWith("md=", ignoreCase = true) && friendlyFromTxt.isNullOrBlank() -> friendlyFromTxt = kv.substring(3).trim()
                        }
                    }
                }
                33 -> { // SRV record
                    if (rdLen > 6 && rrName.contains("._")) {
                        val instance = rrName.substringBefore("._").trim()
                        if (instance.length >= 2 && !instance.startsWith("_") && instanceFromPtr.isNullOrBlank()) {
                            instanceFromPtr = instance
                        }
                    }
                }
            }
            pos = rdata + rdLen
        }

        val targetIps = if (aRecordIps.isNotEmpty()) aRecordIps else listOfNotNull(senderIp)
        for (ip in targetIps) {
            if (!friendlyFromTxt.isNullOrBlank()) {
                putCandidate(nameMap, ip, friendlyFromTxt!!, PRIO_FRIENDLY)
            } else if (!instanceFromPtr.isNullOrBlank()) {
                putCandidate(nameMap, ip, instanceFromPtr!!, defaultPriority)
            } else if (hostNamesFound.isNotEmpty()) {
                putCandidate(nameMap, ip, hostNamesFound.first(), PRIO_HOST)
            }
        }
    }

    private fun readDnsName(buf: ByteArray, length: Int, start: Int): Pair<String, Int> {
        val labels = mutableListOf<String>()
        var offset = start
        var endOffset = -1
        var jumped = false
        var steps = 0
        while (offset < length && steps++ < 64) {
            val len = buf[offset].toInt() and 0xFF
            if (len == 0) {
                if (!jumped) endOffset = offset + 1
                break
            }
            if ((len and 0xC0) == 0xC0) {
                if (offset + 1 >= length) break
                val ptr = ((len and 0x3F) shl 8) or (buf[offset + 1].toInt() and 0xFF)
                if (!jumped) endOffset = offset + 2
                offset = ptr
                jumped = true
            } else {
                if (offset + 1 + len > length) break
                labels.add(String(buf, offset + 1, len, Charsets.UTF_8))
                offset += 1 + len
            }
        }
        return labels.joinToString(".") to (if (endOffset >= 0) endOffset else offset)
    }

    private fun u16(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)

    private fun queryNetBios(ip: String): Pair<String?, String?> {
        return runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = 420
                val packet = ByteArray(50)
                packet[0] = 0x82.toByte(); packet[1] = 0x28.toByte()
                packet[4] = 0x00; packet[5] = 0x01
                packet[12] = 0x20
                // ترميز '*' متبوعاً بأصفار وفق RFC 1002
                packet[13] = 'C'.code.toByte()
                packet[14] = 'K'.code.toByte()
                for (i in 15..44) packet[i] = 'A'.code.toByte()
                packet[45] = 0x00
                packet[46] = 0x00; packet[47] = 0x21 // NBSTAT
                packet[48] = 0x00; packet[49] = 0x01 // IN

                val dest = InetAddress.getByName(ip)
                socket.send(DatagramPacket(packet, packet.size, dest, 137))

                val buf = ByteArray(1024)
                val resp = DatagramPacket(buf, buf.size)
                socket.receive(resp)
                val len = resp.length
                if (len < 57) return@runCatching null to null

                var idx = 12
                if ((buf[idx].toInt() and 0xC0) == 0xC0) {
                    idx += 2
                } else {
                    while (idx < len && buf[idx] != 0.toByte()) idx++
                    idx++
                }
                if (idx + 11 > len) return@runCatching null to null
                idx += 10 // type(2) + class(2) + ttl(4) + rdLen(2)

                val numNames = buf[idx].toInt() and 0xFF
                idx++
                var bestName: String? = null
                repeat(numNames) {
                    if (idx + 18 > len) return@repeat
                    val raw = String(buf, idx, 15, Charsets.US_ASCII).trim()
                    val suffix = buf[idx + 15].toInt() and 0xFF
                    val flags = u16(buf, idx + 16)
                    val isGroup = (flags and 0x8000) != 0
                    idx += 18

                    if (!isGroup && raw.length >= 2 && raw.uppercase(Locale.US) !in ignoredNetbios) {
                        if (suffix == 0x00 || suffix == 0x20 || bestName == null) {
                            bestName = raw
                        }
                    }
                }

                var mac: String? = null
                if (idx + 6 <= len) {
                    val m = (0..5).joinToString(":") {
                        String.format(Locale.US, "%02X", buf[idx + it].toInt() and 0xFF)
                    }
                    if (m != "00:00:00:00:00:00") mac = m
                }
                bestName to mac
            }
        }.getOrDefault(null to null)
    }

    private fun runSsdpDiscovery(nameMap: ConcurrentHashMap<String, ResolvedInfo>) {
        val locations = mutableMapOf<String, String>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = 380
                val msg = (
                    "M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:1900\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "MX: 2\r\n" +
                        "ST: upnp:rootdevice\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                val dest = InetAddress.getByName("239.255.255.250")
                socket.send(DatagramPacket(msg, msg.size, dest, 1900))

                val buf = ByteArray(2048)
                val locRegex = Regex("(?im)^location:\\s*(http://\\S+)")
                val deadline = System.currentTimeMillis() + 1300L
                while (System.currentTimeMillis() < deadline) {
                    val resp = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(resp)
                        val ip = resp.address?.hostAddress ?: continue
                        if (!locations.containsKey(ip)) {
                            val text = String(buf, 0, resp.length, Charsets.UTF_8)
                            locRegex.find(text)?.groupValues?.getOrNull(1)?.trim()?.let { loc ->
                                locations[ip] = loc
                            }
                        }
                    } catch (_: Exception) {
                        // تجاهل مهلة الحزمة
                    }
                }
            }
        }

        for ((ip, urlStr) in locations) {
            val xml = fetchLocalText(urlStr, timeoutMs = 900) ?: continue
            val friendly = extractTag(xml, "friendlyName")
            val model = extractTag(xml, "modelName")
            val candidate = when {
                !friendly.isNullOrBlank() && friendly.length >= 2 -> friendly
                !model.isNullOrBlank() && model.length >= 2 -> model
                else -> null
            }
            if (candidate != null) {
                putCandidate(nameMap, ip, candidate, PRIO_FRIENDLY)
            }
        }
    }

    private fun probeSmartEndpoints(ip: String): Pair<String, Int>? {
        // Chromecast / Google TV / Android TV
        fetchLocalText("http://$ip:8008/setup/eureka_info", 550)?.let { body ->
            runCatching {
                val name = JSONObject(body).optString("name", "").trim()
                if (name.length >= 2) return name to PRIO_FRIENDLY
            }
        }
        // Samsung Smart TV (Tizen)
        fetchLocalText("http://$ip:8001/api/v2/", 550)?.let { body ->
            runCatching {
                val root = JSONObject(body)
                val dev = root.optJSONObject("device")
                val name = (dev?.optString("name") ?: root.optString("name")).trim()
                if (name.length >= 2) return name to PRIO_FRIENDLY
            }
        }
        // Roku TV
        fetchLocalText("http://$ip:8060/query/device-info", 500)?.let { xml ->
            val name = extractTag(xml, "friendly-device-name") ?: extractTag(xml, "model-name")
            if (!name.isNullOrBlank()) return name to PRIO_FRIENDLY
        }
        // عنوان صفحة ويب محلية (كاميرات، مقويات شبكة، راوترات فرعية)
        fetchLocalText("http://$ip/", 550)?.let { html ->
            val title = extractTag(html, "title")
            if (!title.isNullOrBlank() && isMeaningfulName(title, ip)) {
                return title to PRIO_TITLE
            }
        }
        return null
    }

    private fun probeDeviceTypeByPorts(ip: String): String? {
        val checks = listOf(
            62078 to "جهاز Apple (iPhone / iPad)",
            8008 to "شاشة ذكية / Chromecast",
            8001 to "تلفزيون Samsung Smart",
            8060 to "تلفزيون Roku",
            5555 to "جهاز Android TV / أندرويد",
            9100 to "طابعة شبكة (Printer)",
            631 to "طابعة شبكة (IPP)",
            445 to "كمبيوتر / لابتوب Windows",
            3389 to "كمبيوتر Windows",
            554 to "كاميرا مراقبة / DVR"
        )
        for ((port, label) in checks) {
            if (isPortOpen(ip, port, 280)) return label
        }
        return null
    }

    private fun isPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }

    private fun fetchLocalText(urlStr: String, timeoutMs: Int): String? {
        return runCatching {
            val url = URL(urlStr)
            if (!RouterDetector.isPrivateHost(url.host)) return null
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "GET"
                instanceFollowRedirects = true
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().take(12000) }
                } else null
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun extractTag(xml: String, tag: String): String? {
        val rx = Regex("<$tag[^>]*>(.*?)</$tag>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        return rx.find(xml)?.groupValues?.getOrNull(1)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    private fun isRandomizedMac(mac: String): Boolean {
        val hex = mac.filter { it.isLetterOrDigit() }.uppercase(Locale.US)
        if (hex.length < 2) return false
        return hex[1] in setOf('2', '6', 'A', 'E')
    }

    private fun vendorFromMac(mac: String): String? {
        val clean = mac.filter { it.isLetterOrDigit() }.uppercase(Locale.US)
        if (clean.length < 6 || isRandomizedMac(mac)) return null
        return ouiMap[clean.substring(0, 6)]
    }

    private val ouiMap = mapOf(
        "001B63" to "جهاز Apple", "A483E7" to "جهاز Apple", "F0DCE2" to "جهاز Apple", "BC926B" to "جهاز Apple",
        "0012FB" to "جهاز Samsung", "3423BA" to "جهاز Samsung", "8C7712" to "جهاز Samsung", "E458B8" to "جهاز Samsung",
        "286C07" to "هاتف Xiaomi", "640980" to "هاتف Xiaomi", "742344" to "هاتف Xiaomi", "F8A45F" to "هاتف Xiaomi",
        "001E10" to "جهاز Huawei", "283152" to "جهاز Huawei", "4846FB" to "جهاز Huawei", "70723C" to "جهاز Huawei",
        "C40BCB" to "هاتف Oppo / Realme", "A43D78" to "هاتف Oppo", "4813F3" to "هاتف Vivo",
        "001D0F" to "راوتر / مقوي TP-Link", "50C7BF" to "جهاز TP-Link", "C025E9" to "جهاز TP-Link",
        "001E8C" to "جهاز ASUS", "B42E99" to "كمبيوتر Gigabyte", "3CA9F4" to "لابتوب / Intel",
        "D43D7E" to "كمبيوتر / لابتوب", "18C04D" to "كمبيوتر / لابتوب", "001A73" to "تلفزيون LG",
        "A823FE" to "تلفزيون LG", "0013A9" to "جهاز Sony", "F8461C" to "PlayStation / Sony",
        "10C37B" to "كمبيوتر ASUS", "5C514F" to "لابتوب Intel", "240AC4" to "جهاز ذكي ESP",
        "84F3EB" to "جهاز ذكي ESP", "001788" to "Philips Hue", "44650D" to "Amazon Echo",
        "F4F5D8" to "Google Nest / Cast", "A47733" to "Google Cast", "00166C" to "جهاز Samsung",
        "B827EB" to "Raspberry Pi", "DCA632" to "Raspberry Pi", "001132" to "Synology NAS"
    )
}
