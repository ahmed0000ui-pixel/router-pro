package com.ahmed.routerpro.ui

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.ahmed.routerpro.model.ConnectedDevice
import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterInfo
import com.ahmed.routerpro.model.WifiConfig
import com.ahmed.routerpro.net.AutomationResult
import com.ahmed.routerpro.net.NetworkTools
import com.ahmed.routerpro.net.RouterAutomationEngine
import com.ahmed.routerpro.net.RouterLiveDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DevicesAndWifiScreen(
    subTab: Int,
    onSubTabChange: (Int) -> Unit,
    devices: List<ConnectedDevice>,
    isScanning: Boolean,
    scanProgress: Float,
    onScanDevices: () -> Unit,
    onRenameDevice: (String, String) -> Unit,
    onToggleTrust: (String, Boolean) -> Unit,
    wifiConfig: WifiConfig,
    onSaveWifiConfig: (WifiConfig) -> Unit,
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
                label = { Text("الأجهزة المتصلة (${devices.size})") },
                leadingIcon = { Icon(Icons.Rounded.Devices, null, Modifier.size(18.dp)) }
            )
            FilterChip(
                selected = subTab == 1,
                onClick = { onSubTabChange(1) },
                label = { Text("الواي فاي و QR") },
                leadingIcon = { Icon(Icons.Rounded.QrCode2, null, Modifier.size(18.dp)) }
            )
        }

        if (subTab == 0) {
            DevicesTab(
                devices = devices,
                isScanning = isScanning,
                scanProgress = scanProgress,
                routerInfo = routerInfo,
                adminUser = adminUser,
                adminPass = adminPass,
                onScanDevices = onScanDevices,
                onRenameDevice = onRenameDevice,
                onToggleTrust = onToggleTrust,
                onOpenRouterAction = onOpenRouterAction
            )
        } else {
            WifiAndQrTab(
                wifiConfig = wifiConfig,
                routerInfo = routerInfo,
                adminUser = adminUser,
                adminPass = adminPass,
                onSaveWifiConfig = onSaveWifiConfig,
                onApplyInRouter = { onOpenRouterAction(RouterAction.WIFI) }
            )
        }
    }
}

