package com.hdn.adsmodule.ads.banner

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

import androidx.core.view.isNotEmpty
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRefreshCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.common.AdValue as SdkAdValue
import com.hdn.adsmodule.R
import com.hdn.adsmodule.ads.AdUnitParser
import com.hdn.adsmodule.ads.AdsController
import com.hdn.adsmodule.ads.AdsIdConfig
import com.hdn.adsmodule.ads.AdsManager
import com.hdn.adsmodule.ads.MainThread
import com.hdn.adsmodule.model.AdValue
import com.hdn.adsmodule.model.AdsLog
import com.hdn.adsmodule.model.BannerMargin
import com.hdn.adsmodule.model._enum.BannerType

object BannerAds {
    private fun getBannerIdDefault(bannerType: BannerType): List<String> =
        when (bannerType) {
            BannerType.COLLAPSIBLE -> {
                AdUnitParser.parse(
                    if (AdsController.isDebug)
                        AdsIdConfig.Debug.BANNER
                    else
                        AdsIdConfig.Remote.BANNER_COLLAPSIBLE,

                    if (AdsController.isDebug)
                        AdsIdConfig.Debug.BANNER
                    else
                        AdsIdConfig.Release.BANNER_COLLAPSIBLE
                )
            }

            BannerType.NORMAL -> {
                AdUnitParser.parse(
                    if (AdsController.isDebug)
                        AdsIdConfig.Debug.BANNER
                    else
                        AdsIdConfig.Remote.BANNER,

                    if (AdsController.isDebug)
                        AdsIdConfig.Debug.BANNER
                    else
                        AdsIdConfig.Release.BANNER
                )
            }
        }

    /** Banner NORMAL đã load, dùng lại giữa các màn. */
    private class CachedBanner(val view: AdView, var loaded: Boolean)

    // Cache theo kích thước AdSize (dp, rộng x cao): mỗi size giữ AdView riêng, tránh dùng lại AdView
    // to hơn container (bị cắt) hay sai size (50 vs 250). Cùng size thì vẫn dùng chung giữa các màn.
    private val normalBanners = mutableMapOf<Pair<Int, Int>, CachedBanner>()

    private val AdSize.key get() = width to height

    // NextGen: request cần adUnitId + adSize ngay từ Builder; collapsible dùng setGoogleExtrasBundle thay AdMobAdapter
    private fun buildRequest(type: BannerType, adUnitId: String, adSize: AdSize): BannerAdRequest {
        val builder = BannerAdRequest.Builder(adUnitId, adSize)
        if (type == BannerType.COLLAPSIBLE) {
            builder.setGoogleExtrasBundle(Bundle().apply { putString("collapsible", "bottom") })
        }
        return builder.build()
    }

