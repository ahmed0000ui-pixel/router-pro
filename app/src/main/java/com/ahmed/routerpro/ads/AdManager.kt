package com.ahmed.routerpro.ads

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.ahmed.routerpro.model.AdConfig
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object AdManager {

    private const val REMOTE_CONFIG_URL =
        "https://raw.githubusercontent.com/ahmed0000ui-pixel/router-pro/main/ads_config.json"

    // معرّفات اختبار رسمية من Google AdMob
    const val TEST_BANNER_ID = "ca-app-pub-3940256099942544/6300978111"
    const val TEST_INTERSTITIAL_ID = "ca-app-pub-3940256099942544/1033173712"

    private const val PREFS = "router_pro_ads_cache"
    private const val KEY_JSON = "config_json"

    private val mainHandler = Handler(Looper.getMainLooper())

    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    private var sdkInitialized = false
    private var interstitialAd: InterstitialAd? = null
    private var isLoadingInterstitial = false
    private var actionCounter = 0

    var config by mutableStateOf(AdConfig())
        private set

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    fun initCached(context: Context) {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_JSON, null)
        if (!raw.isNullOrBlank()) {
            config = parseConfig(raw)
        }
        if (config.adsEnabled) {
            ensureSdkAndPreload(context.applicationContext)
        }
    }

    suspend fun refreshRemoteConfig(context: Context) {
        val appCtx = context.applicationContext
        val body = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder()
                    .url(REMOTE_CONFIG_URL)
                    .header("Cache-Control", "no-cache")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull()
        }
        if (!body.isNullOrBlank()) {
            val parsed = parseConfig(body)
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_JSON, body)
                .apply()
            runOnMain {
                config = parsed
                if (parsed.adsEnabled) {
                    ensureSdkAndPreload(appCtx)
                } else {
                    interstitialAd = null
                }
            }
        }
    }

    private fun parseConfig(raw: String): AdConfig = runCatching {
        val o = JSONObject(raw)
        val useTest = o.optBoolean("use_test_ads", true)
        val bannerRaw = o.optString("banner_unit_id", TEST_BANNER_ID).ifBlank { TEST_BANNER_ID }
        val interRaw = o.optString("interstitial_unit_id", TEST_INTERSTITIAL_ID).ifBlank { TEST_INTERSTITIAL_ID }
        AdConfig(
            adsEnabled = o.optBoolean("ads_enabled", false),
            bannerEnabled = o.optBoolean("banner_enabled", false),
            interstitialEnabled = o.optBoolean("interstitial_enabled", false),
            interstitialEveryClicks = o.optInt("interstitial_every_clicks", 4).coerceAtLeast(1),
            useTestAds = useTest,
            bannerUnitId = if (useTest) TEST_BANNER_ID else bannerRaw,
            interstitialUnitId = if (useTest) TEST_INTERSTITIAL_ID else interRaw
        )
    }.getOrDefault(AdConfig())

    private fun ensureSdkAndPreload(appCtx: Context) {
        runOnMain {
            if (!sdkInitialized) {
                sdkInitialized = true
                runCatching {
                    MobileAds.initialize(appCtx) {
                        if (config.adsEnabled && config.interstitialEnabled) {
                            preloadInterstitial(appCtx)
                        }
                    }
                }.onFailure {
                    sdkInitialized = false
                }
            } else if (config.adsEnabled && config.interstitialEnabled) {
                preloadInterstitial(appCtx)
            }
        }
    }

    private fun preloadInterstitial(appCtx: Context) {
        runOnMain {
            if (isLoadingInterstitial || interstitialAd != null) return@runOnMain
            if (!config.adsEnabled || !config.interstitialEnabled) return@runOnMain
            isLoadingInterstitial = true
            val unitId = if (config.useTestAds) TEST_INTERSTITIAL_ID else config.interstitialUnitId
            runCatching {
                InterstitialAd.load(
                    appCtx,
                    unitId,
                    AdRequest.Builder().build(),
                    object : InterstitialAdLoadCallback() {
                        override fun onAdLoaded(ad: InterstitialAd) {
                            interstitialAd = ad
                            isLoadingInterstitial = false
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            interstitialAd = null
                            isLoadingInterstitial = false
                        }
                    }
                )
            }.onFailure {
                interstitialAd = null
                isLoadingInterstitial = false
            }
        }
    }

    fun maybeShowInterstitial(context: Context, onContinue: () -> Unit) {
        val cfg = config
        if (!cfg.adsEnabled || !cfg.interstitialEnabled) {
            onContinue()
            return
        }
        actionCounter++
        if (actionCounter < cfg.interstitialEveryClicks) {
            preloadInterstitial(context.applicationContext)
            onContinue()
            return
        }
        val activity = context.findActivity()
        val ad = interstitialAd
        if (activity == null || ad == null) {
            preloadInterstitial(context.applicationContext)
            onContinue()
            return
        }
        actionCounter = 0
        interstitialAd = null
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                preloadInterstitial(context.applicationContext)
                onContinue()
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                preloadInterstitial(context.applicationContext)
                onContinue()
            }
        }
        runCatching { ad.show(activity) }.onFailure { onContinue() }
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

@Composable
fun AdBannerSlot(adConfig: AdConfig) {
    if (!adConfig.adsEnabled || !adConfig.bannerEnabled) return
    val unitId = remember(adConfig.useTestAds, adConfig.bannerUnitId) {
        if (adConfig.useTestAds) AdManager.TEST_BANNER_ID else adConfig.bannerUnitId
    }
    key(unitId) {
        var adViewRef by remember { mutableStateOf<AdView?>(null) }
        DisposableEffect(Unit) {
            onDispose {
                runCatching { adViewRef?.destroy() }
                adViewRef = null
            }
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().wrapContentHeight(),
            factory = { ctx ->
                AdView(ctx).apply {
                    setAdSize(AdSize.BANNER)
                    adUnitId = unitId
                    loadAd(AdRequest.Builder().build())
                    adViewRef = this
                }
            }
        )
    }
}
