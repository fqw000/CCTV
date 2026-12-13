package com.cctv.live;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.widget.VideoView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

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
    /** V10.13：IjkPlayer 软解播放器（仅降级 H5E 时启用），与 video 二选一。 */
    private SoftPlayer soft;
    private boolean softMode = false;
    private HomeScreen home;
    private ChannelScreen chScreen;
    private GuideScreen guide;
    private SettingsScreen settings;
    private PlayerOverlay overlay;
    /** V10.14：播放页弹出面板（频道列表 / 清晰度 / 线路）与半屏 EPG。 */
    private ListSheet listSheet;
    private EpgSheet epgSheet;
    private InputScreen inputScreen;
    private boolean listSheetOpen = false;
    private boolean epgSheetOpen = false;
    private boolean channelPickerOpen = false;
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
        Http.init(this);   // V10.13：恢复学到的成功 IP
        Sources.init(this); // V10.14：EPG源 / 播放列表 / 全局UA
        EpgRepo.init(this);
        EpgRepo.setListener(new EpgRepo.Cb() {
            public void onLoaded(String channel) {
                if (home != null) home.invalidate();
                if (chScreen != null) chScreen.onEpg(channel);
                if (guide != null) guide.onEpg(channel);
            }
        });

        playing = Math.max(0, Math.min(Prefs.lastChannel(), Channels.ALL.size() - 1));
        devSrc = getIntent() == null ? null : getIntent().getStringExtra("src");
        // V10.13：软解开关（设置页）。--es soft 1 可强制开启用于调试。
        softMode = Prefs.softDecode();
        if (getIntent() != null && "1".equals(getIntent().getStringExtra("soft"))) {
            softMode = true;
        }
        if (softMode) Diag.step("IJK 软解模式已开启");

        buildUi();
        showScreen(S_HOME);
        startProxy();
        ui.post(clockTick);
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        video = new VideoView(this);
        video.setFocusable(false);
        video.setFocusableInTouchMode(false);
        video.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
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
                buffering = false;
                playErr++;
                Diag.fail("播放器错误 what=" + what + " extra=" + extra
                        + "（第 " + playErr + " 次，已推 " + (Diag.bytes / 1024) + "KB）", null);
                overlay.invalidate();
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
                    buffering = false;
                    playErr++;
                    Diag.fail("IJK 播放器错误 what=" + what + " extra=" + extra
                            + "（第 " + playErr + " 次）", null);
                    overlay.invalidate();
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

        // V10.14：取消左侧菜单栏，首页成为唯一枢纽（已移除 Nav）。

        overlay = new PlayerOverlay(this);
        overlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setVisibility(View.GONE);
        root.addView(overlay);

        overlay.setCb(new PlayerOverlay.Cb() {
            public void onChannelClick() { openChannelPicker(); }
            public void onQualityClick() { openQualityPicker(); }
            public void onLineClick() { openLinePicker(); }
            public void onKey(int keyCode) {
                if (playerMode && !listSheetOpen && !epgSheetOpen) handlePlayerKey(keyCode);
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

        audio = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        setContentView(root);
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
        if (s == S_HOME) home.resetFocus();
        if (s == S_CH) chScreen.onEnterScreen();
        if (s == S_GUIDE) guide.onEnterScreen();
        if (s == S_SET) settings.onEnterScreen();
        v.requestFocus();
    }

    /** V10.14：所有页面的返回兜底到首页。 */
    void goHome() {
        if (playerMode) exitPlayer();
        showScreen(S_HOME);
        home.focusChannels();
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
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
        playing = Channels.indexOf(ch.key);
        Prefs.lastChannel(playing);
        playErr = 0;
        Diag.reset();
        playCurrent();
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
        streamKey = key;
        restartPlayer(Uri.parse(proxy.streamUrl(key, Prefs.quality())), key);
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
        buffering = true;
        ui.removeCallbacks(bufPoll);
        bufTries = 0;
        try { video.stopPlayback(); } catch (Throwable ignore) {}
        if (softMode && soft != null) try { soft.stop(); } catch (Throwable ignore) {}
        ui.postDelayed(new Runnable() {
            public void run() {
                if (!key.equals(streamKey)) return;
                try {
                    if (softMode && soft != null) {
                        video.setVisibility(View.GONE);
                        soft.setVisibility(View.VISIBLE);
                        soft.setDataSource(uri.toString());
                        soft.start();
                    } else {
                        soft.setVisibility(View.GONE);
                        video.setVisibility(View.VISIBLE);
                        video.setVideoURI(uri);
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

    private int bufTries = 0;
    private int playErr = 0;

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
            boolean playingNow = (softMode && soft != null)
                    ? soft.isPlaying() && soft.position() > 0
                    : video.isPlaying() && video.getCurrentPosition() > 0;
            if (playingNow) {
                buffering = false;
                playErr = 0;
                if (Diag.segs > 0) Diag.err = "";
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

    void reconnect() {
        try { video.stopPlayback(); } catch (Throwable ignore) {}
        if (softMode && soft != null) try { soft.stop(); } catch (Throwable ignore) {}
        playCurrent();
    }

    private void prefetchAround(int idx) {
        EpgRepo.prefetch(Channels.ALL.get(idx).key);
        if (idx + 1 < Channels.ALL.size()) EpgRepo.prefetch(Channels.ALL.get(idx + 1).key);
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
        if (!BkChannel.supported(key)) return;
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
        prevScreen = screen;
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
        epgSheetOpen = false;
        channelPickerOpen = false;
        listSheetOpen = false;
        if (epgSheet != null) epgSheet.setVisibility(View.GONE);
        if (listSheet != null) listSheet.setVisibility(View.GONE);
        overlay.setVisibility(View.GONE);
        screen = -1;
        // V10.14：返回兜底首页（不再回到来源页），保持与遥控器一致
        showScreen(S_HOME);
        home.focusChannels();
    }

    private final Runnable hideOverlay = new Runnable() {
        public void run() {
            if (playerMode) overlay.hide();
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
                    reconnect();
                }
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

    /** 供设置页调用：弹出文本输入面板。 */
    void promptInput(String title, String initial, InputScreen.Cb cb) {
        inputScreen.open(title, initial, cb);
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

    private void zap(int delta) {
        int n = Channels.ALL.size();
        playing = (playing + delta + n) % n;
        Prefs.lastChannel(playing);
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
        String q = Prefs.nextQuality();
        toast("清晰度 → " + Prefs.qualityLabel());
        if (playerMode) reconnect();
        if (settings != null) settings.invalidate();
        if (overlay != null) overlay.invalidate();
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

    /* ==================== 全局按键 ==================== */

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        int c = e.getKeyCode();

        if (c == KeyEvent.KEYCODE_BACK) return handleBack();

        if (c >= KeyEvent.KEYCODE_0 && c <= KeyEvent.KEYCODE_9) {
            handleDigit(c - KeyEvent.KEYCODE_0);
            return true;
        }

        if (playerMode) return handlePlayerKey(c);
        return super.dispatchKeyEvent(e);
    }

    private long lastBackAt = 0;

    private boolean handleBack() {
        if (inputScreen != null && inputScreen.getVisibility() == View.VISIBLE) {
            inputScreen.handleKey(KeyEvent.KEYCODE_BACK, null);
            return true;
        }
        if (playerMode) {
            if (listSheetOpen) { closeListSheet(); return true; }
            if (epgSheetOpen) { closeEpgSheet(); return true; }
            exitPlayer();
            return true;
        }
        // V10.14：任何页面返回都兜底到首页；首页再返回二次确认退出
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

    private boolean handlePlayerKey(int c) {
        // 弹出面板优先消费按键
        if (listSheetOpen) {
            listSheet.handleKey(c, null);
            return true;
        }
        if (epgSheetOpen) {
            epgSheet.handleKey(c, null);
            return true;
        }
        switch (c) {
            // V10.14：上下键换台（与遥控器一致）
            case KeyEvent.KEYCODE_DPAD_UP:
                zap(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                zap(1);
                return true;
            // 左右键：回放控制。当前源仅直播、无回放 → 不响应操作。
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                toast("当前频道无回放");
                return true;
            case KeyEvent.KEYCODE_VOLUME_UP:
                adjustVolume(1);
                return true;
            case KeyEvent.KEYCODE_VOLUME_DOWN:
                adjustVolume(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (playErr > 2 && !buffering) {
                    playErr = 0;
                    Diag.reset();
                    playCurrent();
                    return true;
                }
                overlay.toggle();
                ui.removeCallbacks(hideOverlay);
                return true;
            case KeyEvent.KEYCODE_INFO:
                openQualityPicker();   // 信息键 → 清晰度选择面板
                return true;
            case KeyEvent.KEYCODE_MENU:
                openEpgSheet();        // 菜单键 → 半屏节目单（覆盖）
                return true;
            default:
                return true;   // 播放页吞掉其余按键，避免误触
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
            Prefs.lastChannel(playing);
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
        if (proxy != null) proxy.stop();
        if (soft != null) soft.release();
    }
}
