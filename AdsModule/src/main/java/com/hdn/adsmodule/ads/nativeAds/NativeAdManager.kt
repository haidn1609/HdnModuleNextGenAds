package com.hdn.adsmodule.ads.nativeAds

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.RatingBar
import android.widget.TextView
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.common.VideoOptions
import com.google.android.libraries.ads.mobile.sdk.common.AdValue as SdkAdValue
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaView
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdView
import com.hdn.adsmodule.R
import com.hdn.adsmodule.ads.AdsController
import com.hdn.adsmodule.ads.AdsManager
import com.hdn.adsmodule.ads.MainThread
import com.hdn.adsmodule.model.AdValue
import com.hdn.adsmodule.model.AdsLog
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import kotlin.collections.forEach
import kotlin.collections.isNotEmpty
import kotlin.let
import kotlin.ranges.coerceAtLeast
import kotlin.text.isNullOrEmpty

class NativeAdManager(
    private val key: String, private val adUnitIds: List<String>
) {

    private val cachedAds = ArrayDeque<NativeAd>()
    private val activeAds = linkedSetOf<NativeAd>()
    private var desiredCacheSize = 1
    var isLoading: Boolean = false
        private set

    private enum class LoadMode {
        CACHE, NO_CACHE
    }

    private var pendingShow: PendingShow? = null
    private var currentIndex = 0

    private data class PendingShow(
        val activityRef: WeakReference<Activity>,
        val containerRef: WeakReference<FrameLayout>,
        val layoutResId: Int,
        // Báo khi đã thử hết ID mà không có ad để show (vd. dialog native full tự đóng, không để trống)
        val onFailed: (() -> Unit)? = null
    )

    fun preload(
        activity: Activity, cacheSize: Int = 1
    ) {

        if (!AdsController.canShowAds()) {
            destroy()
            return
        }

        desiredCacheSize = cacheSize.coerceAtLeast(0)

        if (desiredCacheSize == 0) {
            return
        }

        if (adUnitIds.isEmpty() || isLoading || cachedAds.size >= desiredCacheSize) {
            return
        }

        isLoading = true
        currentIndex = 0

        loadNextAd(activity, LoadMode.CACHE)
    }

    private fun loadNextAd(
        activity: Activity, mode: LoadMode
    ) {

        if (currentIndex >= adUnitIds.size) {
            isLoading = false
            tryShowPending()
            return
        }

        val adUnitId = adUnitIds[currentIndex]

        // NextGen: dùng NativeAdLoader.load + NativeAdRequest; video options nằm trong request
        val request = NativeAdRequest.Builder(adUnitId, listOf(NativeAd.NativeAdType.NATIVE))
            .setVideoOptions(VideoOptions.Builder().setStartMuted(true).build())
            .build()

        NativeAdLoader.load(
            request,
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(ad: NativeAd) = MainThread.run {

                    activeAds.add(ad)

                    // NextGen: paid + click gộp vào adEventCallback (thay OnPaidEventListener + AdListener)
                    ad.adEventCallback = object : NativeAdEventCallback {
                        override fun onAdClicked() {
                            AdsManager.onAdsLog(
                                AdsLog(key, adUnitId, AdsLog.Action.ADS_CLICK, AdsLog.Action.SHOW, null)
                            )
                        }

                        override fun onAdPaid(value: SdkAdValue) {
                            AdsManager.onAdsPair(
                                AdValue(value, ad.getResponseInfo().loadedAdSourceResponseInfo)
                            )
                        }
                    }

                    when (mode) {

                        LoadMode.CACHE -> {
                            cachedAds.addLast(ad)

                            isLoading = false
                            tryShowPending()

                            if (desiredCacheSize > 0 && cachedAds.size < desiredCacheSize) {
                                preload(activity, desiredCacheSize)
                            }
                        }

                        LoadMode.NO_CACHE -> {

                            isLoading = false

                            val pending = pendingShow

                            val container = pending?.containerRef?.get()

                            if (pending != null && container != null) {

                                val adView = activity.layoutInflater.inflate(
                                    pending.layoutResId, container, false
                                ) as NativeAdView

                                populateNativeAdView(
                                    activity, adView, ad, container
                                )

                                pendingShow = null
                            } else {
                                releaseAd(ad)
                            }
                        }
                    }

                    AdsManager.onAdsLog(
                        AdsLog(key, adUnitId, AdsLog.Action.LOAD, AdsLog.Mess.LOAD_SUCCESS, null)
                    )
                }

                override fun onAdFailedToLoad(adError: LoadAdError) = MainThread.run {

                    AdsManager.onAdsLog(
                        AdsLog(key, adUnitId, AdsLog.Action.LOAD, AdsLog.Mess.LOAD_FAILED, adError)
                    )

                    currentIndex++

                    loadNextAd(activity, mode)
                }
            }
        )
    }

    private fun tryShowPending() {

        val pending = pendingShow ?: return

        val activity = pending.activityRef.get()
        val container = pending.containerRef.get()

        AdsManager.onAdsLog(
            AdsLog(
                key, "", "try_show_pending", "call_show_pending", null
            )
        )

        if (activity == null || container == null) {

            AdsManager.onAdsLog(
                AdsLog(
                    key, "", "try_show_pending", "err_view_unavailable", null
                )
            )

            pendingShow = null
            return
        }

        val ad = pollCachedAd()

        if (ad == null) {

            AdsManager.onAdsLog(
                AdsLog(
                    key, "", "try_show_pending", "err_ad_null", null
                )
            )

            // Có người chờ báo lỗi (dialog native full): báo rồi bỏ lượt chờ; không có thì giữ chờ như cũ
            pending.onFailed?.let {
                pendingShow = null
                it()
            }
            return
        }

        val adView = activity.layoutInflater.inflate(
            pending.layoutResId, container, false
        ) as NativeAdView

        AdsManager.onAdsLog(
            AdsLog(
                key, "", "try_show_pending", AdsLog.Mess.CALL_SHOW, null
            )
        )

        populateNativeAdView(
            activity, adView, ad, container
        )

        pendingShow = null

        // FIX cacheSize = 0
        if (desiredCacheSize > 0 && cachedAds.size < desiredCacheSize && !isLoading) {
            preload(activity, desiredCacheSize)
        }
    }

    fun show(
        activity: Activity,
        container: FrameLayout,
        layoutResId: Int,
        loadIfMissing: Boolean = false,
        cacheSize: Int = 1
    ): Boolean {

        if (!AdsController.canShowAds()) {
            container.removeAllViews()
            destroy()
            return false
        }

        desiredCacheSize = cacheSize.coerceAtLeast(0)

        pollCachedAd()?.let { ad ->

            val adView = activity.layoutInflater.inflate(
                layoutResId, container, false
            ) as NativeAdView

            populateNativeAdView(
                activity, adView, ad, container
            )

            // FIX cacheSize = 0
            if (desiredCacheSize > 0 && cachedAds.size < desiredCacheSize && !isLoading) {
                preload(activity, desiredCacheSize)
            }

            return true
        }

        pendingShow = PendingShow(
            activityRef = WeakReference(activity),
            containerRef = WeakReference(container),
            layoutResId = layoutResId
        )

        if (loadIfMissing && !isLoading) {
            preload(activity, desiredCacheSize)
        }

        return false
    }

    fun loadAndShow(
        activity: Activity, container: FrameLayout, layoutResId: Int, cacheSize: Int = 1,
        onFailed: (() -> Unit)? = null
    ): Boolean {

        if (!AdsController.canShowAds()) {
            container.removeAllViews()
            destroy()
            onFailed?.invoke()
            return false
        }

        desiredCacheSize = cacheSize.coerceAtLeast(0)

        pollCachedAd()?.let { ad ->

            val adView = activity.layoutInflater.inflate(
                layoutResId, container, false
            ) as NativeAdView

            populateNativeAdView(
                activity, adView, ad, container
            )

            if (desiredCacheSize > 0 && cachedAds.size < desiredCacheSize && !isLoading) {
                preload(activity, desiredCacheSize)
            }

            return true
        }

        pendingShow = PendingShow(
            WeakReference(activity), WeakReference(container), layoutResId, onFailed
        )

        if (!isLoading) {

            if (desiredCacheSize == 0) {
                loadSingleAdForShow(activity)
            } else {
                preload(activity, desiredCacheSize)
            }
        }

        return false
    }

    private fun loadSingleAdForShow(activity: Activity) {

        if (adUnitIds.isEmpty() || isLoading) return

        isLoading = true
        currentIndex = 0

        loadNextAd(activity, LoadMode.NO_CACHE)
    }

    private fun populateNativeAdView(
        activity: Activity,
        adView: NativeAdView,
        ad: NativeAd,
        container: FrameLayout,
    ) {

        if (activity.isFinishing || activity.isDestroyed) {

            AdsManager.onAdsLog(
                AdsLog(
                    key, "", AdsLog.Action.SHOW, AdsLog.Mess.ERR_ACTIVITY_UNAVAILABLE, null
                )
            )

            releaseAd(ad)
            return
        }

        AdsManager.onAdsLog(
            AdsLog(
                key, "", AdsLog.Action.SHOW, AdsLog.Mess.START_SHOW, null
            )
        )

        container.removeAllViews()

        if (adView.parent != null) {
            (adView.parent as? ViewGroup)?.removeView(adView)
        }

        container.addView(adView)

        // NextGen: registerNativeAd bắt buộc có MediaView -> layout native phải chứa R.id.media_view
        val mediaView = adView.findViewById<MediaView>(R.id.media_view)

        with(adView) {

            mediaView?.let { mv ->
                val mediaContent = ad.mediaContent
                if (mediaContent != null) {
                    mv.mediaContent = mediaContent
                    mv.visibility = View.VISIBLE
                } else {
                    mv.visibility = View.GONE
                }
            }

            bindText(R.id.primary, ad.headline) {
                headlineView = it
            }

            bindText(R.id.body, ad.body) {
                bodyView = it
            }

            bindText(R.id.cta, ad.callToAction) {
                callToActionView = it
            }

            bindText(R.id.secondary, ad.advertiser) {
                advertiserView = it
            }

            findViewById<ImageView>(R.id.icon)?.let { iv ->

                iconView = iv

                val icon = ad.icon?.drawable

                if (icon != null) {
                    iv.setImageDrawable(icon)
                    iv.visibility = View.VISIBLE
                } else {
                    iv.visibility = View.GONE
                }
            }

            findViewById<RatingBar>(R.id.rating_bar)?.let { rb ->

                starRatingView = rb

                val rating = ad.starRating

                if (rating != null) {
                    rb.rating = rating.toFloat()
                    rb.visibility = View.VISIBLE
                } else {
                    rb.visibility = View.GONE
                }
            }

            findViewById<View>(R.id.btnClose)?.let { btnClose ->

                btnClose.setOnClickListener {

                    AdsManager.onAdsLog(
                        AdsLog(
                            key, "", "ad_click", "close_click", null
                        )
                    )

                    container.removeAllViews()
                    destroy()
                }
            }

            // NextGen: mediaView có thể null (layout no-media không cần MediaView) -> registerNativeAd nhận nullable
            registerNativeAd(ad, mediaView)

            AdsManager.onAdsLog(
                AdsLog(
                    key, "", AdsLog.Action.SHOW, AdsLog.Mess.SHOW_DONE, null
                )
            )
        }
    }

    fun destroy() {
        activeAds.forEach {
            it.destroy()
        }

        activeAds.clear()
        cachedAds.clear()

        isLoading = false
        pendingShow = null
        currentIndex = 0
    }

    private fun pollCachedAd(): NativeAd? {

        while (cachedAds.isNotEmpty()) {

            val ad = cachedAds.removeFirst()

            if (activeAds.contains(ad)) {
                return ad
            }
        }

        return null
    }

    private fun releaseAd(ad: NativeAd) {
        cachedAds.remove(ad)
        activeAds.remove(ad)
        ad.destroy()
    }

    private inline fun NativeAdView.bindText(
        resId: Int, text: String?, registerView: (View) -> Unit
    ) {

        val view = findViewById<View>(resId) ?: return

        if (!text.isNullOrEmpty()) {

            if (view is TextView) {
                view.text = text
            }

            if (view is Button) {
                view.text = text
            }

            view.visibility = View.VISIBLE

            registerView(view)

        } else {
            view.visibility = View.GONE
        }
    }
}
