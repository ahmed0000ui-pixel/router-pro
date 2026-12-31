package com.ahmed.routerpro.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import com.ahmed.routerpro.model.RouterBrand
import com.ahmed.routerpro.model.RouterInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet4Address
import java.util.concurrent.TimeUnit

object RouterDetector {

    private val client = OkHttpClient.Builder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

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
    fun getGatewayIp(context: Context): String {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val active = cm?.activeNetwork
        val lp = if (active != null) cm.getLinkProperties(active) else null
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

    suspend fun detectRouter(context: Context, customIp: String? = null): RouterInfo =
        withContext(Dispatchers.IO) {
            val ip = customIp?.takeIf { it.isNotBlank() } ?: getGatewayIp(context)
            return@withContext try {
                val req = Request.Builder()
                    .url("http://$ip/")
                    .header("User-Agent", "Mozilla/5.0 (Android) RouterPro/1.0")
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty().take(16000)
                    val server = resp.header("Server").orEmpty()
                    val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                        .find(body)?.groupValues?.getOrNull(1)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    val probe = "$title $server $body".lowercase()
                    val (brand, model) = identifyModel(probe, title)
                    RouterInfo(
                        gatewayIp = ip,
                        brand = brand,
                        modelName = model,
                        pageTitle = title,
                        serverHeader = server,
                        isReachable = true,
                        ssidHint = "شبكة الواي فاي المحلية"
                    )
                }
            } catch (_: Exception) {
                RouterInfo(
                    gatewayIp = ip,
                    brand = RouterBrand.UNKNOWN,
                    modelName = "لم يتم الوصول للراوتر",
                    isReachable = false,
                    ssidHint = "تأكد من الاتصال بالواي فاي"
                )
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
            else -> RouterBrand.UNKNOWN to "راوتر منزلي (عام)"
        }
    }
}
