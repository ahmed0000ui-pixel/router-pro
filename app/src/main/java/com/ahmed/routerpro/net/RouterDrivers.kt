package com.ahmed.routerpro.net

import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterBrand

interface RouterDriver {
    val label: String
    val tipArabic: String
    fun actionPath(action: RouterAction): String
    fun candidatePaths(action: RouterAction): List<String> = listOf(actionPath(action))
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
          function setVal(el, val) {
            if (!el) return;
            try {
              var setter = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value').set;
              if (setter) setter.call(el, val); else el.value = val;
            } catch (e) { el.value = val; }
            try {
              el.focus();
              el.dispatchEvent(new Event('input', {bubbles:true}));
              el.dispatchEvent(new Event('change', {bubbles:true}));
            } catch (e) {}
          }
          function fillDoc(doc) {
            if (!doc) return false;
            var u = doc.querySelector('$uSel');
            var p = doc.querySelector('$pSel');
            if (u) setVal(u, '$u');
            if (p) setVal(p, '$p');
            return !!(u || p);
          }
          if (fillDoc(document)) return 'OK';
          var frames = document.querySelectorAll('iframe, frame');
          for (var i = 0; i < frames.length; i++) {
            try {
              if (fillDoc(frames[i].contentDocument)) return 'OK';
            } catch (e) {}
          }
          return 'NOT_FOUND';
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

    override fun candidatePaths(action: RouterAction): List<String> = when (action) {
        RouterAction.WIFI -> listOf(
            "/html/bbsp/wlan/wlansettings.asp",
            "/html/amp/wlanbasic/WlanBasic.asp",
            "/html/amp/wlanbasic/simplewificfg.asp"
        )
        RouterAction.DEVICES -> listOf(
            "/html/bbsp/userdevinfo/userdevinfo.asp",
            "/html/bbsp/userdevinfo/netapp.asp"
        )
        RouterAction.MAC_FILTER -> listOf(
            "/html/bbsp/wlanmacfilter/wlanmacfilter.asp",
            "/html/bbsp/macfilter/macfilter.asp"
        )
        RouterAction.DSL_INFO -> listOf(
            "/html/amp/dslinfo/dslinfo.asp",
            "/html/bbsp/waninfo/waninfo.asp"
        )
        RouterAction.REBOOT -> listOf(
            "/html/ssmp/reset/reset.asp",
            "/html/ssmp/reboot/reboot.asp"
        )
        else -> listOf(actionPath(action))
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
