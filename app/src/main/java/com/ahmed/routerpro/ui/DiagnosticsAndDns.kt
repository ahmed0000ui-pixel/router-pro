package com.ahmed.routerpro.ui

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ahmed.routerpro.model.DslStats
import com.ahmed.routerpro.model.PingResult
import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterInfo
import com.ahmed.routerpro.net.AutomationResult
import com.ahmed.routerpro.net.NetworkTools
import com.ahmed.routerpro.net.RouterAutomationEngine
import kotlinx.coroutines.launch
import java.util.Locale

private fun String.parseNum(fallback: Double = 0.0): Double {
    val ascii = buildString(length) {
        for (ch in this@parseNum) {
            when (ch) {
                in '٠'..'٩' -> append('0' + (ch - '٠'))
                in '۰'..'۹' -> append('0' + (ch - '۰'))
                '٫' -> append('.')
                else -> append(ch)
            }
        }
    }.trim()
    val normalized = if (ascii.contains(',') && ascii.contains('.')) {
        ascii.replace(",", "")
    } else {
        ascii.replace(',', '.')
    }
    return normalized.toDoubleOrNull() ?: fallback
}

@Composable
fun DiagnosticsAndDnsScreen(
    subTab: Int,
    onSubTabChange: (Int) -> Unit,
    dslStats: DslStats,
    onSaveDslStats: (DslStats) -> Unit,
    pingResults: List<PingResult>,
    isPinging: Boolean,
    onRunPingTest: () -> Unit,
    onOpenRouterAction: (RouterAction) -> Unit,
    routerInfo: RouterInfo? = null,
    adminUser: String = "",
    adminPass: String = ""
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = subTab == 0,
                onClick = { onSubTabChange(0) },
                label = { Text("جودة الخط") },
                leadingIcon = { Icon(Icons.Rounded.Analytics, null, Modifier.size(16.dp)) }
            )
            FilterChip(
                selected = subTab == 1,
                onClick = { onSubTabChange(1) },
                label = { Text("البنج والألعاب") },
                leadingIcon = { Icon(Icons.Rounded.NetworkCheck, null, Modifier.size(16.dp)) }
            )
            FilterChip(
                selected = subTab == 2,
                onClick = { onSubTabChange(2) },
                label = { Text("DNS") },
                leadingIcon = { Icon(Icons.Rounded.Dns, null, Modifier.size(16.dp)) }
            )
        }

        when (subTab) {
            0 -> DslTab(
                stats = dslStats,
                routerInfo = routerInfo,
                adminUser = adminUser,
                adminPass = adminPass,
                onSave = onSaveDslStats,
                onOpenDslPage = { onOpenRouterAction(RouterAction.DSL_INFO) }
            )
            1 -> PingTab(pingResults, isPinging, onRunPingTest)
            else -> DnsTab { onOpenRouterAction(RouterAction.DNS) }
        }
    }
}

