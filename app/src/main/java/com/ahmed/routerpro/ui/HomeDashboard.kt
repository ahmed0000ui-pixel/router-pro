package com.ahmed.routerpro.ui

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
    onOpenDevices: () -> Unit,
    onOpenWifiQr: () -> Unit,
    onOpenDsl: () -> Unit,
    onOpenPing: () -> Unit,
    onOpenDns: () -> Unit,
    onOpenVault: () -> Unit,
    onOpenRouterAction: (RouterAction) -> Unit
) {
    val remainGb = (quota.totalGb - quota.usedGb).coerceAtLeast(0.0)
    val usedRatio = if (quota.totalGb > 0) (quota.usedGb / quota.totalGb).toFloat().coerceIn(0f, 1f) else 0f
    val daysLeft = computeDaysUntilRenewal(quota.renewalDay)
    val dailyBudgetMb = if (daysLeft > 0) ((remainGb * 1024.0) / daysLeft).toInt() else 0

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(Color(0xFF0A2E2A), Color(0xFF0F2544))
                        )
                    )
                    .padding(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(AppColors.Emerald.copy(alpha = 0.22f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Router, contentDescription = null, tint = AppColors.Emerald, modifier = Modifier.size(26.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    routerInfo.modelName,
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                    Text(
                                        "http://${routerInfo.gatewayIp}",
                                        color = Color(0xFFA7F3D0),
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onRefresh, enabled = !isDetecting) {
                            if (isDetecting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = AppColors.Emerald
                                )
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = "تحديث", tint = Color.White)
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            text = if (routerInfo.isReachable) "متصل بالراوتر" else "غير متصل",
                            color = if (routerInfo.isReachable) AppColors.Emerald else AppColors.Rose
                        )
                        if (intruderCount > 0) {
                            StatusPill(text = "$intruderCount جهاز جديد", color = AppColors.Amber)
                        }
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ModernCard(modifier = Modifier.weight(1f), onClick = onOpenDevices) {
                    Text("الأجهزة المكتشفة", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (deviceCount > 0) "$deviceCount جهاز" else "اضغط للفحص",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                ModernCard(modifier = Modifier.weight(1f), onClick = onOpenDsl) {
                    Text("صحة الخط", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (dslDiagnosis.healthScore > 0) "${dslDiagnosis.healthScore}%" else "غير مضاف",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (dslDiagnosis.isWarning) AppColors.Amber else AppColors.Emerald
                    )
                }
            }
        }

        item {
            ModernCard(onClick = onOpenVault) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(quota.planName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "متاح ${String.format(Locale.US, "%.1f", remainGb)} جيجا • باقي $daysLeft يوم للتجديد",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        "${dailyBudgetMb} MB/يوم",
                        color = AppColors.Cyan,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { usedRatio },
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(8.dp)),
                    color = if (usedRatio > 0.85f) AppColors.Rose else AppColors.Emerald,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }
        }

        item {
            SectionHeader("التحكم السريع", "كل أدوات إدارة الراوتر في مكان واحد")
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionShortcutTile("إعدادات الواي فاي", "الاسم والباسورد", Icons.Rounded.Wifi, AppColors.Emerald, Modifier.weight(1f), onOpenWifiQr)
                ActionShortcutTile("الأجهزة المتصلة", "فحص وتسمية", Icons.Rounded.Devices, AppColors.Cyan, Modifier.weight(1f), onOpenDevices)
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
                ActionShortcutTile("جودة الخط DSL", "تشخيص السلك", Icons.Rounded.Analytics, AppColors.Indigo, Modifier.weight(1f), onOpenDsl)
                ActionShortcutTile("كود QR للواي فاي", "مشاركة فورية", Icons.Rounded.QrCode2, AppColors.Emerald, Modifier.weight(1f), onOpenWifiQr)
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
    }
}

private fun computeDaysUntilRenewal(renewalDay: Int): Int {
    val now = Calendar.getInstance()
    val today = now.get(Calendar.DAY_OF_MONTH)
    val maxDay = now.getActualMaximum(Calendar.DAY_OF_MONTH)
    val target = renewalDay.coerceIn(1, maxDay)
    return if (target >= today) (target - today).coerceAtLeast(1) else (maxDay - today + target)
}
