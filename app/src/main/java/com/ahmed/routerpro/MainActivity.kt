package com.ahmed.routerpro

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahmed.routerpro.ads.AdBannerSlot
import com.ahmed.routerpro.ads.AdManager
import com.ahmed.routerpro.data.SecureStore
import com.ahmed.routerpro.model.AppSupport
import com.ahmed.routerpro.model.ConnectedDevice
import com.ahmed.routerpro.model.PingResult
import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterInfo
import com.ahmed.routerpro.net.DeviceNameResolver
import com.ahmed.routerpro.net.NetworkTools
import com.ahmed.routerpro.net.RouterDetector
import com.ahmed.routerpro.ui.AmbientGlassBackground
import com.ahmed.routerpro.ui.AppColors
import com.ahmed.routerpro.ui.DevicesAndWifiScreen
import com.ahmed.routerpro.ui.DiagnosticsAndDnsScreen
import com.ahmed.routerpro.ui.HomeDashboard
import com.ahmed.routerpro.ui.OnboardingScreen
import com.ahmed.routerpro.ui.QuotaSyncScreen
import com.ahmed.routerpro.ui.RouterProTheme
import com.ahmed.routerpro.ui.RouterWebViewScreen
import com.ahmed.routerpro.ui.ToolsAndAccountScreen
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { RouterProApp() }
    }
}

private enum class AppTab(val label: String, val icon: ImageVector) {
    HOME("الرئيسية", Icons.Rounded.Home),
    NETWORK("الشبكة", Icons.Rounded.Devices),
    DIAG("الفحص", Icons.Rounded.Speed),
    WEB("الراوتر", Icons.Rounded.Router),
    TOOLS("الأدوات", Icons.Rounded.Settings)
}

