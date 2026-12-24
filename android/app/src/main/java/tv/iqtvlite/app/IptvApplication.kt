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
