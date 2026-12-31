package com.ahmed.routerpro.net

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.ahmed.routerpro.model.ConnectedDevice
import com.ahmed.routerpro.model.DnsPreset
import com.ahmed.routerpro.model.DslDiagnosis
import com.ahmed.routerpro.model.DslStats
import com.ahmed.routerpro.model.PingResult
import com.ahmed.routerpro.model.PingTarget
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

object NetworkTools {

    val defaultDnsPresets = listOf(
        DnsPreset(
            name = "Cloudflare السريع",
            description = "استجابة سريعة وتصفح مستقر يومياً",
            primary = "1.1.1.1",
            secondary = "1.0.0.1",
            category = "سرعة"
        ),
        DnsPreset(
            name = "Cloudflare العائلي",
            description = "حجب المواقع الإباحية والضارة تلقائياً",
            primary = "1.1.1.3",
            secondary = "1.0.0.3",
            category = "عائلي"
        ),
        DnsPreset(
            name = "AdGuard حجب إعلانات",
            description = "تقليل الإعلانات والنوافذ المزعجة على الشبكة",
            primary = "94.140.14.14",
            secondary = "94.140.15.15",
            category = "إعلانات"
        ),
        DnsPreset(
            name = "AdGuard عائلي + إعلانات",
            description = "حجب الإعلانات والمحتوى الإباحي معاً",
            primary = "94.140.14.15",
            secondary = "94.140.15.16",
            category = "عائلي"
        ),
        DnsPreset(
            name = "Google DNS",
            description = "خيار موثوق ومناسب للألعاب والبث",
            primary = "8.8.8.8",
            secondary = "8.8.4.4",
            category = "ألعاب"
        ),
        DnsPreset(
            name = "Quad9 الحماية",
            description = "حظر المواقع المصابة والروابط الخبيثة",
            primary = "9.9.9.9",
            secondary = "149.112.112.112",
            category = "أمان"
        )
    )

    fun defaultPingTargets(gatewayIp: String) = listOf(
        PingTarget("الراوتر المحلي", "ثبات الواي فاي الداخلي", gatewayIp),
        PingTarget("Cloudflare", "فحص استجابة سريع", "1.1.1.1"),
        PingTarget("Google DNS", "قياس استقرار الإنترنت", "8.8.8.8"),
        PingTarget("سيرفر أوروبا", "مقياس تقريبي لألعاب أوروبا", "dynamodb.eu-central-1.amazonaws.com"),
        PingTarget("الشرق الأوسط", "مقياس تقريبي لسيرفرات المنطقة", "dynamodb.me-south-1.amazonaws.com")
    )

    private fun readArpTableSafely(): Map<String, String> {
        val map = mutableMapOf<String, String>()
        runCatching {
            val file = File("/proc/net/arp")
            if (file.canRead()) {
                file.readLines().drop(1).forEach { line ->
                    val cols = line.trim().split(Regex("\\s+"))
                    if (cols.size >= 4 && cols[3] != "00:00:00:00:00:00") {
                        map[cols[0]] = cols[3].uppercase(Locale.US)
                    }
                }
            }
        }
        return map
    }

    /**
     * النسخة المتوافقة مع MainActivity الحالي بدون أي تعديل فيه.
     */
    suspend fun scanLanDevices(
        gatewayIp: String,
        nicknames: Map<String, String>,
        knownIds: Set<String>,
        onProgress: (Float) -> Unit
    ): List<ConnectedDevice> = scanLanDevicesInternal(
        context = null,
        gatewayIp = gatewayIp,
        nicknames = nicknames,
        knownIds = knownIds,
        onProgress = onProgress
    )

    /**
     * نسخة إضافية تقبل Context لتفعيل MulticastLock على كل الهواتف عند استدعائها لاحقاً.
     */
    suspend fun scanLanDevices(
        context: Context,
        gatewayIp: String,
        nicknames: Map<String, String>,
        knownIds: Set<String>,
        onProgress: (Float) -> Unit
    ): List<ConnectedDevice> {
        UniversalDeviceResolver.bindContext(context)
        return scanLanDevicesInternal(
            context = context,
            gatewayIp = gatewayIp,
            nicknames = nicknames,
            knownIds = knownIds,
            onProgress = onProgress
        )
    }

