package com.ahmed.routerpro.net

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.net.http.SslError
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
    data class NeedsAuth(val message: String) : AutomationResult<Nothing>()
    data class NeedsManualAction(val action: RouterAction, val message: String) : AutomationResult<Nothing>()
    data class Failed(val message: String) : AutomationResult<Nothing>()
}

data class RouterLiveDevice(
    val ip: String,
    val mac: String,
    val hostName: String = ""
)

data class RouterDslSnapshot(
    val downRateKbps: Int,
    val downMaxKbps: Int,
    val upRateKbps: Int,
    val downSnrDb: Double,
    val downAttnDb: Double
)

object RouterAutomationEngine {

    private val ipv4Regex = Regex("""\b(?:10|172|192)\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""")
    private val macRegex = Regex("""\b(?:[0-9A-Fa-f]{2}[:\-]){5}[0-9A-Fa-f]{2}\b""")

    /**
     * إعادة تشغيل الراوتر فعلياً بعد تأكيد صريح من المستخدم.
     */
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
    ) { session ->
        val authErr = ensureLoggedIn<Unit>(session, routerInfo, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        navigateToAction(
            session = session,
            routerInfo = routerInfo,
            action = RouterAction.REBOOT,
            parentKeywords = listOf("management", "system", "maintenance", "admin", "advanced", "الإدارة", "النظام"),
            targetKeywords = listOf("reboot", "restart", "reset", "إعادة التشغيل", "إعادة تشغيل")
        )

        val res = decodeJsString(session.eval(rebootClickJs()))
        when (res) {
            "REBOOT_TRIGGERED" -> AutomationResult.Success(
                Unit,
                "تم إرسال أمر إعادة التشغيل للراوتر — هيفصل ويرجع خلال دقيقة تقريباً."
            )
            else -> AutomationResult.NeedsManualAction(
                RouterAction.REBOOT,
                "لم نتمكن من تأكيد زر إعادة التشغيل في هذا الموديل — تم فتح صفحة إعادة التشغيل لإتمامها بضغطة واحدة."
            )
        }
    }

    /**
     * حظر أو فك حظر جهاز فعلياً عبر MAC Filter في صفحة الراوتر.
     */
    suspend fun setMacBlock(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String,
        macAddress: String,
        block: Boolean
    ): AutomationResult<Unit> {
        val mac = normalizeMac(macAddress)
            ?: return AutomationResult.Failed("عنوان MAC غير صالح أو غير متاح لهذا الجهاز")

        return withSession(
            context = context,
            routerInfo = routerInfo,
            adminUser = adminUser,
            adminPass = adminPass,
            autoAcceptConfirm = true
        ) { session ->
            val authErr = ensureLoggedIn<Unit>(session, routerInfo, adminUser, adminPass)
            if (authErr != null) return@withSession authErr

            navigateToAction(
                session = session,
                routerInfo = routerInfo,
                action = RouterAction.MAC_FILTER,
                parentKeywords = listOf("security", "wlan", "wifi", "local network", "network", "الأمان", "الشبكة"),
                targetKeywords = listOf("mac filter", "macfilter", "access control", "blacklist", "filter", "حظر")
            )

            val firstAttempt = decodeJsString(session.eval(macFilterActionJs(mac, block)))
            val finalStatus = if (firstAttempt == "OPENED_NEW_FORM") {
                delay(800)
                decodeJsString(session.eval(macFilterActionJs(mac, block)))
            } else {
                firstAttempt
            }

            when (finalStatus) {
                "BLOCK_SUBMITTED" -> AutomationResult.Success(Unit, "تم إرسال أمر حظر الجهاز ($mac) للراوتر.")
                "ALREADY_PRESENT" -> AutomationResult.Success(Unit, "العنوان ($mac) موجود بالفعل في قائمة الحظر.")
                "UNBLOCK_SUBMITTED" -> AutomationResult.Success(Unit, "تم إرسال أمر فك الحظر عن ($mac).")
                "NOT_FOUND" -> AutomationResult.NeedsManualAction(
                    RouterAction.MAC_FILTER,
                    "لم نعثر على العنوان ($mac) داخل قائمة الحظر — افتح صفحة الفلتر للمراجعة."
                )
                else -> AutomationResult.NeedsManualAction(
                    RouterAction.MAC_FILTER,
                    "واجهة فلتر MAC في هذا الموديل مختلفة — تم فتح الصفحة الجاهزة لإتمام العملية."
                )
            }
        }
    }

    /**
     * تحديث اسم شبكة الواي فاي / كلمة المرور / إخفاء الشبكة مباشرة في الراوتر.
     */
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
            autoAcceptConfirm = true
        ) { session ->
            val authErr = ensureLoggedIn<Unit>(session, routerInfo, adminUser, adminPass)
            if (authErr != null) return@withSession authErr

            navigateToAction(
                session = session,
                routerInfo = routerInfo,
                action = RouterAction.WIFI,
                parentKeywords = listOf("wlan", "wireless", "wifi", "local network", "network", "الواي فاي"),
                targetKeywords = listOf("wlan basic", "wlan settings", "wireless settings", "ssid", "basic", "wifi")
            )

            val res = decodeJsString(session.eval(wifiUpdateJs(cleanSsid, password, hidden)))
            when (res) {
                "WIFI_UPDATED" -> AutomationResult.Success(
                    Unit,
                    "تم إرسال إعدادات الواي فاي الجديدة للراوتر — قد يفصل الاتصال ثوانٍ أثناء التطبيق."
                )
                else -> AutomationResult.NeedsManualAction(
                    RouterAction.WIFI,
                    "واجهة إعدادات الواي فاي في هذا الموديل مختلفة — تم نسخ الباسورد وفتح الصفحة للتطبيق اليدوي."
                )
            }
        }
    }

    /**
     * سحب قائمة الأجهزة المتصلة الحقيقية (IP + MAC + اسم الجهاز إن وجد) من صفحة الراوتر.
     */
    suspend fun readConnectedDevices(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String
    ): AutomationResult<List<RouterLiveDevice>> = withSession(
        context = context,
        routerInfo = routerInfo,
        adminUser = adminUser,
        adminPass = adminPass
    ) { session ->
        val authErr = ensureLoggedIn<List<RouterLiveDevice>>(session, routerInfo, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        navigateToAction(
            session = session,
            routerInfo = routerInfo,
            action = RouterAction.DEVICES,
            parentKeywords = listOf("status", "local network", "network", "lan", "home", "الحالة"),
            targetKeywords = listOf("connected", "userdevinfo", "client", "dhcp", "attached", "hosts", "devices", "الأجهزة")
        )

        val payload = decodeJsJson(session.eval(extractRowsJs()))
        val rows = payload?.optJSONArray("rows") ?: JSONArray()
        val found = linkedMapOf<String, RouterLiveDevice>()

        fun consumeLine(line: String, splitPipe: Boolean) {
            val macMatch = macRegex.find(line)?.value ?: return
            val mac = normalizeMac(macMatch) ?: return
            val ip = ipv4Regex.find(line)?.value.orEmpty()
            val name = if (splitPipe) {
                line.split(" | ")
                    .map { it.trim() }
                    .firstOrNull { cell ->
                        cell.isNotBlank() &&
                            cell.length in 2..40 &&
                            !ipv4Regex.containsMatchIn(cell) &&
                            !macRegex.containsMatchIn(cell) &&
                            cell.none { it == ':' }
                    }
                    .orEmpty()
            } else ""
            val existing = found[mac]
            if (existing == null || (existing.ip.isBlank() && ip.isNotBlank()) || (existing.hostName.isBlank() && name.isNotBlank())) {
                found[mac] = RouterLiveDevice(
                    ip = ip.ifBlank { existing?.ip.orEmpty() },
                    mac = mac,
                    hostName = name.ifBlank { existing?.hostName.orEmpty() }
                )
            }
        }

        for (i in 0 until rows.length()) {
            consumeLine(rows.optString(i).trim(), splitPipe = true)
        }
        if (found.isEmpty()) {
            payload?.optString("text").orEmpty().lineSequence().forEach { line ->
                consumeLine(line.trim(), splitPipe = false)
            }
        }

        if (found.isEmpty()) {
            AutomationResult.NeedsManualAction(
                RouterAction.DEVICES,
                "لم نعثر على جدول أجهزة بـ MAC في هذه الصفحة — تم فتح صفحة الأجهزة داخل الراوتر."
            )
        } else {
            AutomationResult.Success(
                found.values.toList(),
                "تم سحب ${found.size} جهاز بعناوين MAC من الراوتر."
            )
        }
    }

    /**
     * قراءة بيانات خط DSL/VDSL الفعلية من صفحة الراوتر.
     */
    suspend fun readDslStats(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String
    ): AutomationResult<RouterDslSnapshot> = withSession(
        context = context,
        routerInfo = routerInfo,
        adminUser = adminUser,
        adminPass = adminPass
    ) { session ->
        val authErr = ensureLoggedIn<RouterDslSnapshot>(session, routerInfo, adminUser, adminPass)
        if (authErr != null) return@withSession authErr

        navigateToAction(
            session = session,
            routerInfo = routerInfo,
            action = RouterAction.DSL_INFO,
            parentKeywords = listOf("status", "internet", "wan", "diagnostics", "الحالة"),
            targetKeywords = listOf("dslinfo", "dsl", "xdsl", "vdsl", "adsl", "line status", "wan status")
        )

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
                "لم نستطع قراءة أرقام الخط تلقائياً في هذا الموديل — تم فتح صفحة الخط للمراجعة."
            )
        } else {
            AutomationResult.Success(parsed, "تمت قراءة بيانات الخط من الراوتر بنجاح.")
        }
    }

    private suspend fun <T> withSession(
        context: Context,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String,
        autoAcceptConfirm: Boolean = false,
        timeoutMs: Long = 32_000L,
        block: suspend (AutomationWebSession) -> AutomationResult<T>
    ): AutomationResult<T> {
        if (!isPrivateBaseUrl(routerInfo.baseUrl)) {
            return AutomationResult.Failed("عنوان الراوتر غير محلي أو غير آمن.")
        }
        return withContext(Dispatchers.Main) {
            val outcome = withTimeoutOrNull(timeoutMs) {
                val session = AutomationWebSession(context, adminUser, adminPass, autoAcceptConfirm)
                try {
                    block(session)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AutomationResult.Failed("تعذر تنفيذ العملية: ${e.message ?: "خطأ غير متوقع"}")
                } finally {
                    session.dispose()
                }
            }
            outcome ?: AutomationResult.NeedsManualAction(
                action = RouterAction.HOME,
                message = "استغرق الراوتر وقتاً طويلاً للرد — افتح صفحة الراوتر لإكمال العملية."
            )
        }
    }

    private suspend fun <T> ensureLoggedIn(
        session: AutomationWebSession,
        routerInfo: RouterInfo,
        adminUser: String,
        adminPass: String
    ): AutomationResult<T>? {
        val base = routerInfo.baseUrl.trimEnd('/')
        val driver = RouterDriverFactory.forBrand(routerInfo.brand)

        val loaded = session.load("$base/")
        if (!loaded) {
            return AutomationResult.Failed("تعذر الوصول إلى صفحة الراوتر — تأكد أنك متصل بالواي فاي الخاص به.")
        }
        delay(650)

        val needsLogin = decodeJsString(session.eval(hasPasswordFieldJs())) == "YES"
        if (!needsLogin) return null

        if (adminUser.isBlank() || adminPass.isBlank()) {
            return AutomationResult.NeedsAuth("احفظ اسم المستخدم وكلمة مرور صفحة الراوتر في تبويب الأدوات أولاً.")
        }

        val submitStatus = decodeJsString(session.eval(loginAndSubmitJs(driver.autofillJs(adminUser, adminPass))))
        if (submitStatus == "NO_FORM") {
            return AutomationResult.NeedsManualAction(
                RouterAction.HOME,
                "لم نعثر على نموذج تسجيل الدخول — افتح صفحة الراوتر وسجّل الدخول مرة واحدة."
            )
        }

        delay(2200)
        val stillLogin = decodeJsString(session.eval(hasPasswordFieldJs())) == "YES"
        return if (stillLogin) {
            AutomationResult.NeedsAuth("فشل تسجيل الدخول التلقائي — تأكد من كلمة مرور الراوتر أو عدم وجود رمز تحقق.")
        } else {
            null
        }
    }

    private suspend fun navigateToAction(
        session: AutomationWebSession,
        routerInfo: RouterInfo,
        action: RouterAction,
        parentKeywords: List<String>,
        targetKeywords: List<String>
    ) {
        val base = routerInfo.baseUrl.trimEnd('/')
        val driver = RouterDriverFactory.forBrand(routerInfo.brand)
        val candidates = driver.candidatePaths(action).filter { it.isNotBlank() && it != "/" }

        var firstValidPath: String? = null
        for (path in candidates) {
            val loaded = session.load("$base$path")
            if (!loaded) continue
            delay(850)
            val state = decodeJsString(session.eval(pageCheckJs(targetKeywords)))
            if (state == "MATCH") return
            if (state == "OK" && firstValidPath == null) {
                firstValidPath = path
            }
        }
        if (firstValidPath != null) {
            session.load("$base$firstValidPath")
            delay(900)
            return
        }

        // تنقل على خطوتين للقوائم المنسدلة أو الفرعية (ZTE / TP-Link / Generic)
        val directClick = decodeJsString(session.eval(clickMenuItemJs(targetKeywords)))
        if (directClick == "CLICKED") {
            delay(1400)
            return
        }
        val parentClick = decodeJsString(session.eval(clickMenuItemJs(parentKeywords)))
        if (parentClick == "CLICKED") {
            delay(950)
            val subClick = decodeJsString(session.eval(clickMenuItemJs(targetKeywords)))
            if (subClick == "CLICKED") {
                delay(1400)
            }
        }
    }

    private fun isPrivateBaseUrl(baseUrl: String): Boolean {
        val uri = runCatching { Uri.parse(baseUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        if (scheme != "http" && scheme != "https") return false
        return RouterDetector.isPrivateHost(uri.host)
    }

    private fun normalizeMac(raw: String): String? {
        val hex = raw.trim().uppercase(Locale.US).filter { it in '0'..'9' || it in 'A'..'F' }
        if (hex.length != 12) return null
        if (hex == "000000000000" || hex == "FFFFFFFFFFFF") return null
        return hex.chunked(2).joinToString(":")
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

    private fun pageCheckJs(keywords: List<String>): String {
        val kwJson = JSONArray(keywords.map { it.lowercase(Locale.US) }).toString()
        return """
            (function() {
              try {
                var txt = ((document.body && document.body.innerText) || '').toLowerCase();
                var title = (document.title || '').toLowerCase();
                var all = title + ' ' + txt;
                if (all.trim().length < 15 && document.querySelectorAll('iframe, frame').length === 0) return 'MISSING';
                if (title.indexOf('404') !== -1 || all.indexOf('404 not found') !== -1 || all.indexOf('page cannot be found') !== -1) return 'MISSING';
                var kws = $kwJson;
                for (var i = 0; i < kws.length; i++) {
                  if (all.indexOf(kws[i]) !== -1) return 'MATCH';
                }
                return 'OK';
              } catch (e) { return 'OK'; }
            })();
        """.trimIndent()
    }

    private fun hasPasswordFieldJs(): String = """
        (function() {
          function check(doc, depth) {
            if (!doc || depth > 2) return false;
            var pw = doc.querySelector('input[type="password"]');
            if (pw) {
              var r = pw.getBoundingClientRect();
              if (r.width > 0 && r.height > 0) return true;
            }
            var frames = doc.querySelectorAll('iframe, frame');
            for (var i = 0; i < frames.length; i++) {
              try { if (check(frames[i].contentDocument, depth + 1)) return true; } catch (e) {}
            }
            return false;
          }
          return check(document, 0) ? 'YES' : 'NO';
        })();
    """.trimIndent()

    private fun loginAndSubmitJs(driverAutofillJs: String): String {
        val autofillExpr = driverAutofillJs.trim().removeSuffix(";")
        return """
            (function() {
              var fillResult = (function() { return $autofillExpr })();
              function clickSubmit(doc, depth) {
                if (!doc || depth > 2) return false;
                var btn = doc.querySelector('#loginbutton, #Btn_Login, #LoginId, #btnLogin, #pc-login-btn, input[type="submit"], button[type="submit"]');
                if (!btn) {
                  var list = doc.querySelectorAll('button, input[type="button"]');
                  for (var j = 0; j < list.length; j++) {
                    var txt = (list[j].innerText || list[j].value || '').toLowerCase();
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
              function scan(doc, depth) {
                if (!doc || depth > 2) return false;
                var items = doc.querySelectorAll('a, button, li, span[role="button"], div[role="button"]');
                for (var k = 0; k < kws.length; k++) {
                  var kw = kws[k];
                  for (var i = 0; i < items.length; i++) {
                    var el = items[i];
                    var txt = ((el.innerText || el.textContent || '') + '').trim().toLowerCase();
                    var meta = ((el.getAttribute('href') || '') + ' ' + (el.getAttribute('id') || '') + ' ' + (el.getAttribute('onclick') || '')).toLowerCase();
                    if (txt.length <= 42 && (txt.indexOf(kw) !== -1 || meta.indexOf(kw) !== -1)) {
                      el.click();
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
              return scan(document, 0) ? 'CLICKED' : 'NOT_FOUND';
            })();
        """.trimIndent()
    }

    private fun rebootClickJs(): String = """
        (function() {
          function tryClick(doc, depth) {
            if (!doc || depth > 2) return false;
            var direct = doc.querySelector('#btnReboot, #Frm_Reboot, #btn_reboot');
            if (direct) { direct.click(); return true; }
            var els = doc.querySelectorAll('button, input[type="button"], input[type="submit"], a');
            for (var i = 0; i < els.length; i++) {
              var el = els[i];
              var label = ((el.innerText || el.value || '') + ' ' + (el.id || '') + ' ' + (el.name || '')).toLowerCase();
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
              function isVisible(el) {
                if (!el) return false;
                var r = el.getBoundingClientRect();
                return r.width > 0 && r.height > 0 && !el.disabled;
              }
              function collectDocs(doc, out, depth) {
                if (!doc || depth > 2) return;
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
                if (isVisible(ssidEl)) { setVal(ssidEl, '$ssidEsc'); changed = true; }
                if ('$passEsc'.length >= 8 && isVisible(passEl)) { setVal(passEl, '$passEsc'); changed = true; }
                if (!changed) continue;
                var hideEl = doc.querySelector('#wlHide, #ESSIDHideEnable, input[type="checkbox"][id*="hide" i], input[type="checkbox"][name*="hide" i]');
                if (hideEl && isVisible(hideEl)) {
                  var want = ${if (hidden) "true" else "false"};
                  if (hideEl.checked !== want) hideEl.click();
                }
                var saveBtn = doc.querySelector('#btnApplySubmit, #btnApply_ex, #btnApply, #Btn_Apply, input[type="submit"], button[type="submit"]');
                if (!saveBtn) {
                  var btns = doc.querySelectorAll('button, input[type="button"]');
                  for (var s = 0; s < btns.length; s++) {
                    var st = ((btns[s].innerText || btns[s].value || '') + ' ' + (btns[s].id || '')).toLowerCase();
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

    private fun macFilterActionJs(mac: String, block: Boolean): String {
        val macEsc = jsEsc(mac.lowercase(Locale.US))
        val macPlain = jsEsc(mac.replace(":", "").lowercase(Locale.US))
        return """
            (function() {
              var targetMac = '$macEsc';
              var targetPlain = '$macPlain';
              var doBlock = ${if (block) "true" else "false"};

              function collectDocs(doc, out, depth) {
                if (!doc || depth > 2) return;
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
                } catch (e) {}
              }

              var docs = [];
              collectDocs(document, docs, 0);

              for (var d = 0; d < docs.length; d++) {
                var doc = docs[d];
                var bodyLow = ((doc.body && doc.body.innerText) || '').toLowerCase();
                var bodyNorm = bodyLow.replace(/[:\-]/g, '');

                if (!doBlock) {
                  var rows = doc.querySelectorAll('tr, li');
                  for (var r = 0; r < rows.length; r++) {
                    var rt = (rows[r].innerText || '').toLowerCase().replace(/[:\-]/g, '');
                    if (rt.indexOf(targetPlain) !== -1) {
                      var btns = rows[r].querySelectorAll('button, input[type="button"], a');
                      for (var b = 0; b < btns.length; b++) {
                        var bt = ((btns[b].innerText || btns[b].value || '') + ' ' + (btns[b].id || '') + ' ' + (btns[b].className || '')).toLowerCase();
                        if (bt.indexOf('del') !== -1 || bt.indexOf('rem') !== -1 || bt.indexOf('حذف') !== -1 || bt.indexOf('إلغاء') !== -1) {
                          btns[b].click();
                          return 'UNBLOCK_SUBMITTED';
                        }
                      }
                    }
                  }
                  continue;
                }

                if (bodyNorm.indexOf(targetPlain) !== -1) {
                  return 'ALREADY_PRESENT';
                }

                var macInputs = doc.querySelectorAll('#SourceMACAddress, #Frm_MacAddress, input[id*="mac" i], input[name*="mac" i], input[placeholder*=":" i]');
                var visibleMacs = [];
                for (var m = 0; m < macInputs.length; m++) {
                  var el = macInputs[m];
                  var rect = el.getBoundingClientRect();
                  if ((el.type === 'text' || !el.type) && rect.width > 0 && rect.height > 0 && !el.disabled) {
                    visibleMacs.push(el);
                  }
                }

                if (visibleMacs.length === 0) {
                  var newBtn = doc.querySelector('#Newbutton, #btnAdd, #Btn_Add');
                  if (newBtn) { newBtn.click(); return 'OPENED_NEW_FORM'; }
                  var newBtns = doc.querySelectorAll('button, input[type="button"], a');
                  for (var n = 0; n < newBtns.length; n++) {
                    var nt = ((newBtns[n].innerText || newBtns[n].value || '') + ' ' + (newBtns[n].id || '')).toLowerCase();
                    if (nt.indexOf('new') !== -1 || nt.indexOf('add') !== -1 || nt.indexOf('create') !== -1 || nt.indexOf('إضافة') !== -1) {
                      newBtns[n].click();
                      return 'OPENED_NEW_FORM';
                    }
                  }
                  continue;
                }

                var enableChecks = doc.querySelectorAll('#EnableMacFilter, input[type="checkbox"][id*="enable" i], input[type="checkbox"][name*="enable" i]');
                if (enableChecks.length > 0 && !enableChecks[0].checked) {
                  enableChecks[0].click();
                }

                var modeSelect = doc.querySelector('#FilterMode, select[id*="mode" i], select[name*="mode" i], select[id*="policy" i]');
                if (modeSelect) {
                  for (var o = 0; o < modeSelect.options.length; o++) {
                    var ot = (modeSelect.options[o].text || '').toLowerCase();
                    if (ot.indexOf('black') !== -1 || ot.indexOf('deny') !== -1 || ot.indexOf('block') !== -1 || ot.indexOf('حظر') !== -1) {
                      modeSelect.selectedIndex = o;
                      modeSelect.dispatchEvent(new Event('change', {bubbles:true}));
                      break;
                    }
                  }
                }

                if (visibleMacs.length >= 6 && visibleMacs[0].maxLength === 2) {
                  var parts = targetMac.split(':');
                  for (var p = 0; p < 6; p++) {
                    setVal(visibleMacs[p], parts[p]);
                  }
                } else {
                  setVal(visibleMacs[0], targetMac.toUpperCase());
                }

                var saveBtn = doc.querySelector('#btnApply_ex, #btnApply, #Btn_Apply, button[type="submit"], input[type="submit"]');
                if (!saveBtn) {
                  var saveBtns = doc.querySelectorAll('button, input[type="button"]');
                  for (var s = 0; s < saveBtns.length; s++) {
                    var st = ((saveBtns[s].innerText || saveBtns[s].value || '') + ' ' + (saveBtns[s].id || '')).toLowerCase();
                    if ((st.indexOf('apply') !== -1 || st.indexOf('save') !== -1 || st.indexOf('submit') !== -1 || st.indexOf('ok') !== -1 || st.indexOf('حفظ') !== -1 || st.indexOf('تطبيق') !== -1) &&
                        st.indexOf('cancel') === -1 && st.indexOf('del') === -1) {
                      saveBtn = saveBtns[s];
                      break;
                    }
                  }
                }
                if (saveBtn) { saveBtn.click(); return 'BLOCK_SUBMITTED'; }
                return 'NO_SAVE_BTN';
              }
              return doBlock ? 'NO_CONTROLS' : 'NOT_FOUND';
            })();
        """.trimIndent()
    }

    private fun extractRowsJs(): String = """
        (function() {
          var rows = [];
          var texts = [];
          var macRe = /(?:[0-9A-Fa-f]{2}[:\-]){5}[0-9A-Fa-f]{2}/;
          function collect(doc, depth) {
            if (!doc || depth > 2) return;
            try {
              if (doc.body && doc.body.innerText) {
                texts.push(doc.body.innerText.slice(0, 25000));
              }
              var trs = doc.querySelectorAll('tr');
              for (var i = 0; i < trs.length && rows.length < 300; i++) {
                var cells = trs[i].querySelectorAll('td, th');
                var parts = [];
                for (var c = 0; c < cells.length; c++) {
                  var t = (cells[c].innerText || '').trim().replace(/\s+/g, ' ');
                  if (t) parts.push(t);
                }
                if (parts.length > 0) rows.push(parts.join(' | '));
              }
              if (rows.length === 0) {
                var cards = doc.querySelectorAll('li, div[class*="device" i], div[class*="client" i], div[class*="item" i]');
                for (var k = 0; k < cards.length && rows.length < 150; k++) {
                  var ct = (cards[k].innerText || '').trim().replace(/\s+/g, ' ');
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

    @SuppressLint("SetJavaScriptEnabled")
    private class AutomationWebSession(
        context: Context,
        private val adminUser: String,
        private val adminPass: String,
        private val autoAcceptConfirm: Boolean
    ) {
        private var onFinished: ((String) -> Unit)? = null
        private var onError: ((String) -> Unit)? = null
        private var authAttempted = false

        val webView: WebView = WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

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
                    webView.loadUrl(url)
                }
            }
            return ok == true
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

        fun dispose() {
            onFinished = null
            onError = null
            runCatching {
                CookieManager.getInstance().flush()
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.removeAllViews()
                webView.destroy()
            }
        }
    }
}
