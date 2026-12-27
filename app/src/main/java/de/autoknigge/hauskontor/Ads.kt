package de.autoknigge.hauskontor

import android.app.Activity
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform

/** Einwilligungsabfrage (Google UMP), Start-Anzeige und Banner am Fuß der App. */
class AdsController(private val activity: Activity) {
    var ready by mutableStateOf(false)
        private set
    var privacyOptionsRequired by mutableStateOf(false)
        private set

    private var started = false
    private var initialized = false

    fun start() {
        if (started) return
        started = true
        val info = UserMessagingPlatform.getConsentInformation(activity)
        if (info.canRequestAds()) init()
        info.requestConsentInfoUpdate(
            activity,
            ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) {
                    privacyOptionsRequired = info.privacyOptionsRequirementStatus ==
                        ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
                    if (info.canRequestAds()) init()
                }
            },
            { if (info.canRequestAds()) init() }
        )
        privacyOptionsRequired = info.privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
    }

    fun showPrivacyOptions() {
        UserMessagingPlatform.showPrivacyOptionsForm(activity) {
            if (UserMessagingPlatform.getConsentInformation(activity).canRequestAds()) init()
        }
    }

    private fun init() {
        if (initialized) return
        initialized = true
        MobileAds.initialize(activity) { }
        ready = true
        Inter.preload(activity)
        if (!startAdHandled) {
            startAdHandled = true
            loadStartAd()
        }
    }

    /** Kurze Anzeige beim Start: einmal je App-Start, nur wenn sie schnell genug geladen ist. */
    private fun loadStartAd() {
        var timedOut = false
        val handler = Handler(Looper.getMainLooper())
        handler.postDelayed({ timedOut = true }, 4000)
        AppOpenAd.load(
            activity,
            BuildConfig.ADMOB_START_ID,
            AdRequest.Builder().build(),
            object : AppOpenAd.AppOpenAdLoadCallback() {
                override fun onAdLoaded(ad: AppOpenAd) {
                    handler.removeCallbacksAndMessages(null)
                    if (timedOut || activity.isFinishing || activity.isDestroyed) return
                    ad.show(activity)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    handler.removeCallbacksAndMessages(null)
                }
            }
        )
    }

    companion object {
        private var startAdHandled = false
    }
}

/** Banner am Fuß. Der Platz ist fest reserviert, das Layout springt also nicht. */
@Composable
fun BannerBar(ads: AdsController) {
    val ctx = LocalContext.current
    val widthDp = LocalConfiguration.current.screenWidthDp
    Box(Modifier.fillMaxWidth().height(60.dp)) {
        if (ads.ready) {
            AndroidView(
                modifier = Modifier.fillMaxWidth(),
                factory = {
                    AdView(it).apply {
                        adUnitId = BuildConfig.ADMOB_BANNER_ID
                        setAdSize(AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(ctx, widthDp))
                        var retries = 0
                        val h = Handler(Looper.getMainLooper())
                        adListener = object : AdListener() {
                            override fun onAdLoaded() {
                                retries = 0
                            }

                            override fun onAdFailedToLoad(error: LoadAdError) {
                                if (retries >= 3) return
                                val wait = 30_000L shl retries
                                retries++
                                h.postDelayed({ loadAd(AdRequest.Builder().build()) }, wait)
                            }
                        }
                        loadAd(AdRequest.Builder().build())
                    }
                }
            )
        }
    }
}

/** Zwischenanzeige: vorgeladen, höchstens alle 3 Minuten; ohne bereite Anzeige geht es sofort weiter. */
object Inter {
    private var ad: InterstitialAd? = null
    private var loading = false
    private var lastShown = 0L
    private const val MIN_GAP_MS = 3 * 60_000L

    fun preload(activity: Activity) {
        if (ad != null || loading) return
        if (!UserMessagingPlatform.getConsentInformation(activity).canRequestAds()) return
        loading = true
        InterstitialAd.load(
            activity.applicationContext, BuildConfig.ADMOB_INTER_ID, AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(a: InterstitialAd) { ad = a; loading = false }
                override fun onAdFailedToLoad(e: LoadAdError) { ad = null; loading = false }
            }
        )
    }

    fun show(activity: Activity, then: () -> Unit) {
        val a = ad
        if (a == null || activity.isFinishing || activity.isDestroyed || System.currentTimeMillis() - lastShown < MIN_GAP_MS) {
            preload(activity); then(); return
        }
        ad = null
        var done = false
        fun next() { if (!done) { done = true; preload(activity); then() } }
        a.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() = next()
            override fun onAdFailedToShowFullScreenContent(e: com.google.android.gms.ads.AdError) = next()
            override fun onAdShowedFullScreenContent() { lastShown = System.currentTimeMillis() }
        }
        a.show(activity)
    }
}

/** Native Anzeige als Karte (Dashboard). Bleibt unsichtbar ohne Einwilligung oder ohne Anzeige. */
@Composable
fun NativeAdCard() {
    val activity = LocalContext.current as? Activity ?: return
    var ad by remember { mutableStateOf<com.google.android.gms.ads.nativead.NativeAd?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        var destroyed = false
        if (UserMessagingPlatform.getConsentInformation(activity).canRequestAds()) {
            com.google.android.gms.ads.AdLoader.Builder(activity, BuildConfig.ADMOB_NATIVE_ID)
                .forNativeAd { n -> if (destroyed || activity.isDestroyed) n.destroy() else ad = n }
                .build().loadAd(AdRequest.Builder().build())
        }
        onDispose { destroyed = true; ad?.destroy(); ad = null }
    }
    val n = ad ?: return
    AndroidView(
        modifier = Modifier.fillMaxWidth(),
        factory = { ctx ->
            val d = ctx.resources.displayMetrics.density
            fun dp(v: Int) = (v * d).toInt()
            val view = com.google.android.gms.ads.nativead.NativeAdView(ctx)
            val col = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(12))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFF123A2E.toInt()); cornerRadius = dp(14).toFloat(); setStroke(dp(1), 0xFFE3B341.toInt())
                }
            }
            col.addView(android.widget.TextView(ctx).apply {
                text = "Anzeige"; textSize = 11f; setTextColor(0xFF1A1200.toInt()); setBackgroundColor(0xFFE3B341.toInt())
                setPadding(dp(6), dp(1), dp(6), dp(1))
            }, android.widget.LinearLayout.LayoutParams(-2, -2))
            val head = android.widget.TextView(ctx).apply {
                text = n.headline; textSize = 16f; setTextColor(0xFFE3B341.toInt()); typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            col.addView(head, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            view.headlineView = head
            val media = com.google.android.gms.ads.nativead.MediaView(ctx)
            col.addView(media, android.widget.LinearLayout.LayoutParams(-1, dp(150)).apply { topMargin = dp(6) })
            view.mediaView = media
            n.body?.let {
                val body = android.widget.TextView(ctx).apply { text = it; textSize = 13f; setTextColor(0xFFEAF2EE.toInt()) }
                col.addView(body, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
                view.bodyView = body
            }
            n.callToAction?.let {
                val cta = android.widget.Button(ctx).apply { text = it; isAllCaps = false; isClickable = false }
                col.addView(cta, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
                view.callToActionView = cta
            }
            view.addView(col)
            view.setNativeAd(n)
            view
        }
    )
}