@Composable
private fun DevicesTab(
    devices: List<ConnectedDevice>,
    isScanning: Boolean,
    scanProgress: Float,
    routerInfo: RouterInfo?,
    adminUser: String,
    adminPass: String,
    onScanDevices: () -> Unit,
    onRenameDevice: (String, String) -> Unit,
    onToggleTrust: (String, Boolean) -> Unit,
    onOpenRouterAction: (RouterAction) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var editingDevice by remember { mutableStateOf<ConnectedDevice?>(null) }
    var renameText by remember { mutableStateOf("") }
    var filterMode by remember { mutableIntStateOf(0) } // 0: الكل, 1: جديد, 2: موثوق

    var isPullingLive by remember { mutableStateOf(false) }
    var liveDevices by remember { mutableStateOf<List<RouterLiveDevice>>(emptyList()) }
    var liveStatus by remember { mutableStateOf("") }
    var busyMac by remember { mutableStateOf<String?>(null) }
    var confirmMacAction by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    val intruders = devices.count { !it.isRouter && !it.isKnown }
    val trustedCount = devices.count { !it.isRouter && it.isKnown }

    val filteredDevices = remember(devices, filterMode) {
        when (filterMode) {
            1 -> devices.filter { !it.isRouter && !it.isKnown }
            2 -> devices.filter { !it.isRouter && it.isKnown }
            else -> devices
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            ModernCard {
                Text("فحص الأجهزة على الشبكة", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "يكتشف الأجهزة النشطة على الواي فاي المحلي، أو اسحب القائمة الحقيقية بعناوين MAC من الراوتر مباشرة لتنفيذ الحظر الفعلي.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Button(onClick = onScanDevices, enabled = !isScanning, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.Lan, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (isScanning) "جاري الفحص..." else "ابدأ الفحص المحلي")
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        val info = routerInfo
                        if (info == null) {
                            Toast.makeText(context, "افتح صفحة الأجهزة بالراوتر — اربط routerInfo للتنفيذ التلقائي", Toast.LENGTH_LONG).show()
                            onOpenRouterAction(RouterAction.DEVICES)
                            return@OutlinedButton
                        }
                        scope.launch {
                            isPullingLive = true
                            liveStatus = "جاري الدخول للراوتر وسحب الأجهزة بـ MAC..."
                            when (val res = RouterAutomationEngine.readConnectedDevices(context, info, adminUser, adminPass)) {
                                is AutomationResult.Success -> {
                                    liveDevices = res.data
                                    liveStatus = res.message
                                }
                                is AutomationResult.NeedsManualAction -> {
                                    liveStatus = res.message
                                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                    onOpenRouterAction(res.action)
                                }
                                is AutomationResult.NeedsAuth -> {
                                    liveStatus = res.message
                                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                }
                                is AutomationResult.Failed -> {
                                    liveStatus = res.message
                                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                }
                            }
                            isPullingLive = false
                        }
                    },
                    enabled = !isPullingLive,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isPullingLive) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp), tint = AppColors.Emerald)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (isPullingLive) "جاري السحب من الراوتر..." else "سحب الأجهزة بـ MAC من الراوتر")
                }
                if (liveStatus.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(liveStatus, style = MaterialTheme.typography.labelSmall, color = AppColors.Cyan)
                }
                if (isScanning) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { scanProgress },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(6.dp))
                    )
                }
            }
        }

        if (liveDevices.isNotEmpty()) {
            item {
                SectionHeader("أجهزة الراوتر الفعلية (MAC)", "اضغط حظر فعلي أو فك الحظر مباشرة")
            }
            items(liveDevices, key = { it.mac }) { ld ->
                val isBusy = busyMac == ld.mac
                GlassCard(glowColor = AppColors.Emerald) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(ld.hostName.ifBlank { "جهاز متصل بالراوتر" }, fontWeight = FontWeight.Bold)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    (if (ld.ip.isNotBlank()) "${ld.ip} • " else "") + ld.mac,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppColors.Cyan
                                )
                            }
                        }
                        IconButton(onClick = {
                            clipboard.setText(AnnotatedString(ld.mac))
                            Toast.makeText(context, "تم نسخ ${ld.mac}", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Rounded.ContentCopy, "نسخ MAC", Modifier.size(18.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { confirmMacAction = ld.mac to true },
                            enabled = !isBusy,
                            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Rose),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White)
                            } else {
                                Icon(Icons.Rounded.Block, null, Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(5.dp))
                            Text("حظر فعلي")
                        }
                        OutlinedButton(
                            onClick = { confirmMacAction = ld.mac to false },
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.LockOpen, null, Modifier.size(16.dp), tint = AppColors.Emerald)
                            Spacer(Modifier.width(5.dp))
                            Text("فك الحظر")
                        }
                    }
                }
            }
        }

        if (devices.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = filterMode == 0,
                        onClick = { filterMode = 0 },
                        label = { Text("الكل (${devices.size})") }
                    )
                    FilterChip(
                        selected = filterMode == 1,
                        onClick = { filterMode = 1 },
                        label = { Text("غير موثق ($intruders)") }
                    )
                    FilterChip(
                        selected = filterMode == 2,
                        onClick = { filterMode = 2 },
                        label = { Text("موثوق ($trustedCount)") }
                    )
                }
            }
        }

        if (intruders > 0 && filterMode != 2) {
            item {
                ModernCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Warning, null, tint = AppColors.Amber)
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("تنبيه: يوجد $intruders جهاز غير موثق", fontWeight = FontWeight.Bold, color = AppColors.Amber)
                            Text("يمكنك توثيق الجهاز لو يخصك أو سحب القائمة بـ MAC لحظره فعلياً.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { onOpenRouterAction(RouterAction.MAC_FILTER) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Block, null, Modifier.size(18.dp), tint = AppColors.Rose)
                        Spacer(Modifier.width(6.dp))
                        Text("فتح حظر المتصلين بالراوتر", color = AppColors.Rose)
                    }
                }
            }
        }

        items(filteredDevices, key = { it.ip }) { d ->
            val canDirectBlock = !d.isRouter && d.mac.isNotBlank() && routerInfo != null
            ModernCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                when {
                                    d.isRouter -> AppColors.Emerald.copy(alpha = 0.16f)
                                    d.isKnown -> AppColors.Cyan.copy(alpha = 0.15f)
                                    else -> AppColors.Rose.copy(alpha = 0.15f)
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (d.isRouter) Icons.Rounded.Router else Icons.Rounded.Devices,
                            null,
                            tint = when {
                                d.isRouter -> AppColors.Emerald
                                d.isKnown -> AppColors.Cyan
                                else -> AppColors.Rose
                            }
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(d.displayName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                d.ip + (if (d.mac.isNotBlank()) " • ${d.mac}" else "") + " • ${d.latencyMs}ms",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        StatusPill(
                            text = when {
                                d.isRouter -> "راوتر"
                                d.isKnown -> "موثوق"
                                else -> "جهاز جديد"
                            },
                            color = when {
                                d.isRouter -> AppColors.Emerald
                                d.isKnown -> AppColors.Cyan
                                else -> AppColors.Amber
                            }
                        )
                    }
                    IconButton(onClick = {
                        clipboard.setText(AnnotatedString(d.ip))
                        Toast.makeText(context, "تم نسخ ${d.ip}", Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = "نسخ IP", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = {
                        editingDevice = d
                        renameText = d.nickname
                    }) {
                        Icon(Icons.Rounded.Edit, contentDescription = "تسمية")
                    }
                    if (!d.isRouter) {
                        IconButton(onClick = { onToggleTrust(d.deviceKey, !d.isKnown) }) {
                            Icon(
                                if (d.isKnown) Icons.Rounded.CheckCircle else Icons.Rounded.VerifiedUser,
                                contentDescription = "توثيق",
                                tint = if (d.isKnown) AppColors.Emerald else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (canDirectBlock) {
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { confirmMacAction = d.mac to true },
                            enabled = busyMac != d.mac,
                            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Rose),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Block, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("حظر من الراوتر")
                        }
                        OutlinedButton(
                            onClick = { confirmMacAction = d.mac to false },
                            enabled = busyMac != d.mac,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.LockOpen, null, Modifier.size(16.dp), tint = AppColors.Emerald)
                            Spacer(Modifier.width(4.dp))
                            Text("فك الحظر")
                        }
                    }
                }
            }
        }
    }

    editingDevice?.let { dev ->
        AlertDialog(
            onDismissRequest = { editingDevice = null },
            title = { Text("تسمية الجهاز") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("مثال: تليفون أحمد / الشاشة") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(onClick = {
                    onRenameDevice(dev.deviceKey, renameText)
                    editingDevice = null
                }) { Text("حفظ") }
            },
            dismissButton = {
                TextButton(onClick = { editingDevice = null }) { Text("إلغاء") }
            }
        )
    }

    confirmMacAction?.let { (mac, block) ->
        AlertDialog(
            onDismissRequest = { confirmMacAction = null },
            title = { Text(if (block) "تأكيد حظر الجهاز" else "تأكيد فك الحظر") },
            text = {
                Text(
                    if (block) "سيتم إرسال أمر حظر العنوان $mac عبر MAC Filter داخل الراوتر."
                    else "سيتم إزالة العنوان $mac من قائمة الحظر داخل الراوتر."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = if (block) AppColors.Rose else AppColors.Emerald),
                    onClick = {
                        confirmMacAction = null
                        val info = routerInfo
                        if (info == null) {
                            onOpenRouterAction(RouterAction.MAC_FILTER)
                            return@Button
                        }
                        scope.launch {
                            busyMac = mac
                            val res = RouterAutomationEngine.setMacBlock(context, info, adminUser, adminPass, mac, block)
                            when (res) {
                                is AutomationResult.Success -> {
                                    liveStatus = res.message
                                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                }
                                is AutomationResult.NeedsManualAction -> {
                                    liveStatus = res.message
                                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                    onOpenRouterAction(res.action)
                                }
                                is AutomationResult.NeedsAuth -> {
                                    liveStatus = res.message
                                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                }
                                is AutomationResult.Failed -> {
                                    liveStatus = res.message
                                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                }
                            }
                            busyMac = null
                        }
                    }
                ) { Text(if (block) "حظر الآن" else "فك الآن") }
            },
            dismissButton = {
                TextButton(onClick = { confirmMacAction = null }) { Text("إلغاء") }
            }
        )
    }
}

