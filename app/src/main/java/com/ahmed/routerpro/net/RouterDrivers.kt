package com.ahmed.routerpro.net

import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterBrand

interface RouterDriver {
    val label: String
    val tipArabic: String
    fun actionPath(action: RouterAction): String
    fun autofillJs(user: String, pass: String): String
}

private fun jsEsc(value: String): String = value
    .replace("\\", "\\\\")
    .replace("'", "\\'")
    .replace("\n", "")
    .replace("\r", "")

private fun baseAutofillJs(
    user: String,
    pass: String,
    extraUserSelectors: List<String>,
    extraPassSelectors: List<String>
): String {
    val u = jsEsc(user)
    val p = jsEsc(pass)
    val uSel = (extraUserSelectors + listOf("input[name*=\"user\" i]", "input[id*=\"user\" i]", "input[type=\"text\"]"))
        .joinToString(", ")
    val pSel = (extraPassSelectors + listOf("input[name*=\"pass\" i]", "input[id*=\"pass\" i]", "input[type=\"password\"]"))
        .joinToString(", ")
    return """
        (function() {
          var u = document.querySelector('$uSel');
          var p = document.querySelector('$pSel');
          if (u) { u.focus(); u.value = '$u'; u.dispatchEvent(new Event('input', {bubbles:true})); u.dispatchEvent(new Event('change', {bubbles:true})); }
          if (p) { p.focus(); p.value = '$p'; p.dispatchEvent(new Event('input', {bubbles:true})); p.dispatchEvent(new Event('change', {bubbles:true})); }
          return (u || p) ? 'OK' : 'NOT_FOUND';
        })();
    """.trimIndent()
}

object HuaweiDriver : RouterDriver {
    override val label = "مشغّل Huawei"
    override val tipArabic = "يدعم DG8045 / DN8245V / DN8245X6 / HG630 عبر صفحة الراوتر المدمجة مع ملء تلقائي."
    override fun actionPath(action: RouterAction): String = when (action) {
        RouterAction.HOME -> "/"
        RouterAction.WIFI -> "/html/bbsp/wlan/wlansettings.asp"
        RouterAction.DEVICES -> "/html/bbsp/userdevinfo/userdevinfo.asp"
        RouterAction.MAC_FILTER -> "/html/bbsp/wlanmacfilter/wlanmacfilter.asp"
        RouterAction.SPEED_LIMIT -> "/html/bbsp/wlan/wlansettings.asp"
        RouterAction.DSL_INFO -> "/html/amp/dslinfo/dslinfo.asp"
        RouterAction.DNS -> "/html/bbsp/dhcpservercfg/dhcp2.asp"
        RouterAction.WAN_PPPOE -> "/html/bbsp/wan/wan.asp"
        RouterAction.REBOOT -> "/html/ssmp/reset/reset.asp"
        RouterAction.FACTORY_RESET -> "/html/ssmp/restore/restore.asp"
    }
    override fun autofillJs(user: String, pass: String): String =
        baseAutofillJs(user, pass, listOf("#txt_Username", "#Username"), listOf("#txt_Password", "#Password"))
}

object ZteDriver : RouterDriver {
    override val label = "مشغّل ZTE"
    override val tipArabic = "يدعم ZXHN H168N / H108N / H188A مع ملء تلقائي لحقول الدخول."
    override fun actionPath(action: RouterAction): String = "/"
    override fun autofillJs(user: String, pass: String): String =
        baseAutofillJs(user, pass, listOf("#Frm_Username", "#UserName"), listOf("#Frm_Password", "#Password"))
}

object TpLinkDriver : RouterDriver {
    override val label = "مشغّل TP-Link"
    override val tipArabic = "يدعم TD-W9960 / VN020-F3 / Archer VR عبر الواجهة الذكية."
    override fun actionPath(action: RouterAction): String = "/"
    override fun autofillJs(user: String, pass: String): String =
        baseAutofillJs(user, pass, listOf("#userName", "#pc-login-user"), listOf("#pcPassword", "#pc-login-password"))
}

object GenericRouterDriver : RouterDriver {
    override val label = "الوضع العام الذكي"
    override val tipArabic = "متوافق مع أي راوتر منزلي عبر صفحة الراوتر الداخلية مع شريط أدوات سريع."
    override fun actionPath(action: RouterAction): String = "/"
    override fun autofillJs(user: String, pass: String): String =
        baseAutofillJs(user, pass, emptyList(), emptyList())
}

object RouterDriverFactory {
    fun forBrand(brand: RouterBrand): RouterDriver = when (brand) {
        RouterBrand.HUAWEI -> HuaweiDriver
        RouterBrand.ZTE -> ZteDriver
        RouterBrand.TPLINK -> TpLinkDriver
        else -> GenericRouterDriver
    }
}
