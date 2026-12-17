package com.cctv.live;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.widget.VideoView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * CCTV Live V10 —— UHF 风格 Android TV 直播。
 *
 * 结构：一个 Activity + 4 个自绘页面 + 侧边栏 + 播放器覆盖层。
 * 焦点：页面自身持有焦点并处理方向键（不依赖 Android 默认 focus search），
 *       目录间切换由 Activity 显式控制，任何方向都不会丢焦点。
 */
public class MainActivity extends Activity {

    static final int S_HOME = 0, S_CH = 1, S_GUIDE = 2, S_SET = 3, S_VOD = 4,
            S_VOD_SRC = 5, S_VOD_LIST = 6;   // VOD-P4：点播源管理 / 搜索与字幕结果页

    private FrameLayout root;
    private VideoView video;
    /** V10.38：IJK 通用播放器内核（第三方 m3u8 直连 + 官方 H5E 软解容错），与 video 二选一。 */
    private SoftPlayer soft;
    /** 播放器内核：false=系统 VideoView，true=IJK FFmpeg。 */
    private boolean softMode = false;
    /** V10.45：播放器操作代次。每次 stop / restart / 切内核都递增，延迟回调凭代次作废过期任务，
     *  避免切内核时多个在途回调对同一 IJK 实例并发 reset/setDataSource/prepareAsync 触发 native 崩溃。 */
    private int playerGen = 0;
    /** V10.45：内核切换静默期，期间忽略播放器错误回调并阻止重连重入。 */
    private boolean switchingCore = false;
    /** V10.45：切换后短暂吞错窗口（毫秒），过滤旧内核 reset 时异步上报的伪错误。 */
    private long suppressPlayerErrorsUntil = 0L;
    /** V10.38：当前第三方是否走直连 m3u8；直连失败的频道 key 记入 fallbackDirectKey，换台自然失效。 */
    private boolean thirdDirect = false;
    private String fallbackDirectKey = null;
    private HomeScreen home;
    private ChannelScreen chScreen;
    private GuideScreen guide;
    private SettingsScreen settings;
    /** VOD-P2：点播发现页 / 详情页 / 播放 HUD + 独立 VideoView。 */
    private VodBrowseScreen vodBrowse;
    private VodDetailScreen vodDetail;
    private VodSourceScreen vodSources;
    private VodListScreen vodList;
    private VodPlayerHud vodHud;
    private VideoView vodVideo;
    private PlayerOverlay overlay;
    /** V10.14：播放页弹出面板（频道列表 / 清晰度 / 线路）与半屏 EPG。 */
    private ListSheet listSheet;
    private EpgSheet epgSheet;
    private InputScreen inputScreen;
    /** V10.31：User Agent 页内编辑框（覆盖在当前值卡片上，不走二级弹窗）。 */
    private EditText uaInlineEdit;
    private GradientDrawable uaEditBgNormal, uaEditBgFocus;
    /** V10.27：应用内即时消息（替代 Toast，重复触发只显示最后一条）。 */
    private MsgView msg;
    /** V10.27：播放控件 HUD（右键呼出）。 */
    private ControlHud controlHud;
    private boolean controlHudOpen = false;
    private boolean paused = false;
    private boolean listSheetOpen = false;
    private boolean epgSheetOpen = false;
    private boolean guideSheetOpen = false;
    private boolean channelPickerOpen = false;
    /** V10.28：播放页右键呼出的频道列表（复用首页 ChannelScreen HUD）。 */
    private boolean channelSheetOpen = false;
    private int sheetMode = 0;   // 1=频道列表 2=清晰度 3=线路
    private AudioManager audio;

    private LiveProxy proxy;
    private int screen = S_HOME;
    private int prevScreen = S_CH;
    private int playing = 0;
    private boolean playerMode = false;
    private boolean buffering = false;
    private boolean proxyReady = false;
    private String streamKey = "";
    /** 调试入口：am start ... --es src <url> 时直接播放该地址（用于本地低码率测试流）。 */
    private String devSrc;

    private final Handler ui = new Handler();
    private long appStartAt = 0L;

    /** 启动后 1 分钟内首页底部显示版本行，之后隐藏直到下次启动。 */
    boolean versionLineVisible() {
        return appStartAt > 0 && System.currentTimeMillis() - appStartAt < 60_000L;
    }

    /** 当前频道 key（播放列表切换后用它重新定位，避免索引错位）。 */
    String currentKey() {
        if (playing >= 0 && playing < Channels.ALL.size()) return Channels.ALL.get(playing).key;
        String k = Prefs.lastKey();
        return k == null ? "" : k;
    }

    private static String clockCache = "";
    private static long clockAt = 0;

    /* ==================== 生命周期 ==================== */

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // V10.22：不再全局禁止 IPv6。我们改用原版 HTTPDNS 拿 AAAA，并在 Http.get0 里
        // 给 IPv6 1.2s 短超时 + 最多 2 次尝试，不通立刻回 IPv4，既保留原版调度收益
        // 又不会把首屏耗在不可路由的 AAAA 上。
        Diag.reset();
        Diag.log("==== app start, " + android.os.Build.MODEL + " / API " + android.os.Build.VERSION.SDK_INT
                + " / " + android.os.Build.VERSION.RELEASE + " / 系统时间 "
                + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(new java.util.Date()) + " ====");

        DisplayMetrics dm = getResources().getDisplayMetrics();
        Ui.init(dm);
        Prefs.init(this);
        Diag.uiEnabled = Prefs.debug();
        Http.init(this);   // V10.13：恢复学到的成功 IP
        Sources.init(this); // EPG源 / 播放列表 / 全局UA
        // V10.60/B1：先载入落盘测速结果，PlaylistRepo.init 建表时 Prefs.hideDead() 才能读到
        // 已持久化的失效频道并即时过滤；原顺序（先建表后载入）导致启动首屏隐藏失效频道失效。
        StreamCheck.init(this);   // V10.50：频道测速结果持久化
        PlaylistRepo.init(this); // V10.27：按当前播放列表构建活动频道表
        LogoRepo.init(this);
        EpgRepo.init(this);
        // VOD-GATE：点播是测试功能。总开关关闭时，三套点播存储/引擎一律不初始化，
        // 组件不挂载、线程不启动，直播（含电视指南）独占主线程，彻底隔离。
        if (Prefs.vodEnabled()) {
            VodRepo.init(this);       // 点播源/缓存/进度（cctv_vod，与直播数据隔离）
            VodImageRepo.init(this);  // 点播海报/背景图缓存（独立目录 vod-img）
            VodJs.init(this);         // QuickJS 后台惰性加载
        }
        EpgRepo.setListener(new EpgRepo.Cb() {
            public void onLoaded(String channel) {
                if (home != null) home.invalidate();
                if (chScreen != null) chScreen.onEpg(channel);
                if (guide != null) guide.onEpg(channel);
            }
        });

        String startKey = Prefs.lastKey();
        playing = Math.max(0, Math.min(Prefs.lastChannel(), Channels.ALL.size() - 1));
        if (startKey != null && startKey.length() > 0) playing = Channels.indexOf(startKey);
        devSrc = getIntent() == null ? null : getIntent().getStringExtra("src");
        // V10.38：播放器内核（设置页可选）。--es soft 1 可强制 IJK 内核用于调试。
        softMode = Prefs.playerCore() == Prefs.CORE_IJK;
        if (getIntent() != null && "1".equals(getIntent().getStringExtra("soft"))) {
            softMode = true;
        }
        if (softMode) Diag.step("IJK FFmpeg 通用内核已开启");
        // VOD-GATE：所有点播自检入口同样受总开关约束（自检前若未开启则忽略）。
        if (Prefs.vodEnabled() && getIntent() != null) {
            if ("1".equals(getIntent().getStringExtra("vodselftest"))) VodService.selfTest();
            if ("1".equals(getIntent().getStringExtra("qjsselftest"))) vodJsSelfTest();
            if ("1".equals(getIntent().getStringExtra("vodpvselftest"))) VodService.selfTestSources();
            if ("1".equals(getIntent().getStringExtra("vodnettest"))) VodService.selfTestNetwork();
            if ("1".equals(getIntent().getStringExtra("vodplaytest"))) vodPlaySelfTest();
        }

        buildUi();
        showScreen(S_HOME);
        startProxy();
        ui.post(clockTick);
        ui.postDelayed(playWatchdog, 1500);
        appStartAt = System.currentTimeMillis();
        Prefs.homeFocus(1);   // 新会话无历史：首页焦点回到「进入直播」（V10.43 首页 5 按钮：搜索在左）
        // V10.52：启动播放优先——缓存有效立即用缓存起播（不弹提示/不等待），缓存失效才请求列表。
        bootstrapResources();
        // VOD-GATE：调试直达点播仅在总开关开启时生效
        if (Prefs.vodEnabled() && getIntent() != null && "1".equals(getIntent().getStringExtra("vodopen"))) {
            ui.postDelayed(new Runnable() {
                public void run() { exitPlayer(); showScreen(S_VOD); }
            }, 1500L);
        }
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        video = new VideoView(this);
        video.setFocusable(false);
        video.setFocusableInTouchMode(false);
        // V10.41：VideoView 会按视频宽高比缩小自身（如 4:3 → 1350x1080），
        // FrameLayout 默认把子视图贴左上角 → 右侧黑屏/不居中。加 gravity=CENTER 让其居中。
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        vlp.gravity = Gravity.CENTER;
        video.setLayoutParams(vlp);
        video.setOnPreparedListener(new android.media.MediaPlayer.OnPreparedListener() {
            public void onPrepared(android.media.MediaPlayer mp) {
                // 出画 Diagnostics：能走到这里说明 demux + 解码器都已就绪
                Diag.step("onPrepared " + mp.getVideoWidth() + "x" + mp.getVideoHeight()
                        + " / " + mp.getDuration() + "ms / 已推 " + (Diag.bytes / 1024) + "KB");
                if (playErr > 0) { playErr = 0; Diag.err = ""; }
                overlay.invalidate();
            }
        });
        video.setOnInfoListener(new android.media.MediaPlayer.OnInfoListener() {
            public boolean onInfo(android.media.MediaPlayer mp, int what, int extra) {
                // 3 = MEDIA_INFO_VIDEO_RENDERING_START（第一帧真正上屏）
                if (what == 3) {
                    Diag.step("首帧上屏（已推 " + (Diag.bytes / 1024) + "KB）");
                } else if (what == 701 || what == 702) {
                    Diag.step("缓冲 " + what);
                } else {
                    Diag.log("info " + what + "/" + extra);
                }
                return false;
            }
        });
        video.setOnErrorListener(new android.media.MediaPlayer.OnErrorListener() {
            public boolean onError(android.media.MediaPlayer mp, int what, int extra) {
                // V10.45：切内核/重连窗口内的旧内核错误直接吞掉，避免触发重连重入导致 native 崩溃
                if (switchingCore || System.currentTimeMillis() < suppressPlayerErrorsUntil) return true;
                buffering = false;
                playErr++;
                Diag.fail("播放器错误 what=" + what + " extra=" + extra
                        + "（第 " + playErr + " 次，已推 " + (Diag.bytes / 1024) + "KB）", null);
                overlay.invalidate();
                // V10.40：第三方直连现在走 VideoView/LibVLC，直连失败必须在这里回退本地代理，
                // 否则会一直重试失败直连（原回退逻辑只在 IJK 的 onError 里）。
                if (thirdDirect) {
                    onDirectFailed();
                    playErr = 0;
                    ui.postDelayed(new Runnable() {
                        public void run() { if (!isFinishing()) reconnect(); }
                    }, 600);
                    return true;
                }
                // 前两次静默重连（偶发的 CDN 抖动），之后停在错误提示上，
                // 免得 5 秒一轮的重连风暴把日志刷满、用户也看不到原因。
                if (playErr <= 2) {
                    ui.postDelayed(new Runnable() {
                        public void run() {
                            if (!isFinishing()) reconnect();
                        }
                    }, 3000);
                } else {
                    overlay.show();
                    bumpOverlay();
                }
                return true;
            }
        });
        root.addView(video);

        // V10.13：初始化 IJK 软解播放器。so 加载失败时自动退回 VideoView，
        // 保证老电视上即使 native 库不兼容也不会白屏。
        try {
            soft = new SoftPlayer(this);
            soft.setListener(new SoftPlayer.Listener() {
                public void onPrepared(int w, int h) {
                    Diag.step("IJK onPrepared " + w + "x" + h + " / 已推 " + (Diag.bytes / 1024) + "KB");
                    if (playErr > 0) { playErr = 0; Diag.err = ""; }
                    overlay.invalidate();
                }
                public void onFirstFrame() { Diag.step("IJK 首帧上屏"); }
                public void onBuffering(int what) { Diag.step("IJK 缓冲 " + what); }
                public void onError(int what, int extra) {
                    // V10.45：切内核/重连窗口内的旧内核错误直接吞掉，避免触发重连重入导致 native 崩溃
                    if (switchingCore || System.currentTimeMillis() < suppressPlayerErrorsUntil) return;
                    buffering = false;
                    playErr++;
                    Diag.fail("IJK 播放器错误 what=" + what + " extra=" + extra
                            + "（第 " + playErr + " 次）", null);
                    overlay.invalidate();
                    // V10.38：第三方直连首次失败 → 记入回退表并重连（改走本地代理），
                    // 不再重试直连，避免两套线路来回震荡。
                    if (thirdDirect) {
                        onDirectFailed();
                        playErr = 0;
                        ui.postDelayed(new Runnable() {
                            public void run() { if (!isFinishing()) reconnect(); }
                        }, 600);
                        return;
                    }
                    // V10.15：失败时立即弹出并常驻错误层，盖住冻结的旧帧
                    bumpOverlay();
                    if (playErr <= 2) {
                        ui.postDelayed(new Runnable() {
                            public void run() { if (!isFinishing()) reconnect(); }
                        }, 3000);
                    }
                }
            });
            soft.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(soft);
            soft.setVisibility(View.GONE);
            Diag.log("IJK 软解内核已就绪");
        } catch (Throwable t) {
            Diag.fail("IJK 初始化失败，退回系统播放器", t);
            softMode = false;   // so 加载失败，强制用 VideoView
        }