private fun openWhatsAppSupport(context: Context) {
    val cleanNumber = AppSupport.WHATSAPP_NUMBER.filter { it.isDigit() }
    if (cleanNumber.length < 10) {
        Toast.makeText(context, "أضف رقم الواتساب الخاص بك داخل AppSupport في Models.kt", Toast.LENGTH_LONG).show()
        return
    }
    val url = "https://wa.me/$cleanNumber?text=${Uri.encode(AppSupport.DEFAULT_MESSAGE)}"
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }.onFailure {
        Toast.makeText(context, "تعذر فتح واتساب على الجهاز", Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RouterProApp() {
    val context = LocalContext.current
    val store = remember { SecureStore(context) }
    val scope = rememberCoroutineScope()

    var darkMode by remember { mutableStateOf(store.isDarkMode()) }
    var onboardingDone by remember { mutableStateOf(store.isOnboardingDone()) }
    var selectedModel by remember { mutableStateOf(store.getSelectedModel()) }
    var showQuotaSync by remember { mutableStateOf(false) }

    var activeTab by remember { mutableStateOf(AppTab.HOME) }
    var networkSubTab by remember { mutableIntStateOf(0) } // 0: الأجهزة, 1: الواي فاي, 2: قائمة الحظر
    var diagSubTab by remember { mutableIntStateOf(0) }

    var routerInfo by remember { mutableStateOf(RouterInfo()) }
    var isDetecting by remember { mutableStateOf(false) }

    var devices by remember { mutableStateOf<List<ConnectedDevice>>(emptyList()) }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableFloatStateOf(0f) }

    var adminUser by remember { mutableStateOf(store.getAdminUser()) }
    var adminPass by remember { mutableStateOf(store.getAdminPass()) }
    var customGateway by remember { mutableStateOf(store.getCustomGatewayIp()) }
    var wifiConfig by remember { mutableStateOf(store.getWifiConfig()) }
    var pppoe by remember { mutableStateOf(store.getPppoe()) }
    var quota by remember { mutableStateOf(store.getQuota()) }
    var dslStats by remember { mutableStateOf(store.getDslStats()) }

    var pingResults by remember { mutableStateOf<List<PingResult>>(emptyList()) }
    var isPinging by remember { mutableStateOf(false) }

    var pendingAction by remember { mutableStateOf<RouterAction?>(null) }
    var actionNonce by remember { mutableIntStateOf(0) }

    val adConfig = AdManager.config

    fun refreshRouter() {
        if (isDetecting) return
        scope.launch {
            isDetecting = true
            routerInfo = RouterDetector.detectRouter(
                context = context,
                customIp = customGateway.ifBlank { null },
                selectedModel = selectedModel
            )
            isDetecting = false
        }
    }

    fun startLanScan() {
        if (isScanning) return
        scope.launch {
            isScanning = true
            scanProgress = 0f
            val nicknames = store.getNicknames()
            val knownIds = store.getKnownDevices()
            val found = NetworkTools.scanLanDevices(
                gatewayIp = routerInfo.gatewayIp,
                nicknames = nicknames,
                knownIds = knownIds
            ) { scanProgress = it * 0.6f }
            devices = found

            devices = DeviceNameResolver.enrichDevices(
                context = context,
                devices = found,
                gatewayIp = routerInfo.gatewayIp,
                nicknames = nicknames,
                knownIds = knownIds
            ) { resolveProgress ->
                scanProgress = 0.6f + resolveProgress * 0.4f
            }

            isScanning = false
            AdManager.maybeShowInterstitial(context) {}
        }
    }

    fun runPingSuite() {
        if (isPinging) return
        scope.launch {
            isPinging = true
            val list = mutableListOf<PingResult>()
            NetworkTools.defaultPingTargets(routerInfo.gatewayIp).forEach { target ->
                list.add(NetworkTools.pingTarget(target))
                pingResults = list.toList()
            }
            isPinging = false
            AdManager.maybeShowInterstitial(context) {}
        }
    }

    // تُستخدم فقط عند ضغط المستخدم صراحةً على "فتح صفحة الراوتر يدوياً"
    fun openRouterWebManually(action: RouterAction) {
        AdManager.maybeShowInterstitial(context) {
            pendingAction = action
            actionNonce++
            activeTab = AppTab.WEB
        }
    }

    // توجيه أزرار الشاشة الرئيسية إلى شاشات التطبيق الأصلية بدلاً من صفحة الراوتر
    fun handleHomeRouterAction(action: RouterAction) {
        when (action) {
            RouterAction.DEVICES -> {
                networkSubTab = 0
                activeTab = AppTab.NETWORK
            }
            RouterAction.WIFI, RouterAction.SPEED_LIMIT -> {
                networkSubTab = 1
                activeTab = AppTab.NETWORK
            }
            RouterAction.MAC_FILTER -> {
                networkSubTab = 2
                activeTab = AppTab.NETWORK
            }
            RouterAction.DSL_INFO -> {
                diagSubTab = 0
                activeTab = AppTab.DIAG
            }
            RouterAction.DNS -> {
                diagSubTab = 2
                activeTab = AppTab.DIAG
            }
            RouterAction.REBOOT, RouterAction.FACTORY_RESET, RouterAction.WAN_PPPOE -> {
                activeTab = AppTab.TOOLS
            }
            RouterAction.HOME -> openRouterWebManually(RouterAction.HOME)
        }
    }

    LaunchedEffect(Unit) {
        AdManager.initCached(context)
        refreshRouter()
        AdManager.refreshRemoteConfig(context)
    }

    val dslDiagnosis = remember(dslStats) { NetworkTools.analyzeDsl(dslStats) }
    val intruderCount = remember(devices) { devices.count { !it.isRouter && !it.isKnown } }

    RouterProTheme(darkTheme = darkMode) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            when {
                !onboardingDone -> OnboardingScreen(
                    initialModel = selectedModel,
                    initialUser = adminUser,
                    initialPass = adminPass,
                    onWhatsAppSupport = { openWhatsAppSupport(context) },
                    onFinish = { model, u, p ->
                        selectedModel = model
                        store.setSelectedModel(model)
                        if (u.isNotBlank() || p.isNotBlank()) {
                            adminUser = u
                            adminPass = p
                            store.saveAdmin(u, p, customGateway)
                        }
                        store.setOnboardingDone(true)
                        onboardingDone = true
                        refreshRouter()
                    }
                )

                showQuotaSync -> QuotaSyncScreen(
                    currentQuota = quota,
                    darkMode = darkMode,
                    onQuotaSynced = { updated ->
                        store.saveQuota(updated)
                        quota = updated
                        showQuotaSync = false
                        Toast.makeText(context, "تم تحديث رصيد الباقة الحقيقي", Toast.LENGTH_SHORT).show()
                    },
                    onClose = { showQuotaSync = false }
                )

                else -> AmbientGlassBackground(darkTheme = darkMode) {
                    Scaffold(
                        containerColor = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.onBackground,
                        topBar = {
                            TopAppBar(
                                title = {
                                    Text(
                                        "راوتر برو",
                                        fontWeight = FontWeight.ExtraBold,
                                        color = MaterialTheme.colorScheme.onBackground
                                    )
                                },
                                actions = {
                                    Surface(
                                        onClick = { openWhatsAppSupport(context) },
                                        shape = CircleShape,
                                        color = AppColors.WhatsApp.copy(alpha = 0.16f),
                                        contentColor = AppColors.WhatsApp,
                                        border = BorderStroke(1.dp, AppColors.WhatsApp.copy(alpha = 0.48f)),
                                        modifier = Modifier.padding(end = 12.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                Icons.Rounded.Chat,
                                                contentDescription = "دعم فني واتساب",
                                                tint = AppColors.WhatsApp,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                "الدعم",
                                                color = AppColors.WhatsApp,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                },
                                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
                            )
                        },
                        bottomBar = {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .navigationBarsPadding()
                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                AdBannerSlot(adConfig = adConfig)
                                Surface(
                                    shape = RoundedCornerShape(28.dp),
                                    color = if (darkMode) Color(0xFF0E182B).copy(alpha = 0.94f) else Color.White.copy(alpha = 0.96f),
                                    contentColor = MaterialTheme.colorScheme.onSurface,
                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 6.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        AppTab.entries.forEach { tab ->
                                            val selected = activeTab == tab
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(22.dp))
                                                    .background(
                                                        if (selected) AppColors.Cyan.copy(alpha = 0.18f) else Color.Transparent
                                                    )
                                                    .clickable { activeTab = tab }
                                                    .padding(vertical = 8.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally
                                            ) {
                                                Icon(
                                                    tab.icon,
                                                    contentDescription = tab.label,
                                                    tint = if (selected) AppColors.Cyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.size(21.dp)
                                                )
                                                Text(
                                                    text = tab.label,
                                                    fontSize = 10.sp,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (selected) AppColors.Cyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                                Text(
                                    text = "تصميم وإنشاء Ahmed",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp)
                                )
                            }
                        }
                    ) { padding ->
                        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                            when (activeTab) {
                                AppTab.HOME -> HomeDashboard(
                                    routerInfo = routerInfo,
                                    isDetecting = isDetecting,
                                    deviceCount = devices.size,
                                    intruderCount = intruderCount,
                                    quota = quota,
                                    dslDiagnosis = dslDiagnosis,
                                    onRefresh = { refreshRouter() },
                                    onSyncQuota = { showQuotaSync = true },
                                    onOpenDevices = { networkSubTab = 0; activeTab = AppTab.NETWORK },
                                    onOpenWifiQr = { networkSubTab = 1; activeTab = AppTab.NETWORK },
                                    onOpenDsl = { diagSubTab = 0; activeTab = AppTab.DIAG },
                                    onOpenPing = { diagSubTab = 1; activeTab = AppTab.DIAG },
                                    onOpenDns = { diagSubTab = 2; activeTab = AppTab.DIAG },
                                    onOpenVault = { activeTab = AppTab.TOOLS },
                                    onOpenRouterAction = { handleHomeRouterAction(it) }
                                )

                                AppTab.NETWORK -> DevicesAndWifiScreen(
                                    subTab = networkSubTab,
                                    onSubTabChange = { networkSubTab = it },
                                    devices = devices,
                                    isScanning = isScanning,
                                    scanProgress = scanProgress,
                                    onScanDevices = { startLanScan() },
                                    onRenameDevice = { key, name ->
                                        store.setNickname(key, name)
                                        devices = devices.map { if (it.deviceKey == key) it.copy(nickname = name) else it }
                                    },
                                    onToggleTrust = { key, trusted ->
                                        store.setDeviceTrusted(key, trusted)
                                        devices = devices.map { if (it.deviceKey == key) it.copy(isKnown = trusted) else it }
                                    },
                                    wifiConfig = wifiConfig,
                                    onSaveWifiConfig = {
                                        store.saveWifiConfig(it)
                                        wifiConfig = it
                                    },
                                    onOpenRouterAction = { openRouterWebManually(it) },
                                    routerInfo = routerInfo,
                                    adminUser = adminUser,
                                    adminPass = adminPass
                                )

                                AppTab.DIAG -> DiagnosticsAndDnsScreen(
                                    subTab = diagSubTab,
                                    onSubTabChange = { diagSubTab = it },
                                    dslStats = dslStats,
                                    onSaveDslStats = {
                                        store.saveDslStats(it)
                                        dslStats = it
                                    },
                                    pingResults = pingResults,
                                    isPinging = isPinging,
                                    onRunPingTest = { runPingSuite() },
                                    onOpenRouterAction = { openRouterWebManually(it) },
                                    routerInfo = routerInfo,
                                    adminUser = adminUser,
                                    adminPass = adminPass
                                )

                                AppTab.WEB -> RouterWebViewScreen(
                                    routerInfo = routerInfo,
                                    adminUser = adminUser,
                                    adminPass = adminPass,
                                    pppoe = pppoe,
                                    pendingAction = pendingAction,
                                    actionNonce = actionNonce
                                )

                                AppTab.TOOLS -> ToolsAndAccountScreen(
                                    adminUser = adminUser,
                                    adminPass = adminPass,
                                    customGateway = customGateway,
                                    pppoe = pppoe,
                                    quota = quota,
                                    darkMode = darkMode,
                                    onSaveAdmin = { u, p, gw ->
                                        store.saveAdmin(u, p, gw)
                                        adminUser = u
                                        adminPass = p
                                        customGateway = gw
                                        refreshRouter()
                                    },
                                    onSavePppoe = {
                                        store.savePppoe(it)
                                        pppoe = it
                                    },
                                    onSaveQuota = {
                                        store.saveQuota(it)
                                        quota = it
                                    },
                                    onToggleDarkMode = {
                                        store.setDarkMode(it)
                                        darkMode = it
                                    },
                                    onOpenRouterAction = { openRouterWebManually(it) },
                                    routerInfo = routerInfo
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
