package tv.iqtvlite.legacy;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Android 4.2 ~ 6.0 首次使用 / 播放源设置页面（与主线首次引导视觉风格对齐）。
 */
public final class LegacySetupActivity extends Activity {
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private LegacyLanServer lanServer;
    private EditText urlInput;
    private EditText epgInput;
    private TextView lanUrlView;
    private TextView statusView;
    private Button playBtn;
    private volatile boolean loading = false;
    private boolean hasExistingPlaylist = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        String existing = LegacyPrefs.readPlaylist(this);
        hasExistingPlaylist = existing != null && !LegacyM3uParser.parse(existing).isEmpty();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(LegacyUiTokens.setupPageBg());
        root.setPadding(dp(48), dp(28), dp(48), dp(28));

        // 顶部品牌标识与首次开机引导标题（与主线 MainActivity 1:1 对齐）
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        headerLp.bottomMargin = dp(22);
        header.setLayoutParams(headerLp);

        ImageView wordmark = new ImageView(this);
        wordmark.setImageResource(R.drawable.brand_wordmark_white);
        wordmark.setAdjustViewBounds(true);
        wordmark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(38)
        );
        logoLp.rightMargin = dp(16);
        wordmark.setLayoutParams(logoLp);
        header.addView(wordmark);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(this);
        title.setText(hasExistingPlaylist ? "播放源设置" : "首次使用设置");
        title.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(title);

        TextView sub = new TextView(this);
        sub.setText("扫码或输入直播源后即可开始观看");
        sub.setTextColor(LegacyUiTokens.TEXT_MUTED);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sub.setPadding(0, dp(2), 0, 0);
        titleCol.addView(sub);
        header.addView(titleCol);
        root.addView(header);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f
        ));

        // 左栏：手机扫码快速导入（与主线 356dp + 16dp 圆角 #121822 卡片对齐）
        LinearLayout left = cardBox();
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(dp(356), LinearLayout.LayoutParams.MATCH_PARENT);
        leftLp.rightMargin = dp(28);
        left.setLayoutParams(leftLp);
        left.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView qrTitle = new TextView(this);
        qrTitle.setText("手机扫码快速导入");
        qrTitle.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        qrTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        qrTitle.setTypeface(Typeface.DEFAULT_BOLD);
        qrTitle.setGravity(Gravity.CENTER);
        left.addView(qrTitle);

        TextView qrSub = new TextView(this);
        qrSub.setText("免遥控打字 · 推送订阅后自动开播");
        qrSub.setTextColor(LegacyUiTokens.TEXT_MUTED);
        qrSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        qrSub.setGravity(Gravity.CENTER);
        qrSub.setPadding(0, dp(4), 0, dp(12));
        left.addView(qrSub);

        android.widget.FrameLayout qrWrap = new android.widget.FrameLayout(this);
        qrWrap.setBackground(LegacyUiTokens.roundedCard(this, Color.WHITE, Color.TRANSPARENT, 14));
        qrWrap.setPadding(dp(10), dp(10), dp(10), dp(10));
        final ImageView qrImg = new ImageView(this);
        qrWrap.addView(qrImg, new android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
            android.widget.FrameLayout.LayoutParams.MATCH_PARENT
        ));
        LinearLayout.LayoutParams qrWrapLp = new LinearLayout.LayoutParams(dp(196), dp(196));
        left.addView(qrWrap, qrWrapLp);

        lanUrlView = new TextView(this);
        lanUrlView.setText("正在启动局域网服务…");
        lanUrlView.setTextColor(Color.parseColor("#9AC2FF"));
        lanUrlView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        lanUrlView.setTypeface(Typeface.DEFAULT_BOLD);
        lanUrlView.setGravity(Gravity.CENTER);
        lanUrlView.setSingleLine(true);
        lanUrlView.setBackground(LegacyUiTokens.roundedCard(
            this,
            Color.parseColor("#1E2F6BFF"),
            Color.parseColor("#405C98FF"),
            8
        ));
        lanUrlView.setPadding(dp(10), dp(7), dp(10), dp(7));
        LinearLayout.LayoutParams lanLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lanLp.topMargin = dp(12);
        lanLp.bottomMargin = dp(10);
        left.addView(lanUrlView, lanLp);

        TextView qrSteps = new TextView(this);
        qrSteps.setText("1. 手机与设备连接同一 Wi-Fi\n2. 扫码进入网页填写播放源与 EPG\n3. 保存推送后，设备自动加载开播");
        qrSteps.setTextColor(LegacyUiTokens.TEXT_MUTED);
        qrSteps.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        qrSteps.setLineSpacing(dp(3), 1f);
        qrSteps.setLayoutParams(new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        left.addView(qrSteps);

        // 右栏：手动 URL 配置卡片
        LinearLayout right = cardBox();
        right.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));

        TextView manualTitle = new TextView(this);
        manualTitle.setText("手动输入播放源");
        manualTitle.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        manualTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f);
        manualTitle.setTypeface(Typeface.DEFAULT_BOLD);
        right.addView(manualTitle);

        TextView manualDesc = new TextView(this);
        manualDesc.setText("输入 M3U / M3U8 / TXT 播放列表地址即可开始观看");
        manualDesc.setTextColor(LegacyUiTokens.TEXT_SECONDARY);
        manualDesc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        manualDesc.setPadding(0, dp(4), 0, dp(14));
        right.addView(manualDesc);

        urlInput = new EditText(this);
        urlInput.setHint("http://.../playlist.m3u");
        urlInput.setSingleLine(true);
        urlInput.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        urlInput.setHintTextColor(LegacyUiTokens.TEXT_MUTED);
        urlInput.setBackground(LegacyUiTokens.inputFieldBg(this));
        urlInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        String savedUrl = LegacyPrefs.getLiveUrl(this);
        if (!"local://legacy".equals(savedUrl)) urlInput.setText(savedUrl);
        right.addView(urlInput);

        epgInput = new EditText(this);
        epgInput.setHint("EPG 节目单地址（可选，支持自动识别）");
        epgInput.setSingleLine(true);
        epgInput.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        epgInput.setHintTextColor(LegacyUiTokens.TEXT_MUTED);
        epgInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        epgInput.setBackground(LegacyUiTokens.inputFieldBg(this));
        epgInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams epgLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        epgLp.topMargin = dp(10);
        epgInput.setLayoutParams(epgLp);
        epgInput.setText(LegacyPrefs.getEpgUrl(this));
        right.addView(epgInput);

        statusView = new TextView(this);
        statusView.setTextColor(LegacyUiTokens.BRAND_LITE_BLUE);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusView.setPadding(0, dp(12), 0, dp(6));
        right.addView(statusView);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams btnRowLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        );
        btnRowLp.topMargin = dp(14);
        btnRow.setLayoutParams(btnRowLp);

        playBtn = new Button(this);
        playBtn.setText("保存并开始播放");
        playBtn.setTextColor(Color.WHITE);
        playBtn.setTypeface(Typeface.DEFAULT_BOLD);
        playBtn.setBackground(LegacyUiTokens.focusButtonBg(this, LegacyUiTokens.ACCENT_PLAYING, Color.parseColor("#4C82FF")));
        playBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(46), 1.4f));
        playBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fetchAndPlay(urlInput.getText().toString().trim());
            }
        });
        btnRow.addView(playBtn);

        if (hasExistingPlaylist) {
            Button backBtn = new Button(this);
            backBtn.setText("返回播放");
            backBtn.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
            backBtn.setBackground(LegacyUiTokens.focusButtonBg(this, Color.parseColor("#242D3C"), Color.parseColor("#38475F")));
            LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(0, dp(46), 1f);
            backLp.leftMargin = dp(12);
            backBtn.setLayoutParams(backLp);
            backBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    openPlayer();
                }
            });
            btnRow.addView(backBtn);
        }

        Button exitBtn = new Button(this);
        exitBtn.setText("退出");
        exitBtn.setTextColor(LegacyUiTokens.TEXT_PRIMARY);
        exitBtn.setBackground(LegacyUiTokens.focusButtonBg(this, Color.parseColor("#202835"), Color.parseColor("#364359")));
        LinearLayout.LayoutParams exitLp = new LinearLayout.LayoutParams(0, dp(46), 0.9f);
        exitLp.leftMargin = dp(12);
        exitBtn.setLayoutParams(exitLp);
        exitBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        btnRow.addView(exitBtn);

        right.addView(btnRow);
        row.addView(left);
        row.addView(right);
        root.addView(row);
        setContentView(root);
        playBtn.requestFocus();

        startLanServer(qrImg);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getKeyCode() == KeyEvent.KEYCODE_BACK && hasExistingPlaylist) {
            openPlayer();
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private LinearLayout cardBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(LegacyUiTokens.roundedCard(
            this,
            Color.parseColor("#121822"),
            Color.parseColor("#1AFFFFFF"),
            16
        ));
        box.setPadding(dp(24), dp(22), dp(24), dp(22));
        return box;
    }

    private void startLanServer(final ImageView qrImg) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                LegacyLanServer server = new LegacyLanServer(LegacySetupActivity.this, new LegacyLanServer.Listener() {
                    @Override
                    public void onSourceUrlPushed(final String url) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                urlInput.setText(url);
                                fetchAndPlay(url);
                            }
                        });
                    }

                    @Override
                    public void onPlaylistUploaded(final int channelCount) {
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                statusView.setText("已接收手机上传（" + channelCount + " 台），正在开播…");
                                openPlayer();
                            }
                        });
                    }
                });
                lanServer = server;
                try {
                    final String url = server.start();
                    final Bitmap bmp = LegacyQr.generate(url, 480);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            lanUrlView.setText(url);
                            if (bmp != null) qrImg.setImageBitmap(bmp);
                        }
                    });
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            lanUrlView.setText("局域网服务启动失败");
                        }
                    });
                }
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void fetchAndPlay(final String url) {
        if (loading) return;
        if (url.isEmpty()) {
            Toast.makeText(this, "请输入直播源地址", Toast.LENGTH_SHORT).show();
            return;
        }
        loading = true;
        playBtn.setEnabled(false);
        statusView.setText("正在加载播放列表…");
        final String manualEpg = epgInput != null ? epgInput.getText().toString().trim() : "";
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    OkHttpClient client = LegacyHttpClient.get();
                    String ua = LegacyHeaders.sanitizeHeaderValue(
                        LegacyHeaders.normalizeUserAgent(LegacyPrefs.getGlobalUserAgent(LegacySetupActivity.this))
                    );
                    Request.Builder reqBuilder = new Request.Builder()
                        .url(url)
                        .header("User-Agent", ua.isEmpty() ? LegacyHeaders.DEFAULT_USER_AGENT : ua);
                    java.util.Map<String, String> globalHeaders = LegacyHeaders.parseCustomHeaders(
                        LegacyPrefs.getGlobalCustomHeaders(LegacySetupActivity.this)
                    );
                    for (java.util.Map.Entry<String, String> h : globalHeaders.entrySet()) {
                        String hk = LegacyHeaders.sanitizeHeaderName(h.getKey());
                        String hv = LegacyHeaders.sanitizeHeaderValue(h.getValue());
                        if (!hk.isEmpty() && !hv.isEmpty() && !"User-Agent".equalsIgnoreCase(hk)) {
                            reqBuilder.header(hk, hv);
                        }
                    }
                    Request req = reqBuilder.build();
                    String body;
                    Response resp = client.newCall(req).execute();
                    try {
                        if (!resp.isSuccessful() || resp.body() == null) {
                            throw new RuntimeException("HTTP " + resp.code());
                        }
                        body = resp.body().string();
                    } finally {
                        resp.close();
                    }
                    List<LegacyChannel> parsed = LegacyM3uParser.parse(body);
                    if (parsed.isEmpty()) {
                        throw new RuntimeException("未找到有效频道");
                    }
                    String effectiveEpg = manualEpg.isEmpty() ? LegacyM3uParser.extractEpgUrl(body) : manualEpg;
                    LegacySource saved = LegacyPrefs.upsertSource(
                        LegacySetupActivity.this,
                        "",
                        "",
                        url,
                        effectiveEpg,
                        true
                    );
                    if (saved == null || !LegacyPrefs.writeSourcePlaylist(LegacySetupActivity.this, saved, body)) {
                        throw new RuntimeException("保存播放列表缓存失败");
                    }
                    LegacyPrefs.setLastIndex(LegacySetupActivity.this, 0);
                    LegacyPrefs.setLastTitle(LegacySetupActivity.this, parsed.get(0).title);
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            loading = false;
                            playBtn.setEnabled(true);
                            openPlayer();
                        }
                    });
                } catch (final Exception e) {
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (isFinishing()) return;
                            loading = false;
                            playBtn.setEnabled(true);
                            statusView.setText("加载失败：" + (e.getMessage() == null ? "请检查网络" : e.getMessage()));
                        }
                    });
                }
            }
        }).start();
    }

    private void openPlayer() {
        startActivity(new Intent(this, LegacyPlayerActivity.class));
        finish();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (lanServer != null) {
            try { lanServer.stop(); } catch (Exception ignored) {}
            lanServer = null;
        }
    }

    private int dp(float dp) {
        return LegacyUiTokens.dp(this, dp);
    }
}
