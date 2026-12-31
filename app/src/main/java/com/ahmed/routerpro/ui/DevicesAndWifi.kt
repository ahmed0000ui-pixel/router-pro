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
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Restore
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
import com.ahmed.routerpro.net.BlockedDeviceEntry
import com.ahmed.routerpro.net.BlockedDevicesStore
import com.ahmed.routerpro.net.NetworkTools
import com.ahmed.routerpro.net.RouterAutomationEngine
import com.ahmed.routerpro.net.RouterDeviceCache
import com.ahmed.routerpro.net.RouterLiveDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class MacConfirmRequest(
    val mac: String,
    val name: String,
    val ip: String,
    val block: Boolean
)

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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var blockedList by remember { mutableStateOf<List<BlockedDeviceEntry>>(emptyList()) }
    var liveDevices by remember { mutableStateOf<List<RouterLiveDevice>>(emptyList()) }
    var isPullingLive by remember { mutableStateOf(false) }
    var isSyncingBlocked by remember { mutableStateOf(false) }
    var busyMac by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf("") }
    var statusIsError by remember { mutableStateOf(false) }
    var debugReport by remember { mutableStateOf("") }
    var confirmRequest by remember { mutableStateOf<MacConfirmRequest?>(null) }

    LaunchedEffect(Unit) {
        blockedList = BlockedDevicesStore.load(context)
        liveDevices = RouterDeviceCache.load(context)
    }

    fun pullLiveDevices() {
        val info = routerInfo ?: return
        if (isPullingLive) return
        scope.launch {
            isPullingLive = true
            statusIsError = false
            debugReport = ""
            statusMessage = "جاري الدخول للراوتر وسحب الأجهزة بأسمائها وعناوين MAC..."
            when (val res = RouterAutomationEngine.readConnectedDevices(context, info, adminUser, adminPass)) {
                is AutomationResult.Success -> {
                    liveDevices = res.data
                    RouterDeviceCache.save(context, res.data)
                    statusMessage = res.message
                    statusIsError = false
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                }
                is AutomationResult.NeedsManualAction -> {
                    statusMessage = res.message
                    statusIsError = true
                    debugReport = res.debugInfo
                }
                is AutomationResult.NeedsAuth -> {
                    statusMessage = res.message
                    statusIsError = true
                    debugReport = res.debugInfo
                }
                is AutomationResult.Failed -> {
                    statusMessage = res.message
                    statusIsError = true
                    debugReport = res.debugInfo
                }
            }
            isPullingLive = false
        }
    }

    fun syncBlockedFromRouter() {
        val info = routerInfo ?: return
        if (isSyncingBlocked) return
        scope.launch {
            isSyncingBlocked = true
            statusIsError = false
            debugReport = ""
            statusMessage = "جاري سحب قائمة الحظر من الراوتر..."
            when (val res = RouterAutomationEngine.readBlockedMacs(context, info, adminUser, adminPass)) {
                is AutomationResult.Success -> {
                    BlockedDevicesStore.mergeFromRouter(context, res.data)
                    blockedList = BlockedDevicesStore.load(context)
                    statusMessage = res.message
                    statusIsError = false
                    Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                }
                is AutomationResult.NeedsManualAction -> {
                    statusMessage = res.message
                    statusIsError = true
                    debugReport = res.debugInfo
                }
                is AutomationResult.NeedsAuth -> {
                    statusMessage = res.message
                    statusIsError = true
                    debugReport = res.debugInfo
                }
                is AutomationResult.Failed -> {
                    statusMessage = res.message
                    statusIsError = true
                    debugReport = res.debugInfo
                }
            }
            isSyncingBlocked = false
        }
    }

    fun executeMacAction(req: MacConfirmRequest) {
        val info = routerInfo ?: return
        scope.launch {
            busyMac = req.mac
            statusIsError = false
            debugReport = ""
            statusMessage = if (req.block) "جاري حظر ${req.name.ifBlank { req.mac }} في الراوتر..." else "جاري فك حظر ${req.name.ifBlank { req.mac }} في الراوتر..."
            val res = RouterAutomationEngine.setMacBlock(
                context = context,
                routerInfo = info,
                adminUser = adminUser,
                adminPass = adminPass,
                macAddress = req.mac,
                block = req.block,
                deviceName = req.name
            )
            when (res) {
                is AutomationResult.Success -> {
                    if (req.block) {
                        BlockedDevicesStore.saveBlock(
                            context,
                            BlockedDeviceEntry(
                                mac = req.mac,
                                name = req.name,
                                ip = req.ip,
                                syncedToRouter = true
                            )
                        )
                    } else {
                        BlockedDevicesStore.removeBlock(context, req.mac)
                    }
                    blockedList = BlockedDevicesStore.load(context)
                    statusMessage = res.message
                    statusIsError = false
                    Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                }
                is AutomationResult.NeedsManualAction -> {
                    if (req.block) {
                        BlockedDevicesStore.saveBlock(
                            context,
                            BlockedDeviceEntry(
                                mac = req.mac,
                                name = req.name,
                                ip = req.ip,
                                syncedToRouter = false
                            )
                        )
                        blockedList = BlockedDevicesStore.load(context)
                    }
                    statusMessage = res.message + (if (req.block) " تم حفظ الجهاز في قائمة الحظر لتعيد المحاولة." else "")
                    statusIsError = true
                    debugReport = res.debugInfo
                }
                is AutomationResult.NeedsAuth -> {
                    statusMessage = res.message
                    statusIsError = true
                    debugReport = res.debugInfo
                }
                is AutomationResult.Failed -> {
                    statusMessage = res.message
                    statusIsError = true
                    debugReport = res.debugInfo
                }
            }
            busyMac = null
        }
    }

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
                label = { Text("الأجهزة (${maxOf(devices.size, liveDevices.size)})") },
                leadingIcon = { Icon(Icons.Rounded.Devices, null, Modifier.size(17.dp)) }
            )
            FilterChip(
                selected = subTab == 2,
                onClick = { onSubTabChange(2) },
                label = { Text("قائمة الحظر (${blockedList.size})") },
                leadingIcon = { Icon(Icons.Rounded.Block, null, Modifier.size(17.dp)) }
            )
            FilterChip(
                selected = subTab == 1,
                onClick = { onSubTabChange(1) },
                label = { Text("الواي فاي و QR") },
                leadingIcon = { Icon(Icons.Rounded.QrCode2, null, Modifier.size(17.dp)) }
            )
        }

        when (subTab) {
            1 -> WifiAndQrTab(
                wifiConfig = wifiConfig,
                routerInfo = routerInfo,
                adminUser = adminUser,
                adminPass = adminPass,
                onSaveWifiConfig = onSaveWifiConfig,
                onOpenRouterWifiManual = { onOpenRouterAction(RouterAction.WIFI) }
            )
            2 -> BlocklistTab(
                blockedList = blockedList,
                busyMac = busyMac,
                isSyncing = isSyncingBlocked,
                statusMessage = statusMessage,
                statusIsError = statusIsError,
                debugReport = debugReport,
                onSyncFromRouter = { syncBlockedFromRouter() },
                onRequestBlock = { mac, name, ip ->
                    confirmRequest = MacConfirmRequest(mac, name, ip, block = true)
                },
                onRequestUnblock = { entry ->
                    confirmRequest = MacConfirmRequest(entry.mac, entry.name, entry.ip, block = false)
                },
                onRemoveLocalOnly = { mac ->
                    BlockedDevicesStore.removeBlock(context, mac)
                    blockedList = BlockedDevicesStore.load(context)
                    Toast.makeText(context, "تمت إزالة الجهاز من القائمة المحلية", Toast.LENGTH_SHORT).show()
                },
                onOpenMacFilterManual = { onOpenRouterAction(RouterAction.MAC_FILTER) }
            )
            else -> DevicesTab(
                devices = devices,
                liveDevices = liveDevices,
                blockedMacs = blockedList.map { it.mac }.toSet(),
                isScanning = isScanning,
                isPullingLive = isPullingLive,
                busyMac = busyMac,
                scanProgress = scanProgress,
                statusMessage = statusMessage,
                statusIsError = statusIsError,
                debugReport = debugReport,
                onScanDevices = onScanDevices,
                onPullLiveDevices = { pullLiveDevices() },
                onRenameDevice = onRenameDevice,
                onToggleTrust = onToggleTrust,
                onRequestBlock = { mac, name, ip ->
                    confirmRequest = MacConfirmRequest(mac, name, ip, block = true)
                },
                onRequestUnblock = { mac, name, ip ->
                    confirmRequest = MacConfirmRequest(mac, name, ip, block = false)
                },
                onOpenBlocklistTab = { onSubTabChange(2) },
                onOpenDevicesManual = { onOpenRouterAction(RouterAction.DEVICES) }
            )
        }
    }

    confirmRequest?.let { req ->
        AlertDialog(
            onDismissRequest = { confirmRequest = null },
            title = { Text(if (req.block) "تأكيد حظر الجهاز" else "تأكيد الاستعادة / فك الحظر") },
            text = {
                Text(
                    if (req.block) "سيتم إرسال أمر حظر الجهاز (${req.name.ifBlank { req.mac }}) بعنـوان MAC: ${req.mac} داخل الراوتر وحفظه في قائمة الحظر."
                    else "سيتم إرسال أمر فك الحظر واستعادة اتصال الجهاز (${req.name.ifBlank { req.mac }}) بعنـوان MAC: ${req.mac}."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = if (req.block) AppColors.Rose else AppColors.Emerald),
                    onClick = {
                        confirmRequest = null
                        executeMacAction(req)
                    }
                ) { Text(if (req.block) "حظر الآن" else "استعادة الآن") }
            },
            dismissButton = {
                TextButton(onClick = { confirmRequest = null }) { Text("إلغاء") }
            }
        )
    }
}