@Composable
private fun DslTab(
    stats: DslStats,
    routerInfo: RouterInfo?,
    adminUser: String,
    adminPass: String,
    onSave: (DslStats) -> Unit,
    onOpenDslPage: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var downRate by remember(stats) { mutableStateOf(if (stats.downRateKbps > 0) String.format(Locale.US, "%.1f", stats.downRateKbps / 1000.0) else "") }
    var downMax by remember(stats) { mutableStateOf(if (stats.downMaxKbps > 0) String.format(Locale.US, "%.1f", stats.downMaxKbps / 1000.0) else "") }
    var upRate by remember(stats) { mutableStateOf(if (stats.upRateKbps > 0) String.format(Locale.US, "%.1f", stats.upRateKbps / 1000.0) else "") }
    var snr by remember(stats) { mutableStateOf(if (stats.downSnrDb > 0) String.format(Locale.US, "%.1f", stats.downSnrDb) else "") }
    var attn by remember(stats) { mutableStateOf(if (stats.downAttnDb > 0) String.format(Locale.US, "%.1f", stats.downAttnDb) else "") }
    var pkg by remember(stats) { mutableStateOf(stats.packageMbps.toString()) }

    var isReadingDsl by remember { mutableStateOf(false) }
    var dslReadStatus by remember { mutableStateOf("") }
    var dslReadDebug by remember { mutableStateOf("") }

    val diagnosis = remember(stats) { NetworkTools.analyzeDsl(stats) }
    val efficiencyPct = remember(stats) {
        if (stats.downRateKbps > 0 && stats.packageMbps > 0) {
            ((stats.downRateKbps / 1000.0) / stats.packageMbps * 100.0).toInt().coerceIn(0, 100)
        } else 0
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ModernCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("تشخيص جودة السلك الأرضي", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                    StatusPill(
                        diagnosis.qualityLabel,
                        when {
                            diagnosis.healthScore == 0 -> AppColors.Cyan
                            diagnosis.isWarning -> AppColors.Amber
                            else -> AppColors.Emerald
                        }
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(diagnosis.summary, style = MaterialTheme.typography.bodySmall)
                if (diagnosis.healthScore > 0) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { diagnosis.healthScore / 100f },
                        modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(8.dp)),
                        color = if (diagnosis.isWarning) AppColors.Amber else AppColors.Emerald,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
                if (efficiencyPct > 0) {
                    Spacer(Modifier.height(8.dp))
                    StatusPill(
                        "استفادة السرعة: $efficiencyPct% من باقة ${stats.packageMbps} ميجا",
                        when {
                            efficiencyPct >= 85 -> AppColors.Emerald
                            efficiencyPct >= 60 -> AppColors.Amber
                            else -> AppColors.Rose
                        }
                    )
                }
                Spacer(Modifier.height(8.dp))
                diagnosis.recommendations.forEach { tip ->
                    Text("• $tip", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (stats.downRateKbps > 0 || stats.downSnrDb > 0.0) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            val report = buildString {
                                appendLine("تقرير فحص خط الإنترنت (راوتر برو):")
                                appendLine("- السرعة الفعلية: ${String.format(Locale.US, "%.1f", stats.downRateKbps / 1000.0)} Mbps")
                                appendLine("- أقصى سرعة للخط: ${String.format(Locale.US, "%.1f", stats.downMaxKbps / 1000.0)} Mbps")
                                appendLine("- سرعة الرفع: ${String.format(Locale.US, "%.1f", stats.upRateKbps / 1000.0)} Mbps")
                                appendLine("- SNR: ${String.format(Locale.US, "%.1f", stats.downSnrDb)} dB")
                                appendLine("- Attenuation: ${String.format(Locale.US, "%.1f", stats.downAttnDb)} dB")
                                appendLine("- سرعة الباقة: ${stats.packageMbps} Mbps")
                                appendLine("- التقييم: ${diagnosis.qualityLabel} (${diagnosis.healthScore}%)")
                                appendLine("- الملخص: ${diagnosis.summary}")
                            }.trim()
                            clipboard.setText(AnnotatedString(report))
                            Toast.makeText(context, "تم نسخ التقرير — جاهز ترسله للدعم الفني", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("نسخ تقرير للدعم الفني")
                    }
                }
            }
        }

        item {
            ModernCard {
                Text("أدخل أو اسحب قراءات الخط (بالميجا / dB)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        val info = routerInfo ?: return@OutlinedButton
                        scope.launch {
                            isReadingDsl = true
                            dslReadDebug = ""
                            dslReadStatus = "جاري قراءة بيانات الخط من الراوتر..."
                            when (val res = RouterAutomationEngine.readDslStats(context, info, adminUser, adminPass)) {
                                is AutomationResult.Success -> {
                                    val snap = res.data
                                    val updated = stats.copy(
                                        downRateKbps = if (snap.downRateKbps > 0) snap.downRateKbps else stats.downRateKbps,
                                        downMaxKbps = if (snap.downMaxKbps > 0) snap.downMaxKbps else stats.downMaxKbps,
                                        upRateKbps = if (snap.upRateKbps > 0) snap.upRateKbps else stats.upRateKbps,
                                        downSnrDb = if (snap.downSnrDb > 0.0) snap.downSnrDb else stats.downSnrDb,
                                        downAttnDb = if (snap.downAttnDb > 0.0) snap.downAttnDb else stats.downAttnDb
                                    )
                                    onSave(updated)
                                    dslReadStatus = res.message
                                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                                }
                                is AutomationResult.NeedsManualAction -> {
                                    dslReadStatus = res.message
                                    dslReadDebug = res.debugInfo
                                }
                                is AutomationResult.NeedsAuth -> {
                                    dslReadStatus = res.message
                                    dslReadDebug = res.debugInfo
                                }
                                is AutomationResult.Failed -> {
                                    dslReadStatus = res.message
                                    dslReadDebug = res.debugInfo
                                }
                            }
                            isReadingDsl = false
                        }
                    },
                    enabled = !isReadingDsl,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isReadingDsl) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp), tint = AppColors.Emerald)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (isReadingDsl) "جاري القراءة من الراوتر..." else "سحب قراءات الخط تلقائياً من الراوتر")
                }
                if (dslReadStatus.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(dslReadStatus, style = MaterialTheme.typography.labelSmall, color = AppColors.Cyan)
                }
                if (dslReadDebug.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(dslReadDebug, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString("$dslReadStatus\n$dslReadDebug"))
                        Toast.makeText(context, "تم نسخ التشخيص", Toast.LENGTH_SHORT).show()
                    }) { Text("نسخ التشخيص") }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = downRate, onValueChange = { downRate = it },
                        label = { Text("Actual Mbps") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f), singleLine = true
                    )
                    OutlinedTextField(
                        value = downMax, onValueChange = { downMax = it },
                        label = { Text("Max Mbps") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f), singleLine = true
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = snr, onValueChange = { snr = it },
                        label = { Text("SNR (dB)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f), singleLine = true
                    )
                    OutlinedTextField(
                        value = attn, onValueChange = { attn = it },
                        label = { Text("Attenuation") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f), singleLine = true
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = upRate, onValueChange = { upRate = it },
                        label = { Text("Upload Mbps") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f), singleLine = true
                    )
                    OutlinedTextField(
                        value = pkg, onValueChange = { pkg = it },
                        label = { Text("سرعة الباقة") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f), singleLine = true
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onSave(
                                stats.copy(
                                    downRateKbps = (downRate.parseNum() * 1000).toInt().coerceAtLeast(0),
                                    downMaxKbps = (downMax.parseNum() * 1000).toInt().coerceAtLeast(0),
                                    upRateKbps = (upRate.parseNum() * 1000).toInt().coerceAtLeast(0),
                                    downSnrDb = snr.parseNum().coerceAtLeast(0.0),
                                    downAttnDb = attn.parseNum().coerceAtLeast(0.0),
                                    packageMbps = pkg.parseNum(30.0).toInt().coerceAtLeast(1)
                                )
                            )
                            Toast.makeText(context, "تم تحليل وحفظ قراءات الخط", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("تحليل وحفظ") }
                    OutlinedButton(onClick = onOpenDslPage, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.Router, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("صفحة الخط")
                    }
                }
            }
        }
    }
}

