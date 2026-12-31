package com.ahmed.routerpro.net

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.net.http.SslError
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.JsResult
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale
import kotlin.coroutines.resume

sealed class AutomationResult<out T> {
    data class Success<T>(val data: T, val message: String) : AutomationResult<T>()
    data class NeedsAuth(val message: String, val debugInfo: String = "") : AutomationResult<Nothing>()
    data class NeedsManualAction(
        val action: RouterAction,
        val message: String,
        val debugInfo: String = ""
    ) : AutomationResult<Nothing>()
    data class Failed(val message: String, val debugInfo: String = "") : AutomationResult<Nothing>()
}

data class RouterLiveDevice(
    val ip: String,
    val mac: String,
    val hostName: String = "",
    val connectionType: String = ""
)

data class RouterDslSnapshot(
    val downRateKbps: Int,
    val downMaxKbps: Int,
    val upRateKbps: Int,
    val downSnrDb: Double,
    val downAttnDb: Double
)

data class BlockedDeviceEntry(
    val mac: String,
    val name: String = "",
    val ip: String = "",
    val syncedToRouter: Boolean = false,
    val blockedAtMs: Long = System.currentTimeMillis()
)

object RouterDeviceCache {
    private const val PREF_NAME = "router_pro_live_devices"
    private const val KEY_ITEMS = "items_json"

    fun load(context: Context): List<RouterLiveDevice> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, "[]")
            .orEmpty()
        val out = mutableListOf<RouterLiveDevice>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val mac = RouterAutomationEngine.normalizeMac(obj.optString("mac")) ?: continue
                out.add(
                    RouterLiveDevice(
                        ip = obj.optString("ip"),
                        mac = mac,
                        hostName = obj.optString("hostName"),
                        connectionType = obj.optString("connectionType")
                    )
                )
            }
        }
        return out
    }

    fun save(context: Context, devices: List<RouterLiveDevice>) {
        val arr = JSONArray()
        devices.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("ip", d.ip)
                    put("mac", d.mac)
                    put("hostName", d.hostName)
                    put("connectionType", d.connectionType)
                }
            )
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ITEMS, arr.toString())
            .apply()
    }
}

object BlockedDevicesStore {
    private const val PREF_NAME = "router_pro_blocklist"
    private const val KEY_ITEMS = "items_json"

    fun load(context: Context): List<BlockedDeviceEntry> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, "[]")
            .orEmpty()
        val out = mutableListOf<BlockedDeviceEntry>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val mac = RouterAutomationEngine.normalizeMac(obj.optString("mac")) ?: continue
                out.add(
                    BlockedDeviceEntry(
                        mac = mac,
                        name = obj.optString("name"),
                        ip = obj.optString("ip"),
                        syncedToRouter = obj.optBoolean("syncedToRouter", false),
                        blockedAtMs = obj.optLong("blockedAtMs", System.currentTimeMillis())
                    )
                )
            }
        }
        return out.sortedByDescending { it.blockedAtMs }
    }

    fun saveBlock(context: Context, entry: BlockedDeviceEntry) {
        val mac = RouterAutomationEngine.normalizeMac(entry.mac) ?: return
        val current = load(context).associateBy { it.mac }.toMutableMap()
        val prev = current[mac]
        current[mac] = entry.copy(
            mac = mac,
            name = entry.name.ifBlank { prev?.name.orEmpty() },
            ip = entry.ip.ifBlank { prev?.ip.orEmpty() }
        )
        persist(context, current.values.toList())
    }

    fun removeBlock(context: Context, macAddress: String) {
        val mac = RouterAutomationEngine.normalizeMac(macAddress) ?: return
        val next = load(context).filterNot { it.mac == mac }
        persist(context, next)
    }

    fun mergeFromRouter(context: Context, routerMacs: List<String>) {
        val current = load(context).associateBy { it.mac }.toMutableMap()
        val normalizedRouter = routerMacs.mapNotNull { RouterAutomationEngine.normalizeMac(it) }.toSet()
        for (mac in normalizedRouter) {
            val existing = current[mac]
            current[mac] = existing?.copy(syncedToRouter = true) ?: BlockedDeviceEntry(
                mac = mac,
                name = "محظور في الراوتر",
                syncedToRouter = true
            )
        }
        persist(context, current.values.toList())
    }

    private fun persist(context: Context, list: List<BlockedDeviceEntry>) {
        val arr = JSONArray()
        list.sortedByDescending { it.blockedAtMs }.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("mac", e.mac)
                    put("name", e.name)
                    put("ip", e.ip)
                    put("syncedToRouter", e.syncedToRouter)
                    put("blockedAtMs", e.blockedAtMs)
                }
            )
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ITEMS, arr.toString())
            .apply()
    }
}

object RouterAutomationEngine {

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private val ipv4Regex = Regex("""\b(?:10|172|192)\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""")
    private val macRegex = Regex("""\b(?:[0-9A-Fa-f]{2}[:\-]){5}[0-9A-Fa-f]{2}\b""")

    private val macFilterPageKeywords = listOf(
        "access control", "wlan access", "wi-fi mac filtering", "mac filtering",
        "mac filter", "macfilter", "black list", "blacklist", "white list",
        "whitelist", "filter criteria", "rule configuration", "disallow specific",
        "enable wlan mac filter", "فلتر", "حظر"
    )

    private val macFilterMenuChains: List<List<List<String>>> = listOf(
        // ZTE ZXHN H188A / H168N / H288A / F670L
        listOf(
            listOf("local network"),
            listOf("wlan"),
            listOf("wlan advanced", "advanced"),
            listOf("access control", "mac filter")
        ),
        // Huawei DG8045 / HG630 V2 / HG633 / HG658 V2
        listOf(
            listOf("home network"),
            listOf("wlan access", "wlan access rules", "mac filter")
        ),
        // Huawei DN8245V-56
        listOf(
            listOf("advanced"),
            listOf("security"),
            listOf("wi-fi mac filtering", "wlan mac filter", "mac filtering", "mac filter")
        ),
        // TP-Link VN020-F3 / TD-W9970 / Archer
        listOf(
            listOf("advanced"),
            listOf("wireless", "security"),
            listOf("mac filtering", "access control", "wireless mac filtering")
        ),
        // ZTE Older / General fallback
        listOf(
            listOf("internet", "network", "security"),
            listOf("security", "filter criteria", "wlan"),
            listOf("mac filter", "access control", "blacklist", "filter")
        )
    )

    private val wifiMenuChains: List<List<List<String>>> = listOf(
        // ZTE H188A / H168N
        listOf(
            listOf("local network"),
            listOf("wlan"),
            listOf("wlan basic", "wlan ssid", "ssid configuration", "basic")
        ),
        // Huawei DG8045 / HG630 / HG633
        listOf(
            listOf("home network"),
            listOf("wlan settings", "wi-fi settings", "wlan")
        ),
        // Huawei DN8245V-56 / TP-Link
        listOf(
            listOf("advanced", "wireless"),
            listOf("wlan", "basic settings", "wireless settings", "wlan basic")
        ),
        listOf(
            listOf("network", "wi-fi", "wifi"),
            listOf("wlan", "wireless", "ssid")
        )
    )

    private val rebootMenuChains: List<List<List<String>>> = listOf(
        // ZTE H188A / H168N
        listOf(
            listOf("management & diagnosis", "management", "administration"),
            listOf("system management"),
            listOf("device management", "reboot", "restart")
        ),
        // Huawei DG8045 / HG630 / HG633
        listOf(
            listOf("maintain", "maintenance"),
            listOf("device management", "system", "reboot")
        ),
        // TP-Link / DN8245V / General
        listOf(
            listOf("advanced", "system tools", "system"),
            listOf("system tools", "maintenance", "management"),
            listOf("reboot", "restart", "إعادة التشغيل")
        )
    )

    private val dslMenuChains: List<List<List<String>>> = listOf(
        // ZTE H188A / H168N
        listOf(
            listOf("internet", "management & diagnosis"),
            listOf("status", "wan", "dsl"),
            listOf("dsl", "xdsl", "vdsl", "line status")
        ),
        // Huawei DG8045 / HG630 / HG633
        listOf(
            listOf("internet", "maintain", "status"),
            listOf("dsl information", "line information", "xdsl", "dsl")
        ),
        // TP-Link / General
        listOf(
            listOf("status", "advanced"),
            listOf("dsl", "wan", "internet status")
        )
    )

    private val devicesMenuChains: List<List<List<String>>> = listOf(
        // ZTE H188A / H168N Home Topology (already has Device List!)
        listOf(
            listOf("home", "topology"),
            listOf("wlan devices", "device list")
        ),
        // Huawei DG8045 / HG630 / HG633
        listOf(
            listOf("home network"),
            listOf("lan devices", "wlan devices", "connected devices", "device list")
        ),
        // ZTE / Huawei / TP-Link fallback
        listOf(
            listOf("local network", "status", "advanced", "network"),
            listOf("connected devices", "dhcp clients", "associated devices", "userdevinfo", "wireless stations", "hosts", "clients", "devices")
        )
    )

    fun normalizeMac(raw: String): String? {
        val hex = raw.trim().uppercase(Locale.US).filter { it in '0'..'9' || it in 'A'..'F' }
        if (hex.length != 12) return null
        if (hex == "000000000000" || hex == "FFFFFFFFFFFF") return null
        return hex.chunked(2).joinToString(":")
    }

