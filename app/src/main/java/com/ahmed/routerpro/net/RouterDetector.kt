package com.ahmed.routerpro.net

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.ahmed.routerpro.model.RouterBrand
import com.ahmed.routerpro.model.RouterInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object RouterDetector {

    private val fallbackGateways = listOf(
        "192.168.1.1",
        "192.168.0.1",
        "192.168.100.1",
        "192.168.2.1",
        "192.168.8.1"
    )

    fun isPrivateHost(host: String?): Boolean {
        val h = host?.trim() ?: return false
        if (h.startsWith("192.168.") || h.startsWith("10.")) return true
        val parts = h.split(".")
        if (parts.size == 4 && parts[0] == "172") {
            val second = parts[1].toIntOrNull() ?: return false
            return second in 16..31
        }
        return h == "localhost" || h == "127.0.0.1"
    }

    @Suppress("DEPRECATION")
    private fun findWifiNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val active = cm.activeNetwork
        if (active != null && cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            return active
        }
        return cm.allNetworks.firstOrNull { net ->
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    @Suppress("DEPRECATION")
    fun getGatewayIp(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wifiNet = findWifiNetwork(context) ?: cm?.activeNetwork
        val lp = if (wifiNet != null) cm?.getLinkProperties(wifiNet) else null
        lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress?.let {
            if (it.isNotBlank() && it != "0.0.0.0") return it
        }
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val gw = wm?.dhcpInfo?.gateway ?: 0
        if (gw != 0) {
            return "${gw and 0xFF}.${gw shr 8 and 0xFF}.${gw shr 16 and 0xFF}.${gw shr 24 and 0xFF}"
        }
        return "192.168.1.1"
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun buildLanClient(wifiNet: Network?): OkHttpClient {
        val trustLocalOnly = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustLocalOnly), SecureRandom())
        }
        val builder = OkHttpClient.Builder()
            .connectTimeout(5500, TimeUnit.MILLISECONDS)
            .readTimeout(5500, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .sslSocketFactory(sslContext.socketFactory, trustLocalOnly)
            // التحقق مقتصر على عناوين الشبكة المنزلية الخاصة فقط
            .hostnameVerifier { hostname, _ -> isPrivateHost(hostname) }

        if (wifiNet != null) {
            builder.socketFactory(wifiNet.socketFactory)
        }
        return builder.build()
    }

    suspend fun detectRouter(
        context: Context,
        customIp: String? = null,
        selectedModel: String = "كشف تلقائي"
    ): RouterInfo = withContext(Dispatchers.IO) {
        val wifiNet = findWifiNetwork(context)
        val primaryIp = customIp?.takeIf { it.isNotBlank() } ?: getGatewayIp(context)
        val candidateIps = buildList {
            add(primaryIp)
            fallbackGateways.forEach { if (it != primaryIp) add(it) }
        }
        val client = buildLanClient(wifiNet)

        for (ip in candidateIps) {
            if (!isPrivateHost(ip)) continue
            for (scheme in listOf("http", "https")) {
                val url = "$scheme://$ip/"
                val attempt = runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "Mozilla/5.0 (Android) RouterPro/2.0")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        val code = resp.code
                        if (code in 200..499) {
                            val body = resp.body?.string().orEmpty().take(16000)
                            val server = resp.header("Server").orEmpty()
                            val title = Regex(
                                "<title[^>]*>(.*?)</title>",
                                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
                            ).find(body)?.groupValues?.getOrNull(1)
                                ?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                            val probe = "$title $server $body $selectedModel".lowercase()
                            val (brand, detectedModel) = identifyModel(probe, title)
                            val finalModel = if (selectedModel != "كشف تلقائي" && selectedModel.isNotBlank()) {
                                selectedModel
                            } else detectedModel
                            RouterInfo(
                                gatewayIp = ip,
                                baseUrl = "$scheme://$ip",
                                protocol = scheme.uppercase(),
                                brand = brand,
                                modelName = finalModel,
                                pageTitle = title,
                                serverHeader = server,
                                isReachable = true,
                                ssidHint = "متصل عبر ${scheme.uppercase()}",
                                statusNote = if (code == 401 || code == 403) "يتطلب تسجيل دخول" else "متصل بنجاح"
                            )
                        } else null
                    }
                }.getOrNull()

                if (attempt != null) return@withContext attempt
            }
        }

        val fallbackBrand = brandFromSelection(selectedModel)
        return@withContext RouterInfo(
            gatewayIp = primaryIp,
            baseUrl = "http://$primaryIp",
            protocol = "HTTP",
            brand = fallbackBrand,
            modelName = if (selectedModel != "كشف تلقائي") selectedModel else "لم يتم الوصول للراوتر",
            isReachable = false,
            ssidHint = if (wifiNet == null) "وصّل الموبايل بالواي فاي" else "أطفئ VPN وجرّب التحديث",
            statusNote = if (wifiNet == null) "لا يوجد اتصال واي فاي" else "تحقق من IP البوابة"
        )
    }

    private fun brandFromSelection(sel: String): RouterBrand {
        val s = sel.lowercase()
        return when {
            s.contains("huawei") || s.contains("dn8245") || s.contains("dg8045") -> RouterBrand.HUAWEI
            s.contains("zte") || s.contains("h108") || s.contains("h168") || s.contains("h188") -> RouterBrand.ZTE
            s.contains("tp-link") || s.contains("vn020") || s.contains("w9960") || s.contains("vr400") -> RouterBrand.TPLINK
            s.contains("zyxel") || s.contains("vmg3625") -> RouterBrand.ZYXEL
            s.contains("totolink") || s.contains("nd300") -> RouterBrand.TOTOLINK
            s.contains("green") || s.contains("il-410") -> RouterBrand.GREENPACKET
            s.contains("d-link") -> RouterBrand.DLINK
            else -> RouterBrand.UNKNOWN
        }
    }

    private fun identifyModel(probe: String, title: String): Pair<RouterBrand, String> {
        val exact = listOf(
            "dn8245x6" to (RouterBrand.HUAWEI to "Huawei DN8245X6"),
            "dn8245v" to (RouterBrand.HUAWEI to "Huawei DN8245V"),
            "dg8045" to (RouterBrand.HUAWEI to "Huawei DG8045"),
            "hg633" to (RouterBrand.HUAWEI to "Huawei HG633"),
            "hg630" to (RouterBrand.HUAWEI to "Huawei HG630"),
            "hg531" to (RouterBrand.HUAWEI to "Huawei HG531"),
            "hg8145" to (RouterBrand.HUAWEI to "Huawei HG8145"),
            "h188a" to (RouterBrand.ZTE to "ZTE ZXHN H188A"),
            "h168n" to (RouterBrand.ZTE to "ZTE ZXHN H168N"),
            "h298a" to (RouterBrand.ZTE to "ZTE ZXHN H298A"),
            "h108n" to (RouterBrand.ZTE to "ZTE ZXHN H108N"),
            "vn020" to (RouterBrand.TPLINK to "TP-Link VN020-F3"),
            "w9960" to (RouterBrand.TPLINK to "TP-Link TD-W9960"),
            "w8968" to (RouterBrand.TPLINK to "TP-Link TD-W8968"),
            "vr400" to (RouterBrand.TPLINK to "TP-Link Archer VR400"),
            "vr600" to (RouterBrand.TPLINK to "TP-Link Archer VR600"),
            "vr900" to (RouterBrand.TPLINK to "TP-Link Archer VR900"),
            "vmg3625" to (RouterBrand.ZYXEL to "Zyxel VMG3625"),
            "nd300" to (RouterBrand.TOTOLINK to "Totolink ND300"),
            "il-410" to (RouterBrand.GREENPACKET to "Green Packet IL-410TD-A")
        )
        for ((needle, pair) in exact) {
            if (probe.contains(needle)) return pair
        }
        return when {
            probe.contains("huawei") || probe.contains("echolife") -> RouterBrand.HUAWEI to "راوتر Huawei"
            probe.contains("zte") || probe.contains("zxhn") -> RouterBrand.ZTE to "راوتر ZTE"
            probe.contains("tp-link") || probe.contains("tplink") -> RouterBrand.TPLINK to "راوتر TP-Link"
            probe.contains("zyxel") -> RouterBrand.ZYXEL to "راوتر Zyxel"
            probe.contains("totolink") -> RouterBrand.TOTOLINK to "راوتر Totolink"
            probe.contains("greenpacket") || probe.contains("green packet") -> RouterBrand.GREENPACKET to "راوتر Green Packet"
            probe.contains("d-link") || probe.contains("dlink") -> RouterBrand.DLINK to "راوتر D-Link"
            title.isNotBlank() -> RouterBrand.UNKNOWN to title.take(28)
            else -> RouterBrand.UNKNOWN to "راوتر منزلي"
        }
    }
}
