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

    static final int S_HOME = 0, S_CH = 1, S_GUIDE = 2, S_SET = 3;

    private FrameLayout root;
    private VideoView video;
    /** V10.38：IJK 通用播放器内核（第三方 m3u8 直连 + 官方 H5E 软解容错），与 video 二选一。 */
    private SoftPlayer soft;
    /** 播放器内核：false=系统 VideoView，true=IJK FFmpeg。V10.45 新增 Media3 内核。 */
    private boolean softMode = false;
    /** V10.45：Media3/ExoPlayer + FFmpeg 扩展（TextureView，可被系统截屏）。 */
    private Media3Player media3 = null;
    /** V10.45：播放器操作代次。每次 stop / restart / 切内核都递增，延迟回调凭代次作废过期任务，
     *  避免切内核时多个在途回调对同一 IJK 实例并发 reset/setDataSource/prepareAsync 触发 native 崩溃。 */
    private int playerGen = 0;
    /** V10.45：内核切换静默期，期间忽略播放器错误回调并阻止重连重入。 */
    private boolean switchingCore = false;
    /** V10.45：切换后短暂吞错窗口（毫秒），过滤旧内核 reset 时异步上报的伪错误。 */
    private long suppressPlayerErrorsUntil = 0L;
    /** 当前第三方是否走直连 m3u8。 */
    private boolean thirdDirect = false;
    /** 用户决策 2026-12-18：所有直连线路均失败的频道 key，阻止无效重连；换台/切内核/手动选线路清空。 */
    private String exhaustedKey = null;
    private HomeScreen home;
    private ChannelScreen chScreen;
    private GuideScreen guide;
    private SettingsScreen settings;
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

    /** VOD 阶段0 POC：--es vodurl <url> 启动时进入点播调试模式（复用 PlayerOverlay，不改直播链路）。 */
    private boolean vodMode = false;
    private boolean replayUi = false;   // 回看复用 VOD 播放页控件（共用 active 播放器）
    private VodPlayer vodPlayer;
    private android.view.View vodView;   // 当前 VOD 播放器 View，换台时先移除避免叠加

    /* ===== 播放类型缓存：仅内存，进程存活期有效；重启后台会重新识别，无需持久化 ===== */
    private final java.util.HashMap<String, Boolean> vodTypeCache = new java.util.HashMap<String, Boolean>();
    private boolean vodPreScreened = false;   // 本次起播的列表初筛结果（URL后缀/分组）
    private String lastProbeUrl = "";         // 当前直连流 URL（播放后媒体文件准确判定用）
    private String lastProbeHdr = "";         // 当前直连流 header 规格串
    private int vodProbeToken = 0;            // 防止换台后旧 MediaProbe 回调覆盖新频道
    private boolean cachedVodType(String key) {
        if (key == null || key.length() == 0) return false;
        Boolean v = vodTypeCache.get(key);
        return v != null && v.booleanValue();
    }
    private void cacheVodType(String key, boolean isVod) {
        if (key != null && key.length() > 0) vodTypeCache.put(key, Boolean.valueOf(isVod));
    }

    /** 播放后准确终裁（V10.61）：先按频道语义粗判定（直播分类恒 LIVE，保证可换台），
     *  起播后异步解析实际播放的媒体文件（HLS m3u8 清单 / 容器头），以文件解析结果为准：
     *  - m3u8 有 ENDLIST / PLAYLIST-TYPE:VOD → 确定性 VOD
     *  - m3u8 无 ENDLIST（滑动窗口）→ 确定性 LIVE
     *  - 静态容器（mp4/flv 等）无法区分伪直播与点播 → UNKNOWN，回退语义 + duration 复查
     *  仅对第三方频道裁决（官方走代理不判）。 */
    private void resolveVodByDuration(String key, long durationMs) {
        if (key == null || !PlaylistRepo.custom(key)) return;
        ui.removeCallbacks(vodStableCheck);
        String cat = chCat(key);
        boolean liveCat = Channels.CAT_CN.equals(cat) || Channels.CAT_WS.equals(cat)
                || Channels.CAT_UHD.equals(cat) || Channels.CAT_INTL.equals(cat);
        // 粗判定：直播分类初始即 LIVE（可换台）；影视分类初始 VOD；其余按 duration 初判
        applyVodType(key, !liveCat && vodPreScreened, "粗判定(" + cat + ")");

        // 准确判定：解析实际播放的媒体文件（防换台串扰用 token）
        final String probeKey = key;
        final String probeCat = cat;
        final int token = ++vodProbeToken;
        if (lastProbeUrl.length() > 0) {
            MediaProbe.probe(lastProbeUrl, lastProbeHdr, probeCat, new MediaProbe.Cb() {
                public void onResult(final int kind, final String reason) {
                    ui.post(new Runnable() {
                        public void run() {
                            if (token != vodProbeToken) return;   // 已换台，丢弃过期回调
                            String k = probeKey;
                            if (kind == MediaProbe.VOD) applyVodType(k, true, "文件解析·" + reason);
                            else if (kind == MediaProbe.LIVE) applyVodType(k, false, "文件解析·" + reason);
                            else {
                                // 静态容器：文件自证不了，回退语义（直播分类恒 LIVE，其余看 duration 稳定性）
                                boolean liveCatNow = Channels.CAT_CN.equals(probeCat)
                                        || Channels.CAT_WS.equals(probeCat)
                                        || Channels.CAT_UHD.equals(probeCat)
                                        || Channels.CAT_INTL.equals(probeCat);
                                if (liveCatNow) applyVodType(k, false, "静态容器·直播分类");
                                else {
                                    vodCheckKey = k; vodCheckFirst = currentDurationMs();
                                    ui.removeCallbacks(vodStableCheck);
                                    ui.postDelayed(vodStableCheck, 1500L);
                                }
                            }
                        }
                    });
                }
            });
        }
    }

    /** 复查：duration 稳定=VOD，变化=滑动窗口直播。 */
    private String vodCheckKey = "";
    private long vodCheckFirst = 0;
    private final Runnable vodStableCheck = new Runnable() {
        public void run() {
            long second = currentDurationMs();
            boolean stable = second > 0 && Math.abs(second - vodCheckFirst) <= 2000L;
            applyVodType(vodCheckKey, stable,
                    "复查 " + vodCheckFirst + "→" + second + (stable ? " 稳定" : " 变化"));
        }
    };

    /** 读取当前活跃内核的 duration（复查用）。 */
    private long currentDurationMs() {
        try {
            int core = activeCore(currentKey());
            if (core == Prefs.CORE_MEDIA3 && media3 != null) return media3.duration();
            if (core == Prefs.CORE_IJK && soft != null) return soft.durationMs();
            return video.getDuration();
        } catch (Throwable t) { return 0; }
    }

    /** 应用裁决结果（更新缓存 + 必要时切控件）。 */
    private void applyVodType(String key, boolean vod, String reason) {
        if (vod == cachedVodType(key)) return;   // 无变化，避免重复切控件
        cacheVodType(key, vod);
        Diag.step("播放终裁 " + reason + " → " + (vod ? "VOD 点播" : "直播"));
        if (playerMode) {
            if (vod) setupVodControls(currentTitle()); else clearVodControls();
        }
    }

    private String currentTitle() {
        int idx = Channels.indexOf(currentKey());
        return idx >= 0 && idx < Channels.ALL.size() ? Channels.ALL.get(idx).name : "VOD 点播";
    }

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

    /** 当前频道分组（影视流初筛用）。 */
    private String chCat(String key) {
        int idx = key == null ? -1 : Channels.indexOf(key);
        return idx >= 0 && idx < Channels.ALL.size() ? Channels.ALL.get(idx).cat : "";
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
        EpgRepo.setListener(new EpgRepo.Cb() {
            public void onLoaded(String channel) {
                if (home != null) home.invalidate();
                if (chScreen != null) chScreen.onEpg(channel);
                if (guide != null) guide.onEpg(channel);
            }
        });

        String startKey = Prefs.lastKey();
        playing = Math.max(0, Math.min(Prefs.lastChannel(), Channels.ALL.size() - 1));
        // S6：indexOf 找不到返回 -1，需兜底，避免 startKey 失效时 playing=-1 越界。
        if (startKey != null && startKey.length() > 0) {
            int startIdx = Channels.indexOf(startKey);
            if (startIdx >= 0) playing = startIdx;
        }
        devSrc = getIntent() == null ? null : getIntent().getStringExtra("src");
        // 诊断开关：--es thirdcore 0/1/2 直接设置第三方内核（0=系统 1=IJK 2=Media3）
        if (getIntent() != null && getIntent().getStringExtra("thirdcore") != null) {
            try { Prefs.thirdCore(Integer.parseInt(getIntent().getStringExtra("thirdcore"))); }
            catch (Throwable ignore) {}
        }
        // V10.38：播放器内核（设置页可选）。--es soft 1 可强制 IJK 内核用于调试。
        softMode = Prefs.playerCore() == Prefs.CORE_IJK;
        if (getIntent() != null && "1".equals(getIntent().getStringExtra("soft"))) {
            softMode = true;
        }
        if (softMode) Diag.step("IJK FFmpeg 通用内核已开启");
        if (Prefs.playerCore() == Prefs.CORE_MEDIA3) Diag.step("Media3/ExoPlayer 内核已开启");

        buildUi();
        showScreen(S_HOME);
        // VOD 阶段0 POC：--es vodurl <url> 进入点播调试模式；直播链路完全不启动。
        // 在 showScreen 之后进入，确保直播 overlay 已被隐藏、不被首页流程重新显示。
        String vodUrl = getIntent() == null ? null : getIntent().getStringExtra("vodurl");
        if (vodUrl != null && vodUrl.length() > 0) {
            enterVodMode(vodUrl, getIntent().getStringExtra("vodname"));
        }
        if (!vodMode) {
            // VOD POC：直播链路（代理/DNS预热/EPG/起播）完全不启动，避免抢占 VOD 的 surface 与资源。
            startProxy();
            ui.postDelayed(playWatchdog, 1500);
            // V10.52：启动播放优先——缓存有效立即用缓存起播（不弹提示/不等待），缓存失效才请求列表。
            bootstrapResources();
        }
        ui.post(clockTick);
        appStartAt = System.currentTimeMillis();
        Prefs.homeFocus(1);   // 新会话无历史：首页焦点回到「进入直播」（V10.43 首页 5 按钮：搜索在左）
        startAnrWatch();      // V10.61：ANR 自检守护线程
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
                resolveVodByDuration(streamKey, mp.getDuration());   // 播放终裁：duration 判 VOD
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
            // 诊断开关：--es ijkhard 1 启用 MediaCodec 硬解，验证长时间播放音画同步。
            if (getIntent() != null && "1".equals(getIntent().getStringExtra("ijkhard"))) {
                soft.setHardDecode(true);
                Diag.step("IJK 硬解诊断模式已开启");
            }
            soft.setListener(new SoftPlayer.Listener() {
                public void onPrepared(int w, int h) {
                    Diag.step("IJK onPrepared " + w + "x" + h + " / 已推 " + (Diag.bytes / 1024) + "KB");
                    resolveVodByDuration(streamKey, soft != null ? soft.durationMs() : 0);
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

        // V10.45：Media3/ExoPlayer + FFmpeg 扩展（TextureView 输出，系统可截屏）。
        // 初始化失败时自动降级到系统内核，不影响原播放链路。
        try {
            media3 = new Media3Player(this);
            media3.setListener(new Media3Player.Listener() {
                public void onPrepared(int w, int h) {
                    Diag.step("Media3 onPrepared " + w + "x" + h + " / 已推 " + (Diag.bytes / 1024) + "KB");
                    resolveVodByDuration(streamKey, media3 != null ? media3.duration() : 0);
                    if (playErr > 0) { playErr = 0; Diag.err = ""; }
                    overlay.invalidate();
                }
                public void onFirstFrame() { Diag.step("Media3 首帧上屏"); }
                public void onBuffering(boolean on) {
                    Diag.step(on ? "Media3 缓冲开始" : "Media3 缓冲结束");
                }
                public void onError(int code, String message) {
                    // S1 修复：与系统/IJK 内核对齐——切内核/重连静默期吞掉旧内核伪错误，
                    // 避免 native 竞态与"正在连接"死循环。
                    if (switchingCore || System.currentTimeMillis() < suppressPlayerErrorsUntil) return;
                    buffering = false;
                    playErr++;
                    Diag.fail("Media3 错误 " + code + "：" + message
                            + "（第 " + playErr + " 次）", null);
                    overlay.invalidate();
                    if (thirdDirect) {
                        onDirectFailed();
                        playErr = 0;
                        ui.postDelayed(new Runnable() {
                            public void run() { if (!isFinishing()) reconnect(); }
                        }, 600);
                        return;
                    }
                    // 前两次静默重连，之后常驻错误层（与系统/IJK 同策略，杜绝重连风暴）
                    bumpOverlay();
                    if (playErr <= 2) {
                        ui.postDelayed(new Runnable() {
                            public void run() { if (!isFinishing()) reconnect(); }
                        }, 3000);
                    }
                }
            });
            media3.setLayoutParams(new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.addView(media3);
            media3.setVisibility(View.GONE);
            Diag.log("Media3 内核已就绪");
        } catch (Throwable t) {
            Diag.fail("Media3 初始化失败，降级到系统播放器", t);
            media3 = null;
        }

        home = new HomeScreen(this);
        chScreen = new ChannelScreen(this);
        guide = new GuideScreen(this);
        settings = new SettingsScreen(this);

        addScreen(home);
        addScreen(chScreen);
        addScreen(guide);
        addScreen(settings);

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
                if (vodMode) handleVodKey(keyCode, null);
                else if (playerMode) handlePlayerKey(keyCode, null);
                else if (listSheetOpen) listSheet.handleKey(keyCode, null);
                else if (epgSheetOpen) epgSheet.handleKey(keyCode, null);
            }
            public void onVodChip(int which) { handleVodChip(which); }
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
        v.requestFocus();
    }

    /** 返回首页：焦点回到离开首页时的按钮（原路层级返回）。 */
    void goHome() {
        if (playerMode) { exitPlayer(); return; }
        showScreen(S_HOME);
    }

    /** 首页按钮被选中时记住位置，供原路返回恢复。 */
    void rememberHomeFocus(int i) { Prefs.homeFocus(i); }

    void toast(String s) {
        if (msg != null) msg.show(s);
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
        int chIdx = Channels.indexOf(ch.key);
        if (chIdx < 0) return;   // S6：频道不在当前表，拒绝播放避免 playing=-1
        playing = chIdx;
        Prefs.lastKey(ch.key);
        playErr = 0;
        Diag.reset();
        exhaustedKey = null;   // 用户主动换台：允许重新尝试该频道直连
        playCurrent();
    }

    /** 回看进入 VOD 式播放页：共用 active 播放器，显示进度条+按钮行，角标「回看」。 */
    private void enterReplayUi(Channels.Ch ch) {
        if (!playerMode) return;
        replayUi = true;
        vodMode = true;
        overlay.setReplayMode(true);
        overlay.setVodMode(true);
        overlay.setVodTitle("回看 · " + ch.name);
        overlay.setVodPaused(false);
        overlay.closeVodOverlays();
        overlay.hide();   // 纯画面，控件由按键呼出（与 VOD 一致）
        if (scrubber != null) scrubber.cancel();
        overlay.setVodPreview(-1, 0);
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
        int chIdx = Channels.indexOf(ch.key);
        if (chIdx < 0) return;   // S6：频道不在当前表，拒绝播放避免 playing=-1
        playing = chIdx;
        Prefs.lastKey(ch.key);
        playErr = 0;
        Diag.reset();
        PlayInfo.set("线路获取中…", "", false);
        prefetchAround(playing);
        proxy.cancelActive();
        streamKey = ch.key;
        String url = proxy.replayUrl(ch.key, Prefs.quality(), startSec, endSec);
        restartPlayer(Uri.parse(url), ch.key);
        enterReplayUi(ch);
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
        int chIdx = Channels.indexOf(ch.key);
        if (chIdx < 0) return;   // S6：频道不在当前表，拒绝播放避免 playing=-1
        playing = chIdx;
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
        enterReplayUi(ch);
        toast("回看 " + ch.name);
    }

    void playCurrent() {
        if (replayUi) clearVodControls();   // 回看切回实时直播 → 退出 VOD 控件层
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
        // 线路分流（用户决策 2026-12-18）：
        //   官方频道 → 本地代理 BK/H5E（专属线路业务，Java 层解密/取票），
        //              失败回退 H5E、持续观看后再尝试切回 BK（官方专属机制）。
        //   第三方频道 → 纯直连 m3u8（注入 m3u 自带 header），不走任何本地代理；
        //              解码内核可选系统 VideoView / IJK / Media3，均为直连不改变线路。
        boolean custom = PlaylistRepo.custom(key);
        if (custom) {
            // 第三方：纯直连，永不走本地代理（BK/H5E 是官方专属线路业务）。
            // 所有直连线路已失败的频道：停在此处，不再重复起播（换台/切内核/手动选线路会清标记）。
            if (key.equals(exhaustedKey)) {
                thirdDirect = false;
                Diag.fail("该频道所有直连线路均不可用：" + key, null);
                if (playerMode && !vodMode) { overlay.show(); bumpOverlay(); }
                return;
            }
            String directUrl = PlaylistRepo.urlOf(key);
            if (directUrl == null || directUrl.length() == 0) {
                thirdDirect = false;
                Diag.fail("第三方频道无直连地址：" + key, null);
                if (playerMode && !vodMode) overlay.show();
                toast("该频道无可用直连地址");
                return;
            }
            thirdDirect = true;
            String hdr = PlaylistRepo.headersOf(key);
            int tc = activeCore(key);
            String coreName = tc == Prefs.CORE_MEDIA3 ? "Media3+FFmpeg"
                    : tc == Prefs.CORE_IJK ? "IJK" : "LibVLC";
            // 影视流识别：只切换控件显示模式，不新建播放器实例。
            // 直播/影视共用同一个播放器，切台只换数据源（用户强调的统一模型）。
            // 影视流初筛：仅 URL 后缀 + 分组分类；不靠频道名（"第X集"是个例，不可靠）。
            // 真正的裁决交给播放终裁：onPrepared 时 duration 稳定 >60s 判定为 VOD。
            boolean isVod = PlaylistRepo.isVod(directUrl, chCat(key));
            vodPreScreened = isVod;   // 供 onPrepared 终裁判断是否需要稳定性复查
            lastProbeUrl = directUrl;
            lastProbeHdr = hdr == null ? "" : hdr;
            // 初筛只写 true；false 不覆盖终裁结果（URL 后缀不准，交给 onPrepared duration 裁决）
            if (isVod) cacheVodType(key, true);
            if (playerMode) {
                if (isVod) {
                    Diag.step("影视流识别 → VOD 控件模式（" + coreName + "，复用播放器）：" + key);
                    setupVodControls(Channels.ALL.get(playing).name);
                } else clearVodControls();
            }
            Diag.step("第三方直连 " + coreName + "：" + key);
            restartPlayer(Uri.parse(directUrl), key, hdr, true);
            PlayInfo.set("第三方直连 · " + coreName, "", false);
        } else {
            // 官方：专属本地代理 BK/H5E（取票/H5E 降级/回切机制在 LiveProxy 内部）。
            thirdDirect = false;
            vodPreScreened = false;
            lastProbeUrl = "";
            ui.removeCallbacks(vodStableCheck);   // 官方频道：取消可能残留的复查
            cacheVodType(key, false);   // 官方频道恒为直播
            clearVodControls();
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
        // 三套播放器全部无条件停：切内核时避免旧内核带着已销毁的 Surface 继续解码（native 崩溃点）。
        if (soft != null) try { soft.stop(); } catch (Throwable ignore) {}
        if (media3 != null) try { media3.stop(); } catch (Throwable ignore) {}
        ui.postDelayed(new Runnable() {
            public void run() {
                // 代次作废在途回调 + 静默期二次确认，杜绝并发 reset/setDataSource 竞态。
                if (gen != playerGen || !key.equals(streamKey)) return;
                if (switchingCore) return;
                // V10.45：官方按「播放器内核」，第三方按「第三方内核」独立选择。
                //   CORE_SYSTEM = 系统 VideoView/LibVLC（硬解，截屏抓不到）
                //   CORE_IJK    = IJK FFmpeg（官方软解容错）
                //   CORE_MEDIA3 = ExoPlayer + FFmpeg 扩展 + TextureView（可截屏）
                boolean third = PlaylistRepo.custom(key);
                int core = third ? Prefs.thirdCore() : Prefs.playerCore();
                boolean useM3 = core == Prefs.CORE_MEDIA3 && media3 != null;
                // 用户决策：第三方开放 IJK。IJK 已支持 header 注入 + analyzeduration/probesize
                // 探测参数（V10.39），可承载第三方直连 m3u8；去除原 !third 限制。
                boolean useIjk = core == Prefs.CORE_IJK && soft != null;
                try {
                    if (useM3) {
                        video.setVisibility(View.GONE);
                        if (soft != null) soft.setVisibility(View.GONE);
                        media3.setVisibility(View.VISIBLE);
                        // Media3 的 direct=true 会强制 HLS 分支；mp4/mkv 点播直链必须传 false，
                        // 否则 ProgressiveMediaSource 不走、播放失败（换台页预览影视流黑屏的根因）。
                        String u = uri.toString();
                        // mp4/mkv 点播直链走 Progressive（false）；m3u8 直播走 HLS（direct=true）。
                        boolean asHls = direct && !PlaylistRepo.isVod(u, null);
                        media3.setDataSource(u, headerSpec, asHls);
                        media3.start();
                    } else if (useIjk) {
                        video.setVisibility(View.GONE);
                        if (media3 != null) media3.setVisibility(View.GONE);
                        soft.setVisibility(View.VISIBLE);
                        soft.setDataSource(uri.toString());
                        soft.start();
                    } else {
                        if (soft != null) soft.setVisibility(View.GONE);
                        if (media3 != null) media3.setVisibility(View.GONE);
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

    /**
     * 第三方直连失败处理（用户决策 2026-12-18）：
     * 保留播放列表自带的同台多 URL 切换；全部失效后停在错误提示，
     * 不再回退本地代理——BK/H5E 是官方专属线路业务，第三方走代理无意义。
     */
    private void onDirectFailed() {
        if (!thirdDirect || streamKey == null) return;
        thirdDirect = false;
        int cnt = PlaylistRepo.lineCount(streamKey);
        int cur = PlaylistRepo.lineSel(streamKey);
        if (cur + 1 < cnt) {
            PlaylistRepo.lineSel(streamKey, cur + 1);
            Diag.step("第三方直连失败，切换线路 " + (cur + 2) + "/" + cnt + "：" + streamKey);
            toast("直连失败 · 切换线路 " + (cur + 2) + "/" + cnt);
            // 调用方 onError 已安排 600ms 后 reconnect()，此处不重复调度；
            // reconnect → playCurrent 会读取新的 lineSel 用下一条 URL 直连。
            return;
        }
        // 全部 URL 失效：明确错误提示，不回退代理；标记该频道阻止 onError 的无效重连循环。
        exhaustedKey = streamKey;
        Diag.fail("第三方直连全部线路失败：" + streamKey, null);
        if (playerMode && !vodMode) { overlay.show(); bumpOverlay(); }
        toast("该频道所有直连线路均不可用");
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
            // 影视流共用播放器：每秒同步进度到 overlay（调试独立实例由 VodPlayer 自己回调）
            if (vodMode && vodPlayer == null) {
                long pos = activePosition(), dur = activeDuration();
                if (dur > 0) overlay.setVodProgress(pos, dur);
                ui.postDelayed(this, 1000); return;
            }
            if (vodMode) { ui.postDelayed(this, 1000); return; }
            try {
                if (streamKey != null && !buffering && Diag.err != null && Diag.err.length() > 0) {
                    int coreNow = activeCore(currentKey());
                    boolean playing = coreNow == Prefs.CORE_MEDIA3 && media3 != null
                            ? (media3.isPlaying() && media3.position() > 0)
                            : coreNow == Prefs.CORE_IJK && soft != null
                            ? (soft.isPlaying() && soft.position() > 0)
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
            int coreNow = activeCore(currentKey());
            boolean playingNow = coreNow == Prefs.CORE_MEDIA3 && media3 != null
                    ? (media3.isPlaying() && media3.position() > 0)
                    : coreNow == Prefs.CORE_IJK && soft != null
                    ? (soft.isPlaying() && soft.position() > 0)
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

    /** V10.45：媒体信息里显示的内核名称。 */
    private String coreDisplayName(String key, boolean direct) {
        int c = activeCore(key);
        String core = coreName(c);
        if (direct) return core + " · 第三方直连";
        return core + (PlaylistRepo.custom(key) ? " · 代理回退" : " · 官方代理");
    }

    /** V10.45：当前频道实际使用的内核（官方/第三方可不同，内核不可用自动降级系统）。
     *  用户决策：第三方开放 IJK/Media3，与 restartPlayer 实际分流一致；仅内核对象
     *  不存在时降级系统。 */
    int activeCore(String key) {
        if (key == null) return Prefs.playerCore();
        int c = PlaylistRepo.custom(key) ? Prefs.thirdCore() : Prefs.playerCore();
        if (c == Prefs.CORE_MEDIA3 && media3 == null) return Prefs.CORE_SYSTEM;
        if (c == Prefs.CORE_IJK && soft == null) return Prefs.CORE_SYSTEM;
        return c;
    }

    /** 当前活跃内核的显示名（供播放器控件标签用）。 */
    String currentCoreLabel() {
        try {
            int c = activeCore(currentKey());
            return c == Prefs.CORE_MEDIA3 ? "Media3" : c == Prefs.CORE_IJK ? "IJK" : "系统内核";
        } catch (Throwable t) { return "系统内核"; }
    }

    private static String coreName(int c) {
        return c == Prefs.CORE_MEDIA3 ? "Media3+FFmpeg · TextureView"
                : c == Prefs.CORE_IJK ? "IJK FFmpeg · 软解" : "系统 VideoView/LibVLC";
    }

    /**
     * V10.45：串行化播放器内核切换（主线 native 崩溃修复 + media3 三内核扩展）。
     *
     * 切内核涉及多套 native 播放器 + SurfaceView 的可见性翻转，是最容易 native 崩溃的路径：
     * 旧实现直接在 UI 线程改 Prefs 并 reconnect()，而 restartPlayer 的延迟回调可能仍在途，
     * 两个回调对同一实例并发 reset/setDataSource，叠加 SurfaceView 销毁竞争，偶发崩溃乃至重启。
     *
     * 现在：静默期先停三套播放器并递增代次作废在途回调 → 切换内核并落盘 →
     * 延迟 400ms 等 native reset 与 Surface 生命周期收尾 → 再重新拉流，期间吞掉伪错误。
     * media3 分支扩展：支持 CORE_MEDIA3，官方/第三方分别记忆内核（third 参数）。
     */
    void switchPlayerCore(final int core) { switchCore(core, false); }

    /** media3 分支：第三方内核走同一串行化通道，避免与官方共用时的 native 竞态。 */
    void switchThirdCore(final int core) { switchCore(core, true); }

    /** S2：静默期内的重复切换请求排队（只保留最后一次），避免按键丢失导致 UI 与内核脱节。 */
    private int pendingCore = -1;
    private boolean pendingThird = false;

    private void switchCore(final int core, final boolean third) {
        if (core != Prefs.CORE_SYSTEM && core != Prefs.CORE_IJK && core != Prefs.CORE_MEDIA3) return;
        if (core == Prefs.CORE_IJK && soft == null) { toast("IJK 内核不可用，保持系统内核"); return; }
        if (core == Prefs.CORE_MEDIA3 && media3 == null) { toast("Media3 内核不可用，保持系统内核"); return; }
        if (switchingCore) { pendingCore = core; pendingThird = third; return; }
        switchingCore = true;
        playerGen++;                 // 作废所有在途 restartPlayer 回调
        suppressPlayerErrorsUntil = System.currentTimeMillis() + 1200L;
        try { video.stopPlayback(); } catch (Throwable ignore) {}
        if (soft != null) try { soft.stop(); } catch (Throwable ignore) {}
        if (media3 != null) try { media3.stop(); } catch (Throwable ignore) {}
        overlay.invalidate();
        if (third) Prefs.thirdCore(core);
        else { Prefs.playerCore(core); softMode = (core == Prefs.CORE_IJK) && soft != null; }
        Diag.bytes = 0;              // M2：切内核后重新累计推流字节，避免残留旧值误导诊断
        exhaustedKey = null;         // 切内核后重新尝试该频道直连
        toast("已切换" + (third ? "第三方" : "官方") + "内核 → " + coreName(core));
        ui.postDelayed(new Runnable() {
            public void run() {
                switchingCore = false;
                // S2：执行静默期内排队的最后一次请求（若与当前目标相同则跳过）
                int queued = pendingCore;
                boolean queuedThird = pendingThird;
                pendingCore = -1;
                if (queued >= 0 && (queuedThird != third || queued != core)) {
                    if (!isFinishing()) switchCore(queued, queuedThird);
                    return;
                }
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
        // 三个播放器都停：切内核时避免旧内核残留音频。
        try { video.stopPlayback(); } catch (Throwable ignore) {}
        if (soft != null) try { soft.stop(); } catch (Throwable ignore) {}
        if (media3 != null) try { media3.stop(); } catch (Throwable ignore) {}
        playCurrent();
    }

    /* V10.61 借鉴 TiviMini「不预加载 / 后台零 CPU / 减少 wake-up」：
     * 相邻频道预热做防抖 + 在途去重，避免快速连续换台堆积后台线程与网络请求。
     * 当前频道 EPG 仍立即预取，不影响节目名显示；只合并「相邻预热」。 */
    private static final java.util.Set<String> warmingKeys =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());
    private static final java.util.concurrent.atomic.AtomicInteger warmingCount =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private static final int MAX_WARM_THREADS = 4;
    private int pendingPrefetchIdx = -1;
    private final Runnable prefetchTask = new Runnable() {
        public void run() {
            int idx = pendingPrefetchIdx;
            pendingPrefetchIdx = -1;
            if (idx < 0 || idx >= Channels.ALL.size()) return;
            if (idx + 1 < Channels.ALL.size()) EpgRepo.prefetch(Channels.ALL.get(idx + 1).key);
            if (PlaylistRepo.custom(Channels.ALL.get(idx).key)) return;
            // V10.11：预热相邻频道的 BK 取票（缓存 25 分钟），命中可省 200~340ms 握手。
            warmTicket(finalIdx(idx - 1));
            warmTicket(finalIdx(idx + 1));
        }
    };

    private void prefetchAround(int idx) {
        // 当前频道 EPG 立即预取（零延迟影响）
        EpgRepo.prefetch(Channels.ALL.get(idx).key);
        // 相邻预热防抖 250ms：快速翻台只预热最终停留的频道
        pendingPrefetchIdx = idx;
        ui.removeCallbacks(prefetchTask);
        ui.postDelayed(prefetchTask, 250L);
    }

    private int finalIdx(int i) {
        int n = Channels.ALL.size();
        return (i + n) % n;
    }

    private void warmTicket(final int idx) {
        final String key = Channels.ALL.get(idx).key;
        if (PlaylistRepo.custom(key) || !BkChannel.supported(key)) return;
        if (!warmingKeys.add(key)) return;   // 同一 key 已在途，去重
        if (warmingCount.get() >= MAX_WARM_THREADS) { warmingKeys.remove(key); return; }
        warmingCount.incrementAndGet();
        new Thread(new Runnable() {
            public void run() {
                try { BkChannel.playurls(key); } catch (Throwable ignore) {}
                finally { warmingKeys.remove(key); warmingCount.decrementAndGet(); }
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
        // 从缓存决定控件模式——后台已起播时不会调 playCurrent，必须在这里直接命中
        String key = currentKey();
        if (cachedVodType(key)) setupVodControls(Channels.ALL.get(playing).name);
        else clearVodControls();
        if (!key.equals(streamKey)) playCurrent();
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
            if (vodMode) {
                // 暂停页不自动收起；其余覆盖层收起并复位三态
                if (!overlay.isVodPaused()) {
                    overlay.closeVodOverlays();
                    overlay.setVodPreview(-1, 0);
                    overlay.hide();
                }
                return;
            }
            if (playerMode && !controlHudOpen && !listSheetOpen && !epgSheetOpen
                    && !guideSheetOpen && !channelSheetOpen) overlay.hide();
        }
    };

    private void bumpOverlay() {
        // VOD：控件默认隐藏，只由 menu/左右键/确定键主动呼出，不被播放回调自动点亮
        if (!vodMode) overlay.show();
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
                exhaustedKey = null;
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
            case ControlHud.A_SW: {
                // V10.45 融合：内核按钮对当前频道生效，官方/第三方分别记忆；
                // 走串行化通道 switchCore，杜绝 native 竞态（主线崩溃修复）。
                int target = index == ControlHud.A_HW ? Prefs.CORE_SYSTEM : Prefs.CORE_IJK;
                boolean third = PlaylistRepo.custom(currentKey());
                switchCore(target, third);
                break;
            }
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
                "内核 · " + coreDisplayName(ch.key, thirdDirect),
                "已推送 · " + (Diag.bytes / 1024) + " KB / " + Diag.segs + " 片",
                "播放列表 · " + (PlaylistRepo.custom(ch.key) ? "自定义" : "内置官方")
        };
        listSheetOpen = true;
        listSheet.show("媒体信息", info, -1, new ListSheet.Cb() {
            public void onPick(int index) { closeListSheet(); }
            public void onCancel() { closeListSheet(); }
        });
    }

    /** S11 修复：系统 createChooser 为触屏设计，TV 遥控器无法导航。改为应用内 ListSheet 选包。 */
    private void launchExternalPlayer() {
        controlHudOpen = false;
        if (controlHud != null) controlHud.setVisibility(View.GONE);
        try {
            android.content.Intent probe = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            probe.setDataAndType(Uri.parse("http://127.0.0.1/live.ts"), "video/*");
            java.util.List<android.content.pm.ResolveInfo> apps = getPackageManager()
                    .queryIntentActivities(probe, 0);
            if (apps == null || apps.isEmpty()) { toast("没有可用的外部播放器"); return; }
            final android.content.pm.ResolveInfo[] picks =
                    apps.toArray(new android.content.pm.ResolveInfo[apps.size()]);
            String[] labels = new String[picks.length];
            for (int i = 0; i < picks.length; i++) {
                labels[i] = String.valueOf(picks[i].loadLabel(getPackageManager()));
            }
            listSheetOpen = true;
            listSheet.show("选择外部播放器", labels, 0, new ListSheet.Cb() {
                public void onPick(int index) {
                    closeListSheet();
                    if (index < 0 || index >= picks.length) return;
                    try {
                        android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_VIEW);
                        // 第三方纯直连（不走代理），官方才用本地代理 TS。
                        String ck = currentKey();
                        boolean c = PlaylistRepo.custom(ck);
                        String extUrl = devSrc != null ? devSrc
                                : (c ? PlaylistRepo.urlOf(ck)
                                     : (proxy == null ? null : proxy.streamUrl(ck, Prefs.quality())));
                        if (extUrl == null || extUrl.length() == 0) { toast("该频道无可用地址"); return; }
                        it.setDataAndType(Uri.parse(extUrl), c ? "video/*" : "video/mp2t");
                        it.setPackage(picks[index].activityInfo.packageName);
                        it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(it);
                    } catch (Throwable t) { toast("外部播放器启动失败"); }
                }
                public void onCancel() { closeListSheet(); }
            });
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
                int core = activeCore(currentKey());
                if (core == Prefs.CORE_MEDIA3 && media3 != null) media3.pause();
                else if (core == Prefs.CORE_IJK && soft != null) soft.pause();
                else video.pause();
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
        exhaustedKey = null;   // 用户主动换台：允许重新尝试直连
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
        // C2 修复：EPG gc 原先只在设置页手动触发， cctv_epg 随天数无限增长。
        // 启动时后台清理一次 3 天前缓存，不阻塞起播。
        new Thread(new Runnable() {
            public void run() { EpgRepo.gc(); }
        }, "epg-gc").start();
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
                // V10.50：更新后静默后台测速（V10.61 延后到 4s，避开更新高峰）
                if (Prefs.speedCheck()) ui.postDelayed(new Runnable() {
                    public void run() { startSpeedCheckCurrent(true); }
                }, 4000L);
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
        // V10.61 高占用优化：启动测速延后到 6s，避开起播与 EPG 预热高峰，防止低端机 CPU 打满 ANR
        ui.postDelayed(new Runnable() {
            public void run() { startSpeedCheckCurrent(true); }
        }, 6000L);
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
            // VOD 左右键松手：提交粗扫 EXACT Seek / 判定点按步进
            if (vodMode && (e.getKeyCode() == KeyEvent.KEYCODE_DPAD_LEFT
                    || e.getKeyCode() == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                if (scrubber != null) scrubber.onRelease();
                return true;
            }
            // V10.44：设置分组管理里短按“确定”在松键时立即改名（长按则已转为移动模式）
            if (screen == S_SET && settings != null) settings.onKeyUp(e.getKeyCode());
            return super.dispatchKeyEvent(e);
        }
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        int c = e.getKeyCode();
        // V10.43：任何页面都不使用长按菜单键（长按会被系统抢占为快捷设置），屏蔽重复事件
        if (c == KeyEvent.KEYCODE_MENU && e.getRepeatCount() > 0) return true;
        maybeKeySound(c);

        // VOD POC：点播模式独立按键路由，完全不进直播逻辑。
        if (vodMode) {
            // NuvioTV onUserInteraction：暂停态用户操作时重置 meta 页定时器
            if (overlay != null && overlay.isVodPaused() && !overlay.vodMetaOpen()) {
                ui.removeCallbacks(vodMetaTimer);
                ui.postDelayed(vodMetaTimer, 5000L);
            }
            if (handleVodKey(c, e)) return true;
            return super.dispatchKeyEvent(e);
        }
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

    /** 直播播放页左右键：EPG 时移/回看跳转。dir=-1 后退到上一节目，dir=+1 前进到下一节目。 */
    private void playerTimeshift(int dir, int rep) {
        if (rep > 0) return;   // 长按不连续跳，避免一按到底
        Channels.Ch ch = playingChannel();
        if (ch == null) return;
        List<EpgRepo.Program> l = EpgRepo.cached(ch.key);
        long now = System.currentTimeMillis() / 1000L;
        if (l == null || l.isEmpty()) {
            toast(dir > 0 ? "前进（暂无节目单）" : "后退（暂无节目单）");
            return;
        }
        EpgRepo.Program cur = EpgRepo.now(ch.key);
        int idx = -1;
        if (cur != null) {
            for (int i = 0; i < l.size(); i++) if (l.get(i).start == cur.start && l.get(i).end == cur.end) { idx = i; break; }
        }
        if (idx < 0) {
            for (int i = 0; i < l.size(); i++) if (l.get(i).start <= now && now < l.get(i).end) { idx = i; break; }
        }
        int target = idx + dir;
        if (target < 0 || target >= l.size()) {
            toast(dir > 0 ? "已到最新节目" : "已到最早可回看节目");
            return;
        }
        EpgRepo.Program p = l.get(target);
        if (p.end <= now) {
            // 已结束节目 → 回看
            if (PlaylistRepo.custom(ch.key)) {
                if (ch.catchup.length() > 0) playReplayCustom(ch, p.start, p.end);
                else toast("该第三方源未提供回看（catchup）");
            } else playReplay(ch, p.start, p.end);
        } else {
            // 正在播出或未来 → 回到实时直播
            paused = false;
            playCurrent();
            overlay.show(); bumpOverlay();
            toast("回到实时直播 · " + p.title);
        }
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
        // menu 透明弹窗：上下选择、确定进入对应入口、返回/menu 关闭
        if (overlay.playerMenuOpen()) {
            int rep = e == null ? 0 : e.getRepeatCount();
            switch (c) {
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (rep == 0) overlay.movePlayerMenuSel(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (rep == 0) overlay.movePlayerMenuSel(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    int sel = overlay.playerMenuSel();
                    overlay.closePlayerMenu();
                    if (sel == 0) openChannelSheet(); else openGuideSheet();
                    return true;
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_MENU:
                    overlay.closePlayerMenu(); return true;
                default: return true;
            }
        }
        int rep = e == null ? 0 : e.getRepeatCount();
        switch (c) {
            case KeyEvent.KEYCODE_DPAD_UP:
                paused = false; zap(-1); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                paused = false; zap(1); return true;
            // 左右键：EPG 时移/回看跳转（与 VOD 进度调节交互一致）；长按快进快退
            case KeyEvent.KEYCODE_DPAD_LEFT:
                playerTimeshift(-1, rep); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                playerTimeshift(1, rep); return true;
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
                // 确定键呼出/收起控件层（保持显示频道信息）
                if (overlay.overlayVisible()) overlay.hide();
                else { overlay.show(); bumpOverlay(); }
                return true;
            case KeyEvent.KEYCODE_INFO:
                openQualityPicker(); return true;
            case KeyEvent.KEYCODE_MENU:
                overlay.show(); overlay.openPlayerMenu(); return true;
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

    /* ============ 当前活跃播放器操作（直播/影视共用同一实例） ============ */
    /** 返回当前内核正在播放的 Media3Player（null=非Media3）。 */
    private Media3Player media3Now() {
        return activeCore(currentKey()) == Prefs.CORE_MEDIA3 ? media3 : null;
    }
    private void activeSeekBy(long deltaMs) {
        try {
            Media3Player m = media3Now();
            if (m != null) { m.seekTo(Math.max(0, m.position() + deltaMs)); return; }
            if (activeCore(currentKey()) == Prefs.CORE_IJK && soft != null) {
                soft.seekToMs(Math.max(0, soft.position() + deltaMs)); return;
            }
            video.seekTo(Math.max(0, video.getCurrentPosition() + (int) deltaMs));
        } catch (Throwable ignore) {}
    }
    private boolean activeIsPlaying() {
        try {
            Media3Player m = media3Now();
            if (m != null) return m.isPlaying();
            if (activeCore(currentKey()) == Prefs.CORE_IJK && soft != null) return soft.isPlaying();
            return video.isPlaying();
        } catch (Throwable t) { return false; }
    }
    private void activePause() {
        try {
            Media3Player m = media3Now();
            if (m != null) { m.pause(); return; }
            if (activeCore(currentKey()) == Prefs.CORE_IJK && soft != null) { soft.pause(); return; }
            video.pause();
        } catch (Throwable ignore) {}
    }
    private void activeResume() {
        try {
            Media3Player m = media3Now();
            if (m != null) { m.start(); return; }
            if (activeCore(currentKey()) == Prefs.CORE_IJK && soft != null) { soft.start(); return; }
            video.start();
        } catch (Throwable ignore) {}
    }
    private long activePosition() {
        try {
            Media3Player m = media3Now();
            if (m != null) return m.position();
            if (activeCore(currentKey()) == Prefs.CORE_IJK && soft != null) return soft.position();
            return video.getCurrentPosition();
        } catch (Throwable t) { return 0; }
    }
    private long activeDuration() {
        try {
            Media3Player m = media3Now();
            if (m != null) return m.duration();
            if (activeCore(currentKey()) == Prefs.CORE_IJK && soft != null) return soft.durationMs();
            return video.getDuration();
        } catch (Throwable t) { return 0; }
    }

    /* ============ 影视流：只切控件显示，播放器实例与直播共用 ============ */

    /** 影视流控件模式：VOD 进度条/快进快退/暂停/片头片尾；播放器不重建。 */
    private void setupVodControls(String name) {
        if (scrubber != null) scrubber.cancel();   // 换台：停掉上一频道可能残留的预览
        ui.removeCallbacks(vodSeekHide); ui.removeCallbacks(vodMetaTimer);
        overlay.setVodPreview(-1, 0);
        overlay.closeVodOverlays();
        vodMode = true;
        overlay.setVodMode(true);
        overlay.setVodTitle(name == null || name.length() == 0 ? "VOD 点播" : name);
        overlay.setVodSpeed(1f);
        overlay.setVodPaused(false);
        overlay.hide();   // 默认只有画面，控件由 menu/左右键/确定键触发
    }

    /** 切回直播流：恢复正常控件，播放器不变。 */
    private void clearVodControls() {
        if (scrubber != null) scrubber.cancel();
        ui.removeCallbacks(vodSeekHide); ui.removeCallbacks(vodMetaTimer);
        overlay.setVodPreview(-1, 0);
        overlay.setVodPaused(false);
        overlay.closeVodOverlays();
        if (!vodMode) return;
        vodMode = false;
        replayUi = false;
        overlay.setReplayMode(false);
        overlay.setVodMode(false);
        overlay.show();
    }

    /* ============ VOD 调试入口（--es vodurl）：仍走独立实例，仅调试用 ============ */

    private void enterVodMode(String url, String name) {
        enterVodMode(url, name, null, Prefs.thirdCore());
    }

    /** 影视流 VOD 播放：core 指定内核（系统/IJK/Media3），headers 为直连请求头。 */
    private void enterVodMode(String url, String name, String headers, int core) {
        vodMode = true;
        // 换台重入：先释放旧 VodPlayer 并移除其 View，避免多个播放器 View 叠加抢占 surface。
        if (vodPlayer != null) { try { vodPlayer.close(); } catch (Throwable ignore) {} vodPlayer = null; }
        if (vodView != null) { try { root.removeView(vodView); } catch (Throwable ignore) {} vodView = null; }
        // VOD 模式：停掉直播播放器与代理，隐藏直播页面；复用同一个 PlayerOverlay
        // 显示进度条与倍速/跳片头/跳片尾 chip（不再新建 HUD 窗口）。
        // ★ 必须真正 stop 直播三内核，只 GONE 不停会让直播 Media3 与 VOD Media3
        // 两个解码器实例并存 → ion OOM → MediaCodecVideoRenderer error → 有声音无画面。
        try { video.stopPlayback(); video.setVisibility(View.GONE); } catch (Throwable ignore) {}
        if (soft != null) try { soft.stop(); soft.setVisibility(View.GONE); } catch (Throwable ignore) {}
        if (media3 != null) try { media3.stop(); media3.setVisibility(View.GONE); } catch (Throwable ignore) {}
        streamKey = "";   // 防止直播 watchdog 误以为还在播、触发 playCurrent 重启直播内核
        try { home.setVisibility(View.GONE); } catch (Throwable ignore) {}
        try { chScreen.setVisibility(View.GONE); } catch (Throwable ignore) {}
        try { guide.setVisibility(View.GONE); } catch (Throwable ignore) {}
        try { settings.setVisibility(View.GONE); } catch (Throwable ignore) {}

        vodPlayer = new VodPlayer(this);
        vodPlayer.setCore(core);   // 影视流按当前设置的内核播放（系统/IJK/Media3 均可）
        vodPlayer.setListener(new VodPlayer.Listener() {
            public void onPrepared(int w, int h) { Diag.step("VOD onPrepared " + w + "x" + h); }
            public void onFirstFrame() { Diag.step("VOD 首帧上屏"); }
            public void onProgress(long pos, long dur) { overlay.setVodProgress(pos, dur); }
            public void onEnded() { toast("VOD 播放结束"); }
            public void onError(String message) { Diag.fail(message, null); toast(message); }
        });
        String key = "vod_" + Integer.toHexString(url.hashCode());
        vodPlayer.open(key, url, headers);
        // 播放器 View 必须 attach 到窗口才有 surface；加在 overlay 之下（index 0）。
        android.view.View vv = vodPlayer.getView();
        if (vv != null) {
            vodView = vv;
            root.addView(vv, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        // 复用 PlayerOverlay：同一条进度条 + chip 标签区。
        overlay.setVodMode(true);
        overlay.setVodTitle(name == null || name.length() == 0 ? "VOD 点播" : name);
        overlay.setVodSpeed(1f);
        overlay.setVisibility(View.VISIBLE);   // 初始为 GONE，show() 不会改 visibility
        overlay.hide();   // 进入播放默认只有画面，控件需触发(menu/触摸)才显示
        playerMode = false;   // 走独立的 handleVodKey，不进直播 handlePlayerKey
        Diag.step("VOD POC 模式启动（复用 PlayerOverlay）：" + url);
    }

    /** VOD 遥控（对齐 NuvioTV 三态 + meta/info 页）。 */
    private boolean handleVodKey(int c, KeyEvent e) {
        if (vodPlayer == null && !vodMode) return false;
        int rep = e == null ? 0 : e.getRepeatCount();

        // ===== 倍速选择列表：上下选择、确定应用、返回关闭 =====
        if (overlay.vodSpeedOpen()) {
            switch (c) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    overlay.moveVodSpeedSel(-1); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    overlay.moveVodSpeedSel(1); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER: {
                    float sp = overlay.vodSpeedSelValue();
                    if (vodPlayer != null) vodPlayer.setSpeed(sp); else activeSetSpeed(sp);
                    overlay.setVodSpeed(sp);
                    overlay.closeVodSpeedList();
                    toast("播放速度 " + sp + "x");
                    return true;
                }
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_MENU:
                    overlay.closeVodSpeedList(); return true;
                default: return true;
            }
        }

        // ===== 媒体信息占位页：任意键关闭 =====
        if (overlay.vodInfoOpen()) {
            if (c != KeyEvent.KEYCODE_BACK) { overlay.toggleVodInfo(); }
            else overlay.toggleVodInfo();
            return true;
        }

        // ===== 暂停超时 meta 信息页：确定/播放键恢复，其他键回到控件层 =====
        if (overlay.vodMetaOpen()) {
            switch (c) {
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                    toggleVodPause();              // 恢复播放
                    return true;
                default:
                    ui.removeCallbacks(vodMetaTimer);
                    overlay.closeVodMeta();
                    overlay.openVodControls(1);    // 回控件层，焦点在播放/暂停
                    overlay.show();
                    return true;
            }
        }

        // ===== 完整控件层：二维焦点（进度条在上，按钮行在下）=====
        if (overlay.vodControlsOpen()) {
            if (overlay.vodProgressFocused()) {
                // 进度条焦点：左右直接调进度（保持控件层，不切快进覆盖层）；上下回到此前按钮
                switch (c) {
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        seekScrubber().onKey(-1, rep); return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        seekScrubber().onKey(1, rep); return true;
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        overlay.vodFocusFromProgress(); bumpOverlay(); return true;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_NUMPAD_ENTER:
                        toggleVodPause(); return true;
                    case KeyEvent.KEYCODE_BACK:
                    case KeyEvent.KEYCODE_MENU:
                        overlay.closeVodOverlays(); overlay.hide(); return true;
                    default: break;
                }
            } else {
                // 按钮行焦点：左右水平移动；上移到进度条（记住来路）；下移隐藏控件
                switch (c) {
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT: {
                        int n = overlay.vodItemCount();   // 1(进度条)+按钮项数
                        int f = overlay.vodFocus();
                        if (f < 1) f = 1;
                        if (c == KeyEvent.KEYCODE_DPAD_LEFT) f = Math.max(1, f - 1);
                        else f = Math.min(n - 1, f + 1);
                        overlay.vodFocus(f); bumpOverlay(); return true;
                    }
                    case KeyEvent.KEYCODE_DPAD_UP:
                        overlay.vodFocusToProgress(); bumpOverlay(); return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        overlay.closeVodOverlays(); overlay.hide(); return true;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_NUMPAD_ENTER: {
                        int id = overlay.vodFocusId();
                        // 长按倍速按钮(3) → 回 1.0x；短按 → 弹倍速列表
                        if (id == 3 && rep > 0) {
                            if (vodPlayer != null) vodPlayer.setSpeed(1f); else activeSetSpeed(1f);
                            overlay.setVodSpeed(1f);
                            toast("播放速度 1.0x");
                            return true;
                        }
                        if (id >= 0) handleVodChip(id);
                        return true;
                    }
                    case KeyEvent.KEYCODE_MENU:
                    case KeyEvent.KEYCODE_BACK:
                        if (overlay.vodMoreOpen()) { overlay.toggleVodMore(false); return true; }
                        overlay.closeVodOverlays(); overlay.hide(); return true;
                    default: break;
                }
            }
        }

        // ===== 快进覆盖层：左右继续 preview，松手 commit =====
        if (overlay.vodSeekOpen()) {
            switch (c) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    seekScrubber().onKey(-1, rep); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    seekScrubber().onKey(1, rep); return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_MENU:
                case KeyEvent.KEYCODE_BACK:
                    if (scrubber != null && scrubber.previewing()) scrubber.onRelease();
                    overlay.closeVodOverlays(); overlay.hide();
                    return true;
                default: break;
            }
        }

        // ===== 纯播放态（无覆盖层）=====
        switch (c) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                overlay.show(); overlay.openVodSeek(); seekScrubber().onKey(-1, rep); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                overlay.show(); overlay.openVodSeek(); seekScrubber().onKey(1, rep); return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                overlay.show(); overlay.openVodControls(1); bumpOverlay(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                toggleVodPause(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (vodPlayer != null ? !vodPlayer.isPlaying() : !activeIsPlaying()) toggleVodPause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (vodPlayer != null ? vodPlayer.isPlaying() : activeIsPlaying()) toggleVodPause();
                return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                overlay.show(); overlay.openVodSeek(); seekScrubber().onKey(1, rep); return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                overlay.show(); overlay.openVodSeek(); seekScrubber().onKey(-1, rep); return true;
            case KeyEvent.KEYCODE_INFO:
                overlay.show(); overlay.toggleVodInfo(); return true;
            case KeyEvent.KEYCODE_MENU:
                overlay.show(); overlay.openVodControls(1); bumpOverlay(); return true;
            case KeyEvent.KEYCODE_BACK:
                exitVod(); return true;
            default:
                return false;
        }
    }

    /** VOD 退出：原路返回（从哪进回哪，默认首页），与直播 exitPlayer 一致。 */
    private void exitVod() {
        if (scrubber != null) { scrubber.cancel(); scrubber = null; }
        ui.removeCallbacks(vodSeekHide); ui.removeCallbacks(vodMetaTimer);
        overlay.setVodPreview(-1, 0);
        overlay.setVodPaused(false);
        overlay.closeVodOverlays();
        if (vodPlayer != null) { try { vodPlayer.close(); } catch (Throwable ignore) {} vodPlayer = null; }
        if (vodView != null) { try { root.removeView(vodView); } catch (Throwable ignore) {} vodView = null; }
        vodMode = false;
        replayUi = false;
        overlay.setReplayMode(false);
        overlay.setVodMode(false);
        overlay.setVisibility(View.GONE);
        playerMode = false;
        screen = -1;
        showScreen(prevScreen >= 0 ? prevScreen : S_HOME);
    }

    /** 画面比例：0原始 1拉伸 2适应 3填充（作用于系统 VideoView；其它内核占位提示）。 */
    private void applyAspectMode(int mode) {
        try {
            if (activeCore(currentKey()) == Prefs.CORE_SYSTEM && video != null) {
                // VideoView 不公开 scaling API：反射取内部 MediaPlayer 设置缩放模式
                java.lang.reflect.Field f = android.widget.VideoView.class.getDeclaredField("mMediaPlayer");
                f.setAccessible(true);
                android.media.MediaPlayer mp = (android.media.MediaPlayer) f.get(video);
                if (mp != null) {
                    mp.setVideoScalingMode(mode == 1
                            ? android.media.MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                            : android.media.MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT);
                }
            }
        } catch (Throwable ignore) {}
    }

    /** 暂停 5s 无操作后显示 meta 信息页（NuvioTV schedulePauseOverlay）。 */
    private final Runnable vodMetaTimer = new Runnable() {
        public void run() {
            if (overlay != null && overlay.isVodPaused() && !overlay.vodMetaOpen()) {
                overlay.openVodMeta();   // 焦点在 meta 页，等待确定键恢复
            }
        }
    };

    /** 暂停/恢复；暂停先显示控件层（可调进度），5s 后转 meta 页。 */
    private void toggleVodPause() {
        boolean nowPlaying = vodPlayer != null ? vodPlayer.isPlaying() : activeIsPlaying();
        ui.removeCallbacks(vodMetaTimer);
        if (nowPlaying) {
            if (vodPlayer != null) vodPlayer.pause(); else activePause();
            overlay.setVodPaused(true);
            overlay.closeVodOverlays();
            overlay.openVodControls(1);   // 暂停先出控件层，焦点在播放/暂停
            overlay.show();
            ui.postDelayed(vodMetaTimer, 5000L);
        } else {
            if (vodPlayer != null) vodPlayer.resume(); else activeResume();
            overlay.setVodPaused(false);
            overlay.closeVodOverlays();
            overlay.hide();
        }
    }

    /* ===== VOD 粗扫/微调状态机（UI 时钟预览与真实 Seek 解耦） ===== */
    private SeekScrubber scrubber;
    /** NuvioTV：快进覆盖层松手后 1.5s 自动收起。 */
    private final Runnable vodSeekHide = new Runnable() {
        public void run() {
            if (overlay != null && overlay.vodSeekOpen() && !overlay.isVodPaused()) {
                overlay.closeVodOverlays();
                overlay.hide();
            }
        }
    };
    private SeekScrubber seekScrubber() {
        if (scrubber == null) scrubber = new SeekScrubber(new SeekScrubber.Cb() {
            public long basePosition() { return vodPlayer != null ? vodPlayer.position() : activePosition(); }
            public long duration() { return vodPlayer != null ? vodPlayer.duration() : activeDuration(); }
            public void onPreview(long pos, long dur) {
                ui.removeCallbacks(vodSeekHide); ui.removeCallbacks(vodMetaTimer);
                overlay.show(); overlay.setVodPreview(pos, dur);
            }
            public void onCommit(long target) {
                vodSeekTo(target);                 // 松手一次性精确 Seek
                overlay.setVodPreview(-1, 0);      // 恢复正常进度显示
                ui.removeCallbacks(vodSeekHide); ui.removeCallbacks(vodMetaTimer);
                ui.postDelayed(vodSeekHide, 1500); // 快进层短暂停留后收起
            }
        });
        return scrubber;
    }

    /** seek：调试独立实例用 vodPlayer；共用模式操作当前活跃播放器。 */
    private void vodSeek(long delta) {
        if (vodPlayer != null) vodPlayer.seekBy(delta);
        else activeSeekBy(delta);
    }
    private void vodSeekTo(long ms) {
        if (vodPlayer != null) { long d = vodPlayer.duration(); vodPlayer.seekBy(ms - vodPlayer.position()); }
        else {
            Media3Player m = media3Now();
            if (m != null) m.seekTo(ms);
            else if (activeCore(currentKey()) == Prefs.CORE_IJK && soft != null) soft.seekToMs(ms);
            else video.seekTo((int) ms);
        }
    }
    private float activeSpeed() {
        try {
            Media3Player m = media3Now();
            if (m != null) return m.speed();
            if (activeCore(currentKey()) == Prefs.CORE_IJK && soft != null) return soft.speed();
            return 1f;
        } catch (Throwable t) { return 1f; }
    }
    private void activeSetSpeed(float s) {
        try {
            Media3Player m = media3Now();
            if (m != null) { m.setSpeed(s); return; }
            if (activeCore(currentKey()) == Prefs.CORE_IJK && soft != null) { soft.setSpeed(s); return; }
            // 系统内核 API23 倍速由 SystemCore 反射；共用模式用 VideoView 无直接入口，忽略
        } catch (Throwable ignore) {}
    }

    /** VOD 控件 id → 动作。核心能力真实现；内容类(字幕/音轨/来源/剧集)为阶段占位。 */
    private void handleVodChip(int id) {
        if (vodPlayer == null && !vodMode) return;
        switch (id) {
            case 0: toggleVodPause(); break;             // 暂停/播放
            case 1: vodSeek(-10000L); break;             // 快退10s
            case 2: vodSeek(10000L); break;              // 快进10s
            case 3: { // 播放速度：弹出倍速选择列表（NuvioTV SpeedSelectionDialog）
                float curSpeed = vodPlayer != null ? vodPlayer.speed() : activeSpeed();
                overlay.openVodSpeedList(curSpeed);
                break;
            }
            case 16: { // 画面比例：原始/拉伸/适应/填充
                int mode = overlay.cycleAspect();
                applyAspectMode(mode);
                toast("画面比例 " + overlay.aspectName());
                break;
            }
            case 4: vodSeekTo(0); break;                // 跳过片头
            case 5: {                                   // 跳过片尾
                long d = vodPlayer != null ? vodPlayer.duration() : activeDuration();
                vodSeekTo(d > 30000L ? d - 30000L : 0);
                break;
            }
            case 10: // 媒体信息：占位页面
                overlay.show(); overlay.toggleVodInfo(); break;
            case 6:  // 剧集
            case 11: // 网络质量
            case 12: // 字幕
            case 13: // 音轨
            case 14: // 来源
            case 15: // 填充拉伸
                toast(vodPlaceholder(id)); break;
            case 7: overlay.toggleVodMore(true); break;  // 更多 → 展开折叠行
            case 9: overlay.toggleVodMore(false); break; // 返回 → 收起折叠行
            default: break;
        }
    }

    private String vodPlaceholder(int id) {
        switch (id) {
            case 6: return "剧集列表 · 阶段2";
            case 10: return "媒体信息 · 阶段3";
            case 11: return "网络质量 · 阶段3";
            case 12: return "字幕 · 阶段3";
            case 13: return "音轨 · 阶段3";
            case 14: return "线路来源 · 阶段1";
            case 15: return "填充拉伸 · 阶段3";
            default: return "后续阶段支持";
        }
    }

    /* ==================== ANR 自检（V10.61） ====================
     * 设备无 root 读不到 /data/anr/traces.txt：独立守护线程每 1s ping 主线程，
     * 超过 3.5s 未响应（早于系统 5s ANR 阈值）即把主线程栈打到 logcat。
     * 只取主线程栈，避免 getAllStackTraces() 的全局 safepoint 卡死加剧 ANR。 */
    private volatile long anrPingAt = 0L;
    private volatile boolean anrWatchRunning = false;
    private Thread anrWatchThread;

    private void startAnrWatch() {
        if (anrWatchRunning) return;
        anrWatchRunning = true;
        anrPingAt = System.currentTimeMillis();
        anrWatchThread = new Thread(new Runnable() {
            public void run() {
                long lastDumpAt = 0L;
                while (anrWatchRunning) {
                    try { Thread.sleep(1000L); } catch (InterruptedException ignore) { break; }
                    long now = System.currentTimeMillis();
                    // 主线程超过 3.5s 未消费 ping → 疑似 ANR，赶在系统 5s 前打栈
                    if (now - anrPingAt > 3500L) {
                        if (now - lastDumpAt >= 10_000L) {   // 10s 内只打一次，避免刷屏
                            Diag.log("ANR 自检：主线程 " + (now - anrPingAt) + "ms 未响应，dump 主线程栈");
                            dumpMainStack();
                            lastDumpAt = now;
                        }
                        continue;
                    }
                    ui.post(new Runnable() {
                        public void run() { anrPingAt = System.currentTimeMillis(); }
                    });
                }
            }
        }, "anr-watch");
        anrWatchThread.setDaemon(true);
        anrWatchThread.start();
    }

    /** 只取主线程栈（轻量、无全局 safepoint），定位主线程卡死点。 */
    private static void dumpMainStack() {
        try {
            Thread main = android.os.Looper.getMainLooper().getThread();
            StackTraceElement[] st = main.getStackTrace();
            StringBuilder sb = new StringBuilder("ANR 主线程栈 [" + main.getState() + "] ");
            int n = Math.min(st == null ? 0 : st.length, 30);
            for (int i = 0; i < n; i++) sb.append(st[i].toString()).append(" | ");
            Diag.log(sb.toString());
        } catch (Throwable t) {
            Diag.log("ANR 主线程栈 dump 失败：" + t.getMessage());
        }
    }

    protected void onDestroy() {
        super.onDestroy();
        anrWatchRunning = false;
        ui.removeCallbacks(prefetchTask); pendingPrefetchIdx = -1;
        if (scrubber != null) { scrubber.cancel(); scrubber = null; }
        if (vodPlayer != null) { vodPlayer.close(); vodPlayer = null; }
        ui.removeCallbacksAndMessages(null);
        LiveProxy.setH5eNotice(null);
        hideUaInline();
        if (proxy != null) proxy.stop();
        if (soft != null) soft.release();
        if (media3 != null) media3.release();
        if (keyTone != null) { try { keyTone.release(); } catch (Throwable ignore) {} keyTone = null; }
    }
}
