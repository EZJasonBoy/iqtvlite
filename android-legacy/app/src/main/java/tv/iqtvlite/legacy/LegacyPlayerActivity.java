package tv.iqtvlite.legacy;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Android 4.2 ~ 6.0 直播播放器（UI/UX 1:1 对齐主线 IQTV Lite）：
 * - 右上角无边框时钟 HUD（带投影，与 PlayerTimeHud 一致）
 * - 底部贴边全宽信息卡（固定尺寸台标 + 台号台名 + 分组/分辨率/线路胶囊 + EPG 双栏当前/下一档与 3dp 实时进度条）
 * - 渐进式左抽屉（默认「频道 + 节目单」，在频道列按左展开「分组」并自动收起节目单，按右回到「频道 + 节目单」）
 * - 右侧六大类二级设置抽屉 + 搜索弹窗 + 定时休眠 + 开机自启 + 界面缩放 + 自更新
 */
public final class LegacyPlayerActivity extends Activity implements SurfaceHolder.Callback {
    private static final int OVERLAY_NONE = 0;
    private static final int OVERLAY_CHANNELS = 1;
    private static final int OVERLAY_SETTINGS = 2;
    private static final int OVERLAY_SEARCH = 3;
    private static final int OVERLAY_RECENT = 4;

    private static final int COL_GROUPS = 0;
    private static final int COL_CHANNELS = 1;
    private static final int COL_PROGRAMS = 2;

    private static final int PAGE_ROOT = 0;
    private static final int PAGE_GENERAL = 1;
    private static final int PAGE_PLAYLISTS = 2;
    private static final int PAGE_EPG = 3;
    private static final int PAGE_APPEARANCE = 4;
    private static final int PAGE_PLAYBACK = 5;
    private static final int PAGE_REMOTE = 6;
    private static final int PAGE_ABOUT = 7;
    private static final int PAGE_SOURCES_MANAGE = 8;
    private static final int PAGE_GLOBAL_HEADERS = 9;
    private static final int PAGE_GLOBAL_UA = 10;
    private static final int PAGE_SOURCE_MANUAL = 11;
    private static final int PAGE_GLOBAL_HEADERS_MANUAL = 12;
    private static final int PAGE_WEB_QR = 13;

    private static final int UPDATE_IDLE = 0;
    private static final int UPDATE_CHECKING = 1;
    private static final int UPDATE_LATEST = 2;
    private static final int UPDATE_AVAILABLE = 3;
    private static final int UPDATE_DOWNLOADING = 4;
    private static final int UPDATE_ERROR = 5;

    private static final long EPG_AUTO_REFRESH_MS = 6L * 3600L * 1000L;
    private static final int[] SLEEP_PRESETS_MIN = new int[]{0, 15, 30, 60, 90, 120};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FrameLayout rootContainer;
    private SurfaceView surfaceView;
    private SurfaceHolder surfaceHolder;
    private MediaPlayer mediaPlayer;
    private boolean surfaceReady = false;

    private LegacyLogoLoader logoLoader;
    private volatile LegacyEpgStore epgStore = LegacyEpgStore.empty();
    private volatile boolean refreshingEpg = false;

    private List<LegacyChannelGroup.Entry> allEntries = new ArrayList<LegacyChannelGroup.Entry>();
    private List<LegacyChannelGroup.Tab> groupTabs = new ArrayList<LegacyChannelGroup.Tab>();
    private Set<String> favorites;
    private int currentEntryIndex = 0;
    private int lastEntryIndex = -1;
    private int currentSourceIndex = 0;
    private int selectedTabIndex = 0;
    private int hoveredChannelPos = 0;
    private int overlayState = OVERLAY_NONE;
    private int activeColumn = COL_CHANNELS;

    private int aspectMode = LegacyPrefs.ASPECT_AUTO;
    private boolean showClock = true;
    private boolean autoStartOnBoot = false;
    private boolean resumeLastChannel = true;
    private boolean doubleBackExit = true;
    private boolean showInfoOnZap = true;
    private int infoTimeoutSec = 7;
    private boolean infoOkDirectMode = false;
    private boolean showFavoritesGroup = true;
    private boolean showAllGroup = true;
    private boolean autoCheckUpdate = true;
    private int epgOffsetHours = 0;
    private int remoteUpDown = LegacyPrefs.REMOTE_UPDOWN_ZAP;
    private int remoteOk = LegacyPrefs.REMOTE_OK_INFO;
    private int remoteDigits = LegacyPrefs.REMOTE_DIGITS_DIRECT;
    private boolean remoteChannelKeysEnabled = true;
    private String globalUserAgent = "";
    private String globalCustomHeaders = "";
    private int uiScale = LegacyPrefs.UI_SCALE_MEDIUM;
    private int videoWidth = 0;
    private int videoHeight = 0;
    private boolean refreshingPlaylist = false;

    private long sleepDeadlineMs = 0L;
    private int sleepPresetIndex = 0;

    private int settingsPage = PAGE_ROOT;
    private int settingsRootFocus = 0;
    private int qrReturnPage = PAGE_GENERAL;

    private int updateState = UPDATE_IDLE;
    private LegacyUpdater.ReleaseInfo pendingUpdate = null;
    private int updateProgress = 0;

    // 浮层组件
    private TextView clockHud;
    private LinearLayout digitOsdBox;
    private TextView digitBanner;
    private LinearLayout digitMatchList;
    private List<LegacyChannelGroup.Entry> digitMatches = Collections.emptyList();
    private int digitSelectedMatch = 0;
    private LinearLayout loadingBox;
    private View loadingErrorIcon;
    private ProgressBar loadingSpinner;
    private TextView loadingText;

    // 底部贴边信息卡（1:1 对齐主线 ChannelInfoBanner）
    private LinearLayout infoCard;
    private TextView infoMonogramView;
    private ImageView infoLogoView;
    private TextView infoTitleView;
    private TextView infoGroupView;
    private LinearLayout infoBadgesRow;
    private TextView infoCurProgramView;
    private TextView infoCurTimeView;
    private FrameLayout infoProgressTrack;
    private View infoProgressFill;
    private LinearLayout infoNextCol;
    private TextView infoNextLabelView;
    private TextView infoNextProgramView;
    private View infoPeekCue;
    private View infoConsoleDivider;
    private LinearLayout infoConsoleRow;
    private LinearLayout infoRecentContainer;
    private LinearLayout infoRecentCardsRow;
    private LinearLayout infoQuickActionsRow;
    private final List<View> infoConsoleFocusItems = new ArrayList<View>();
    private boolean infoCardManual = false;
    private boolean infoCardConsoleActive = false;
    private int infoConsoleFocusIndex = 0;

    // 左侧渐进式选台抽屉（对齐 NativeChannelDrawerView）
    private LinearLayout channelDrawer;
    private LinearLayout groupsPane;
    private LinearLayout channelsPane;
    private LinearLayout programsPane;
    private TextView groupsHeaderTitle;
    private TextView channelsHeaderTitle;
    private TextView channelsHeaderCount;
    private TextView programsChannelTitleView;
    private TextView programsSubtitleView;
    private TextView programsEmptyView;
    private ListView groupListView;
    private ListView channelListView;
    private ListView epgListView;
    private GroupAdapter groupAdapter;
    private ChannelAdapter channelAdapter;
    private EpgScheduleAdapter epgAdapter;
    private List<LegacyEpgStore.Program> focusedChannelPrograms = Collections.emptyList();

    // 右侧七大类二级/三级设置抽屉（与主线 SettingsDrawer 1:1 内嵌视图）
    private LinearLayout settingsDrawer;
    private TextView settingsTitleView;
    private ListView settingsListView;
    private ScrollView settingsInlineScroll;
    private LinearLayout sourceInlinePane;
    private EditText sourceUrlInput;
    private EditText sourceEpgInput;
    private TextView sourceEditorStatus;
    private Button sourceSaveBtn;
    private volatile boolean savingManualSource = false;

    private LinearLayout headersInlinePane;
    private EditText headerUaInput;
    private EditText headerCustomInput;
    private Button headerSaveBtn;

    private LinearLayout qrInlinePane;
    private ImageView qrCodeImageView;
    private TextView qrLanUrlView;
    private Button qrBackBtn;
    private LegacyLanServer inlineLanServer;

    private LinearLayout settingsBottomHint;
    private TextView settingsFooterView;
    private SettingsAdapter settingsAdapter;
    private final List<SettingsRow> settingsRows = new ArrayList<SettingsRow>();

    // 左侧双栏曜石搜台抽屉（1:1 对齐主线 ChannelSearchDialog）
    private FrameLayout searchModalOverlay;
    private EditText searchInput;
    private ImageView searchIconView;
    private View searchUnderlineView;
    private TextView searchCountView;
    private TextView searchHeaderView;
    private View firstSearchKeyView;
    private ListView searchListView;
    private LinearLayout searchEmptyView;
    private SearchAdapter searchAdapter;
    private List<LegacyChannelGroup.Entry> searchResults = Collections.emptyList();

    // 居中最近观看弹窗（对齐主线 RecentChannelsDialog）
    private FrameLayout recentModalOverlay;
    private ListView recentListView;
    private TextView recentEmptyView;
    private View recentClearBtn;
    private RecentAdapter recentAdapter;
    private List<LegacyChannelGroup.Entry> recentModalItems = Collections.emptyList();

    private final StringBuilder digitBuffer = new StringBuilder();
    private long lastBackMs = 0L;
    private final ExecutorService playerReleaseExecutor = Executors.newSingleThreadExecutor();
    private final Object inlineLanLock = new Object();
    private Runnable prepareWatchdogTask;
    private int completionRetryCount = 0;
    private static final long PREPARE_WATCHDOG_MS = 15000L;

