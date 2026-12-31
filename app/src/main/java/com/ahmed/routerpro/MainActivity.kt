package com.ahmed.routerpro

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ahmed.routerpro.ads.AdBannerSlot
import com.ahmed.routerpro.ads.AdManager
import com.ahmed.routerpro.data.SecureStore
import com.ahmed.routerpro.model.ConnectedDevice
import com.ahmed.routerpro.model.PingResult
import com.ahmed.routerpro.model.RouterAction
import com.ahmed.routerpro.model.RouterInfo
import com.ahmed.routerpro.net.NetworkTools
import com.ahmed.routerpro.net.RouterDetector
import com.ahmed.routerpro.ui.DevicesAndWifiScreen
import com.ahmed.routerpro.ui.DiagnosticsAndDnsScreen
import com.ahmed.routerpro.ui.HomeDashboard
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RouterProApp() {
    val context = LocalContext.current
    val store = remember { SecureStore(context) }
    val scope = rememberCoroutineScope()

    var darkMode by remember { mutableStateOf(store.isDarkMode()) }
    var activeTab by remember { mutableStateOf(AppTab.HOME) }
    var networkSubTab by remember { mutableIntStateOf(0) }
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
            routerInfo = RouterDetector.detectRouter(context, customGateway.ifBlank { null })
            isDetecting = false
        }
    }

    fun startLanScan() {
        if (isScanning) return
        scope.launch {
            isScanning = true
            scanProgress = 0f
            devices = NetworkTools.scanLanDevices(
                gatewayIp = routerInfo.gatewayIp,
                nicknames = store.getNicknames(),
                knownIds = store.getKnownDevices()
            ) { scanProgress = it }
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

    fun openRouterAction(action: RouterAction) {
        AdManager.maybeShowInterstitial(context) {
            pendingAction = action
            actionNonce++
            activeTab = AppTab.WEB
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
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = { Text("راوتر برو", fontWeight = FontWeight.Bold) },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                },
                bottomBar = {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding()
                        ) {
                            AdBannerSlot(adConfig = adConfig)
                            NavigationBar(
                                containerColor = MaterialTheme.colorScheme.surface,
                                windowInsets = WindowInsets(0, 0, 0, 0)
                            ) {
                                AppTab.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = activeTab == tab,
                                        onClick = { activeTab = tab },
                                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                                        label = { Text(tab.label, maxLines = 1) }
                                    )
                                }
                            }
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                            )
                            Text(
                                text = "تصميم وإنشاء Ahmed",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                            )
                        }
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
                            onOpenDevices = { networkSubTab = 0; activeTab = AppTab.NETWORK },
                            onOpenWifiQr = { networkSubTab = 1; activeTab = AppTab.NETWORK },
                            onOpenDsl = { diagSubTab = 0; activeTab = AppTab.DIAG },
                            onOpenPing = { diagSubTab = 1; activeTab = AppTab.DIAG },
                            onOpenDns = { diagSubTab = 2; activeTab = AppTab.DIAG },
                            onOpenVault = { activeTab = AppTab.TOOLS },
                            onOpenRouterAction = { openRouterAction(it) }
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
                            onOpenRouterAction = { openRouterAction(it) }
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
                            onOpenRouterAction = { openRouterAction(it) }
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
                            onOpenRouterAction = { openRouterAction(it) }
                        )
                    }
                }
            }
        }
    }
}
