package com.hdn.theme.testmoduleads;

import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.databinding.DataBindingUtil;

import com.hdn.adsmodule.ads.AdsManager;
import com.hdn.adsmodule.ads.inter.InterAds;
import com.hdn.adsmodule.ads.inter.InterSplashAds;
import com.hdn.adsmodule.ads.open.OpenAds;
import com.hdn.adsmodule.ads.reward.RewardAds;
import com.hdn.adsmodule.model.BannerMargin;
import com.hdn.adsmodule.model._enum.BannerType;
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize;
import com.hdn.theme.testmoduleads.databinding.ActivityMainBinding;

import java.util.ArrayList;

public class MainActivity extends AppCompatActivity {
    private ActivityMainBinding binding;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = DataBindingUtil.setContentView(this, R.layout.activity_main);
        initData();
        initEvent();
    }

    private void initData() {
        AdsManager.setDebug(true);
        AdsManager.setVip(false);
        AdsManager.setEnabled(true);
        RemoteManager.initRemoteConfig(() -> {
            Toast.makeText(this, "config done", Toast.LENGTH_SHORT).show();

            InterAds.initInterAds( new ArrayList<>(), false, null, null);
            InterSplashAds.initInterAds( new ArrayList<>(), null);
            OpenAds.initOpenAds(new ArrayList<>(), null);
        });
        AdsManager.setAdsPair(adValue -> {
            Log.e("Ads_pair", adValue.toString());
            return null;
        });
        AdsManager.setAdsLog(adsLog -> {
            Log.e("Ads_log", adsLog.toString());
            return null;
        });
    }

    private void initEvent() {
        binding.showBna.setOnClickListener(v -> AdsManager.showBannerAds(this, BannerType.NORMAL, binding.adFrame, new BannerMargin(16, 0, 16, 0)));
        // banner to 300x250 có margin
        binding.showBnaBig.setOnClickListener(v -> AdsManager.showBannerAds(this, BannerType.NORMAL, binding.adFrame, new BannerMargin(16, 8, 16, 8), AdSize.MEDIUM_RECTANGLE));
        binding.showBnca.setOnClickListener(v -> AdsManager.showBannerAds(this, BannerType.COLLAPSIBLE, binding.adFrame));

        binding.showOpa.setOnClickListener(view -> AdsManager.showOpenAds(this, null));

        binding.showItsa.setOnClickListener(view -> AdsManager.showInterSplashAds(this, 0, "native_dialog_full", () -> {
            Toast.makeText(this, "itsa start show", Toast.LENGTH_SHORT).show();
            return null;
        }, () -> {
            Toast.makeText(this, "itsa start show done", Toast.LENGTH_SHORT).show();
            return null;
        }, 1500L));
        binding.showIta.setOnClickListener(view -> AdsManager.showInterAds(this, false, 1000L, success -> {
            Toast.makeText(this, "ita show done: " + success, Toast.LENGTH_SHORT).show();
            return null;
        }));
        // inter thường kèm native full bên dưới, callback bắn khi user đóng native
        binding.showItaNative.setOnClickListener(view -> AdsManager.showInterAds(this, 0, "native_dialog_full", false, 1000L, success -> {
            Toast.makeText(this, "ita + native done: " + success, Toast.LENGTH_SHORT).show();
            return null;
        }));
        binding.showItaFix.setOnClickListener(view -> AdsManager.forceShowInterAds(this, false, false, 1000L, success -> {
            Toast.makeText(this, "ita force show done: " + success, Toast.LENGTH_SHORT).show();
            return null;
        }));

        binding.showRwa.setOnClickListener(view -> AdsManager.showRewardAds(this, true, true, false, 1500L, new RewardAds.RewardCallback() {
            @Override
            public void onAdShowed() {
                Toast.makeText(MainActivity.this, "start show ads", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onAdClosed() {
                Toast.makeText(MainActivity.this, "onAdClosed", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onRewardEarned() {
                //action earn
                Toast.makeText(MainActivity.this, "onRewardEarned", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onAdFailed() {
                Toast.makeText(MainActivity.this, "onAdFailed", Toast.LENGTH_SHORT).show();
            }

            @Override
            public void onPremium() {
                //action earn
                Toast.makeText(MainActivity.this, "onPremium", Toast.LENGTH_SHORT).show();
            }
        }));

        binding.showNta1.setOnClickListener(view -> AdsManager.loadAndShowNative(this, "native_home", R.layout.template_native_media, binding.adFrame, true, 1));
        binding.showNta2.setOnClickListener(view -> AdsManager.loadAndShowNative(this, "native_home", R.layout.template_native_no_media, binding.adFrame, true, 0));
        binding.showNtca.setOnClickListener(view -> AdsManager.loadAndShowNative(this, "native_collapse", R.layout.template_native_collapse, binding.adFrame, true, 1));

        // nta3/nta4 -> mở ActivityNativeFull (1 = hiện Open Store, 2 = hiện Close)
        binding.showNta3.setOnClickListener(view -> ActivityNativeFull.start(this, 1));
        binding.showNta4.setOnClickListener(view -> ActivityNativeFull.start(this, 2));
    }

}