        home = new HomeScreen(this);
        chScreen = new ChannelScreen(this);
        guide = new GuideScreen(this);
        settings = new SettingsScreen(this);

        addScreen(home);
        addScreen(chScreen);
        addScreen(guide);
        addScreen(settings);

        // VOD-GATE：总开关关闭时，点播四页与播放器完全不创建、不挂载。
        // 直播体系的对象图里不存在任何点播 View，从根上杜绝卡顿与误触发。
        if (Prefs.vodEnabled()) buildVodUi();

        // V10.14：取消左侧菜单栏，首页成为唯一枢纽（已移除 Nav）。

        overlay = new PlayerOverlay(this);
        overlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setVisibility(View.GONE);
        root.addView(overlay);

        overlay.setCb(new PlayerOverlay.Cb() {
            public void onChannelClick() { openChannelSheet(); }
            public void onQualityClick() { openQualityPicker(); }
            public void onLineClick() { openLinePicker(); }
            public void onKey(int keyCode) {
                if (playerMode) handlePlayerKey(keyCode, null);
                else if (listSheetOpen) listSheet.handleKey(keyCode, null);
                else if (epgSheetOpen) epgSheet.handleKey(keyCode, null);
            }
        });

        // V10.14：弹出面板放在最上层
        listSheet = new ListSheet(this);
        listSheet.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        listSheet.setVisibility(View.GONE);
        root.addView(listSheet);

        epgSheet = new EpgSheet(this);
        epgSheet.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        epgSheet.setVisibility(View.GONE);
        root.addView(epgSheet);

        inputScreen = new InputScreen(this);
        inputScreen.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        inputScreen.setVisibility(View.GONE);
        root.addView(inputScreen);

        controlHud = new ControlHud(this);
        controlHud.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        controlHud.setVisibility(View.GONE);
        controlHud.setCb(new ControlHud.Cb() {
            public void onAction(int index) { onControlAction(index); }
            public void onSeek(int minutes) { seekHint(minutes); }
            public void onBack() { closeControlHud(); }
        });
        root.addView(controlHud);

        // V10.31：页内 UA 输入框。位置由 SettingsScreen 按当前面板几何设置。
        // V10.44：去掉 EditText 自带圆角描边（原来与 Canvas 画的外框重叠成一大一小两个框），
        // 背景留空由卡片统一绘制，焦点框也只用 Canvas 的单层描边。
        uaEditBgNormal = null;
        uaEditBgFocus = null;
        uaInlineEdit = new EditText(this);
        uaInlineEdit.setTextColor(Color.WHITE);
        uaInlineEdit.setHintTextColor(0xFF6E6E73);
        uaInlineEdit.setTextSize(12f);
        uaInlineEdit.setSingleLine(true);
        uaInlineEdit.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        uaInlineEdit.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
        uaInlineEdit.setBackground(null);
        uaInlineEdit.setVisibility(View.GONE);
        root.addView(uaInlineEdit, new FrameLayout.LayoutParams(0, 0));

        msg = new MsgView(this);
        msg.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(msg);

