package com.ahmed.routerpro.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.ahmed.routerpro.model.PppoeBackup
import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterInfo
import com.ahmed.routerpro.net.RouterDetector
import com.ahmed.routerpro.net.RouterDriverFactory

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun RouterWebViewScreen(
    routerInfo: RouterInfo,
    adminUser: String,
    adminPass: String,
    pppoe: PppoeBackup,
    pendingAction: RouterAction?,
    actionNonce: Int
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val driver = remember(routerInfo.brand) { RouterDriverFactory.forBrand(routerInfo.brand) }
    val base = routerInfo.baseUrl.trimEnd('/')

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var desktopMode by remember { mutableStateOf(false) }
    var currentUrl by remember(base) { mutableStateOf("$base/") }
    var lastLoadedUrl by remember { mutableStateOf("") }
    var authAttempted by remember { mutableStateOf(false) }

    LaunchedEffect(actionNonce, pendingAction, base) {
        val action = pendingAction ?: RouterAction.HOME
        val path = driver.actionPath(action)
        val url = "$base$path"
        if (webViewRef != null && (url != lastLoadedUrl || actionNonce > 0)) {
            lastLoadedUrl = url
            currentUrl = url
            authAttempted = false
            webViewRef?.loadUrl(url)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                CookieManager.getInstance().flush()
                webViewRef?.stopLoading()
                webViewRef?.destroy()
                webViewRef = null
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { webViewRef?.takeIf { it.canGoBack() }?.goBack() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "رجوع")
                    }
                    IconButton(onClick = { webViewRef?.takeIf { it.canGoForward() }?.goForward() }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, "تقدم")
                    }
                    IconButton(onClick = { webViewRef?.reload() }) {
                        Icon(Icons.Rounded.Refresh, "تحديث")
                    }
                    IconButton(onClick = { webViewRef?.loadUrl("$base/") }) {
                        Icon(Icons.Rounded.Home, "الرئيسية")
                    }
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            currentUrl.removePrefix("http://").removePrefix("https://"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
                        )
                    }
                    IconButton(onClick = {
                        desktopMode = !desktopMode
                        webViewRef?.settings?.apply {
                            userAgentString = if (desktopMode) {
                                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36"
                            } else null
                            useWideViewPort = true
                            loadWithOverviewMode = true
                        }
                        webViewRef?.reload()
                    }) {
                        Icon(
                            Icons.Rounded.DesktopWindows,
                            "وضع الكمبيوتر",
                            tint = if (desktopMode) AppColors.Cyan else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("$base/")))
                        }
                    }) {
                        Icon(Icons.Rounded.OpenInBrowser, "فتح بالمتصفح")
                    }
                }

                if (progress in 1..99) {
                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth().height(3.dp))
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AssistChip(
                        onClick = {
                            if (adminUser.isBlank() && adminPass.isBlank()) {
                                Toast.makeText(context, "احفظ بيانات دخول الراوتر في تبويب الأدوات أولاً", Toast.LENGTH_SHORT).show()
                            } else {
                                webViewRef?.evaluateJavascript(driver.autofillJs(adminUser, adminPass)) {
                                    Toast.makeText(context, "تم محاولة ملء بيانات الدخول", Toast.LENGTH_SHORT).show()
                                }
                            }
                        },
                        label = { Text("ملء الدخول تلقائياً") },
                        leadingIcon = { Icon(Icons.Rounded.AutoFixHigh, null, Modifier.size(16.dp)) }
                    )
                    if (adminPass.isNotBlank()) {
                        AssistChip(
                            onClick = {
                                clipboard.setText(AnnotatedString(adminPass))
                                Toast.makeText(context, "تم نسخ كلمة مرور الراوتر", Toast.LENGTH_SHORT).show()
                            },
                            label = { Text("نسخ الباسورد") },
                            leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp)) }
                        )
                    }
                    AssistChip(
                        onClick = {
                            clipboard.setText(AnnotatedString("${pppoe.username} / ${pppoe.password}"))
                            Toast.makeText(context, "تم نسخ حساب PPPoE", Toast.LENGTH_SHORT).show()
                        },
                        label = { Text("نسخ PPPoE") }
                    )
                    AssistChip(
                        onClick = { webViewRef?.loadUrl("$base${driver.actionPath(RouterAction.WIFI)}") },
                        label = { Text("الواي فاي") }
                    )
                    AssistChip(
                        onClick = { webViewRef?.loadUrl("$base${driver.actionPath(RouterAction.MAC_FILTER)}") },
                        label = { Text("حظر المتصلين") }
                    )
                    AssistChip(
                        onClick = { webViewRef?.loadUrl("$base${driver.actionPath(RouterAction.DSL_INFO)}") },
                        label = { Text("بيانات الخط") }
                    )
                    AssistChip(
                        onClick = { webViewRef?.loadUrl("$base${driver.actionPath(RouterAction.REBOOT)}") },
                        label = { Text("إعادة التشغيل") }
                    )
                }
            }
        }

        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            progress = newProgress
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (!url.isNullOrBlank()) currentUrl = url
                            authAttempted = false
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
                    lastLoadedUrl = currentUrl
                    loadUrl(currentUrl)
                    webViewRef = this
                }
            }
        )
    }
}