    suspend fun rebootRouter(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String
    ): AutomationResult<Unit> = withSession(
        context = context,
        routerInfo = routerInfo,
        adminUser = adminUser,
        adminPass = adminPass,
        autoAcceptConfirm = true
    ) { session, baseUrl ->
        val authErr = ensureLoggedIn<Unit>(session, routerInfo, baseUrl, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        navigateMenuFirst(
            session = session,
            routerInfo = routerInfo,
            baseUrl = baseUrl,
            action = RouterAction.REBOOT,
            targetKeywords = listOf("reboot", "restart", "إعادة التشغيل", "إعادة تشغيل"),
            menuChains = rebootMenuChains
        )

        val res = decodeJsString(session.eval(rebootClickJs()))
        when (res) {
            "REBOOT_TRIGGERED" -> AutomationResult.Success(
                Unit,
                "تم إرسال أمر إعادة التشغيل للراوتر — هيفصل ويرجع خلال دقيقة تقريباً."
            )
            else -> AutomationResult.NeedsManualAction(
                RouterAction.REBOOT,
                "لم نعثر على زر إعادة التشغيل داخل هذا الموديل.",
                debugInfo = session.buildDebug("إعادة التشغيل ($res)", routerInfo.brand.name)
            )
        }
    }

    suspend fun setMacBlock(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String,
        macAddress: String,
        block: Boolean,
        deviceName: String = ""
    ): AutomationResult<Unit> {
        val mac = normalizeMac(macAddress)
            ?: return AutomationResult.Failed("عنوان MAC غير صالح أو غير متاح لهذا الجهاز.")

        return withSession(
            context = context,
            routerInfo = routerInfo,
            adminUser = adminUser,
            adminPass = adminPass,
            autoAcceptConfirm = true,
            timeoutMs = 48_000L
        ) { session, baseUrl ->
            val authErr = ensureLoggedIn<Unit>(session, routerInfo, baseUrl, adminUser, adminPass)
            if (authErr != null) return@withSession authErr

            navigateMenuFirst(
                session = session,
                routerInfo = routerInfo,
                baseUrl = baseUrl,
                action = RouterAction.MAC_FILTER,
                targetKeywords = macFilterPageKeywords,
                menuChains = macFilterMenuChains
            )

            // لو القسم مطوي (Accordion زي ZTE H188A) افتحه الأول
            decodeJsString(session.eval(expandMacSectionJs()))
            delay(650)

            val labelName = deviceName.trim()
                .replace(Regex("[^A-Za-z0-9_\\- ]"), "")
                .take(20)
                .ifBlank { "Block_${mac.takeLast(5).replace(":", "")}" }

            var status = ""
            for (step in 0 until 4) {
                status = decodeJsString(session.eval(macFilterActionJs(mac, block, labelName)))
                when (status) {
                    "MODE_APPLIED" -> delay(1400)
                    "OPENED_NEW_FORM" -> delay(1200)
                    else -> break
                }
            }

            when (status) {
                "BLOCK_SUBMITTED" -> AutomationResult.Success(
                    Unit,
                    "تم إرسال أمر حظر الجهاز ($mac) للراوتر."
                )
                "ALREADY_PRESENT" -> AutomationResult.Success(
                    Unit,
                    "العنوان ($mac) موجود بالفعل في قائمة الحظر بالراوتر."
                )
                "UNBLOCK_SUBMITTED" -> AutomationResult.Success(
                    Unit,
                    "تم إرسال أمر الاستعادة / فك الحظر عن ($mac) للراوتر."
                )
                "NOT_FOUND" -> AutomationResult.NeedsManualAction(
                    RouterAction.MAC_FILTER,
                    "لم نعثر على العنوان ($mac) داخل جدول الحظر بالراوتر.",
                    debugInfo = session.buildDebug("فك الحظر (غير موجود بالجدول)", routerInfo.brand.name)
                )
                else -> AutomationResult.NeedsManualAction(
                    RouterAction.MAC_FILTER,
                    "واجهة فلتر MAC في هذا الموديل لم تطابق الأزرار التلقائية ($status).",
                    debugInfo = session.buildDebug(
                        if (block) "حظر MAC ($status)" else "فك حظر MAC ($status)",
                        routerInfo.brand.name
                    )
                )
            }
        }
    }

    suspend fun readBlockedMacs(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String
    ): AutomationResult<List<String>> = withSession(
        context = context,
        routerInfo = routerInfo,
        adminUser = adminUser,
        adminPass = adminPass,
        timeoutMs = 45_000L
    ) { session, baseUrl ->
        val authErr = ensureLoggedIn<List<String>>(session, routerInfo, baseUrl, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        navigateMenuFirst(
            session = session,
            routerInfo = routerInfo,
            baseUrl = baseUrl,
            action = RouterAction.MAC_FILTER,
            targetKeywords = macFilterPageKeywords,
            menuChains = macFilterMenuChains
        )

        decodeJsString(session.eval(expandMacSectionJs()))
        delay(800)

        val payload = decodeJsJson(session.eval(extractRowsJs()))
        val rows = payload?.optJSONArray("rows") ?: JSONArray()
        val text = payload?.optString("text").orEmpty()
        val textLow = text.lowercase(Locale.US)
        val macs = linkedSetOf<String>()

        for (i in 0 until rows.length()) {
            macRegex.findAll(rows.optString(i)).forEach { m ->
                normalizeMac(m.value)?.let { macs.add(it) }
            }
        }
        if (macs.isEmpty()) {
            macRegex.findAll(text).forEach { m ->
                normalizeMac(m.value)?.let { macs.add(it) }
            }
        }

        val isFilterPage = macFilterPageKeywords.any { textLow.contains(it) } ||
            session.currentUrl.lowercase(Locale.US).contains("macfilter") ||
            session.currentUrl.lowercase(Locale.US).contains("blacklist") ||
            session.currentUrl.lowercase(Locale.US).contains("access")

        when {
            isFilterPage && macs.isNotEmpty() -> AutomationResult.Success(
                macs.toList(),
                "تم سحب ${macs.size} عنوان محظور من الراوتر."
            )
            isFilterPage -> AutomationResult.Success(
                emptyList(),
                "تم فتح صفحة الحظر ولا توجد أجهزة محظورة حالياً داخل الراوتر."
            )
            else -> AutomationResult.NeedsManualAction(
                RouterAction.MAC_FILTER,
                "لم نستطع الوصول لصفحة قائمة الحظر تلقائياً في هذا الموديل.",
                debugInfo = session.buildDebug("سحب قائمة الحظر", routerInfo.brand.name)
            )
        }
    }

    suspend fun updateWifiSettings(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String,
        ssid: String,
        password: String,
        hidden: Boolean
    ): AutomationResult<Unit> {
        val cleanSsid = ssid.trim()
        if (cleanSsid.isBlank()) {
            return AutomationResult.Failed("أدخل اسم الشبكة (SSID) أولاً.")
        }
        if (password.isNotEmpty() && password.length < 8) {
            return AutomationResult.Failed("كلمة مرور الواي فاي يجب ألا تقل عن 8 أحرف.")
        }

        return withSession(
            context = context,
            routerInfo = routerInfo,
            adminUser = adminUser,
            adminPass = adminPass,
            autoAcceptConfirm = true,
            timeoutMs = 45_000L
        ) { session, baseUrl ->
            val authErr = ensureLoggedIn<Unit>(session, routerInfo, baseUrl, adminUser, adminPass)
            if (authErr != null) return@withSession authErr

            navigateMenuFirst(
                session = session,
                routerInfo = routerInfo,
                baseUrl = baseUrl,
                action = RouterAction.WIFI,
                targetKeywords = listOf("wlan basic", "wlan settings", "wlan ssid", "ssid configuration", "wireless settings", "ssid"),
                menuChains = wifiMenuChains
            )
            delay(700)

            val res = decodeJsString(session.eval(wifiUpdateJs(cleanSsid, password, hidden)))
            when (res) {
                "WIFI_UPDATED" -> AutomationResult.Success(
                    Unit,
                    "تم إرسال إعدادات الواي فاي الجديدة للراوتر — قد يفصل الاتصال ثوانٍ أثناء التطبيق."
                )
                else -> AutomationResult.NeedsManualAction(
                    RouterAction.WIFI,
                    "واجهة إعدادات الواي فاي في هذا الموديل لم تطابق الحقول التلقائية ($res).",
                    debugInfo = session.buildDebug("تعديل الواي فاي ($res)", routerInfo.brand.name)
                )
            }
        }
    }

    suspend fun readConnectedDevices(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String
    ): AutomationResult<List<RouterLiveDevice>> = withSession(
        context = context,
        routerInfo = routerInfo,
        adminUser = adminUser,
        adminPass = adminPass,
        timeoutMs = 45_000L
    ) { session, baseUrl ->
        val authErr = ensureLoggedIn<List<RouterLiveDevice>>(session, routerInfo, baseUrl, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        val collected = linkedMapOf<String, RouterLiveDevice>()

        suspend fun harvestCurrentView(defaultType: String) {
            val payload = decodeJsJson(session.eval(extractDevicesJs()))
            val arr = payload?.optJSONArray("devices") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val mac = normalizeMac(obj.optString("mac")) ?: continue
                val ip = ipv4Regex.find(obj.optString("ip"))?.value.orEmpty()
                val name = cleanDeviceName(obj.optString("name"))
                val cType = obj.optString("type").ifBlank { defaultType }
                val prev = collected[mac]
                collected[mac] = RouterLiveDevice(
                    ip = ip.ifBlank { prev?.ip.orEmpty() },
                    mac = mac,
                    hostName = name.ifBlank { prev?.hostName.orEmpty() },
                    connectionType = cType.ifBlank { prev?.connectionType.orEmpty() }
                )
            }
        }

        // 1) افحص الصفحة الرئيسية الأول (ZTE H188A بتعرض WLAN Device List مباشرة على الرئيسية!)
        session.waitForDomContent(maxWaitMs = 4500L)
        harvestCurrentView(defaultType = "")

        // 2) لو فيها تبويبات WLAN Devices و LAN Devices (زي H188A) اضغط عليها واسحب الاثنين
        if (decodeJsString(session.eval(clickMenuItemJs(listOf("wlan devices", "wireless devices")))) == "CLICKED") {
            delay(850)
            harvestCurrentView(defaultType = "Wi-Fi")
        }
        if (decodeJsString(session.eval(clickMenuItemJs(listOf("lan devices", "ethernet devices", "wired devices")))) == "CLICKED") {
            delay(850)
            harvestCurrentView(defaultType = "LAN")
        }

        // 3) لو لسه مفيش أجهزة، امشي على قوائم الراوتر بالترتيب
        if (collected.isEmpty()) {
            navigateMenuFirst(
                session = session,
                routerInfo = routerInfo,
                baseUrl = baseUrl,
                action = RouterAction.DEVICES,
                targetKeywords = listOf("wlan device list", "device list", "lan devices", "connected devices", "userdevinfo", "dhcp client", "wireless stations"),
                menuChains = devicesMenuChains
            )
            delay(900)
            harvestCurrentView(defaultType = "")
            if (decodeJsString(session.eval(clickMenuItemJs(listOf("wlan devices")))) == "CLICKED") {
                delay(800)
                harvestCurrentView(defaultType = "Wi-Fi")
            }
            if (decodeJsString(session.eval(clickMenuItemJs(listOf("lan devices")))) == "CLICKED") {
                delay(800)
                harvestCurrentView(defaultType = "LAN")
            }
        }

        // 4) حل أخير: نص خام من الصفحة لو كانت مش على شكل جدول HTML
        if (collected.isEmpty()) {
            val payload = decodeJsJson(session.eval(extractRowsJs()))
            payload?.optString("text").orEmpty().lineSequence().forEach { line ->
                val macMatch = macRegex.find(line)?.value ?: return@forEach
                val mac = normalizeMac(macMatch) ?: return@forEach
                val ip = ipv4Regex.find(line)?.value.orEmpty()
                if (!collected.containsKey(mac)) {
                    collected[mac] = RouterLiveDevice(ip = ip, mac = mac)
                }
            }
        }

        if (collected.isEmpty()) {
            AutomationResult.NeedsManualAction(
                RouterAction.DEVICES,
                "لم نعثر على جدول أجهزة بـ MAC داخل هذا الموديل.",
                debugInfo = session.buildDebug("سحب الأجهزة", routerInfo.brand.name)
            )
        } else {
            AutomationResult.Success(
                collected.values.toList(),
                "تم سحب ${collected.size} جهاز بأسمائهم وعناوين MAC من الراوتر."
            )
        }
    }

    suspend fun readDslStats(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String
    ): AutomationResult<RouterDslSnapshot> = withSession(
        context = context,
        routerInfo = routerInfo,
        adminUser = adminUser,
        adminPass = adminPass,
        timeoutMs = 42_000L
    ) { session, baseUrl ->
        val authErr = ensureLoggedIn<RouterDslSnapshot>(session, routerInfo, baseUrl, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        navigateMenuFirst(
            session = session,
            routerInfo = routerInfo,
            baseUrl = baseUrl,
            action = RouterAction.DSL_INFO,
            targetKeywords = listOf("snr margin", "attenuation", "attainable rate", "downstream line rate", "dslinfo", "vdsl", "adsl", "line status"),
            menuChains = dslMenuChains
        )
        delay(800)

        val payload = decodeJsJson(session.eval(extractRowsJs()))
        val text = buildString {
            append(payload?.optString("text").orEmpty())
            val rows = payload?.optJSONArray("rows")
            if (rows != null) {
                for (i in 0 until rows.length()) {
                    append('\n')
                    append(rows.optString(i))
                }
            }
        }

        val parsed = parseDslSnapshot(text)
        if (parsed == null) {
            AutomationResult.NeedsManualAction(
                RouterAction.DSL_INFO,
                "لم نستطع قراءة أرقام الخط تلقائياً في هذا الموديل.",
                debugInfo = session.buildDebug("قراءة خط DSL", routerInfo.brand.name)
            )
        } else {
            AutomationResult.Success(parsed, "تمت قراءة بيانات الخط من الراوتر بنجاح.")
        }
    }

    private fun cleanDeviceName(raw: String): String {
        val t = raw.trim().replace(Regex("""\s+"""), " ")
        if (t.length !in 2..48) return ""
        val low = t.lowercase(Locale.US)
        if (low in setOf("-", "--", "n/a", "null", "unknown", "none", "online", "offline", "active", "inactive", "wlan", "lan", "dhcp", "wifi", "wi-fi", "ethernet")) {
            return ""
        }
        if (ipv4Regex.containsMatchIn(t) || macRegex.containsMatchIn(t)) return ""
        if (t.contains("::") || t.startsWith("fe80", ignoreCase = true)) return ""
        if (t.all { it.isDigit() || it == '.' }) return ""
        return t
    }

    private fun effectiveBaseUrl(routerInfo: RouterInfo): String {
        val b = routerInfo.baseUrl.trim().trimEnd('/')
        if (b.isNotBlank()) return b
        val gw = routerInfo.gatewayIp.trim().trimEnd('/')
        if (gw.isBlank()) return ""
        return if (gw.startsWith("http://") || gw.startsWith("https://")) gw else "http://$gw"
    }

    private fun findActivity(context: Context): Activity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return null
    }

    private suspend fun <T> withSession(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String,
        autoAcceptConfirm: Boolean = false,
        timeoutMs: Long = 45_000L,
        block: suspend (AutomationWebSession, String) -> AutomationResult<T>
    ): AutomationResult<T> {
        val baseUrl = effectiveBaseUrl(routerInfo)
        if (!isPrivateBaseUrl(baseUrl)) {
            return AutomationResult.Failed(
                "عنوان الراوتر غير مكتشف أو غير محلي.",
                debugInfo = "الرابط: $baseUrl | Gateway: ${routerInfo.gatewayIp} | النوع: ${routerInfo.brand.name}"
            )
        }
        return withContext(Dispatchers.Main) {
            val outcome = withTimeoutOrNull(timeoutMs) {
                val session = AutomationWebSession(
                    activity = findActivity(context),
                    context = context,
                    adminUser = adminUser,
                    adminPass = adminPass,
                    autoAcceptConfirm = autoAcceptConfirm
                )
                try {
                    block(session, baseUrl)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AutomationResult.Failed(
                        "تعذر تنفيذ العملية: ${e.message ?: "خطأ غير متوقع"}",
                        debugInfo = session.buildDebug("خطأ برمجي", routerInfo.brand.name)
                    )
                } finally {
                    session.dispose()
                }
            }
            outcome ?: AutomationResult.NeedsManualAction(
                action = RouterAction.HOME,
                message = "استغرق الراوتر وقتاً طويلاً للرد — تأكد من اتصالك بواي فاي الراوتر وأعد المحاولة.",
                debugInfo = "انتهى الوقت المحدد | الرابط: $baseUrl | النوع: ${routerInfo.brand.name}"
            )
        }
    }

    private suspend fun <T> ensureLoggedIn(
        session: AutomationWebSession,
        routerInfo: RouterInfo,
        baseUrl: String,
        adminUser: String,
        adminPass: String
    ): AutomationResult<T>? {
        val driver = RouterDriverFactory.forBrand(routerInfo.brand)
        val loaded = session.load("$baseUrl/")
        if (!loaded) {
            return AutomationResult.Failed(
                "تعذر الوصول إلى الراوتر — تأكد أنك متصل بشبكة الواي فاي الخاصة به.",
                debugInfo = session.buildDebug("فتح الرئيسية فشل", routerInfo.brand.name)
            )
        }

        // انتظر حتى يتحمل محتوى الصفحة الفعلي أو نموذج تسجيل الدخول (مهم جداً لراوترات AJAX مثل ZTE H188A)
        var needsLogin = false
        var gotContent = false
        for (attempt in 0 until 16) {
            val state = decodeJsJson(session.eval(pageStateJs()))
            if (state?.optBoolean("hasPw") == true) {
                needsLogin = true
                gotContent = true
                break
            }
            val textLen = maxOf(state?.optInt("innerLen") ?: 0, state?.optInt("textLen") ?: 0)
            val frames = state?.optInt("frames") ?: 0
            val menus = state?.optInt("clickables") ?: 0
            if (textLen > 40 || frames > 0 || menus >= 5) {
                gotContent = true
                if (attempt >= 2) break
            }
            delay(500)
        }

        if (!gotContent) {
            return AutomationResult.NeedsManualAction(
                RouterAction.HOME,
                "صفحة الراوتر حملت فارغة — تأكد أن الاتصال بالراوتر مستقر أو أعد المحاولة.",
                debugInfo = session.buildDebug("محتوى فارغ بعد التحميل", routerInfo.brand.name)
            )
        }

        if (!needsLogin) return null

        if (adminUser.isBlank() || adminPass.isBlank()) {
            return AutomationResult.NeedsAuth(
                "احفظ اسم المستخدم وكلمة مرور صفحة الراوتر في تبويب الأدوات أولاً.",
                debugInfo = session.buildDebug("تسجيل الدخول (بيانات ناقصة)", routerInfo.brand.name)
            )
        }

        val submitStatus = decodeJsString(session.eval(loginAndSubmitJs(driver.autofillJs(adminUser, adminPass))))
        if (submitStatus == "NO_FORM") {
            return AutomationResult.NeedsManualAction(
                RouterAction.HOME,
                "لم نعثر على نموذج تسجيل الدخول التلقائي في هذا الموديل.",
                debugInfo = session.buildDebug("تسجيل الدخول (NO_FORM)", routerInfo.brand.name)
            )
        }

        // تحقق من اختفاء خانة كلمة المرور وظهور القوائم
        var stillLogin = true
        for (attempt in 0 until 14) {
            delay(500)
            val state = decodeJsJson(session.eval(pageStateJs()))
            if (state?.optBoolean("hasPw") == false &&
                maxOf(state.optInt("innerLen"), state.optInt("textLen")) > 30
            ) {
                stillLogin = false
                break
            }
        }

        return if (stillLogin) {
            AutomationResult.NeedsAuth(
                "فشل تسجيل الدخول التلقائي — تأكد من كلمة مرور صفحة الراوتر أو عدم وجود رمز تحقق (Captcha).",
                debugInfo = session.buildDebug("بعد الضغط على دخول ($submitStatus)", routerInfo.brand.name)
            )
        } else {
            delay(600)
            null
        }
    }

    /**
     * نظام تنقل ذكي:
     * 1) يفحص الصفحة الحالية أولاً.
     * 2) يمشي على قوائم الراوتر بالضغط الفعلي (Menu-First) زي المستخدم العادي — عشان ما يبوظش جلسة SPA أو ZTE/Huawei/TP-Link.
     * 3) فقط كحل أخير يجرب مسارات الـ Driver لو القوائم كلها ما وصلتش.
     */
    private suspend fun navigateMenuFirst(
        session: AutomationWebSession,
        routerInfo: RouterInfo,
        baseUrl: String,
        action: RouterAction,
        targetKeywords: List<String>,
        menuChains: List<List<List<String>>>
    ) {
        if (decodeJsString(session.eval(pageCheckJs(targetKeywords))) == "MATCH") return

        // أولاً: جرب سلاسل القوائم (مناسبة لـ ZTE H188A / Huawei DG8045 / DN8245V / TP-Link)
        for (chain in menuChains) {
            var anyClicked = false
            for (stepKeywords in chain) {
                val clicked = decodeJsString(session.eval(clickMenuItemJs(stepKeywords)))
                if (clicked == "CLICKED") {
                    anyClicked = true
                    delay(1000)
                    session.waitForDomContent(maxWaitMs = 2500L)
                    if (decodeJsString(session.eval(pageCheckJs(targetKeywords))) == "MATCH") {
                        return
                    }
                }
            }
            if (anyClicked && decodeJsString(session.eval(pageCheckJs(targetKeywords))) == "MATCH") {
                return
            }
        }

        // ثانياً: ضغط مباشر على أي عنصر يحمل الكلمة المستهدفة
        if (decodeJsString(session.eval(clickMenuItemJs(targetKeywords))) == "CLICKED") {
            delay(1200)
            session.waitForDomContent(maxWaitMs = 2500L)
            if (decodeJsString(session.eval(pageCheckJs(targetKeywords))) == "MATCH") return
        }

        // ثالثاً: حل احتياطي أخير — مسارات الـ Driver فقط لو مفيش قوائم وصلت
        val driver = RouterDriverFactory.forBrand(routerInfo.brand)
        val candidates = driver.candidatePaths(action).filter { it.isNotBlank() && it != "/" }
        for (path in candidates) {
            val loaded = session.load("$baseUrl$path")
            if (!loaded) continue
            session.waitForDomContent(maxWaitMs = 2500L)
            if (decodeJsString(session.eval(pageCheckJs(targetKeywords))) == "MATCH") return
        }
    }

    private fun isPrivateBaseUrl(baseUrl: String): Boolean {
        val uri = runCatching { Uri.parse(baseUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        if (scheme != "http" && scheme != "https") return false
        return RouterDetector.isPrivateHost(uri.host)
    }

    private fun jsEsc(value: String): String = value
        .replace("\\", "\\\\")
        .replace("'", "\\'")
        .replace("\"", "\\\"")
        .replace("\n", "")
        .replace("\r", "")

    private fun decodeJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching {
            val v = JSONTokener(raw).nextValue()
            v?.toString().orEmpty()
        }.getOrDefault(raw.trim('"'))
    }

    private fun decodeJsJson(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val parsed = JSONTokener(raw).nextValue()
            when (parsed) {
                is String -> JSONObject(parsed)
                is JSONObject -> parsed
                else -> null
            }
        }.getOrNull()
    }

    private fun normalizeDigits(input: String): String = buildString(input.length) {
        for (ch in input) {
            when (ch) {
                in '٠'..'٩' -> append('0' + (ch - '٠'))
                in '۰'..'۹' -> append('0' + (ch - '۰'))
                '٫' -> append('.')
                else -> append(ch)
            }
        }
    }

    private fun parseDslSnapshot(rawText: String): RouterDslSnapshot? {
        if (rawText.isBlank()) return null
        val text = normalizeDigits(rawText).replace(",", "")

        fun findRateKbps(labels: List<String>): Int {
            for (label in labels) {
                val pattern = Regex(
                    """$label[^\d\n]{0,36}(\d+(?:\.\d{1,2})?)\s*(kbps|mbps|kb/s|mb/s)?""",
                    setOf(RegexOption.IGNORE_CASE)
                )
                val match = pattern.find(text) ?: continue
                val num = match.groupValues[1].toDoubleOrNull() ?: continue
                val unit = match.groupValues[2].lowercase(Locale.US)
                val kbps = when {
                    unit.startsWith("m") -> (num * 1000.0).toInt()
                    unit.startsWith("k") -> num.toInt()
                    num < 350.0 -> (num * 1000.0).toInt()
                    else -> num.toInt()
                }
                if (kbps in 128..1_000_000) return kbps
            }
            return 0
        }

        fun findDb(labels: List<String>): Double {
            for (label in labels) {
                val pattern = Regex(
                    """$label[^\d\n]{0,36}(\d{1,2}(?:\.\d{1,2})?)\s*(?:db)?""",
                    setOf(RegexOption.IGNORE_CASE)
                )
                val match = pattern.find(text) ?: continue
                val db = match.groupValues[1].toDoubleOrNull() ?: continue
                if (db in 0.5..99.0) return db
            }
            return 0.0
        }

        val downRate = findRateKbps(
            listOf(
                "downstream\\s+line\\s+rate",
                "actual\\s+data\\s+rate\\s+down",
                "downstream\\s+rate",
                "line\\s+rate\\s*-\\s*down",
                "current\\s+rate\\s*down"
            )
        )
        val downMax = findRateKbps(
            listOf(
                "max\\.?\\s+attainable\\s+rate\\s*(?:down)?",
                "maximum\\s+data\\s+rate\\s*(?:down)?",
                "attainable\\s+rate\\s*(?:down)?",
                "max\\s+rate\\s*(?:down)?"
            )
        )
        val upRate = findRateKbps(
            listOf(
                "upstream\\s+line\\s+rate",
                "actual\\s+data\\s+rate\\s+up",
                "upstream\\s+rate",
                "line\\s+rate\\s*-\\s*up"
            )
        )
        val snr = findDb(
            listOf(
                "downstream\\s+snr\\s*(?:margin)?",
                "snr\\s+margin\\s*(?:\\(down\\)|down)?",
                "noise\\s+margin\\s*(?:down)?"
            )
        )
        val attn = findDb(
            listOf(
                "downstream\\s+line\\s+attenuation",
                "line\\s+attenuation\\s*(?:\\(down\\)|down)?",
                "downstream\\s+attenuation",
                "attenuation\\s*(?:down)?"
            )
        )

        if (downRate == 0 && downMax == 0 && snr == 0.0) return null
        return RouterDslSnapshot(
            downRateKbps = downRate,
            downMaxKbps = downMax,
            upRateKbps = upRate,
            downSnrDb = snr,
            downAttnDb = attn
        )
    }

    private fun pageStateJs(): String = """
        (function() {
          var hasPw = false;
          var innerLen = 0;
          var textLen = 0;
          var htmlLen = 0;
          var framesCount = 0;
          var clickables = 0;
          var ready = document.readyState || '';
          function scan(doc, depth) {
            if (!doc || depth > 3) return;
            try {
              var win = doc.defaultView || window;
              if (doc.body) {
                innerLen += (doc.body.innerText || '').trim().length;
                textLen += (doc.body.textContent || '').trim().length;
                htmlLen += (doc.body.innerHTML || '').length;
              }
              clickables += doc.querySelectorAll('a, button, li, [role="tab"], [role="button"]').length;
              var pws = doc.querySelectorAll('input[type="password"]');
              for (var i = 0; i < pws.length; i++) {
                var pw = pws[i];
                var st = win.getComputedStyle ? win.getComputedStyle(pw) : null;
                var hidden = st && (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0');
                if (!hidden && !pw.disabled) { hasPw = true; }
              }
              var fr = doc.querySelectorAll('iframe, frame');
              framesCount += fr.length;
              for (var f = 0; f < fr.length; f++) {
                try { scan(fr[f].contentDocument, depth + 1); } catch (e) {}
              }
            } catch (e) {}
          }
          scan(document, 0);
          return JSON.stringify({
            hasPw: hasPw,
            innerLen: innerLen,
            textLen: textLen,
            htmlLen: htmlLen,
            frames: framesCount,
            clickables: clickables,
            ready: ready
          });
        })();
    """.trimIndent()

    private fun extractMenuSummaryJs(): String = """
        (function() {
          var seen = {};
          var items = [];
          function scan(doc, depth) {
            if (!doc || depth > 3) return;
            try {
              var els = doc.querySelectorAll('a, button, li, [role="tab"], h2, h3');
              for (var i = 0; i < els.length && items.length < 14; i++) {
                var t = (els[i].innerText || els[i].textContent || '').trim().replace(/\s+/g, ' ');
                if (t.length >= 2 && t.length <= 28 && !seen[t]) {
                  seen[t] = true;
                  items.push(t);
                }
              }
              var fr = doc.querySelectorAll('iframe, frame');
              for (var f = 0; f < fr.length; f++) {
                try { scan(fr[f].contentDocument, depth + 1); } catch (e) {}
              }
            } catch (e) {}
          }
          scan(document, 0);
          return items.join(' / ');
        })();
    """.trimIndent()

    private fun pageCheckJs(keywords: List<String>): String {
        val kwJson = JSONArray(keywords.map { it.lowercase(Locale.US) }).toString()
        return """
            (function() {
              try {
                var all = ((document.title || '') + ' ');
                function gather(doc, depth) {
                  if (!doc || depth > 3) return;
                  if (doc.body) {
                    all += ' ' + ((doc.body.innerText || doc.body.textContent || '')).slice(0, 30000);
                  }
                  var fr = doc.querySelectorAll('iframe, frame');
                  for (var f = 0; f < fr.length; f++) {
                    try { gather(fr[f].contentDocument, depth + 1); } catch (e) {}
                  }
                }
                gather(document, 0);
                all = all.toLowerCase();
                if (all.trim().length < 15 && document.querySelectorAll('iframe, frame').length === 0) return 'MISSING';
                if (all.indexOf('404 not found') !== -1 || all.indexOf('page cannot be found') !== -1) return 'MISSING';
                var kws = $kwJson;
                for (var i = 0; i < kws.length; i++) {
                  if (all.indexOf(kws[i]) !== -1) return 'MATCH';
                }
                return 'OK';
              } catch (e) { return 'OK'; }
            })();
        """.trimIndent()
    }

    private fun loginAndSubmitJs(driverAutofillJs: String): String {
        val autofillExpr = driverAutofillJs.trim().removeSuffix(";")
        return """
            (function() {
              var fillResult = (function() { return $autofillExpr })();
              function fireExtra(doc, depth) {
                if (!doc || depth > 3) return;
                var inputs = doc.querySelectorAll('input[type="text"], input[type="password"], input[name*="user" i], input[name*="pass" i]');
                for (var i = 0; i < inputs.length; i++) {
                  try {
                    inputs[i].dispatchEvent(new Event('keyup', {bubbles:true}));
                    inputs[i].dispatchEvent(new Event('blur', {bubbles:true}));
                  } catch (e) {}
                }
                var frames = doc.querySelectorAll('iframe, frame');
                for (var f = 0; f < frames.length; f++) {
                  try { fireExtra(frames[f].contentDocument, depth + 1); } catch (e) {}
                }
              }
              fireExtra(document, 0);
              function clickSubmit(doc, depth) {
                if (!doc || depth > 3) return false;
                var btn = doc.querySelector('#loginbutton, #Btn_Login, #LoginId, #btnLogin, #pc-login-btn, input[type="submit"], button[type="submit"], .loginBtn');
                if (!btn) {
                  var list = doc.querySelectorAll('button, input[type="button"], a');
                  for (var j = 0; j < list.length; j++) {
                    var txt = ((list[j].innerText || list[j].textContent || list[j].value || '') + ' ' + (list[j].id || '')).toLowerCase();
                    if (txt.indexOf('login') !== -1 || txt.indexOf('log in') !== -1 || txt.indexOf('sign in') !== -1 || txt.indexOf('دخول') !== -1) {
                      btn = list[j];
                      break;
                    }
                  }
                }
                if (btn) { btn.click(); return true; }
                var form = doc.querySelector('form');
                if (form) { form.submit(); return true; }
                var frames = doc.querySelectorAll('iframe, frame');
                for (var i = 0; i < frames.length; i++) {
                  try { if (clickSubmit(frames[i].contentDocument, depth + 1)) return true; } catch (e) {}
                }
                return false;
              }
              if (clickSubmit(document, 0)) return 'SUBMITTED';
              return fillResult === 'OK' ? 'FILLED_NO_BTN' : 'NO_FORM';
            })();
        """.trimIndent()
    }

    private fun clickMenuItemJs(keywords: List<String>): String {
        val kwJson = JSONArray(keywords.map { it.lowercase(Locale.US) }).toString()
        return """
            (function() {
              var kws = $kwJson;
              var best = null;
              var bestScore = -1;
              function fireClick(el) {
                try {
                  el.dispatchEvent(new MouseEvent('mousedown', {bubbles:true, cancelable:true}));
                  el.dispatchEvent(new MouseEvent('mouseup', {bubbles:true, cancelable:true}));
                } catch (e) {}
                try { el.click(); return true; } catch (e) { return false; }
              }
              function isVisible(doc, el) {
                var win = doc.defaultView || window;
                var st = win.getComputedStyle ? win.getComputedStyle(el) : null;
                if (st && (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0')) return false;
                return true;
              }
              function scan(doc, depth) {
                if (!doc || depth > 3) return;
                var items = doc.querySelectorAll('a, button, li, span[id], div[id], p[id], [role="tab"], [role="button"], h2, h3');
                for (var i = 0; i < items.length; i++) {
                  var el = items[i];
                  if (!isVisible(doc, el)) continue;
                  var txt = ((el.innerText || el.textContent || '') + '').trim().replace(/\s+/g, ' ').toLowerCase();
                  var meta = ((el.getAttribute('href') || '') + ' ' + (el.getAttribute('id') || '') + ' ' + (el.getAttribute('title') || '') + ' ' + (el.getAttribute('onclick') || '')).toLowerCase();
                  if (txt.length > 48) continue;
                  for (var k = 0; k < kws.length; k++) {
                    var kw = kws[k];
                    var score = -1;
                    if (txt === kw) score = 100 - k;
                    else if (txt.indexOf(kw) !== -1) score = 70 - k - Math.min(20, Math.max(0, txt.length - kw.length));
                    else if (meta.indexOf(kw) !== -1 && (el.tagName === 'A' || el.tagName === 'BUTTON' || el.tagName === 'LI')) score = 40 - k;
                    if (score > bestScore) {
                      bestScore = score;
                      best = el;
                    }
                  }
                }
                var frames = doc.querySelectorAll('iframe, frame');
                for (var f = 0; f < frames.length; f++) {
                  try { scan(frames[f].contentDocument, depth + 1); } catch (e) {}
                }
              }
              scan(document, 0);
              if (best) {
                return fireClick(best) ? 'CLICKED' : 'CLICK_ERR';
              }
              return 'NOT_FOUND';
            })();
        """.trimIndent()
    }

    private fun expandMacSectionJs(): String = """
        (function() {
          var targets = ['access control', 'rule configuration', 'mode configuration', 'mac filter', 'wi-fi mac filtering', 'wlan access rules'];
          function scan(doc, depth) {
            if (!doc || depth > 3) return false;
            var headers = doc.querySelectorAll('div[id], h1, h2, h3, a, span[id], legend, p[id]');
            for (var i = 0; i < headers.length; i++) {
              var el = headers[i];
              var txt = ((el.innerText || el.textContent || '') + '').trim().replace(/\s+/g, ' ').toLowerCase();
              if (txt.length > 52) continue;
              for (var t = 0; t < targets.length; t++) {
                if (txt.indexOf(targets[t]) !== -1) {
                  try { el.click(); } catch (e) {}
                  return true;
                }
              }
            }
            var frames = doc.querySelectorAll('iframe, frame');
            for (var f = 0; f < frames.length; f++) {
              try { if (scan(frames[f].contentDocument, depth + 1)) return true; } catch (e) {}
            }
            return false;
          }
          return scan(document, 0) ? 'EXPANDED' : 'NONE';
        })();
    """.trimIndent()

    private fun rebootClickJs(): String = """
        (function() {
          function tryClick(doc, depth) {
            if (!doc || depth > 3) return false;
            var direct = doc.querySelector('#btnReboot, #Frm_Reboot, #btn_reboot');
            if (direct) { direct.click(); return true; }
            var els = doc.querySelectorAll('button, input[type="button"], input[type="submit"], a');
            for (var i = 0; i < els.length; i++) {
              var el = els[i];
              var label = ((el.innerText || el.textContent || el.value || '') + ' ' + (el.id || '') + ' ' + (el.name || '')).toLowerCase();
              var isSafeReboot = (label.indexOf('reboot') !== -1 || label.indexOf('restart') !== -1 || label.indexOf('إعادة التشغيل') !== -1 || label.indexOf('إعادة تشغيل') !== -1);
              var isDangerReset = (label.indexOf('factory') !== -1 || label.indexOf('restore') !== -1 || label.indexOf('default') !== -1 || label.indexOf('erase') !== -1 || label.indexOf('مصنع') !== -1);
              if (isSafeReboot && !isDangerReset) {
                el.click();
                return true;
              }
            }
            var frames = doc.querySelectorAll('iframe, frame');
            for (var f = 0; f < frames.length; f++) {
              try { if (tryClick(frames[f].contentDocument, depth + 1)) return true; } catch (e) {}
            }
            return false;
          }
          return tryClick(document, 0) ? 'REBOOT_TRIGGERED' : 'NOT_FOUND';
        })();
    """.trimIndent()

    private fun wifiUpdateJs(ssid: String, password: String, hidden: Boolean): String {
        val ssidEsc = jsEsc(ssid)
        val passEsc = jsEsc(password)
        return """
            (function() {
              function setVal(el, val) {
                try {
                  var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
                  if (setter) setter.call(el, val); else el.value = val;
                } catch (e) { el.value = val; }
                try {
                  el.dispatchEvent(new Event('input', {bubbles:true}));
                  el.dispatchEvent(new Event('change', {bubbles:true}));
                } catch (e) {}
              }
              function isUsable(doc, el) {
                if (!el || el.disabled || el.type === 'hidden') return false;
                var win = doc.defaultView || window;
                var st = win.getComputedStyle ? win.getComputedStyle(el) : null;
                return !(st && (st.display === 'none' || st.visibility === 'hidden'));
              }
              function collectDocs(doc, out, depth) {
                if (!doc || depth > 3) return;
                out.push(doc);
                var frames = doc.querySelectorAll('iframe, frame');
                for (var i = 0; i < frames.length; i++) {
                  try { if (frames[i].contentDocument) collectDocs(frames[i].contentDocument, out, depth + 1); } catch (e) {}
                }
              }
              var docs = [];
              collectDocs(document, docs, 0);
              for (var d = 0; d < docs.length; d++) {
                var doc = docs[d];
                var ssidEl = doc.querySelector('#wlSsid, #ESSID, #Frm_ESSID, input[id*="ssid" i], input[name*="ssid" i], input[id*="essid" i], input[name*="essid" i]');
                var passEl = doc.querySelector('#wlWpaPsk, #PreSharedKey, #Frm_KeyPassphrase, input[id*="psk" i], input[name*="psk" i], input[id*="passphrase" i], input[name*="passphrase" i], input[id*="wpa" i][type="password"], input[id*="key" i][type="password"]');
                var changed = false;
                if (isUsable(doc, ssidEl)) { setVal(ssidEl, '$ssidEsc'); changed = true; }
                if ('$passEsc'.length >= 8 && isUsable(doc, passEl)) { setVal(passEl, '$passEsc'); changed = true; }
                if (!changed) continue;
                var hideEl = doc.querySelector('#wlHide, #ESSIDHideEnable, input[type="checkbox"][id*="hide" i], input[type="checkbox"][name*="hide" i]');
                if (hideEl && isUsable(doc, hideEl)) {
                  var want = ${if (hidden) "true" else "false"};
                  if (hideEl.checked !== want) hideEl.click();
                }
                var saveBtn = doc.querySelector('#btnApplySubmit, #btnApply_ex, #btnApply, #Btn_Apply, input[type="submit"], button[type="submit"]');
                if (!saveBtn) {
                  var btns = doc.querySelectorAll('button, input[type="button"]');
                  for (var s = 0; s < btns.length; s++) {
                    var st = ((btns[s].innerText || btns[s].textContent || btns[s].value || '') + ' ' + (btns[s].id || '')).toLowerCase();
                    if ((st.indexOf('apply') !== -1 || st.indexOf('save') !== -1 || st.indexOf('submit') !== -1 || st.indexOf('حفظ') !== -1 || st.indexOf('تطبيق') !== -1) &&
                        st.indexOf('cancel') === -1 && st.indexOf('reset') === -1) {
                      saveBtn = btns[s];
                      break;
                    }
                  }
                }
                if (saveBtn) { saveBtn.click(); return 'WIFI_UPDATED'; }
                return 'NO_SAVE_BTN';
              }
              return 'NO_FIELDS';
            })();
        """.trimIndent()
    }

    private fun macFilterActionJs(mac: String, block: Boolean, deviceName: String): String {
        val macEsc = jsEsc(mac.lowercase(Locale.US))
        val macPlain = jsEsc(mac.replace(":", "").lowercase(Locale.US))
        val nameEsc = jsEsc(deviceName)
        return """
            (function() {
              var targetMac = '$macEsc';
              var targetPlain = '$macPlain';
              var targetName = '$nameEsc';
              var doBlock = ${if (block) "true" else "false"};

              function isUsable(doc, el) {
                if (!el || el.disabled || el.type === 'hidden') return false;
                var win = doc.defaultView || window;
                var st = win.getComputedStyle ? win.getComputedStyle(el) : null;
                return !(st && (st.display === 'none' || st.visibility === 'hidden'));
              }

              function collectDocs(doc, out, depth) {
                if (!doc || depth > 3) return;
                out.push(doc);
                var frames = doc.querySelectorAll('iframe, frame');
                for (var i = 0; i < frames.length; i++) {
                  try { if (frames[i].contentDocument) collectDocs(frames[i].contentDocument, out, depth + 1); } catch (e) {}
                }
              }

              function setVal(el, val) {
                try {
                  var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
                  if (setter) setter.call(el, val); else el.value = val;
                } catch (e) { el.value = val; }
                try {
                  el.dispatchEvent(new Event('input', {bubbles:true}));
                  el.dispatchEvent(new Event('change', {bubbles:true}));
                  el.dispatchEvent(new Event('blur', {bubbles:true}));
                } catch (e) {}
              }

              function findApplyNear(rootEl, doc) {
                var scope = rootEl || doc;
                var btn = scope.querySelector('#btnApply_ex, #btnApply, #Btn_Apply, input[id*="Apply" i], button[id*="Apply" i], button[type="submit"], input[type="submit"]');
                if (btn && isUsable(doc, btn)) return btn;
                var btns = scope.querySelectorAll('button, input[type="button"]');
                for (var s = 0; s < btns.length; s++) {
                  if (!isUsable(doc, btns[s])) continue;
                  var st = ((btns[s].innerText || btns[s].textContent || btns[s].value || '') + ' ' + (btns[s].id || '')).toLowerCase();
                  if ((st.indexOf('apply') !== -1 || st.indexOf('save') !== -1 || st.indexOf('submit') !== -1 || st.indexOf('ok') !== -1 || st.indexOf('حفظ') !== -1 || st.indexOf('تطبيق') !== -1) &&
                      st.indexOf('cancel') === -1 && st.indexOf('del') === -1 && st.indexOf('new') === -1) {
                    return btns[s];
                  }
                }
                return null;
              }

              var docs = [];
              collectDocs(document, docs, 0);

              for (var d = 0; d < docs.length; d++) {
                var doc = docs[d];
                var bodyText = ((doc.body && (doc.body.innerText || doc.body.textContent)) || '').toLowerCase();
                var bodyNorm = bodyText.replace(/[:\-]/g, '');

                if (!doBlock) {
                  var rows = doc.querySelectorAll('tr, li');
                  for (var r = 0; r < rows.length; r++) {
                    var rt = ((rows[r].innerText || rows[r].textContent || '')).toLowerCase().replace(/[:\-]/g, '');
                    if (rt.indexOf(targetPlain) !== -1) {
                      var btns = rows[r].querySelectorAll('button, input[type="button"], a, img[onclick], span[onclick], i[onclick]');
                      for (var b = 0; b < btns.length; b++) {
                        var bt = ((btns[b].innerText || btns[b].textContent || btns[b].value || '') + ' ' + (btns[b].id || '') + ' ' + (btns[b].title || '') + ' ' + (btns[b].className || '') + ' ' + (btns[b].getAttribute('alt') || '')).toLowerCase();
                        if (bt.indexOf('del') !== -1 || bt.indexOf('rem') !== -1 || bt.indexOf('trash') !== -1 || bt.indexOf('حذف') !== -1 || bt.indexOf('إلغاء') !== -1) {
                          btns[b].click();
                          return 'UNBLOCK_SUBMITTED';
                        }
                      }
                      var chk = rows[r].querySelector('input[type="checkbox"]');
                      if (chk) {
                        if (!chk.checked) chk.click();
                        var delTop = doc.querySelector('#DeleteButton, #btnDelete, #Btn_Delete, input[value*="Delete" i], button[id*="del" i]');
                        if (delTop) { delTop.click(); return 'UNBLOCK_SUBMITTED'; }
                      }
                    }
                  }
                  continue;
                }

                // 1) تأكد أولاً إن وضع الحظر (Black List / Disallow) مفعّل (ضروري في ZTE H188A)
                var radios = doc.querySelectorAll('input[type="radio"]');
                for (var rd = 0; rd < radios.length; rd++) {
                  var rEl = radios[rd];
                  if (!isUsable(doc, rEl)) continue;
                  var lbl = '';
                  if (rEl.id) {
                    var lTag = doc.querySelector('label[for="' + rEl.id + '"]');
                    if (lTag) lbl = (lTag.innerText || lTag.textContent || '');
                  }
                  if (!lbl && rEl.nextSibling) lbl = (rEl.nextSibling.textContent || '');
                  if (!lbl && rEl.parentElement) lbl = (rEl.parentElement.innerText || rEl.parentElement.textContent || '');
                  lbl = lbl.toLowerCase();
                  if ((lbl.indexOf('black list') !== -1 || lbl.indexOf('blacklist') !== -1 || lbl.indexOf('disallow') !== -1 || lbl.indexOf('deny') !== -1) && !rEl.checked) {
                    rEl.click();
                    var mApply = findApplyNear(rEl.form || rEl.closest('form, table, div'), doc);
                    if (mApply) mApply.click();
                    return 'MODE_APPLIED';
                  }
                }

                var modeSelect = doc.querySelector('#FilterMode, select[id*="mode" i], select[name*="mode" i], select[id*="policy" i], select[id*="filter" i]');
                if (modeSelect && isUsable(doc, modeSelect)) {
                  var wantIdx = -1;
                  for (var o = 0; o < modeSelect.options.length; o++) {
                    var ot = (modeSelect.options[o].text || '').toLowerCase();
                    if (ot.indexOf('black') !== -1 || ot.indexOf('deny') !== -1 || ot.indexOf('disallow') !== -1 || ot.indexOf('block') !== -1 || ot.indexOf('حظر') !== -1) {
                      wantIdx = o;
                      break;
                    }
                  }
                  if (wantIdx >= 0 && modeSelect.selectedIndex !== wantIdx) {
                    modeSelect.selectedIndex = wantIdx;
                    modeSelect.dispatchEvent(new Event('change', {bubbles:true}));
                    var sApply = findApplyNear(modeSelect.form || modeSelect.closest('form, table, div'), doc);
                    if (sApply) sApply.click();
                    return 'MODE_APPLIED';
                  }
                }

                // 2) تفعيل خانة Enable MAC Filter إن وجدت
                var enableChecks = doc.querySelectorAll('#EnableMacFilter, input[type="checkbox"][id*="enable" i], input[type="checkbox"][name*="enable" i]');
                for (var ec = 0; ec < enableChecks.length; ec++) {
                  if (isUsable(doc, enableChecks[ec]) && !enableChecks[ec].checked) {
                    var ecLbl = ((enableChecks[ec].id || '') + ' ' + ((enableChecks[ec].parentElement && (enableChecks[ec].parentElement.innerText || enableChecks[ec].parentElement.textContent)) || '')).toLowerCase();
                    if (ecLbl.indexOf('mac') !== -1 || ecLbl.indexOf('filter') !== -1 || ecLbl.indexOf('access') !== -1 || ecLbl.indexOf('enable') !== -1) {
                      enableChecks[ec].click();
                    }
                  }
                }

                // 3) تحقق لو الجهاز محظور بالفعل
                if (bodyNorm.indexOf(targetPlain) !== -1) {
                  return 'ALREADY_PRESENT';
                }

                // 4) ابحث عن خانات MAC الظاهرة
                var macInputs = doc.querySelectorAll('#SourceMACAddress, #Frm_MacAddress, input[id*="mac" i], input[name*="mac" i], input[placeholder*=":" i]');
                var visibleMacs = [];
                for (var m = 0; m < macInputs.length; m++) {
                  var el = macInputs[m];
                  if ((el.type === 'text' || !el.type) && isUsable(doc, el)) {
                    visibleMacs.push(el);
                  }
                }

                if (visibleMacs.length === 0) {
                  var newBtn = doc.querySelector('#Newbutton, #btnAdd, #Btn_Add, input[value*="New" i], button[id*="new" i], button[id*="add" i]');
                  if (newBtn && isUsable(doc, newBtn)) { newBtn.click(); return 'OPENED_NEW_FORM'; }
                  var newBtns = doc.querySelectorAll('button, input[type="button"], a, span[role="button"]');
                  for (var n = 0; n < newBtns.length; n++) {
                    if (!isUsable(doc, newBtns[n])) continue;
                    var nt = ((newBtns[n].innerText || newBtns[n].textContent || newBtns[n].value || '') + ' ' + (newBtns[n].id || '')).toLowerCase();
                    if (nt.indexOf('new item') !== -1 || nt === 'new' || nt.indexOf('add') !== -1 || nt.indexOf('create') !== -1 || nt.indexOf('إضافة') !== -1) {
                      newBtns[n].click();
                      return 'OPENED_NEW_FORM';
                    }
                  }
                  continue;
                }

                // 5) في راوترات ZTE H188A خانة الاسم (Name) مطلوبة مع الماك أدريس
                var nameInput = doc.querySelector('#Frm_Alias, input[id*="alias" i], input[id*="name" i], input[name*="name" i], input[id*="desc" i]');
                if (nameInput && isUsable(doc, nameInput) && (!nameInput.value || nameInput.value.trim() === '')) {
                  setVal(nameInput, targetName);
                }

                if (visibleMacs.length >= 6 && visibleMacs[0].maxLength === 2) {
                  var parts = targetMac.split(':');
                  for (var p = 0; p < 6; p++) {
                    setVal(visibleMacs[p], parts[p].toUpperCase());
                  }
                } else {
                  setVal(visibleMacs[0], targetMac.toUpperCase());
                }

                var saveBtn = findApplyNear(visibleMacs[0].form || visibleMacs[0].closest('form, table, div'), doc) || findApplyNear(doc, doc);
                if (saveBtn) { saveBtn.click(); return 'BLOCK_SUBMITTED'; }
                return 'NO_SAVE_BTN';
              }
              return doBlock ? 'NO_CONTROLS' : 'NOT_FOUND';
            })();
        """.trimIndent()
    }

    private fun extractDevicesJs(): String = """
        (function() {
          var out = [];
          var seen = {};
          var macRe = /(?:[0-9A-Fa-f]{2}[:\-]){5}[0-9A-Fa-f]{2}/;
          var ipRe = /\b(?:10|172|192)\.\d{1,3}\.\d{1,3}\.\d{1,3}\b/;

          function detectType(str) {
            var s = (str || '').toLowerCase();
            if (s.indexOf('wlan') !== -1 || s.indexOf('wi-fi') !== -1 || s.indexOf('wifi') !== -1 || s.indexOf('wireless') !== -1 || s.indexOf('2.4g') !== -1 || s.indexOf('5g') !== -1) return 'Wi-Fi';
            if (s.indexOf('ethernet') !== -1 || s.indexOf('wired') !== -1 || /\blan\b/.test(s)) return 'LAN';
            return '';
          }

          function scanDoc(doc, depth) {
            if (!doc || depth > 3) return;
            try {
              var tables = doc.querySelectorAll('table');
              for (var t = 0; t < tables.length; t++) {
                var tbl = tables[t];
                var tblText = ((tbl.innerText || tbl.textContent || '')).toLowerCase();
                if (!macRe.test(tblText)) continue;

                var prevHeading = '';
                var prev = tbl.previousElementSibling;
                if (prev) prevHeading = (prev.innerText || prev.textContent || '');
                if (!prevHeading && tbl.parentElement) prevHeading = (tbl.parentElement.innerText || tbl.parentElement.textContent || '').slice(0, 120);
                var tableType = detectType(prevHeading);

                var trs = tbl.querySelectorAll('tr');
                var nameCol = -1, macCol = -1, ipCol = -1;

                for (var r = 0; r < trs.length; r++) {
                  var cells = trs[r].querySelectorAll('th, td');
                  if (cells.length === 0) continue;
                  var vals = [];
                  for (var c = 0; c < cells.length; c++) {
                    vals.push(((cells[c].innerText || cells[c].textContent || '')).trim().replace(/\s+/g, ' '));
                  }

                  var rowJoined = vals.join(' ').toLowerCase();
                  if (!macRe.test(rowJoined) && (rowJoined.indexOf('mac') !== -1 || rowJoined.indexOf('ip') !== -1 || rowJoined.indexOf('name') !== -1)) {
                    for (var h = 0; h < vals.length; h++) {
                      var hv = vals[h].toLowerCase();
                      if (nameCol < 0 && (hv.indexOf('name') !== -1 || hv.indexOf('host') !== -1 || hv.indexOf('device') !== -1)) nameCol = h;
                      if (macCol < 0 && hv.indexOf('mac') !== -1) macCol = h;
                      if (ipCol < 0 && (hv.indexOf('ipv4') !== -1 || hv === 'ip' || hv.indexOf('ip address') !== -1)) ipCol = h;
                    }
                    continue;
                  }

                  var rowMac = '';
                  var rowIp = '';
                  var rowName = '';

                  if (macCol >= 0 && vals[macCol] && macRe.test(vals[macCol])) rowMac = vals[macCol].match(macRe)[0];
                  if (ipCol >= 0 && vals[ipCol] && ipRe.test(vals[ipCol])) rowIp = vals[ipCol].match(ipRe)[0];
                  if (nameCol >= 0 && vals[nameCol]) rowName = vals[nameCol];

                  if (!rowMac) {
                    var mm = rowJoined.match(macRe);
                    if (mm) rowMac = mm[0];
                  }
                  if (!rowMac) continue;
                  if (!rowIp) {
                    var im = vals.join(' ').match(ipRe);
                    if (im) rowIp = im[0];
                  }
                  if (!rowName) {
                    for (var nc = 0; nc < vals.length; nc++) {
                      var v = vals[nc];
                      if (!v || v.length < 2 || v.length > 42) continue;
                      if (macRe.test(v) || ipRe.test(v) || v.indexOf('::') !== -1) continue;
                      if (/^\d+$/.test(v)) continue;
                      rowName = v;
                      break;
                    }
                  }

                  var normKey = rowMac.toUpperCase().replace(/[:\-]/g, '');
                  var devType = detectType(rowJoined) || tableType;
                  if (!seen[normKey]) {
                    seen[normKey] = true;
                    out.push({ mac: rowMac, ip: rowIp, name: rowName, type: devType });
                  }
                }
              }

              // Fallback لقوائم غير مبنية على <table>
              if (out.length === 0) {
                var cards = doc.querySelectorAll('li, div[class*="device" i], div[class*="client" i]');
                for (var k = 0; k < cards.length && out.length < 100; k++) {
                  var ct = ((cards[k].innerText || cards[k].textContent || '')).trim().replace(/\s+/g, ' ');
                  if (ct.length > 220) continue;
                  var cm = ct.match(macRe);
                  if (!cm) continue;
                  var cip = (ct.match(ipRe) || [''])[0];
                  var ck = cm[0].toUpperCase().replace(/[:\-]/g, '');
                  if (!seen[ck]) {
                    seen[ck] = true;
                    out.push({ mac: cm[0], ip: cip, name: '', type: detectType(ct) });
                  }
                }
              }

              var frames = doc.querySelectorAll('iframe, frame');
              for (var f = 0; f < frames.length; f++) {
                try { if (frames[f].contentDocument) scanDoc(frames[f].contentDocument, depth + 1); } catch (e) {}
              }
            } catch (e) {}
          }

          scanDoc(document, 0);
          return JSON.stringify({ devices: out });
        })();
    """.trimIndent()

    private fun extractRowsJs(): String = """
        (function() {
          var rows = [];
          var texts = [];
          var macRe = /(?:[0-9A-Fa-f]{2}[:\-]){5}[0-9A-Fa-f]{2}/;
          function collect(doc, depth) {
            if (!doc || depth > 3) return;
            try {
              if (doc.body) {
                texts.push((doc.body.innerText || doc.body.textContent || '').slice(0, 28000));
              }
              var trs = doc.querySelectorAll('tr');
              for (var i = 0; i < trs.length && rows.length < 300; i++) {
                var cells = trs[i].querySelectorAll('td, th');
                var parts = [];
                for (var c = 0; c < cells.length; c++) {
                  var t = (cells[c].innerText || cells[c].textContent || '').trim().replace(/\s+/g, ' ');
                  if (t) parts.push(t);
                }
                if (parts.length > 0) rows.push(parts.join(' | '));
              }
              if (rows.length === 0) {
                var cards = doc.querySelectorAll('li, div[class*="device" i], div[class*="client" i], div[class*="item" i]');
                for (var k = 0; k < cards.length && rows.length < 150; k++) {
                  var ct = (cards[k].innerText || cards[k].textContent || '').trim().replace(/\s+/g, ' ');
                  if (ct.length <= 180 && macRe.test(ct)) {
                    rows.push(ct.replace(/\n/g, ' | '));
                  }
                }
              }
            } catch (e) {}
            var frames = doc.querySelectorAll('iframe, frame');
            for (var f = 0; f < frames.length; f++) {
              try { if (frames[f].contentDocument) collect(frames[f].contentDocument, depth + 1); } catch (e) {}
            }
          }
          collect(document, 0);
          return JSON.stringify({ rows: rows, text: texts.join('\n') });
        })();
    """.trimIndent()

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private class NonInteractiveWebView(context: Context) : WebView(context) {
        override fun dispatchTouchEvent(ev: MotionEvent?): Boolean = false
        override fun onTouchEvent(event: MotionEvent?): Boolean = false
    }

    @SuppressLint("SetJavaScriptEnabled")
    private class AutomationWebSession(
        activity: Activity?,
        context: Context,
        private val adminUser: String,
        private val adminPass: String,
        private val autoAcceptConfirm: Boolean
    ) {
        private var onFinished: ((String) -> Unit)? = null
        private var onError: ((String) -> Unit)? = null
        private var authAttempted = false
        var currentUrl: String = ""
            private set

        val webView: WebView = NonInteractiveWebView(activity ?: context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.userAgentString = DESKTOP_UA
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            alpha = 0.01f
            isClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

            // ربط الـ WebView خلف الواجهة فعلياً داخل Activity حتى يعمل Chromium وAJAX وinnerText بكامل قوتهم
            val root = activity?.findViewById<ViewGroup>(android.R.id.content)
            if (root != null) {
                val lp = FrameLayout.LayoutParams(1080, 1920)
                root.addView(this, 0, lp)
            } else {
                val wSpec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
                val hSpec = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
                measure(wSpec, hSpec)
                layout(0, 0, 1080, 1920)
            }

            webChromeClient = object : WebChromeClient() {
                override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    result?.confirm()
                    return true
                }

                override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                    if (autoAcceptConfirm) result?.confirm() else result?.cancel()
                    return true
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return true
                    val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
                    if (scheme != "http" && scheme != "https") return true
                    return !RouterDetector.isPrivateHost(uri.host)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!url.isNullOrBlank() && url != "about:blank") {
                        currentUrl = url
                        onFinished?.invoke(url)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        onError?.invoke(error?.description?.toString().orEmpty())
                    }
                }

                override fun onReceivedHttpAuthRequest(
                    view: WebView?,
                    handler: HttpAuthHandler?,
                    host: String?,
                    realm: String?
                ) {
                    if (!authAttempted && RouterDetector.isPrivateHost(host) && adminUser.isNotBlank()) {
                        authAttempted = true
                        handler?.proceed(adminUser, adminPass)
                    } else {
                        handler?.cancel()
                    }
                }

                @SuppressLint("WebViewClientOnReceivedSslError")
                override fun onReceivedSslError(
                    view: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    val host = Uri.parse(error?.url.orEmpty()).host
                    if (RouterDetector.isPrivateHost(host)) {
                        handler?.proceed()
                    } else {
                        handler?.cancel()
                    }
                }
            }
        }