        // V10.30：H5E 提示由推片线程判定，统一切回 UI 线程显示。
        LiveProxy.setH5eNotice(new Runnable() {
            public void run() {
                ui.post(new Runnable() {
                    public void run() {
                        toast("网络波动，调整为 H5E 播放不完美，等待网络恢复");
                    }
                });
            }
        });

        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        setContentView(root);
        installImeWatcher();
    }

    /** VOD-GATE：仅在总开关开启时调用。创建并挂载点播四页 + 独立播放器，实例与直播隔离。 */
    private void buildVodUi() {
        vodBrowse = new VodBrowseScreen(this);
        vodDetail = new VodDetailScreen(this);
        vodSources = new VodSourceScreen(this);
        vodList = new VodListScreen(this);
        addScreen(vodBrowse);
        addScreen(vodDetail);
        addScreen(vodSources);
        addScreen(vodList);

        // 点播独立 VideoView + HUD（不触碰直播状态机）
        vodVideo = new VideoView(this);
        vodVideo.setFocusable(false);
        vodVideo.setFocusableInTouchMode(false);
        FrameLayout.LayoutParams vvp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        vvp.gravity = Gravity.CENTER;
        vodVideo.setLayoutParams(vvp);
        vodVideo.setOnPreparedListener(new android.media.MediaPlayer.OnPreparedListener() {
            public void onPrepared(android.media.MediaPlayer mp) { vodHud.invalidate(); }
        });
        vodVideo.setOnCompletionListener(new android.media.MediaPlayer.OnCompletionListener() {
            public void onCompletion(android.media.MediaPlayer mp) {
                toast("播放结束");
                exitVodPlayer();
            }
        });
        vodVideo.setOnErrorListener(new android.media.MediaPlayer.OnErrorListener() {
            public boolean onError(android.media.MediaPlayer mp, int what, int extra) {
                Diag.log("VOD 播放失败 what=" + what + " extra=" + extra
                        + (vodStream == null ? "" : " host=" + hostOf(vodStream.url)));
                toast("该线路无法播放（系统播放器不支持该流，后续 Media3 解决）· 试试其它线路");
                exitVodPlayer();
                return true;
            }
        });
        root.addView(vodVideo);
        vodVideo.setVisibility(View.GONE);

        vodHud = new VodPlayerHud(this);
        vodHud.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        vodHud.setVisibility(View.GONE);
        root.addView(vodHud);
        vodHud.setCb(new VodPlayerHud.Cb() {
            public void togglePause() {
                if (vodVideo.isPlaying()) vodVideo.pause(); else vodVideo.start();
            }
            public void seek(int deltaMs) {
                int p = vodVideo.getCurrentPosition() + deltaMs;
                if (p < 0) p = 0;
                vodVideo.seekTo(p);
            }
            public void exit() { exitVodPlayer(); }
            public boolean playing() { return vodVideo.isPlaying(); }
            public int position() { return vodVideo.getCurrentPosition(); }
            public int duration() { return vodVideo.getDuration(); }
        });
    }

    /** VOD-GATE：点播功能是否真正激活（总开关开且组件已挂载）。 */
    private boolean vodOn() {
        return Prefs.vodEnabled() && vodBrowse != null && vodVideo != null;
    }

    /** VOD-GATE：供首页/设置判断点播总开关。 */
    boolean vodEnabled() { return Prefs.vodEnabled(); }

    /** VOD-GATE：开关切换后重建 Activity，使点播组件挂载/卸载与开关一致（彻底生效）。 */
    void restartForVodToggle() {
        toast(Prefs.vodEnabled() ? "点播已开启 · 正在重启生效" : "点播已关闭 · 正在重启生效");
        // 若正在点播播放，先停掉独立播放器，避免重建前残留解码。
        if (vodPlaying()) {
            try { vodVideo.stopPlayback(); } catch (Throwable ignore) {}
            vodVideo.setVisibility(View.GONE);
            vodHud.setVisibility(View.GONE);
        }
        ui.postDelayed(new Runnable() {
            public void run() {
                if (isFinishing()) return;
                recreate();
            }
        }, 600L);
    }

    /**
     * V10.44：全局监听软键盘高度。系统 adjustResize 生效时窗口自身会缩小；
     * 若键盘以悬浮方式弹出（窗口未缩小），则把输入面板/设置面板整体上移，收起后恢复。
     */
    private int imeInsetPx = 0;

    private void installImeWatcher() {
        root.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            public void onGlobalLayout() {
                measureImeInset();
            }
        });
    }

    private void measureImeInset() {
        android.graphics.Rect r = new android.graphics.Rect();
        getWindow().getDecorView().getWindowVisibleDisplayFrame(r);
        int decorH = getWindow().getDecorView().getHeight();
        int diff = decorH - r.bottom;
        // 排除底部导航栏等常驻遮挡（键盘通常占屏高 1/6 以上）
        int inset = diff > decorH / 6 ? diff : 0;
        if (Math.abs(inset - imeInsetPx) < 2) return;
        imeInsetPx = inset;
        if (inputScreen != null) inputScreen.setImeInset(inset);
        // V10.56：InputScreen 是全屏浮层，自带 applyImeShift 让焦点输入框露出，
        // 底层设置页不该跟着重排（否则背景整体上移/压缩、视觉跳动）。
        // 只有设置页自身的 UA 内联输入框（画在面板里、非弹窗）才需要底层跟随键盘避让。
        if (settings != null) settings.setImeInset(uaInlineVisible() ? inset : 0);
    }

    private final Runnable imePoke = new Runnable() {
        public void run() { measureImeInset(); }
    };

    /** V10.44：输入法弹出/收起后主动多次测量（悬浮键盘不触发窗口重排时也能生效）。 */
    void pokeIme() {
        ui.post(imePoke);
        ui.postDelayed(imePoke, 150);
        ui.postDelayed(imePoke, 350);
        ui.postDelayed(imePoke, 700);
    }

    private void addScreen(Screen s) {
        s.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        s.setVisibility(View.GONE);
        root.addView(s);
    }

    private Screen screenView() {
        switch (screen) {
            case S_CH: return chScreen;
            case S_GUIDE: return guide;
            case S_SET: return settings;
            case S_VOD: return vodOn() ? (vodPlayingDetail ? vodDetail : vodBrowse) : home;
            case S_VOD_SRC: return vodOn() ? vodSources : home;
            case S_VOD_LIST: return vodOn() ? vodList : home;
            default: return home;
        }
    }

    /* ==================== 页面切换 ==================== */

    private boolean pendingSearch = false;

    /** V10.43：首页「搜索」按钮 → 进入频道页并直接聚焦搜索胶囊、弹出输入框。 */
    void showChannelSearch() {
        if (playerMode) return;
        pendingSearch = true;
        showScreen(S_CH);
    }

    void showScreen(int s) {
        if (playerMode) return;
        if (s == screen && screenView().hasFocus()) return;

        screen = s;
        home.setVisibility(s == S_HOME ? View.VISIBLE : View.GONE);
        chScreen.setVisibility(s == S_CH ? View.VISIBLE : View.GONE);
        guide.setVisibility(s == S_GUIDE ? View.VISIBLE : View.GONE);
        settings.setVisibility(s == S_SET ? View.VISIBLE : View.GONE);
        // VOD-GATE：总开关关闭时不引用点播组件（它们根本未创建）。
        if (vodOn()) {
            vodBrowse.setVisibility(s == S_VOD && !vodPlayingDetail ? View.VISIBLE : View.GONE);
            vodDetail.setVisibility(s == S_VOD && vodPlayingDetail ? View.VISIBLE : View.GONE);
            vodSources.setVisibility(s == S_VOD_SRC ? View.VISIBLE : View.GONE);
            vodList.setVisibility(s == S_VOD_LIST ? View.VISIBLE : View.GONE);
        }
        overlay.setVisibility(View.GONE);

        Screen v = screenView();
        v.setVisibility(View.VISIBLE);
        if (s == S_HOME) home.onEnter(Prefs.homeFocus());
        if (s == S_CH) {
            if (pendingSearch) { pendingSearch = false; chScreen.onEnterSearch(); }
            else chScreen.onEnterScreen();
        }
        if (s == S_GUIDE) guide.onEnterScreen();
        if (s == S_SET) settings.onEnterScreen();
        if (vodOn()) {
            if (s == S_VOD && !vodPlayingDetail) vodBrowse.onEnter();
            if (s == S_VOD_SRC) vodSources.onEnter();
            if (s == S_VOD_LIST) vodList.requestFocus();
        }
        v.requestFocus();
    }

    /** 首页「点播」入口：强制从发现页进入（复位详情标志）。VOD-GATE：关闭时忽略。 */
    void enterVod() {
        if (!vodOn()) { toast("点播功能未开启 · 设置 → 点播 → 开启后重启"); return; }
        vodPlayingDetail = false;
        showScreen(S_VOD);
    }

    /** 源管理页来源：从哪进就回哪（发现页 / 设置页）。 */
    private int vodSrcFrom = S_VOD;

    /** 发现页右上角 / 设置页「点播源管理」→ 独立源管理页。 */
    void showVodSources() {
        if (!vodOn() || playerMode || vodPlaying()) return;
        vodSrcFrom = screen;   // 原路返回原则：记住进入前的页面
        showScreen(S_VOD_SRC);
    }

    /** 源管理页返回：原路回到进入页；仅从发现页进入时才重载目录。 */
    void backFromVodSources() {
        if (!vodOn()) return;
        boolean fromVod = vodSrcFrom == S_VOD;
        if (fromVod) vodPlayingDetail = false;
        showScreen(fromVod ? S_VOD : vodSrcFrom);
        if (fromVod) vodBrowse.reload();
        else if (vodSrcFrom == S_SET) settings.requestFocus();
    }

    /** VOD-P4：搜索/字幕共用 S_VOD_LIST，返回值来源：true=从详情页进（字幕），false=从发现页进（搜索）。 */
    private boolean vodListFromDetail = false;

    /** VOD-P4：发现页「搜索」→ 输入关键词 → 跨全部启用 addon 搜索。 */
    void showVodSearch() {
        if (!vodOn()) return;
        promptInputNoLabel("搜索点播", "", "text", "搜索", new InputScreen.Cb() {
            public void onDone(String text) {
                if (text == null || text.trim().length() == 0) { toast("请输入关键词"); return; }
                vodListFromDetail = false;
                showScreen(S_VOD_LIST);
                vodList.showSearch(text.trim());
            }
            public void onCancel() {}
        });
    }

    /** VOD-P4：详情页「字幕」→ 跨全部启用 addon 取字幕轨道。 */
    void showVodSubtitles(Vod.Item it) {
        if (!vodOn()) return;
        vodListFromDetail = true;
        showScreen(S_VOD_LIST);
        vodList.showSubtitles(it);
    }

    /** 字幕页选择完成 → 回详情页。 */
    void backFromVodSubtitles() {
        vodPlayingDetail = true;
        showScreen(S_VOD);
        if (vodDetail != null) vodDetail.requestFocus();
    }

    /** VOD-P4：源管理页的操作菜单（复用 ListSheet 半屏面板）。 */
    void showVodSourceMenu(String[] labels, ListSheet.Cb cb) {
        listSheet.show("源管理", labels, 0, cb);
        listSheet.requestFocus();
    }

    /** 返回首页：焦点回到离开首页时的按钮（原路层级返回）。 */
    void goHome() {
        if (playerMode) { exitPlayer(); return; }
        if (vodPlaying()) { exitVodPlayer(); return; }
        // VOD-P2：离开点播域时复位详情页标志，下次进入默认落在发现页
        if (screen == S_VOD) vodPlayingDetail = false;
        showScreen(S_HOME);
    }

    /** 首页按钮被选中时记住位置，供原路返回恢复。 */
    void rememberHomeFocus(int i) { Prefs.homeFocus(i); }

    /* ==================== VOD-P2：点播导航与播放 ==================== */

    /** 点播详情/发现页切换标志；true=当前显示详情页。 */
    private boolean vodPlayingDetail = false;
    /** 当前正在点播的条目/分集/线路，退出播放后回详情页用。 */
    private Vod.Item vodItem = null;
    private Vod.Video vodVideoItem = null;
    private Vod.Stream vodStream = null;

    /** 发现页确定 → 打开详情页。 */
    void showVodDetail(Vod.Item it) {
        if (!vodOn() || it == null) return;
        vodPlayingDetail = true;
        vodDetail.open(it);
        // 强制重建显隐（showScreen 在同屏且已持焦时会提前返回）
        vodBrowse.setVisibility(View.GONE);
        vodDetail.setVisibility(View.VISIBLE);
        vodDetail.requestFocus();
    }

    /** 详情页返回 → 发现页。 */
    void backToVodBrowse() {
        if (!vodOn()) return;
        vodPlayingDetail = false;
        vodBrowse.setVisibility(View.VISIBLE);
        vodDetail.setVisibility(View.GONE);
        vodBrowse.onEnter();
        vodBrowse.requestFocus();
    }

    interface VodPlayCb { void onPick(Vod.Stream s); }

    /** 线路选择：复用 ListSheet 半屏弹层。 */
    void pickVodStream(final Vod.Item item, List<Vod.Stream> streams, Vod.Video v, final VodPlayCb cb) {
        if (!vodOn()) return;
        if (streams == null || streams.isEmpty()) { toast("该源暂无可用线路"); return; }
        vodPendingStreams = streams;
        String[] labels = new String[streams.size()];
        for (int i = 0; i < streams.size(); i++) {
            Vod.Stream s = streams.get(i);
            String n = s.name.length() > 0 ? s.name : ("线路 " + (i + 1));
            String origin = (s.providerId != null && s.providerId.length() > 0)
                    ? s.providerId : (s.addonUrl != null && s.addonUrl.length() > 0
                        ? hostOf(s.addonUrl) : "");
            labels[i] = n + (origin.length() > 0 ? " · " + origin : "");
        }
        listSheet.show("选择播放线路", labels, 0, new ListSheet.Cb() {
            public void onPick(int index) {
                listSheet.close();
                Vod.Stream chosen = null;
                // pickVodStream 的 streams 通过字段传递（见下）
                if (vodPendingStreams != null && index >= 0 && index < vodPendingStreams.size())
                    chosen = vodPendingStreams.get(index);
                if (chosen != null && cb != null) cb.onPick(chosen);
            }
            public void onCancel() { listSheet.close(); }
        });
    }

    private List<Vod.Stream> vodPendingStreams = null;

    private static String hostOf(String url) {
        try {
            String u = url.replaceFirst("^https?://", "");
            int slash = u.indexOf('/');
            return slash > 0 ? u.substring(0, slash) : u;
        } catch (Throwable t) { return url; }
    }

    /** 真正起播：独立 VideoView + HUD，保存进度，不触碰直播播放器。 */
    void playVodStream(final Vod.Item item, Vod.Video v, Vod.Stream s) {
        if (!vodOn() || s == null || item == null) return;
        if (s.url == null || s.url.length() == 0) {
            // ytId/externalUrl 是协议保留字段，本阶段未接入 YouTube/外部播放器，提示而非崩溃
            toast("该线路需要外部播放器（暂未支持）");
            return;
        }
        vodItem = item;
        vodVideoItem = v;
        vodStream = s;
        if (v != null && v.id.length() > 0) {
            Vod.Progress pr = VodRepo.getProgress(item.id, v.id);
            vodResumeMs = pr.positionMs;
        } else {
            vodResumeMs = 0;
        }
        screen = S_VOD;
        home.setVisibility(View.GONE);
        chScreen.setVisibility(View.GONE);
        guide.setVisibility(View.GONE);
        settings.setVisibility(View.GONE);
        vodBrowse.setVisibility(View.GONE);
        vodDetail.setVisibility(View.GONE);
        overlay.setVisibility(View.GONE);
        vodVideo.setVisibility(View.VISIBLE);
        vodHud.setVisibility(View.VISIBLE);
        String title = v != null && v.title.length() > 0 ? item.name + " · " + v.title : item.name;
        vodHud.setInfo(title, s.name, v == null ? -1 : epIndex(item, v));
        vodHud.requestFocus();
        try {
            final int resume = (int) vodResumeMs;
            // listener 必须先于 setVideoURI 设置，避免 prepare 完成早于注册导致续播丢失
            vodVideo.setOnPreparedListener(new android.media.MediaPlayer.OnPreparedListener() {
                public void onPrepared(android.media.MediaPlayer mp) {
                    Diag.log("VOD 起播成功 " + (vodStream == null ? "" : hostOf(vodStream.url))
                            + " duration=" + mp.getDuration());
                    if (resume > 0) vodVideo.seekTo(resume);
                    vodHud.invalidate();
                }
            });
            Uri uri = Uri.parse(s.url);
            Map<String, String> hdr = parseHeaderMap(s.headers);
            vodVideo.setVideoURI(uri, hdr);
            vodVideo.start();
        } catch (Throwable t) {
            Diag.log("VOD 启动异常 " + t.getClass().getSimpleName());
            toast("点播启动失败");
            exitVodPlayer();
        }
    }

    private long vodResumeMs = 0;

    private static int epIndex(Vod.Item item, Vod.Video v) {
        for (int i = 0; i < item.videos.size(); i++) if (item.videos.get(i) == v) return i;
        return -1;
    }

    /** 退出播放：保存进度 → 回到详情页。 */
    private void exitVodPlayer() {
        if (vodItem != null && vodVideo != null) {
            try {
                long pos = vodVideo.getCurrentPosition();
                long dur = vodVideo.getDuration();
                String vid = vodVideoItem == null ? "" : vodVideoItem.id;
                if (pos > 0 && dur > 0) {
                    boolean watched = pos >= dur * 0.95f;
                    VodRepo.saveProgress(vodItem.id, vid, watched ? 0 : pos, dur, watched);
                }
            } catch (Throwable ignore) {}
        }
        try { vodVideo.stopPlayback(); } catch (Throwable ignore) {}
        vodVideo.setVisibility(View.GONE);
        vodHud.setVisibility(View.GONE);
        vodPlayingDetail = vodItem != null;
        if (vodPlayingDetail) {
            vodDetail.setVisibility(View.VISIBLE);
            vodDetail.requestFocus();
        } else {
            showScreen(S_VOD);
        }
    }

    /** 点播播放态下接管返回键。VOD-GATE：总开关关闭时恒为 false。 */
    private boolean vodPlaying() {
        return vodOn() && vodVideo.getVisibility() == View.VISIBLE;
    }

    void toast(String s) {
        if (msg != null) msg.show(s);
    }

    /** --es vodplaytest 1：用 provider 线路直接起播，区分线路失效与 VideoView 能力问题。 */
    private void vodPlaySelfTest() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    final List<Vod.Stream> ps = VodProviderService.resolveOne(
                            VodRepo.PROVIDER_PV, "tt0111161", Vod.TYPE_MOVIE, null, null);
                    Diag.log("[VOD-PLAYTEST] provider streams=" + ps.size());
                    if (ps.isEmpty()) return;
                    VodService.probeAndSort(ps);
                    Vod.Stream pick = ps.get(0);
                    Diag.log("[VOD-PLAYTEST] 选中 " + hostOf(pick.url));
                    final Vod.Stream target = pick;
                    final Vod.Item it = new Vod.Item();
                    it.id = "tt0111161"; it.type = Vod.TYPE_MOVIE; it.name = "播放自检";
                    ui.post(new Runnable() {
                        public void run() { playVodStream(it, null, target); }
                    });
                } catch (Throwable t) {
                    Diag.log("[VOD-PLAYTEST] 异常 " + t.getClass().getSimpleName());
                }
            }
        }, "vod-playtest").start();
    }

    /** VOD-P3a：QuickJS 引擎加载冒烟。--es qjsselftest 1 触发，全程后台线程，不阻塞首屏。 */
    private void vodJsSelfTest() {
        VodJs.init(this);
        new Thread(new Runnable() {
            public void run() {
                try {
                    Diag.log("[QJS-SELFTEST] 等待引擎初始化...");
                    for (int i = 0; i < 100 && !VodJs.isReady(); i++) Thread.sleep(100);
                    if (!VodJs.isReady()) {
                        Diag.log("[QJS-SELFTEST] 引擎未就绪: " + VodJs.initError());
                        return;
                    }
                    Diag.log("[QJS-SELFTEST] 引擎就绪 version=" + VodJs.version());
                    String r = VodJs.eval("(1+1).toString()");
                    Diag.log("[QJS-SELFTEST] evaluate(1+1) = " + r + "（预期 2）");
                    String s = VodJs.eval("JSON.stringify({a:1,b:'x'})");
                    Diag.log("[QJS-SELFTEST] evaluate(JSON) = " + s);
                    // 冒烟：加载 bridge.js 并验证 console/fetch 桥接存在
                    String bridge = VodJs.readBridgeAsset();
                    String probe = VodJs.eval(bridge + "\ntypeof __vodFetch + ',' + typeof fetch + ',' + typeof atob");
                    Diag.log("[QJS-SELFTEST] bridge probe = " + probe + "（预期 function,function,function）");
                    String mock = VodJs.callProvider(
                            "module.exports={getStreams:function(){return Promise.resolve("
                                    + "[{url:'https://x.test/a.m3u8',name:'mock'}]);}};",
                            "id", "movie", null, null);
                    Diag.log("[QJS-SELFTEST] callProvider mock = " + mock);
                    Diag.log("[QJS-SELFTEST] 完成 ✓");
                } catch (Throwable t) {
                    Diag.fail("[QJS-SELFTEST] 异常", t);
                }
            }
        }, "vod-js-selftest").start();
    }

    /* ===== V10.31：User Agent 页内编辑支持 ===== */

    boolean uaInlineVisible() {
        return uaInlineEdit != null && uaInlineEdit.getVisibility() == View.VISIBLE;
    }

    void showUaInline(String initial) {
        if (uaInlineEdit == null) return;
        uaInlineEdit.setText(initial == null ? "" : initial);
        uaInlineEdit.setSelection(uaInlineEdit.length());
        uaInlineEdit.setVisibility(View.VISIBLE);
        // V10.31：只显示焦点样式，不抢焦点、不弹软键盘；
        // 否则遥控器 BACK/方向键会被输入法抢占，无法到达下方按钮。
    }

    void layoutUaInline(float x, float y, float w, float h) {
        if (uaInlineEdit == null) return;
        FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) uaInlineEdit.getLayoutParams();
        if (p == null) {
            p = new FrameLayout.LayoutParams(0, 0);
            uaInlineEdit.setLayoutParams(p);
        }
        p.width = Math.round(w);
        p.height = Math.round(h);
        p.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
        p.setMargins(Math.round(x), Math.round(y), 0, 0);
        uaInlineEdit.setLayoutParams(p);
    }

    /** focus=true 时把焦点交给输入框；false 时回到设置页按钮焦点。默认不弹软键盘。 */
    void focusUaInline(boolean on) { focusUaInline(on, false); }

    /** showIme=true 仅在用户明确在当前值上按确定时调用。 */
    void focusUaInline(boolean on, boolean showIme) {
        if (uaInlineEdit == null) return;
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (on) {
            uaInlineEdit.setFocusable(true);
            uaInlineEdit.setFocusableInTouchMode(true);
            uaInlineEdit.requestFocus();
            if (showIme && im != null) {
                im.showSoftInput(uaInlineEdit, InputMethodManager.SHOW_IMPLICIT);
                pokeIme();
            }
        } else {
            if (im != null) im.hideSoftInputFromWindow(uaInlineEdit.getWindowToken(), 0);
            uaInlineEdit.clearFocus();
            uaInlineEdit.setFocusable(false);
            uaInlineEdit.setFocusableInTouchMode(false);
            if (settings != null) settings.requestFocus();
            pokeIme();
        }
    }

    String uaInlineText() {
        return uaInlineEdit == null ? "" : uaInlineEdit.getText().toString();
    }

    void setUaInlineText(String s) {
        if (uaInlineEdit == null) return;
        uaInlineEdit.setText(s == null ? "" : s);
        uaInlineEdit.setSelection(uaInlineEdit.length());
    }

    void hideUaInline() {
        if (uaInlineEdit == null) return;
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(uaInlineEdit.getWindowToken(), 0);
        uaInlineEdit.setVisibility(View.GONE);
        pokeIme();
    }

    /* ==================== 播放 ==================== */

    private void startProxy() {
        new Thread(new Runnable() {
            public void run() {
                try {
                    proxy = new LiveProxy();
                    proxy.start();
                    // V10.22：原版 HTTPDNS + 按 host 缓存。后台预热取票域名和三套 BK CDN，
                    // 后续换台直接命中缓存，不再每台重新做 DNS + HTTPDNS 串联。
                    Http.prewarm(new String[]{
                            "bkliveinfo.ysp.cctv.cn",
                            "bkhlsliveali-cdn.ysp.cctv.cn",
                            "hlsliveali-cdn.ysp.cctv.cn",
                            "live-dtocnc-cdn.ysp.cctv.cn"
                    });
                    final String key = Channels.ALL.get(playing).key;
                    if (BkChannel.supported(key)) {
                        try { BkChannel.playurls(key); } catch (Exception ignore) {}
                    }
                    proxyReady = true;
                    ui.post(new Runnable() {
                        public void run() {
                            playCurrent();
                            if (chScreen != null) chScreen.invalidate();
                        }
                    });
                } catch (final Throwable t) {
                    ui.post(new Runnable() {
                        public void run() { toast("代理启动失败：" + t.getMessage()); }
                    });
                }
            }
        }, "proxy-init").start();
    }

    Channels.Ch playingChannel() { return Channels.ALL.get(playing); }

    void playChannel(Channels.Ch ch) {
        if (ch == null) return;
        playing = Channels.indexOf(ch.key);
        Prefs.lastKey(ch.key);
        playErr = 0;
        Diag.reset();
        playCurrent();
    }

    /** V10.33：回看已结束节目。复用直播播放器与代理，仅换成 /replay.ts 长连接。 */
    void playReplay(Channels.Ch ch, long startSec, long endSec) {
        if (ch == null || proxy == null || !proxyReady) {
            toast("回看暂不可用");
            return;
        }
        // V10.42：第三方频道支持 catchup-source 回看（模板生成地址，LibVLC 直连）
        if (PlaylistRepo.custom(ch.key)) {
            playReplayCustom(ch, startSec, endSec);
            return;
        }
        playing = Channels.indexOf(ch.key);
        Prefs.lastKey(ch.key);
        playErr = 0;
        Diag.reset();
        PlayInfo.set("线路获取中…", "", false);
        prefetchAround(playing);
        proxy.cancelActive();
        streamKey = ch.key;
        String url = proxy.replayUrl(ch.key, Prefs.quality(), startSec, endSec);
        restartPlayer(Uri.parse(url), ch.key);
        if (playerMode) { overlay.show(); bumpOverlay(); }
        toast("回看 " + ch.name);
    }

    /** V10.42：第三方 catchup 回看——按 catchup-source 模板生成地址，交给 LibVLC 直连播放。 */
    void playReplayCustom(Channels.Ch ch, long startSec, long endSec) {
        if (ch == null) return;
        if (ch.catchup.length() == 0) {
            toast("该第三方源未提供回看地址（catchup）");
            return;
        }
        String url = Catchup.build(ch.catchup, startSec, endSec);
        if (url.length() == 0) {
            toast("该源回看模板无法展开");
            return;
        }
        playing = Channels.indexOf(ch.key);
        Prefs.lastKey(ch.key);
        playErr = 0;
        Diag.reset();
        PlayInfo.set("回看线路获取中…", "", false);
        prefetchAround(playing);
        proxy.cancelActive();
        streamKey = ch.key;
        thirdDirect = true;
        restartPlayer(Uri.parse(url), ch.key, PlaylistRepo.headersOf(ch.key), true);
        PlayInfo.set("第三方回看 · LibVLC", "", false);
        if (playerMode) { overlay.show(); bumpOverlay(); }
        toast("回看 " + ch.name);
    }

    void playCurrent() {
        // V10.17：换台/重连瞬间即给占位线路标签，避免残留上一频道的 H5E/BK（真实值由推片线程回填）
        PlayInfo.set("线路获取中…", "", false);
        if (devSrc != null) {
            prefetchAround(playing);
            streamKey = Channels.ALL.get(playing).key;
            restartPlayer(Uri.parse(devSrc), streamKey);
            return;
        }
        if (!proxyReady || proxy == null) return;
        final int idx = playing;
        prefetchAround(idx);
        proxy.cancelActive();
        String key = Channels.ALL.get(idx).key;
        Prefs.lastKey(key);
        streamKey = key;
        // V10.40 内核分流（修正 V10.38 的错误方向）：
        //   官方频道 → 本地代理 BK/H5E（解密在 Java 层），解码内核随用户选择（VideoView/IJK）。
        //   第三方频道 → 系统 VideoView（底层 LibVLC）直连 m3u8，全格式+音频+时间戳/SAR
        //                由 LibVLC 统一处理，不受内核选择影响。本机 IJK 缺 AC3/EAC3 解码器
        //                且音频输出无声，不能当第三方内核。
        boolean custom = PlaylistRepo.custom(key);
        String directUrl = custom ? PlaylistRepo.urlOf(key) : null;
        boolean fallback = key.equals(fallbackDirectKey);   // 该频道直连失败过 → 走代理兜底
        if (!fallback && custom && directUrl != null && directUrl.length() > 0) {
            thirdDirect = true;
            String hdr = PlaylistRepo.headersOf(key);
            Diag.step("第三方直连 LibVLC：" + key);
            restartPlayer(Uri.parse(directUrl), key, hdr, true);
            PlayInfo.set("第三方直连 · LibVLC", "", false);
        } else {
            thirdDirect = false;
            // 官方频道走代理（按内核选解码）；第三方直连失败回退也走代理，但强制 VideoView。
            restartPlayer(Uri.parse(proxy.streamUrl(key, Prefs.quality())), key);
        }
        if (playerMode) {
            overlay.show();
            bumpOverlay();
        }
        if (chScreen != null) chScreen.invalidate();
        if (home != null) home.invalidate();
    }

    /**
     * 重设播放器。
     *
     * 小米电视的 MiPlayer 内核是 LibVLC，`stopPlayback()` 之后立刻 `setVideoURI()+start()`
     * 会让它内部状态机来不及收尾 —— 真机日志里就是首片刚推入 25ms 就报
     * `what=100`(MEDIA_ERROR_SERVER_DIED)。这里把"设置新 URI"推迟一拍
     * （150ms，肉眼无感），并用 streamKey 守卫，期间又切台就作废这次重设。
     */
    private void restartPlayer(final Uri uri, final String key) {
        restartPlayer(uri, key, null, false);
    }

    /**
     * V10.38：重载支持第三方直连。headerSpec 为 null 时用 IJK 默认 UA；
     * direct=true 表示走 FFmpeg HLS 全功能直连（第三方 m3u8），否则是本地代理 TS。
     */
    private void restartPlayer(final Uri uri, final String key,
                               final String headerSpec, final boolean direct) {
        // V10.45：捕获本次操作代次。任何新的 stop/restart/切内核都会递增 playerGen，
        // 使本回调过期作废，杜绝两个在途回调对同一播放器并发 setDataSource/reset。
        final int gen = ++playerGen;
        buffering = true;
        ui.removeCallbacks(bufPoll);
        bufTries = 0;
        // V10.45：无条件停掉两套播放器。原实现只在 softMode 时停 IJK，
        // 从 IJK 切到系统内核时 softMode 已置 false → 旧 IJK 带着已销毁的 Surface 继续解码，
        // 是 native 崩溃（乃至重启）的直接触发点。soft.stop() 自身幂等且开销极低。
        try { video.stopPlayback(); } catch (Throwable ignore) {}
        if (soft != null) try { soft.stop(); } catch (Throwable ignore) {}
        ui.postDelayed(new Runnable() {
            public void run() {
                if (gen != playerGen || !key.equals(streamKey)) return;
                // V10.45：二次确认内核未被切换。btn 切换会在静默期后重新拉流，
                // 这里若发现仍处于静默期则放弃本次启动。
                if (switchingCore) return;
                // V10.40：第三方频道（直连或回退代理）一律用系统 VideoView/LibVLC。
                // 本机 IJK 缺 AC3/EAC3 音轨解码且 AudioTrack 无声，不能承载第三方。
                // 只有官方频道才按用户内核选择（VideoView 硬解 / IJK 软解容错）。
                boolean third = PlaylistRepo.custom(key);
                boolean useIjk = !third && softMode && soft != null;
                try {
                    if (useIjk) {
                        video.setVisibility(View.GONE);
                        soft.setVisibility(View.VISIBLE);
                        soft.setDataSource(uri.toString());
                        soft.start();
                    } else {
                        soft.setVisibility(View.GONE);
                        video.setVisibility(View.VISIBLE);
                        // 第三方直连：把播放列表 UA/Referer 注入系统播放器。
                        if (direct && headerSpec != null && headerSpec.length() > 0) {
                            video.setVideoURI(uri, parseHeaderMap(headerSpec));
                        } else {
                            video.setVideoURI(uri);
                        }
                        video.start();
                    }
                } catch (Throwable t) {
                    Diag.fail("播放器启动", t);
                }
                overlay.invalidate();
            }
        }, 150);
        ui.postDelayed(bufPoll, 500);
    }

    /** V10.38：第三方直连失败 → 该频道回退本地代理 streamDirect，下次重连/换台不再直连。 */
    private void onDirectFailed() {
        if (!thirdDirect || streamKey == null) return;
        thirdDirect = false;
        // V10.42：同台多线路 —— 先切下一条线路重试；全部失效才回退本地代理
        int cnt = PlaylistRepo.lineCount(streamKey);
        int cur = PlaylistRepo.lineSel(streamKey);
        if (cur + 1 < cnt) {
            PlaylistRepo.lineSel(streamKey, cur + 1);
            fallbackDirectKey = null;
            Diag.step("第三方直连失败，切换线路 " + (cur + 2) + "/" + cnt + "：" + streamKey);
            toast("直连失败 · 切换线路 " + (cur + 2) + "/" + cnt);
            return;
        }
        fallbackDirectKey = streamKey;
        Diag.step("第三方直连失败，回退本地代理：" + streamKey);
        toast("第三方直连失败 · 已自动回退代理线路");
    }

    /**
     * V10.40：把 headerSpec（"User-Agent: xxx|Referer: yyy|K: V"）解析成 VideoView 需要的 Map。
     * 与 PlaylistRepo.buildHeaders / SoftPlayer.parseHeaders 同样的格式约定。
     * 默认给一个普通 UA，避免 MiPlayer 用 stagefright UA 被部分源拒绝。
     */
    private static Map<String, String> parseHeaderMap(String spec) {
        Map<String, String> m = new HashMap<String, String>();
        m.put("User-Agent", "Mozilla/5.0 (Linux; Android 6.0)");
        if (spec != null && spec.length() > 0) {
            String[] parts = spec.split("\\|");
            for (String s : parts) {
                int c = s.indexOf(':');
                if (c > 0) {
                    String k = s.substring(0, c).trim();
                    String v = s.substring(c + 1).trim();
                    if (k.length() > 0 && v.length() > 0) m.put(k, v);
                }
            }
        }
        return m;
    }

    private int bufTries = 0;
    private int playErr = 0;

    /**
     * V10.41：播放看守。bufPoll 在缓冲结束（开始播放）后即停止调度，
     * 之后播放器若偶发一次 onError/写 Diag.err（其实仍在播），错误层就再没人清，
     * 于是"画面正常却一直挂信号中断"。这里每秒检查：真正在播就清掉残留 err。
     */
    private final Runnable playWatchdog = new Runnable() {
        public void run() {
            try {
                if (streamKey != null && !buffering && Diag.err != null && Diag.err.length() > 0) {
                    boolean useIjkNow = !PlaylistRepo.custom(currentKey()) && softMode && soft != null;
                    boolean playing = useIjkNow
                            ? (soft != null && soft.isPlaying() && soft.position() > 0)
                            : (video != null && video.isPlaying() && video.getCurrentPosition() > 0);
                    if (playing) {
                        Diag.clearTransientErr();
                        Diag.err = "";
                        overlay.invalidate();
                    }
                }
            } catch (Throwable ignore) {}
            ui.postDelayed(this, 1000);
        }
    };

    private final Runnable bufPoll = new Runnable() {
        public void run() {
            if (!buffering) return;
            if (++bufTries > 40) {
                buffering = false;
                if (Diag.err == null || Diag.err.length() == 0) {
                    Diag.err = "25 秒内没有收到数据（代理未推出画面）";
                }
                playErr++;
                overlay.show();
                bumpOverlay();
                overlay.invalidate();
                return;
            }
            // V10.40：第三方频道实际用 VideoView（即使 softMode=true 也不影响），
            // 必须按"当前频道实际内核"判断，否则直连时 soft.isPlaying() 恒 false → 误报信号中断。
            boolean useIjkNow = !PlaylistRepo.custom(currentKey()) && softMode && soft != null;
            boolean playingNow = useIjkNow
                    ? soft.isPlaying() && soft.position() > 0
                    : video.isPlaying() && video.getCurrentPosition() > 0;
            if (playingNow) {
                buffering = false;
                playErr = 0;
                // V10.39：播放器已在播 = 取流成功，无条件清除残留错误。
                // 原判断 `if (Diag.segs > 0)` 在第三方直连时永远不成立（直连不经过代理，
                // segs 恒 0），导致"画面正常却一直挂 6 秒无数据/信号中断提示"。
                Diag.clearTransientErr();
                Diag.err = "";
                overlay.invalidate();
                return;
            }
            // 诊断行是异步写入 Diag 的，首页不会自己重绘，这里顺带刷一下（1Hz 足够）
            if (home != null && (bufTries % 4 == 0
                    || (Diag.err != null && Diag.err.length() > 0))) {
                home.invalidate();
            }

            // 6 秒还没出画面：把原因先摆到屏幕上，但继续等（老 CPU 上首次握手可能更慢）
            if (bufTries == 24 && (Diag.err == null || Diag.err.length() == 0)) {
                Diag.err = "6 秒内没有收到数据";
                overlay.show();
                bumpOverlay();
                overlay.invalidate();
            }
            ui.postDelayed(this, bufTries > 24 ? 1000 : 250);
        }
    };

    boolean isBuffering() { return buffering; }

    /**
     * V10.45：串行化播放器内核切换。
     *
     * 切内核涉及两套 native 播放器 + 两个 SurfaceView 的可见性翻转，是最容易 native 崩溃的路径：
     * 旧实现直接在 UI 线程改 softMode 并 reconnect()，而此前 restartPlayer 的 150ms 延迟回调
     * 可能仍在途，两个回调对同一 IJK 实例并发 reset/setDataSource；加上 SurfaceView 置 GONE
     * 触发 surfaceDestroyed→setDisplay(null) 与 native window 绑定竞争，偶发崩溃乃至重启。
     *
     * 现在：静默期先停两套播放器并递增代次作废在途回调 → 切换内核并落盘 →
     * 延迟 400ms 让 native reset 与 Surface 生命周期收尾 → 再重新拉流，期间吞掉所有播放器错误。
     */
    void switchPlayerCore(final int core) {
        if (core != Prefs.CORE_SYSTEM && core != Prefs.CORE_IJK) return;
        if (soft == null && core == Prefs.CORE_IJK) {
            toast("IJK 内核不可用，保持系统内核");
            return;
        }
        if (switchingCore) return;   // 静默期内忽略重复切换
        switchingCore = true;
        playerGen++;                 // 作废所有在途 restartPlayer 回调
        suppressPlayerErrorsUntil = System.currentTimeMillis() + 1200L;
        try { video.stopPlayback(); } catch (Throwable ignore) {}
        if (soft != null) try { soft.stop(); } catch (Throwable ignore) {}
        overlay.invalidate();
        Prefs.playerCore(core);
        softMode = (core == Prefs.CORE_IJK) && soft != null;
        fallbackDirectKey = null;    // 切内核后重新尝试最优线路
        toast(softMode ? "已切换 IJK 内核 · 仅影响官方频道（第三方固定 LibVLC 直连）"
                : "已切换系统内核 · 仅影响官方频道解码");
        ui.postDelayed(new Runnable() {
            public void run() {
                switchingCore = false;
                if (!isFinishing()) playCurrent();
            }
        }, 400L);
    }

    void reconnect() {
        // V10.45：递增代次，作废此前所有挂起的 restartPlayer 延迟回调，
        // 保证同一时刻只有一个启动链在跑；吞掉旧内核 reset 期间上报的伪错误。
        playerGen++;
        suppressPlayerErrorsUntil = System.currentTimeMillis() + 700L;
        // V10.38：从 Prefs 同步内核设置（设置页切换只改了 Prefs，内存值可能过期）。
        // so 加载失败时强制系统内核，避免 IJK 不可用还去用它。
        softMode = (Prefs.playerCore() == Prefs.CORE_IJK) && soft != null;
        // 两个播放器都停：切内核时避免旧内核残留音频。
        try { video.stopPlayback(); } catch (Throwable ignore) {}
        if (soft != null) try { soft.stop(); } catch (Throwable ignore) {}
        playCurrent();
    }

    private void prefetchAround(int idx) {
        EpgRepo.prefetch(Channels.ALL.get(idx).key);
        if (idx + 1 < Channels.ALL.size()) EpgRepo.prefetch(Channels.ALL.get(idx + 1).key);
        if (PlaylistRepo.custom(Channels.ALL.get(idx).key)) return;
        // V10.11：后台预热相邻频道的 BK 取票（缓存 25 分钟）。
        // 换台时若命中缓存，可省掉 200~340ms 的同步 bkliveinfo 握手。
        // 只预热票、不下载首片（首片是直播滚动窗口，提前下会过期且序号对不上）。
        warmTicket(finalIdx(idx - 1));
        warmTicket(finalIdx(idx + 1));
    }

    private int finalIdx(int i) {
        int n = Channels.ALL.size();
        return (i + n) % n;
    }

    private void warmTicket(final int idx) {
        final String key = Channels.ALL.get(idx).key;
        if (PlaylistRepo.custom(key) || !BkChannel.supported(key)) return;
        new Thread(new Runnable() {
            public void run() {
                try { BkChannel.playurls(key); } catch (Throwable ignore) {}
            }
        }, "warm-ticket-" + key).start();
    }

    /**
     * V10.12：焦点逗留换台。
     *
     * 焦点停到一个频道后延迟 PREVIEW_DELAY_MS 才真正换台拉流；每次移动都
     * removeCallbacks 掉上一次的待执行任务，因此快速移动经过的频道不会触发，
     * 只有用户最终停留的频道才会换台。这既保留了「焦点即预览」的换台能力，
     * 又避免了旧 280ms 版本「每停一个频道就取流+重建播放器、互相 cancel」的卡顿。
     * 若用户关闭了预览开关，则完全不自动换台，只能靠确定键。
     */
    static final long PREVIEW_DELAY_MS = 900L;
    private int pending = -1;

    void previewChannel(Channels.Ch ch) {
        if (playerMode || !Prefs.preview()) return;
        int idx = Channels.indexOf(ch.key);
        ui.removeCallbacks(previewTask);
        if (idx < 0 || idx == playing) { pending = -1; return; }
        pending = idx;
        ui.postDelayed(previewTask, PREVIEW_DELAY_MS);
    }

    private final Runnable previewTask = new Runnable() {
        public void run() {
            if (playerMode || pending < 0 || pending == playing) return;
            int idx = pending;
            pending = -1;
            playChannel(Channels.ALL.get(idx));
        }
    };

    /** 确定键立即换台：清掉尚未触发的逗留预览，避免紧接着又换一次。 */
    void commitChannel(Channels.Ch ch) {
        ui.removeCallbacks(previewTask);
        pending = -1;
        if (!Channels.ALL.get(playing).key.equals(ch.key)) playChannel(ch);
    }

    /* ==================== 播放器 ==================== */

    void enterPlayer() {
        prevScreen = screen >= 0 ? screen : S_HOME;
        paused = false;
        controlHudOpen = false;
        if (controlHud != null) controlHud.setVisibility(View.GONE);
        playerMode = true;
        home.setVisibility(View.GONE);
        chScreen.setVisibility(View.GONE);
        guide.setVisibility(View.GONE);
        settings.setVisibility(View.GONE);
        overlay.setVisibility(View.VISIBLE);
        overlay.setAlpha(0f);
        overlay.show();
        bumpOverlay();
        if (!Channels.ALL.get(playing).key.equals(streamKey)) playCurrent();
        root.requestFocus();
    }

    private void exitPlayer() {
        playerMode = false;
        paused = false;
        controlHudOpen = false;
        epgSheetOpen = false;
        channelPickerOpen = false;
        channelSheetOpen = false;
        listSheetOpen = false;
        if (chScreen != null) { chScreen.onExitPicker(); chScreen.setVisibility(View.GONE); }
        if (epgSheet != null) epgSheet.setVisibility(View.GONE);
        if (listSheet != null) listSheet.setVisibility(View.GONE);
        if (controlHud != null) controlHud.setVisibility(View.GONE);
        overlay.setVisibility(View.GONE);
        screen = -1;
        // V10.27：原路返回——从哪个页面进入播放器，退出就回到哪个页面。
        showScreen(prevScreen >= 0 ? prevScreen : S_HOME);
    }

    private final Runnable hideOverlay = new Runnable() {
        public void run() {
            if (playerMode && !controlHudOpen && !listSheetOpen && !epgSheetOpen
                    && !guideSheetOpen && !channelSheetOpen) overlay.hide();
        }
    };

    private void bumpOverlay() {
        overlay.show();
        ui.removeCallbacks(hideOverlay);
        // V10.15：取流失败（Diag.err 非空）时错误层常驻，不得自动淡出，
        // 否则用户看到的就是停留在旧帧上的花屏。
        boolean failed = Diag.err != null && Diag.err.length() > 0;
        if (!failed) ui.postDelayed(hideOverlay, 4000);
    }

    /* ==================== V10.14：播放页弹出面板 ==================== */

    /** 菜单键：在当前频道下方 1/2 屏拉出节目单（半覆盖），不跳页。 */
    private void openEpgSheet() {
        if (epgSheetOpen) { closeEpgSheet(); return; }
        epgSheetOpen = true;
        ui.removeCallbacks(hideOverlay);
        overlay.show();
        epgSheet.open(new EpgSheet.Cb() {
            public void onPlay(EpgRepo.Program p) {
                // 有回放则播回放，否则回到该频道直播——当前源仅提供直播，直接定位频道并播放。
                closeEpgSheet();
                toast("播放 " + playingChannel().name + (p != null ? " · " + p.title : ""));
            }
            public void onClose() { closeEpgSheet(); }
        });
    }

    private void closeEpgSheet() {
        epgSheetOpen = false;
        if (epgSheet != null) epgSheet.close();
        bumpOverlay();
    }

    /** 菜单键：呼出电视指南 HUD，焦点落在当前频道当前节目。 */
    private void openGuideSheet() {
        if (guideSheetOpen) { closeGuideSheet(); return; }
        ui.removeCallbacks(hideOverlay);
        guideSheetOpen = true;
        guide.fromPlayer = true;
        guide.setRow(playing);
        guide.onEnterScreen();
        guide.setVisibility(View.VISIBLE);
        guide.requestFocus();
        overlay.setVisibility(View.GONE);
    }

    void closeGuideSheetPublic() { closeGuideSheet(); }

    /** V10.28：右键呼出频道列表——复用首页的 ChannelScreen HUD，焦点在「全部」分组当前频道。 */
    private void openChannelSheet() {
        if (channelSheetOpen) { closeChannelSheet(); return; }
        ui.removeCallbacks(hideOverlay);
        channelSheetOpen = true;
        chScreen.onEnterAsPicker();
        chScreen.setVisibility(View.VISIBLE);
        chScreen.requestFocus();
        overlay.setVisibility(View.GONE);
    }

    void closeChannelSheet() {
        channelSheetOpen = false;
        if (chScreen != null) { chScreen.onExitPicker(); chScreen.setVisibility(View.GONE); }
        overlay.setVisibility(View.VISIBLE);
        bumpOverlay();
    }

    private void closeGuideSheet() {
        guideSheetOpen = false;
        guide.fromPlayer = false;
        guide.setVisibility(View.GONE);
        overlay.setVisibility(View.VISIBLE);
        bumpOverlay();
    }

    /** 点击频道名：弹出频道列表，选择后换台。 */
    private void openChannelPicker() {
        channelPickerOpen = true;
        sheetMode = 1;
        final int sel = playing;
        String[] names = new String[Channels.ALL.size()];
        for (int i = 0; i < names.length; i++) {
            Channels.Ch c = Channels.ALL.get(i);
            names[i] = String.format("%02d  %s", c.no, c.name);
        }
        listSheetOpen = true;
        listSheet.show("频道列表", names, sel, new ListSheet.Cb() {
            public void onPick(int index) {
                closeListSheet();
                if (index != playing) playChannel(Channels.ALL.get(index));
            }
            public void onCancel() { closeListSheet(); }
        });
    }

    /** 信息键 / 点击清晰度标签：选择档位，变更则重新取流。 */
    private void openQualityPicker() {
        // V10.42：清晰度只作用于内置官方频道（BK/VDN 取流档位）
        if (PlaylistRepo.custom(currentKey())) {
            toast("第三方清晰度由播放源决定，不参与清晰度设置");
            return;
        }
        sheetMode = 2;
        String[] labels = Prefs.QUALITY_LABELS;
        int cur = 0;
        String q = Prefs.quality();
        for (int i = 0; i < Prefs.QUALITIES.length; i++) if (Prefs.QUALITIES[i].equals(q)) { cur = i; break; }
        listSheetOpen = true;
        listSheet.show("清晰度", labels, cur, new ListSheet.Cb() {
            public void onPick(int index) {
                String before = Prefs.quality();
                closeListSheet();
                if (!before.equals(Prefs.QUALITIES[index])) {
                    Prefs.quality(Prefs.QUALITIES[index]);
                    toast("清晰度 → " + Prefs.qualityLabel());
                    reconnect();
                    if (settings != null) settings.invalidate();
                }
            }
            public void onCancel() { closeListSheet(); }
        });
    }

    /** 点击线路标签：选择播放线路（BK优先H5E兜底 / 仅官网），变更则重新取流。 */
    private void openLinePicker() {
        // V10.42：第三方频道不参与 BK/H5E，改为选择它自己的线路（同台多 URL 聚合）
        if (PlaylistRepo.custom(currentKey())) {
            openThirdLinePicker();
            return;
        }
        sheetMode = 3;
        final String[] labels = {"BK 优先 · H5E 兜底（推荐）", "仅官网 H5E"};
        int cur = Prefs.lineMode();
        listSheetOpen = true;
        listSheet.show("播放线路", labels, cur, new ListSheet.Cb() {
            public void onPick(int index) {
                int before = Prefs.lineMode();
                closeListSheet();
                if (before != index) {
                    Prefs.lineMode(index);
                    toast("线路 → " + labels[index]);
                    if (settings != null) settings.invalidate();   // V10.28：显示同步更新
                    reconnect();
                }
            }
            public void onCancel() { closeListSheet(); }
        });
    }

    /** V10.42：第三方频道的线路选择（同台聚合的多条 URL）。 */
    private void openThirdLinePicker() {
        final String key = currentKey();
        final int n = PlaylistRepo.lineCount(key);
        if (n <= 1) {
            toast("该频道只有一条线路（第三方直连 · LibVLC）");
            return;
        }
        String[] labels = new String[n];
        for (int i = 0; i < n; i++) labels[i] = "线路 " + (i + 1) + (i == 0 ? "（主）" : "");
        int cur = PlaylistRepo.lineSel(key);
        sheetMode = 3;
        listSheetOpen = true;
        listSheet.show("第三方线路", labels, cur, new ListSheet.Cb() {
            public void onPick(int index) {
                closeListSheet();
                PlaylistRepo.lineSel(key, index);
                fallbackDirectKey = null;
                toast("线路 → " + (index + 1) + "/" + n);
                reconnect();
            }
            public void onCancel() { closeListSheet(); }
        });
    }

    private void closeListSheet() {
        listSheetOpen = false;
        channelPickerOpen = false;
        if (listSheet != null) listSheet.close();
        bumpOverlay();
    }

    private void adjustVolume(int dir) {
        if (audio == null) return;
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                dir > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI);
    }

    /* ==================== V10.27：播放控件 HUD 动作 ==================== */

    private void openControlHud() {
        if (!playerMode || controlHud == null) return;
        ui.removeCallbacks(hideOverlay);
        overlay.show();
        controlHudOpen = true;
        controlHud.open(new ControlHud.Cb() {
            public void onAction(int index) { onControlAction(index); }
            public void onSeek(int minutes) { seekHint(minutes); }
            public void onBack() { closeControlHud(); }
        });
    }

    private void closeControlHud() {
        controlHudOpen = false;
        if (controlHud != null) controlHud.close();
        overlay.setVisibility(View.VISIBLE);
        bumpOverlay();
    }

    private void onControlAction(int index) {
        switch (index) {
            case ControlHud.A_CHANNEL:
                controlHudOpen = false;
                controlHud.setVisibility(View.GONE);
                openChannelSheet();
                break;
            case ControlHud.A_LINE:
                controlHudOpen = false;
                controlHud.setVisibility(View.GONE);
                openLinePicker();
                break;
            case ControlHud.A_QUALITY:
                controlHudOpen = false;
                controlHud.setVisibility(View.GONE);
                openQualityPicker();
                break;
            case ControlHud.A_INFO:
                openMediaInfo();
                break;
            case ControlHud.A_EXTERNAL:
                launchExternalPlayer();
                break;
            case ControlHud.A_HW:
                switchPlayerCore(Prefs.CORE_SYSTEM);   // V10.45：走串行化切换，杜绝 native 竞态
                break;
            case ControlHud.A_SW:
                switchPlayerCore(Prefs.CORE_IJK);
                break;
            case ControlHud.A_FRAME:
                toggleAdaptiveFrame();
                break;
            case ControlHud.A_PROGRESS:
                toast("直播时移不可用 · 确定键回到实时画面");
                break;
            default:
                break;
        }
        if (controlHud != null) controlHud.invalidate();
    }

    /** 直播没有回看缓存，左右键只做时移标记提示，确定键回到实时。 */
    private void seekHint(int minutes) {
        toast(minutes > 0 ? "快进 " + minutes + " 分钟（直播无回看缓存）"
                : "回退 " + Math.abs(minutes) + " 分钟（直播无回看缓存）");
    }

    private void openMediaInfo() {
        Channels.Ch ch = playingChannel();
        String[] info = {
                "频道 · " + ch.name,
                "线路 · " + (PlayInfo.line == null ? "-" : PlayInfo.line),
                "分辨率 · " + (PlayInfo.quality == null ? "-" : PlayInfo.quality),
                "内核 · " + (PlaylistRepo.custom(ch.key)
                        ? (thirdDirect ? "系统 LibVLC · 第三方直连" : "系统 LibVLC · 代理回退")
                        : (softMode ? "IJK FFmpeg · 官方软解" : "系统 VideoView · 官方硬解")),
                "已推送 · " + (Diag.bytes / 1024) + " KB / " + Diag.segs + " 片",
                "播放列表 · " + (PlaylistRepo.custom(ch.key) ? "自定义" : "内置官方")
        };
        listSheetOpen = true;
        listSheet.show("媒体信息", info, -1, new ListSheet.Cb() {
            public void onPick(int index) { closeListSheet(); }
            public void onCancel() { closeListSheet(); }
        });
    }

    private void launchExternalPlayer() {
        try {
            android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            intent.setDataAndType(Uri.parse(proxy == null ? devSrc : proxy.streamUrl(currentKey(), Prefs.quality())),
                    "video/mp2t");
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(android.content.Intent.createChooser(intent, "选择外部播放器"));
        } catch (Throwable t) {
            toast("没有可用的外部播放器");
        }
    }

    private void toggleAdaptiveFrame() {
        boolean on = !Prefs.adaptiveFrame();
        Prefs.adaptiveFrame(on);
        float rate = 0f;
        try { rate = getWindowManager().getDefaultDisplay().getRefreshRate(); } catch (Throwable ignore) {}
        boolean applied = false;
        if (on && android.os.Build.VERSION.SDK_INT >= 30 && rate > 0f) {
            try {
                java.lang.reflect.Method m = getWindowManager().getDefaultDisplay().getClass()
                        .getMethod("setFrameRate", float.class, int.class);
                m.invoke(getWindowManager().getDefaultDisplay(), rate, 0);
                applied = true;
            } catch (Throwable ignore) {}
        }
        toast(on ? (applied ? "自适应帧率已开启 · " + rate + "Hz"
                    : "本系统不支持设置帧率 · 当前 " + rate + "Hz，按解码错误自动切换解码")
                : "自适应帧率已关闭");
    }

    /** 暂停＝冻结当前帧；恢复＝重新拉实时流（不缓存历史 TS）。 */
    private void togglePause() {
        if (!playerMode) return;
        paused = !paused;
        if (paused) {
            try {
                if (softMode && soft != null) soft.pause(); else video.pause();
            } catch (Throwable ignore) {}
            toast("已暂停 · 确定键恢复实时播放");
        } else {
            ui.removeCallbacks(previewTask);
            paused = false;
            reconnect();
            toast("已恢复实时播放");
        }
    }

    /* ==================== V10.43：本地播放列表导入 ==================== */

    private static final int REQ_STORAGE = 7002;

    /**
     * 从本地文件导入播放列表（V10.43）：
     * 系统文件选择器在电视上会丢焦点、遥控不可用，改为应用内文件浏览器；
     * 读取共享存储前请求 READ_EXTERNAL_STORAGE（targetSdk 23 旧版存储模型）。
     */
    void pickLocalPlaylist() {
        if (settings == null) return;
        if (android.os.Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        settings.openLocalFilePicker();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            if (grantResults != null && grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                if (settings != null) settings.openLocalFilePicker();
            } else {
                toast("未授权读取存储，无法浏览本地文件");
            }
        }
    }

    /**
     * 由应用内文件浏览器调用：校验扩展名与内容，复制到应用私有目录并生效。
     * 返回 null 表示已接受（异步加载中），否则返回错误文案。
     */
    String importLocalPlaylist(java.io.File src) {
        try {
            if (src == null || !src.isFile()) return "文件不存在";
            String lower = src.getName().toLowerCase();
            if (!(lower.endsWith(".m3u") || lower.endsWith(".m3u8") || lower.endsWith(".txt"))) {
                return "仅支持 m3u / m3u8 / txt 播放列表文件";
            }
            long len = src.length();
            if (len <= 0) return "文件为空";
            if (len > 20L * 1024 * 1024) return "文件过大（超过 20MB）";

            java.io.FileInputStream in = new java.io.FileInputStream(src);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            try {
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            } finally { try { in.close(); } catch (Throwable ignore) {} }
            byte[] data = bo.toByteArray();

            String body = new String(data, "UTF-8");
            List<Channels.Ch> parsed = PlaylistRepo.parse(body);
            if (parsed.isEmpty()) {
                // 常见中文源是 GBK/GB18030 编码，UTF-8 解析不到频道时再试一次
                String alt = new String(data, "GB18030");
                parsed = PlaylistRepo.parse(alt);
                if (!parsed.isEmpty()) body = alt;
            }
            if (parsed.isEmpty()) {
                return "文件内容不是有效的播放列表（未发现 #EXTINF 频道）";
            }

            // 归一化为 UTF-8 存入应用目录，后续加载不依赖外部文件与权限
            java.io.File f = new java.io.File(getFilesDir(), "local_" + System.currentTimeMillis() + ".m3u");
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            try {
                out.write(body.getBytes("UTF-8"));
            } finally { try { out.close(); } catch (Throwable ignore) {} }

            String name = src.getName();
            int dot = name.lastIndexOf('.');
            if (dot > 0) name = name.substring(0, dot);
            if (name.trim().length() == 0) name = "本地播放列表";
            List<Sources.Playlist> l = Sources.playlists();
            l.add(new Sources.Playlist(name, "file://" + f.getAbsolutePath(), false));
            Sources.savePlaylists(l);
            Sources.setActiveOnly(l.size() - 1);
            toast("已导入本地播放列表 · 正在加载");
            applyPlaylistChange();
            return null;
        } catch (Throwable t) {
            return "导入失败：" + t.getClass().getSimpleName();
        }
    }

    /** 供设置页调用：弹出文本输入面板（带类型校验）。 */
    void promptInput(String title, String initial, String validateType, InputScreen.Cb cb) {
        inputScreen.open(title, initial, validateType, cb);
    }

    /** V10.44：可自定义主按钮文案（如搜索页显示「搜索」）。 */
    void promptInput(String title, String initial, String validateType, String okLabel,
                     InputScreen.Cb cb) {
        inputScreen.open(title, initial, validateType, okLabel, cb);
    }

    /** V10.45：可隐藏输入框上方提示文字，避免与标题栏重复（搜索弹窗用）。 */
    void promptInputNoLabel(String title, String initial, String validateType, String okLabel,
                            InputScreen.Cb cb) {
        inputScreen.open(title, initial, validateType, okLabel, cb, false);
    }

    /** V10.55：自定义输入框上方提示文字（Header 编辑页显示格式说明；null 则隐藏避免与标题重复）。 */
    void promptInputWithHint(String title, String initial, String validateType, String hint,
                             InputScreen.Cb cb) {
        inputScreen.openWithHint(title, initial, validateType, hint, cb);
    }

    /** 名称 + URL 合并输入面板。 */
    void promptPair(String title, String nameInit, String urlInit, InputScreen.Cb2 cb) {
        inputScreen.openPair(title, nameInit, urlInit, cb);
    }

    /** V10.53：EPG 源输入面板——名称 + URL + 偏移量步进器。 */
    void promptEpg(String title, String nameInit, String urlInit, int offset, InputScreen.Cb3 cb) {
        inputScreen.openEpgPair(title, nameInit, urlInit, offset, cb);
    }

    /** 设置页：循环切换线路模式并重连。 */
    void openLinePickerFromSettings() {
        int next = (Prefs.lineMode() + 1) % 2;
        Prefs.lineMode(next);
        String[] labels = {"BK 优先 · H5E 兜底（推荐）", "仅官网 H5E"};
        toast("播放线路 → " + labels[next]);
        if (settings != null) settings.invalidate();
        if (playerMode) reconnect();
    }

    /** 首页上下键换台入口。 */
    void zapPublic(int delta) {
        if (playerMode) return;
        zap(delta);
        ui.removeCallbacks(previewTask);
    }

    private void zap(int delta) {
        int n = Channels.ALL.size();
        playing = (playing + delta + n) % n;
        Prefs.lastKey(Channels.ALL.get(playing).key);
        paused = false;
        playErr = 0;
        Diag.reset();
        playCurrent();
        bumpOverlay();
    }

    /* ==================== 节目单辅助 ==================== */

    String nowTitle(String key) {
        EpgRepo.Program p = EpgRepo.now(key);
        return p == null ? null : p.title;
    }

    String nowRange(String key) {
        EpgRepo.Program p = EpgRepo.now(key);
        if (p == null) return null;
        return GuideScreen.hhmm(p.start) + " - " + GuideScreen.hhmm(p.end);
    }

    String nextLine(String key) {
        EpgRepo.Program p = EpgRepo.next(key);
        if (p == null) return EpgRepo.isLoading(key) ? "接下来 · 正在获取节目单…" : "接下来 · 暂无节目单";
        return "接下来 · " + p.title + "   " + GuideScreen.hhmm(p.start);
    }

    EpgRepo.Program currentProgram() {
        return EpgRepo.now(playingChannel().key);
    }

    String qualityLabel() { return Prefs.qualityLabel(); }

    /** 循环切换清晰度并重连当前频道（播放界面信息键 / 设置页调用）。 */
    void cycleQuality() {
        // V10.42：清晰度只作用于内置官方频道取流（BK/VDN），第三方直连档位由源决定
        if (PlaylistRepo.custom(currentKey())) {
            toast("第三方清晰度由播放源决定，不参与清晰度设置");
            return;
        }
        String q = Prefs.nextQuality();
        toast("清晰度 → " + Prefs.qualityLabel());
        if (playerMode) reconnect();
        if (settings != null) settings.invalidate();
        if (overlay != null) overlay.invalidate();
    }

    /** V10.42：分类/频道改名与隐藏后，仅用缓存重建频道表（不发网络请求）。 */
    void reloadChannelsFromCache() {
        String wantKey = currentKey();
        PlaylistRepo.reapply();
        if (Channels.ALL.isEmpty()) return;
        int idx = Channels.indexOf(wantKey);
        boolean present = idx >= 0 && idx < Channels.ALL.size()
                && Channels.ALL.get(idx).key.equals(wantKey);
        if (!present) idx = 0;
        playing = Math.min(idx, Math.max(0, Channels.ALL.size() - 1));
        String key = Channels.ALL.get(playing).key;
        streamKey = key;
        Prefs.lastKey(key);
        if (chScreen != null) chScreen.onEnterScreen();
        if (guide != null) guide.onEnterScreen();
        if (home != null) home.invalidate();
        if (settings != null) settings.invalidate();
        if (!present) reconnect();     // 当前频道被隐藏/不见了 → 换台重连
    }

    /* ===== V10.52：启动编排（缓存优先起播 + 后台静默更新 + pop 过程/结果回显） ===== */

    private final Runnable silentUpdateTask = new Runnable() {
        public void run() { silentUpdateResources(); }
    };

    // V10.58/T4：EPG 自动更新（独立开关，不受播放列表 autoUpdate 影响）
    private final Runnable epgAutoUpdateTask = new Runnable() {
        public void run() { EpgRepo.autoRefreshAll(); }
    };

    void scheduleEpgAutoUpdate(long delay) {
        ui.removeCallbacks(epgAutoUpdateTask);
        if (!Prefs.epgAutoUpdate()) return;
        ui.postDelayed(epgAutoUpdateTask, delay);
    }

    /**
     * 启动资源编排：
     * - 缓存有效 / 内置官方：Channels.ALL 已是缓存表，立即可播，不弹提示、不等待；延迟后静默更新。
     * - 缓存失效：启动时才请求当前生效列表（过程条），拿到后立即定位可播，随后同样静默更新。
     */
    void bootstrapResources() {
        // V10.58/T4：EPG 自动更新独立调度，与播放列表加载并行、不阻塞起播
        scheduleEpgAutoUpdate(3500L);
        // V10.59：持续打开满 1 小时分批静默更新所有第三方资源 + 测速
        scheduleHourlySilent();
        Sources.Playlist p = Sources.currentPlaylist();
        final String wantedKey = currentKey();
        if (PlaylistRepo.hasUsableCache(p)) {
            // 缓存有效：init() 已 applyCustom 建表，playing 已按 lastKey 定位，直接可播。
            scheduleSilentUpdate(2500L);
        } else {
            // 缓存失效：必须联网拉取一次才能播，告知过程；不成功也保留内置表避免卡死。
            if (msg != null) msg.showProgress("正在加载播放列表…");
            PlaylistRepo.reload(new PlaylistRepo.Cb() {
                public void onDone(boolean custom, int count, String error) {
                    if (error != null) {
                        if (msg != null) msg.show("播放列表加载失败：" + error);
                        return;
                    }
                    playing = Channels.indexOf(wantedKey);
                    if (playing < 0) playing = 0;
                    Prefs.lastKey(wantedKey);
                    if (chScreen != null) chScreen.onEnterScreen();
                    if (guide != null) guide.onEnterScreen();
                    if (home != null) home.invalidate();
                    if (msg != null) msg.show(custom ? "播放列表已就绪 · " + count + " 路" : "已使用内置官方频道");
                    scheduleSilentUpdate(2500L);
                }
            });
        }
    }

    /** 延迟调度后台静默更新（可取消，避免切列表后旧任务误触发）。 */
    void scheduleSilentUpdate(long delay) {
        ui.removeCallbacks(silentUpdateTask);
        if (!Prefs.autoUpdate()) return;
        ui.postDelayed(silentUpdateTask, delay);
    }

    void cancelSilentUpdate() { ui.removeCallbacks(silentUpdateTask); }

    /* ===== V10.59：应用持续打开 1 小时后，分批静默更新所有第三方资源 + 测速 ===== */
    private final Runnable hourlySilentTask = new Runnable() {
        public void run() { batchedSilentRefresh(); }
    };

    /** 启动满 1 小时触发一次；全局开关关闭则不排定。 */
    void scheduleHourlySilent() {
        ui.removeCallbacks(hourlySilentTask);
        if (!Prefs.autoUpdate() && !Prefs.epgAutoUpdate()) return;
        ui.postDelayed(hourlySilentTask, 60L * 60L * 1000L);
    }

    void cancelHourlySilent() { ui.removeCallbacks(hourlySilentTask); }

    /**
     * V10.59：分批陆续更新（避免集中）——每隔 8 秒更新一个第三方播放列表，
     * 全部列表更新完后再触发一次当前生效列表测速。EPG 仍走按源开关的自动更新。
     */
    private void batchedSilentRefresh() {
        final List<Sources.Playlist> all = Sources.playlists();
        final List<Integer> targets = new ArrayList<Integer>();
        for (int i = 0; i < all.size(); i++) {
            Sources.Playlist p = all.get(i);
            if (PlaylistRepo.isBuiltin(p) || !p.autoUpdate) continue;
            targets.add(Integer.valueOf(i));
        }
        Diag.log("定时静默更新：待更新 " + targets.size() + " 个播放列表（分批）");
        if (Prefs.epgAutoUpdate()) EpgRepo.autoRefreshAll();
        final int[] cursor = {0};
        Runnable step = new Runnable() {
            public void run() {
                if (cursor[0] >= targets.size()) {
                    // 全部更新完：对当前生效列表静默测速（开关开启时）
                    if (Prefs.speedCheck()) startSpeedCheckCurrent(true);
                    Diag.log("定时静默更新完成");
                    return;
                }
                final int idx = targets.get(cursor[0]).intValue();
                cursor[0]++;
                PlaylistRepo.refreshOne(idx, new PlaylistRepo.Cb() {
                    public void onDone(boolean custom, int count, String error) {
                        Diag.log("定时更新列表[" + idx + "] "
                                + (error == null ? "成功 " + count + " 路" : "失败：" + error));
                        if (error == null && idx == Sources.plSel()) {
                            // 当前生效列表：重建频道表，不重连避免打断播放
                            reloadChannelsFromCache();
                        }
                        if (settings != null) settings.invalidate();
                    }
                });
                ui.postDelayed(this, 8000L);   // 分批间隔，避免集中请求
            }
        };
        ui.post(step);
    }

    /**
     * 后台静默更新当前生效播放列表：校验后覆盖、失败保留；不打断播放、不重连。
     * pop 走"过程 → 结果"两段，结果与播放列表更新用不同文案避免混淆。
     */
    void silentUpdateResources() {
        Sources.Playlist p = Sources.currentPlaylist();
        if (PlaylistRepo.isBuiltin(p)) return;   // 内置官方无需更新
        if (!p.autoUpdate) return;               // V10.59：该列表关闭了自动更新则跳过
        final String wantedKey = currentKey();
        if (msg != null) msg.showProgress("正在后台更新播放列表…");
        PlaylistRepo.refreshCurrent(new PlaylistRepo.Cb() {
            public void onDone(boolean custom, int count, String error) {
                if (error != null) {
                    if (msg != null) msg.show("已是最新 · 保留原数据");
                    return;
                }
                int idx = Channels.indexOf(wantedKey);
                playing = idx >= 0 ? idx : 0;
                Prefs.lastKey(wantedKey);
                if (chScreen != null) chScreen.onEnterScreen();
                if (guide != null) guide.onEnterScreen();
                if (home != null) home.invalidate();
                if (msg != null) msg.show("后台更新完成 · " + count + " 路");
                String bound = PlaylistRepo.takeBoundEpg();
                if (bound.length() > 0) refreshEpg();
                // V10.50：更新后静默后台测速（开关开启时）
                if (Prefs.speedCheck()) ui.postDelayed(new Runnable() {
                    public void run() { startSpeedCheckCurrent(true); }
                }, 1500L);
            }
        });
    }

    /** V10.50：隐藏失效频道开关切换后，按缓存重建频道表（含过滤）。 */
    void reapplyChannelTable() { reloadChannelsFromCache(); }

    /** V10.58/T5：隐藏失效频道开启时，若当前列表尚无测速结果则后台触发一次测速。 */
    void ensureSpeedForCurrent() {
        Sources.Playlist p = Sources.currentPlaylist();
        if (Sources.isBuiltinUrl(p.url)) return;   // 内置官方不测速
        String tag = StreamCheck.listTag(p.url);
        if (StreamCheck.lastCheckAt(tag) > 0) return;   // 已有结果，不重复测
        ui.postDelayed(new Runnable() {
            public void run() { startSpeedCheckCurrent(true); }
        }, 300L);
    }

    /** V10.50：对当前生效播放列表做后台测速（silent=true 不弹过程提示）。 */
    void startSpeedCheckCurrent(final boolean silent) {
        if (StreamCheck.running()) return;
        final Sources.Playlist p = Sources.currentPlaylist();
        if (Sources.isBuiltinUrl(p.url)) return;   // 内置官方频道不测速
        List<Channels.Ch> chans = Channels.ALL;
        String tag = StreamCheck.listTag(p.url);
        StreamCheck.check(chans, tag, silent, null, null,
                new StreamCheck.DoneCb() {
                    public void onDone(int alive, int dead, int total) {
                        if (total == 0) return;
                        if (!silent) toast("测速完成：可用 " + alive + " / 失效 " + dead);
                        if (Prefs.hideDead()) reapplyChannelTable();
                        if (settings != null) settings.invalidate();
                        if (chScreen != null) chScreen.invalidate();
                    }
                });
    }

    /** 设置页切换播放列表后立即生效。 */
    void applyPlaylistChange() { applyPlaylistChange(false); }

    /** V10.35：silent=true 时不弹"播放列表已生效"提示，供清除缓存等场景避免覆盖自身提示。 */
    void applyPlaylistChange(final boolean silent) {
        cancelSilentUpdate();   // V10.52：取消启动排定的静默更新，切列表走自己的加载链路
        final String wantedKey = currentKey();
        PlaylistRepo.reload(new PlaylistRepo.Cb() {
            public void onDone(boolean custom, int count, String error) {
                if (error != null) {
                    if (!silent) toast("播放列表加载失败：" + error);
                    return;
                }
                // V10.28：新列表若不含原来的频道，回退到列表首个频道，避免定位到错误的 index 0。
                int idx = Channels.indexOf(wantedKey);
                boolean present = idx >= 0 && idx < Channels.ALL.size()
                        && Channels.ALL.get(idx).key.equals(wantedKey);
                if (!present) idx = 0;
                playing = idx;
                String key = Channels.ALL.get(idx).key;
                Prefs.lastKey(key);
                streamKey = key;
                if (chScreen != null) chScreen.onEnterScreen();
                if (guide != null) guide.onEnterScreen();
                if (home != null) home.invalidate();
                if (settings != null) settings.invalidate();
                playErr = 0; Diag.reset(); reconnect();
                // V10.35：区分内置/第三方文案，与启动回调口径一致（问题2：原来两者都提示"已生效 N 路"）。
                if (!silent) {
                    toast(custom ? "播放列表已生效 · " + count + " 路" : "已使用内置官方频道");
                }
                // V10.42：播放列表自带 EPG（#EXTM3U url-tvg / #EXT-X-TV-URL）自动绑定后刷新节目单
                String bound = PlaylistRepo.takeBoundEpg();
                if (bound.length() > 0) {
                    toast("已绑定列表自带 EPG · " + bound);
                    refreshEpg();
                }
                // V10.50：列表更新后对当前生效列表静默后台测速（仅对当前列表）
                if (Prefs.speedCheck()) ui.postDelayed(new Runnable() {
                    public void run() { startSpeedCheckCurrent(true); }
                }, 2000L);
            }
        }, new PlaylistRepo.Cb() {
            // V10.60/B2：缓存命中已生效、网络刷新完成后的轻量回调——
            // 不重复 reconnect / toast / 测速调度，只把 playing 对齐到在播频道 key 并刷新 UI。
            public void onDone(boolean custom, int count, String error) {
                if (error != null) return;   // 缓存已生效，网络失败静默保留
                String key = streamKey != null && streamKey.length() > 0 ? streamKey : currentKey();
                int idx = Channels.indexOf(key);
                if (idx >= 0) { playing = idx; Prefs.lastKey(key); }
                if (chScreen != null) chScreen.onEnterScreen();
                if (guide != null) guide.onEnterScreen();
                if (home != null) home.invalidate();
                if (settings != null) settings.invalidate();
                String bound = PlaylistRepo.takeBoundEpg();
                if (bound.length() > 0) refreshEpg();
            }
        });
    }

    /** 清除 EPG / 播放列表 / 台标缓存。 */
    void clearCache() {
        EpgRepo.clearAll();
        PlaylistRepo.clearCache();
        LogoRepo.clearCache();
        StreamCheck.clearAll();   // V10.50：清除缓存时一并清除测速结果
        Http.clearDns();
        // V10.60/B5：缓存清空后时间戳也要清掉，详情页不再显示"旧的上次更新时间"；
        // 随后走自动更新流程重新拉取，成功时再写入新的时间戳。
        Sources.clearUpdateTimes(null);
        // 播放列表由 applyPlaylistChange→reload 重新拉取（成功时 toCache 写入新时间戳）。
        // EPG 的 prefetch 路径不写时间戳，补一次按开关的自动更新流程以写回新时间。
        scheduleEpgAutoUpdate(600L);
        // V10.35：reload 走静默模式，避免其回调的"播放列表已生效"覆盖"缓存已清除"提示。
        applyPlaylistChange(true);
        refreshEpg();
        toast("缓存已清除，正在重新加载");
    }

    /** V10.55：只清除全部 EPG 缓存（设置-管理电视指南-清除EPG缓存），不触碰播放列表/测速数据。 */
    void clearEpgCache() {
        EpgRepo.clearAll();
        Sources.clearUpdateTimes("ep");    // V10.60/B5：清 EPG 缓存同时清 ep 更新时间戳
        scheduleEpgAutoUpdate(600L);       // V10.60/B5：清后触发 EPG 自动更新写入新时间
        refreshEpg();
        toast("EPG 缓存已清除，正在重新加载");
    }

    void refreshEpg() {
        EpgRepo.clear();
        guide.prefetchAll();
        chScreen.prefetchVisible();
        ui.postDelayed(new Runnable() {
            public void run() {
                guide.invalidate();
                chScreen.invalidate();
            }
        }, 1200);
    }

    /* ==================== V10.44：节目单 / 播放列表（校验后覆盖，杜绝负更新） ==================== */

    /** 设置页「更新当前节目单」：只更新当前生效的 EPG 源，下载并校验有效后才覆盖缓存。 */
    void updateCurrentEpg() {
        if (msg != null) msg.showProgress("正在更新当前节目单…");
        EpgRepo.refreshCurrent(new EpgRepo.RefreshCb() {
            public void onDone(boolean ok, String message) {
                if (ok) {
                    toast("当前节目单已更新 · " + message);
                    if (guide != null) guide.invalidate();
                    if (chScreen != null) chScreen.invalidate();
                    if (home != null) home.invalidate();
                } else {
                    toast("当前节目单更新失败：" + message + "，已保留原有数据");
                }
                if (settings != null) settings.invalidate();
            }
        });
    }

    /** 管理电视指南「更新所有EPG」：逐个下载全部 EPG 源，成功才覆盖各自的本地缓存。 */
    void updateAllEpg() {
        if (msg != null) msg.showProgress("正在更新所有 EPG 源…");
        EpgRepo.refreshAll(new EpgRepo.RefreshCb() {
            public void onDone(boolean ok, String message) {
                toast(message);
                if (ok) {
                    if (guide != null) guide.invalidate();
                    if (chScreen != null) chScreen.invalidate();
                    if (home != null) home.invalidate();
                }
                if (settings != null) settings.invalidate();
            }
        });
    }

    /** 设置页「更新当前播放列表」：重新下载当前列表，解析出有效频道后才覆盖缓存。 */
    void updateCurrentPlaylist() {
        final String wantedKey = currentKey();
        if (msg != null) msg.showProgress("正在更新当前播放列表…");
        PlaylistRepo.refreshCurrent(new PlaylistRepo.Cb() {
            public void onDone(boolean custom, int count, String error) {
                if (error != null) {
                    toast(error.startsWith("内置") ? error
                            : "播放列表更新失败：" + error + "，已保留现有列表");
                    return;
                }
                int idx = Channels.indexOf(wantedKey);
                boolean present = idx >= 0 && idx < Channels.ALL.size()
                        && Channels.ALL.get(idx).key.equals(wantedKey);
                if (!present) idx = 0;
                playing = idx;
                String key = Channels.ALL.get(idx).key;
                Prefs.lastKey(key);
                streamKey = key;
                if (chScreen != null) chScreen.onEnterScreen();
                if (guide != null) guide.onEnterScreen();
                if (home != null) home.invalidate();
                if (settings != null) settings.invalidate();
                playErr = 0; Diag.reset(); reconnect();
                toast("播放列表已更新 · " + count + " 路");
                String bound = PlaylistRepo.takeBoundEpg();
                if (bound.length() > 0) {
                    toast("已绑定列表自带 EPG · " + bound);
                    refreshEpg();
                }
                // V10.50：更新当前列表后静默后台测速
                if (Prefs.speedCheck()) ui.postDelayed(new Runnable() {
                    public void run() { startSpeedCheckCurrent(true); }
                }, 2000L);
            }
        });
    }

    /** V10.59：单个列表设置页「重新拉取播放列表」——刷新指定列表缓存；若它是当前生效列表则重建频道表并重连。 */
    void updatePlaylistAt(final int index) {
        final List<Sources.Playlist> all = Sources.playlists();
        if (index < 0 || index >= all.size()) return;
        final boolean isCurrent = index == Sources.plSel();
        final Sources.Playlist target = all.get(index);
        if (msg != null) msg.showProgress("正在重新拉取「" + target.name + "」…");
        PlaylistRepo.refreshOne(index, new PlaylistRepo.Cb() {
            public void onDone(boolean custom, int count, String error) {
                if (error != null) {
                    toast("重新拉取失败：" + error + "，已保留原数据");
                    return;
                }
                if (isCurrent) {
                    final String wantedKey = currentKey();
                    int idx = Channels.indexOf(wantedKey);
                    boolean present = idx >= 0 && idx < Channels.ALL.size()
                            && Channels.ALL.get(idx).key.equals(wantedKey);
                    playing = present ? idx : 0;
                    Prefs.lastKey(Channels.ALL.get(playing).key);
                    streamKey = Channels.ALL.get(playing).key;
                    if (chScreen != null) chScreen.onEnterScreen();
                    if (guide != null) guide.onEnterScreen();
                    if (home != null) home.invalidate();
                    playErr = 0; Diag.reset(); reconnect();
                    toast("「" + target.name + "」已更新 · " + count + " 路");
                } else {
                    toast("「" + target.name + "」已更新缓存 · " + count + " 路");
                }
                if (settings != null) settings.invalidate();
                String bound = PlaylistRepo.takeBoundEpg();
                if (bound.length() > 0) refreshEpg();
            }
        });
    }

    /** 管理播放列表「更新所有播放列表」：逐个下载，失败保留原缓存；仅当前列表变化时重连。 */
    void updateAllPlaylists() {
        if (msg != null) msg.showProgress("正在更新所有播放列表…");
        PlaylistRepo.refreshAll(new PlaylistRepo.AllCb() {
            public void onDone(int ok, int fail, boolean currentUpdated, String error) {
                if (error != null) { toast(error); return; }
                StringBuilder sb = new StringBuilder();
                if (ok == 0) {
                    sb.append("全部 ").append(fail).append(" 个播放列表更新失败（已保留原数据）");
                } else {
                    sb.append("已更新 ").append(ok).append(" 个播放列表");
                    if (fail > 0) sb.append("，失败 ").append(fail).append(" 个（已保留原数据）");
                }
                toast(sb.toString());
                if (ok > 0) {
                    reloadChannelsFromCache();
                    if (currentUpdated) {
                        playErr = 0; Diag.reset(); reconnect();
                    }
                }
                // V10.50：更新所有列表后也仅对当前使用的列表静默测速
                if (Prefs.speedCheck()) ui.postDelayed(new Runnable() {
                    public void run() { startSpeedCheckCurrent(true); }
                }, 2000L);
            }
        });
    }

    /* ==================== 全局按键 ==================== */

    private long lastKeySoundAt = 0;
    /** V10.32：按键音统一走 STREAM_MUSIC 单一通道。
     * 旧实现的 playSoundEffect(STREAM_SYSTEM) 与 ToneGenerator(STREAM_SYSTEM) 不受媒体
     * 音量控制，音量 +- 调的是 STREAM_MUSIC，导致"按键音不跟随音量"。现只保留
     * STREAM_MUSIC 合成音：AudioTrack 会按该流当前音量自动缩放，音量 +-/静音与直播一致。 */
    private android.media.ToneGenerator keyTone = null;

    private void maybeKeySound(int c) {
        if (!Prefs.keySound()) return;
        boolean nav = c == KeyEvent.KEYCODE_DPAD_UP || c == KeyEvent.KEYCODE_DPAD_DOWN
                || c == KeyEvent.KEYCODE_DPAD_LEFT || c == KeyEvent.KEYCODE_DPAD_RIGHT
                || c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER
                || c == KeyEvent.KEYCODE_BACK || c == KeyEvent.KEYCODE_MENU;
        if (!nav) return;
        long now = System.currentTimeMillis();
        if (now - lastKeySoundAt < 70L) return;
        lastKeySoundAt = now;
        // 媒体音量已静音时不发声，与直播行为一致。
        if (audio != null && audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return;
        // 仅 STREAM_MUSIC：相对音量设 100，让按键音随媒体音量线性变化。
        try {
            if (keyTone == null) {
                keyTone = new android.media.ToneGenerator(AudioManager.STREAM_MUSIC, 100);
            }
            keyTone.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 60);
        } catch (Throwable t) {
            keyTone = null;
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_UP) {
            // V10.44：设置分组管理里短按“确定”在松键时立即改名（长按则已转为移动模式）
            if (screen == S_SET && settings != null) settings.onKeyUp(e.getKeyCode());
            return super.dispatchKeyEvent(e);
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        int c = e.getKeyCode();
        // V10.43：任何页面都不使用长按菜单键（长按会被系统抢占为快捷设置），屏蔽重复事件
        if (c == KeyEvent.KEYCODE_MENU && e.getRepeatCount() > 0) return true;
        maybeKeySound(c);

        if (c == KeyEvent.KEYCODE_BACK) return handleBack();
        // V10.29：输入面板可见时，导航键/确认键先交给表单移动焦点；
        // 表单不消费的键（文本、删除、输入法操作）才交给 EditText/系统输入法。
        if (inputScreen != null && inputScreen.getVisibility() == View.VISIBLE) {
            if (inputScreen.handleKey(c, e)) return true;
            return super.dispatchKeyEvent(e);
        }
        // V10.31：UA 页内输入可见时，导航键先交给设置页切换焦点；
        // 文本键、删除键、输入法动作继续交给 EditText/系统。
        if (uaInlineVisible() && settings != null && screen == S_SET) {
            if (settings.handleUaInlineKey(c, e)) return true;
            return super.dispatchKeyEvent(e);
        }

        // VOD-GATE：点播域所有按键在点播内部闭环，绝不落入直播 handlePlayerKey。
        // 直播专属功能（数字键换台、MENU→电视指南、左右键直播控件）不得被点播触发。
        if (vodOn() && (vodPlaying() || screen == S_VOD || screen == S_VOD_SRC || screen == S_VOD_LIST)) {
            // 数字键：直播换台，点播域一律吞掉
            if (c >= KeyEvent.KEYCODE_0 && c <= KeyEvent.KEYCODE_9) return true;
            // 弹层（线路选择 / 源管理菜单）优先
            if (listSheet.getVisibility() == View.VISIBLE) {
                listSheet.handleKey(c, e);
                return true;
            }
            // 播放中：交给点播 HUD（快进/暂停/退出），不使用直播播放键逻辑
            if (vodPlaying()) {
                vodHud.handleKey(c, e);
                return true;
            }
            // 浏览/详情/列表：交给当前点播 Screen（super 路由到持焦 View）
            return super.dispatchKeyEvent(e);
        }

        // 直播数字键换台
        if (c >= KeyEvent.KEYCODE_0 && c <= KeyEvent.KEYCODE_9) {
            handleDigit(c - KeyEvent.KEYCODE_0);
            return true;
        }

        if (playerMode) return handlePlayerKey(c, e);
        return super.dispatchKeyEvent(e);
    }

    private long lastBackAt = 0;

    private boolean handleBack() {
        if (inputScreen != null && inputScreen.getVisibility() == View.VISIBLE) {
            inputScreen.handleKey(KeyEvent.KEYCODE_BACK, null);
            return true;
        }
        // VOD-GATE：以下点播返回分支仅在点播功能开启时生效
        if (vodOn() && screen == S_VOD_SRC && listSheet.getVisibility() == View.VISIBLE) {
            listSheet.close();
            vodSources.menuClosed();
            return true;
        }
        if (screen == S_VOD_SRC) { backFromVodSources(); return true; }
        if (screen == S_VOD_LIST) {
            if (vodListFromDetail) backFromVodSubtitles();
            else { vodPlayingDetail = false; showScreen(S_VOD); }   // 搜索页返回发现页
            return true;
        }
        // VOD-P2：点播播放态返回 → 退出播放回详情页（先于直播 playerMode）
        if (vodPlaying()) { exitVodPlayer(); return true; }
        // VOD-P2：详情页返回 → 发现页
        if (screen == S_VOD && vodPlayingDetail) { backToVodBrowse(); return true; }
        if (playerMode) {
            if (controlHudOpen) { closeControlHud(); return true; }
            if (channelSheetOpen) { closeChannelSheet(); return true; }
            if (guideSheetOpen) { closeGuideSheet(); return true; }
            if (listSheetOpen) { closeListSheet(); return true; }
            if (epgSheetOpen) { closeEpgSheet(); return true; }
            exitPlayer();
            return true;
        }
        // V10.27：BACK 先交给当前页面消费（设置子页→上级、频道区→分组），
        // 页面未消费再回首页；首页二次确认退出。
        Screen v = screenView();
        if (v != null && v.handleKey(KeyEvent.KEYCODE_BACK, null)) return true;
        if (screen == S_HOME) {
            long now = System.currentTimeMillis();
            if (now - lastBackAt < 2000) { finish(); return true; }
            lastBackAt = now;
            toast("再按一次返回键退出");
            return true;
        }
        goHome();
        return true;
    }

    private boolean handlePlayerKey(int c, KeyEvent e) {
        // 弹出面板优先消费按键
        if (controlHudOpen) { controlHud.handleKey(c, e); return true; }
        if (guideSheetOpen) {
            if (c == KeyEvent.KEYCODE_BACK) closeGuideSheet();
            else guide.handleKey(c, null);
            return true;
        }
        if (listSheetOpen) { listSheet.handleKey(c, null); return true; }
        if (epgSheetOpen) { epgSheet.handleKey(c, null); return true; }
        switch (c) {
            case KeyEvent.KEYCODE_DPAD_UP:
                paused = false; zap(-1); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                paused = false; zap(1); return true;
            // V10.28：左键播放控件 HUD（线路/分辨率在播放 HUD 基础上配置），
            //         右键频道列表——复用首页 ChannelScreen 同一 HUD，焦点在「全部」当前频道。
            case KeyEvent.KEYCODE_DPAD_LEFT:
                openControlHud(); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                openChannelSheet(); return true;
            case KeyEvent.KEYCODE_VOLUME_UP:
                adjustVolume(1); return true;
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                adjustVolume(-1); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (playErr > 2 && !buffering) {
                    playErr = 0; Diag.reset(); paused = false; playCurrent();
                    return true;
                }
                // 暂停＝冻结帧；再按＝重新拉实时流
                togglePause();
                return true;
            case KeyEvent.KEYCODE_INFO:
                openQualityPicker(); return true;
            case KeyEvent.KEYCODE_MENU:
                openGuideSheet(); return true;
            default:
                return true;
        }
    }

    private long digitTs = 0;
    private int digitBuf = 0;

    private void handleDigit(int d) {
        long now = System.currentTimeMillis();
        if (now - digitTs > 1500) digitBuf = 0;
        digitTs = now;
        digitBuf = digitBuf * 10 + d;
        int idx = digitBuf - 1;
        if (idx < 0 || idx >= Channels.ALL.size()) {
            digitBuf = d;
            idx = d - 1;
        }
        if (idx >= 0 && idx < Channels.ALL.size()) {
            playing = idx;
            Prefs.lastKey(Channels.ALL.get(idx).key);
            paused = false;
            playCurrent();
            if (playerMode) {
                bumpOverlay();
            } else {
                chScreen.invalidate();
                home.invalidate();
            }
        }
    }

    /* ==================== 时钟 ==================== */

    static String clockHM() {
        long now = System.currentTimeMillis();
        if (now - clockAt > 15000) {
            clockAt = now;
            clockCache = new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date());
        }
        return clockCache;
    }

    private final Runnable clockTick = new Runnable() {
        public void run() {
            clockAt = 0;
            if (playerMode) overlay.invalidate();
            ui.postDelayed(this, 30000);
        }
    };

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        LiveProxy.setH5eNotice(null);
        hideUaInline();
        if (proxy != null) proxy.stop();
        if (soft != null) soft.release();
        if (keyTone != null) { try { keyTone.release(); } catch (Throwable ignore) {} keyTone = null; }
    }
}