    /** Adaptive size theo bề rộng màn hình trừ margin start + end. */
    @JvmOverloads
    fun getAdSize(activity: Activity, margin: BannerMargin = BannerMargin.NONE): AdSize {
        val outMetrics = DisplayMetrics()
        activity.windowManager.defaultDisplay.getMetrics(outMetrics)
        val adWidth = (outMetrics.widthPixels / outMetrics.density).toInt() - margin.start - margin.end
        // Anchored adaptive thường (~50dp), thấp hơn getLargeAnchored (50-150dp) — giống chiều cao bản cũ.
        // NextGen chỉ còn bản này (deprecated) cho height thường; getLarge quá cao.
        @Suppress("DEPRECATION")
        return AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, adWidth)
    }

    @SuppressLint("InflateParams")
    @JvmStatic
    fun createBannerView(
        activity: Activity,
        type: BannerType,
        adUnitIds: List<String> = getBannerIdDefault(type),
        margin: BannerMargin = BannerMargin.NONE,
        // null = adaptive theo bề rộng màn hình; truyền vào để dùng size cố định, vd AdSize.MEDIUM_RECTANGLE (300x250)
        adSize: AdSize? = null,
        onFinished: ((View) -> Unit)? = null,
    ): View {
        if (!AdsController.canShowAds()) {
            normalBanners.values.forEach { it.view.destroy() }
            normalBanners.clear()

            val emptyView = View(activity)
            emptyView.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0
            )
            onFinished?.invoke(emptyView)
            return emptyView
        }
        AdsManager.onAdsLog(
            AdsLog(
                if (type == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                "",
                AdsLog.Mess.CALL_SHOW,
                "",
                null
            )
        )
        val viewRoot =
            LayoutInflater.from(activity).inflate(R.layout.banner_ads, null, false)//loading layout
        if (!margin.isEmpty) {
            val density = activity.resources.displayMetrics.density
            viewRoot.layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = (margin.start * density).toInt()
                topMargin = (margin.top * density).toInt()
                marginEnd = (margin.end * density).toInt()
                bottomMargin = (margin.bottom * density).toInt()
            }
        }
        val adViewContainer: LinearLayout = viewRoot.findViewById(R.id.adView_container)
        val loadingText: View = viewRoot.findViewById(R.id.tv_loading)
        val loadingOverlay: View = viewRoot.findViewById(R.id.view_d)

        val bannerType = type

        val adSize = adSize ?: getAdSize(activity, margin)
        val idsToUse = adUnitIds.ifEmpty { getBannerIdDefault(bannerType) }
        loadingText.minimumHeight = adSize.getHeightInPixels(activity)

        if (bannerType == BannerType.NORMAL) {
            val cachedBanner = normalBanners[adSize.key]
            if (cachedBanner != null) {
                val cachedView = cachedBanner.view
                (cachedView.parent as? LinearLayout)?.removeView(cachedView)
                adViewContainer.removeAllViews()
                adViewContainer.addView(cachedView)
                if (cachedBanner.loaded || adViewContainer.isNotEmpty()) {
                    hideLoading(loadingText, loadingOverlay)
                    AdsManager.onAdsLog(
                        AdsLog(AdsLog.Type.BANNER, "", AdsLog.Action.SHOW, AdsLog.Mess.SHOW_SUCCESS, null)
                    )
                } else {
                    showLoading(loadingText, loadingOverlay)
                    AdsManager.onAdsLog(
                        AdsLog(AdsLog.Type.BANNER, "", AdsLog.Action.SHOW, AdsLog.Mess.SHOW_FAILED, null)
                    )
                }
            } else {
                AdsManager.onAdsLog(AdsLog(AdsLog.Type.BANNER, "", AdsLog.Action.CALL_LOAD, "", null))
                showLoading(loadingText, loadingOverlay)
                loadBannerByIndex(
                    activity = activity,
                    ids = idsToUse,
                    index = 0,
                    bannerType = bannerType,
                    adSize = adSize,
                    loadingText = loadingText,
                    loadingOverlay = loadingOverlay,
                    adViewContainer = adViewContainer
                )
            }
        } else {
            AdsManager.onAdsLog(AdsLog(AdsLog.Type.BANNER_COLLAPSIBLE, "", AdsLog.Action.CALL_LOAD, "", null))
            showLoading(loadingText, loadingOverlay)
            loadBannerByIndex(
                activity = activity,
                ids = idsToUse,
                index = 0,
                bannerType = bannerType,
                adSize = adSize,
                loadingText = loadingText,
                loadingOverlay = loadingOverlay,
                adViewContainer = adViewContainer
            )
        }

        onFinished?.invoke(viewRoot)
        return viewRoot
    }

    private fun loadBannerByIndex(
        activity: Activity,
        ids: List<String>,
        index: Int,
        bannerType: BannerType,
        adSize: AdSize,
        loadingText: View,
        loadingOverlay: View,
        adViewContainer: LinearLayout
    ) {
        if (index >= ids.size) {
            if (bannerType == BannerType.NORMAL) {
                normalBanners.remove(adSize.key)
            }
            hideLoading(loadingText, loadingOverlay)
            return
        }

        val adUnitId = ids[index]
        // NextGen: AdView tự hiển thị ad sau khi loadAd; add vào container trước rồi load
        val adView = AdView(activity)
        adViewContainer.addView(adView)
        if (bannerType == BannerType.NORMAL && index == 0) {
            normalBanners[adSize.key] = CachedBanner(adView, loaded = false)
        }

        AdsManager.onAdsLog(
            AdsLog(
                if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                adUnitId,
                AdsLog.Action.LOAD,
                AdsLog.Mess.START_LOAD,
                null
            )
        )

        adView.loadAd(
            buildRequest(bannerType, adUnitId, adSize),
            object : AdLoadCallback<BannerAd> {
                override fun onAdLoaded(ad: BannerAd) = MainThread.run {
                    if (bannerType == BannerType.NORMAL) {
                        normalBanners[adSize.key] = CachedBanner(adView, loaded = true)
                    }

                    // NextGen: refresh fail đi qua callback riêng (không gọi lại onAdFailedToLoad),
                    // SDK giữ ad cũ và thử lại chu kỳ sau -> chỉ log, giữ nguyên banner + cache
                    ad.bannerAdRefreshCallback = object : BannerAdRefreshCallback {
                        override fun onAdFailedToRefresh(adError: LoadAdError) {
                            AdsManager.onAdsLog(
                                AdsLog(
                                    if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                                    adUnitId,
                                    AdsLog.Action.LOAD,
                                    AdsLog.Mess.REFRESH_FAILED,
                                    adError
                                )
                            )
                        }
                    }

                    ad.adEventCallback = object : BannerAdEventCallback {
                        override fun onAdClicked() {
                            AdsManager.onAdsLog(
                                AdsLog(
                                    if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                                    adUnitId,
                                    AdsLog.Action.ADS_CLICK,
                                    AdsLog.Action.SHOW,
                                    null
                                )
                            )
                        }

                        override fun onAdPaid(value: SdkAdValue) {
                            AdsManager.onAdsPair(
                                AdValue(value, ad.getResponseInfo().loadedAdSourceResponseInfo)
                            )
                        }
                    }

                    AdsManager.onAdsLog(
                        AdsLog(
                            if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                            adUnitId,
                            AdsLog.Action.LOAD,
                            AdsLog.Mess.LOAD_SUCCESS,
                            null
                        )
                    )
                    AdsManager.onAdsLog(
                        AdsLog(
                            if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                            "",
                            AdsLog.Action.SHOW,
                            AdsLog.Mess.SHOW_SUCCESS,
                            null
                        )
                    )
                    hideLoading(loadingText, loadingOverlay)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) = MainThread.run {
                    if (bannerType == BannerType.NORMAL) {
                        normalBanners.remove(adSize.key)
                    }
                    AdsManager.onAdsLog(
                        AdsLog(
                            if (bannerType == BannerType.NORMAL) AdsLog.Type.BANNER else AdsLog.Type.BANNER_COLLAPSIBLE,
                            adUnitId,
                            AdsLog.Action.LOAD,
                            AdsLog.Mess.LOAD_FAILED,
                            adError
                        )
                    )
                    adViewContainer.removeView(adView)
                    loadBannerByIndex(
                        activity = activity,
                        ids = ids,
                        index = index + 1,
                        bannerType = bannerType,
                        adSize = adSize,
                        loadingText = loadingText,
                        loadingOverlay = loadingOverlay,
                        adViewContainer = adViewContainer
                    )
                }
            }
        )
    }

    private fun showLoading(loadingText: View, loadingOverlay: View) {
        loadingText.visibility = View.VISIBLE
        loadingOverlay.visibility = View.VISIBLE
    }

    private fun hideLoading(loadingText: View, loadingOverlay: View) {
        loadingText.visibility = View.GONE
        loadingOverlay.visibility = View.GONE
    }
}