    private suspend fun scanLanDevicesInternal(
        context: Context?,
        gatewayIp: String,
        nicknames: Map<String, String>,
        knownIds: Set<String>,
        onProgress: (Float) -> Unit
    ): List<ConnectedDevice> = withContext(Dispatchers.IO) {
        val cleanGateway = gatewayIp.trim()
        val parts = cleanGateway.split(".")
        if (parts.size != 4) return@withContext emptyList()
        val prefix = "${parts[0]}.${parts[1]}.${parts[2]}."

        val arp = readArpTableSafely()
        val sem = Semaphore(40)
        val done = AtomicInteger(0)
        val probePorts = intArrayOf(80, 443, 62078, 5555, 445, 8008, 53)

        val aliveLatencies = ConcurrentHashMap<String, Int>()
        val canonicalHosts = ConcurrentHashMap<String, String>()

        val (ssdpMap, mdnsMap) = coroutineScope {
            val ssdpDeferred = async { UniversalDeviceResolver.discoverSsdpDevices(timeoutMs = 2400) }
            val mdnsDeferred = async { UniversalDeviceResolver.discoverMdnsBroadcast(context, timeoutMs = 2200) }

            (1..254).map { lastOctet ->
                async(Dispatchers.IO) {
                    val ip = "$prefix$lastOctet"
                    try {
                        sem.withPermit {
                            val start = System.currentTimeMillis()
                            var alive = false
                            if (ip == cleanGateway) {
                                alive = true
                            } else {
                                alive = runCatching {
                                    InetAddress.getByName(ip).isReachable(240)
                                }.getOrDefault(false)
                                if (!alive) {
                                    for (port in probePorts) {
                                        val ok = runCatching {
                                            Socket().use { s ->
                                                s.connect(InetSocketAddress(ip, port), 110)
                                            }
                                            true
                                        }.getOrDefault(false)
                                        if (ok) {
                                            alive = true
                                            break
                                        }
                                    }
                                }
                            }
                            if (alive) {
                                val latency = (System.currentTimeMillis() - start).toInt().coerceAtLeast(1)
                                aliveLatencies[ip] = latency
                                val host = runCatching {
                                    InetAddress.getByName(ip).canonicalHostName
                                }.getOrDefault(ip)
                                canonicalHosts[ip] = host
                            }
                        }
                    } finally {
                        onProgress((done.incrementAndGet() / 254f) * 0.78f)
                    }
                }
            }.awaitAll()

            ssdpDeferred.await() to mdnsDeferred.await()
        }

        // دمج الأجهزة اللي ردت على SSDP أو mDNS أو ARP حتى لو قافلة الـ Ping
        aliveLatencies.putIfAbsent(cleanGateway, 1)
        ssdpMap.keys.filter { it.startsWith(prefix) }.forEach { aliveLatencies.putIfAbsent(it, 15) }
        mdnsMap.keys.filter { it.startsWith(prefix) }.forEach { aliveLatencies.putIfAbsent(it, 15) }
        arp.keys.filter { it.startsWith(prefix) }.forEach { aliveLatencies.putIfAbsent(it, 20) }

        val aliveIps = aliveLatencies.keys.toList()
        onProgress(0.82f)

        val resolvedMap = UniversalDeviceResolver.resolveAll(
            context = context,
            ips = aliveIps,
            gatewayIp = cleanGateway,
            preloadedSsdp = ssdpMap,
            preloadedMdns = mdnsMap
        )

        val found = aliveIps.map { ip ->
            val info = resolvedMap[ip]
            val resolvedName = info?.bestName.orEmpty().trim()
            val canonicalRaw = canonicalHosts[ip].orEmpty()
            val rdnsFallback = if (canonicalRaw.isNotBlank() && canonicalRaw != ip) {
                UniversalDeviceResolver.cleanHostName(canonicalRaw)
            } else ""

            val finalHostName = when {
                resolvedName.isNotBlank() && resolvedName != ip && resolvedName != "جهاز متصل" -> resolvedName
                rdnsFallback.isNotBlank() -> rdnsFallback
                info?.manufacturer?.isNotBlank() == true -> info.manufacturer
                ip == cleanGateway -> "الراوتر الرئيسي"
                resolvedName.isNotBlank() && resolvedName != ip -> resolvedName
                else -> "جهاز متصل"
            }

            val mac = arp[ip].orEmpty()
            val key = mac.ifBlank { ip }
            ConnectedDevice(
                ip = ip,
                hostName = finalHostName,
                mac = mac,
                nickname = nicknames[key] ?: nicknames[ip].orEmpty(),
                isKnown = ip == cleanGateway || key in knownIds || ip in knownIds,
                isRouter = ip == cleanGateway,
                latencyMs = aliveLatencies[ip] ?: 1
            )
        }

        onProgress(1f)

        found.sortedWith(
            compareByDescending<ConnectedDevice> { it.isRouter }
                .thenBy { it.isKnown }
                .thenBy { it.ip.substringAfterLast(".").toIntOrNull() ?: 999 }
        )
    }

