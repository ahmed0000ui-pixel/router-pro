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

    private data class MenuStep(
        val keywords: List<String>,
        val exclude: List<String> = emptyList()
    )

    private data class MenuChain(
        val tag: String,
        val steps: List<MenuStep>
    )

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    private val ipv4Regex = Regex("""\b(?:10|172|192)\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""")
    private val macRegex = Regex("""\b(?:[0-9A-Fa-f]{2}[:\-]){5}[0-9A-Fa-f]{2}\b""")

    private val macFilterStrongKeywords = listOf(
        "access control - mode", "access control - rule", "black list", "blacklist",
        "white list", "whitelist", "disallow specific", "enable wlan mac filter",
        "wi-fi mac filtering", "wlan mac filter", "mac filtering", "wlan access rules",
        "filter criteria", "source mac", "mac filter list", "wlan filtering"
    )

    private val macFilterPageKeywords = listOf(
        "access control - mode", "access control - rule", "access control",
        "wlan access", "wi-fi mac filtering", "mac filtering", "mac filter",
        "macfilter", "black list", "blacklist", "white list", "whitelist",
        "filter criteria", "rule configuration", "mode configuration",
        "disallow specific", "enable wlan mac filter", "wlan filtering", "فلتر", "حظر"
    )

    private val macFilterMenuChains: List<MenuChain> = listOf(
        // ZTE H188A / H168N / H288A / F670L — المسار الأساسي
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("local network")),
                MenuStep(
                    keywords = listOf("wlan", "wi-fi", "wifi"),
                    exclude = listOf("wlan devices", "wlan status", "wlan setting", "wlan client", "usb")
                ),
                MenuStep(
                    keywords = listOf("wlan advanced", "access control", "wlan mac filter", "mac filter", "mac filtering"),
                    exclude = listOf("wlan devices", "lan devices")
                ),
                MenuStep(
                    keywords = listOf("access control", "access control - mode", "access control - rule", "mac filter", "wlan mac filter", "mac filtering", "rule configuration", "black list", "acl"),
                    exclude = listOf("wlan devices", "lan devices")
                )
            )
        ),
        // ZTE — مسار مباشر داخل WLAN لو Access Control ظاهرة مباشرة
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("local network")),
                MenuStep(
                    keywords = listOf("wlan"),
                    exclude = listOf("wlan devices", "wlan status", "wlan setting", "wlan client", "usb")
                ),
                MenuStep(
                    keywords = listOf("access control", "mac filter", "mac filtering", "acl"),
                    exclude = listOf("wlan devices", "lan devices")
                )
            )
        ),
        // ZTE — مسار بديل داخل WLAN Basic
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("local network")),
                MenuStep(
                    keywords = listOf("wlan"),
                    exclude = listOf("wlan devices", "wlan status", "wlan setting", "wlan client", "usb")
                ),
                MenuStep(listOf("wlan basic", "basic")),
                MenuStep(
                    keywords = listOf("access control", "mac filter", "mac filtering", "rule configuration", "acl"),
                    exclude = listOf("wlan devices", "lan devices")
                )
            )
        ),
        // ZTE — مسار Security داخل Internet لبعض إصدارات WE
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("internet")),
                MenuStep(listOf("security")),
                MenuStep(listOf("filter criteria", "mac filter", "mac filtering", "access control", "blacklist"))
            )
        ),
        // ZTE — اختصار WLAN Setting من الصفحة الرئيسية
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("wlan setting")),
                MenuStep(
                    keywords = listOf("wlan advanced", "access control", "wlan mac filter", "mac filter"),
                    exclude = listOf("wlan devices")
                ),
                MenuStep(
                    keywords = listOf("access control", "mac filter", "rule configuration"),
                    exclude = listOf("wlan devices")
                )
            )
        ),
        // Huawei DG8045 / HG630 V2 / HG633 / HG658 V2
        MenuChain(
            tag = "HUAWEI",
            steps = listOf(
                MenuStep(listOf("home network")),
                MenuStep(listOf("wlan access", "wlan access rules", "mac filter", "mac filtering"))
            )
        ),
        // Huawei DN8245V-56
        MenuChain(
            tag = "HUAWEI",
            steps = listOf(
                MenuStep(listOf("advanced")),
                MenuStep(listOf("security")),
                MenuStep(listOf("wi-fi mac filtering", "wlan mac filter", "mac filtering", "mac filter"))
            )
        ),
        // TP-Link VN020-F3 / TD-W9970 / Archer
        MenuChain(
            tag = "TP",
            steps = listOf(
                MenuStep(listOf("advanced")),
                MenuStep(listOf("wireless", "security")),
                MenuStep(listOf("mac filtering", "access control", "wireless mac filtering"))
            )
        ),
        // عام لأي موديل تاني
        MenuChain(
            tag = "ALL",
            steps = listOf(
                MenuStep(listOf("security", "wireless", "network")),
                MenuStep(listOf("filter criteria", "mac filter", "mac filtering", "access control", "blacklist"))
            )
        )
    )

    private val wifiMenuChains: List<MenuChain> = listOf(
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("local network")),
                MenuStep(
                    keywords = listOf("wlan"),
                    exclude = listOf("wlan devices", "wlan status", "wlan setting")
                ),
                MenuStep(listOf("wlan basic", "wlan ssid", "ssid configuration", "basic"))
            )
        ),
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("wlan setting")),
                MenuStep(listOf("wlan basic", "wlan ssid", "ssid configuration", "basic"))
            )
        ),
        MenuChain(
            tag = "HUAWEI",
            steps = listOf(
                MenuStep(listOf("home network")),
                MenuStep(listOf("wlan settings", "wi-fi settings", "wlan"))
            )
        ),
        MenuChain(
            tag = "TP",
            steps = listOf(
                MenuStep(listOf("advanced", "wireless")),
                MenuStep(listOf("wlan", "basic settings", "wireless settings", "wlan basic"))
            )
        ),
        MenuChain(
            tag = "ALL",
            steps = listOf(
                MenuStep(listOf("network", "wi-fi", "wifi")),
                MenuStep(listOf("wlan", "wireless", "ssid"))
            )
        )
    )

    private val rebootMenuChains: List<MenuChain> = listOf(
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("management & diagnosis", "management", "administration")),
                MenuStep(listOf("system management")),
                MenuStep(listOf("device management", "reboot", "restart"))
            )
        ),
        MenuChain(
            tag = "HUAWEI",
            steps = listOf(
                MenuStep(listOf("maintain", "maintenance")),
                MenuStep(listOf("device management", "system", "reboot"))
            )
        ),
        MenuChain(
            tag = "ALL",
            steps = listOf(
                MenuStep(listOf("advanced", "system tools", "system")),
                MenuStep(listOf("system tools", "maintenance", "management")),
                MenuStep(listOf("reboot", "restart", "إعادة التشغيل"))
            )
        )
    )

    private val dslMenuChains: List<MenuChain> = listOf(
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("internet", "management & diagnosis")),
                MenuStep(listOf("status", "dsl", "wan")),
                MenuStep(listOf("dsl", "xdsl", "vdsl", "line status"))
            )
        ),
        MenuChain(
            tag = "HUAWEI",
            steps = listOf(
                MenuStep(listOf("internet", "maintain", "status")),
                MenuStep(listOf("dsl information", "line information", "xdsl", "dsl"))
            )
        ),
        MenuChain(
            tag = "ALL",
            steps = listOf(
                MenuStep(listOf("status", "advanced")),
                MenuStep(listOf("dsl", "wan", "internet status"))
            )
        )
    )

    private val devicesMenuChains: List<MenuChain> = listOf(
        MenuChain(
            tag = "ZTE",
            steps = listOf(
                MenuStep(listOf("home", "topology")),
                MenuStep(listOf("wlan devices", "device list"))
            )
        ),
        MenuChain(
            tag = "HUAWEI",
            steps = listOf(
                MenuStep(listOf("home network")),
                MenuStep(listOf("lan devices", "wlan devices", "connected devices", "device list"))
            )
        ),
        MenuChain(
            tag = "ALL",
            steps = listOf(
                MenuStep(listOf("local network", "status", "advanced", "network")),
                MenuStep(listOf("connected devices", "dhcp clients", "associated devices", "userdevinfo", "wireless stations", "hosts", "clients", "devices"))
            )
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
        autoAcceptConfirm = true,
        timeoutMs = 55_000L
    ) { session, baseUrl ->
        val authErr = ensureLoggedIn<Unit>(session, routerInfo, baseUrl, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        navigateMenuFirst(
            session = session,
            routerInfo = routerInfo,
            baseUrl = baseUrl,
            action = RouterAction.REBOOT,
            strongKeywords = listOf("reboot", "restart", "إعادة التشغيل", "إعادة تشغيل"),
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
                debugInfo = session.bestOrCurrentDebug("إعادة التشغيل ($res)", routerInfo.brand.name)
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
            timeoutMs = 65_000L
        ) { session, baseUrl ->
            val authErr = ensureLoggedIn<Unit>(session, routerInfo, baseUrl, adminUser, adminPass)
            if (authErr != null) return@withSession authErr

            navigateMenuFirst(
                session = session,
                routerInfo = routerInfo,
                baseUrl = baseUrl,
                action = RouterAction.MAC_FILTER,
                strongKeywords = macFilterStrongKeywords,
                menuChains = macFilterMenuChains
            )

            expandAllMacSections(session)

            val labelName = deviceName.trim()
                .replace(Regex("[^A-Za-z0-9_\\- ]"), "")
                .take(20)
                .ifBlank { "Block_${mac.takeLast(5).replace(":", "")}" }

            var status = ""
            for (step in 0 until 5) {
                status = decodeJsString(session.eval(macFilterActionJs(mac, block, labelName)))
                when (status) {
                    "MODE_APPLIED" -> {
                        delay(1300)
                        expandAllMacSections(session)
                    }
                    "OPENED_NEW_FORM" -> delay(1100)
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
                    debugInfo = session.bestOrCurrentDebug("فك الحظر (غير موجود بالجدول)", routerInfo.brand.name)
                )
                else -> AutomationResult.NeedsManualAction(
                    RouterAction.MAC_FILTER,
                    "واجهة فلتر MAC في هذا الموديل لم تطابق الأزرار التلقائية ($status).",
                    debugInfo = session.bestOrCurrentDebug(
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
        timeoutMs = 65_000L
    ) { session, baseUrl ->
        val authErr = ensureLoggedIn<List<String>>(session, routerInfo, baseUrl, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        navigateMenuFirst(
            session = session,
            routerInfo = routerInfo,
            baseUrl = baseUrl,
            action = RouterAction.MAC_FILTER,
            strongKeywords = macFilterStrongKeywords,
            menuChains = macFilterMenuChains
        )

        expandAllMacSections(session)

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

        val isFilterPage = macFilterStrongKeywords.any { textLow.contains(it) } ||
            (macFilterPageKeywords.any { textLow.contains(it) } && (
                textLow.contains("mode") || textLow.contains("rule") ||
                    textLow.contains("enable") || textLow.contains("new item") ||
                    textLow.contains("add") || textLow.contains("delete")
                )) ||
            session.currentUrl.lowercase(Locale.US).contains("macfilter") ||
            session.currentUrl.lowercase(Locale.US).contains("blacklist")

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
                debugInfo = session.bestOrCurrentDebug("سحب قائمة الحظر", routerInfo.brand.name)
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
            timeoutMs = 58_000L
        ) { session, baseUrl ->
            val authErr = ensureLoggedIn<Unit>(session, routerInfo, baseUrl, adminUser, adminPass)
            if (authErr != null) return@withSession authErr

            navigateMenuFirst(
                session = session,
                routerInfo = routerInfo,
                baseUrl = baseUrl,
                action = RouterAction.WIFI,
                strongKeywords = listOf("ssid name", "essid", "wpa passphrase", "wlan ssid configuration", "wlan basic", "wlan settings", "wireless settings"),
                menuChains = wifiMenuChains
            )
            delay(650)

            val res = decodeJsString(session.eval(wifiUpdateJs(cleanSsid, password, hidden)))
            when (res) {
                "WIFI_UPDATED" -> AutomationResult.Success(
                    Unit,
                    "تم إرسال إعدادات الواي فاي الجديدة للراوتر — قد يفصل الاتصال ثوانٍ أثناء التطبيق."
                )
                else -> AutomationResult.NeedsManualAction(
                    RouterAction.WIFI,
                    "واجهة إعدادات الواي فاي في هذا الموديل لم تطابق الحقول التلقائية ($res).",
                    debugInfo = session.bestOrCurrentDebug("تعديل الواي فاي ($res)", routerInfo.brand.name)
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
        timeoutMs = 55_000L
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

        session.waitForInitialDom(maxWaitMs = 4000L)
        harvestCurrentView(defaultType = "")

        val wlanRes = smartClickStep(session, listOf("wlan devices", "wireless devices"), emptyList(), maxWaitMs = 2600L)
        if (wlanRes.clicked) harvestCurrentView(defaultType = "Wi-Fi")

        val lanRes = smartClickStep(session, listOf("lan devices", "ethernet devices", "wired devices"), emptyList(), maxWaitMs = 2600L)
        if (lanRes.clicked) harvestCurrentView(defaultType = "LAN")

        if (collected.isEmpty()) {
            navigateMenuFirst(
                session = session,
                routerInfo = routerInfo,
                baseUrl = baseUrl,
                action = RouterAction.DEVICES,
                strongKeywords = listOf("wlan device list", "device list", "lan devices", "connected devices", "userdevinfo", "dhcp client", "wireless stations"),
                menuChains = devicesMenuChains
            )
            delay(750)
            harvestCurrentView(defaultType = "")
            if (smartClickStep(session, listOf("wlan devices"), emptyList(), maxWaitMs = 2200L).clicked) {
                harvestCurrentView(defaultType = "Wi-Fi")
            }
            if (smartClickStep(session, listOf("lan devices"), emptyList(), maxWaitMs = 2200L).clicked) {
                harvestCurrentView(defaultType = "LAN")
            }
        }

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
                debugInfo = session.bestOrCurrentDebug("سحب الأجهزة", routerInfo.brand.name)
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
        timeoutMs = 55_000L
    ) { session, baseUrl ->
        val authErr = ensureLoggedIn<RouterDslSnapshot>(session, routerInfo, baseUrl, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        navigateMenuFirst(
            session = session,
            routerInfo = routerInfo,
            baseUrl = baseUrl,
            action = RouterAction.DSL_INFO,
            strongKeywords = listOf("snr margin", "attenuation", "attainable rate", "downstream line rate", "dslinfo"),
            menuChains = dslMenuChains
        )
        delay(650)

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
                debugInfo = session.bestOrCurrentDebug("قراءة خط DSL", routerInfo.brand.name)
            )
        } else {
            AutomationResult.Success(parsed, "تمت قراءة بيانات الخط من الراوتر بنجاح.")
        }
    }

    private suspend fun expandAllMacSections(session: AutomationWebSession) {
        if (decodeJsString(session.eval(pageCheckJs(macFilterPageKeywords))) != "MATCH") {
            session.addTrace("EXP:SKIP")
            return
        }
        for (pass in 0 until 3) {
            val res = decodeJsString(session.eval(expandMacSectionJs()))
            session.addTrace("EXP${pass + 1}:$res")
            if (res == "NONE" || res == "EXPANDED:0") break
            delay(1000)
            session.waitForNoLoading(maxWaitMs = 2200L)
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
        timeoutMs: Long = 58_000L,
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
                        debugInfo = session.bestOrCurrentDebug("خطأ برمجي", routerInfo.brand.name)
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

        var needsLogin = false
        var gotContent = false
        for (attempt in 0 until 16) {
            val state = decodeJsJson(session.eval(pageStateJs()))
            if (state?.optBoolean("hasPw") == true) {
                needsLogin = true
                gotContent = true
                break
            }
            val innerLen = state?.optInt("innerLen") ?: 0
            val frames = state?.optInt("frames") ?: 0
            val menus = state?.optInt("clickables") ?: 0
            if (innerLen > 40 || frames > 0 || menus >= 5) {
                gotContent = true
                if (attempt >= 2) break
            }
            delay(450)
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

        var stillLogin = true
        for (attempt in 0 until 16) {
            delay(450)
            val state = decodeJsJson(session.eval(pageStateJs()))
            if (state != null && !state.optBoolean("hasPw") && state.optInt("innerLen") > 30) {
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
            session.waitForNoLoading(maxWaitMs = 2500L)
            delay(500)
            null
        }
    }

    private fun orderChains(brandName: String, chains: List<MenuChain>): List<MenuChain> {
        val b = brandName.uppercase(Locale.US)
        val matched = chains.filter { it.tag != "ALL" && b.contains(it.tag) }
        val generic = chains.filter { it.tag == "ALL" }
        val others = chains.filterNot { it.tag == "ALL" || b.contains(it.tag) }
        return matched + generic + others
    }

    private data class ClickOutcome(
        val clicked: Boolean,
        val changed: Boolean,
        val trace: String
    )

    /**
     * يضغط على أعمق عنصر داخلي أولاً (<span> / <p> / <a> جوه <li>) بدل ما <li> يخطف الضغطة،
     * ولو الصفحة متغيّرتش بيجرّب تلقائياً الأب (parent) ثم الابن (child) لو كانوا مختلفين.
     */
    private suspend fun smartClickStep(
        session: AutomationWebSession,
        keywords: List<String>,
        exclude: List<String>,
        maxWaitMs: Long = 3_400L
    ): ClickOutcome {
        val beforeSig = session.readInnerSignature()
        val firstRes = decodeJsString(session.eval(clickMenuItemJs(keywords, exclude, "inner")))
        if (!firstRes.startsWith("CLICKED")) {
            return ClickOutcome(clicked = false, changed = false, trace = "MISS(${keywords.first()})")
        }

        var changed = session.waitForDomChange(beforeSig, maxWaitMs = maxWaitMs)
        val sb = StringBuilder("$firstRes(${if (changed) "CHG" else "NOCHG"})")

        if (!changed) {
            val midSig = session.readInnerSignature()
            if (midSig.isNotBlank() && midSig != beforeSig) {
                changed = true
            } else {
                for (altMode in listOf("parent", "child")) {
                    val altRes = decodeJsString(session.eval(clickMenuItemJs(keywords, exclude, altMode)))
                    if (!altRes.startsWith("CLICKED")) continue
                    val altChanged = session.waitForDomChange(beforeSig, maxWaitMs = 2_200L)
                    sb.append("|${altMode.take(1).uppercase(Locale.US)}:$altRes(${if (altChanged) "CHG" else "NOCHG"})")
                    if (altChanged) {
                        changed = true
                        break
                    }
                }
            }
        }
        return ClickOutcome(clicked = true, changed = changed, trace = sb.toString())
    }

    private suspend fun navigateMenuFirst(
        session: AutomationWebSession,
        routerInfo: RouterInfo,
        baseUrl: String,
        action: RouterAction,
        strongKeywords: List<String>,
        menuChains: List<MenuChain>
    ) {
        if (decodeJsString(session.eval(pageCheckJs(strongKeywords))) == "MATCH") {
            session.addTrace("ALREADY_MATCH")
            return
        }

        val homeSig = session.readInnerSignature()
        var anyPageMoved = false
        val ordered = orderChains(routerInfo.brand.name, menuChains)
        val openPath = mutableListOf<String>()

        for ((cIdx, chain) in ordered.withIndex()) {
            // تجنّب إعادة الضغط على Local Network -> WLAN لو هم مفتوحين فعلاً
            var startIdx = 0
            while (
                startIdx < chain.steps.size - 1 &&
                startIdx < openPath.size &&
                chain.steps[startIdx].keywords.first().equals(openPath[startIdx], ignoreCase = true)
            ) {
                startIdx++
            }

            var stepsMovedInChain = 0
            for (sIdx in startIdx until chain.steps.size) {
                val step = chain.steps[sIdx]
                var outcome = smartClickStep(session, step.keywords, step.exclude)

                // لو خطوة في نص السلسلة فاتت، ادّي AJAX مهلة وجرّب مرة كمان
                if (!outcome.clicked && (stepsMovedInChain > 0 || sIdx > 0)) {
                    delay(700)
                    session.waitForNoLoading(maxWaitMs = 1800L)
                    outcome = smartClickStep(session, step.keywords, step.exclude)
                }

                // لو تجاوزنا خطوة محفوظة لكن الصفحة ما بقتش شايفاها، ارجع من أول السلسلة
                if (!outcome.clicked && sIdx == startIdx && startIdx > 0) {
                    openPath.clear()
                    var restarted = false
                    for (rIdx in 0 until chain.steps.size) {
                        val rStep = chain.steps[rIdx]
                        val rOut = smartClickStep(session, rStep.keywords, rStep.exclude)
                        session.addTrace("C${cIdx + 1}S${rIdx + 1}:${rOut.trace}")
                        if (!rOut.clicked) break
                        stepsMovedInChain++
                        if (rOut.changed) {
                            anyPageMoved = true
                            restarted = true
                            while (openPath.size > rIdx) openPath.removeAt(openPath.lastIndex)
                            openPath.add(rStep.keywords.first())
                            session.captureDeepestSnapshot(routerInfo.brand.name)
                        }
                        if (decodeJsString(session.eval(pageCheckJs(strongKeywords))) == "MATCH") {
                            session.addTrace("MATCHED")
                            session.captureDeepestSnapshot(routerInfo.brand.name)
                            return
                        }
                    }
                    if (!restarted) break else break
                }

                session.addTrace("C${cIdx + 1}S${sIdx + 1}:${outcome.trace}")

                if (!outcome.clicked) {
                    break
                }

                stepsMovedInChain++
                if (outcome.changed || session.readInnerSignature() != homeSig) {
                    anyPageMoved = true
                    while (openPath.size > sIdx) openPath.removeAt(openPath.lastIndex)
                    openPath.add(step.keywords.first())
                    session.captureDeepestSnapshot(routerInfo.brand.name)
                }

                if (decodeJsString(session.eval(pageCheckJs(strongKeywords))) == "MATCH") {
                    session.addTrace("MATCHED")
                    session.captureDeepestSnapshot(routerInfo.brand.name)
                    return
                }
            }
            if (stepsMovedInChain >= 1 && anyPageMoved) {
                session.captureDeepestSnapshot(routerInfo.brand.name)
            }
        }

        val directOut = smartClickStep(session, strongKeywords, emptyList(), maxWaitMs = 3_000L)
        if (directOut.clicked) {
            session.addTrace("DIR:${directOut.trace}")
            if (directOut.changed) anyPageMoved = true
            session.captureDeepestSnapshot(routerInfo.brand.name)
            if (decodeJsString(session.eval(pageCheckJs(strongKeywords))) == "MATCH") return
        }

        if (anyPageMoved) {
            session.addTrace("SKIP_FALLBACK_MOVED")
            return
        }

        val driver = RouterDriverFactory.forBrand(routerInfo.brand)
        val candidates = driver.candidatePaths(action).filter { it.isNotBlank() && it != "/" }
        for (path in candidates) {
            val loaded = session.load("$baseUrl$path")
            if (!loaded) {
                session.addTrace("URL_FAIL:$path")
                continue
            }
            session.waitForInitialDom(maxWaitMs = 2500L)
            if (session.readInnerSignature() != homeSig) {
                session.captureDeepestSnapshot(routerInfo.brand.name)
            }
            if (decodeJsString(session.eval(pageCheckJs(strongKeywords))) == "MATCH") {
                session.addTrace("URL_OK:$path")
                return
            }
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
          var loading = false;
          var h = 2166136261;
          var ready = document.readyState || '';
          function mix(str) {
            var step = str.length > 4000 ? Math.floor(str.length / 2000) : 1;
            for (var hi = 0; hi < str.length; hi += step) {
              h ^= str.charCodeAt(hi);
              h = Math.imul ? Math.imul(h, 16777619) : ((h * 16777619) | 0);
            }
          }
          function isShown(doc, el) {
            if (!el) return false;
            var cur = el;
            var win = doc.defaultView || window;
            while (cur && cur.nodeType === 1) {
              var st = win.getComputedStyle ? win.getComputedStyle(cur) : null;
              if (st && (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') === 0)) {
                return false;
              }
              cur = cur.parentElement;
            }
            return true;
          }
          function scan(doc, depth) {
            if (!doc || depth > 3) return;
            try {
              if (doc.body) {
                var inner = (doc.body.innerText || '').trim();
                var norm = inner.replace(/\s+/g, ' ');
                innerLen += inner.length;
                textLen += (doc.body.textContent || '').trim().length;
                htmlLen += (doc.body.innerHTML || '').length;
                mix(norm);
              }
              clickables += doc.querySelectorAll('a, button, li, [role="tab"], [role="button"]').length;
              var pws = doc.querySelectorAll('input[type="password"]');
              for (var i = 0; i < pws.length; i++) {
                var pw = pws[i];
                if (isShown(doc, pw) && !pw.disabled) { hasPw = true; }
              }
              var loaders = doc.querySelectorAll('#loading, #waitLoading, #blackMask, #div_loading, #mask, .loading, .spinner');
              for (var l = 0; l < loaders.length; l++) {
                var lr = loaders[l].getBoundingClientRect ? loaders[l].getBoundingClientRect() : null;
                if (isShown(doc, loaders[l]) && lr && lr.width > 12 && lr.height > 12) { loading = true; }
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
            loading: loading,
            sig: innerLen + '|' + (h >>> 0),
            ready: ready
          });
        })();
    """.trimIndent()

    private fun extractMenuSummaryJs(): String = """
        (function() {
          var seen = {};
          var items = [];
          function isShown(doc, el) {
            var cur = el;
            var win = doc.defaultView || window;
            while (cur && cur.nodeType === 1) {
              var st = win.getComputedStyle ? win.getComputedStyle(cur) : null;
              if (st && (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') === 0)) return false;
              cur = cur.parentElement;
            }
            return true;
          }
          function scan(doc, depth) {
            if (!doc || depth > 3) return;
            try {
              var els = doc.querySelectorAll('a, button, li, [role="tab"], h1, h2, h3, span[id], p[id]');
              for (var i = 0; i < els.length && items.length < 28; i++) {
                if (!isShown(doc, els[i])) continue;
                var t = (els[i].innerText || '').trim().replace(/\s+/g, ' ');
                if (t.length < 2 || t.length > 34) continue;
                if (/^\d{4}-\d{2}-\d{2}/.test(t) || /^\d+$/.test(t)) continue;
                if (t === 'On' || t === 'Off') continue;
                if (!seen[t]) {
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

    private fun inspectMacTargetsJs(): String = """
        (function() {
          var needles = ['wlan advanced', 'wlan basic', 'access control', 'mac filter', 'mac filtering', 'blacklist', 'acl'];
          var out = [];
          var seen = {};
          function isVis(doc, el) {
            var cur = el;
            var win = doc.defaultView || window;
            while (cur && cur.nodeType === 1) {
              var st = win.getComputedStyle ? win.getComputedStyle(cur) : null;
              if (st && (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') === 0)) return false;
              cur = cur.parentElement;
            }
            return true;
          }
          function shortEl(el) {
            if (!el) return '';
            var t = (el.tagName || '').toLowerCase();
            var id = el.id ? ('#' + el.id) : '';
            var cls = (el.className && typeof el.className === 'string') ? ('.' + el.className.trim().split(/\s+/).slice(0, 2).join('.')) : '';
            return (t + id + cls).slice(0, 38);
          }
          function scan(doc, depth) {
            if (!doc || depth > 3 || out.length >= 6) return;
            try {
              var all = doc.querySelectorAll('a, button, li, span, p, div, h1, h2, h3, h4, label, td');
              for (var i = 0; i < all.length && out.length < 6; i++) {
                var el = all[i];
                var txt = ((el.innerText || el.textContent || '') + '').trim().replace(/\s+/g, ' ');
                if (txt.length < 3 || txt.length > 44) continue;
                var low = txt.toLowerCase();
                var hit = false;
                for (var n = 0; n < needles.length; n++) {
                  if (low.indexOf(needles[n]) !== -1) { hit = true; break; }
                }
                if (!hit) continue;
                var key = shortEl(el) + ':' + low;
                if (seen[key]) continue;
                seen[key] = true;
                var r = el.getBoundingClientRect ? el.getBoundingClientRect() : {width:0,height:0};
                var oc = (el.hasAttribute && el.hasAttribute('onclick')) ? '1' : '0';
                var hr = (el.getAttribute && el.getAttribute('href')) ? el.getAttribute('href').slice(0, 24) : '';
                var ch = el.firstElementChild ? shortEl(el.firstElementChild) : '-';
                var pa = el.parentElement ? shortEl(el.parentElement) : '-';
                out.push(txt + ' => ' + shortEl(el) + '[v:' + (isVis(doc, el) ? 1 : 0) + ',' + Math.round(r.width) + 'x' + Math.round(r.height) + ',oc:' + oc + (hr ? ',hr:' + hr : '') + ',p:' + pa + ',c:' + ch + ']');
              }
              var fr = doc.querySelectorAll('iframe, frame');
              for (var f = 0; f < fr.length; f++) {
                try { scan(fr[f].contentDocument, depth + 1); } catch (e) {}
              }
            } catch (e) {}
          }
          scan(document, 0);
          return out.join(' ;; ');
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
                    var inner = (doc.body.innerText || '').trim();
                    all += ' ' + (inner.length > 0 ? inner : (doc.body.textContent || '')).slice(0, 35000);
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

    private fun clickMenuItemJs(keywords: List<String>, exclude: List<String>, clickMode: String): String {
        val kwJson = JSONArray(keywords.map { it.lowercase(Locale.US) }).toString()
        val exclJson = JSONArray(exclude.map { it.lowercase(Locale.US) }).toString()
        val modeEsc = jsEsc(clickMode)
        return """
            (function() {
              var kws = $kwJson;
              var excl = $exclJson;
              var mode = '$modeEsc';
              var best = null;
              var bestScore = -1;
              var bestDepth = -1;

              function fireClick(el) {
                try {
                  var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                  if (el.scrollIntoView) el.scrollIntoView({block:'center', inline:'center'});
                  el.dispatchEvent(new win.MouseEvent('mouseover', {bubbles:true, cancelable:true}));
                  el.dispatchEvent(new win.MouseEvent('mouseenter', {bubbles:false, cancelable:true}));
                  if (win.PointerEvent) {
                    el.dispatchEvent(new win.PointerEvent('pointerdown', {bubbles:true, cancelable:true, pointerType:'mouse'}));
                  }
                  el.dispatchEvent(new win.MouseEvent('mousedown', {bubbles:true, cancelable:true}));
                  if (win.PointerEvent) {
                    el.dispatchEvent(new win.PointerEvent('pointerup', {bubbles:true, cancelable:true, pointerType:'mouse'}));
                  }
                  el.dispatchEvent(new win.MouseEvent('mouseup', {bubbles:true, cancelable:true}));
                } catch (e) {}
                try { el.click(); return true; } catch (e) { return false; }
              }

              function isTrulyVisible(doc, el) {
                var cur = el;
                var win = doc.defaultView || window;
                while (cur && cur.nodeType === 1) {
                  var st = win.getComputedStyle ? win.getComputedStyle(cur) : null;
                  if (st && (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') === 0)) {
                    return false;
                  }
                  cur = cur.parentElement;
                }
                return true;
              }

              function getDepth(el) {
                var d = 0, p = el;
                while (p) { d++; p = p.parentElement; }
                return d;
              }

              function scan(doc, depthOffset) {
                if (!doc || depthOffset > 3) return;
                var win = doc.defaultView || window;
                var items = doc.querySelectorAll('a, button, input[type="button"], input[type="submit"], li, span, p, div, label, b, strong, [role="tab"], [role="button"], h1, h2, h3, h4, td');
                for (var i = 0; i < items.length; i++) {
                  var el = items[i];
                  if (!isTrulyVisible(doc, el)) continue;
                  var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                  if (rect && rect.width <= 0 && rect.height <= 0 && el.offsetParent === null) continue;

                  var tag = (el.tagName || '').toUpperCase();
                  var hasOnClick = el.hasAttribute && el.hasAttribute('onclick');
                  if ((tag === 'DIV' || tag === 'TD') && el.children && el.children.length > 3 && !hasOnClick) continue;

                  var rawTxt = (el.innerText || '').trim();
                  if (!rawTxt) rawTxt = (el.value || '').trim();
                  if (!rawTxt && (tag === 'A' || tag === 'BUTTON' || tag === 'INPUT')) rawTxt = (el.textContent || '').trim();
                  var txt = rawTxt.replace(/\s+/g, ' ').toLowerCase();
                  var elId = (el.getAttribute('id') || '');
                  var meta = ((el.getAttribute('href') || '') + ' ' + elId + ' ' + (el.getAttribute('title') || '') + ' ' + (el.getAttribute('onclick') || '')).toLowerCase();
                  if (txt.length > 44) continue;

                  var hasBad = false;
                  for (var ex = 0; ex < excl.length; ex++) {
                    if (txt.indexOf(excl[ex]) !== -1) { hasBad = true; break; }
                  }
                  if (hasBad) continue;

                  var role = (el.getAttribute && (el.getAttribute('role') || '')).toLowerCase();
                  var st = win.getComputedStyle ? win.getComputedStyle(el) : null;
                  var tagBoost = 0;
                  if (tag === 'A' || tag === 'BUTTON' || (tag === 'INPUT' && (el.type === 'button' || el.type === 'submit')) || role === 'tab' || role === 'button') tagBoost += 12;
                  if (hasOnClick) tagBoost += 10;
                  if (/^(mm|sm|ssm|c\d|tab|menu)/i.test(elId)) tagBoost += 6;
                  if (st && st.cursor === 'pointer') tagBoost += 4;

                  var rectBoost = (rect && rect.width > 1 && rect.height > 1) ? 4 : 0;
                  var elDepth = depthOffset * 30 + getDepth(el);

                  for (var k = 0; k < kws.length; k++) {
                    var kw = kws[k];
                    var score = -1;
                    if (txt === kw) score = 100 - k;
                    else if (txt.length > 0 && txt.indexOf(kw) !== -1) score = 72 - k - Math.min(20, Math.max(0, txt.length - kw.length));
                    else if (meta.indexOf(kw) !== -1 && (tag === 'A' || tag === 'BUTTON' || tag === 'LI' || hasOnClick)) score = 40 - k;
                    if (score < 0) continue;

                    var total = score + tagBoost + rectBoost;
                    if (total > bestScore || (total === bestScore && elDepth > bestDepth)) {
                      bestScore = total;
                      bestDepth = elDepth;
                      best = el;
                    }
                  }
                }
                var frames = doc.querySelectorAll('iframe, frame');
                for (var f = 0; f < frames.length; f++) {
                  try { scan(frames[f].contentDocument, depthOffset + 1); } catch (e) {}
                }
              }

              scan(document, 0);
              if (!best) return 'NOT_FOUND';

              var target = best;
              var last = null;
              try { last = window.__rpLastClicked || null; } catch (e) {}

              if (mode === 'parent') {
                var p = best.parentElement;
                var picked = null;
                for (var up = 0; up < 2 && p; up++) {
                  var pt = (p.tagName || '').toUpperCase();
                  var ptxt = ((p.innerText || p.textContent || '') + '').trim().replace(/\s+/g, ' ');
                  if (ptxt.length <= 60 && (pt === 'LI' || pt === 'A' || pt === 'BUTTON' || pt === 'DIV' || pt === 'TD' || pt === 'P' || (p.hasAttribute && p.hasAttribute('onclick')) || p.id)) {
                    if (p !== last && p !== best) { picked = p; break; }
                  }
                  p = p.parentElement;
                }
                if (!picked) return 'SAME';
                target = picked;
              } else if (mode === 'child') {
                var kids = best.querySelectorAll('a, button, span, p, div, label, b, strong');
                var pickedKid = null;
                for (var ki = kids.length - 1; ki >= 0; ki--) {
                  var kd = kids[ki];
                  var kdoc = kd.ownerDocument || document;
                  if (!isTrulyVisible(kdoc, kd)) continue;
                  var ktxt = ((kd.innerText || kd.textContent || '') + '').trim();
                  if (ktxt.length >= 2 && kd !== last && kd !== best) { pickedKid = kd; break; }
                }
                if (!pickedKid) return 'SAME';
                target = pickedKid;
              }

              try { window.__rpLastClicked = target; } catch (e) {}
              var idPart = target.id ? ('#' + target.id) : '';
              var txtPart = ((target.innerText || target.textContent || '') + '').trim().replace(/\s+/g, ' ').slice(0, 22);
              return fireClick(target) ? ('CLICKED:' + target.tagName.toLowerCase() + idPart + ':' + txtPart) : 'CLICK_ERR';
            })();
        """.trimIndent()
    }

    private fun expandMacSectionJs(): String = """
        (function() {
          var targets = [
            'access control - mode',
            'access control - rule',
            'mode configuration',
            'rule configuration',
            'access control',
            'wi-fi mac filtering',
            'wlan access rules',
            'mac filter',
            'wlan filtering',
            'acl'
          ];
          var clickedCount = 0;
          var seenText = {};

          function isShown(doc, el) {
            var cur = el;
            var win = doc.defaultView || window;
            while (cur && cur.nodeType === 1) {
              var st = win.getComputedStyle ? win.getComputedStyle(cur) : null;
              if (st && (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') === 0)) return false;
              cur = cur.parentElement;
            }
            return true;
          }

          function isNextSiblingOpen(doc, el) {
            var sib = el.nextElementSibling || (el.parentElement ? el.parentElement.nextElementSibling : null);
            if (!sib) return false;
            if (!isShown(doc, sib)) return false;
            var r = sib.getBoundingClientRect ? sib.getBoundingClientRect() : null;
            if (r && r.height > 24 && sib.querySelectorAll('input, select, table, button').length > 0) {
              return true;
            }
            return false;
          }

          function scan(doc, depth) {
            if (!doc || depth > 3) return;
            var headers = doc.querySelectorAll('h1, h2, h3, h4, div, p, span, legend, a');
            for (var i = 0; i < headers.length; i++) {
              var el = headers[i];
              if (!isShown(doc, el)) continue;
              if (el.closest && el.closest('ul, nav, #mainNavigator')) continue;
              if (el.tagName === 'DIV' && el.children && el.children.length > 3) continue;

              var txt = ((el.innerText || el.textContent || '') + '').trim().replace(/\s+/g, ' ').toLowerCase();
              if (txt.length < 3 || txt.length > 56) continue;
              if (seenText[txt]) continue;

              var matched = false;
              for (var t = 0; t < targets.length; t++) {
                if (txt.indexOf(targets[t]) !== -1) { matched = true; break; }
              }
              if (!matched) continue;

              if (isNextSiblingOpen(doc, el)) {
                seenText[txt] = true;
                continue;
              }
              var cls = ((el.className || '') + '').toLowerCase();
              if (cls.indexOf('minus') !== -1 || cls.indexOf('unfold') !== -1) {
                seenText[txt] = true;
                continue;
              }

              seenText[txt] = true;
              try {
                if (el.scrollIntoView) el.scrollIntoView({block:'center'});
                el.click();
                clickedCount++;
              } catch (e) {}
            }
            var frames = doc.querySelectorAll('iframe, frame');
            for (var f = 0; f < frames.length; f++) {
              try { scan(frames[f].contentDocument, depth + 1); } catch (e) {}
            }
          }

          scan(document, 0);
          return clickedCount > 0 ? ('EXPANDED:' + clickedCount) : 'NONE';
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
                var cur = el;
                var win = doc.defaultView || window;
                while (cur && cur.nodeType === 1) {
                  var st = win.getComputedStyle ? win.getComputedStyle(cur) : null;
                  if (st && (st.display === 'none' || st.visibility === 'hidden')) return false;
                  cur = cur.parentElement;
                }
                return true;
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
                var cur = el;
                var win = doc.defaultView || window;
                while (cur && cur.nodeType === 1) {
                  var st = win.getComputedStyle ? win.getComputedStyle(cur) : null;
                  if (st && (st.display === 'none' || st.visibility === 'hidden')) return false;
                  cur = cur.parentElement;
                }
                return true;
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

                var enableChecks = doc.querySelectorAll('#EnableMacFilter, input[type="checkbox"][id*="enable" i], input[type="checkbox"][name*="enable" i]');
                for (var ec = 0; ec < enableChecks.length; ec++) {
                  if (isUsable(doc, enableChecks[ec]) && !enableChecks[ec].checked) {
                    var ecLbl = ((enableChecks[ec].id || '') + ' ' + ((enableChecks[ec].parentElement && (enableChecks[ec].parentElement.innerText || enableChecks[ec].parentElement.textContent)) || '')).toLowerCase();
                    if (ecLbl.indexOf('mac') !== -1 || ecLbl.indexOf('filter') !== -1 || ecLbl.indexOf('access') !== -1 || ecLbl.indexOf('enable') !== -1) {
                      enableChecks[ec].click();
                    }
                  }
                }

                if (bodyNorm.indexOf(targetPlain) !== -1) {
                  return 'ALREADY_PRESENT';
                }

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
                var inner = (doc.body.innerText || '').trim();
                texts.push((inner.length > 0 ? inner : (doc.body.textContent || '')).slice(0, 30000));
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
        private val traceSteps = mutableListOf<String>()
        private var deepestDebugSnapshot: String = ""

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

        fun addTrace(step: String) {
            if (traceSteps.size < 26) traceSteps.add(step)
        }

        private fun traceText(): String = traceSteps.joinToString(" > ")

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

        suspend fun readInnerSignature(): String {
            val state = decodeJsJson(eval(pageStateJs(), timeoutMs = 1500L))
            return state?.optString("sig").orEmpty()
        }

        suspend fun waitForInitialDom(maxWaitMs: Long = 3_500L) {
            val steps = (maxWaitMs / 350L).toInt().coerceAtLeast(1)
            for (i in 0 until steps) {
                val state = decodeJsJson(eval(pageStateJs(), timeoutMs = 1500L))
                val innerLen = state?.optInt("innerLen") ?: 0
                val loading = state?.optBoolean("loading") == true
                if (innerLen > 60 && !loading && i >= 1) return
                delay(350)
            }
        }

        suspend fun waitForNoLoading(maxWaitMs: Long = 2_500L) {
            val steps = (maxWaitMs / 300L).toInt().coerceAtLeast(1)
            for (i in 0 until steps) {
                val state = decodeJsJson(eval(pageStateJs(), timeoutMs = 1500L))
                if (state?.optBoolean("loading") != true) return
                delay(300)
            }
        }

        suspend fun waitForDomChange(prevSig: String, maxWaitMs: Long = 3_400L): Boolean {
            val steps = (maxWaitMs / 350L).toInt().coerceAtLeast(1)
            var changedSeen = false
            var lastSig = prevSig
            for (i in 0 until steps) {
                delay(350)
                val state = decodeJsJson(eval(pageStateJs(), timeoutMs = 1500L)) ?: continue
                val curSig = state.optString("sig")
                val loading = state.optBoolean("loading")
                if (curSig.isNotBlank() && curSig != prevSig && !loading) {
                    if (changedSeen && curSig == lastSig) return true
                    changedSeen = true
                    lastSig = curSig
                }
            }
            return changedSeen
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

        suspend fun captureDeepestSnapshot(brand: String) {
            deepestDebugSnapshot = buildDebug("آخر صفحة مفتوحة", brand)
        }

        suspend fun bestOrCurrentDebug(stage: String, brand: String): String {
            val cur = buildDebug(stage, brand)
            return if (deepestDebugSnapshot.isNotBlank() && !cur.contains("inner:0/")) {
                "$cur\n[أعمق صفحة]: ${deepestDebugSnapshot.substringAfter("| الرابط: ").ifBlank { deepestDebugSnapshot }}"
            } else cur
        }

        suspend fun buildDebug(stage: String, brand: String): String {
            val title = runCatching { webView.title.orEmpty() }.getOrDefault("")
            val state = decodeJsJson(eval(pageStateJs(), timeoutMs = 2500L))
            val menus = decodeJsString(eval(extractMenuSummaryJs(), timeoutMs = 2000L))
            val targets = decodeJsString(eval(inspectMacTargetsJs(), timeoutMs = 2000L))
            val hasPw = state?.optBoolean("hasPw")
            val frames = state?.optInt("frames") ?: 0
            val innerLen = state?.optInt("innerLen") ?: 0
            val textLen = state?.optInt("textLen") ?: 0
            val htmlLen = state?.optInt("htmlLen") ?: 0
            val attached = webView.parent != null
            val trace = traceText()
            return "المرحلة: $stage | النوع: $brand | الرابط: ${currentUrl.ifBlank { "-" }} | العنوان: ${title.ifBlank { "-" }} | دخول: ${if (hasPw == true) "نعم" else "لا"} | Attached: $attached | Frames: $frames | inner:$innerLen/txt:$textLen/html:$htmlLen" +
                (if (trace.isNotBlank()) " | الخطوات: $trace" else "") +
                (if (targets.isNotBlank()) " | تفاصيل: $targets" else "") +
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