@Composable
private fun PingTab(
    results: List<PingResult>,
    isPinging: Boolean,
    onRun: () -> Unit
) {
    val okResults = remember(results) { results.filter { it.ok } }
    val bestPing = okResults.minOfOrNull { it.avgMs }
    val avgPing = if (okResults.isNotEmpty()) okResults.map { it.avgMs }.average().toInt() else null
    val maxLoss = results.maxOfOrNull { it.packetLossPct } ?: 0

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            ModernCard {
                Text("اختبار البنج وثبات الألعاب (Ping & Jitter)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "يقيس سرعة الاستجابة والتقطيع (Packet Loss) بين هاتفك والراوتر وسيرفرات الإنترنت والألعاب.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Button(onClick = onRun, enabled = !isPinging, modifier = Modifier.fillMaxWidth()) {
                    if (isPinging) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(Modifier.width(8.dp))
                        Text("جاري القياس...")
                    } else {
                        Icon(Icons.Rounded.NetworkCheck, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("بدء قياس البنج")
                    }
                }
            }
        }

        if (results.isNotEmpty()) {
            val verdict = when {
                okResults.isEmpty() || maxLoss >= 50 -> "غير مستقر" to AppColors.Rose
                avgPing != null && avgPing <= 60 && maxLoss == 0 -> "ممتاز للألعاب" to AppColors.Emerald
                avgPing != null && avgPing <= 110 && maxLoss <= 10 -> "جيد ومقبول" to AppColors.Amber
                else -> "لاج ملحوظ" to AppColors.Rose
            }
            item {
                GlassCard(glowColor = verdict.second) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("ملخص الألعاب والثبات", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        StatusPill(verdict.first, verdict.second)
                    }
                    Spacer(Modifier.height(8.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Best: ${bestPing?.let { "$it ms" } ?: "--"}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            Text("Avg: ${avgPing?.let { "$it ms" } ?: "--"}", style = MaterialTheme.typography.bodySmall)
                            Text("Max Loss: $maxLoss%", style = MaterialTheme.typography.bodySmall, color = if (maxLoss > 0) AppColors.Rose else AppColors.Emerald)
                        }
                    }
                }
            }
        }

        items(results) { r ->
            ModernCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(r.target.name, fontWeight = FontWeight.Bold)
                        Text(r.target.subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    StatusPill(
                        r.status,
                        when {
                            !r.ok || r.packetLossPct >= 50 -> AppColors.Rose
                            r.avgMs <= 60 -> AppColors.Emerald
                            r.avgMs <= 110 -> AppColors.Amber
                            else -> AppColors.Rose
                        }
                    )
                }
                if (r.ok) {
                    Spacer(Modifier.height(8.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Ping: ${r.avgMs} ms", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                            Text("Jitter: ${r.jitterMs} ms", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Loss: ${r.packetLossPct}%", style = MaterialTheme.typography.bodySmall, color = if (r.packetLossPct > 0) AppColors.Rose else AppColors.Emerald)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DnsTab(onOpenDnsPage: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            ModernCard {
                Text("قوائم DNS ذكية بضغطة واحدة", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Text(
                    "انسخ DNS المناسب لاحتياجك (سرعة، ألعاب، حجب إعلانات، أو حجب مواقع إباحية للعائلة) والصقه في إعدادات DNS داخل الراوتر.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onOpenDnsPage, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Router, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("فتح إعدادات DNS في الراوتر")
                }
            }
        }

        items(NetworkTools.defaultDnsPresets) { dns ->
            ModernCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(dns.name, fontWeight = FontWeight.Bold)
                    StatusPill(dns.category, if (dns.category == "عائلي") AppColors.Emerald else AppColors.Cyan)
                }
                Spacer(Modifier.height(4.dp))
                Text(dns.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Text(
                        "Primary: ${dns.primary}   •   Secondary: ${dns.secondary}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString(dns.primary))
                        Toast.makeText(context, "تم نسخ ${dns.primary}", Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("نسخ الأساسي")
                    }
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString(dns.secondary))
                        Toast.makeText(context, "تم نسخ ${dns.secondary}", Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("نسخ البديل")
                    }
                }
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString("${dns.primary} / ${dns.secondary}"))
                        Toast.makeText(context, "تم نسخ الأساسي والبديل معاً", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("نسخ الاثنين معاً")
                }
            }
        }
    }
}
