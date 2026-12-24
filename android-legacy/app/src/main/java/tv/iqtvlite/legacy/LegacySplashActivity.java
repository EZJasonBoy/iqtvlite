package tv.iqtvlite.legacy;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.io.File;

/**
 * 与主线 SplashActivity 一致的品牌冷启动页：展示官方启动标 260ms 后进入播放或配源页，并清理残留更新包。
 */
public final class LegacySplashActivity extends Activity {
    public static final long SPLASH_VISIBLE_MS = 260L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean finished = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final File cacheDir = getApplicationContext().getCacheDir();
        Thread cleanupThread = new Thread(new Runnable() {
            @Override
            public void run() {
                LegacyUpdater.cleanOldUpdateFiles(cacheDir);
            }
        }, "legacy-clean-apk");
        cleanupThread.setDaemon(true);
        cleanupThread.start();

        String rawPlaylist = LegacyPrefs.readPlaylist(this);
        final boolean hasPlaylist = rawPlaylist != null && !LegacyM3uParser.parse(rawPlaylist).isEmpty();

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (finished || isFinishing()) return;
                Intent target = hasPlaylist
                    ? new Intent(LegacySplashActivity.this, LegacyPlayerActivity.class)
                    : new Intent(LegacySplashActivity.this, LegacySetupActivity.class);
                startActivity(target);
                finish();
            }
        }, SPLASH_VISIBLE_MS);
    }

    @Override
    protected void onDestroy() {
        finished = true;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
