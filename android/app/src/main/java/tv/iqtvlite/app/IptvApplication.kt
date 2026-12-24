package tv.iqtvlite.app

import android.app.Application
import android.content.ComponentCallbacks2

class IptvApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        LegacyPreferences.migrate(this)
        AppStrings.set(Prefs.getAppLanguage(this))
        NetUtil.setIpStackPreference(Prefs.getIpStackPreference(this))
        NetUtil.setDnsMode(Prefs.getDnsMode(this))
        LogoLoader.setLogoLoadEnabledRuntime(Prefs.isLogoLoadEnabled(this))
        // 第 0ms 启动冷启并行预热（Rust .so / 缓存播放列表单飞解析 / OkHttp 与首台纯 DNS），不阻塞主线程。
        ColdStartPrewarmer.start(this)
        // AutoUpdateScheduler honours the user's playlist/EPG schedule and backoff.
        AutoUpdateScheduler.start(this)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            releaseTransientMemoryCaches()
        }
    }

    @Suppress("DEPRECATION")
    override fun onLowMemory() {
        super.onLowMemory()
        releaseTransientMemoryCaches()
    }

    private fun releaseTransientMemoryCaches() {
        LogoLoader.clearMemory()
        SourcePlaylistCache.trimToActive(Prefs.getLiveSource(this))
    }
}
