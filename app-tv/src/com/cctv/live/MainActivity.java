package com.cctv.live;

import android.app.Activity;
import android.graphics.Color;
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
    private Nav nav;
    private HomeScreen home;
    private ChannelScreen chScreen;
    private GuideScreen guide;
    private SettingsScreen settings;
    private PlayerOverlay overlay;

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
    private int pending = -1;

    private static String clockCache = "";
    private static long clockAt = 0;

    /* ==================== 生命周期 ==================== */

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // 老电视的网络栈常常先解析到 IPv6，而 IPv6 实际不可路由，连接会失败或长时间挂起。
        // 强制走 IPv4（libcore 认这个属性），比逐个地址回退更省时间。
        try { System.setProperty("java.net.preferIPv4Stack", "true"); } catch (Throwable ignore) {}
        Diag.reset();
        Diag.log("==== app start, " + android.os.Build.MODEL + " / API " + android.os.Build.VERSION.SDK_INT
                + " / " + android.os.Build.VERSION.RELEASE + " / 系统时间 "
                + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(new java.util.Date()) + " ====");

        DisplayMetrics dm = getResources().getDisplayMetrics();
        Ui.init(dm);
        Prefs.init(this);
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

        home = new HomeScreen(this);
        chScreen = new ChannelScreen(this);
        guide = new GuideScreen(this);
        settings = new SettingsScreen(this);

        addScreen(home);
        addScreen(chScreen);
        addScreen(guide);
        addScreen(settings);

        nav = new Nav(this);
        nav.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        nav.setListener(new Nav.Listener() {
            public void onNavSelect(int index) {
                showScreen(index == Nav.IT_GUIDE ? S_GUIDE : index == Nav.IT_SET ? S_SET : S_CH);
            }

            public void onNavExit() {
                showScreen(screen);
            }
        });
        root.addView(nav);

        overlay = new PlayerOverlay(this);
        overlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setVisibility(View.GONE);
        root.addView(overlay);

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
        nav.setVisibility(View.VISIBLE);
        overlay.setVisibility(View.GONE);
        nav.setCurrent(s);

        Screen v = screenView();
        v.setVisibility(View.VISIBLE);
        if (s == S_HOME) home.resetFocus();
        if (s == S_CH) chScreen.onEnterScreen();
        if (s == S_GUIDE) guide.onEnterScreen();
        if (s == S_SET) settings.onEnterScreen();
        v.requestFocus();
    }

    void focusNav() {
        nav.setCurrent(screen);
        nav.requestFocus();
        nav.focusTop(screen == S_GUIDE ? Nav.IT_GUIDE : screen == S_SET ? Nav.IT_SET : Nav.IT_LIVE);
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
        restartPlayer(Uri.parse(proxy.streamUrl(key, "fhd")), key);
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
        ui.postDelayed(new Runnable() {
            public void run() {
                if (!key.equals(streamKey)) return;
                try {
                    video.setVideoURI(uri);
                    video.start();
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
            if (video.isPlaying() && video.getCurrentPosition() > 0) {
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
        video.stopPlayback();
        playCurrent();
    }

    private void prefetchAround(int idx) {
        EpgRepo.prefetch(Channels.ALL.get(idx).key);
        if (idx + 1 < Channels.ALL.size()) EpgRepo.prefetch(Channels.ALL.get(idx + 1).key);
    }

    void previewChannel(Channels.Ch ch) {
        if (playerMode || !Prefs.preview()) return;
        pending = Channels.indexOf(ch.key);
        ui.removeCallbacks(previewTask);
        ui.postDelayed(previewTask, 280);
    }

    private final Runnable previewTask = new Runnable() {
        public void run() {
            if (playerMode || pending < 0 || pending == playing) return;
            playing = pending;
            Prefs.lastChannel(playing);
            playCurrent();
        }
    };

    /* ==================== 播放器 ==================== */

    void enterPlayer() {
        prevScreen = screen;
        playerMode = true;
        home.setVisibility(View.GONE);
        chScreen.setVisibility(View.GONE);
        guide.setVisibility(View.GONE);
        settings.setVisibility(View.GONE);
        nav.setVisibility(View.GONE);
        overlay.setVisibility(View.VISIBLE);
        overlay.setAlpha(0f);
        overlay.show();
        bumpOverlay();
        if (!Channels.ALL.get(playing).key.equals(streamKey)) playCurrent();
        root.requestFocus();
    }

    private void exitPlayer() {
        playerMode = false;
        overlay.setVisibility(View.GONE);
        screen = -1;
        showScreen(prevScreen);
    }

    private final Runnable hideOverlay = new Runnable() {
        public void run() {
            if (playerMode) overlay.hide();
        }
    };

    private void bumpOverlay() {
        overlay.show();
        ui.removeCallbacks(hideOverlay);
        ui.postDelayed(hideOverlay, 4000);
    }

    /** 播放器按菜单键：直接跳到电视指南并定位当前频道。 */
    private void openGuideFromPlayer() {
        playerMode = false;
        overlay.setVisibility(View.GONE);
        guide.setRow(playing);
        screen = -1;
        showScreen(S_GUIDE);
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

    String qualityLabel() { return "1080P"; }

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
        if (playerMode) { exitPlayer(); return true; }
        View f = getCurrentFocus();
        if (f == nav) {
            // 侧边栏上返回 = 退出，二次确认避免误触
            long now = System.currentTimeMillis();
            if (now - lastBackAt < 2000) { finish(); return true; }
            lastBackAt = now;
            toast("再按一次返回键退出");
            return true;
        }
        if (f instanceof Screen) { focusNav(); return true; }
        finish();
        return true;
    }

    private boolean handlePlayerKey(int c) {
        switch (c) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                zap(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                zap(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                bumpOverlay();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                overlay.hide();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                // 停在第 3 次失败上时，确定键 = 重连（用户唯一的"再试一次"入口）
                if (playErr > 2 && !buffering) {
                    playErr = 0;
                    Diag.reset();
                    playCurrent();
                    return true;
                }
                if (overlay.overlayVisible()) {
                    overlay.hide();
                    ui.removeCallbacks(hideOverlay);
                } else {
                    bumpOverlay();
                }
                return true;
            case KeyEvent.KEYCODE_MENU:
                openGuideFromPlayer();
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
            nav.invalidate();
            ui.postDelayed(this, 30000);
        }
    };

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        if (proxy != null) proxy.stop();
    }
}