@Composable
private fun InAppDiagnosticCard(
    statusMessage: String,
    statusIsError: Boolean,
    debugReport: String,
    manualButtonLabel: String,
    onManualClick: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    if (statusMessage.isBlank() && debugReport.isBlank()) return

    val accent = if (statusIsError) AppColors.Amber else AppColors.Emerald
    GlassCard(glowColor = accent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (statusIsError) Icons.Rounded.BugReport else Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                statusMessage,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        if (debugReport.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Text(
                    debugReport,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString("$statusMessage\n$debugReport"))
                        Toast.makeText(context, "تم نسخ تقرير التشخيص", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("نسخ التشخيص")
                }
                TextButton(
                    onClick = onManualClick,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Rounded.OpenInBrowser, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(manualButtonLabel)
                }
            }
        }
    }
}

@Composable
private fun DevicesTab(
    devices: List<ConnectedDevice>,
    liveDevices: List<RouterLiveDevice>,
    blockedMacs: Set<String>,
    isScanning: Boolean,
    isPullingLive: Boolean,
    busyMac: String?,
    scanProgress: Float,
    statusMessage: String,
    statusIsError: Boolean,
    debugReport: String,
    onScanDevices: () -> Unit,
    onPullLiveDevices: () -> Unit,
    onRenameDevice: (String, String) -> Unit,
    onToggleTrust: (String, Boolean) -> Unit,
    onRequestBlock: (String, String, String) -> Unit,
    onRequestUnblock: (String, String, String) -> Unit,
    onOpenBlocklistTab: () -> Unit,
    onOpenDevicesManual: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var editingDevice by remember { mutableStateOf<ConnectedDevice?>(null) }
    var renameText by remember { mutableStateOf("") }
    var filterMode by remember { mutableIntStateOf(0) }

    val liveByIp = remember(liveDevices) {
        liveDevices.filter { it.ip.isNotBlank() }.associateBy { it.ip }
    }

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
                Text("الأجهزة المتصلة بأسمائها والتحكم الفعلي", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "اسحب الأجهزة مباشرة من الراوتر لإظهار أسمائها الحقيقية وعناوين MAC وتفعيل الحظر والاستعادة من داخل التطبيق.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onPullLiveDevices,
                        enabled = !isPullingLive,
                        modifier = Modifier.weight(1f)
                    ) {
                        if (isPullingLive) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        } else {
                            Icon(Icons.Rounded.Sync, null, Modifier.size(17.dp))
                        }
                        Spacer(Modifier.width(5.dp))
                        Text(if (isPullingLive) "جاري السحب..." else "سحب من الراوتر")
                    }
                    OutlinedButton(
                        onClick = onScanDevices,
                        enabled = !isScanning,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Lan, null, Modifier.size(17.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(if (isScanning) "جاري الفحص..." else "فحص محلي")
                    }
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

        if (statusMessage.isNotBlank() || debugReport.isNotBlank()) {
            item {
                InAppDiagnosticCard(
                    statusMessage = statusMessage,
                    statusIsError = statusIsError,
                    debugReport = debugReport,
                    manualButtonLabel = "فتح يدوياً",
                    onManualClick = onOpenDevicesManual
                )
            }
        }

        if (liveDevices.isNotEmpty()) {
            item {
                SectionHeader("الأجهزة الفعلية من الراوتر (${liveDevices.size})", "بأسمائها الحقيقية وعناوين MAC")
            }
            items(liveDevices, key = { it.mac }) { ld ->
                val isBlocked = blockedMacs.contains(ld.mac)
                val isBusy = busyMac == ld.mac
                val nameToShow = ld.hostName.ifBlank { "جهاز متصل بالراوتر" }
                GlassCard(glowColor = if (isBlocked) AppColors.Rose else AppColors.Emerald) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background((if (isBlocked) AppColors.Rose else AppColors.Emerald).copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.Devices,
                                contentDescription = null,
                                tint = if (isBlocked) AppColors.Rose else AppColors.Emerald
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(nameToShow, fontWeight = FontWeight.Bold)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    (if (ld.ip.isNotBlank()) "${ld.ip} • " else "") + ld.mac,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppColors.Cyan
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (ld.connectionType.isNotBlank()) {
                                    StatusPill(ld.connectionType, AppColors.Cyan)
                                }
                                if (isBlocked) {
                                    StatusPill("محظور", AppColors.Rose)
                                } else {
                                    StatusPill("متصل", AppColors.Emerald)
                                }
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
                    if (isBlocked) {
                        Button(
                            onClick = { onRequestUnblock(ld.mac, nameToShow, ld.ip) },
                            enabled = !isBusy,
                            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Emerald),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White)
                            } else {
                                Icon(Icons.Rounded.Restore, null, Modifier.size(17.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("استعادة / فك الحظر")
                        }
                    } else {
                        Button(
                            onClick = { onRequestBlock(ld.mac, nameToShow, ld.ip) },
                            enabled = !isBusy,
                            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Rose),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White)
                            } else {
                                Icon(Icons.Rounded.Block, null, Modifier.size(17.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text("حظر الجهاز من الراوتر")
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
                    FilterChip(selected = filterMode == 0, onClick = { filterMode = 0 }, label = { Text("الفحص المحلي (${devices.size})") })
                    FilterChip(selected = filterMode == 1, onClick = { filterMode = 1 }, label = { Text("غير موثق ($intruders)") })
                    FilterChip(selected = filterMode == 2, onClick = { filterMode = 2 }, label = { Text("موثوق ($trustedCount)") })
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
                            Text("اسحب قائمة الراوتر بأسماء الأجهزة وMAC لحظر أي جهاز غريب أو افتح قائمة الحظر بالداخل.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onOpenBlocklistTab, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Rounded.Block, null, Modifier.size(18.dp), tint = AppColors.Rose)
                        Spacer(Modifier.width(6.dp))
                        Text("فتح قائمة الحظر داخل التطبيق", color = AppColors.Rose)
                    }
                }
            }
        }

        items(filteredDevices, key = { it.ip }) { d ->
            val liveMatch = liveByIp[d.ip]
            val resolvedMac = d.mac.ifBlank { liveMatch?.mac.orEmpty() }
            val resolvedName = d.nickname.ifBlank { liveMatch?.hostName.orEmpty().ifBlank { d.displayName } }
            val isBlocked = resolvedMac.isNotBlank() && blockedMacs.contains(resolvedMac.uppercase())
            val isBusy = busyMac == resolvedMac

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
                                    isBlocked -> AppColors.Rose.copy(alpha = 0.18f)
                                    d.isKnown -> AppColors.Cyan.copy(alpha = 0.15f)
                                    else -> AppColors.Amber.copy(alpha = 0.15f)
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (d.isRouter) Icons.Rounded.Router else Icons.Rounded.Devices,
                            null,
                            tint = when {
                                d.isRouter -> AppColors.Emerald
                                isBlocked -> AppColors.Rose
                                d.isKnown -> AppColors.Cyan
                                else -> AppColors.Amber
                            }
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(resolvedName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                d.ip + (if (resolvedMac.isNotBlank()) " • $resolvedMac" else "") + " • ${d.latencyMs}ms",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        StatusPill(
                            text = when {
                                d.isRouter -> "راوتر"
                                isBlocked -> "محظور"
                                d.isKnown -> "موثوق"
                                else -> "جهاز جديد"
                            },
                            color = when {
                                d.isRouter -> AppColors.Emerald
                                isBlocked -> AppColors.Rose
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
                        renameText = d.nickname.ifBlank { liveMatch?.hostName.orEmpty() }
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
                if (!d.isRouter) {
                    Spacer(Modifier.height(8.dp))
                    if (resolvedMac.isNotBlank()) {
                        if (isBlocked) {
                            Button(
                                onClick = { onRequestUnblock(resolvedMac, resolvedName, d.ip) },
                                enabled = !isBusy,
                                colors = ButtonDefaults.buttonColors(containerColor = AppColors.Emerald),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Restore, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("استعادة / فك الحظر")
                            }
                        } else {
                            Button(
                                onClick = { onRequestBlock(resolvedMac, resolvedName, d.ip) },
                                enabled = !isBusy,
                                colors = ButtonDefaults.buttonColors(containerColor = AppColors.Rose),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Block, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("حظر من الراوتر")
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = onPullLiveDevices,
                            enabled = !isPullingLive,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Sync, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("اسحب الأسماء وMAC من الراوتر")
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
}

@Composable
private fun BlocklistTab(
    blockedList: List<BlockedDeviceEntry>,
    busyMac: String?,
    isSyncing: Boolean,
    statusMessage: String,
    statusIsError: Boolean,
    debugReport: String,
    onSyncFromRouter: () -> Unit,
    onRequestBlock: (String, String, String) -> Unit,
    onRequestUnblock: (BlockedDeviceEntry) -> Unit,
    onRemoveLocalOnly: (String) -> Unit,
    onOpenMacFilterManual: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var manualMac by remember { mutableStateOf("") }
    var manualName by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            ModernCard {
                Text("قائمة الحظر والاستعادة (فك الحظر)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    "إدارة كل الأجهزة المحظورة من داخل التطبيق، مع سحب القائمة من الراوتر أو الحظر والاستعادة بضغطة واحدة.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onSyncFromRouter,
                    enabled = !isSyncing,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    } else {
                        Icon(Icons.Rounded.Sync, null, Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(if (isSyncing) "جاري سحب قائمة الحظر..." else "سحب قائمة الحظر من الراوتر")
                }
                Spacer(Modifier.height(8.dp))
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(
                        value = manualMac,
                        onValueChange = { manualMac = it },
                        label = { Text("MAC للحظر اليدوي (AA:BB:CC:DD:EE:FF)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = manualName,
                    onValueChange = { manualName = it },
                    label = { Text("اسم الجهاز (اختياري)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        val normalized = RouterAutomationEngine.normalizeMac(manualMac)
                        if (normalized == null) {
                            Toast.makeText(context, "أدخل عنوان MAC صحيح مكوّن من 12 رقم وحرف", Toast.LENGTH_SHORT).show()
                        } else {
                            onRequestBlock(normalized, manualName.trim(), "")
                            manualMac = ""
                            manualName = ""
                        }
                    },
                    enabled = manualMac.isNotBlank() && busyMac == null,
                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Rose),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Block, null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("إضافة لقائمة الحظر وتطبيق بالراوتر")
                }
                TextButton(onClick = onOpenMacFilterManual, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Rounded.OpenInBrowser, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("أو افتح صفحة فلتر MAC في الراوتر يدوياً")
                }
            }
        }

        if (statusMessage.isNotBlank() || debugReport.isNotBlank()) {
            item {
                InAppDiagnosticCard(
                    statusMessage = statusMessage,
                    statusIsError = statusIsError,
                    debugReport = debugReport,
                    manualButtonLabel = "فتح يدوياً",
                    onManualClick = onOpenMacFilterManual
                )
            }
        }

        if (blockedList.isEmpty()) {
            item {
                ModernCard {
                    Text(
                        "لا توجد أجهزة في قائمة الحظر حالياً.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "اضغط «سحب قائمة الحظر من الراوتر» بالأعلى لجلب أي أجهزة محظورة مسبقاً، أو احظر أي جهاز من تبويب «الأجهزة».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(blockedList, key = { it.mac }) { entry ->
                val isBusy = busyMac == entry.mac
                GlassCard(glowColor = if (entry.syncedToRouter) AppColors.Rose else AppColors.Amber) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(entry.name.ifBlank { "جهاز محظور" }, fontWeight = FontWeight.Bold)
                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                Text(
                                    (if (entry.ip.isNotBlank()) "${entry.ip} • " else "") + entry.mac,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AppColors.Cyan
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            StatusPill(
                                text = if (entry.syncedToRouter) "محظور بالراوتر" else "محفوظ محلياً — أعد المحاولة",
                                color = if (entry.syncedToRouter) AppColors.Rose else AppColors.Amber
                            )
                        }
                        IconButton(onClick = {
                            clipboard.setText(AnnotatedString(entry.mac))
                            Toast.makeText(context, "تم نسخ ${entry.mac}", Toast.LENGTH_SHORT).show()
                        }) {
                            Icon(Icons.Rounded.ContentCopy, "نسخ MAC", Modifier.size(18.dp))
                        }
                        IconButton(onClick = { onRemoveLocalOnly(entry.mac) }) {
                            Icon(Icons.Rounded.DeleteOutline, "إزالة من القائمة", Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onRequestUnblock(entry) },
                            enabled = !isBusy,
                            colors = ButtonDefaults.buttonColors(containerColor = AppColors.Emerald),
                            modifier = Modifier.weight(1f)
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp, color = Color.White)
                            } else {
                                Icon(Icons.Rounded.Restore, null, Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(5.dp))
                            Text("استعادة / فك الحظر")
                        }
                        if (!entry.syncedToRouter) {
                            OutlinedButton(
                                onClick = { onRequestBlock(entry.mac, entry.name, entry.ip) },
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.LockOpen, null, Modifier.size(16.dp), tint = AppColors.Rose)
                                Spacer(Modifier.width(5.dp))
                                Text("إعادة الحظر")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WifiAndQrTab(
    wifiConfig: WifiConfig,
    routerInfo: RouterInfo?,
    adminUser: String,
    adminPass: String,
    onSaveWifiConfig: (WifiConfig) -> Unit,
    onOpenRouterWifiManual: () -> Unit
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
    var wifiIsError by remember { mutableStateOf(false) }
    var wifiDebug by remember { mutableStateOf("") }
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
                        onClick = { confirmApply = true },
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
                TextButton(
                    onClick = {
                        if (password.isNotBlank()) clipboard.setText(AnnotatedString(password))
                        Toast.makeText(context, "تم نسخ الباسورد وفتح صفحة الواي فاي", Toast.LENGTH_SHORT).show()
                        onOpenRouterWifiManual()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.OpenInBrowser, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("أو افتح صفحة الواي فاي يدوياً")
                }
            }
        }

        if (wifiStatus.isNotBlank() || wifiDebug.isNotBlank()) {
            item {
                InAppDiagnosticCard(
                    statusMessage = wifiStatus,
                    statusIsError = wifiIsError,
                    debugReport = wifiDebug,
                    manualButtonLabel = "فتح يدوياً",
                    onManualClick = onOpenRouterWifiManual
                )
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
                        wifiIsError = false
                        wifiDebug = ""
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
                                wifiIsError = false
                                Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                            }
                            is AutomationResult.NeedsManualAction -> {
                                if (password.isNotBlank()) clipboard.setText(AnnotatedString(password))
                                wifiStatus = res.message + " (تم نسخ الباسورد للحافظة)."
                                wifiIsError = true
                                wifiDebug = res.debugInfo
                            }
                            is AutomationResult.NeedsAuth -> {
                                wifiStatus = res.message
                                wifiIsError = true
                                wifiDebug = res.debugInfo
                            }
                            is AutomationResult.Failed -> {
                                wifiStatus = res.message
                                wifiIsError = true
                                wifiDebug = res.debugInfo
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
