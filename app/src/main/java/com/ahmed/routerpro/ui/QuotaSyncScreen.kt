package com.ahmed.routerpro.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.ahmed.routerpro.model.QuotaConfig
import com.ahmed.routerpro.net.IspPortal
import com.ahmed.routerpro.net.ParsedQuota
import com.ahmed.routerpro.net.QuotaSyncParser
import kotlinx.coroutines.delay

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun QuotaSyncScreen(
    currentQuota: QuotaConfig,
    darkMode: Boolean,
    onQuotaSynced: (QuotaConfig) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var selectedIsp by remember { mutableStateOf(QuotaSyncParser.portalById(currentQuota.isp)) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(selectedIsp.url) }
    var progress by remember { mutableIntStateOf(0) }
    var pageLoadedNonce by remember { mutableIntStateOf(0) }
    var isExtracting by remember { mutableStateOf(false) }

    var candidate by remember { mutableStateOf<ParsedQuota?>(null) }
    var totalField by remember { mutableStateOf("") }
    var remainField by remember { mutableStateOf("") }
    var renewalField by remember { mutableStateOf(currentQuota.renewalDay.toString()) }

    var showManualOverlay by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var statusHint by remember { mutableStateOf("سجّل دخولك في حساب الشركة مرة واحدة وسيتم التقاط الرصيد تلقائياً") }

    fun applyCandidate(parsed: ParsedQuota) {
        candidate = parsed
        totalField = QuotaSyncParser.formatCleanGb(parsed.totalGb)
        remainField = QuotaSyncParser.formatCleanGb(parsed.remainingGb)
        renewalField = (parsed.renewalDay ?: currentQuota.renewalDay).toString()
        statusHint = parsed.confidenceNote.ifBlank { "تم التقاط البيانات بنجاح — راجعها ثم اضغط حفظ" }
    }

    fun runExtraction(manual: Boolean) {
        val wv = webViewRef ?: return
        isExtracting = true
        wv.evaluateJavascript(QuotaSyncParser.extractionJs) { raw ->
            isExtracting = false
            val obj = QuotaSyncParser.unwrapJsJson(raw)
            if (obj == null) {
                if (manual) Toast.makeText(context, "تعذر قراءة الصفحة حالياً — انتظر اكتمال التحميل", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            val isLogin = obj.optBoolean("isLogin", false)
            val pageText = obj.optString("text", "")
            val url = obj.optString("url", currentUrl)

            if (isLogin && !manual) {
                statusHint = "أكمل تسجيل الدخول في الموقع الرسمي (كلمة المرور لا تُحفظ في التطبيق)"
                return@evaluateJavascript
            }

            val parsed = QuotaSyncParser.parse(pageText, fallbackTotalGb = currentQuota.totalGb)
            if (parsed != null) {
                QuotaSyncParser.detectIspIdFromUrl(url)?.let { detectedId ->
                    selectedIsp = QuotaSyncParser.portalById(detectedId)
                }
                applyCandidate(parsed)
                if (manual) {
                    Toast.makeText(context, "تم العثور على رصيد الباقة! راجعه بالأسفل", Toast.LENGTH_SHORT).show()
                }
            } else if (manual) {
                statusHint = "لم نجد أرقام باقة في الصفحة الحالية — افتح صفحة تفاصيل الباقة أو اضغط لصق/إدخال"
                Toast.makeText(context, "افتح صفحة رصيد الباقة أولاً ثم اضغط قراءة الباقة", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun saveConfirmedQuota() {
        val total = totalField.replace(',', '.').toDoubleOrNull()
        val remain = remainField.replace(',', '.').toDoubleOrNull()
        val renewal = renewalField.filter { it.isDigit() }.toIntOrNull()?.coerceIn(1, 31) ?: currentQuota.renewalDay
        if (total == null || remain == null || total < 1.0 || remain < 0.0) {
            Toast.makeText(context, "تأكد من إدخال أرقام صحيحة للباقة والمتبقي", Toast.LENGTH_SHORT).show()
            return
        }
        val adjustedTotal = maxOf(total, remain)
        val used = (adjustedTotal - remain).coerceAtLeast(0.0)
        val updated = currentQuota.copy(
            planName = candidate?.planName?.ifBlank { null }
                ?: "باقة ${QuotaSyncParser.formatCleanGb(adjustedTotal)} جيجا",
            totalGb = QuotaSyncParser.round2(adjustedTotal),
            usedGb = QuotaSyncParser.round2(used),
            renewalDay = renewal,
            isp = selectedIsp.id,
            lastSyncedAt = System.currentTimeMillis(),
            renewalDateText = candidate?.renewalDateText.orEmpty()
        )
        runCatching { CookieManager.getInstance().flush() }
        onQuotaSynced(updated)
    }

    fun switchPortal(portal: IspPortal) {
        selectedIsp = portal
        currentUrl = portal.url
        candidate = null
        showManualOverlay = false
        statusHint = "جاري فتح موقع ${portal.label} الرسمي..."
        webViewRef?.loadUrl(portal.url)
    }

    LaunchedEffect(pageLoadedNonce) {
        if (pageLoadedNonce > 0 && candidate == null && currentUrl.startsWith("https://")) {
            delay(2200)
            if (candidate == null && !showManualOverlay) {
                runExtraction(manual = false)
            }
        }
    }

    BackHandler {
        if (showManualOverlay) {
            showManualOverlay = false
        } else if (webViewRef?.canGoBack() == true) {
            webViewRef?.goBack()
        } else {
            runCatching { CookieManager.getInstance().flush() }
            onClose()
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

    AmbientGlassBackground(darkTheme = darkMode) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.45f))
            ) {
                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = {
                            runCatching { CookieManager.getInstance().flush() }
                            onClose()
                        }) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "رجوع", tint = MaterialTheme.colorScheme.onSurface)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.Lock, null, tint = AppColors.Emerald, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    "تحديث الباقة الحقيقية",
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 15.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                currentUrl.removePrefix("https://").removePrefix("http://").take(42),
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { webViewRef?.reload() }) {
                            Icon(Icons.Rounded.Refresh, "تحديث", tint = MaterialTheme.colorScheme.onSurface)
                        }
                        IconButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl)))
                            }
                        }) {
                            Icon(Icons.Rounded.OpenInBrowser, "فتح بالمتصفح", tint = MaterialTheme.colorScheme.onSurface)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuotaSyncParser.ispPortals.forEach { portal ->
                            FilterChip(
                                selected = selectedIsp.id == portal.id,
                                onClick = { switchPortal(portal) },
                                label = { Text(portal.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AppColors.Cyan.copy(alpha = 0.22f),
                                    selectedLabelColor = AppColors.Cyan
                                )
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AssistChip(
                            onClick = {
                                showManualOverlay = false
                                runExtraction(manual = true)
                            },
                            label = { Text(if (isExtracting) "جاري القراءة..." else "قراءة الباقة الآن", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Sync, null, tint = AppColors.Emerald, modifier = Modifier.size(16.dp)) }
                        )
                        AssistChip(
                            onClick = { showManualOverlay = !showManualOverlay },
                            label = { Text(if (showManualOverlay) "رجوع للموقع" else "لصق / إدخال يدوي", fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Rounded.Edit, null, tint = AppColors.Cyan, modifier = Modifier.size(16.dp)) }
                        )
                    }

                    if (progress in 1..99) {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier.fillMaxWidth().height(3.dp),
                            color = AppColors.Cyan
                        )
                    }
                }
            }

            Surface(
                color = AppColors.Emerald.copy(alpha = 0.12f),
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = statusHint,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.userAgentString = settings.userAgentString?.replace("; wv", "")
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    progress = newProgress
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val url = request?.url?.toString().orEmpty()
                                    if (url.startsWith("http://") || url.startsWith("https://")) {
                                        return false
                                    }
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    }
                                    return true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) {
                                        currentUrl = url
                                        QuotaSyncParser.detectIspIdFromUrl(url)?.let { id ->
                                            selectedIsp = QuotaSyncParser.portalById(id)
                                        }
                                        pageLoadedNonce++
                                    }
                                }

                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?
                                ) {
                                    // إلغاء صارم لأي شهادة SSL غير موثوقة على المواقع العامة لحماية حساب المستخدم
                                    handler?.cancel()
                                    Toast.makeText(
                                        context,
                                        "تم إيقاف الاتصال لعدم أمان شهادة الموقع",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                            loadUrl(selectedIsp.url)
                            webViewRef = this
                        }
                    }
                )

                if (showManualOverlay) {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        contentColor = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            GlassCard(glowColor = AppColors.Cyan) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.AutoAwesome, null, tint = AppColors.Cyan, modifier = Modifier.size(20.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "استخراج ذكي من نص منسوخ",
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "انسخ سطر الرصيد من موقع الشركة أو تطبيقها (مثال: متبقي 84.2 جيجا من 140 جيجا) والصقه هنا:",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = pasteText,
                                    onValueChange = { pasteText = it },
                                    label = { Text("نص الرصيد") },
                                    minLines = 3,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            val clip = clipboard.getText()?.text.orEmpty()
                                            if (clip.isNotBlank()) {
                                                pasteText = clip
                                                val parsed = QuotaSyncParser.parse(clip, currentQuota.totalGb)
                                                if (parsed != null) {
                                                    applyCandidate(parsed)
                                                    Toast.makeText(context, "تم استخراج الأرقام!", Toast.LENGTH_SHORT).show()
                                                } else {
                                                    Toast.makeText(context, "لم يتم العثور على أرقام GB واضحة", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Rounded.ContentPaste, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("لصق وتحليل")
                                    }
                                    Button(
                                        onClick = {
                                            val parsed = QuotaSyncParser.parse(pasteText, currentQuota.totalGb)
                                            if (parsed != null) {
                                                applyCandidate(parsed)
                                            } else {
                                                Toast.makeText(context, "تأكد أن النص يحتوي على رقم ووحدة مثل 80 GB أو جيجا", Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    ) {
                                        Text("تحليل النص")
                                    }
                                }
                            }

                            GlassCard(glowColor = AppColors.Emerald) {
                                Text(
                                    "إدخال مباشر سريع",
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedTextField(
                                        value = totalField,
                                        onValueChange = { totalField = it },
                                        label = { Text("سعة الباقة (GB)") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = remainField,
                                        onValueChange = { remainField = it },
                                        label = { Text("المتبقي (GB)") },
                                        singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(
                                    value = renewalField,
                                    onValueChange = { renewalField = it.filter { c -> c.isDigit() }.take(2) },
                                    label = { Text("يوم التجديد في الشهر (1 - 31)") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(12.dp))
                                Button(
                                    onClick = { saveConfirmedQuota() },
                                    modifier = Modifier.fillMaxWidth().height(48.dp),
                                    shape = RoundedCornerShape(14.dp)
                                ) {
                                    Icon(Icons.Rounded.CheckCircle, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("حفظ وتحديث العداد الرئيسي", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = candidate != null && !showManualOverlay) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                    border = BorderStroke(1.dp, AppColors.Emerald.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Rounded.CheckCircle, null, tint = AppColors.Emerald, modifier = Modifier.size(19.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "راجع الرصيد قبل الحفظ",
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(onClick = { candidate = null }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Rounded.Close, "إغلاق", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = remainField,
                                onValueChange = { remainField = it },
                                label = { Text("المتبقي GB") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = totalField,
                                onValueChange = { totalField = it },
                                label = { Text("الإجمالي GB") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = renewalField,
                                onValueChange = { renewalField = it.filter { c -> c.isDigit() }.take(2) },
                                label = { Text("التجديد") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.width(82.dp)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    val oldRemain = remainField.replace(',', '.').toDoubleOrNull()
                                    val total = totalField.replace(',', '.').toDoubleOrNull()
                                    if (oldRemain != null && total != null && total >= oldRemain) {
                                        val swapped = QuotaSyncParser.round2((total - oldRemain).coerceAtLeast(0.0))
                                        remainField = QuotaSyncParser.formatCleanGb(swapped)
                                        candidate = candidate?.copy(
                                            remainingGb = swapped,
                                            usedGb = QuotaSyncParser.round2(oldRemain),
                                            isRatioAmbiguous = false
                                        )
                                    }
                                }
                            ) {
                                Icon(Icons.Rounded.SwapHoriz, null, tint = AppColors.Amber, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("عكس: متبقي ⇄ مستهلك", color = AppColors.Amber, fontSize = 12.sp)
                            }

                            Button(
                                onClick = { saveConfirmedQuota() },
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(0.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent),
                                modifier = Modifier.height(42.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .background(Brush.horizontalGradient(listOf(AppColors.Emerald, AppColors.Cyan)))
                                        .padding(horizontal = 18.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("حفظ وتحديث", color = Color(0xFF041A1D), fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