    suspend fun pingTarget(target: PingTarget): PingResult = withContext(Dispatchers.IO) {
        val icmpSamples = mutableListOf<Double>()
        var lossPct = 100
        runCatching {
            val proc = ProcessBuilder("/system/bin/ping", "-c", "4", "-W", "2", target.host)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor()
            Regex("time=([0-9.]+)\\s*ms").findAll(out).forEach { m ->
                m.groupValues[1].toDoubleOrNull()?.let { icmpSamples.add(it) }
            }
            val lossMatch = Regex("([0-9]+)% packet loss").find(out)
            if (lossMatch != null) {
                lossPct = lossMatch.groupValues[1].toIntOrNull() ?: lossPct
            } else if (icmpSamples.isNotEmpty()) {
                lossPct = ((4 - icmpSamples.size).coerceAtLeast(0) * 25)
            }
        }

        val samples = if (icmpSamples.isNotEmpty()) icmpSamples else tcpFallback(target.host).also {
            lossPct = ((4 - it.size).coerceAtLeast(0) * 25)
        }

        if (samples.isEmpty()) {
            return@withContext PingResult(target, 0, 0, 100, "لا يوجد رد", ok = false)
        }

        val avg = samples.average().roundToInt()
        val jitter = if (samples.size >= 2) {
            var sum = 0.0
            for (i in 1 until samples.size) sum += abs(samples[i] - samples[i - 1])
            (sum / (samples.size - 1)).roundToInt()
        } else 0

        val status = when {
            lossPct >= 50 -> "تقطيع شديد"
            avg <= 35 && jitter <= 10 -> "ممتاز للألعاب"
            avg <= 75 -> "جيد ومستقر"
            avg <= 120 -> "متوسط"
            else -> "مرتفع / تأخير"
        }
        PingResult(target, avg, jitter, lossPct, status, ok = true)
    }

    private fun tcpFallback(host: String): List<Double> {
        val ports = intArrayOf(443, 80, 53)
        val times = mutableListOf<Double>()
        repeat(4) {
            for (port in ports) {
                val ok = runCatching {
                    val t0 = System.nanoTime()
                    Socket().use { it.connect(InetSocketAddress(host, port), 1500) }
                    val ms = (System.nanoTime() - t0) / 1_000_000.0
                    times.add(ms)
                    true
                }.getOrDefault(false)
                if (ok) break
            }
        }
        return times
    }

