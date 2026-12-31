package com.ahmed.routerpro.model

object AppSupport {
    // حط رقم الواتساب بتاعك بكود الدولة (مصر: 20) بدون + أو مسافات أو أصفار زايدة
    // مثال: "201012345678"
    const val WHATSAPP_NUMBER = "2010XXXXXXXX"
    const val DEFAULT_MESSAGE = "مرحباً، أحتاج دعم فني بخصوص تطبيق راوتر برو"
}

enum class RouterBrand(val label: String) {
    HUAWEI("Huawei"),
    ZTE("ZTE"),
    TPLINK("TP-Link"),
    ZYXEL("Zyxel"),
    TOTOLINK("Totolink"),
    GREENPACKET("Green Packet"),
    DLINK("D-Link"),
    UNKNOWN("غير معروف")
}

enum class RouterAction(val title: String) {
    HOME("صفحة الراوتر"),
    WIFI("إعدادات الواي فاي"),
    DEVICES("الأجهزة المتصلة"),
    MAC_FILTER("حظر المتصلين"),
    SPEED_LIMIT("تحديد السرعة"),
    DSL_INFO("بيانات الخط"),
    DNS("إعدادات DNS"),
    WAN_PPPOE("حساب الخدمة PPPoE"),
    REBOOT("إعادة تشغيل الراوتر"),
    FACTORY_RESET("ضبط المصنع")
}

data class RouterInfo(
    val gatewayIp: String = "192.168.1.1",
    val baseUrl: String = "http://192.168.1.1",
    val protocol: String = "HTTP",
    val brand: RouterBrand = RouterBrand.UNKNOWN,
    val modelName: String = "جاري الكشف...",
    val pageTitle: String = "",
    val serverHeader: String = "",
    val isReachable: Boolean = false,
    val ssidHint: String = "الشبكة المحلية",
    val statusNote: String = ""
)

data class ConnectedDevice(
    val ip: String,
    val hostName: String,
    val mac: String = "",
    val nickname: String = "",
    val isKnown: Boolean = false,
    val isRouter: Boolean = false,
    val latencyMs: Int = -1
) {
    val deviceKey: String get() = mac.ifBlank { ip }
    val displayName: String
        get() = when {
            nickname.isNotBlank() -> nickname
            isRouter -> "الراوتر الرئيسي"
            hostName.isNotBlank() && hostName != ip -> hostName
            else -> "جهاز متصل"
        }
}

data class DslStats(
    val downRateKbps: Int = 0,
    val upRateKbps: Int = 0,
    val downMaxKbps: Int = 0,
    val upMaxKbps: Int = 0,
    val downSnrDb: Double = 0.0,
    val upSnrDb: Double = 0.0,
    val downAttnDb: Double = 0.0,
    val upAttnDb: Double = 0.0,
    val packageMbps: Int = 30
)

data class DslDiagnosis(
    val qualityLabel: String,
    val summary: String,
    val healthScore: Int,
    val recommendations: List<String>,
    val isWarning: Boolean
)

data class PingTarget(
    val name: String,
    val subtitle: String,
    val host: String
)

data class PingResult(
    val target: PingTarget,
    val avgMs: Int,
    val jitterMs: Int,
    val packetLossPct: Int,
    val status: String,
    val ok: Boolean
)

data class DnsPreset(
    val name: String,
    val description: String,
    val primary: String,
    val secondary: String,
    val category: String
)

data class QuotaConfig(
    val planName: String = "باقة 140 جيجا",
    val totalGb: Double = 140.0,
    val usedGb: Double = 0.0,
    val renewalDay: Int = 1
)

data class WifiConfig(
    val ssid: String = "",
    val password: String = "",
    val hidden: Boolean = false,
    val maxDevices: Int = 16,
    val speedLimitMbps: Int = 0,
    val txPowerPct: Int = 100
)

data class PppoeBackup(
    val isp: String = "WE",
    val username: String = "",
    val password: String = "",
    val note: String = ""
)

data class AdConfig(
    val adsEnabled: Boolean = false,
    val bannerEnabled: Boolean = false,
    val interstitialEnabled: Boolean = false,
    val interstitialEveryClicks: Int = 4,
    val useTestAds: Boolean = true,
    val bannerUnitId: String = "ca-app-pub-3940256099942544/6300978111",
    val interstitialUnitId: String = "ca-app-pub-3940256099942544/1033173712"
)
