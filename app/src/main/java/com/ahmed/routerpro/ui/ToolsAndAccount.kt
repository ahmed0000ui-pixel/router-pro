package com.ahmed.routerpro.ui

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ahmed.routerpro.model.PppoeBackup
import com.ahmed.routerpro.model.QuotaConfig
import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterInfo
import com.ahmed.routerpro.net.AutomationResult
import com.ahmed.routerpro.net.BlockedDeviceEntry
import com.ahmed.routerpro.net.BlockedDevicesStore
import com.ahmed.routerpro.net.RouterAutomationEngine
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ToolsAndAccountScreen(
    adminUser: String,
    adminPass: String,
    customGateway: String,
    pppoe: PppoeBackup,
    quota: QuotaConfig,
    darkMode: Boolean,
    onSaveAdmin: (String, String, String) -> Unit,
    onSavePppoe: (PppoeBackup) -> Unit,
    onSaveQuota: (QuotaConfig) -> Unit,
    onToggleDarkMode: (Boolean) -> Unit,
    onOpenRouterAction: (RouterAction) -> Unit,
    routerInfo: RouterInfo? = null
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var aUser by remember(adminUser) { mutableStateOf(adminUser) }
    var aPass by remember(adminPass) { mutableStateOf(adminPass) }
    var aGw by remember(customGateway) { mutableStateOf(customGateway) }
    var showAdminPass by remember { mutableStateOf(false) }

    var isp by remember(pppoe) { mutableStateOf(pppoe.isp) }
    var pUser by remember(pppoe) { mutableStateOf(pppoe.username) }
    var pPass by remember(pppoe) { mutableStateOf(pppoe.password) }
    var pNote by remember(pppoe) { mutableStateOf(pppoe.note) }
    var showPppoePass by remember { mutableStateOf(false) }

    var planName by remember(quota) { mutableStateOf(quota.planName) }
    var totalGb by remember(quota) { mutableStateOf(String.format(Locale.US, "%.0f", quota.totalGb)) }
    var usedGb by remember(quota) { mutableStateOf(String.format(Locale.US, "%.1f", quota.usedGb)) }
    var renewDay by remember(quota) { mutableStateOf(quota.renewalDay.toString()) }

    var manualMac by remember { mutableStateOf("") }
    var isMacBusy by remember { mutableStateOf(false) }
    var macStatus by remember { mutableStateOf("") }
    var macDebug by remember { mutableStateOf("") }

    var isRebooting by remember { mutableStateOf(false) }
    var rebootStatus by remember { mutableStateOf("") }
    var rebootDebug by remember { mutableStateOf("") }

    var confirmReboot by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }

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
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (darkMode) Icons.Rounded.DarkMode else Icons.Rounded.LightMode, null, tint = AppColors.Emerald)
                        Spacer(Modifier.width(8.dp))
                        Text("الوضع الليلي الحديث", fontWeight = FontWeight.Bold)
                    }
                    Switch(checked = darkMode, onCheckedChange = onToggleDarkMode)
                }
            }
        }

        item {
            ModernCard {
                Text("خزنة دخول الراوتر (للملء والتحكم التلقائي)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = aGw, onValueChange = { aGw = it },
                        label = { Text("IP مخصص (اتركه فارغاً للكشف التلقائي)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = aUser, onValueChange = { aUser = it },
                    label = { Text("اسم المستخدم (عادة admin)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = aPass, onValueChange = { aPass = it },
                    label = { Text("كلمة مرور الراوتر") },
                    singleLine = true,
                    visualTransformation = if (showAdminPass) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showAdminPass = !showAdminPass }) {
                            Icon(if (showAdminPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (aPass.isBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "ملاحظة: كلمة مرور صفحة الراوتر مكتوبة على ظهر الراوتر — حفظها هنا يفعّل التحكم التلقائي من داخل التطبيق.",
                        style = MaterialTheme.typography.labelSmall,
                        color = AppColors.Amber
                    )
                }
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    onSaveAdmin(aUser.trim(), aPass, aGw.trim())
                    Toast.makeText(context, "تم حفظ بيانات الراوتر مشفرة على جهازك", Toast.LENGTH_SHORT).show()
                }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Save, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("حفظ بيانات الدخول")
                }
            }
        }

        item {
            ModernCard {
                Text("حظر / استعادة جهاز بالـ MAC مباشرة", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "أدخل عنوان MAC لأي جهاز لحظر اتصاله أو استعادته (فك الحظر) مباشرة بدون الخروج من التطبيق.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = manualMac,
                        onValueChange = { manualMac = it },
                        label = { Text("MAC (مثال: AA:BB:CC:DD:EE:FF)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val info = routerInfo ?: return@Button
                            scope.launch {
                                isMacBusy = true
                                macDebug = ""
                                macStatus = "جاري إرسال أمر الحظر للراوتر..."
                                val normalized = RouterAutomationEngine.normalizeMac(manualMac) ?: manualMac.trim()
                                val res = RouterAutomationEngine.setMacBlock(
                                    context, info, aUser.trim().ifBlank { adminUser }, aPass.ifBlank { adminPass }, normalized, block = true
                                )
                                when (res) {
                                    is AutomationResult.Success -> {
                                        BlockedDevicesStore.saveBlock(context, BlockedDeviceEntry(mac = normalized, syncedToRouter = true))
                                        macStatus = res.message
                                        Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                    }
                                    is AutomationResult.NeedsManualAction -> {
                                        BlockedDevicesStore.saveBlock(context, BlockedDeviceEntry(mac = normalized, syncedToRouter = false))
                                        macStatus = res.message
                                        macDebug = res.debugInfo
                                    }
                                    is AutomationResult.NeedsAuth -> {
                                        macStatus = res.message
                                        macDebug = res.debugInfo
                                    }
                                    is AutomationResult.Failed -> {
                                        macStatus = res.message
                                        macDebug = res.debugInfo
                                    }
                                }
                                isMacBusy = false
                            }
                        },
                        enabled = !isMacBusy && manualMac.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Rose),
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isMacBusy) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                        } else {
                            Icon(Icons.Rounded.Block, null, Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(5.dp))
                        Text("حظر فعلي")
                    }
                    OutlinedButton(
                        onClick = {
                            val info = routerInfo ?: return@OutlinedButton
                            scope.launch {
                                isMacBusy = true
                                macDebug = ""
                                macStatus = "جاري إرسال أمر الاستعادة / فك الحظر..."
                                val normalized = RouterAutomationEngine.normalizeMac(manualMac) ?: manualMac.trim()
                                val res = RouterAutomationEngine.setMacBlock(
                                    context, info, aUser.trim().ifBlank { adminUser }, aPass.ifBlank { adminPass }, normalized, block = false
                                )
                                when (res) {
                                    is AutomationResult.Success -> {
                                        BlockedDevicesStore.removeBlock(context, normalized)
                                        macStatus = res.message
                                        Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                    }
                                    is AutomationResult.NeedsManualAction -> {
                                        macStatus = res.message
                                        macDebug = res.debugInfo
                                    }
                                    is AutomationResult.NeedsAuth -> {
                                        macStatus = res.message
                                        macDebug = res.debugInfo
                                    }
                                    is AutomationResult.Failed -> {
                                        macStatus = res.message
                                        macDebug = res.debugInfo
                                    }
                                }
                                isMacBusy = false
                            }
                        },
                        enabled = !isMacBusy && manualMac.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Restore, null, Modifier.size(16.dp), tint = AppColors.Emerald)
                        Spacer(Modifier.width(5.dp))
                        Text("استعادة / فك")
                    }
                }
                if (macStatus.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(macStatus, style = MaterialTheme.typography.labelSmall, color = AppColors.Cyan)
                }
                if (macDebug.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(macDebug, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString("$macStatus\n$macDebug"))
                        Toast.makeText(context, "تم نسخ التشخيص", Toast.LENGTH_SHORT).show()
                    }) { Text("نسخ التشخيص") }
                }
                TextButton(
                    onClick = { onOpenRouterAction(RouterAction.MAC_FILTER) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("أو افتح صفحة فلتر MAC يدوياً")
                }
            }
        }

        item {
            ModernCard {
                Text("نسخة احتياطية لحساب الخدمة (PPPoE)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text("احفظه هنا قبل أي ضبط مصنع للراوتر.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("WE", "Orange", "Vodafone", "e&").forEach { company ->
                        FilterChip(selected = isp == company, onClick = { isp = company }, label = { Text(company) })
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pUser, onValueChange = { pUser = it },
                    label = { Text("اسم مستخدم الخط") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pPass, onValueChange = { pPass = it },
                    label = { Text("كلمة سر الخط") },
                    singleLine = true,
                    visualTransformation = if (showPppoePass) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPppoePass = !showPppoePass }) {
                            Icon(if (showPppoePass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = pNote, onValueChange = { pNote = it },
                    label = { Text("ملاحظة (مثلاً رقم التليفون الأرضي)") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        onSavePppoe(PppoeBackup(isp, pUser.trim(), pPass, pNote.trim()))
                        Toast.makeText(context, "تم حفظ بيانات الخط مشفرة", Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.weight(1f)) {
                        Text("حفظ مشفر")
                    }
                    OutlinedButton(onClick = {
                        clipboard.setText(AnnotatedString("$pUser / $pPass"))
                        Toast.makeText(context, "تم نسخ الحساب", Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("نسخ")
                    }
                }
            }
        }

        item {
            ModernCard {
                Text("متتبع باقة الإنترنت الشهرية", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = planName, onValueChange = { planName = it },
                    label = { Text("اسم الباقة") },
                    singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = totalGb, onValueChange = { totalGb = it },
                        label = { Text("الإجمالي GB") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f), singleLine = true
                    )
                    OutlinedTextField(
                        value = usedGb, onValueChange = { usedGb = it },
                        label = { Text("المستهلك GB") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.weight(1f), singleLine = true
                    )
                    OutlinedTextField(
                        value = renewDay, onValueChange = { renewDay = it },
                        label = { Text("يوم التجديد") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f), singleLine = true
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val t = (totalGb.replace(",", ".").toDoubleOrNull() ?: quota.totalGb).coerceAtLeast(1.0)
                        val u = (usedGb.replace(",", ".").toDoubleOrNull() ?: quota.usedGb).coerceIn(0.0, t)
                        val d = (renewDay.filter { it.isDigit() }.toIntOrNull() ?: quota.renewalDay).coerceIn(1, 31)
                        onSaveQuota(
                            quota.copy(
                                planName = planName.trim().ifBlank { "الباقة الشهرية" },
                                totalGb = t,
                                usedGb = u,
                                renewalDay = d
                            )
                        )
                        Toast.makeText(context, "تم تحديث الباقة مع حفظ بيانات المزامنة", Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.weight(1f)) {
                        Text("تحديث الاستهلاك")
                    }
                    OutlinedButton(onClick = {
                        usedGb = "0"
                        onSaveQuota(quota.copy(usedGb = 0.0))
                        Toast.makeText(context, "تم تصفير عداد الاستهلاك لشهر جديد", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Rounded.Refresh, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("تصفير")
                    }
                }
            }
        }

        item {
            ModernCard {
                Text("الصيانة السريعة", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { confirmReboot = true }, enabled = !isRebooting, modifier = Modifier.weight(1f)) {
                        if (isRebooting) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.RestartAlt, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(if (isRebooting) "جاري التنفيذ..." else "إعادة تشغيل")
                    }
                    Button(
                        onClick = { confirmReset = true },
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Rose),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.SettingsBackupRestore, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("ضبط المصنع")
                    }
                }
                if (rebootStatus.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(rebootStatus, style = MaterialTheme.typography.labelSmall, color = AppColors.Cyan)
                }
                if (rebootDebug.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(rebootDebug, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString("$rebootStatus\n$rebootDebug"))
                        Toast.makeText(context, "تم نسخ التشخيص", Toast.LENGTH_SHORT).show()
                    }) { Text("نسخ التشخيص") }
                }
                TextButton(
                    onClick = { onOpenRouterAction(RouterAction.REBOOT) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("أو افتح صفحة إعادة التشغيل يدوياً")
                }
            }
        }

        item {
            ModernCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Security, null, tint = AppColors.Emerald)
                    Spacer(Modifier.width(8.dp))
                    Text("خصوصية وأمان البيانات", fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "جميع كلمات مرور الراوتر وبيانات PPPoE وأسماء الأجهزة تُشفّر محلياً بمفتاح Android Keystore (AES-256-GCM) على هاتفك فقط ولا تُغادر جهازك أبداً.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (confirmReboot) {
        AlertDialog(
            onDismissRequest = { confirmReboot = false },
            title = { Text("إعادة تشغيل الراوتر") },
            text = { Text("سيتم إرسال أمر إعادة التشغيل للراوتر مباشرة. هينقطع الإنترنت دقيقة تقريباً ويرجع تلقائياً.") },
            confirmButton = {
                Button(onClick = {
                    confirmReboot = false
                    val info = routerInfo ?: return@Button
                    scope.launch {
                        isRebooting = true
                        rebootDebug = ""
                        rebootStatus = "جاري إرسال أمر إعادة التشغيل للراوتر..."
                        val res = RouterAutomationEngine.rebootRouter(
                            context, info, aUser.trim().ifBlank { adminUser }, aPass.ifBlank { adminPass }
                        )
                        when (res) {
                            is AutomationResult.Success -> {
                                rebootStatus = res.message
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            }
                            is AutomationResult.NeedsManualAction -> {
                                rebootStatus = res.message
                                rebootDebug = res.debugInfo
                            }
                            is AutomationResult.NeedsAuth -> {
                                rebootStatus = res.message
                                rebootDebug = res.debugInfo
                            }
                            is AutomationResult.Failed -> {
                                rebootStatus = res.message
                                rebootDebug = res.debugInfo
                            }
                        }
                        isRebooting = false
                    }
                }) { Text("إعادة تشغيل الآن") }
            },
            dismissButton = { TextButton(onClick = { confirmReboot = false }) { Text("إلغاء") } }
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("تحذير قبل ضبط المصنع") },
            text = { Text("تأكد أولاً أنك حفظت اسم المستخدم وكلمة المرور الخاصة بالخط (PPPoE) وإلا سيفصل الإنترنت حتى تُعيد إدخالهما.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Rose),
                    onClick = {
                        confirmReset = false
                        onOpenRouterAction(RouterAction.FACTORY_RESET)
                    }
                ) { Text("فهمت، افتح الصفحة") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("إلغاء") } }
        )
    }
}