    fun analyzeDsl(stats: DslStats): DslDiagnosis {
        if (stats.downRateKbps <= 0 && stats.downSnrDb <= 0.0) {
            return DslDiagnosis(
                qualityLabel = "بانتظار البيانات",
                summary = "أدخل قراءات الخط من صفحة الراوتر (DSL Info) للحصول على تشخيص فوري لحالة السلك الأرضي وأقصى سرعة.",
                healthScore = 0,
                recommendations = listOf("افتح تبويب الراوتر ثم بيانات الخط وانسخ القيم هنا."),
                isWarning = false
            )
        }

        var score = 100
        val tips = mutableListOf<String>()
        val actualMbps = stats.downRateKbps / 1000.0
        val maxMbps = stats.downMaxKbps / 1000.0

        when {
            stats.downSnrDb > 0 && stats.downSnrDb < 6.0 -> {
                score -= 40
                tips.add("التشويش (SNR) أقل من 6 dB — يوجد احتمال كبير لتقطيع متكرر. افحص السلك الخارجي والسبليتر.")
            }
            stats.downSnrDb in 6.0..10.0 -> {
                score -= 18
                tips.add("التشويش متوسط (حدّي). تأكد من خلو وصلات الهاتف من اللحامات القديمة.")
            }
            stats.downSnrDb > 15.0 -> {
                tips.add("ثبات التشويش ممتاز جداً.")
            }
        }

        when {
            stats.downAttnDb > 40.0 -> {
                score -= 28
                tips.add("فقد الإشارة (Attenuation) مرتفع جداً — قد تكون بعيداً عن الكابينة أو تحتاج سلك نحاس أصلي.")
            }
            stats.downAttnDb > 25.0 -> {
                score -= 10
                tips.add("فقد الإشارة متوسط ومقبول لمسافة متوسطة من الكابينة.")
            }
        }

        if (stats.packageMbps > 0 && actualMbps > 0) {
            val ratio = actualMbps / stats.packageMbps.toDouble()
            when {
                ratio < 0.70 -> {
                    score -= 20
                    tips.add("السرعة الواصلة (${format1(actualMbps)} ميجا) أقل من باقتك (${stats.packageMbps} ميجا).")
                }
                ratio >= 0.90 -> tips.add("تحصل على أغلب سرعة باقتك الحالية.")
            }
        }

        if (maxMbps > 0 && stats.packageMbps > 0 && maxMbps < stats.packageMbps) {
            tips.add("أقصى سرعة يتحملها الخط (${format1(maxMbps)} ميجا) أقل من الباقة الحالية، لذا الترقية لباقة أعلى لن تفيد قبل إصلاح الخط.")
        } else if (maxMbps > actualMbps + 8) {
            tips.add("خطك يتحمل نظرياً حتى ${format1(maxMbps)} ميجا — متاح ترقية الباقة لو احتجت.")
        }

        score = score.coerceIn(10, 100)
        val label = when {
            score >= 82 -> "ممتاز"
            score >= 62 -> "جيد"
            score >= 42 -> "متوسط يحتاج مراجعة"
            else -> "ضعيف / مشكلة بالسلك"
        }
        val summary = "السرعة الواصلة ${format1(actualMbps)} ميجا" +
            (if (maxMbps > 0) " • أقصى تحمّل ${format1(maxMbps)} ميجا" else "") +
            (if (stats.downSnrDb > 0) " • SNR ${format1(stats.downSnrDb)} dB" else "")

        return DslDiagnosis(label, summary, score, tips, isWarning = score < 62)
    }

    private fun format1(v: Double): String = String.format(Locale.US, "%.1f", v)

    private fun escapeWifiField(s: String): String =
        s.replace("\\", "\\\\")
            .replace(";", "\\;")
            .replace(",", "\\,")
            .replace(":", "\\:")

    fun generateWifiQrBitmap(
        ssid: String,
        password: String,
        hidden: Boolean,
        sizePx: Int = 520
    ): Bitmap? {
        if (ssid.isBlank()) return null
        val auth = if (password.isBlank()) "nopass" else "WPA"
        val payload = "WIFI:T:$auth;S:${escapeWifiField(ssid)};P:${escapeWifiField(password)};H:$hidden;;"
        return runCatching {
            val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            for (x in 0 until sizePx) {
                for (y in 0 until sizePx) {
                    bmp.setPixel(x, y, if (matrix[x, y]) Color.parseColor("#0B1220") else Color.WHITE)
                }
            }
            bmp
        }.getOrNull()
    }
}