    private final SimpleDateFormat clockFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat epgStartFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());

    private final Runnable hideInfoTask = new Runnable() {
        @Override
        public void run() {
            hideInfoCard();
        }
    };

    private final Runnable hideLoadingTask = new Runnable() {
        @Override
        public void run() {
            if (loadingBox != null && loadingSpinner != null && loadingSpinner.getVisibility() == View.VISIBLE) {
                loadingBox.setVisibility(View.GONE);
            }
        }
    };

    private final Runnable digitTimeoutTask = new Runnable() {
        @Override
        public void run() {
            if (remoteDigits == LegacyPrefs.REMOTE_DIGITS_DIRECT) {
                commitNumericJump();
            } else {
                clearDigitOsd();
            }
        }
    };

    private final Runnable clockTickTask = new Runnable() {
        @Override
        public void run() {
            updateClockHud();
            if (sleepDeadlineMs > 0L) {
                if (SystemClock.elapsedRealtime() >= sleepDeadlineMs) {
                    sleepDeadlineMs = 0L;
                    Toast.makeText(LegacyPlayerActivity.this, "定时休眠时间到，正在退出", Toast.LENGTH_SHORT).show();
                    finish();
                    return;
                }
                if (overlayState == OVERLAY_SETTINGS) {
                    rebuildSettingsRows();
                }
            }
            handler.postDelayed(this, 30000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        logoLoader = new LegacyLogoLoader(this);
        loadPreferencesFromDisk();
        if (!reloadPlaylistModel()) {
            startActivity(new Intent(this, LegacySetupActivity.class));
            finish();
            return;
        }

        buildUi();
        handler.post(clockTickTask);
        initEpgAndUpdates();
    }

    private void loadPreferencesFromDisk() {
        aspectMode = LegacyPrefs.getAspectMode(this);
        showClock = LegacyPrefs.isShowClock(this);
        autoStartOnBoot = LegacyPrefs.isAutoStartOnBoot(this);
        resumeLastChannel = LegacyPrefs.isResumeLastChannel(this);
        doubleBackExit = LegacyPrefs.isDoubleBackExit(this);
        showInfoOnZap = LegacyPrefs.isShowInfoOnZap(this);
        infoTimeoutSec = LegacyPrefs.getInfoTimeoutSec(this);
        infoOkDirectMode = getSharedPreferences("iqtvlite_legacy", MODE_PRIVATE).getBoolean("info_ok_direct", false);
        showFavoritesGroup = LegacyPrefs.isShowFavoritesGroup(this);
        showAllGroup = LegacyPrefs.isShowAllGroup(this);
        autoCheckUpdate = LegacyPrefs.isAutoCheckUpdate(this);
        epgOffsetHours = LegacyPrefs.getEpgOffsetHours(this);
        remoteUpDown = LegacyPrefs.getRemoteUpDown(this);
        remoteOk = LegacyPrefs.getRemoteOk(this);
        remoteDigits = LegacyPrefs.getRemoteDigits(this);
        remoteChannelKeysEnabled = LegacyPrefs.isRemoteChannelKeysEnabled(this);
        globalUserAgent = LegacyPrefs.getGlobalUserAgent(this);
        globalCustomHeaders = LegacyPrefs.getGlobalCustomHeaders(this);
        uiScale = LegacyPrefs.getUiScale(this);
    }

    private void initEpgAndUpdates() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final LegacyEpgStore cached = LegacyEpgStore.loadCache(
                    LegacyPrefs.getEpgCacheFile(LegacyPlayerActivity.this),
                    System.currentTimeMillis()
                );
                if (cached.channelCount() > 0) {
                    epgStore = cached;
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            refreshAdapters();
                            refreshInfoCardContent();
                            if (overlayState == OVERLAY_CHANNELS) {
                                updateProgramsForPosition(hoveredChannelPos);
                            } else if (overlayState == OVERLAY_SETTINGS) {
                                rebuildSettingsRows();
                            }
                        }
                    });
                }
                String epgUrl = LegacyPrefs.getEffectiveEpgUrl(LegacyPlayerActivity.this);
                long age = System.currentTimeMillis() - LegacyPrefs.getEpgUpdatedMs(LegacyPlayerActivity.this);
                if (!epgUrl.isEmpty() && (cached.channelCount() == 0 || age > EPG_AUTO_REFRESH_MS)) {
                    refreshEpgFromNetwork(false);
                }
            }
        }).start();

        if (autoCheckUpdate) {
            checkForUpdates(true);
        }
    }

    private boolean reloadPlaylistModel() {
        String raw = LegacyPrefs.readPlaylist(this);
        List<LegacyChannel> parsed = LegacyM3uParser.parse(raw);
        if (parsed.isEmpty()) return false;
        favorites = LegacyPrefs.getFavorites(this);
        LegacyChannelGroup.Model model = LegacyChannelGroup.build(
            parsed,
            favorites,
            LegacyPrefs.getRecentTitles(this),
            showFavoritesGroup,
            showAllGroup
        );
        allEntries = new ArrayList<LegacyChannelGroup.Entry>(model.allEntries);
        groupTabs = new ArrayList<LegacyChannelGroup.Tab>(model.tabs);
        if (allEntries.isEmpty()) return false;

        if (resumeLastChannel) {
            int byTitle = LegacyChannelGroup.findEntryIndexByTitle(allEntries, LegacyPrefs.getLastTitle(this));
            if (byTitle >= 0) {
                currentEntryIndex = byTitle;
            } else {
                currentEntryIndex = Math.max(0, Math.min(LegacyPrefs.getLastIndex(this), allEntries.size() - 1));
            }
        } else {
            currentEntryIndex = 0;
        }
        currentSourceIndex = 0;
        if (selectedTabIndex >= groupTabs.size()) selectedTabIndex = 0;
        return true;
    }

    private void rebuildModelKeepingCurrent() {
        String currentTitle = currentEntry() != null ? currentEntry().title : LegacyPrefs.getLastTitle(this);
        favorites = LegacyPrefs.getFavorites(this);
        List<LegacyChannel> flat = new ArrayList<LegacyChannel>();
        for (LegacyChannelGroup.Entry e : allEntries) {
            flat.addAll(e.sources);
        }
        LegacyChannelGroup.Model model = LegacyChannelGroup.build(
            flat,
            favorites,
            LegacyPrefs.getRecentTitles(this),
            showFavoritesGroup,
            showAllGroup
        );
        allEntries = new ArrayList<LegacyChannelGroup.Entry>(model.allEntries);
        groupTabs = new ArrayList<LegacyChannelGroup.Tab>(model.tabs);
        int idx = LegacyChannelGroup.findEntryIndexByTitle(allEntries, currentTitle);
        if (idx >= 0) currentEntryIndex = idx;
        if (selectedTabIndex >= groupTabs.size()) selectedTabIndex = 0;
        refreshAdapters();
    }

    private void buildUi() {
        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(Color.BLACK);
        rootContainer.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(
                View v, int l, int t, int r, int b, int ol, int ot, int or, int ob
            ) {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    applyAspectRatio();
                }
            }
        });

        surfaceView = new SurfaceView(this);
        rootContainer.addView(surfaceView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.CENTER
        ));
        surfaceHolder = surfaceView.getHolder();
        surfaceHolder.addCallback(this);

        // 右上角无边框极简时钟 HUD（对齐主线 PlayerTimeHud）
        clockHud = new TextView(this);
        clockHud.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        clockHud.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(20));
        clockHud.setTypeface(Typeface.DEFAULT_BOLD);
        clockHud.setShadowLayer(8f, 0f, 0f, Color.parseColor("#B8000000"));
        FrameLayout.LayoutParams clockLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.END
        );
        clockLp.topMargin = dp(20);
        clockLp.rightMargin = dp(28);
        rootContainer.addView(clockHud, clockLp);
        updateClockHud();

        // 数字换台浮层（对齐主线 DigitOsdPolicy：右上角数字 + 实时匹配频道列表）
        digitOsdBox = new LinearLayout(this);
        digitOsdBox.setOrientation(LinearLayout.VERTICAL);
        digitOsdBox.setBackground(LegacyUiTokens.roundedCard(
            this,
            LegacyUiTokens.SURFACE_SETTINGS,
            Color.parseColor("#26FFFFFF"),
            6
        ));
        digitOsdBox.setPadding(dp(16), dp(10), dp(16), dp(10));
        digitOsdBox.setVisibility(View.GONE);

        digitBanner = new TextView(this);
        digitBanner.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        digitBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        digitBanner.setTypeface(Typeface.DEFAULT_BOLD);
        digitBanner.setGravity(Gravity.END);
        digitOsdBox.addView(digitBanner);

        digitMatchList = new LinearLayout(this);
        digitMatchList.setOrientation(LinearLayout.VERTICAL);
        digitMatchList.setPadding(0, dp(4), 0, 0);
        digitOsdBox.addView(digitMatchList);

        FrameLayout.LayoutParams digLp = new FrameLayout.LayoutParams(
            dp(260),
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP | Gravity.END
        );
        digLp.topMargin = dp(56);
        digLp.rightMargin = dp(28);
        rootContainer.addView(digitOsdBox, digLp);

        // 切台加载提示 + 终态熄屏报错画布（位于抽屉/菜单之下，1:1 对齐主线 Chrome 灰调熄屏风格）
        loadingBox = new LinearLayout(this);
        loadingBox.setOrientation(LinearLayout.HORIZONTAL);
        loadingBox.setGravity(Gravity.CENTER);
        loadingBox.setPadding(dp(12), dp(8), dp(12), dp(8));
        loadingBox.setFocusable(false);
        loadingBox.setFocusableInTouchMode(false);
        loadingBox.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        loadingBox.setVisibility(View.GONE);

        loadingErrorIcon = new OffAirTvIconView(this);
        loadingErrorIcon.setVisibility(View.GONE);
        LinearLayout.LayoutParams errIconLp = new LinearLayout.LayoutParams(dp(56), dp(46));
        errIconLp.bottomMargin = dp(14);
        loadingBox.addView(loadingErrorIcon, errIconLp);

        loadingSpinner = new ProgressBar(this);
        if (Build.VERSION.SDK_INT >= 21) {
            loadingSpinner.setIndeterminateTintList(
                android.content.res.ColorStateList.valueOf(LegacyUiTokens.BRAND_LITE_BLUE)
            );
        }
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        pbLp.rightMargin = dp(8);
        loadingBox.addView(loadingSpinner, pbLp);

        loadingText = new TextView(this);
        loadingText.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        loadingText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        loadingText.setShadowLayer(6f, 0f, 0f, Color.parseColor("#C0000000"));
        loadingBox.addView(loadingText);

        rootContainer.addView(loadingBox, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ));

        buildInfoCard();
        buildChannelDrawer();
        buildSettingsDrawer();
        buildSearchModal();
        buildRecentModal();
        setContentView(rootContainer);
    }

    /** 底部贴边全宽信息卡（1:1 像素级复刻主线 ChannelInfoBanner 布局）。 */
    private void buildInfoCard() {
        infoCard = new LinearLayout(this);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        infoCard.setBackgroundColor(LegacyUiTokens.SURFACE_BANNER_ZAP);
        infoCard.setPadding(dp(28), dp(9), dp(28), dp(13));
        infoCard.setVisibility(View.GONE);

        // 第一层：左 132dp×74dp 大台标（横跨上下两行） + 18dp 间距 + 右侧上下两行（台名/分组/徽章 + 当前/下一节目双栏）
        LinearLayout bannerRow = new LinearLayout(this);
        bannerRow.setOrientation(LinearLayout.HORIZONTAL);
        bannerRow.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout infoLogoSlot = new FrameLayout(this);
        LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(dp(132), dp(74));
        slotLp.rightMargin = dp(18);
        infoLogoSlot.setLayoutParams(slotLp);

        infoMonogramView = new TextView(this);
        infoMonogramView.setGravity(Gravity.CENTER);
        infoMonogramView.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        infoMonogramView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f);
        infoMonogramView.setTypeface(Typeface.DEFAULT_BOLD);
        infoMonogramView.setBackground(LegacyUiTokens.pillPanel(this, LegacyUiTokens.SURFACE_INPUT, 5));
        infoLogoSlot.addView(infoMonogramView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));

        infoLogoView = new ImageView(this);
        infoLogoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        infoLogoSlot.addView(infoLogoView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        bannerRow.addView(infoLogoSlot);

        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setPadding(0, dp(4), 0, 0);

        LinearLayout infoTop = new LinearLayout(this);
        infoTop.setOrientation(LinearLayout.HORIZONTAL);
        infoTop.setGravity(Gravity.CENTER_VERTICAL);

        infoTitleView = new TextView(this);
        infoTitleView.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        infoTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(22));
        infoTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        infoTitleView.setSingleLine(true);
        infoTitleView.setEllipsize(TextUtils.TruncateAt.END);
        infoTop.addView(infoTitleView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        infoGroupView = new TextView(this);
        infoGroupView.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        infoGroupView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f));
        infoGroupView.setPadding(dp(10), dp(4), 0, 0);
        infoGroupView.setSingleLine(true);
        infoTop.addView(infoGroupView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        infoBadgesRow = new LinearLayout(this);
        infoBadgesRow.setOrientation(LinearLayout.HORIZONTAL);
        infoBadgesRow.setGravity(Gravity.CENTER_VERTICAL);
        infoTop.addView(infoBadgesRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        rightCol.addView(infoTop);

        // 第二行：56% 当前节目与 3dp 进度条 | 1dp×26dp 竖分割线 | 44% 下一节目
        LinearLayout epgSplit = new LinearLayout(this);
        epgSplit.setOrientation(LinearLayout.HORIZONTAL);
        epgSplit.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams splitLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        splitLp.topMargin = dp(7);
        epgSplit.setLayoutParams(splitLp);

        LinearLayout curCol = new LinearLayout(this);
        curCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout curTopRow = new LinearLayout(this);
        curTopRow.setOrientation(LinearLayout.HORIZONTAL);
        curTopRow.setGravity(Gravity.CENTER_VERTICAL);

        infoCurProgramView = new TextView(this);
        infoCurProgramView.setTextColor(Color.parseColor("#E4EAF4"));
        infoCurProgramView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(16.5f));
        infoCurProgramView.setSingleLine(true);
        infoCurProgramView.setEllipsize(TextUtils.TruncateAt.END);
        curTopRow.addView(infoCurProgramView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        infoCurTimeView = new TextView(this);
        infoCurTimeView.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        infoCurTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f));
        infoCurTimeView.setPadding(dp(12), 0, 0, 0);
        curTopRow.addView(infoCurTimeView);
        curCol.addView(curTopRow);

        infoProgressTrack = new FrameLayout(this);
        infoProgressTrack.setBackgroundColor(LegacyUiTokens.TRACK_BG);
        LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        trackLp.topMargin = dp(5);
        infoProgressTrack.setLayoutParams(trackLp);
        infoProgressFill = new View(this);
        infoProgressFill.setBackgroundColor(LegacyUiTokens.ACCENT_PLAYING);
        infoProgressTrack.addView(infoProgressFill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        curCol.addView(infoProgressTrack);

        epgSplit.addView(curCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.56f));

        infoNextCol = new LinearLayout(this);
        infoNextCol.setOrientation(LinearLayout.HORIZONTAL);
        infoNextCol.setGravity(Gravity.CENTER_VERTICAL);

        View vDiv = new View(this);
        vDiv.setBackgroundColor(Color.parseColor("#1FFFFFFF"));
        LinearLayout.LayoutParams vDivLp = new LinearLayout.LayoutParams(Math.max(1, dp(1)), dp(26));
        vDivLp.leftMargin = dp(14);
        vDivLp.rightMargin = dp(14);
        infoNextCol.addView(vDiv, vDivLp);

        LinearLayout nextTexts = new LinearLayout(this);
        nextTexts.setOrientation(LinearLayout.VERTICAL);

        infoNextLabelView = new TextView(this);
        infoNextLabelView.setTextColor(Color.parseColor("#8C9BB0"));
        infoNextLabelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11f));
        nextTexts.addView(infoNextLabelView);

        infoNextProgramView = new TextView(this);
        infoNextProgramView.setTextColor(Color.parseColor("#C5D0E0"));
        infoNextProgramView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f));
        infoNextProgramView.setSingleLine(true);
        infoNextProgramView.setEllipsize(TextUtils.TruncateAt.END);
        nextTexts.addView(infoNextProgramView);

        infoNextCol.addView(nextTexts, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        epgSplit.addView(infoNextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.44f));

        rightCol.addView(epgSplit);
        bannerRow.addView(rightCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        infoCard.addView(bannerRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(84)));

        // 两段式第 1 段底部细引导条（IDLE 手动态可见，收起或聚焦控制台时隐藏）
        infoPeekCue = new View(this);
        infoPeekCue.setBackground(LegacyUiTokens.pillPanel(this, Color.parseColor("#66FFFFFF"), 2));
        LinearLayout.LayoutParams peekLp = new LinearLayout.LayoutParams(dp(36), dp(3));
        peekLp.gravity = Gravity.CENTER_HORIZONTAL;
        peekLp.topMargin = dp(4);
        infoPeekCue.setVisibility(View.GONE);
        infoCard.addView(infoPeekCue, peekLp);

        // 第二层：最左竖排「最近观看」导视条 + 5 张均分最近观看卡片 + 右侧底部对齐紧凑快捷按钮
        infoConsoleDivider = new View(this);
        infoConsoleDivider.setBackgroundColor(Color.parseColor("#14FFFFFF"));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            Math.max(1, dp(1))
        );
        divLp.topMargin = dp(7);
        infoConsoleDivider.setVisibility(View.GONE);
        infoCard.addView(infoConsoleDivider, divLp);

        infoConsoleRow = new LinearLayout(this);
        infoConsoleRow.setOrientation(LinearLayout.HORIZONTAL);
        infoConsoleRow.setGravity(Gravity.BOTTOM);
        infoConsoleRow.setPadding(0, dp(6), 0, 0);
        infoConsoleRow.setVisibility(View.GONE);

        infoRecentContainer = new LinearLayout(this);
        infoRecentContainer.setOrientation(LinearLayout.HORIZONTAL);
        infoRecentContainer.setGravity(Gravity.CENTER_VERTICAL);

        TextView recentSideLabel = new TextView(this);
        recentSideLabel.setText("最\n近\n观\n看");
        recentSideLabel.setTextColor(Color.parseColor("#9AA8BC"));
        recentSideLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        recentSideLabel.setLineSpacing(dp(1), 1.0f);
        recentSideLabel.setGravity(Gravity.CENTER);
        recentSideLabel.setBackground(LegacyUiTokens.pillPanel(this, Color.parseColor("#10FFFFFF"), 5));
        LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(dp(22), dp(64));
        sideLp.rightMargin = dp(6);
        infoRecentContainer.addView(recentSideLabel, sideLp);

        infoRecentCardsRow = new LinearLayout(this);
        infoRecentCardsRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRecentCardsRow.setGravity(Gravity.CENTER_VERTICAL);
        infoRecentContainer.addView(infoRecentCardsRow, new LinearLayout.LayoutParams(
            0,
            dp(64),
            1f
        ));
        infoConsoleRow.addView(infoRecentContainer, new LinearLayout.LayoutParams(
            0,
            dp(64),
            1f
        ));

        infoQuickActionsRow = new LinearLayout(this);
        infoQuickActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        infoQuickActionsRow.setGravity(Gravity.BOTTOM);
        LinearLayout.LayoutParams qaLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(46)
        );
        qaLp.leftMargin = dp(8);
        infoConsoleRow.addView(infoQuickActionsRow, qaLp);

        infoCard.addView(infoConsoleRow);

        rootContainer.addView(infoCard, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ));
    }

    /** 左侧渐进式选台抽屉（1:1 对齐 NativeChannelDrawerView 展开/收起逻辑）。 */
    private void buildChannelDrawer() {
        channelDrawer = new LinearLayout(this);
        channelDrawer.setOrientation(LinearLayout.HORIZONTAL);
        channelDrawer.setVisibility(View.GONE);

        // 1. 分组列（默认隐藏；频道列按左时展开并同时收起节目单列）
        groupsPane = new LinearLayout(this);
        groupsPane.setOrientation(LinearLayout.VERTICAL);
        groupsPane.setBackgroundColor(LegacyUiTokens.SURFACE_DRAWER);
        groupsPane.setVisibility(View.GONE);

        LinearLayout grpHeader = new LinearLayout(this);
        grpHeader.setOrientation(LinearLayout.HORIZONTAL);
        grpHeader.setGravity(Gravity.CENTER_VERTICAL);
        grpHeader.setPadding(dp(14), dp(10), dp(12), dp(6));
        groupsHeaderTitle = new TextView(this);
        groupsHeaderTitle.setText("分组");
        groupsHeaderTitle.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        groupsHeaderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15));
        groupsHeaderTitle.setTypeface(Typeface.DEFAULT_BOLD);
        grpHeader.addView(groupsHeaderTitle);
        groupsPane.addView(grpHeader, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        groupListView = createStyledListView(true);
        groupAdapter = new GroupAdapter();
        groupListView.setAdapter(groupAdapter);
        groupListView.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < groupTabs.size() && selectedTabIndex != position) {
                    selectedTabIndex = position;
                    hoveredChannelPos = 0;
                    groupAdapter.notifyDataSetChanged();
                    channelAdapter.notifyDataSetChanged();
                    updateChannelsHeader();
                    updateProgramsForPosition(0);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        groupListView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                selectedTabIndex = position;
                hoveredChannelPos = 0;
                collapseGroupsShowPrograms();
            }
        });
        groupsPane.addView(groupListView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));
        channelDrawer.addView(groupsPane, new LinearLayout.LayoutParams(dp(158), ViewGroup.LayoutParams.MATCH_PARENT));

        // 2. 频道列（278dp，紧靠屏幕左侧或分组列右侧）
        channelsPane = new LinearLayout(this);
        channelsPane.setOrientation(LinearLayout.VERTICAL);
        channelsPane.setBackgroundColor(LegacyUiTokens.SURFACE_DRAWER);

        LinearLayout chHeader = new LinearLayout(this);
        chHeader.setOrientation(LinearLayout.HORIZONTAL);
        chHeader.setGravity(Gravity.CENTER_VERTICAL);
        chHeader.setPadding(dp(14), dp(10), dp(12), dp(6));

        channelsHeaderTitle = new TextView(this);
        channelsHeaderTitle.setText("全部频道");
        channelsHeaderTitle.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        channelsHeaderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15));
        channelsHeaderTitle.setTypeface(Typeface.DEFAULT_BOLD);
        channelsHeaderTitle.setSingleLine(true);
        channelsHeaderTitle.setEllipsize(TextUtils.TruncateAt.END);
        chHeader.addView(channelsHeaderTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        channelsHeaderCount = new TextView(this);
        channelsHeaderCount.setTextColor(LegacyUiTokens.TEXT_MUTED);
        channelsHeaderCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f));
        chHeader.addView(channelsHeaderCount);
        channelsPane.addView(chHeader, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        channelListView = createStyledListView(true);
        channelAdapter = new ChannelAdapter();
        channelListView.setAdapter(channelAdapter);
        channelListView.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                hoveredChannelPos = position;
                updateChannelsHeader();
                updateProgramsForPosition(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        channelListView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                List<LegacyChannelGroup.Entry> tabEntries = currentTabEntries();
                if (position >= 0 && position < tabEntries.size()) {
                    LegacyChannelGroup.Entry picked = tabEntries.get(position);
                    int globalIdx = allEntries.indexOf(picked);
                    if (globalIdx >= 0) {
                        playChannel(globalIdx, 0);
                        closeOverlays();
                    }
                }
            }
        });
        channelsPane.addView(channelListView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));
        channelDrawer.addView(channelsPane, new LinearLayout.LayoutParams(dp(278), ViewGroup.LayoutParams.MATCH_PARENT));

        // 3. 节目单列（220dp 半透深黑，随频道列默认显示，按左开分组时收起）
        programsPane = new LinearLayout(this);
        programsPane.setOrientation(LinearLayout.VERTICAL);
        programsPane.setBackgroundColor(LegacyUiTokens.SURFACE_EPG_PANE);

        LinearLayout progHeader = new LinearLayout(this);
        progHeader.setOrientation(LinearLayout.VERTICAL);
        progHeader.setGravity(Gravity.CENTER_VERTICAL);
        progHeader.setPadding(dp(12), dp(10), dp(12), dp(6));

        programsChannelTitleView = new TextView(this);
        programsChannelTitleView.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        programsChannelTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f));
        programsChannelTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        programsChannelTitleView.setSingleLine(true);
        programsChannelTitleView.setEllipsize(TextUtils.TruncateAt.END);
        progHeader.addView(programsChannelTitleView);

        programsSubtitleView = new TextView(this);
        programsSubtitleView.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        programsSubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11f));
        programsSubtitleView.setPadding(0, dp(2), 0, 0);
        progHeader.addView(programsSubtitleView);
        programsPane.addView(progHeader, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        FrameLayout progBox = new FrameLayout(this);
        epgListView = createStyledListView(true);
        epgAdapter = new EpgScheduleAdapter();
        epgListView.setAdapter(epgAdapter);
        progBox.addView(epgListView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));

        programsEmptyView = new TextView(this);
        programsEmptyView.setText("暂无节目单");
        programsEmptyView.setTextColor(LegacyUiTokens.TEXT_MUTED);
        programsEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13));
        programsEmptyView.setGravity(Gravity.CENTER);
        programsEmptyView.setVisibility(View.GONE);
        progBox.addView(programsEmptyView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));

        programsPane.addView(progBox, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));
        channelDrawer.addView(programsPane, new LinearLayout.LayoutParams(dp(220), ViewGroup.LayoutParams.MATCH_PARENT));

        rootContainer.addView(channelDrawer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.START
        ));
        applyDrawerColumnWidths();
    }

    private void buildSettingsDrawer() {
        settingsDrawer = new LinearLayout(this);
        settingsDrawer.setOrientation(LinearLayout.VERTICAL);
        settingsDrawer.setBackgroundColor(LegacyUiTokens.SURFACE_SETTINGS);
        settingsDrawer.setPadding(dp(20), dp(22), dp(20), dp(16));
        settingsDrawer.setVisibility(View.GONE);

        settingsTitleView = new TextView(this);
        settingsTitleView.setText("设置");
        settingsTitleView.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        settingsTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        settingsTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        settingsTitleView.setPadding(dp(8), 0, dp(8), dp(12));
        settingsDrawer.addView(settingsTitleView);

        settingsListView = createStyledListView(true);
        settingsAdapter = new SettingsAdapter();
        settingsListView.setAdapter(settingsAdapter);
        settingsListView.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (settingsPage == PAGE_ROOT && position >= 0) {
                    settingsRootFocus = position;
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });
        settingsListView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                onSettingsItemClicked(position);
            }
        });
        settingsDrawer.addView(settingsListView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));

        // 3/4 级内嵌表单与扫码视图容器（与主线 SettingsDrawer 同一右侧抽屉原地切换，无居中弹窗）
        settingsInlineScroll = new ScrollView(this);
        settingsInlineScroll.setVerticalScrollBarEnabled(false);
        settingsInlineScroll.setVisibility(View.GONE);
        LinearLayout inlineWrap = new LinearLayout(this);
        inlineWrap.setOrientation(LinearLayout.VERTICAL);
        settingsInlineScroll.addView(inlineWrap, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        buildDrawerInlineSourcePane(inlineWrap);
        buildDrawerInlineHeadersPane(inlineWrap);
        buildDrawerInlineQrPane(inlineWrap);

        settingsDrawer.addView(settingsInlineScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));

        // 根目录底部按键提示栏（对齐主线 SettingsBottomKeyHint：← 频道列表 | OK 信息菜单）
        settingsBottomHint = new LinearLayout(this);
        settingsBottomHint.setOrientation(LinearLayout.HORIZONTAL);
        settingsBottomHint.setGravity(Gravity.CENTER_VERTICAL);
        settingsBottomHint.setPadding(dp(4), dp(12), dp(4), dp(2));

        settingsBottomHint.addView(makeKeyHintPill("←", "频道列表"));
        settingsBottomHint.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        settingsBottomHint.addView(makeKeyHintPill("OK", "信息菜单"));
        settingsDrawer.addView(settingsBottomHint);

        rootContainer.addView(settingsDrawer, new FrameLayout.LayoutParams(
            dp(360),
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.END
        ));
    }

    private TextView makeDrawerFieldLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setPadding(dp(2), 0, dp(2), dp(4));
        return tv;
    }

    private void buildDrawerInlineSourcePane(LinearLayout parent) {
        sourceInlinePane = new LinearLayout(this);
        sourceInlinePane.setOrientation(LinearLayout.VERTICAL);
        sourceInlinePane.setPadding(dp(4), dp(4), dp(4), dp(8));
        sourceInlinePane.setVisibility(View.GONE);

        sourceInlinePane.addView(makeDrawerFieldLabel("直播源地址（M3U / TXT URL）"));
        sourceUrlInput = makeModalInput("http://.../playlist.m3u", true);
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        uLp.bottomMargin = dp(12);
        sourceInlinePane.addView(sourceUrlInput, uLp);

        sourceInlinePane.addView(makeDrawerFieldLabel("EPG 节目单地址（可选，支持自动识别）"));
        sourceEpgInput = makeModalInput("http://.../epg.xml.gz", true);
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        eLp.bottomMargin = dp(8);
        sourceInlinePane.addView(sourceEpgInput, eLp);

        sourceEditorStatus = new TextView(this);
        sourceEditorStatus.setTextColor(LegacyUiTokens.BRAND_LITE_BLUE);
        sourceEditorStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        sourceEditorStatus.setPadding(dp(2), dp(2), dp(2), dp(10));
        sourceInlinePane.addView(sourceEditorStatus);

        sourceSaveBtn = makeModalButton("保存并切换播放", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                submitManualSourceFromDrawer();
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        sbLp.bottomMargin = dp(8);
        sourceInlinePane.addView(sourceSaveBtn, sbLp);

        Button cancelBtn = makeModalButton("取消", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stepBackSettings();
            }
        });
        sourceInlinePane.addView(cancelBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        parent.addView(sourceInlinePane);
    }

    private void buildDrawerInlineHeadersPane(LinearLayout parent) {
        headersInlinePane = new LinearLayout(this);
        headersInlinePane.setOrientation(LinearLayout.VERTICAL);
        headersInlinePane.setPadding(dp(4), dp(4), dp(4), dp(8));
        headersInlinePane.setVisibility(View.GONE);

        TextView note = new TextView(this);
        note.setText("优先级：播放地址 | 参数 > #EXTINF / #EXTVLCOPT > 全局 Header");
        note.setTextColor(LegacyUiTokens.TEXT_MUTED);
        note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        note.setPadding(dp(2), 0, dp(2), dp(10));
        headersInlinePane.addView(note);

        headersInlinePane.addView(makeDrawerFieldLabel("全局 User-Agent（留空自动 VLC）"));
        headerUaInput = makeModalInput("VLC/3.0.20", true);
        LinearLayout.LayoutParams uaLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        uaLp.bottomMargin = dp(10);
        headersInlinePane.addView(headerUaInput, uaLp);

        headersInlinePane.addView(makeDrawerFieldLabel("每行一条（Key: Value 或 Key=Value）"));
        headerCustomInput = makeModalInput("Referer: https://example.com/\nOrigin: https://example.com", false);
        LinearLayout.LayoutParams hdrLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        hdrLp.bottomMargin = dp(12);
        headersInlinePane.addView(headerCustomInput, hdrLp);

        headerSaveBtn = makeModalButton("保存 Header", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveHeadersFromDrawer();
            }
        });
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        svLp.bottomMargin = dp(8);
        headersInlinePane.addView(headerSaveBtn, svLp);

        Button backBtn = makeModalButton("返回", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stepBackSettings();
            }
        });
        headersInlinePane.addView(backBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        parent.addView(headersInlinePane);
    }

    private void buildDrawerInlineQrPane(LinearLayout parent) {
        qrInlinePane = new LinearLayout(this);
        qrInlinePane.setOrientation(LinearLayout.VERTICAL);
        qrInlinePane.setGravity(Gravity.CENTER_HORIZONTAL);
        qrInlinePane.setPadding(dp(6), dp(6), dp(6), dp(8));
        qrInlinePane.setVisibility(View.GONE);

        TextView sub = new TextView(this);
        sub.setText("手机与电视连接同一 Wi-Fi，扫码可管理播放源、上传文件或设置全局 Header");
        sub.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        sub.setPadding(dp(2), 0, dp(2), dp(12));
        qrInlinePane.addView(sub);

        FrameLayout qrWrap = new FrameLayout(this);
        qrWrap.setBackground(LegacyUiTokens.roundedCard(this, Color.WHITE, Color.TRANSPARENT, 10));
        qrWrap.setPadding(dp(10), dp(10), dp(10), dp(10));
        qrCodeImageView = new ImageView(this);
        qrWrap.addView(qrCodeImageView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
        qrInlinePane.addView(qrWrap, new LinearLayout.LayoutParams(dp(188), dp(188)));

        qrLanUrlView = new TextView(this);
        qrLanUrlView.setText("正在启动局域网服务…");
        qrLanUrlView.setTextColor(Color.parseColor("#9AC2FF"));
        qrLanUrlView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        qrLanUrlView.setTypeface(Typeface.DEFAULT_BOLD);
        qrLanUrlView.setGravity(Gravity.CENTER);
        qrLanUrlView.setSingleLine(true);
        qrLanUrlView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        qrLanUrlView.setBackground(LegacyUiTokens.roundedCard(
            this,
            Color.parseColor("#1E2F6BFF"),
            Color.parseColor("#405C98FF"),
            8
        ));
        qrLanUrlView.setPadding(dp(10), dp(7), dp(10), dp(7));
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        urlLp.topMargin = dp(12);
        urlLp.bottomMargin = dp(12);
        qrInlinePane.addView(qrLanUrlView, urlLp);

        qrBackBtn = makeModalButton("返回", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                stepBackSettings();
            }
        });
        qrInlinePane.addView(qrBackBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        parent.addView(qrInlinePane);
    }

    private LinearLayout makeKeyHintPill(String keyLabel, String actionText) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setGravity(Gravity.CENTER_VERTICAL);

        TextView cap = new TextView(this);
        cap.setText(keyLabel);
        cap.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        cap.setTypeface(Typeface.DEFAULT_BOLD);
        cap.setGravity(Gravity.CENTER);
        cap.setBackground(LegacyUiTokens.keycapBg(this));
        cap.setPadding(dp(10), dp(4), dp(10), dp(4));
        group.addView(cap);

        TextView label = new TextView(this);
        label.setText(actionText);
        label.setTextColor(Color.parseColor("#CBD4E3"));
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        label.setPadding(dp(8), 0, 0, 0);
        group.addView(label);
        return group;
    }

    /** 左侧双栏曜石搜台抽屉（1:1 对齐主线 ChannelSearchDialog）。 */
    private void buildSearchModal() {
        searchModalOverlay = new FrameLayout(this);
        searchModalOverlay.setBackgroundColor(Color.parseColor("#47000000"));
        searchModalOverlay.setVisibility(View.GONE);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int leftW = Math.min(dp(312), Math.round(dm.widthPixels * 0.34f));
        int rightW = Math.min(dp(296), Math.round(dm.widthPixels * 0.33f));

        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.HORIZONTAL);

        // 左栏（312dp）：标题 + 底部高亮线检索框 + 6×6 无边框矩阵键盘 + 退格/清空 + 按键提示
        LinearLayout leftCol = new LinearLayout(this);
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setBackgroundColor(LegacyUiTokens.SURFACE_DRAWER);
        leftCol.setPadding(dp(22), dp(22), dp(22), dp(20));
        container.addView(leftCol, new LinearLayout.LayoutParams(leftW, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.BOTTOM);
        TextView title = new TextView(this);
        title.setText("搜索频道");
        title.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        searchCountView = new TextView(this);
        searchCountView.setTextColor(LegacyUiTokens.BRAND_LITE_BLUE);
        searchCountView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        titleRow.addView(searchCountView);
        leftCol.addView(titleRow, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        View leftDivider = new View(this);
        leftDivider.setBackgroundColor(Color.parseColor("#24FFFFFF"));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        divLp.topMargin = dp(12);
        divLp.bottomMargin = dp(14);
        leftCol.addView(leftDivider, divLp);

        LinearLayout queryBox = new LinearLayout(this);
        queryBox.setOrientation(LinearLayout.VERTICAL);
        queryBox.setBackground(LegacyUiTokens.roundedCard(this, LegacyUiTokens.SURFACE_ELEVATED, Color.TRANSPARENT, 2));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44)
        );
        inputLp.bottomMargin = dp(14);
        leftCol.addView(queryBox, inputLp);

        LinearLayout queryInner = new LinearLayout(this);
        queryInner.setOrientation(LinearLayout.HORIZONTAL);
        queryInner.setGravity(Gravity.CENTER_VERTICAL);
        queryInner.setPadding(dp(12), 0, dp(12), 0);
        queryBox.addView(queryInner, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));

        searchIconView = new ImageView(this);
        searchIconView.setImageDrawable(makeSearchMagnifierDrawable(LegacyUiTokens.TEXT_MUTED));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        iconLp.rightMargin = dp(10);
        queryInner.addView(searchIconView, iconLp);

        searchInput = new EditText(this);
        searchInput.setHint("拼音首字母 · 台号 · 台名");
        searchInput.setSingleLine(true);
        searchInput.setGravity(Gravity.CENTER_VERTICAL);
        searchInput.setTextColor(Color.WHITE);
        searchInput.setHintTextColor(LegacyUiTokens.TEXT_MUTED);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        searchInput.setBackground(null);
        searchInput.setPadding(0, 0, 0, 0);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                updateSearchResults(s == null ? "" : s.toString());
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });
        queryInner.addView(searchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        searchUnderlineView = new View(this);
        searchUnderlineView.setBackgroundColor(Color.parseColor("#24FFFFFF"));
        queryBox.addView(searchUnderlineView, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Math.max(2, dp(1.5f))
        ));

        LinearLayout keypadWrap = new LinearLayout(this);
        keypadWrap.setOrientation(LinearLayout.VERTICAL);
        final String[][] keypadRows = new String[][]{
            {"A", "B", "C", "D", "E", "F"},
            {"G", "H", "I", "J", "K", "L"},
            {"M", "N", "O", "P", "Q", "R"},
            {"S", "T", "U", "V", "W", "X"},
            {"Y", "Z", "1", "2", "3", "4"},
            {"5", "6", "7", "8", "9", "0"}
        };
        firstSearchKeyView = null;
        int keypadH = dp(224);
        for (int r = 0; r < keypadRows.length; r++) {
            LinearLayout keyRow = new LinearLayout(this);
            keyRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams krLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            );
            if (r < keypadRows.length - 1) krLp.bottomMargin = dp(4);
            for (int c = 0; c < keypadRows[r].length; c++) {
                final String ch = keypadRows[r][c];
                boolean isDigit = ch.length() == 1 && Character.isDigit(ch.charAt(0));
                android.widget.Button keyBtn = makeSearchKeyButton(ch, isDigit, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String cur = searchInput.getText().toString();
                        if (cur.length() < 24) {
                            searchInput.setText(cur + ch);
                            searchInput.setSelection(searchInput.getText().length());
                        }
                    }
                });
                if (firstSearchKeyView == null) firstSearchKeyView = keyBtn;
                LinearLayout.LayoutParams kbLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
                if (c < keypadRows[r].length - 1) kbLp.rightMargin = dp(4);
                keyRow.addView(keyBtn, kbLp);
            }
            keypadWrap.addView(keyRow, krLp);
        }
        leftCol.addView(keypadWrap, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            keypadH
        ));

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actRowLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(38)
        );
        actRowLp.topMargin = dp(8);
        leftCol.addView(actionRow, actRowLp);

        android.widget.Button delBtn = makeSearchActionButton("退格", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String cur = searchInput.getText().toString();
                if (!cur.isEmpty()) {
                    searchInput.setText(cur.substring(0, cur.length() - 1));
                    searchInput.setSelection(searchInput.getText().length());
                }
            }
        });
        LinearLayout.LayoutParams delLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        delLp.rightMargin = dp(6);
        actionRow.addView(delBtn, delLp);

        android.widget.Button clrBtn = makeSearchActionButton("清空", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchInput.setText("");
            }
        });
        actionRow.addView(clrBtn, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        leftCol.addView(new View(this), new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));

        LinearLayout searchFooter = new LinearLayout(this);
        searchFooter.setOrientation(LinearLayout.HORIZONTAL);
        searchFooter.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        footLp.topMargin = dp(8);
        LinearLayout numHint = makeSearchFooterHint("0-9", "直输台号");
        LinearLayout.LayoutParams nhLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        nhLp.rightMargin = dp(12);
        searchFooter.addView(numHint, nhLp);
        searchFooter.addView(makeSearchFooterHint("返回", "关闭"));
        leftCol.addView(searchFooter, footLp);

        // 右栏（296dp）：半透结果列表（与左栏无缝拼接，紧凑布局不浪费屏幕空间）
        LinearLayout rightCol = new LinearLayout(this);
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setBackgroundColor(Color.parseColor("#C40F131A"));
        rightCol.setPadding(dp(12), dp(22), dp(12), dp(20));

        searchHeaderView = new TextView(this);
        searchHeaderView.setTextColor(Color.parseColor("#E07AA7FF"));
        searchHeaderView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        searchHeaderView.setTypeface(Typeface.DEFAULT_BOLD);
        searchHeaderView.setPadding(dp(6), dp(4), dp(6), 0);
        rightCol.addView(searchHeaderView);

        View rightDivider = new View(this);
        rightDivider.setBackgroundColor(Color.parseColor("#24FFFFFF"));
        LinearLayout.LayoutParams rDivLp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        rDivLp.topMargin = dp(10);
        rDivLp.bottomMargin = dp(12);
        rightCol.addView(rightDivider, rDivLp);

        FrameLayout listHost = new FrameLayout(this);
        searchListView = createStyledListView(true);
        searchAdapter = new SearchAdapter();
        searchListView.setAdapter(searchAdapter);
        searchListView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < searchResults.size()) {
                    LegacyChannelGroup.Entry picked = searchResults.get(position);
                    int globalIdx = allEntries.indexOf(picked);
                    if (globalIdx >= 0) {
                        playChannel(globalIdx, 0);
                        closeOverlays();
                    }
                }
            }
        });
        listHost.addView(searchListView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));

        searchEmptyView = new LinearLayout(this);
        searchEmptyView.setOrientation(LinearLayout.VERTICAL);
        searchEmptyView.setGravity(Gravity.CENTER);
        searchEmptyView.setVisibility(View.GONE);
        TextView emptyTitle = new TextView(this);
        emptyTitle.setText("未找到匹配频道");
        emptyTitle.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        emptyTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        emptyTitle.setTypeface(Typeface.DEFAULT_BOLD);
        emptyTitle.setGravity(Gravity.CENTER);
        searchEmptyView.addView(emptyTitle);
        TextView emptyHint = new TextView(this);
        emptyHint.setText("支持首字母（如 CCTV）、台名或台号");
        emptyHint.setTextColor(LegacyUiTokens.TEXT_MUTED);
        emptyHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setPadding(0, dp(6), 0, 0);
        searchEmptyView.addView(emptyHint);
        listHost.addView(searchEmptyView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));

        rightCol.addView(listHost, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));
        container.addView(rightCol, new LinearLayout.LayoutParams(rightW, ViewGroup.LayoutParams.MATCH_PARENT));

        searchModalOverlay.addView(container, new FrameLayout.LayoutParams(
            leftW + rightW,
            ViewGroup.LayoutParams.MATCH_PARENT,
            Gravity.START
        ));
        rootContainer.addView(searchModalOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
    }

    private android.widget.Button makeSearchKeyButton(String label, boolean isDigit, View.OnClickListener onClick) {
        android.widget.Button btn = new android.widget.Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextColor(isDigit ? LegacyUiTokens.BRAND_LITE_BLUE : LegacyUiTokens.TEXT_PRIMARY);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setPadding(0, 0, 0, 0);
        btn.setBackground(LegacyUiTokens.searchKeyBg(this));
        btn.setFocusable(true);
        btn.setOnClickListener(onClick);
        return btn;
    }

    private android.widget.Button makeSearchActionButton(String label, View.OnClickListener onClick) {
        android.widget.Button btn = new android.widget.Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setPadding(0, 0, 0, 0);
        btn.setBackground(LegacyUiTokens.searchActionBg(this));
        btn.setFocusable(true);
        btn.setOnClickListener(onClick);
        return btn;
    }

    private android.graphics.drawable.Drawable makeSearchMagnifierDrawable(final int tintColor) {
        return new android.graphics.drawable.Drawable() {
            private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(android.graphics.Canvas canvas) {
                android.graphics.Rect b = getBounds();
                float w = b.width();
                float h = b.height();
                float s = Math.min(w, h);
                paint.setColor(tintColor);
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(2f, dp(1.5f)));
                paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                float r = s * 0.30f;
                float cx = b.left + w * 0.42f;
                float cy = b.top + h * 0.42f;
                canvas.drawCircle(cx, cy, r, paint);
                canvas.drawLine(
                    cx + r * 0.72f,
                    cy + r * 0.72f,
                    b.left + w * 0.88f,
                    b.top + h * 0.88f,
                    paint
                );
            }

            @Override
            public void setAlpha(int alpha) {}

            @Override
            public void setColorFilter(android.graphics.ColorFilter cf) {}

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }

    private LinearLayout makeSearchFooterHint(String keyLabel, String actionText) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.HORIZONTAL);
        group.setGravity(Gravity.CENTER_VERTICAL);

        TextView cap = new TextView(this);
        cap.setText(keyLabel);
        cap.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        cap.setTypeface(Typeface.DEFAULT_BOLD);
        cap.setGravity(Gravity.CENTER);
        cap.setBackground(LegacyUiTokens.roundedCard(this, Color.parseColor("#1FFFFFFF"), Color.TRANSPARENT, 4));
        cap.setPadding(dp(6), dp(2), dp(6), dp(2));
        group.addView(cap);

        TextView label = new TextView(this);
        label.setText(actionText);
        label.setTextColor(LegacyUiTokens.TEXT_MUTED);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        label.setPadding(dp(6), 0, 0, 0);
        group.addView(label);
        return group;
    }

    /** 独立「最近观看」居中弹窗（对齐主线 RecentChannelsDialog）。 */
    private void buildRecentModal() {
        recentModalOverlay = new FrameLayout(this);
        recentModalOverlay.setBackgroundColor(Color.parseColor("#8C000000"));
        recentModalOverlay.setVisibility(View.GONE);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(LegacyUiTokens.roundedCard(
            this,
            Color.parseColor("#F50F131A"),
            Color.parseColor("#1FFFFFFF"),
            2
        ));
        box.setPadding(dp(24), dp(20), dp(24), dp(20));

        TextView title = new TextView(this);
        title.setText("最近观看");
        title.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(21));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, 0, 0, dp(10));
        box.addView(title);

        recentEmptyView = new TextView(this);
        recentEmptyView.setText("暂无最近观看");
        recentEmptyView.setTextColor(LegacyUiTokens.TEXT_MUTED);
        recentEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14));
        recentEmptyView.setPadding(dp(4), dp(14), dp(4), dp(14));
        recentEmptyView.setVisibility(View.GONE);
        box.addView(recentEmptyView);

        recentListView = createStyledListView(true);
        recentAdapter = new RecentAdapter();
        recentListView.setAdapter(recentAdapter);
        recentListView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                if (position >= 0 && position < recentModalItems.size()) {
                    LegacyChannelGroup.Entry picked = recentModalItems.get(position);
                    int globalIdx = allEntries.indexOf(picked);
                    if (globalIdx >= 0) {
                        playChannel(globalIdx, 0);
                        closeOverlays();
                    }
                }
            }
        });
        box.addView(recentListView, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));

        TextView clearRow = makeRecentActionRow("清空最近观看", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegacyPrefs.clearRecentTitles(LegacyPlayerActivity.this);
                rebuildModelKeepingCurrent();
                recentModalItems = Collections.emptyList();
                recentAdapter.notifyDataSetChanged();
                recentListView.setVisibility(View.GONE);
                recentEmptyView.setVisibility(View.VISIBLE);
                Toast.makeText(LegacyPlayerActivity.this, "已清空最近观看", Toast.LENGTH_SHORT).show();
            }
        });
        recentClearBtn = clearRow;
        box.addView(clearRow);

        TextView closeRow = makeRecentActionRow("关闭", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeOverlays();
            }
        });
        box.addView(closeRow);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int recW = Math.min(dp(520), Math.round(dm.widthPixels * 0.72f));
        int recH = Math.min(dp(460), Math.round(dm.heightPixels * 0.78f));
        recentModalOverlay.addView(box, new FrameLayout.LayoutParams(recW, recH, Gravity.CENTER));
        rootContainer.addView(recentModalOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ));
    }

    private TextView makeRecentActionRow(String label, View.OnClickListener onClick) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15));
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        tv.setBackground(LegacyUiTokens.focusRowBg());
        tv.setFocusable(true);
        tv.setClickable(true);
        tv.setOnClickListener(onClick);
        return tv;
    }

    private EditText makeModalInput(String hint, boolean singleLine) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setSingleLine(singleLine);
        if (!singleLine) {
            et.setMinLines(3);
            et.setMaxLines(6);
            et.setGravity(Gravity.TOP | Gravity.START);
        }
        et.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        et.setHintTextColor(LegacyUiTokens.TEXT_MUTED);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        et.setBackground(LegacyUiTokens.inputFieldBg(this));
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        return et;
    }

    private Button makeModalButton(String text, boolean primary, View.OnClickListener onClick) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(primary ? Color.WHITE : LegacyUiTokens.TEXT_PRIMARY);
        btn.setTypeface(primary ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        btn.setBackground(LegacyUiTokens.focusButtonBg(
            this,
            primary ? LegacyUiTokens.ACCENT_PLAYING : Color.parseColor("#202835"),
            primary ? Color.parseColor("#4C82FF") : Color.parseColor("#38475F")
        ));
        btn.setOnClickListener(onClick);
        return btn;
    }

    private ListView createStyledListView(boolean roundedSelector) {
        ListView lv = new ListView(this);
        lv.setDivider(new ColorDrawable(Color.TRANSPARENT));
        lv.setDividerHeight(0);
        lv.setSelector(roundedSelector ? LegacyUiTokens.focusRowRoundedBg(this) : LegacyUiTokens.focusRowBg());
        lv.setDrawSelectorOnTop(false);
        lv.setCacheColorHint(Color.TRANSPARENT);
        lv.setVerticalScrollBarEnabled(false);
        return lv;
    }

    private void rebuildSettingsRows() {
        settingsRows.clear();
        LegacyChannelGroup.Entry entry = currentEntry();
        boolean isInlinePage = (settingsPage == PAGE_SOURCE_MANUAL
            || settingsPage == PAGE_GLOBAL_HEADERS_MANUAL
            || settingsPage == PAGE_WEB_QR);
        if (settingsListView != null) {
            settingsListView.setVisibility(isInlinePage ? View.GONE : View.VISIBLE);
        }
        if (settingsInlineScroll != null) {
            settingsInlineScroll.setVisibility(isInlinePage ? View.VISIBLE : View.GONE);
            if (sourceInlinePane != null) {
                sourceInlinePane.setVisibility(settingsPage == PAGE_SOURCE_MANUAL ? View.VISIBLE : View.GONE);
            }
            if (headersInlinePane != null) {
                headersInlinePane.setVisibility(settingsPage == PAGE_GLOBAL_HEADERS_MANUAL ? View.VISIBLE : View.GONE);
            }
            if (qrInlinePane != null) {
                qrInlinePane.setVisibility(settingsPage == PAGE_WEB_QR ? View.VISIBLE : View.GONE);
            }
        }
        if (settingsBottomHint != null) {
            settingsBottomHint.setVisibility(settingsPage == PAGE_ROOT ? View.VISIBLE : View.GONE);
        }
        if (settingsPage == PAGE_ROOT) {
            settingsTitleView.setText("设置");
            String sleepSummary = sleepDeadlineMs > 0L
                ? ("休眠 " + Math.max(1L, (sleepDeadlineMs - SystemClock.elapsedRealtime() + 59999L) / 60000L) + "分")
                : (resumeLastChannel ? "续播上次 · 休眠关" : "休眠关");
            settingsRows.add(new SettingsRow(SettingsRow.ACT_OPEN_GENERAL, "通用", sleepSummary, null, SettingsRow.TYPE_ROOT, false));

            int recentCount = LegacyPrefs.getRecentTitles(this).size();
            settingsRows.add(new SettingsRow(SettingsRow.ACT_OPEN_PLAYLISTS, "节目列表", allEntries.size() + " 台 · 最近 " + recentCount, null, SettingsRow.TYPE_ROOT, false));

            String epgSummary = epgStore.channelCount() > 0 ? (epgStore.channelCount() + " 个频道") : "未加载";
            if (epgOffsetHours != 0) epgSummary += " · " + LegacyPrefs.epgOffsetLabel(epgOffsetHours);
            settingsRows.add(new SettingsRow(SettingsRow.ACT_OPEN_EPG, "节目预告", epgSummary, null, SettingsRow.TYPE_ROOT, false));

            settingsRows.add(new SettingsRow(SettingsRow.ACT_OPEN_APPEARANCE, "外观", "缩放 " + LegacyPrefs.uiScaleLabel(uiScale) + " · 信息卡 " + infoTimeoutSec + "秒", null, SettingsRow.TYPE_ROOT, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_OPEN_PLAYBACK, "播放", LegacyPrefs.aspectLabel(aspectMode), null, SettingsRow.TYPE_ROOT, false));
            String remoteSummary = (remoteUpDown == LegacyPrefs.REMOTE_UPDOWN_ZAP ? "上下换台" : "上下选台")
                + " · " + (remoteOk == LegacyPrefs.REMOTE_OK_INFO ? "OK信息卡" : "OK列表");
            settingsRows.add(new SettingsRow(SettingsRow.ACT_OPEN_REMOTE, "遥控设置", remoteSummary, null, SettingsRow.TYPE_ROOT, false));
            SettingsRow aboutRow = new SettingsRow(SettingsRow.ACT_OPEN_ABOUT, "关于与更新", formatUpdateStatus(), null, SettingsRow.TYPE_ROOT, false);
            aboutRow.accentSummary = (updateState == UPDATE_AVAILABLE);
            settingsRows.add(aboutRow);
        } else if (settingsPage == PAGE_GENERAL) {
            settingsTitleView.setText("← 通用");
            settingsRows.add(new SettingsRow(SettingsRow.ACT_AUTO_START, "开机时自动启动", null, null, SettingsRow.TYPE_TOGGLE, autoStartOnBoot));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_RESUME_LAST, "启动后打开上次观看频道", null, null, SettingsRow.TYPE_TOGGLE, resumeLastChannel));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_DOUBLE_BACK_EXIT, "双击返回键退出", null, null, SettingsRow.TYPE_TOGGLE, doubleBackExit));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_SLEEP_TIMER, "定时休眠关闭", null, formatSleepStatus(), SettingsRow.TYPE_CHOICE, false));
            String uaSummary = globalUserAgent.trim().isEmpty() ? "自动" : globalUserAgent.trim();
            settingsRows.add(new SettingsRow(SettingsRow.ACT_GLOBAL_UA, "User-Agent 设置", null, uaSummary, SettingsRow.TYPE_CHOICE, false));
            int hdrCount = LegacyHeaders.parseCustomHeaders(globalCustomHeaders).size();
            settingsRows.add(new SettingsRow(
                SettingsRow.ACT_GLOBAL_HEADERS,
                "其他 Header 设置",
                null,
                hdrCount > 0 ? ("已配置 " + hdrCount + " 条") : "未配置",
                SettingsRow.TYPE_CHOICE,
                false
            ));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_QR_CONFIG, "手机扫码管理与备份", null, "扫码管理 ›", SettingsRow.TYPE_CHOICE, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_RESET_DEFAULTS, "还原默认设置", null, "保留列表与收藏", SettingsRow.TYPE_CHOICE, false));
        } else if (settingsPage == PAGE_PLAYLISTS) {
            settingsTitleView.setText("← 节目列表");
            settingsRows.add(new SettingsRow(SettingsRow.ACT_SEARCH, "搜索频道", null, "全频道检索 ›", SettingsRow.TYPE_CHOICE, false));
            List<LegacySource> allSources = LegacyPrefs.getSources(this);
            LegacySource activeSrc = LegacyPrefs.getActiveSource(this);
            String curSourceSummary = activeSrc != null
                ? (activeSrc.name + (allSources.size() > 1 ? ("（" + allSources.size() + "源）") : ""))
                : "播放源管理";
            settingsRows.add(new SettingsRow(SettingsRow.ACT_SOURCES_MANAGE, "节目列表管理", null, curSourceSummary + " ›", SettingsRow.TYPE_CHOICE, false));
            String liveUrl = LegacyPrefs.getLiveUrl(this);
            if (liveUrl.startsWith("http://") || liveUrl.startsWith("https://")) {
                settingsRows.add(new SettingsRow(
                    SettingsRow.ACT_REFRESH_PLAYLIST,
                    "立即更新当前节目列表",
                    null,
                    refreshingPlaylist ? "更新中…" : allEntries.size() + " 个频道",
                    SettingsRow.TYPE_CHOICE,
                    false
                ));
            }
            settingsRows.add(new SettingsRow(SettingsRow.ACT_RECENT, "最近观看", null, LegacyPrefs.getRecentTitles(this).size() + " 条记录", SettingsRow.TYPE_CHOICE, false));
        } else if (settingsPage == PAGE_SOURCES_MANAGE) {
            settingsTitleView.setText("← 播放源管理");
            List<LegacySource> allSources = LegacyPrefs.getSources(this);
            String activeId = LegacyPrefs.getActiveSourceId(this);
            for (LegacySource src : allSources) {
                boolean isActive = src.id.equals(activeId);
                String val = isActive
                    ? (src.isLocal() ? "● 当前" : "● 当前 · 刷新")
                    : "切换";
                SettingsRow sRow = new SettingsRow(
                    isActive ? SettingsRow.ACT_REFRESH_PLAYLIST : SettingsRow.ACT_SWITCH_SOURCE,
                    src.name,
                    src.isLocal() ? "本地导入源" : src.url,
                    val,
                    SettingsRow.TYPE_CHOICE,
                    isActive
                );
                sRow.payload = src.id;
                sRow.accentSummary = isActive;
                settingsRows.add(sRow);
            }
            settingsRows.add(new SettingsRow(SettingsRow.ACT_MANUAL_SOURCE, "手动输入添加播放源", "遥控器直接填写 URL 与 EPG 地址", "›", SettingsRow.TYPE_CHOICE, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_QR_CONFIG, "扫码网页添加 / 管理多源", "手机扫码浏览增删改切多源", "›", SettingsRow.TYPE_CHOICE, false));
        } else if (settingsPage == PAGE_GLOBAL_HEADERS) {
            settingsTitleView.setText("← 全局自定义 Header");
            int hdrCount = LegacyHeaders.parseCustomHeaders(globalCustomHeaders).size();
            settingsRows.add(new SettingsRow(
                SettingsRow.ACT_GLOBAL_HEADERS_MANUAL,
                "手动输入自定义 Header",
                hdrCount > 0 ? ("当前已配置 " + hdrCount + " 条（Key: Value）") : "在电视上直接添加或编辑请求头",
                "›",
                SettingsRow.TYPE_CHOICE,
                false
            ));
            settingsRows.add(new SettingsRow(
                SettingsRow.ACT_QR_CONFIG,
                "扫码网页编辑自定义 Header",
                "手机扫码便捷粘贴多条 Header",
                "›",
                SettingsRow.TYPE_CHOICE,
                false
            ));
            if (hdrCount > 0) {
                settingsRows.add(new SettingsRow(
                    SettingsRow.ACT_CLEAR_HEADERS,
                    "清空全局自定义 Header",
                    null,
                    "立即清空",
                    SettingsRow.TYPE_CHOICE,
                    false
                ));
            }
        } else if (settingsPage == PAGE_GLOBAL_UA) {
            settingsTitleView.setText("← 全局 User-Agent");
            String curUa = globalUserAgent.trim();
            settingsRows.add(new SettingsRow(SettingsRow.ACT_UA_AUTO, "自动", "默认通用标识 (VLC/3.0.20)", curUa.isEmpty() ? "●" : "", SettingsRow.TYPE_CHOICE, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_UA_VLC, "VLC 播放器", "兼容性高，适合常见代理源", "VLC/3.0.20".equalsIgnoreCase(curUa) ? "●" : "", SettingsRow.TYPE_CHOICE, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_UA_POTPLAYER, "PotPlayer", "适合桌面客户端限流源", "PotPlayer/241212".equalsIgnoreCase(curUa) ? "●" : "", SettingsRow.TYPE_CHOICE, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_UA_CHROME, "Chrome 浏览器", "适合校验浏览器访问的直链", curUa.startsWith("Mozilla/5.0") ? "●" : "", SettingsRow.TYPE_CHOICE, false));
        } else if (settingsPage == PAGE_EPG) {
            settingsTitleView.setText("← 节目预告");
            String epgUrl = LegacyPrefs.getEpgUrl(this);
            String epgStatus = refreshingEpg
                ? "更新中…"
                : (epgStore.channelCount() > 0 ? epgStore.channelCount() + " 个频道" : (epgUrl.isEmpty() ? "默认内置" : "点击刷新"));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_EPG_OFFSET, "EPG 时间偏移", null, LegacyPrefs.epgOffsetLabel(epgOffsetHours), SettingsRow.TYPE_CHOICE, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_REFRESH_EPG, "立即更新节目单", null, epgStatus, SettingsRow.TYPE_CHOICE, false));
        } else if (settingsPage == PAGE_APPEARANCE) {
            settingsTitleView.setText("← 外观");
            settingsRows.add(new SettingsRow(SettingsRow.ACT_UI_SCALE, "界面缩放", null, LegacyPrefs.uiScaleLabel(uiScale), SettingsRow.TYPE_CHOICE, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_INFO_TIMEOUT, "信息卡显示时长", null, infoTimeoutSec + " 秒", SettingsRow.TYPE_CHOICE, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_SHOW_INFO_ON_ZAP, "换台时显示信息卡", null, null, SettingsRow.TYPE_TOGGLE, showInfoOnZap));
            settingsRows.add(new SettingsRow(
                SettingsRow.ACT_INFO_OK_MODE,
                "信息卡 OK 模式",
                null,
                infoOkDirectMode ? "直接进控制台" : "两段式确认",
                SettingsRow.TYPE_CHOICE,
                false
            ));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_CLOCK, "右上角时钟", null, null, SettingsRow.TYPE_TOGGLE, showClock));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_SHOW_FAV_GROUP, "显示「收藏」分组", null, null, SettingsRow.TYPE_TOGGLE, showFavoritesGroup));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_SHOW_ALL_GROUP, "显示「全部频道」分组", null, null, SettingsRow.TYPE_TOGGLE, showAllGroup));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_CLEAR_LOGOS, "清空台标缓存", null, "立即清理", SettingsRow.TYPE_CHOICE, false));
        } else if (settingsPage == PAGE_PLAYBACK) {
            settingsTitleView.setText("← 播放");
            if (entry != null && entry.sources.size() > 1) {
                settingsRows.add(new SettingsRow(
                    SettingsRow.ACT_SOURCE,
                    "切换当前频道源",
                    null,
                    "源 " + (currentSourceIndex + 1) + "/" + entry.sources.size(),
                    SettingsRow.TYPE_CHOICE,
                    false
                ));
            }
            boolean isFav = entry != null && favorites != null && favorites.contains(entry.title);
            settingsRows.add(new SettingsRow(SettingsRow.ACT_FAVORITE, "收藏当前频道", null, null, SettingsRow.TYPE_TOGGLE, isFav));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_ASPECT, "默认画面比例", null, LegacyPrefs.aspectLabel(aspectMode), SettingsRow.TYPE_CHOICE, false));
        } else if (settingsPage == PAGE_REMOTE) {
            settingsTitleView.setText("← 遥控设置");
            settingsRows.add(new SettingsRow(
                SettingsRow.ACT_REMOTE_UPDOWN,
                "方向上/下键",
                null,
                remoteUpDown == LegacyPrefs.REMOTE_UPDOWN_ZAP ? "换台" : "呼出频道列表",
                SettingsRow.TYPE_CHOICE,
                false
            ));
            settingsRows.add(new SettingsRow(
                SettingsRow.ACT_REMOTE_OK,
                "确认 (OK) 键",
                null,
                remoteOk == LegacyPrefs.REMOTE_OK_INFO ? "显示信息卡" : "打开频道列表",
                SettingsRow.TYPE_CHOICE,
                false
            ));
            settingsRows.add(new SettingsRow(
                SettingsRow.ACT_REMOTE_DIGITS,
                "数字键切台",
                null,
                remoteDigits == LegacyPrefs.REMOTE_DIGITS_DIRECT ? "直接跳台" : "先显示输入条需OK",
                SettingsRow.TYPE_CHOICE,
                false
            ));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_REMOTE_CHANNEL_KEYS, "频道 +/- 键换台", null, null, SettingsRow.TYPE_TOGGLE, remoteChannelKeysEnabled));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_REMOTE_RESET, "恢复默认遥控设置", null, "一键重置", SettingsRow.TYPE_CHOICE, false));
        } else if (settingsPage == PAGE_ABOUT) {
            settingsTitleView.setText("← 关于与更新");
            settingsRows.add(new SettingsRow(SettingsRow.ACT_NONE, "IQTV Lite", "版本 v" + BuildConfig.VERSION_NAME + " · " + LegacyHttpClient.activeTlsLabel(), null, SettingsRow.TYPE_BRAND_HEADER, false));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_AUTO_CHECK_UPDATE, "启动时自动检查更新", null, null, SettingsRow.TYPE_TOGGLE, autoCheckUpdate));
            settingsRows.add(new SettingsRow(SettingsRow.ACT_UPDATE, "检查更新", null, formatUpdateStatus(), SettingsRow.TYPE_CHOICE, false));
        } else if (settingsPage == PAGE_SOURCE_MANUAL) {
            settingsTitleView.setText("← 手动添加播放源");
        } else if (settingsPage == PAGE_GLOBAL_HEADERS_MANUAL) {
            settingsTitleView.setText("← 手动输入全局 Header");
        } else if (settingsPage == PAGE_WEB_QR) {
            settingsTitleView.setText("← 手机扫码配置");
        }
        settingsAdapter.notifyDataSetChanged();
    }

    private String formatSleepStatus() {
        if (sleepDeadlineMs <= 0L) return "关闭";
        long mins = Math.max(1L, (sleepDeadlineMs - SystemClock.elapsedRealtime() + 59999L) / 60000L);
        return "约 " + mins + " 分钟后关闭";
    }

    private String formatUpdateStatus() {
        switch (updateState) {
            case UPDATE_CHECKING:
                return "检查中…";
            case UPDATE_LATEST:
                return "v" + BuildConfig.VERSION_NAME + " 已最新";
            case UPDATE_AVAILABLE:
                return pendingUpdate != null ? ("发现 " + pendingUpdate.tag) : "有新版本";
            case UPDATE_DOWNLOADING:
                return "下载中 " + updateProgress + "%";
            case UPDATE_ERROR:
                return "点击重试";
            default:
                return "v" + BuildConfig.VERSION_NAME;
        }
    }

    private int parentSettingsPage(int page) {
        switch (page) {
            case PAGE_SOURCE_MANUAL:
                return PAGE_SOURCES_MANAGE;
            case PAGE_SOURCES_MANAGE:
                return PAGE_PLAYLISTS;
            case PAGE_GLOBAL_HEADERS_MANUAL:
                return PAGE_GLOBAL_HEADERS;
            case PAGE_GLOBAL_HEADERS:
            case PAGE_GLOBAL_UA:
                return PAGE_GENERAL;
            case PAGE_WEB_QR:
                return qrReturnPage;
            case PAGE_GENERAL:
            case PAGE_PLAYLISTS:
            case PAGE_EPG:
            case PAGE_APPEARANCE:
            case PAGE_PLAYBACK:
            case PAGE_REMOTE:
            case PAGE_ABOUT:
                return PAGE_ROOT;
            default:
                return -1;
        }
    }

    private void hideSoftKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null && rootContainer != null) {
            imm.hideSoftInputFromWindow(rootContainer.getWindowToken(), 0);
        }
    }

    private void openSettingsSubpage(int page) {
        if (settingsPage == PAGE_WEB_QR && page != PAGE_WEB_QR) {
            stopInlineLanServer();
        }
        hideSoftKeyboard();
        settingsPage = page;
        rebuildSettingsRows();
        if (page == PAGE_SOURCE_MANUAL) {
            openSourceInlineInDrawer();
        } else if (page == PAGE_GLOBAL_HEADERS_MANUAL) {
            openHeadersInlineInDrawer();
        } else if (page == PAGE_WEB_QR) {
            openQrInlineInDrawer();
        } else {
            int firstSelectable = 0;
            for (int i = 0; i < settingsRows.size(); i++) {
                if (settingsRows.get(i).type != SettingsRow.TYPE_BRAND_HEADER) {
                    firstSelectable = i;
                    break;
                }
            }
            if (page == PAGE_ROOT) {
                firstSelectable = Math.max(0, Math.min(settingsRootFocus, settingsRows.size() - 1));
            }
            settingsListView.setSelection(firstSelectable);
            settingsListView.requestFocus();
        }
    }

    private void stepBackSettings() {
        int parent = parentSettingsPage(settingsPage);
        if (parent < 0) {
            closeOverlays();
        } else {
            openSettingsSubpage(parent);
        }
    }

    private void onSettingsItemClicked(int position) {
        if (position < 0 || position >= settingsRows.size()) return;
        SettingsRow row = settingsRows.get(position);
        LegacyChannelGroup.Entry entry = currentEntry();
        switch (row.id) {
            case SettingsRow.ACT_OPEN_GENERAL:
                settingsRootFocus = position;
                openSettingsSubpage(PAGE_GENERAL);
                break;
            case SettingsRow.ACT_OPEN_PLAYLISTS:
                settingsRootFocus = position;
                openSettingsSubpage(PAGE_PLAYLISTS);
                break;
            case SettingsRow.ACT_OPEN_EPG:
                settingsRootFocus = position;
                openSettingsSubpage(PAGE_EPG);
                break;
            case SettingsRow.ACT_OPEN_APPEARANCE:
                settingsRootFocus = position;
                openSettingsSubpage(PAGE_APPEARANCE);
                break;
            case SettingsRow.ACT_OPEN_PLAYBACK:
                settingsRootFocus = position;
                openSettingsSubpage(PAGE_PLAYBACK);
                break;
            case SettingsRow.ACT_OPEN_REMOTE:
                settingsRootFocus = position;
                openSettingsSubpage(PAGE_REMOTE);
                break;
            case SettingsRow.ACT_OPEN_ABOUT:
                settingsRootFocus = position;
                openSettingsSubpage(PAGE_ABOUT);
                break;
            case SettingsRow.ACT_AUTO_START:
                autoStartOnBoot = !autoStartOnBoot;
                LegacyPrefs.setAutoStartOnBoot(this, autoStartOnBoot);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_RESUME_LAST:
                resumeLastChannel = !resumeLastChannel;
                LegacyPrefs.setResumeLastChannel(this, resumeLastChannel);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_SLEEP_TIMER:
                sleepPresetIndex = (sleepPresetIndex + 1) % SLEEP_PRESETS_MIN.length;
                int mins = SLEEP_PRESETS_MIN[sleepPresetIndex];
                sleepDeadlineMs = mins > 0 ? (SystemClock.elapsedRealtime() + mins * 60000L) : 0L;
                rebuildSettingsRows();
                Toast.makeText(this, mins > 0 ? ("已设置 " + mins + " 分钟后休眠") : "定时休眠已关闭", Toast.LENGTH_SHORT).show();
                break;
            case SettingsRow.ACT_DOUBLE_BACK_EXIT:
                doubleBackExit = !doubleBackExit;
                LegacyPrefs.setDoubleBackExit(this, doubleBackExit);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_RESET_DEFAULTS:
                LegacyPrefs.resetAllDefaults(this);
                loadPreferencesFromDisk();
                rebuildModelKeepingCurrent();
                applyUiScaleChanges();
                applyAspectRatio();
                updateClockHud();
                rebuildSettingsRows();
                Toast.makeText(this, "已恢复默认设置（保留当前直播源与收藏）", Toast.LENGTH_SHORT).show();
                break;
            case SettingsRow.ACT_SEARCH:
                openSearchModal();
                break;
            case SettingsRow.ACT_RECENT:
                openRecentModal();
                break;
            case SettingsRow.ACT_SOURCE:
                if (entry != null && entry.sources.size() > 1) {
                    int nextSrc = (currentSourceIndex + 1) % entry.sources.size();
                    playChannel(currentEntryIndex, nextSrc);
                    rebuildSettingsRows();
                }
                break;
            case SettingsRow.ACT_FAVORITE:
                if (entry != null) {
                    boolean nowFav = LegacyPrefs.toggleFavorite(this, entry.title);
                    rebuildModelKeepingCurrent();
                    rebuildSettingsRows();
                    refreshInfoCardContent();
                    Toast.makeText(this, nowFav ? "已收藏：" + entry.title : "已取消收藏", Toast.LENGTH_SHORT).show();
                }
                break;
            case SettingsRow.ACT_ASPECT:
                aspectMode = (aspectMode + 1) % 4;
                LegacyPrefs.setAspectMode(this, aspectMode);
                applyAspectRatio();
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_UI_SCALE:
                uiScale = (uiScale + 1) % 3;
                LegacyPrefs.setUiScale(this, uiScale);
                applyUiScaleChanges();
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_INFO_TIMEOUT:
                infoTimeoutSec = infoTimeoutSec == 4 ? 7 : (infoTimeoutSec == 7 ? 10 : 4);
                LegacyPrefs.setInfoTimeoutSec(this, infoTimeoutSec);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_SHOW_INFO_ON_ZAP:
                showInfoOnZap = !showInfoOnZap;
                LegacyPrefs.setShowInfoOnZap(this, showInfoOnZap);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_INFO_OK_MODE:
                infoOkDirectMode = !infoOkDirectMode;
                getSharedPreferences("iqtvlite_legacy", MODE_PRIVATE)
                    .edit()
                    .putBoolean("info_ok_direct", infoOkDirectMode)
                    .apply();
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_CLOCK:
                showClock = !showClock;
                LegacyPrefs.setShowClock(this, showClock);
                updateClockHud();
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_SHOW_FAV_GROUP:
                showFavoritesGroup = !showFavoritesGroup;
                LegacyPrefs.setShowFavoritesGroup(this, showFavoritesGroup);
                rebuildModelKeepingCurrent();
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_SHOW_ALL_GROUP:
                showAllGroup = !showAllGroup;
                LegacyPrefs.setShowAllGroup(this, showAllGroup);
                rebuildModelKeepingCurrent();
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_CLEAR_LOGOS:
                if (logoLoader != null) logoLoader.clearCache();
                refreshAdapters();
                refreshInfoCardContent();
                Toast.makeText(this, "已清空台标缓存", Toast.LENGTH_SHORT).show();
                break;
            case SettingsRow.ACT_EPG_OFFSET:
                epgOffsetHours = (epgOffsetHours >= 12) ? -12 : (epgOffsetHours + 1);
                LegacyPrefs.setEpgOffsetHours(this, epgOffsetHours);
                refreshInfoCardContent();
                refreshAdapters();
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_REMOTE_UPDOWN:
                remoteUpDown = (remoteUpDown == LegacyPrefs.REMOTE_UPDOWN_ZAP)
                    ? LegacyPrefs.REMOTE_UPDOWN_DRAWER : LegacyPrefs.REMOTE_UPDOWN_ZAP;
                LegacyPrefs.setRemoteUpDown(this, remoteUpDown);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_REMOTE_OK:
                remoteOk = (remoteOk == LegacyPrefs.REMOTE_OK_INFO)
                    ? LegacyPrefs.REMOTE_OK_DRAWER : LegacyPrefs.REMOTE_OK_INFO;
                LegacyPrefs.setRemoteOk(this, remoteOk);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_REMOTE_DIGITS:
                remoteDigits = (remoteDigits == LegacyPrefs.REMOTE_DIGITS_DIRECT)
                    ? LegacyPrefs.REMOTE_DIGITS_CONFIRM : LegacyPrefs.REMOTE_DIGITS_DIRECT;
                LegacyPrefs.setRemoteDigits(this, remoteDigits);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_REMOTE_CHANNEL_KEYS:
                remoteChannelKeysEnabled = !remoteChannelKeysEnabled;
                LegacyPrefs.setRemoteChannelKeysEnabled(this, remoteChannelKeysEnabled);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_REMOTE_RESET:
                LegacyPrefs.resetRemoteHabits(this);
                loadPreferencesFromDisk();
                rebuildSettingsRows();
                Toast.makeText(this, "已恢复默认遥控习惯", Toast.LENGTH_SHORT).show();
                break;
            case SettingsRow.ACT_AUTO_CHECK_UPDATE:
                autoCheckUpdate = !autoCheckUpdate;
                LegacyPrefs.setAutoCheckUpdate(this, autoCheckUpdate);
                rebuildSettingsRows();
                break;
            case SettingsRow.ACT_REFRESH_PLAYLIST:
                refreshPlaylistFromNetwork();
                break;
            case SettingsRow.ACT_SWITCH_SOURCE:
                switchToSavedSource(row.payload);
                break;
            case SettingsRow.ACT_REFRESH_EPG:
                refreshEpgFromNetwork(true);
                break;
            case SettingsRow.ACT_SOURCES_MANAGE:
                openSettingsSubpage(PAGE_SOURCES_MANAGE);
                break;
            case SettingsRow.ACT_MANUAL_SOURCE:
            case SettingsRow.ACT_SETUP:
                openSettingsSubpage(PAGE_SOURCE_MANUAL);
                break;
            case SettingsRow.ACT_QR_CONFIG:
                qrReturnPage = settingsPage;
                openSettingsSubpage(PAGE_WEB_QR);
                break;
            case SettingsRow.ACT_GLOBAL_UA:
                openSettingsSubpage(PAGE_GLOBAL_UA);
                break;
            case SettingsRow.ACT_GLOBAL_HEADERS:
                openSettingsSubpage(PAGE_GLOBAL_HEADERS);
                break;
            case SettingsRow.ACT_GLOBAL_HEADERS_MANUAL:
                openSettingsSubpage(PAGE_GLOBAL_HEADERS_MANUAL);
                break;
            case SettingsRow.ACT_CLEAR_HEADERS:
                LegacyPrefs.setGlobalCustomHeaders(this, "");
                globalCustomHeaders = "";
                rebuildSettingsRows();
                Toast.makeText(this, "已清空全局自定义 Header", Toast.LENGTH_SHORT).show();
                break;
            case SettingsRow.ACT_UA_AUTO:
                applyGlobalUserAgent("");
                break;
            case SettingsRow.ACT_UA_VLC:
                applyGlobalUserAgent("VLC/3.0.20");
                break;
            case SettingsRow.ACT_UA_POTPLAYER:
                applyGlobalUserAgent("PotPlayer/241212");
                break;
            case SettingsRow.ACT_UA_CHROME:
                applyGlobalUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36");
                break;
            case SettingsRow.ACT_UPDATE:
                if (updateState == UPDATE_AVAILABLE && pendingUpdate != null) {
                    downloadAndInstallUpdate(pendingUpdate);
                } else if (updateState != UPDATE_CHECKING && updateState != UPDATE_DOWNLOADING) {
                    checkForUpdates(false);
                }
                break;
        }
    }

    private void applyDrawerColumnWidths() {
        int grpW;
        int chW;
        int progW;
        if (uiScale == LegacyPrefs.UI_SCALE_SMALL) {
            grpW = dp(148);
            chW = dp(254);
            progW = dp(204);
        } else if (uiScale == LegacyPrefs.UI_SCALE_LARGE) {
            grpW = dp(178);
            chW = dp(312);
            progW = dp(248);
        } else {
            grpW = dp(156);
            chW = dp(278);
            progW = dp(216);
        }
        groupsPane.getLayoutParams().width = grpW;
        channelsPane.getLayoutParams().width = chW;
        programsPane.getLayoutParams().width = progW;
        groupsHeaderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15));
        channelsHeaderTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15));
        channelsHeaderCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f));
        programsChannelTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f));
        programsSubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11f));
        programsEmptyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13));
    }

    private void applyUiScaleChanges() {
        clockHud.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(20));
        infoTitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(21));
        infoGroupView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f));
        infoCurProgramView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(16));
        infoCurTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f));
        infoNextLabelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11f));
        infoNextProgramView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14f));
        applyDrawerColumnWidths();
        refreshAdapters();
        if (epgAdapter != null) epgAdapter.notifyDataSetChanged();
    }

    private void openRecentTabInDrawer() {
        rebuildModelKeepingCurrent();
        int recentTab = -1;
        for (int i = 0; i < groupTabs.size(); i++) {
            if (groupTabs.get(i).type == LegacyChannelGroup.TAB_RECENT) {
                recentTab = i;
                break;
            }
        }
        if (recentTab < 0) {
            Toast.makeText(this, "暂无最近观看记录", Toast.LENGTH_SHORT).show();
            return;
        }
        selectedTabIndex = recentTab;
        openChannelDrawer(false);
    }

    private void refreshPlaylistFromNetwork() {
        final String url = LegacyPrefs.getLiveUrl(this);
        if (refreshingPlaylist || url.isEmpty()) return;
        refreshingPlaylist = true;
        rebuildSettingsRows();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    OkHttpClient client = LegacyHttpClient.get();
                    String ua = LegacyHeaders.sanitizeHeaderValue(LegacyHeaders.normalizeUserAgent(globalUserAgent));
                    Request.Builder reqBuilder = new Request.Builder()
                        .url(url)
                        .header("User-Agent", ua.isEmpty() ? LegacyHeaders.DEFAULT_USER_AGENT : ua);
                    Map<String, String> globalHeaders = LegacyHeaders.parseCustomHeaders(globalCustomHeaders);
                    for (Map.Entry<String, String> h : globalHeaders.entrySet()) {
                        String hk = LegacyHeaders.sanitizeHeaderName(h.getKey());
                        String hv = LegacyHeaders.sanitizeHeaderValue(h.getValue());
                        if (!hk.isEmpty() && !hv.isEmpty() && !"User-Agent".equalsIgnoreCase(hk)) {
                            reqBuilder.header(hk, hv);
                        }
                    }
                    Request req = reqBuilder.build();
                    final String body;
                    Response resp = client.newCall(req).execute();
                    try {
                        if (!resp.isSuccessful() || resp.body() == null) {
                            throw new RuntimeException("HTTP " + resp.code());
                        }
                        body = resp.body().string();
                    } finally {
                        resp.close();
                    }
                    final List<LegacyChannel> parsed = LegacyM3uParser.parse(body);
                    if (parsed.isEmpty()) {
                        throw new RuntimeException("未解析到频道");
                    }
                    if (!LegacyPrefs.writePlaylistIfLiveUrlMatches(LegacyPlayerActivity.this, url, body)) {
                        throw new RuntimeException("源已变更或写入缓存失败");
                    }
                    LegacySource activeSrc = LegacyPrefs.getActiveSource(LegacyPlayerActivity.this);
                    if (activeSrc != null && url.equals(activeSrc.url)) {
                        LegacyPrefs.writeSourcePlaylist(LegacyPlayerActivity.this, activeSrc, body);
                    }
                    String extractedEpg = LegacyM3uParser.extractEpgUrl(body);
                    if (!extractedEpg.isEmpty() && LegacyPrefs.getEpgUrl(LegacyPlayerActivity.this).isEmpty()) {
                        LegacyPrefs.setEpgUrl(LegacyPlayerActivity.this, extractedEpg);
                    }
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            refreshingPlaylist = false;
                            reloadPlaylistModel();
                            refreshAdapters();
                            rebuildSettingsRows();
                            Toast.makeText(LegacyPlayerActivity.this, "已刷新 " + allEntries.size() + " 个频道", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            refreshingPlaylist = false;
                            rebuildSettingsRows();
                            Toast.makeText(LegacyPlayerActivity.this, "刷新失败", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    private void switchToSavedSource(String sourceId) {
        if (sourceId == null || sourceId.trim().isEmpty()) return;
        LegacySource target = LegacyPrefs.activateSource(this, sourceId);
        if (target == null) {
            Toast.makeText(this, "未找到该播放源", Toast.LENGTH_SHORT).show();
            return;
        }
        String cached = LegacyPrefs.readSourcePlaylist(this, target);
        if (cached != null && !cached.trim().isEmpty() && !LegacyM3uParser.parse(cached).isEmpty()) {
            LegacyPrefs.setLastIndex(this, 0);
            reloadPlaylistModel();
            refreshAdapters();
            rebuildSettingsRows();
            if (!allEntries.isEmpty()) {
                playChannel(0, 0);
            }
            closeOverlays();
            Toast.makeText(this, "已切换至：" + target.name + "（" + allEntries.size() + "台）", Toast.LENGTH_SHORT).show();
            refreshEpgFromNetwork(false);
            return;
        }
        if (target.isLocal()) {
            Toast.makeText(this, "本地源缓存已失效，请重新上传", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在切换至：" + target.name + "…", Toast.LENGTH_SHORT).show();
        refreshPlaylistFromNetwork();
    }

    private void refreshEpgFromNetwork(final boolean userTriggered) {
        final String epgUrl = LegacyPrefs.getEffectiveEpgUrl(this);
        if (refreshingEpg || epgUrl.isEmpty()) return;
        refreshingEpg = true;
        final Set<String> channelFilter = LegacyEpgStore.buildChannelKeyFilter(
            new ArrayList<LegacyChannelGroup.Entry>(allEntries)
        );
        if (userTriggered && overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    LegacyEpgStore fetchedTmp;
                    try {
                        fetchedTmp = LegacyEpgStore.fetchFromUrl(
                            epgUrl,
                            System.currentTimeMillis(),
                            LegacyPrefs.getEpgCacheFile(LegacyPlayerActivity.this),
                            channelFilter
                        );
                        if (fetchedTmp.channelCount() == 0 && !LegacyPrefs.DEFAULT_FALLBACK_EPG_URL.equalsIgnoreCase(epgUrl)) {
                            fetchedTmp = LegacyEpgStore.fetchFromUrl(
                                LegacyPrefs.DEFAULT_FALLBACK_EPG_URL,
                                System.currentTimeMillis(),
                                LegacyPrefs.getEpgCacheFile(LegacyPlayerActivity.this),
                                channelFilter
                            );
                        }
                    } catch (Exception primaryErr) {
                        if (LegacyPrefs.DEFAULT_FALLBACK_EPG_URL.equalsIgnoreCase(epgUrl)) {
                            throw primaryErr;
                        }
                        fetchedTmp = LegacyEpgStore.fetchFromUrl(
                            LegacyPrefs.DEFAULT_FALLBACK_EPG_URL,
                            System.currentTimeMillis(),
                            LegacyPrefs.getEpgCacheFile(LegacyPlayerActivity.this),
                            channelFilter
                        );
                    }
                    final LegacyEpgStore fetched = fetchedTmp;
                    if (fetched.channelCount() > 0) {
                        epgStore = fetched;
                        LegacyPrefs.setEpgUpdatedMs(LegacyPlayerActivity.this, System.currentTimeMillis());
                    }
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            refreshingEpg = false;
                            refreshAdapters();
                            refreshInfoCardContent();
                            if (overlayState == OVERLAY_CHANNELS) {
                                updateProgramsForPosition(hoveredChannelPos);
                            } else if (overlayState == OVERLAY_SETTINGS) {
                                rebuildSettingsRows();
                            }
                            if (userTriggered) {
                                Toast.makeText(
                                    LegacyPlayerActivity.this,
                                    fetched.channelCount() > 0
                                        ? "已加载 " + fetched.channelCount() + " 个频道节目单"
                                        : "节目单暂无近期节目",
                                    Toast.LENGTH_SHORT
                                ).show();
                            }
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            refreshingEpg = false;
                            if (overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
                            if (userTriggered) {
                                Toast.makeText(LegacyPlayerActivity.this, "节目单刷新失败", Toast.LENGTH_SHORT).show();
                            }
                        }
                    });
                }
            }
        }).start();
    }

    private void checkForUpdates(final boolean silent) {
        if (updateState == UPDATE_CHECKING || updateState == UPDATE_DOWNLOADING) return;
        updateState = UPDATE_CHECKING;
        if (!silent && overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final LegacyUpdater.ReleaseInfo info = LegacyUpdater.checkLatest(BuildConfig.VERSION_NAME);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (info != null) {
                                pendingUpdate = info;
                                updateState = UPDATE_AVAILABLE;
                                Toast.makeText(
                                    LegacyPlayerActivity.this,
                                    "发现新版本 " + info.tag + "（菜单 → 关于与更新 可安装）",
                                    Toast.LENGTH_LONG
                                ).show();
                            } else {
                                updateState = UPDATE_LATEST;
                                if (!silent) {
                                    Toast.makeText(LegacyPlayerActivity.this, "当前已是最新版本", Toast.LENGTH_SHORT).show();
                                }
                            }
                            if (overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (silent) {
                                updateState = UPDATE_IDLE;
                            } else {
                                updateState = UPDATE_ERROR;
                                String msg = e.getMessage() == null ? "网络异常" : e.getMessage();
                                Toast.makeText(LegacyPlayerActivity.this, "检查更新失败：" + msg, Toast.LENGTH_LONG).show();
                            }
                            if (overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
                        }
                    });
                }
            }
        }).start();
    }

    private void downloadAndInstallUpdate(final LegacyUpdater.ReleaseInfo info) {
        updateState = UPDATE_DOWNLOADING;
        updateProgress = 0;
        if (overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final File apk = LegacyUpdater.downloadApk(
                        LegacyPlayerActivity.this,
                        info.downloadUrl,
                        new LegacyUpdater.DownloadCallback() {
                            @Override
                            public void onProgress(final int percent) {
                                handler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        updateProgress = percent;
                                        if (overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
                                    }
                                });
                            }
                        }
                    );
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            updateState = UPDATE_AVAILABLE;
                            if (overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
                            try {
                                startActivity(LegacyUpdater.buildInstallIntent(LegacyPlayerActivity.this, apk));
                            } catch (Exception e) {
                                Toast.makeText(LegacyPlayerActivity.this, "无法调起安装器", Toast.LENGTH_SHORT).show();
                            }
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            updateState = UPDATE_ERROR;
                            if (overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
                            Toast.makeText(LegacyPlayerActivity.this, "下载更新失败", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        }).start();
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        playChannel(currentEntryIndex, currentSourceIndex);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        releasePlayer();
    }

    private LegacyChannelGroup.Entry currentEntry() {
        if (allEntries.isEmpty() || currentEntryIndex < 0 || currentEntryIndex >= allEntries.size()) return null;
        return allEntries.get(currentEntryIndex);
    }

    private void showLoadingMessage(String msg, boolean isError) {
        handler.removeCallbacks(hideLoadingTask);
        if (isError) {
            loadingBox.setOrientation(LinearLayout.VERTICAL);
            loadingBox.setGravity(Gravity.CENTER);
            loadingBox.setPadding(dp(36), 0, dp(36), 0);
            loadingSpinner.setVisibility(View.GONE);
            if (loadingErrorIcon != null) loadingErrorIcon.setVisibility(View.VISIBLE);
            loadingBox.setBackgroundColor(Color.parseColor("#0B0D10"));
            loadingBox.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            ));
            loadingText.setGravity(Gravity.CENTER);
            loadingText.setTextColor(Color.parseColor("#8C94A2"));
            loadingText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
            loadingText.setLineSpacing(dp(5), 1.0f);
            loadingText.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT);
        } else {
            loadingBox.setOrientation(LinearLayout.HORIZONTAL);
            loadingBox.setGravity(Gravity.CENTER_VERTICAL);
            loadingBox.setPadding(dp(12), dp(8), dp(12), dp(8));
            loadingSpinner.setVisibility(View.VISIBLE);
            if (loadingErrorIcon != null) loadingErrorIcon.setVisibility(View.GONE);
            loadingBox.setBackground(null);
            loadingBox.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ));
            loadingText.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            loadingText.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
            loadingText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
            loadingText.setLineSpacing(0f, 1.0f);
            loadingText.setShadowLayer(6f, 0f, 0f, Color.parseColor("#C0000000"));
            handler.postDelayed(hideLoadingTask, 12000L);
        }
        loadingText.setText(msg);
        loadingBox.setVisibility(View.VISIBLE);
    }

    private void hideLoadingIndicator() {
        handler.removeCallbacks(hideLoadingTask);
        if (loadingBox != null) loadingBox.setVisibility(View.GONE);
    }

    private long epgNowMs() {
        return System.currentTimeMillis() + epgOffsetHours * 3600L * 1000L;
    }

    private int playGeneration = 0;

    private void playChannel(int entryIndex, final int sourceIndex) {
        playChannel(entryIndex, sourceIndex, false);
    }

    private void playChannel(int entryIndex, final int sourceIndex, boolean keepLoadingBanner) {
        if (allEntries.isEmpty() || !surfaceReady) return;
        int prevIndex = currentEntryIndex;
        int targetIndex = ((entryIndex % allEntries.size()) + allEntries.size()) % allEntries.size();
        if (prevIndex >= 0 && prevIndex < allEntries.size() && prevIndex != targetIndex) {
            lastEntryIndex = prevIndex;
        }
        currentEntryIndex = targetIndex;
        final LegacyChannelGroup.Entry entry = allEntries.get(currentEntryIndex);
        currentSourceIndex = ((sourceIndex % entry.sources.size()) + entry.sources.size()) % entry.sources.size();
        final LegacyChannel ch = entry.sourceAt(currentSourceIndex);

        LegacyPrefs.setLastIndex(this, currentEntryIndex);
        LegacyPrefs.setLastTitle(this, entry.title);
        LegacyPrefs.recordRecentTitle(this, entry.title);
        videoWidth = 0;
        videoHeight = 0;
        completionRetryCount = 0;
        applyAspectRatio();
        refreshAdapters();
        if (showInfoOnZap) {
            showInfoCard(false);
        }
        if (!keepLoadingBanner) {
            showLoadingMessage("加载中…", false);
        }

        LegacyRedirectResolver.cancelPending();
        LegacyStreamProxy.getInstance().cancelActiveCalls();
        releasePlayer();
        final int gen = ++playGeneration;
        final Map<String, String> headers = LegacyHeaders.resolvePlaybackHeaders(ch, globalUserAgent, globalCustomHeaders);
        if (LegacyRedirectResolver.shouldPreResolve(ch.url)) {
            resolveAndStartMediaPlayer(gen, entry, ch, headers, true, null);
        } else {
            startMediaPlayer(gen, entry, ch, ch.url, headers, false);
        }
    }

    private void resolveAndStartMediaPlayer(
        final int gen,
        final LegacyChannelGroup.Entry entry,
        final LegacyChannel ch,
        final Map<String, String> headers,
        final boolean playEvenIfNoRedirect,
        final String originalErrorCode
    ) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final LegacyRedirectResolver.Result resolved = LegacyRedirectResolver.resolve(ch.url, headers);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (gen != playGeneration || isFinishing() || !surfaceReady) return;
                        if (!playEvenIfNoRedirect && resolved.hops == 0) {
                            fallbackToNextSourceOrFail(
                                entry,
                                (originalErrorCode != null && !originalErrorCode.isEmpty()) ? originalErrorCode : "DIRECT_ERR"
                            );
                            return;
                        }
                        startMediaPlayer(gen, entry, ch, resolved.url, resolved.headers, true);
                    }
                });
            }
        }).start();
    }

    private void fallbackToNextSourceOrFail(LegacyChannelGroup.Entry entry, String errorCode) {
        cancelPrepareWatchdog();
        int nextSrc = currentSourceIndex + 1;
        if (nextSrc < entry.sources.size()) {
            showLoadingMessage("当前源不可用，切换源 " + (nextSrc + 1) + "…", false);
            playChannel(currentEntryIndex, nextSrc, true);
            return;
        }
        String codeLine = (errorCode != null && !errorCode.isEmpty()) ? ("\n错误码：" + errorCode) : "";
        showLoadingMessage("无法播放 · " + entry.title + codeLine + "\n按 上/下 切换频道 · 按 左 键打开频道列表", true);
    }

    private void cancelPrepareWatchdog() {
        if (prepareWatchdogTask != null) {
            handler.removeCallbacks(prepareWatchdogTask);
            prepareWatchdogTask = null;
        }
    }

    private void schedulePrepareWatchdog(final int gen, final LegacyChannelGroup.Entry entry) {
        cancelPrepareWatchdog();
        prepareWatchdogTask = new Runnable() {
            @Override
            public void run() {
                if (gen != playGeneration || isFinishing()) return;
                releasePlayer();
                fallbackToNextSourceOrFail(entry, "TIMEOUT_15S");
            }
        };
        handler.postDelayed(prepareWatchdogTask, PREPARE_WATCHDOG_MS);
    }

    private void startMediaPlayer(
        final int gen,
        final LegacyChannelGroup.Entry entry,
        final LegacyChannel ch,
        final String targetUrl,
        final Map<String, String> headers,
        final boolean redirectResolved
    ) {
        if (gen != playGeneration || isFinishing() || !surfaceReady) return;
        releasePlayer();
        MediaPlayer mp = null;
        try {
            mp = new MediaPlayer();
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC);
            mp.setDisplay(surfaceHolder);
            String effectiveUrl = LegacyStreamProxy.getInstance().wrapIfHttps(targetUrl, headers);
            Map<String, String> mpHeaders = effectiveUrl.equals(targetUrl)
                ? headers
                : Collections.<String, String>emptyMap();
            mp.setDataSource(this, Uri.parse(effectiveUrl), mpHeaders);
            mp.setOnVideoSizeChangedListener(new MediaPlayer.OnVideoSizeChangedListener() {
                @Override
                public void onVideoSizeChanged(MediaPlayer player, int width, int height) {
                    if (gen != playGeneration) return;
                    videoWidth = width;
                    videoHeight = height;
                    applyAspectRatio();
                    refreshInfoCardContent();
                }
            });
            mp.setOnInfoListener(new MediaPlayer.OnInfoListener() {
                @Override
                public boolean onInfo(MediaPlayer mp, int what, int extra) {
                    if (gen != playGeneration) return false;
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                        cancelPrepareWatchdog();
                        hideLoadingIndicator();
                    } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                        showLoadingMessage("缓冲中…", false);
                    } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                        hideLoadingIndicator();
                    }
                    return false;
                }
            });
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer player) {
                    if (gen != playGeneration) return;
                    cancelPrepareWatchdog();
                    hideLoadingIndicator();
                    player.start();
                    applyAspectRatio();
                }
            });
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer player) {
                    if (gen != playGeneration || isFinishing() || !surfaceReady) return;
                    // 直播流异常 EOF 断流：先自动重连一次，再次断流再切换备用线路
                    if (completionRetryCount < 1) {
                        completionRetryCount++;
                        showLoadingMessage("直播流中断，正在自动重连…", false);
                        startMediaPlayer(gen, entry, ch, targetUrl, headers, redirectResolved);
                    } else {
                        fallbackToNextSourceOrFail(entry, "STREAM_EOF");
                    }
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer player, int what, int extra) {
                    if (gen != playGeneration) return true;
                    cancelPrepareWatchdog();
                    String errCode = "MediaPlayer(" + what + ", " + extra + ")";
                    if (!redirectResolved && ch.url != null
                        && (ch.url.startsWith("http://") || ch.url.startsWith("https://"))) {
                        resolveAndStartMediaPlayer(gen, entry, ch, headers, false, errCode);
                        return true;
                    }
                    fallbackToNextSourceOrFail(entry, errCode);
                    return true;
                }
            });
            mp.prepareAsync();
            mediaPlayer = mp;
            schedulePrepareWatchdog(gen, entry);
        } catch (Exception e) {
            releaseMediaPlayerAsync(mp);
            String code = e.getClass().getSimpleName();
            if (!redirectResolved && ch.url != null
                && (ch.url.startsWith("http://") || ch.url.startsWith("https://"))) {
                resolveAndStartMediaPlayer(gen, entry, ch, headers, false, code);
            } else {
                fallbackToNextSourceOrFail(entry, code);
            }
        }
    }

    private int effectiveAspectMode() {
        LegacyChannelGroup.Entry ce = currentEntry();
        if (ce != null && !ce.title.isEmpty()) {
            int override = LegacyPrefs.getChannelAspectMode(this, ce.title);
            if (override >= 0) return override;
        }
        return aspectMode;
    }

    private void applyAspectRatio() {
        if (rootContainer == null || surfaceView == null) return;
        int cw = rootContainer.getWidth();
        int ch = rootContainer.getHeight();
        if (cw <= 0 || ch <= 0) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            cw = dm.widthPixels;
            ch = dm.heightPixels;
        }
        if (cw <= 0 || ch <= 0) return;

        int[] dims = LegacyAspectMath.computeDimensions(effectiveAspectMode(), cw, ch, videoWidth, videoHeight);
        FrameLayout.LayoutParams lp = (dims[0] == cw && dims[1] == ch)
            ? new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
            : new FrameLayout.LayoutParams(dims[0], dims[1], Gravity.CENTER);
        surfaceView.setLayoutParams(lp);
    }

    private void releasePlayer() {
        cancelPrepareWatchdog();
        MediaPlayer old = mediaPlayer;
        mediaPlayer = null;
        if (old != null) {
            try { old.setOnPreparedListener(null); } catch (Exception ignored) {}
            try { old.setOnErrorListener(null); } catch (Exception ignored) {}
            try { old.setOnCompletionListener(null); } catch (Exception ignored) {}
            try { old.setOnInfoListener(null); } catch (Exception ignored) {}
            try { old.setOnVideoSizeChangedListener(null); } catch (Exception ignored) {}
            try { old.setDisplay(null); } catch (Exception ignored) {}
            releaseMediaPlayerAsync(old);
        }
    }

    private void releaseMediaPlayerAsync(final MediaPlayer mp) {
        if (mp == null) return;
        try {
            playerReleaseExecutor.execute(new Runnable() {
                @Override
                public void run() {
                    try { mp.stop(); } catch (Exception ignored) {}
                    try { mp.release(); } catch (Exception ignored) {}
                }
            });
        } catch (Exception ignored) {
            try { mp.release(); } catch (Exception ignored2) {}
        }
    }

    private void updateClockHud() {
        if (clockHud == null) return;
        boolean hiddenByOverlay = overlayState == OVERLAY_SETTINGS
            || overlayState == OVERLAY_SEARCH
            || overlayState == OVERLAY_RECENT;
        if (!showClock || hiddenByOverlay) {
            clockHud.setVisibility(View.GONE);
            return;
        }
        clockHud.setText(clockFormat.format(new Date()));
        clockHud.setVisibility(View.VISIBLE);
    }

    private void addCompactBadge(String text) {
        TextView badge = new TextView(this);
        badge.setText(text);
        badge.setTextColor(Color.parseColor("#EAF0FA"));
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f));
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setPadding(dp(7), dp(2), dp(7), dp(2));
        badge.setBackground(LegacyUiTokens.pillPanel(this, LegacyUiTokens.BADGE_BG, 4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.leftMargin = dp(6);
        infoBadgesRow.addView(badge, lp);
    }

    private void refreshInfoCardContent() {
        LegacyChannelGroup.Entry entry = currentEntry();
        if (entry == null || infoCard == null) return;

        infoMonogramView.setText(monogramFor(entry.title));
        logoLoader.load(infoLogoView, entry.logo, infoMonogramView, entry.title);

        infoTitleView.setText(entry.number + ". " + entry.title);
        infoGroupView.setText(entry.group);

        infoBadgesRow.removeAllViews();
        if (favorites != null && favorites.contains(entry.title)) {
            addCompactBadge("★ 收藏");
        }
        if (videoHeight > 0 && videoWidth >= 160) {
            if (videoHeight >= 2000) addCompactBadge("4K");
            else if (videoHeight >= 1000) addCompactBadge("1080P");
            else if (videoHeight >= 700) addCompactBadge("720P");
        }
        if (entry.sources.size() > 1) {
            addCompactBadge("源 " + (currentSourceIndex + 1) + "/" + entry.sources.size());
        }

        long now = epgNowMs();
        LegacyEpgStore.NowNext nn = epgStore.lookup(entry.tvgId, entry.tvgName, entry.title, now);
        if (nn != null && nn.current != null) {
            infoCurProgramView.setText(nn.current.title);
            infoCurProgramView.setTextColor(Color.parseColor("#E4EAF4"));
            infoCurTimeView.setText(LegacyEpgStore.formatTimeRange(nn.current));
            long span = Math.max(1L, nn.current.stopMs - nn.current.startMs);
            final float progress = Math.max(0f, Math.min(1f, (float) (now - nn.current.startMs) / span));
            infoProgressTrack.setVisibility(View.VISIBLE);
            infoProgressTrack.post(new Runnable() {
                @Override
                public void run() {
                    int w = infoProgressTrack.getWidth();
                    if (w > 0) {
                        ViewGroup.LayoutParams lp = infoProgressFill.getLayoutParams();
                        lp.width = Math.max(2, Math.round(w * progress));
                        infoProgressFill.setLayoutParams(lp);
                    }
                }
            });
        } else {
            infoCurProgramView.setText("暂无节目单");
            infoCurProgramView.setTextColor(LegacyUiTokens.TEXT_MUTED);
            infoCurTimeView.setText("");
            infoProgressTrack.setVisibility(View.INVISIBLE);
        }

        if (nn != null && nn.next != null) {
            infoNextCol.setVisibility(View.VISIBLE);
            infoNextLabelView.setText("接下来 · " + epgStartFormat.format(new Date(nn.next.startMs)));
            infoNextProgramView.setText(nn.next.title);
        } else {
            infoNextCol.setVisibility(View.GONE);
        }
    }

    private void showInfoCard(boolean manual) {
        handler.removeCallbacks(hideInfoTask);
        infoCardManual = manual;
        if (!manual) {
            infoCardConsoleActive = false;
        }
        infoCard.setBackgroundColor(manual ? LegacyUiTokens.SURFACE_BANNER_MANUAL : LegacyUiTokens.SURFACE_BANNER_ZAP);
        refreshInfoCardContent();
        updateInfoConsoleVisibility();
        infoCard.setVisibility(View.VISIBLE);
        long delayMs = (manual || infoCardConsoleActive) ? (infoTimeoutSec * 1000L) : Math.min(4000L, infoTimeoutSec * 1000L);
        handler.postDelayed(hideInfoTask, delayMs);
    }

    private void openInfoCardFromOk() {
        boolean visible = infoCard != null && infoCard.getVisibility() == View.VISIBLE;
        if (visible && infoCardConsoleActive) {
            resetInfoCardHideTimer();
            return;
        }
        if (visible && infoCardManual) {
            expandInfoConsole(0);
            return;
        }
        showInfoCard(true);
        if (infoOkDirectMode) {
            expandInfoConsole(0);
        }
    }

    private void expandInfoConsole(int focusIdx) {
        if (infoCard == null) return;
        infoCardManual = true;
        infoCardConsoleActive = true;
        infoCard.setBackgroundColor(LegacyUiTokens.SURFACE_BANNER_MANUAL);
        refreshInfoCardContent();
        rebuildInfoConsole();
        updateInfoConsoleVisibility();
        infoCard.setVisibility(View.VISIBLE);
        if (!infoConsoleFocusItems.isEmpty()) {
            infoConsoleFocusIndex = Math.max(0, Math.min(focusIdx, infoConsoleFocusItems.size() - 1));
            View target = infoConsoleFocusItems.get(infoConsoleFocusIndex);
            target.requestFocus();
        }
        resetInfoCardHideTimer();
    }

    private void collapseInfoConsole() {
        infoCardConsoleActive = false;
        updateInfoConsoleVisibility();
        resetInfoCardHideTimer();
    }

    private void hideInfoCard() {
        handler.removeCallbacks(hideInfoTask);
        infoCardManual = false;
        infoCardConsoleActive = false;
        updateInfoConsoleVisibility();
        if (infoCard != null) infoCard.setVisibility(View.GONE);
    }

    private void resetInfoCardHideTimer() {
        handler.removeCallbacks(hideInfoTask);
        long delayMs = (infoCardManual || infoCardConsoleActive) ? (infoTimeoutSec * 1000L) : Math.min(4000L, infoTimeoutSec * 1000L);
        handler.postDelayed(hideInfoTask, delayMs);
    }

    private void updateInfoConsoleVisibility() {
        if (infoPeekCue != null) {
            infoPeekCue.setVisibility((infoCardManual && !infoCardConsoleActive) ? View.VISIBLE : View.GONE);
        }
        if (infoConsoleDivider != null) {
            infoConsoleDivider.setVisibility(infoCardConsoleActive ? View.VISIBLE : View.GONE);
        }
        if (infoConsoleRow != null) {
            infoConsoleRow.setVisibility(infoCardConsoleActive ? View.VISIBLE : View.GONE);
        }
    }

    private void rebuildInfoConsole() {
        if (infoRecentCardsRow == null || infoQuickActionsRow == null) return;
        infoRecentCardsRow.removeAllViews();
        infoQuickActionsRow.removeAllViews();
        infoConsoleFocusItems.clear();

        int maxRecent = 5;

        List<String> recentTitles = LegacyPrefs.getRecentTitles(this);
        LegacyChannelGroup.Entry curEntry = currentEntry();
        String curTitle = curEntry == null ? "" : curEntry.title;
        int addedRecent = 0;
        for (String t : recentTitles) {
            if (addedRecent >= maxRecent) break;
            if (t.equals(curTitle)) continue;
            final int entryIdx = LegacyChannelGroup.findEntryIndexByTitle(allEntries, t);
            if (entryIdx < 0) continue;
            final LegacyChannelGroup.Entry rEntry = allEntries.get(entryIdx);
            View card = makeInfoRecentCard(rEntry, entryIdx);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(64), 1f);
            if (addedRecent < maxRecent - 1) lp.rightMargin = dp(6);
            infoRecentCardsRow.addView(card, lp);
            infoConsoleFocusItems.add(card);
            addedRecent++;
        }
        for (int i = addedRecent; i < maxRecent; i++) {
            View spacer = new View(this);
            LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, dp(64), 1f);
            if (i < maxRecent - 1) spLp.rightMargin = dp(6);
            infoRecentCardsRow.addView(spacer, spLp);
        }
        if (infoRecentContainer != null) {
            infoRecentContainer.setVisibility(addedRecent > 0 ? View.VISIBLE : View.INVISIBLE);
        }

        // 快捷控制条（严格对齐主线 InfoCardQuickAction 顺序；Android 4 不兼容项已安全跳过）
        infoQuickActionsRow.addView(makeInfoQuickTile("搜台", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideInfoCard();
                openSearchModal();
            }
        }), makeQuickTileLp());

        boolean isFav = curEntry != null && favorites != null && favorites.contains(curEntry.title);
        infoQuickActionsRow.addView(makeInfoQuickTile(isFav ? "已收藏" : "收藏", isFav, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegacyChannelGroup.Entry ce = currentEntry();
                if (ce == null) return;
                boolean nowFav = LegacyPrefs.toggleFavorite(LegacyPlayerActivity.this, ce.title);
                rebuildModelKeepingCurrent();
                refreshInfoCardContent();
                expandInfoConsole(Math.max(0, infoConsoleFocusIndex));
                Toast.makeText(LegacyPlayerActivity.this, nowFav ? "已收藏：" + ce.title : "已取消收藏", Toast.LENGTH_SHORT).show();
            }
        }), makeQuickTileLp());

        String srcLabel = (curEntry != null && curEntry.sources.size() > 1)
            ? ("源 " + (currentSourceIndex + 1) + "/" + curEntry.sources.size())
            : "换源";
        LinearLayout.LayoutParams srcTileLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        srcTileLp.rightMargin = dp(6);
        View srcTile = makeInfoQuickTile(srcLabel, curEntry != null && curEntry.sources.size() > 1, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegacyChannelGroup.Entry ce = currentEntry();
                if (ce == null || ce.sources.size() <= 1) {
                    Toast.makeText(LegacyPlayerActivity.this, "当前频道暂无其他备用源", Toast.LENGTH_SHORT).show();
                    return;
                }
                int nextSrc = (currentSourceIndex + 1) % ce.sources.size();
                playChannel(currentEntryIndex, nextSrc);
                expandInfoConsole(Math.max(0, infoConsoleFocusIndex));
            }
        });
        srcTile.setMinimumWidth(dp(50));
        infoQuickActionsRow.addView(srcTile, srcTileLp);

        final int curChOverride = (curEntry != null && !curEntry.title.isEmpty())
            ? LegacyPrefs.getChannelAspectMode(this, curEntry.title)
            : -1;
        final int effectiveAspect = curChOverride >= 0 ? curChOverride : aspectMode;
        infoQuickActionsRow.addView(makeInfoQuickTile(LegacyPrefs.aspectLabel(effectiveAspect), curChOverride >= 0, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LegacyChannelGroup.Entry ce = currentEntry();
                int next = (effectiveAspectMode() + 1) % 4;
                if (ce != null && !ce.title.isEmpty()) {
                    LegacyPrefs.setChannelAspectMode(LegacyPlayerActivity.this, ce.title, next == aspectMode ? -1 : next);
                    Toast.makeText(
                        LegacyPlayerActivity.this,
                        next == aspectMode
                            ? ("本台画面比例：跟随全局默认（" + LegacyPrefs.aspectLabel(next) + "）")
                            : ("本台画面比例：" + LegacyPrefs.aspectLabel(next)),
                        Toast.LENGTH_SHORT
                    ).show();
                } else {
                    aspectMode = next;
                    LegacyPrefs.setAspectMode(LegacyPlayerActivity.this, aspectMode);
                }
                applyAspectRatio();
                expandInfoConsole(Math.max(0, infoConsoleFocusIndex));
            }
        }), makeQuickTileLp());

        infoQuickActionsRow.addView(makeInfoQuickTile("设置", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideInfoCard();
                openSettingsDrawer();
            }
        }), new LinearLayout.LayoutParams(dp(50), dp(46)));

        for (int i = 0; i < infoQuickActionsRow.getChildCount(); i++) {
            infoConsoleFocusItems.add(infoQuickActionsRow.getChildAt(i));
        }
    }

    private LinearLayout.LayoutParams makeQuickTileLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(50), dp(46));
        lp.rightMargin = dp(6);
        return lp;
    }

    private View makeInfoRecentCard(final LegacyChannelGroup.Entry entry, final int entryIdx) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(4), dp(2), dp(4), dp(2));
        card.setFocusable(true);
        card.setClickable(true);
        card.setBackground(LegacyUiTokens.focusButtonBg(
            this,
            Color.parseColor("#14FFFFFF"),
            Color.parseColor("#334157")
        ));

        FrameLayout slot = new FrameLayout(this);
        TextView mono = new TextView(this);
        mono.setText(monogramFor(entry.title));
        mono.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        mono.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        mono.setTypeface(Typeface.DEFAULT_BOLD);
        mono.setGravity(Gravity.CENTER);
        slot.addView(mono, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ImageView logo = new ImageView(this);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        slot.addView(logo, new FrameLayout.LayoutParams(dp(72), dp(36), Gravity.CENTER));
        logoLoader.load(logo, entry.logo, mono, entry.title);

        card.addView(slot, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));

        TextView name = new TextView(this);
        name.setText(entry.title);
        name.setTextColor(Color.parseColor("#D0D9E8"));
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        name.setGravity(Gravity.CENTER);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.topMargin = dp(2);
        card.addView(name, nLp);

        card.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideInfoCard();
                playChannel(entryIdx, 0);
            }
        });
        return card;
    }

    private View makeInfoQuickTile(String label, boolean active, View.OnClickListener onClick) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(3), dp(4), dp(3), dp(4));
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setBackground(LegacyUiTokens.focusButtonBg(
            this,
            active ? Color.parseColor("#2B5C98FF") : Color.parseColor("#14FFFFFF"),
            active ? LegacyUiTokens.ACCENT_PLAYING : Color.parseColor("#334157")
        ));
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(active ? LegacyUiTokens.BRAND_LITE_BLUE : LegacyUiTokens.TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(tv);
        tile.setOnClickListener(onClick);
        return tile;
    }

    private List<LegacyChannelGroup.Entry> currentTabEntries() {
        if (groupTabs.isEmpty()) return allEntries;
        int safe = Math.max(0, Math.min(selectedTabIndex, groupTabs.size() - 1));
        return groupTabs.get(safe).entries;
    }

    private void updateChannelsHeader() {
        if (groupTabs.isEmpty()) return;
        int safeTab = Math.max(0, Math.min(selectedTabIndex, groupTabs.size() - 1));
        LegacyChannelGroup.Tab tab = groupTabs.get(safeTab);
        channelsHeaderTitle.setText(tab.title);
        int total = tab.entries.size();
        int cur = total > 0 ? (Math.max(0, Math.min(hoveredChannelPos, total - 1)) + 1) : 0;
        channelsHeaderCount.setText(cur + "/" + total);
    }

    private void updateProgramsForPosition(int chPos) {
        List<LegacyChannelGroup.Entry> list = currentTabEntries();
        if (chPos < 0 || chPos >= list.size()) {
            focusedChannelPrograms = Collections.emptyList();
            programsChannelTitleView.setText("");
            programsSubtitleView.setText("");
            programsEmptyView.setVisibility(View.VISIBLE);
            epgListView.setVisibility(View.GONE);
            epgAdapter.notifyDataSetChanged();
            return;
        }
        LegacyChannelGroup.Entry entry = list.get(chPos);
        programsChannelTitleView.setText(entry.title);
        List<LegacyEpgStore.Program> progs = epgStore.programsFor(entry.tvgId, entry.tvgName, entry.title);
        focusedChannelPrograms = progs;
        if (progs.isEmpty()) {
            programsSubtitleView.setText("节目单");
            programsEmptyView.setVisibility(View.VISIBLE);
            epgListView.setVisibility(View.GONE);
            epgAdapter.notifyDataSetChanged();
        } else {
            programsSubtitleView.setText("节目单 · " + progs.size() + " 档");
            programsEmptyView.setVisibility(View.GONE);
            epgListView.setVisibility(View.VISIBLE);
            epgAdapter.notifyDataSetChanged();
            long now = epgNowMs();
            int curPos = 0;
            for (int i = 0; i < progs.size(); i++) {
                LegacyEpgStore.Program p = progs.get(i);
                if (p.startMs <= now && p.stopMs > now) {
                    curPos = i;
                    break;
                }
            }
            epgListView.setSelection(curPos);
        }
    }

    private void expandGroupsHidePrograms() {
        activeColumn = COL_GROUPS;
        groupsPane.setVisibility(View.VISIBLE);
        programsPane.setVisibility(View.GONE);
        groupListView.setSelection(selectedTabIndex);
        groupListView.requestFocus();
    }

    private void collapseGroupsShowPrograms() {
        activeColumn = COL_CHANNELS;
        groupsPane.setVisibility(View.GONE);
        programsPane.setVisibility(View.VISIBLE);
        updateChannelsHeader();
        updateProgramsForPosition(hoveredChannelPos);
        channelListView.requestFocus();
    }

    private void refreshAdapters() {
        if (groupAdapter != null) groupAdapter.notifyDataSetChanged();
        if (channelAdapter != null) channelAdapter.notifyDataSetChanged();
    }

    private void openChannelDrawer(boolean autoLocateCurrent) {
        closeOverlays();
        rebuildModelKeepingCurrent();
        overlayState = OVERLAY_CHANNELS;
        activeColumn = COL_CHANNELS;
        groupsPane.setVisibility(View.GONE);
        programsPane.setVisibility(View.VISIBLE);

        int chPos = 0;
        LegacyChannelGroup.Entry current = currentEntry();
        if (autoLocateCurrent && current != null && !groupTabs.isEmpty()) {
            int tabPos = Math.max(0, Math.min(selectedTabIndex, groupTabs.size() - 1));
            chPos = groupTabs.get(tabPos).entries.indexOf(current);
            if (chPos < 0) {
                for (int i = 0; i < groupTabs.size(); i++) {
                    if (groupTabs.get(i).type == LegacyChannelGroup.TAB_RECENT) continue;
                    int idx = groupTabs.get(i).entries.indexOf(current);
                    if (idx >= 0) {
                        selectedTabIndex = i;
                        chPos = idx;
                        break;
                    }
                }
            }
        }
        hoveredChannelPos = Math.max(0, chPos);
        refreshAdapters();
        updateChannelsHeader();
        channelListView.setSelection(hoveredChannelPos);
        updateProgramsForPosition(hoveredChannelPos);
        channelDrawer.setVisibility(View.VISIBLE);
        channelListView.requestFocus();
    }

    private void openSettingsDrawer() {
        closeOverlays();
        overlayState = OVERLAY_SETTINGS;
        updateClockHud();
        settingsPage = PAGE_ROOT;
        rebuildSettingsRows();
        settingsDrawer.setVisibility(View.VISIBLE);
        settingsListView.setSelection(Math.max(0, Math.min(settingsRootFocus, settingsRows.size() - 1)));
        settingsListView.requestFocus();
    }

    private void openSearchModal() {
        closeOverlays();
        overlayState = OVERLAY_SEARCH;
        updateClockHud();
        searchInput.setText("");
        updateSearchResults("");
        searchModalOverlay.setVisibility(View.VISIBLE);
        if (firstSearchKeyView != null) {
            firstSearchKeyView.requestFocus();
        } else {
            searchInput.requestFocus();
        }
    }

    private void openRecentModal() {
        closeOverlays();
        rebuildModelKeepingCurrent();
        overlayState = OVERLAY_RECENT;
        updateClockHud();
        List<LegacyChannelGroup.Entry> items = new ArrayList<LegacyChannelGroup.Entry>();
        List<String> titles = LegacyPrefs.getRecentTitles(this);
        for (String t : titles) {
            int idx = LegacyChannelGroup.findEntryIndexByTitle(allEntries, t);
            if (idx >= 0) items.add(allEntries.get(idx));
        }
        recentModalItems = items;
        recentAdapter.notifyDataSetChanged();
        recentModalOverlay.setVisibility(View.VISIBLE);
        if (items.isEmpty()) {
            recentListView.setVisibility(View.GONE);
            recentEmptyView.setVisibility(View.VISIBLE);
            if (recentClearBtn != null) recentClearBtn.requestFocus();
        } else {
            recentEmptyView.setVisibility(View.GONE);
            recentListView.setVisibility(View.VISIBLE);
            recentListView.setSelection(0);
            recentListView.requestFocus();
        }
    }

    private void updateSearchResults(String query) {
        String q = query == null ? "" : query.trim();
        searchResults = LegacyChannelGroup.search(allEntries, q);
        boolean active = !q.isEmpty();
        if (searchIconView != null) {
            searchIconView.setImageDrawable(makeSearchMagnifierDrawable(
                active ? LegacyUiTokens.BRAND_LITE_BLUE : LegacyUiTokens.TEXT_MUTED
            ));
        }
        if (searchUnderlineView != null) {
            searchUnderlineView.setBackgroundColor(
                active ? LegacyUiTokens.BRAND_LITE_BLUE : Color.parseColor("#24FFFFFF")
            );
        }
        if (searchCountView != null) {
            searchCountView.setText(q.isEmpty()
                ? (allEntries.size() + " 台")
                : (searchResults.size() + " 个结果"));
        }
        if (searchHeaderView != null) {
            searchHeaderView.setText(q.isEmpty()
                ? ("全部频道 · " + allEntries.size())
                : ("匹配结果 · " + searchResults.size()));
        }
        boolean empty = searchResults.isEmpty();
        if (searchEmptyView != null) {
            searchEmptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        }
        if (searchListView != null) {
            searchListView.setVisibility(empty ? View.GONE : View.VISIBLE);
        }
        searchAdapter.notifyDataSetChanged();
    }

    private void closeOverlays() {
        overlayState = OVERLAY_NONE;
        if (channelDrawer != null) channelDrawer.setVisibility(View.GONE);
        if (settingsDrawer != null) settingsDrawer.setVisibility(View.GONE);
        if (searchModalOverlay != null) searchModalOverlay.setVisibility(View.GONE);
        if (recentModalOverlay != null) recentModalOverlay.setVisibility(View.GONE);
        hideInfoCard();
        stopInlineLanServer();
        hideSoftKeyboard();
        updateClockHud();
    }

    private void applyGlobalUserAgent(String ua) {
        String normalized = LegacyHeaders.normalizeUserAgent(ua);
        LegacyPrefs.setGlobalUserAgent(this, normalized);
        globalUserAgent = normalized;
        rebuildSettingsRows();
        Toast.makeText(
            this,
            normalized.isEmpty() ? "已恢复自动 User-Agent" : ("已设置 User-Agent：" + normalized),
            Toast.LENGTH_SHORT
        ).show();
    }

    private void openSourceInlineInDrawer() {
        String savedUrl = LegacyPrefs.getLiveUrl(this);
        sourceUrlInput.setText(savedUrl.startsWith("local://") ? "" : savedUrl);
        sourceEpgInput.setText(LegacyPrefs.getEpgUrl(this));
        sourceEditorStatus.setText("");
        sourceUrlInput.requestFocus();
    }

    private void submitManualSourceFromDrawer() {
        if (savingManualSource) return;
        final String url = sourceUrlInput.getText().toString().trim();
        final String epgInputUrl = sourceEpgInput.getText().toString().trim();
        if (url.isEmpty()) {
            if (!epgInputUrl.isEmpty() && LegacyPrefs.readPlaylist(this) != null) {
                LegacyPrefs.setEpgUrl(this, epgInputUrl);
                sourceEditorStatus.setText("已保存 EPG 地址，正在刷新节目单…");
                refreshEpgFromNetwork(true);
                stepBackSettings();
                return;
            }
            sourceEditorStatus.setText("请输入有效的直播源 URL");
            return;
        }
        savingManualSource = true;
        sourceSaveBtn.setEnabled(false);
        sourceEditorStatus.setText("正在校验并拉取直播源…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    OkHttpClient client = LegacyHttpClient.get();
                    String ua = LegacyHeaders.sanitizeHeaderValue(LegacyHeaders.normalizeUserAgent(globalUserAgent));
                    Request.Builder reqBuilder = new Request.Builder()
                        .url(url)
                        .header("User-Agent", ua.isEmpty() ? LegacyHeaders.DEFAULT_USER_AGENT : ua);
                    Map<String, String> globalHeaders = LegacyHeaders.parseCustomHeaders(globalCustomHeaders);
                    for (Map.Entry<String, String> h : globalHeaders.entrySet()) {
                        String hk = LegacyHeaders.sanitizeHeaderName(h.getKey());
                        String hv = LegacyHeaders.sanitizeHeaderValue(h.getValue());
                        if (!hk.isEmpty() && !hv.isEmpty() && !"User-Agent".equalsIgnoreCase(hk)) {
                            reqBuilder.header(hk, hv);
                        }
                    }
                    final String body;
                    Response resp = client.newCall(reqBuilder.build()).execute();
                    try {
                        if (!resp.isSuccessful() || resp.body() == null) {
                            throw new RuntimeException("HTTP " + resp.code());
                        }
                        body = resp.body().string();
                    } finally {
                        resp.close();
                    }
                    final List<LegacyChannel> parsed = LegacyM3uParser.parse(body);
                    if (parsed.isEmpty()) {
                        throw new RuntimeException("未识别到有效频道");
                    }
                    String resolvedEpg = epgInputUrl;
                    if (resolvedEpg.isEmpty()) {
                        resolvedEpg = LegacyM3uParser.extractEpgUrl(body);
                    }
                    LegacySource saved = LegacyPrefs.upsertSource(
                        LegacyPlayerActivity.this,
                        "",
                        "",
                        url,
                        resolvedEpg,
                        true
                    );
                    if (saved != null) {
                        LegacyPrefs.writeSourcePlaylist(LegacyPlayerActivity.this, saved, body);
                    } else {
                        LegacyPrefs.writePlaylist(LegacyPlayerActivity.this, body);
                    }
                    LegacyPrefs.setLastIndex(LegacyPlayerActivity.this, 0);
                    LegacyPrefs.setLastTitle(LegacyPlayerActivity.this, parsed.get(0).title);
                    final String finalEpg = resolvedEpg;
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            savingManualSource = false;
                            sourceSaveBtn.setEnabled(true);
                            reloadPlaylistModel();
                            playChannel(0, 0);
                            closeOverlays();
                            Toast.makeText(
                                LegacyPlayerActivity.this,
                                "已加载 " + allEntries.size() + " 个频道",
                                Toast.LENGTH_SHORT
                            ).show();
                            if (!finalEpg.isEmpty()) refreshEpgFromNetwork(false);
                        }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            savingManualSource = false;
                            sourceSaveBtn.setEnabled(true);
                            String msg = e.getMessage() == null ? "网络异常" : e.getMessage();
                            sourceEditorStatus.setText("加载失败：" + msg);
                        }
                    });
                }
            }
        }).start();
    }

    private void openHeadersInlineInDrawer() {
        headerUaInput.setText(globalUserAgent);
        headerCustomInput.setText(globalCustomHeaders);
        headerCustomInput.requestFocus();
    }

    private void saveHeadersFromDrawer() {
        String ua = LegacyHeaders.normalizeUserAgent(headerUaInput.getText().toString());
        String rawHeaders = headerCustomInput.getText().toString();
        String normalized = LegacyHeaders.formatCustomHeaders(LegacyHeaders.parseCustomHeaders(rawHeaders));
        LegacyPrefs.setGlobalUserAgent(this, ua);
        LegacyPrefs.setGlobalCustomHeaders(this, normalized);
        globalUserAgent = ua;
        globalCustomHeaders = normalized;
        int count = LegacyHeaders.parseCustomHeaders(normalized).size();
        stepBackSettings();
        Toast.makeText(
            this,
            "已保存 Header（" + count + " 条，切台生效）",
            Toast.LENGTH_SHORT
        ).show();
    }

    private void openQrInlineInDrawer() {
        qrLanUrlView.setText("正在启动局域网服务…");
        qrCodeImageView.setImageDrawable(null);
        if (qrBackBtn != null) qrBackBtn.requestFocus();

        final LegacyLanServer server = new LegacyLanServer(
            this,
            new LegacyLanServer.Listener() {
                @Override
                public void onSourceUrlPushed(final String url) {
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            LegacySource active = LegacyPrefs.getActiveSource(LegacyPlayerActivity.this);
                            String cached = active != null ? LegacyPrefs.readSourcePlaylist(LegacyPlayerActivity.this, active) : null;
                            if (cached != null && !cached.trim().isEmpty() && !LegacyM3uParser.parse(cached).isEmpty()) {
                                LegacyPrefs.setLastIndex(LegacyPlayerActivity.this, 0);
                                reloadPlaylistModel();
                                refreshAdapters();
                                if (!allEntries.isEmpty()) playChannel(0, 0);
                                Toast.makeText(
                                    LegacyPlayerActivity.this,
                                    "已切换至：" + (active != null ? active.name : url),
                                    Toast.LENGTH_SHORT
                                ).show();
                                refreshEpgFromNetwork(false);
                            } else {
                                refreshPlaylistFromNetwork();
                            }
                        }
                    }, 200L);
                }

                @Override
                public void onPlaylistUploaded(final int channelCount) {
                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            reloadPlaylistModel();
                            refreshAdapters();
                            if (!allEntries.isEmpty()) playChannel(0, 0);
                            Toast.makeText(
                                LegacyPlayerActivity.this,
                                "已扫码接收 " + channelCount + " 个频道并开播",
                                Toast.LENGTH_SHORT
                            ).show();
                        }
                    }, 200L);
                }
            },
            new LegacyLanServer.HeaderListener() {
                @Override
                public void onHeadersUpdated() {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            globalUserAgent = LegacyPrefs.getGlobalUserAgent(LegacyPlayerActivity.this);
                            globalCustomHeaders = LegacyPrefs.getGlobalCustomHeaders(LegacyPlayerActivity.this);
                            if (overlayState == OVERLAY_SETTINGS) rebuildSettingsRows();
                            Toast.makeText(LegacyPlayerActivity.this, "已同步手机端 Header 设置", Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            }
        );
        synchronized (inlineLanLock) {
            inlineLanServer = server;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String url = server.start();
                    boolean stillActive;
                    synchronized (inlineLanLock) {
                        stillActive = (inlineLanServer == server);
                    }
                    if (!stillActive) {
                        server.stop();
                        return;
                    }
                    final Bitmap bmp = LegacyQr.generate(url, 240);
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing() && overlayState == OVERLAY_SETTINGS && settingsPage == PAGE_WEB_QR) {
                                qrLanUrlView.setText(url);
                                if (bmp != null) qrCodeImageView.setImageBitmap(bmp);
                            }
                        }
                    });
                } catch (Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing() && overlayState == OVERLAY_SETTINGS && settingsPage == PAGE_WEB_QR) {
                                qrLanUrlView.setText("局域网服务启动失败");
                            }
                        }
                    });
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void stopInlineLanServer() {
        LegacyLanServer toStop;
        synchronized (inlineLanLock) {
            toStop = inlineLanServer;
            inlineLanServer = null;
        }
        if (toStop != null) {
            try {
                toStop.stop();
            } catch (Exception ignored) {
            }
        }
    }

    private void clearDigitOsd() {
        handler.removeCallbacks(digitTimeoutTask);
        digitBuffer.setLength(0);
        digitMatches = Collections.emptyList();
        digitSelectedMatch = 0;
        if (digitMatchList != null) digitMatchList.removeAllViews();
        if (digitOsdBox != null) digitOsdBox.setVisibility(View.GONE);
    }

    private void updateDigitOsd() {
        String digits = digitBuffer.toString();
        if (digits.isEmpty()) {
            clearDigitOsd();
            return;
        }
        digitBanner.setText(digits);
        digitMatches = LegacyChannelGroup.matchDigits(allEntries, digits, 5);
        digitSelectedMatch = 0;
        renderDigitMatches();
        digitOsdBox.setVisibility(View.VISIBLE);
        handler.removeCallbacks(digitTimeoutTask);
        handler.postDelayed(digitTimeoutTask, 3000L);
    }

    private void renderDigitMatches() {
        if (digitMatchList == null) return;
        digitMatchList.removeAllViews();
        for (int i = 0; i < digitMatches.size(); i++) {
            final LegacyChannelGroup.Entry match = digitMatches.get(i);
            final boolean sel = (i == digitSelectedMatch);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(8), dp(5), dp(8), dp(5));
            if (sel) {
                row.setBackground(LegacyUiTokens.roundedCard(this, LegacyUiTokens.FOCUS_SURFACE, Color.TRANSPARENT, 4));
            }
            TextView numTv = new TextView(this);
            numTv.setText(Integer.toString(match.number));
            numTv.setTextColor(LegacyUiTokens.BRAND_LITE_BLUE);
            numTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13));
            numTv.setTypeface(Typeface.DEFAULT_BOLD);
            numTv.setPadding(0, 0, dp(8), 0);
            row.addView(numTv);

            TextView nameTv = new TextView(this);
            nameTv.setText(match.title);
            nameTv.setTextColor(sel ? LegacyUiTokens.TEXT_PRIMARY : LegacyUiTokens.TEXT_SECONDARY);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13.5f));
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            digitMatchList.addView(row);
        }
    }

    private void commitNumericJump() {
        if (!digitMatches.isEmpty()) {
            int sel = Math.max(0, Math.min(digitSelectedMatch, digitMatches.size() - 1));
            int globalIdx = allEntries.indexOf(digitMatches.get(sel));
            clearDigitOsd();
            if (globalIdx >= 0) {
                playChannel(globalIdx, 0);
            }
            return;
        }
        int num;
        try {
            num = Integer.parseInt(digitBuffer.toString());
        } catch (NumberFormatException e) {
            num = -1;
        }
        clearDigitOsd();
        if (num >= 1 && num <= allEntries.size()) {
            playChannel(num - 1, 0);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            return super.dispatchKeyEvent(event);
        }
        int code = event.getKeyCode();

        if (code == KeyEvent.KEYCODE_SEARCH && overlayState == OVERLAY_NONE) {
            clearDigitOsd();
            openSearchModal();
            return true;
        }

        if (((code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9)
            || (code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9))
            && overlayState == OVERLAY_NONE) {
            int digit = (code >= KeyEvent.KEYCODE_NUMPAD_0 && code <= KeyEvent.KEYCODE_NUMPAD_9)
                ? (code - KeyEvent.KEYCODE_NUMPAD_0)
                : (code - KeyEvent.KEYCODE_0);
            if (digitBuffer.length() < 6) {
                digitBuffer.append(digit);
                updateDigitOsd();
            }
            return true;
        }

        if (overlayState == OVERLAY_NONE && digitOsdBox.getVisibility() == View.VISIBLE) {
            if (code == KeyEvent.KEYCODE_DPAD_UP && !digitMatches.isEmpty()) {
                digitSelectedMatch = (digitSelectedMatch - 1 + digitMatches.size()) % digitMatches.size();
                renderDigitMatches();
                handler.removeCallbacks(digitTimeoutTask);
                handler.postDelayed(digitTimeoutTask, 3000L);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && !digitMatches.isEmpty()) {
                digitSelectedMatch = (digitSelectedMatch + 1) % digitMatches.size();
                renderDigitMatches();
                handler.removeCallbacks(digitTimeoutTask);
                handler.postDelayed(digitTimeoutTask, 3000L);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                commitNumericJump();
                return true;
            }
        }

        if (code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_SETTINGS) {
            clearDigitOsd();
            if (overlayState == OVERLAY_SETTINGS) {
                closeOverlays();
            } else {
                openSettingsDrawer();
            }
            return true;
        }

        // 与主线 BackKeyPolicy 一致的分层返回裁决（忽略长按重复事件，防止轻按偏久误触发双按退出）
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.getRepeatCount() > 0) return true;
            if (digitBuffer.length() > 0) {
                clearDigitOsd();
                return true;
            }
            if (overlayState == OVERLAY_SEARCH
                || overlayState == OVERLAY_RECENT
                || overlayState == OVERLAY_CHANNELS) {
                closeOverlays();
                return true;
            }
            if (overlayState == OVERLAY_SETTINGS) {
                stepBackSettings();
                return true;
            }
            if (infoCard.getVisibility() == View.VISIBLE) {
                if (infoCardConsoleActive) {
                    collapseInfoConsole();
                } else {
                    hideInfoCard();
                }
                return true;
            }
            if (!doubleBackExit) {
                finish();
                return true;
            }
            long now = SystemClock.elapsedRealtime();
            if (now - lastBackMs <= 2000L) {
                finish();
            } else {
                lastBackMs = now;
                Toast.makeText(this, "再按一次退出应用", Toast.LENGTH_SHORT).show();
            }
            return true;
        }

        if (overlayState == OVERLAY_SEARCH) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && searchInput.hasFocus() && firstSearchKeyView != null) {
                firstSearchKeyView.requestFocus();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT && searchListView.hasFocus() && firstSearchKeyView != null) {
                firstSearchKeyView.requestFocus();
                return true;
            }
            if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
                String cur = searchInput.getText().toString();
                if (cur.length() < 24) {
                    searchInput.setText(cur + (code - KeyEvent.KEYCODE_0));
                    searchInput.setSelection(searchInput.getText().length());
                }
                return true;
            }
            if (code >= KeyEvent.KEYCODE_A && code <= KeyEvent.KEYCODE_Z) {
                char letter = (char) ('A' + (code - KeyEvent.KEYCODE_A));
                String cur = searchInput.getText().toString();
                if (cur.length() < 24) {
                    searchInput.setText(cur + letter);
                    searchInput.setSelection(searchInput.getText().length());
                }
                return true;
            }
            if (code == KeyEvent.KEYCODE_DEL) {
                String cur = searchInput.getText().toString();
                if (!cur.isEmpty()) {
                    searchInput.setText(cur.substring(0, cur.length() - 1));
                    searchInput.setSelection(searchInput.getText().length());
                }
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        if (overlayState == OVERLAY_RECENT) {
            return super.dispatchKeyEvent(event);
        }

        // 与主线 NativeChannelDrawerView 一致的渐进式列切换逻辑
        if (overlayState == OVERLAY_CHANNELS) {
            if (code == KeyEvent.KEYCODE_0 || code == KeyEvent.KEYCODE_NUMPAD_0) {
                LegacyChannelGroup.Entry playing = currentEntry();
                if (playing != null) {
                    List<LegacyChannelGroup.Entry> tabEntries = currentTabEntries();
                    int pos = tabEntries.indexOf(playing);
                    if (pos < 0) {
                        for (int i = 0; i < groupTabs.size(); i++) {
                            if (groupTabs.get(i).type == LegacyChannelGroup.TAB_ALL) {
                                selectedTabIndex = i;
                                pos = groupTabs.get(i).entries.indexOf(playing);
                                break;
                            }
                        }
                    }
                    if (pos >= 0) {
                        collapseGroupsShowPrograms();
                        hoveredChannelPos = pos;
                        groupAdapter.notifyDataSetChanged();
                        channelAdapter.notifyDataSetChanged();
                        channelListView.setSelection(pos);
                        channelListView.requestFocus();
                        updateChannelsHeader();
                        updateProgramsForPosition(pos);
                    }
                }
                return true;
            }
            if (activeColumn == COL_GROUPS) {
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    collapseGroupsShowPrograms();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    closeOverlays();
                    return true;
                }
            } else if (activeColumn == COL_CHANNELS) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    expandGroupsHidePrograms();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (!focusedChannelPrograms.isEmpty()) {
                        activeColumn = COL_PROGRAMS;
                        epgListView.requestFocus();
                    } else {
                        closeOverlays();
                    }
                    return true;
                }
            } else if (activeColumn == COL_PROGRAMS) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    activeColumn = COL_CHANNELS;
                    channelListView.requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    closeOverlays();
                    return true;
                }
            }
            return super.dispatchKeyEvent(event);
        }

        if (overlayState == OVERLAY_SETTINGS) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (getCurrentFocus() instanceof EditText) {
                    return super.dispatchKeyEvent(event);
                }
                stepBackSettings();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        // 底部信息卡 OK 主动控制台聚焦态（与主线 ChannelInfoBanner 1:1）
        if (infoCard.getVisibility() == View.VISIBLE && infoCardConsoleActive && !infoConsoleFocusItems.isEmpty()) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                infoConsoleFocusIndex = (infoConsoleFocusIndex - 1 + infoConsoleFocusItems.size()) % infoConsoleFocusItems.size();
                infoConsoleFocusItems.get(infoConsoleFocusIndex).requestFocus();
                resetInfoCardHideTimer();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                infoConsoleFocusIndex = (infoConsoleFocusIndex + 1) % infoConsoleFocusItems.size();
                infoConsoleFocusItems.get(infoConsoleFocusIndex).requestFocus();
                resetInfoCardHideTimer();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                infoConsoleFocusItems.get(infoConsoleFocusIndex).performClick();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                hideInfoCard();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                resetInfoCardHideTimer();
                return true;
            }
        }

        // 两段式第 1 段 IDLE：按 OK / ↓ 展开并聚焦底部控制台，按 ↑ 收起
        if (infoCard.getVisibility() == View.VISIBLE && infoCardManual && !infoCardConsoleActive) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN || code == KeyEvent.KEYCODE_DPAD_CENTER
                || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                expandInfoConsole(0);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                hideInfoCard();
                return true;
            }
        }

        if (code == KeyEvent.KEYCODE_CHANNEL_UP) {
            if (remoteChannelKeysEnabled) playChannel(currentEntryIndex - 1, 0);
            return true;
        }
        if (code == KeyEvent.KEYCODE_CHANNEL_DOWN) {
            if (remoteChannelKeysEnabled) playChannel(currentEntryIndex + 1, 0);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP) {
            if (remoteUpDown == LegacyPrefs.REMOTE_UPDOWN_DRAWER) {
                openChannelDrawer(true);
            } else {
                playChannel(currentEntryIndex - 1, 0);
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (remoteUpDown == LegacyPrefs.REMOTE_UPDOWN_DRAWER) {
                openChannelDrawer(true);
            } else {
                playChannel(currentEntryIndex + 1, 0);
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
            openChannelDrawer(true);
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (lastEntryIndex >= 0 && lastEntryIndex < allEntries.size() && lastEntryIndex != currentEntryIndex) {
                playChannel(lastEntryIndex, 0);
            } else {
                Toast.makeText(this, "暂无上一个观看频道", Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (remoteOk == LegacyPrefs.REMOTE_OK_DRAWER) {
                openChannelDrawer(true);
            } else {
                openInfoCardFromOk();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.removeCallbacks(clockTickTask);
        handler.post(clockTickTask);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(clockTickTask);
        stopInlineLanServer();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        stopInlineLanServer();
        LegacyRedirectResolver.cancelPending();
        LegacyStreamProxy.getInstance().stop();
        releasePlayer();
        playerReleaseExecutor.shutdown();
        if (logoLoader != null) logoLoader.shutdown();
    }

    private int dp(float dp) {
        return LegacyUiTokens.dp(this, dp);
    }

    private float sp(float baseSp) {
        return baseSp * LegacyPrefs.uiScaleMultiplier(uiScale);
    }

    private static String monogramFor(String title) {
        if (title == null) return "TV";
        String s = title.trim();
        if (s.isEmpty()) return "TV";
        return s.length() <= 2 ? s.toUpperCase(Locale.US) : s.substring(0, 2).toUpperCase(Locale.US);
    }

    // ── 适配器：分组列 ────────────────────────────────────────────────────
    private final class GroupAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return groupTabs.size();
        }

        @Override
        public Object getItem(int position) {
            return groupTabs.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            TextView tv = convertView instanceof TextView ? (TextView) convertView : new TextView(LegacyPlayerActivity.this);
            if (convertView == null) {
                tv.setPadding(dp(16), dp(11), dp(16), dp(11));
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
            }
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14f));
            LegacyChannelGroup.Tab tab = groupTabs.get(position);
            tv.setText(tab.title);
            boolean activeTab = position == selectedTabIndex;
            tv.setTextColor(activeTab ? LegacyUiTokens.BRAND_LITE_BLUE : LegacyUiTokens.TEXT_PRIMARY);
            tv.setTypeface(activeTab ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            return tv;
        }
    }

    // ── 适配器：频道列（固定 58dp×36dp 台标槽，行高 66dp 对齐主线）────────
    private final class ChannelAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return currentTabEntries().size();
        }

        @Override
        public Object getItem(int position) {
            return currentTabEntries().get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView numView;
            FrameLayout logoSlot;
            TextView monoView;
            ImageView logoView;
            TextView titleView;
            TextView subView;
            FrameLayout progTrack;
            View progFill;
            TextView badgeView;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof Object[]) {
                row = (LinearLayout) convertView;
                Object[] holder = (Object[]) row.getTag();
                numView = (TextView) holder[0];
                logoSlot = (FrameLayout) holder[1];
                monoView = (TextView) holder[2];
                logoView = (ImageView) holder[3];
                titleView = (TextView) holder[4];
                subView = (TextView) holder[5];
                progTrack = (FrameLayout) holder[6];
                progFill = (View) holder[7];
                badgeView = (TextView) holder[8];
            } else {
                row = new LinearLayout(LegacyPlayerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(8), dp(5), dp(10), dp(5));

                numView = new TextView(LegacyPlayerActivity.this);
                numView.setGravity(Gravity.CENTER);
                numView.setSingleLine(true);
                LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT);
                numLp.rightMargin = dp(6);
                row.addView(numView, numLp);

                logoSlot = new FrameLayout(LegacyPlayerActivity.this);
                LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(58), dp(36));
                logoLp.rightMargin = dp(10);
                row.addView(logoSlot, logoLp);

                monoView = new TextView(LegacyPlayerActivity.this);
                monoView.setGravity(Gravity.CENTER);
                monoView.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
                monoView.setTypeface(Typeface.DEFAULT_BOLD);
                monoView.setSingleLine(true);
                monoView.setBackground(LegacyUiTokens.pillPanel(LegacyPlayerActivity.this, LegacyUiTokens.SURFACE_INPUT, 5));
                logoSlot.addView(monoView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ));

                logoView = new ImageView(LegacyPlayerActivity.this);
                logoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
                logoSlot.addView(logoView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                ));

                LinearLayout col = new LinearLayout(LegacyPlayerActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setGravity(Gravity.CENTER_VERTICAL);

                titleView = new TextView(LegacyPlayerActivity.this);
                titleView.setSingleLine(true);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                col.addView(titleView);

                subView = new TextView(LegacyPlayerActivity.this);
                subView.setSingleLine(true);
                subView.setEllipsize(TextUtils.TruncateAt.END);
                subView.setPadding(0, dp(2), 0, 0);
                col.addView(subView);

                progTrack = new FrameLayout(LegacyPlayerActivity.this);
                progTrack.setBackgroundColor(LegacyUiTokens.TRACK_BG);
                LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Math.max(2, dp(2))
                );
                trackLp.topMargin = dp(4);
                col.addView(progTrack, trackLp);

                progFill = new View(LegacyPlayerActivity.this);
                progTrack.addView(progFill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));

                row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                badgeView = new TextView(LegacyPlayerActivity.this);
                badgeView.setPadding(dp(6), 0, 0, 0);
                row.addView(badgeView);

                row.setTag(new Object[]{numView, logoSlot, monoView, logoView, titleView, subView, progTrack, progFill, badgeView});
            }

            float scale = LegacyPrefs.uiScaleMultiplier(uiScale);
            int rowHeight = Math.round(dp(66) * scale);
            row.setMinimumHeight(rowHeight);
            logoSlot.getLayoutParams().width = Math.round(dp(58) * scale);
            logoSlot.getLayoutParams().height = Math.round(dp(36) * scale);

            LegacyChannelGroup.Entry entry = currentTabEntries().get(position);
            boolean playing = currentEntry() == entry;
            boolean fav = favorites != null && favorites.contains(entry.title);

            numView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f));
            numView.setText(Integer.toString(entry.number));
            numView.setTextColor(playing ? LegacyUiTokens.ACCENT_PLAYING : LegacyUiTokens.TEXT_MUTED);

            monoView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(10f));
            monoView.setText(monogramFor(entry.title));
            logoLoader.load(logoView, entry.logo, monoView, entry.title);

            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f));
            titleView.setText(fav ? ("★ " + entry.title) : entry.title);
            titleView.setTextColor(playing ? LegacyUiTokens.ACCENT_PLAYING : LegacyUiTokens.TEXT_PRIMARY);
            titleView.setTypeface(playing ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);

            long now = epgNowMs();
            LegacyEpgStore.NowNext nn = epgStore.lookup(entry.tvgId, entry.tvgName, entry.title, now);
            subView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11f));
            if (nn != null && nn.current != null) {
                subView.setText(nn.current.title);
                subView.setTextColor(playing ? LegacyUiTokens.BRAND_LITE_BLUE : LegacyUiTokens.TEXT_SECONDARY);
                long span = Math.max(1L, nn.current.stopMs - nn.current.startMs);
                final float ratio = Math.max(0f, Math.min(1f, (float) (now - nn.current.startMs) / span));
                progTrack.setVisibility(View.VISIBLE);
                progFill.setBackgroundColor(playing ? LegacyUiTokens.ACCENT_PLAYING : Color.parseColor("#669EB4CC"));
                final FrameLayout trackRef = progTrack;
                final View fillRef = progFill;
                trackRef.post(new Runnable() {
                    @Override
                    public void run() {
                        int w = trackRef.getWidth();
                        if (w > 0) {
                            ViewGroup.LayoutParams flp = fillRef.getLayoutParams();
                            flp.width = Math.max(2, Math.round(w * ratio));
                            fillRef.setLayoutParams(flp);
                        }
                    }
                });
            } else {
                subView.setText(entry.group);
                subView.setTextColor(LegacyUiTokens.TEXT_MUTED);
                progTrack.setVisibility(View.INVISIBLE);
            }

            badgeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(10.5f));
            if (entry.sources.size() > 1) {
                badgeView.setText(entry.sources.size() + "源");
                badgeView.setTextColor(LegacyUiTokens.TEXT_MUTED);
                badgeView.setVisibility(View.VISIBLE);
            } else {
                badgeView.setVisibility(View.GONE);
            }
            return row;
        }
    }

    // ── 适配器：右三栏 EPG 节目单列 ───────────────────────────────────────
    private final class EpgScheduleAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return focusedChannelPrograms.size();
        }

        @Override
        public Object getItem(int position) {
            return focusedChannelPrograms.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView timeView;
            TextView titleView;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView[]) {
                row = (LinearLayout) convertView;
                TextView[] holder = (TextView[]) row.getTag();
                timeView = holder[0];
                titleView = holder[1];
            } else {
                row = new LinearLayout(LegacyPlayerActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(14), dp(8), dp(14), dp(8));

                timeView = new TextView(LegacyPlayerActivity.this);
                row.addView(timeView);

                titleView = new TextView(LegacyPlayerActivity.this);
                titleView.setSingleLine(true);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(titleView);

                row.setTag(new TextView[]{timeView, titleView});
            }
            LegacyEpgStore.Program p = focusedChannelPrograms.get(position);
            long now = epgNowMs();
            boolean live = p.startMs <= now && p.stopMs > now;
            timeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f));
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13.5f));
            timeView.setText(epgStartFormat.format(new Date(p.startMs)));
            timeView.setTextColor(live ? LegacyUiTokens.BRAND_LITE_BLUE : LegacyUiTokens.TEXT_MUTED);
            titleView.setText(live ? ("● " + p.title) : p.title);
            titleView.setTextColor(live ? LegacyUiTokens.ACCENT_PLAYING : LegacyUiTokens.TEXT_PRIMARY);
            titleView.setTypeface(live ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            return row;
        }
    }

    // ── 适配器：搜索结果列表（34dp 右对齐台号 + 38dp×24dp 台标槽 + 对齐主抽屉风格）──
    private final class SearchAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return searchResults.size();
        }

        @Override
        public Object getItem(int position) {
            return searchResults.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView numView;
            TextView monoView;
            ImageView logoView;
            TextView titleView;
            TextView groupView;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof Object[]) {
                row = (LinearLayout) convertView;
                Object[] holder = (Object[]) row.getTag();
                numView = (TextView) holder[0];
                monoView = (TextView) holder[1];
                logoView = (ImageView) holder[2];
                titleView = (TextView) holder[3];
                groupView = (TextView) holder[4];
            } else {
                row = new LinearLayout(LegacyPlayerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(48));
                row.setPadding(dp(8), dp(7), dp(8), dp(7));

                numView = new TextView(LegacyPlayerActivity.this);
                numView.setGravity(Gravity.CENTER);
                numView.setSingleLine(true);
                LinearLayout.LayoutParams numLp = new LinearLayout.LayoutParams(dp(24), ViewGroup.LayoutParams.WRAP_CONTENT);
                numLp.rightMargin = dp(6);
                row.addView(numView, numLp);

                FrameLayout slot = new FrameLayout(LegacyPlayerActivity.this);
                LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(dp(44), dp(28));
                slotLp.rightMargin = dp(8);
                row.addView(slot, slotLp);

                monoView = new TextView(LegacyPlayerActivity.this);
                monoView.setGravity(Gravity.CENTER);
                monoView.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
                monoView.setTypeface(Typeface.DEFAULT_BOLD);
                monoView.setBackground(LegacyUiTokens.pillPanel(LegacyPlayerActivity.this, LegacyUiTokens.SURFACE_INPUT, 3));
                slot.addView(monoView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                logoView = new ImageView(LegacyPlayerActivity.this);
                logoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
                slot.addView(logoView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                titleView = new TextView(LegacyPlayerActivity.this);
                titleView.setSingleLine(true);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                groupView = new TextView(LegacyPlayerActivity.this);
                groupView.setTextColor(LegacyUiTokens.TEXT_MUTED);
                groupView.setSingleLine(true);
                groupView.setPadding(dp(8), 0, 0, 0);
                row.addView(groupView);

                row.setTag(new Object[]{numView, monoView, logoView, titleView, groupView});
            }
            numView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            monoView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(9.5f));
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(14.5f));
            groupView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f));

            LegacyChannelGroup.Entry e = searchResults.get(position);
            boolean playing = currentEntry() == e;
            numView.setTextColor(playing ? LegacyUiTokens.ACCENT_PLAYING : LegacyUiTokens.TEXT_MUTED);
            numView.setTypeface(playing ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            numView.setText(Integer.toString(e.number));
            monoView.setText(monogramFor(e.title));
            logoLoader.load(logoView, e.logo, monoView, e.title);
            titleView.setText(e.title);
            titleView.setTextColor(playing ? LegacyUiTokens.ACCENT_PLAYING : LegacyUiTokens.TEXT_PRIMARY);
            titleView.setTypeface(playing ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            groupView.setText(e.group);
            return row;
        }
    }

    // ── 适配器：最近观看弹窗列表（对齐主线 RecentChannelsDialog 56dp×36dp）───
    private final class RecentAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return recentModalItems.size();
        }

        @Override
        public Object getItem(int position) {
            return recentModalItems.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView monoView;
            ImageView logoView;
            TextView titleView;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof Object[]) {
                row = (LinearLayout) convertView;
                Object[] holder = (Object[]) row.getTag();
                monoView = (TextView) holder[0];
                logoView = (ImageView) holder[1];
                titleView = (TextView) holder[2];
            } else {
                row = new LinearLayout(LegacyPlayerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(12), dp(8), dp(12), dp(8));

                FrameLayout slot = new FrameLayout(LegacyPlayerActivity.this);
                LinearLayout.LayoutParams slotLp = new LinearLayout.LayoutParams(dp(56), dp(36));
                slotLp.rightMargin = dp(12);
                row.addView(slot, slotLp);

                monoView = new TextView(LegacyPlayerActivity.this);
                monoView.setGravity(Gravity.CENTER);
                monoView.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
                monoView.setTypeface(Typeface.DEFAULT_BOLD);
                monoView.setBackground(LegacyUiTokens.pillPanel(LegacyPlayerActivity.this, LegacyUiTokens.SURFACE_INPUT, 3));
                slot.addView(monoView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                logoView = new ImageView(LegacyPlayerActivity.this);
                logoView.setScaleType(ImageView.ScaleType.FIT_CENTER);
                slot.addView(logoView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

                titleView = new TextView(LegacyPlayerActivity.this);
                titleView.setSingleLine(true);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                row.setTag(new Object[]{monoView, logoView, titleView});
            }
            LegacyChannelGroup.Entry e = recentModalItems.get(position);
            boolean playing = currentEntry() == e;
            monoView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f));
            monoView.setText(monogramFor(e.title));
            logoLoader.load(logoView, e.logo, monoView, e.title);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(15.5f));
            titleView.setText(e.number + ". " + e.title);
            titleView.setTextColor(playing ? LegacyUiTokens.ACCENT_PLAYING : LegacyUiTokens.TEXT_PRIMARY);
            titleView.setTypeface(playing ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            return row;
        }
    }

    // ── 适配器：右侧七大类二级/三级设置列表（含主线 88dp 关于品牌页头）────
    private static final class SettingsRow {
        static final int TYPE_ROOT = 0;
        static final int TYPE_TOGGLE = 1;
        static final int TYPE_CHOICE = 2;
        static final int TYPE_BRAND_HEADER = 3;

        static final int ACT_NONE = 0;
        static final int ACT_OPEN_GENERAL = 1;
        static final int ACT_OPEN_PLAYLISTS = 2;
        static final int ACT_OPEN_EPG = 3;
        static final int ACT_OPEN_APPEARANCE = 4;
        static final int ACT_OPEN_PLAYBACK = 5;
        static final int ACT_OPEN_REMOTE = 6;
        static final int ACT_OPEN_ABOUT = 7;

        static final int ACT_AUTO_START = 10;
        static final int ACT_RESUME_LAST = 11;
        static final int ACT_SLEEP_TIMER = 12;
        static final int ACT_DOUBLE_BACK_EXIT = 13;
        static final int ACT_SETUP = 14;
        static final int ACT_RESET_DEFAULTS = 15;
        static final int ACT_SEARCH = 16;
        static final int ACT_RECENT = 17;
        static final int ACT_REFRESH_PLAYLIST = 18;
        static final int ACT_REFRESH_EPG = 19;
        static final int ACT_EPG_OFFSET = 20;
        static final int ACT_UI_SCALE = 21;
        static final int ACT_INFO_TIMEOUT = 22;
        static final int ACT_SHOW_INFO_ON_ZAP = 23;
        static final int ACT_CLOCK = 24;
        static final int ACT_SHOW_FAV_GROUP = 25;
        static final int ACT_SHOW_ALL_GROUP = 26;
        static final int ACT_CLEAR_LOGOS = 27;
        static final int ACT_SOURCE = 28;
        static final int ACT_FAVORITE = 29;
        static final int ACT_ASPECT = 30;
        static final int ACT_REMOTE_UPDOWN = 31;
        static final int ACT_REMOTE_OK = 32;
        static final int ACT_REMOTE_DIGITS = 33;
        static final int ACT_REMOTE_CHANNEL_KEYS = 34;
        static final int ACT_REMOTE_RESET = 35;
        static final int ACT_AUTO_CHECK_UPDATE = 36;
        static final int ACT_UPDATE = 37;
        static final int ACT_MANUAL_SOURCE = 38;
        static final int ACT_QR_CONFIG = 39;
        static final int ACT_GLOBAL_UA = 40;
        static final int ACT_GLOBAL_HEADERS = 41;
        static final int ACT_SOURCES_MANAGE = 42;
        static final int ACT_GLOBAL_HEADERS_MANUAL = 43;
        static final int ACT_CLEAR_HEADERS = 44;
        static final int ACT_UA_AUTO = 45;
        static final int ACT_UA_VLC = 46;
        static final int ACT_UA_POTPLAYER = 47;
        static final int ACT_UA_CHROME = 48;
        static final int ACT_INFO_OK_MODE = 49;
        static final int ACT_SWITCH_SOURCE = 50;

        final int id;
        final String title;
        final String summary;
        final String value;
        final int type;
        final boolean checked;
        boolean accentSummary = false;
        String payload = null;

        SettingsRow(int id, String title, String summary, String value, int type, boolean checked) {
            this.id = id;
            this.title = title;
            this.summary = summary;
            this.value = value;
            this.type = type;
            this.checked = checked;
        }
    }

    private final class SettingsAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return settingsRows.size();
        }

        @Override
        public Object getItem(int position) {
            return settingsRows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return settingsRows.get(position).id;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return settingsRows.get(position).type == SettingsRow.TYPE_BRAND_HEADER ? 1 : 0;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return position >= 0 && position < settingsRows.size()
                && settingsRows.get(position).type != SettingsRow.TYPE_BRAND_HEADER;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            SettingsRow item = settingsRows.get(position);
            if (item.type == SettingsRow.TYPE_BRAND_HEADER) {
                LinearLayout headerBox;
                TextView nameView;
                TextView verView;
                if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView[]) {
                    headerBox = (LinearLayout) convertView;
                    TextView[] refs = (TextView[]) headerBox.getTag();
                    nameView = refs[0];
                    verView = refs[1];
                } else {
                    headerBox = new LinearLayout(LegacyPlayerActivity.this);
                    headerBox.setOrientation(LinearLayout.VERTICAL);
                    headerBox.setGravity(Gravity.CENTER_HORIZONTAL);
                    headerBox.setPadding(dp(8), dp(8), dp(8), dp(14));

                    ImageView mark = new ImageView(LegacyPlayerActivity.this);
                    mark.setImageResource(R.drawable.brand_wordmark_white);
                    mark.setAdjustViewBounds(true);
                    mark.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    headerBox.addView(mark, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(88)
                    ));

                    nameView = new TextView(LegacyPlayerActivity.this);
                    nameView.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
                    nameView.setTypeface(Typeface.DEFAULT_BOLD);
                    nameView.setGravity(Gravity.CENTER);
                    nameView.setPadding(0, dp(6), 0, dp(2));
                    headerBox.addView(nameView);

                    verView = new TextView(LegacyPlayerActivity.this);
                    verView.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
                    verView.setGravity(Gravity.CENTER);
                    headerBox.addView(verView);

                    headerBox.setTag(new TextView[]{nameView, verView});
                }
                nameView.setText(item.title);
                nameView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(17f));
                verView.setText(item.summary);
                verView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(12.5f));
                return headerBox;
            }

            LinearLayout row;
            TextView titleView;
            TextView summaryView;
            TextView valueView;
            View switchView;
            TextView chevronView;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof Object[] && !(convertView.getTag() instanceof TextView[])) {
                row = (LinearLayout) convertView;
                Object[] holder = (Object[]) row.getTag();
                titleView = (TextView) holder[0];
                summaryView = (TextView) holder[1];
                valueView = (TextView) holder[2];
                switchView = (View) holder[3];
                chevronView = (TextView) holder[4];
            } else {
                row = new LinearLayout(LegacyPlayerActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(11), dp(14), dp(11));

                LinearLayout leftCol = new LinearLayout(LegacyPlayerActivity.this);
                leftCol.setOrientation(LinearLayout.VERTICAL);

                titleView = new TextView(LegacyPlayerActivity.this);
                titleView.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
                titleView.setSingleLine(true);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                leftCol.addView(titleView);

                summaryView = new TextView(LegacyPlayerActivity.this);
                summaryView.setSingleLine(true);
                summaryView.setEllipsize(TextUtils.TruncateAt.END);
                summaryView.setPadding(0, dp(2), 0, 0);
                leftCol.addView(summaryView);

                row.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                valueView = new TextView(LegacyPlayerActivity.this);
                valueView.setTextColor(LegacyUiTokens.BRAND_LITE_BLUE);
                valueView.setPadding(dp(8), 0, 0, 0);
                row.addView(valueView);

                switchView = new View(LegacyPlayerActivity.this);
                LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(38), dp(20));
                swLp.leftMargin = dp(8);
                row.addView(switchView, swLp);

                chevronView = new TextView(LegacyPlayerActivity.this);
                chevronView.setText("›");
                chevronView.setTextColor(LegacyUiTokens.TEXT_MUTED);
                chevronView.setPadding(dp(8), 0, 0, 0);
                row.addView(chevronView);

                row.setTag(new Object[]{titleView, summaryView, valueView, switchView, chevronView});
            }

            titleView.setText(item.title);
            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(item.type == SettingsRow.TYPE_ROOT ? 15.5f : 14.5f));
            titleView.setTypeface(item.type == SettingsRow.TYPE_ROOT ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);

            if (item.summary != null && !item.summary.isEmpty()) {
                summaryView.setText(item.summary);
                summaryView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(11.5f));
                summaryView.setTextColor(item.accentSummary ? LegacyUiTokens.BRAND_LITE_BLUE : LegacyUiTokens.TEXT_MUTED);
                summaryView.setVisibility(View.VISIBLE);
            } else {
                summaryView.setVisibility(View.GONE);
            }

            if (item.type == SettingsRow.TYPE_ROOT) {
                valueView.setVisibility(View.GONE);
                switchView.setVisibility(View.GONE);
                chevronView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(18f));
                chevronView.setVisibility(View.VISIBLE);
            } else if (item.type == SettingsRow.TYPE_TOGGLE) {
                valueView.setVisibility(View.GONE);
                chevronView.setVisibility(View.GONE);
                switchView.setBackground(LegacyUiTokens.toggleCapsule(LegacyPlayerActivity.this, item.checked));
                switchView.setVisibility(View.VISIBLE);
            } else {
                switchView.setVisibility(View.GONE);
                chevronView.setVisibility(View.GONE);
                valueView.setText(item.value == null ? "" : item.value);
                valueView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp(13f));
                valueView.setVisibility(View.VISIBLE);
            }
            return row;
        }
    }

    /** 极简低饱和灰调“熄屏电视/无信号”矢量图标（与主线 PlaybackErrorStageView 1:1 一致）。 */
    private static final class OffAirTvIconView extends View {
        private final float density;
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint accentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF screenRect = new RectF();

        OffAirTvIconView(Context context) {
            super(context);
            this.density = context.getResources().getDisplayMetrics().density;
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setColor(Color.parseColor("#4E5663"));
            strokePaint.setStrokeWidth(2.0f * density);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);

            accentPaint.setStyle(Paint.Style.STROKE);
            accentPaint.setColor(Color.parseColor("#3E4551"));
            accentPaint.setStrokeWidth(1.8f * density);
            accentPaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;
            float pad = 2.5f * density;
            float screenBottom = h * 0.78f;
            float corner = 4.5f * density;

            screenRect.set(pad, pad, w - pad, screenBottom);
            canvas.drawRoundRect(screenRect, corner, corner, strokePaint);

            float cx = w * 0.5f;
            float standBottom = h - pad;
            canvas.drawLine(cx, screenBottom, cx, standBottom, strokePaint);
            canvas.drawLine(w * 0.30f, standBottom, w * 0.70f, standBottom, strokePaint);

            float cy = (pad + screenBottom) * 0.5f;
            float r = Math.min(w, screenBottom) * 0.20f;
            canvas.drawLine(cx - r, cy + r, cx + r, cy - r, accentPaint);
            canvas.drawLine(cx - r * 0.55f, cy - r * 0.55f, cx + r * 0.55f, cy + r * 0.55f, accentPaint);
        }
    }
}