        suspend fun load(url: String, timeoutMs: Long = 12_000L): Boolean {
            authAttempted = false
            val ok = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    onFinished = {
                        onFinished = null
                        onError = null
                        if (cont.isActive) cont.resume(true)
                    }
                    onError = {
                        onFinished = null
                        onError = null
                        if (cont.isActive) cont.resume(false)
                    }
                    cont.invokeOnCancellation {
                        onFinished = null
                        onError = null
                    }
                    currentUrl = url
                    webView.loadUrl(url)
                }
            }
            return ok == true
        }

        suspend fun waitForDomContent(maxWaitMs: Long = 3_500L) {
            val steps = (maxWaitMs / 400L).toInt().coerceAtLeast(1)
            for (i in 0 until steps) {
                val state = decodeJsJson(eval(pageStateJs(), timeoutMs = 1500L))
                val len = maxOf(state?.optInt("innerLen") ?: 0, state?.optInt("textLen") ?: 0)
                if (len > 80 && i >= 1) return
                delay(400)
            }
        }

        suspend fun eval(js: String, timeoutMs: Long = 8_000L): String {
            return withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<String> { cont ->
                    webView.evaluateJavascript(js) { value ->
                        if (cont.isActive) cont.resume(value.orEmpty())
                    }
                }
            }.orEmpty()
        }

        suspend fun buildDebug(stage: String, brand: String): String {
            val title = runCatching { webView.title.orEmpty() }.getOrDefault("")
            val state = decodeJsJson(eval(pageStateJs(), timeoutMs = 2500L))
            val menus = decodeJsString(eval(extractMenuSummaryJs(), timeoutMs = 2000L))
            val hasPw = state?.optBoolean("hasPw")
            val frames = state?.optInt("frames") ?: 0
            val innerLen = state?.optInt("innerLen") ?: 0
            val textLen = state?.optInt("textLen") ?: 0
            val htmlLen = state?.optInt("htmlLen") ?: 0
            val attached = webView.parent != null
            return "المرحلة: $stage | النوع: $brand | الرابط: ${currentUrl.ifBlank { "-" }} | العنوان: ${title.ifBlank { "-" }} | دخول: ${if (hasPw == true) "نعم" else "لا"} | Attached: $attached | Frames: $frames | inner:$innerLen/txt:$textLen/html:$htmlLen" +
                (if (menus.isNotBlank()) " | القوائم: $menus" else "")
        }

        fun dispose() {
            onFinished = null
            onError = null
            runCatching {
                CookieManager.getInstance().flush()
                webView.stopLoading()
                webView.loadUrl("about:blank")
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.removeAllViews()
                webView.destroy()
            }
        }
    }
}