@Composable
private fun WifiAndQrTab(
    wifiConfig: WifiConfig,
    routerInfo: RouterInfo?,
    adminUser: String,
    adminPass: String,
    onSaveWifiConfig: (WifiConfig) -> Unit,
    onApplyInRouter: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var ssid by remember(wifiConfig) { mutableStateOf(wifiConfig.ssid) }
    var password by remember(wifiConfig) { mutableStateOf(wifiConfig.password) }
    var hidden by remember(wifiConfig) { mutableStateOf(wifiConfig.hidden) }
    var showPass by remember { mutableStateOf(false) }
    var maxDevices by remember(wifiConfig) { mutableFloatStateOf(wifiConfig.maxDevices.toFloat().coerceIn(1f, 32f)) }
    var speedLimit by remember(wifiConfig) { mutableFloatStateOf(wifiConfig.speedLimitMbps.toFloat().coerceIn(0f, 30f)) }
    var txPower by remember(wifiConfig) { mutableIntStateOf(wifiConfig.txPowerPct) }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var fullScreenQr by remember { mutableStateOf(false) }

    var isApplying by remember { mutableStateOf(false) }
    var wifiStatus by remember { mutableStateOf("") }
    var confirmApply by remember { mutableStateOf(false) }

    val passStrength = remember(password) {
        when {
            password.length < 8 -> "ضعيف (أقل من 8 أحرف)" to AppColors.Rose
            password.length >= 12 && password.any { it.isDigit() } && password.any { !it.isLetterOrDigit() } ->
                "قوي جداً" to AppColors.Emerald
            password.length >= 10 && password.any { it.isDigit() } -> "جيد" to AppColors.Cyan
            else -> "متوسط" to AppColors.Amber
        }
    }

    LaunchedEffect(ssid, password, hidden) {
        qrBitmap = withContext(Dispatchers.Default) {
            NetworkTools.generateWifiQrBitmap(ssid.trim(), password, hidden)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            ModernCard {
                Text("بيانات الواي فاي والتحكم بالإشارة", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = ssid,
                    onValueChange = { ssid = it },
                    label = { Text("اسم الشبكة (SSID)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("كلمة مرور الواي فاي") },
                    singleLine = true,
                    visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPass = !showPass }) {
                            Icon(if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (password.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("قوة الباسورد:", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        StatusPill(passStrength.first, passStrength.second)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("إخفاء الشبكة (Hidden SSID)")
                    Switch(checked = hidden, onCheckedChange = { hidden = it })
                }

                Spacer(Modifier.height(6.dp))
                Text("أقصى عدد أجهزة: ${maxDevices.toInt()} جهاز", style = MaterialTheme.typography.bodySmall)
                Slider(value = maxDevices, onValueChange = { maxDevices = it }, valueRange = 1f..32f)

                Text(
                    if (speedLimit.toInt() == 0) "تحديد السرعة: مفتوح (بدون حد)" else "تحديد السرعة المفضل: ${speedLimit.toInt()} ميجا",
                    style = MaterialTheme.typography.bodySmall
                )
                Slider(value = speedLimit, onValueChange = { speedLimit = it }, valueRange = 0f..30f)

                Text("قوة بث الواي فاي", style = MaterialTheme.typography.bodySmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(25, 50, 75, 100).forEach { pct ->
                        FilterChip(
                            selected = txPower == pct,
                            onClick = { txPower = pct },
                            label = { Text("$pct%") }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onSaveWifiConfig(
                                WifiConfig(
                                    ssid = ssid.trim(),
                                    password = password,
                                    hidden = hidden,
                                    maxDevices = maxDevices.toInt(),
                                    speedLimitMbps = speedLimit.toInt(),
                                    txPowerPct = txPower
                                )
                            )
                            Toast.makeText(context, "تم الحفظ محلياً ومشفّراً", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Save, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("حفظ مشفر")
                    }
                    OutlinedButton(
                        onClick = {
                            if (routerInfo == null) {
                                if (password.isNotBlank()) clipboard.setText(AnnotatedString(password))
                                Toast.makeText(context, "تم نسخ الباسورد وفتح صفحة الواي فاي", Toast.LENGTH_SHORT).show()
                                onApplyInRouter()
                            } else {
                                confirmApply = true
                            }
                        },
                        enabled = !isApplying,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isApplying) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (isApplying) "جاري التطبيق..." else "تطبيق تلقائي")
                    }
                }
                if (wifiStatus.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(wifiStatus, style = MaterialTheme.typography.labelSmall, color = AppColors.Cyan)
                }
                TextButton(
                    onClick = {
                        if (password.isNotBlank()) clipboard.setText(AnnotatedString(password))
                        Toast.makeText(context, "تم نسخ الباسورد وفتح صفحة الواي فاي", Toast.LENGTH_SHORT).show()
                        onApplyInRouter()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("أو افتح صفحة الواي فاي يدوياً")
                }
            }
        }

        item {
            ModernCard {
                Text("مشاركة الواي فاي بكود QR", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
                val bmp = qrBitmap
                if (bmp != null) {
                    Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color.White)
                                .padding(12.dp)
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Wi-Fi QR Code",
                                modifier = Modifier.size(190.dp)
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "امسح الكود بكاميرا أي هاتف للاتصال الفوري بشبكة $ssid",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = { fullScreenQr = true }) {
                            Text("تكبير الكود للضيف")
                        }
                    }
                } else {
                    Text(
                        "أدخل اسم الشبكة وكلمة المرور بالأعلى ليظهر كود QR فوراً.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (confirmApply) {
        AlertDialog(
            onDismissRequest = { confirmApply = false },
            title = { Text("تطبيق إعدادات الواي فاي") },
            text = { Text("سيتم إرسال الاسم \"$ssid\" وكلمة المرور وإعداد الإخفاء للراوتر مباشرة. قد ينقطع الاتصال ثوانٍ لإعادة الربط.") },
            confirmButton = {
                Button(onClick = {
                    confirmApply = false
                    val info = routerInfo ?: return@Button
                    scope.launch {
                        isApplying = true
                        wifiStatus = "جاري تطبيق إعدادات الواي فاي داخل الراوتر..."
                        val res = RouterAutomationEngine.updateWifiSettings(
                            context = context,
                            routerInfo = info,
                            adminUser = adminUser,
                            adminPass = adminPass,
                            ssid = ssid,
                            password = password,
                            hidden = hidden
                        )
                        when (res) {
                            is AutomationResult.Success -> {
                                onSaveWifiConfig(
                                    WifiConfig(
                                        ssid = ssid.trim(),
                                        password = password,
                                        hidden = hidden,
                                        maxDevices = maxDevices.toInt(),
                                        speedLimitMbps = speedLimit.toInt(),
                                        txPowerPct = txPower
                                    )
                                )
                                wifiStatus = res.message
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            }
                            is AutomationResult.NeedsManualAction -> {
                                if (password.isNotBlank()) clipboard.setText(AnnotatedString(password))
                                wifiStatus = res.message
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                onApplyInRouter()
                            }
                            is AutomationResult.NeedsAuth -> {
                                wifiStatus = res.message
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            }
                            is AutomationResult.Failed -> {
                                wifiStatus = res.message
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            }
                        }
                        isApplying = false
                    }
                }) { Text("تطبيق الآن") }
            },
            dismissButton = {
                TextButton(onClick = { confirmApply = false }) { Text("إلغاء") }
            }
        )
    }

    if (fullScreenQr && qrBitmap != null) {
        Dialog(onDismissRequest = { fullScreenQr = false }) {
            ModernCard {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                    Text(ssid, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(10.dp))
                    Box(modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(14.dp)) {
                        Image(bitmap = qrBitmap!!.asImageBitmap(), contentDescription = null, modifier = Modifier.size(250.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { fullScreenQr = false }) { Text("إغلاق") }
                }
            }
        }
    }
}
