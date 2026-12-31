package com.ahmed.routerpro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahmed.routerpro.model.DslDiagnosis
import com.ahmed.routerpro.model.QuotaConfig
import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterInfo
import java.util.Calendar
import java.util.Locale

@Composable
fun HomeDashboard(
    routerInfo: RouterInfo,
    isDetecting: Boolean,
    deviceCount: Int,
    intruderCount: Int,
    quota: QuotaConfig,
    dslDiagnosis: DslDiagnosis,
    onRefresh: () -> Unit,
    onSyncQuota: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenWifiQr: () -> Unit,
    onOpenDsl: () -> Unit,
    onOpenPing: () -> Unit,
    onOpenDns: () -> Unit,
    onOpenVault: () -> Unit,
    onOpenRouterAction: (RouterAction) -> Unit
) {
    val remainGb = (quota.totalGb - quota.usedGb).coerceAtLeast(0.0)
    val remainRatio = if (quota.totalGb > 0) (remainGb / quota.totalGb).toFloat().coerceIn(0f, 1f) else 0f
    val daysLeft = computeDaysUntilRenewal(quota.renewalDay)
    val divisorDays = daysLeft.coerceAtLeast(1)
    val dailyBudgetGb = remainGb / divisorDays
    val dailyText = if (dailyBudgetGb >= 1.0) {
        "المتاح يومياً: ${String.format(Locale.US, "%.1f", dailyBudgetGb)} جيجا"
    } else {
        "المتاح يومياً: ${(dailyBudgetGb * 1024).toInt()} ميجا"
    }
    val renewalLabel = when {
        quota.renewalDateText.isNotBlank() && daysLeft == 0 -> "التجديد اليوم (${quota.renewalDateText})"
        quota.renewalDateText.isNotBlank() -> "التجديد ${quota.renewalDateText} • باقي $daysLeft يوم"
        daysLeft == 0 -> "التجديد اليوم"
        else -> "باقي $daysLeft يوم للتجديد"
    }

    val quotaAccent = when {
        quota.totalGb > 0 && remainRatio <= 0.10f -> AppColors.Rose
        quota.totalGb > 0 && remainRatio <= 0.25f -> AppColors.Amber
        else -> AppColors.Cyan
    }
    val quotaRingColors = if (quota.totalGb > 0 && remainRatio <= 0.25f) {
        listOf(quotaAccent, quotaAccent, quotaAccent)
    } else {
        listOf(AppColors.Cyan, AppColors.Emerald, AppColors.Cyan)
    }

    val heroGlow = if (routerInfo.isReachable) AppColors.Emerald else AppColors.Rose

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            GlassCard(glowColor = heroGlow, cornerRadius = 24.dp) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(heroGlow.copy(alpha = 0.28f), AppColors.Cyan.copy(alpha = 0.14f))
                                    )
                                )
                                .border(1.dp, heroGlow.copy(alpha = 0.45f), RoundedCornerShape(16.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Router, null, tint = heroGlow, modifier = Modifier.size(30.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = routerInfo.modelName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    text = routerInfo.baseUrl,
                                    fontSize = 12.sp,
                                    color = AppColors.Cyan
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                StatusPill(
                                    text = if (routerInfo.isReachable) "متصل" else "غير متصل",
                                    color = heroGlow
                                )
                                if (intruderCount > 0) {
                                    StatusPill(text = "$intruderCount جديد", color = AppColors.Amber)
                                }
                            }
                        }
                    }

                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)),
                        modifier = Modifier.size(44.dp)
                    ) {
                        IconButton(onClick = onRefresh, enabled = !isDetecting) {
                            if (isDetecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = AppColors.Cyan
                                )
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = "تحديث", tint = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
                if (!routerInfo.isReachable && routerInfo.ssidHint.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = routerInfo.ssidHint,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            GlassCard(glowColor = quotaAccent, onClick = onOpenVault) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                quota.planName,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.titleSmall
                            )
                            if (quota.lastSyncedAt > 0L) {
                                StatusPill(text = quota.isp, color = AppColors.Emerald)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "متاح ${String.format(Locale.US, "%.1f", remainGb)} من ${String.format(Locale.US, "%.0f", quota.totalGb)} جيجا",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            renewalLabel,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        LinearProgressIndicator(
                            progress = { remainRatio },
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(6.dp)),
                            color = quotaAccent,
                            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
                        )
                        Spacer(Modifier.height(7.dp))
                        StatusPill(text = dailyText, color = quotaAccent)
                        Spacer(Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                onClick = onSyncQuota,
                                shape = CircleShape,
                                color = AppColors.Emerald.copy(alpha = 0.16f),
                                contentColor = AppColors.Emerald,
                                border = BorderStroke(1.dp, AppColors.Emerald.copy(alpha = 0.45f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.Sync, null, tint = AppColors.Emerald, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        "تحديث من الشركة",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = AppColors.Emerald
                                    )
                                }
                            }
                            Text(
                                text = formatLastSync(quota.lastSyncedAt),
                                fontSize = 10.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    QuotaRingGauge(
                        progress = remainRatio,
                        centerTitle = String.format(Locale.US, "%.0f", remainGb),
                        centerSubtitle = "GB",
                        ringColors = quotaRingColors
                    )
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCard(modifier = Modifier.weight(1f), onClick = onOpenDevices) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Devices, null, tint = AppColors.Cyan, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("الأجهزة المكتشفة", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                if (deviceCount > 0) "$deviceCount جهاز" else "اضغط للفحص",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
                GlassCard(
                    modifier = Modifier.weight(1f),
                    glowColor = if (dslDiagnosis.isWarning) AppColors.Amber else AppColors.Emerald,
                    onClick = onOpenDsl
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Analytics,
                            null,
                            tint = if (dslDiagnosis.isWarning) AppColors.Amber else AppColors.Emerald,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text("صحة الخط", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                if (dslDiagnosis.healthScore > 0) "${dslDiagnosis.healthScore}%" else "اضغط للإضافة",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (dslDiagnosis.isWarning) AppColors.Amber else AppColors.Emerald
                            )
                        }
                    }
                }
            }
        }

        item {
            SectionHeader("التحكم السريع", "كل أدوات إدارة الراوتر في مكان واحد")
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionShortcutTile("إعدادات الواي فاي", "الاسم والباسورد", Icons.Rounded.Wifi, AppColors.Cyan, Modifier.weight(1f), onOpenWifiQr)
                ActionShortcutTile("الأجهزة المتصلة", "فحص وتسمية", Icons.Rounded.Devices, AppColors.Emerald, Modifier.weight(1f), onOpenDevices)
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionShortcutTile("حظر المتصلين", "فلتر MAC", Icons.Rounded.Block, AppColors.Rose, Modifier.weight(1f)) { onOpenRouterAction(RouterAction.MAC_FILTER) }
                ActionShortcutTile("تحديد السرعة", "إدارة الإشارة", Icons.Rounded.Speed, AppColors.Amber, Modifier.weight(1f), onOpenWifiQr)
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionShortcutTile("جودة الخط", "تشخيص السلك", Icons.Rounded.Analytics, AppColors.Indigo, Modifier.weight(1f), onOpenDsl)
                ActionShortcutTile("كود QR", "مشاركة فورية", Icons.Rounded.QrCode2, AppColors.Emerald, Modifier.weight(1f), onOpenWifiQr)
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionShortcutTile("اختبار البنج", "ألعاب وثبات", Icons.Rounded.NetworkCheck, AppColors.Cyan, Modifier.weight(1f), onOpenPing)
                ActionShortcutTile("قوائم DNS", "عائلي وسرعة", Icons.Rounded.Dns, AppColors.Indigo, Modifier.weight(1f), onOpenDns)
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionShortcutTile("حساب PPPoE", "نسخة احتياطية", Icons.Rounded.Lock, AppColors.Amber, Modifier.weight(1f), onOpenVault)
                ActionShortcutTile("صفحة الراوتر", "دخول تلقائي", Icons.Rounded.Router, AppColors.Emerald, Modifier.weight(1f)) { onOpenRouterAction(RouterAction.HOME) }
            }
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionShortcutTile("إعادة التشغيل", "Reboot سريع", Icons.Rounded.RestartAlt, AppColors.Cyan, Modifier.weight(1f)) { onOpenRouterAction(RouterAction.REBOOT) }
                ActionShortcutTile("ضبط المصنع", "تحذير مهم", Icons.Rounded.SettingsBackupRestore, AppColors.Rose, Modifier.weight(1f)) { onOpenRouterAction(RouterAction.FACTORY_RESET) }
            }
        }
        item { Spacer(Modifier.height(6.dp)) }
    }
}

private fun computeDaysUntilRenewal(renewalDay: Int): Int {
    val now = Calendar.getInstance()
    val today = now.get(Calendar.DAY_OF_MONTH)
    val maxDay = now.getActualMaximum(Calendar.DAY_OF_MONTH)
    val target = renewalDay.coerceIn(1, maxDay)
    return if (target >= today) target - today else maxDay - today + target
}

private fun formatLastSync(timestampMs: Long): String {
    if (timestampMs <= 0L) return "تقدير يدوي"
    val diffMin = ((System.currentTimeMillis() - timestampMs) / 60000L).coerceAtLeast(0L)
    return when {
        diffMin < 1L -> "مُحدّث الآن"
        diffMin < 60L -> "منذ $diffMin د"
        diffMin < 1440L -> "منذ ${diffMin / 60L} س"
        else -> {
            val cal = Calendar.getInstance().apply { timeInMillis = timestampMs }
            String.format(Locale.US, "%02d/%02d", cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1)
        }
    }
}
