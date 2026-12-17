package com.cctv.live;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * 点播详情页：backdrop + 元信息 + 按钮行 + 剧集网格。
 * 线路选择走右侧抽屉（nuvio 风格），左侧保留影片信息，不再用居中半屏弹层。
 * 面板几何与直播 guide/settings 一致：浮层 + 遮罩，非全屏。
 */
final class VodDetailScreen extends Screen {

    private Vod.Item item;
    private List<Vod.Stream> streams = null;
    private boolean loadingStreams = false;
    private String err = "";
    private Vod.Video streamVideo = null;   // 当前线路是按哪一集解析的
    private boolean checkingStreams = false;  // 连通性探测中
    private boolean autoPlayAfterCheck = false;  // 点播放时仍在检测：检测完自动起播

    // 焦点区：0=按钮行，1=剧集网格，2=右侧线路抽屉
    private int zone = 0;
    private int btnSel = 0;
    private int epSel = 0;
    private int epScroll = 0;
    private int seasonSel = -1;
    private int seasonScroll = 0;

    // 侧边线路抽屉
    private boolean drawerOpen = false;
    private int drawerSel = 0;
    private int drawerFilter = 0;   // 0=全部，1..n=origins
    private int drawerScroll = 0;
    private List<String> drawerOrigins = null;

    private static final String[] BTNS = {"播放", "选线路", "字幕", "收藏"};
    private boolean fav = false;

    private final Paint pPanel = Ui.fill(0xE6181819);
    private final Paint pDrawer = Ui.fill(0xF21C1C20);
    private final Paint pDrawerStroke = Ui.stroke(0x28FFFFFF, Ui.dpf(0.8f));
    // UHF 焦点语言：白底反色块（与设置页 pRowF / tRowF 完全一致）
    private final Paint pFocus = Ui.fill(0xFFFFFFFF);
    private final Paint pFocusDim = Ui.fill(0x22FFFFFF);
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint pCard = Ui.fill(0x20FFFFFF);

    private final Paint tTitle = Ui.text(21f, Ui.TEXT, true);
    private final Paint tMeta = Ui.text(11.5f, 0xFFD6D6DA, false);
    private final Paint tDesc = Ui.text(11f, Ui.TEXT2, false);
    private final Paint tBtn = Ui.text(11.5f, Ui.TEXT2, false);
    private final Paint tBtnOn = Ui.text(11.5f, 0xFF0A0A0B, true);
    private final Paint tSec = Ui.text(12.5f, Ui.TEXT, true);
    private final Paint tEp = Ui.text(10.5f, Ui.TEXT2, false);
    private final Paint tEpOn = Ui.text(10.5f, 0xFF0A0A0B, true);
    private final Paint tHint = Ui.text(9.5f, Ui.TEXT3, false);
    private final Paint tErr = Ui.text(11f, 0xFFFF8A70, false);
    private final Paint tDrawerTitle = Ui.text(13f, Ui.TEXT, true);
    private final Paint tFilter = Ui.text(10.5f, Ui.TEXT2, false);
    private final Paint tFilterOn = Ui.text(10.5f, 0xFF0A0A0B, true);
    private final Paint tLine = Ui.text(11f, Ui.TEXT, false);
    private final Paint tLineOn = Ui.text(11f, 0xFF0A0A0B, true);
    private final Paint tLineSub = Ui.text(9f, Ui.TEXT3, false);
    private final Paint tLineSubOn = Ui.text(9f, 0xFF333333, false);

    private final VodImageRepo.Cb imgCb = new VodImageRepo.Cb() {
        public void onImage(String key, Bitmap b) { invalidate(); }
    };

    VodDetailScreen(MainActivity a) { super(a); setWillNotDraw(false); }

    void open(Vod.Item it) {
        item = it;
        fav = it != null && VodRepo.isFavorite(it.id);
        zone = 0; btnSel = 0; epSel = 0; epScroll = 0; seasonSel = -1; seasonScroll = 0;
        drawerOpen = false; drawerSel = 0; drawerFilter = 0; drawerScroll = 0;
        checkingStreams = false; autoPlayAfterCheck = false;
        streams = null; streamVideo = null; err = "";
        resolveStreams(null, null);
        invalidate();
        if (it != null && it.id.length() > 0) {
            new Thread(new Runnable() {
                public void run() {
                    final Vod.Item enriched = VodService.mergedMeta(item);
                    uiPost(new Runnable() {
                        public void run() {
                            if (item == it || (item != null && item.id.equals(it.id))) {
                                item = enriched;
                                invalidate();
                            }
                        }
                    });
                }
            }, "vod-meta").start();
        }
    }

    /** addon + provider 合流；after 在 UI 线程执行。 */
    private void resolveStreams(final Vod.Video v, final Runnable after) {
        if (item == null) return;
        loadingStreams = true;
        err = "";
        invalidate();
        new Thread(new Runnable() {
            public void run() {
                final List<Vod.Stream> got = VodService.mergedStreams(item, v);
                uiPost(new Runnable() {
                    public void run() {
                        loadingStreams = false;
                        streams = got;
                        streamVideo = v;
                        err = (got == null || got.isEmpty())
                                ? "暂无可用线路（addon 与 provider 均无结果）" : "";
                        invalidate();
                        if (got != null && !got.isEmpty()) checkStreams(got);
                        if (after != null) after.run();
                    }
                });
            }
        }, "vod-streams").start();
    }

    /** 后台并发探测线路可用性，可用线路排前；焦点自动落到第一条可用线路。 */
    private void checkStreams(final List<Vod.Stream> list) {
        checkingStreams = true;
        new Thread(new Runnable() {
            public void run() {
                VodService.probeAndSort(list);
                uiPost(new Runnable() {
                    public void run() {
                        checkingStreams = false;
                        int first = firstAvailable();
                        if (first >= 0) { drawerSel = first; drawerScroll = 0; }
                        invalidate();
                        if (autoPlayAfterCheck) { autoPlayAfterCheck = false; playFirst(); }
                    }
                });
            }
        }, "vod-check").start();
    }

    /** 当前过滤下第一条可用线路索引，-1 表示没有。 */
    private int firstAvailable() {
        List<Vod.Stream> fs = filteredStreams();
        for (int i = 0; i < fs.size(); i++) if (fs.get(i).reachable == 1) return i;
        return -1;
    }

    private static boolean sameVideo(Vod.Video a, Vod.Video b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.id != null && a.id.equals(b.id);
    }

    private static void uiPost(Runnable r) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    private List<Vod.Video> episodes() {
        if (item == null) return null;
        if (seasonSel < 0) return item.videos;
        java.util.ArrayList<Vod.Video> out = new java.util.ArrayList<Vod.Video>();
        for (Vod.Video v : item.videos) if (v.season == seasonSel) out.add(v);
        return out;
    }

    private float panelX() { return Ui.panelX(getWidth()); }
    private float panelW() { return Ui.panelW(getWidth()); }
    private float panelTop() { return getHeight() * 0.30f; }
    private float panelBottom() { return getHeight() - Ui.dpf(20); }

    /* ==================== 线路抽屉数据 ==================== */

    private static String originOf(Vod.Stream s) {
        if (s.providerId != null && s.providerId.length() > 0) return s.providerId;
        if (s.addonUrl != null && s.addonUrl.length() > 0) {
            String u = s.addonUrl.replaceFirst("^https?://", "");
            int p = u.indexOf('/');
            return p > 0 ? u.substring(0, p) : u;
        }
        return "未标注";
    }

    private void buildOrigins() {
        drawerOrigins = new ArrayList<String>();
        if (streams == null) return;
        for (Vod.Stream s : streams) {
            String o = originOf(s);
            if (!drawerOrigins.contains(o)) drawerOrigins.add(o);
        }
    }

    /** 当前过滤条件下的线路。 */
    private List<Vod.Stream> filteredStreams() {
        List<Vod.Stream> out = new ArrayList<Vod.Stream>();
        if (streams == null) return out;
        String want = (drawerFilter > 0 && drawerOrigins != null
                && drawerFilter <= drawerOrigins.size()) ? drawerOrigins.get(drawerFilter - 1) : null;
        for (Vod.Stream s : streams) if (want == null || want.equals(originOf(s))) out.add(s);
        return out;
    }

    private void openDrawer() {
        if (loadingStreams) { act.toast("线路加载中，请稍候"); return; }
        if (streams == null || streams.isEmpty()) {
            act.toast(err.length() > 0 ? err : "暂无可用线路");
            return;
        }
        buildOrigins();
        drawerFilter = 0; drawerScroll = 0;
        int first = firstAvailable();
        drawerSel = first >= 0 ? first : 0;
        zone = 2;
        drawerOpen = true;
        invalidate();
    }

    private void closeDrawer() {
        drawerOpen = false;
        zone = 0;
        invalidate();
    }

    private void playDrawerStream() {
        List<Vod.Stream> fs = filteredStreams();
        if (fs.isEmpty() || drawerSel < 0 || drawerSel >= fs.size()) return;
        Vod.Stream chosen = fs.get(drawerSel);
        // 用户手动选到失效线路时自动跳到本来源第一条可用线路
        if (chosen.reachable == 2) {
            int alt = firstAvailable();
            if (alt < 0) { act.toast("该来源线路均不可用，试试其它来源"); return; }
            chosen = fs.get(alt); drawerSel = alt;
        }
        if (chosen.url == null || chosen.url.length() == 0) {
            act.toast("该线路需要外部播放器（暂未支持）");
            return;
        }
        drawerOpen = false;
        zone = 0;
        act.playVodStream(item, streamVideo, chosen);
    }

    /** 「播放」：直接用第一条可用线路起播，省去再选一次。 */
    private void playFirst() {
        if (loadingStreams) { act.toast("线路加载中，请稍候"); return; }
        drawerFilter = 0;   // 「播放」始终从全部来源里挑可用线路
        List<Vod.Stream> fs = filteredStreams();
        if (fs.isEmpty()) { act.toast("暂无可用线路"); return; }
        int idx = firstAvailable();
        if (idx < 0) {
            if (checkingStreams) {
                autoPlayAfterCheck = true;
                act.toast("正在检测可用线路，完成后自动播放");
            } else {
                act.toast("线路均不可用，请在线路栏查看来源");
                openDrawer();
            }
            return;
        }
        Vod.Stream chosen = fs.get(idx);
        if (chosen.url == null || chosen.url.length() == 0) {
            act.toast("该线路需要外部播放器（暂未支持）");
            return;
        }
        act.playVodStream(item, streamVideo, chosen);
    }

    /* ==================== 绘制 ==================== */

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, Ui.fill(0xB3000000));

        if (item == null) return;
        float top = panelTop(), bot = panelBottom();
        float px = panelX(), pw = panelW();
        Ui.rr(c, px, top, px + pw, bot, Ui.dpf(16), pPanel);
        Ui.rr(c, px, top, px + pw, bot, Ui.dpf(16), Ui.stroke(0x20FFFFFF, Ui.dpf(0.8f)));
        c.save();
        c.clipRect(px, top, px + pw, bot, android.graphics.Region.Op.REPLACE);

        Bitmap bg = VodImageRepo.get(item.backdrop, imgCb);
        if (bg != null) {
            Rect src = crop(bg, pw, bot - top);
            c.drawBitmap(bg, src, new Rect((int) px, (int) top, (int) (px + pw), (int) bot), null);
        }
        c.drawRect(px, top, px + pw, bot, Ui.fill(0xC0000000));
        c.drawRect(px, top, px + pw, bot, Ui.fill(0x66000000));

        float x0 = px + Ui.dpf(16);
        float leftW = drawerOpen ? pw * 0.54f - Ui.dpf(24) : pw - Ui.dpf(32);
        float rightEdge = px + pw - Ui.dpf(16);

        // ---------- 元信息（抽屉打开时只占左侧） ----------
        float y = top + Ui.dpf(12);
        Ui.drawTextTop(c, Ui.cut(item.name, tTitle, leftW), x0, y, tTitle);
        y += Ui.lineHeight(tTitle) + Ui.dpf(5);
        StringBuilder mb = new StringBuilder();
        if (item.rating.length() > 0) mb.append("★ ").append(item.rating).append("   ");
        if (item.releaseInfo.length() > 0) mb.append(item.releaseInfo).append("   ");
        if (item.runtime.length() > 0) mb.append(item.runtime).append("   ");
        if (Vod.TYPE_SERIES.equals(item.type)) mb.append("剧集 ").append(item.videos.size()).append(" 集");
        else mb.append("电影");
        Ui.drawTextTop(c, Ui.cut(mb.toString(), tMeta, leftW), x0, y, tMeta);
        y += Ui.lineHeight(tMeta) + Ui.dpf(4);
        if (item.genres.size() > 0) {
            StringBuilder gb = new StringBuilder();
            for (int i = 0; i < item.genres.size() && i < 4; i++) {
                if (i > 0) gb.append(" / ");
                gb.append(item.genres.get(i));
            }
            Ui.drawTextTop(c, Ui.cut(gb.toString(), tMeta, leftW), x0, y, tMeta);
            y += Ui.lineHeight(tMeta) + Ui.dpf(4);
        }
        if (item.description.length() > 0) {
            String[] lines = Ui.wrap(item.description, tDesc, leftW, drawerOpen ? 1 : 2);
            for (String ln : lines) {
                Ui.drawTextTop(c, ln, x0, y, tDesc);
                y += Ui.lineHeight(tDesc) + Ui.dpf(2);
            }
        }

        // ---------- 按钮行 ----------
        float by = y + Ui.dpf(8);
        float bx = x0;
        String[] labels = BTNS.clone();
        if (fav) labels[3] = "已收藏";
        for (int i = 0; i < labels.length; i++) {
            float w = tBtn.measureText(labels[i]) + Ui.dpf(20);
            boolean on = zone == 0 && btnSel == i;
            Ui.rr(c, bx, by, bx + w, by + Ui.dpf(24), Ui.dpf(12),
                    on ? pFocus : pFocusDim);
            Ui.textCenter(c, labels[i], bx + w / 2f, by + Ui.dpf(12),
                    on ? tBtnOn : tBtn);
            bx += w + Ui.dpf(7);
        }
        if (loadingStreams) {
            Ui.textLeft(c, "线路加载中…", x0, by + Ui.dpf(38), tHint);
        } else if (err.length() > 0 && (streams == null || streams.isEmpty())) {
            Ui.textLeft(c, err, x0, by + Ui.dpf(38), tErr);
        }

        // ---------- 剧集（抽屉打开时让位给线路栏） ----------
        if (!drawerOpen && Vod.TYPE_SERIES.equals(item.type)) {
            List<Vod.Video> eps = episodes();
            if (eps != null && !eps.isEmpty()) {
                float seasonY = by + Ui.dpf(36);
                drawSeasons(c, x0, seasonY, rightEdge);
                drawEpisodes(c, x0, seasonY + Ui.dpf(24), eps, rightEdge, bot - Ui.dpf(20));
            }
        }
        c.restore();

        if (drawerOpen) drawDrawer(c, top, bot);

        String hint = drawerOpen
                ? "◀ ▶ 切换来源  ▲ ▼ 选线路  确定 播放  返回 收起线路"
                : "◀ ▶ 选择  ▲ ▼ 换行  确定 播放/选集  返回 发现页";
        Ui.drawTextBottom(c, hint, px + Ui.dpf(12), H - Ui.dpf(4), tHint);
    }

    private void drawSeasons(Canvas c, float x0, float y, float maxRight) {
        List<Integer> seasons = new ArrayList<Integer>();
        java.util.SortedSet<Integer> set = new java.util.TreeSet<Integer>();
        for (Vod.Video v : item.videos) if (v.season >= 0) set.add(v.season);
        seasons.addAll(set);
        Ui.textLeft(c, "分集", x0, y + Ui.dpf(8), tSec);
        float sx = x0 + Ui.dpf(38);
        float[] widths = new float[seasons.size() + 1];
        widths[0] = tBtn.measureText("全部") + Ui.dpf(16);
        for (int i = 0; i < seasons.size(); i++)
            widths[i + 1] = tBtn.measureText(seasonLabel(seasons.get(i))) + Ui.dpf(16);
        int selected = seasonSel < 0 ? 0 : seasons.indexOf(seasonSel) + 1;
        if (selected < 0) selected = 0;
        // 保证选中项可见
        float used = Ui.dpf(38);
        while (seasonScroll < selected) {
            if (used + widths[seasonScroll] > maxRight - x0) break;
            used += widths[seasonScroll] + Ui.dpf(6);
            seasonScroll++;
        }
        while (seasonScroll > selected) seasonScroll--;
        for (int i = seasonScroll; i < widths.length; i++) {
            if (sx + widths[i] > maxRight) break;
            boolean on = i == selected;
            String label = i == 0 ? "全部" : seasonLabel(seasons.get(i - 1));
            Ui.rr(c, sx, y, sx + widths[i], y + Ui.dpf(20), Ui.dpf(10),
                    on ? pAccent : pCard);
            Ui.textCenter(c, label, sx + widths[i] / 2f, y + Ui.dpf(10),
                    on ? tBtnOn : tBtn);
            sx += widths[i] + Ui.dpf(6);
        }
    }

    private static String seasonLabel(int s) { return s == 0 ? "特辑" : ("第" + s + "季"); }

    private static final int EP_COLS = 8;
    private static final float EP_W = 92, EP_H = 38, EP_GAP = 8;

    private void drawEpisodes(Canvas c, float x0, float top, List<Vod.Video> eps,
                              float rightEdge, float bot) {
        float ew = Ui.dpf(EP_W), eh = Ui.dpf(EP_H), g = Ui.dpf(EP_GAP);
        int cols = Math.max(1, Math.min(EP_COLS, (int) ((rightEdge - x0 + g) / (ew + g))));
        int rowsVisible = Math.max(1, (int) ((bot - top + g) / (eh + g)));
        ensureEpVisible(cols, rowsVisible);
        for (int i = epScroll; i < Math.min(eps.size(), epScroll + cols * rowsVisible); i++) {
            int k = i - epScroll;
            float x = x0 + (k % cols) * (ew + g);
            float y = top + (k / cols) * (eh + g);
            boolean on = zone == 1 && epSel == i;
            Vod.Video v = eps.get(i);
            Ui.rr(c, x, y, x + ew, y + eh, Ui.dpf(6), on ? pFocus : pPanel);
            String epTitle = "S" + pad(v.season) + "E" + pad(v.episode) + "  " + v.title;
            Ui.textLeft(c, Ui.cut(epTitle, on ? tEpOn : tEp, ew - Ui.dpf(10)),
                    x + Ui.dpf(5), y + eh / 2f, on ? tEpOn : tEp);
        }
    }

    private static String pad(int n) { return n < 0 ? "--" : (n < 10 ? "0" + n : String.valueOf(n)); }

    private void ensureEpVisible(int cols, int rowsVisible) {
        List<Vod.Video> eps = episodes();
        if (eps == null || eps.isEmpty()) return;
        if (epSel < 0) epSel = 0;
        if (epSel >= eps.size()) epSel = eps.size() - 1;
        int row = epSel / cols;
        if (row < epScroll / cols) epScroll = row * cols;
        if (row >= epScroll / cols + rowsVisible) epScroll = (row - rowsVisible + 1) * cols;
        if (epScroll < 0) epScroll = 0;
    }

    /** 右侧线路抽屉：顶部来源过滤 + 线路列表（nuvio 风格侧栏）。 */
    private void drawDrawer(Canvas c, float panelTop, float panelBot) {
        float dw = panelW() * 0.44f;
        float dx = panelX() + panelW() - dw - Ui.dpf(10);
        float dy = panelTop + Ui.dpf(10);
        float db = panelBot - Ui.dpf(10);
        Ui.rr(c, dx, dy, dx + dw, db, Ui.dpf(12), pDrawer);
        Ui.rr(c, dx, dy, dx + dw, db, Ui.dpf(12), pDrawerStroke);

        float ix = dx + Ui.dpf(12);
        float iw = dw - Ui.dpf(24);
        Ui.drawTextTop(c, "播放线路", ix, dy + Ui.dpf(8), tDrawerTitle);

        // 来源过滤 chips
        float fy = dy + Ui.dpf(34);
        float fx = ix;
        int filters = 1 + (drawerOrigins == null ? 0 : drawerOrigins.size());
        String first = "全部";
        float w0 = tFilter.measureText(first) + Ui.dpf(16);
        Ui.rr(c, fx, fy, fx + w0, fy + Ui.dpf(20), Ui.dpf(10),
                drawerFilter == 0 ? pAccent : pCard);
        Ui.textCenter(c, first, fx + w0 / 2f, fy + Ui.dpf(10),
                drawerFilter == 0 ? tFilterOn : tFilter);
        fx += w0 + Ui.dpf(6);
        for (int i = 1; i < filters && fx < dx + dw - Ui.dpf(12); i++) {
            String label = Ui.cut(drawerOrigins.get(i - 1), tFilter, Ui.dpf(96));
            float w = tFilter.measureText(label) + Ui.dpf(16);
            if (fx + w > dx + dw - Ui.dpf(12)) break;
            Ui.rr(c, fx, fy, fx + w, fy + Ui.dpf(20), Ui.dpf(10),
                    drawerFilter == i ? pAccent : pCard);
            Ui.textCenter(c, label, fx + w / 2f, fy + Ui.dpf(10),
                    drawerFilter == i ? tFilterOn : tFilter);
            fx += w + Ui.dpf(6);
        }

        List<Vod.Stream> fs = filteredStreams();
        Ui.textLeft(c, "活跃线路 · " + fs.size() + " 条", ix, fy + Ui.dpf(34), tLineSub);
        float ly = fy + Ui.dpf(44);
        float rowH = Ui.dpf(42);
        int visible = Math.max(1, (int) ((db - Ui.dpf(8) - ly) / rowH));
        if (drawerSel < 0) drawerSel = 0;
        if (drawerSel >= fs.size()) drawerSel = Math.max(0, fs.size() - 1);
        while (drawerSel < drawerScroll) drawerScroll--;
        while (drawerSel >= drawerScroll + visible) drawerScroll++;
        for (int i = drawerScroll; i < Math.min(fs.size(), drawerScroll + visible); i++) {
            float ry = ly + (i - drawerScroll) * rowH;
            boolean on = i == drawerSel;
            Vod.Stream s = fs.get(i);
            Ui.rr(c, ix, ry, ix + iw, ry + rowH - Ui.dpf(4), Ui.dpf(8),
                    on ? pFocus : pFocusDim);
            if (on) Ui.rr(c, ix, ry, ix + Ui.dpf(3), ry + rowH - Ui.dpf(4), Ui.dpf(2), pAccent);
            String name = s.name.length() > 0 ? s.name : ("线路 " + (i + 1));
            Ui.textLeft(c, Ui.cut(name, on ? tLineOn : tLine, iw - Ui.dpf(16)),
                    ix + Ui.dpf(10), ry + Ui.dpf(15), on ? tLineOn : tLine);
            String state = s.reachable == 1 ? " · 可用"
                    : (s.reachable == 2 ? " · 失效" : " · 检测中");
            Ui.textLeft(c, Ui.cut(originOf(s) + state, on ? tLineSubOn : tLineSub, iw - Ui.dpf(16)),
                    ix + Ui.dpf(10), ry + Ui.dpf(29), on ? tLineSubOn : tLineSub);
        }
    }

    private static Rect crop(Bitmap b, float dw, float dh) {
        int bw = b.getWidth(), bh = b.getHeight();
        float target = dw / dh, cur = (float) bw / bh;
        if (cur > target) {
            int nw = Math.round(bh * target), left = (bw - nw) / 2;
            return new Rect(left, 0, left + nw, bh);
        }
        int nh = Math.round(bw / target), t = (bh - nh) / 2;
        return new Rect(0, t, bw, t + nh);
    }

    /* ==================== 按键 ==================== */

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        if (drawerOpen) return handleDrawerKey(keyCode);
        List<Vod.Video> eps = episodes();
        boolean hasEps = Vod.TYPE_SERIES.equals(item == null ? "" : item.type)
                && eps != null && !eps.isEmpty();
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (zone == 0) { if (btnSel > 0) { btnSel--; invalidate(); } }
                else if (epSel > 0) { epSel--; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (zone == 0) { if (btnSel < BTNS.length - 1) { btnSel++; invalidate(); } }
                else if (hasEps && epSel < eps.size() - 1) { epSel++; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (zone == 1) { zone = 0; invalidate(); }
                else if (hasEps) { zone = 1; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (zone == 0 && hasEps) { zone = 1; invalidate(); }
                else if (zone == 1) { zone = 0; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                onConfirm();
                return true;
            case KeyEvent.KEYCODE_BACK:
                return false;
            default:
                return false;
        }
    }

    private boolean handleDrawerKey(int keyCode) {
        int filters = 1 + (drawerOrigins == null ? 0 : drawerOrigins.size());
        int count = filteredStreams().size();
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (drawerFilter > 0) {
                    drawerFilter--; drawerScroll = 0;
                    int a = firstAvailable(); drawerSel = a >= 0 ? a : 0;
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (drawerFilter < filters - 1) {
                    drawerFilter++; drawerScroll = 0;
                    int a = firstAvailable(); drawerSel = a >= 0 ? a : 0;
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (drawerSel > 0) { drawerSel--; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (drawerSel < count - 1) { drawerSel++; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                playDrawerStream();
                return true;
            case KeyEvent.KEYCODE_BACK:
                closeDrawer();
                return true;
            default:
                return true;
        }
    }

    private void onConfirm() {
        if (item == null) return;
        List<Vod.Video> eps = episodes();
        Vod.Video curEp = (eps != null && epSel >= 0 && epSel < eps.size()) ? eps.get(epSel) : null;
        if (zone == 0) {
            if (btnSel == 0) {
                Vod.Video target = Vod.TYPE_SERIES.equals(item.type) && eps != null && !eps.isEmpty()
                        ? curEp : null;
                if (target != null && !sameVideo(streamVideo, target)) {
                    resolveStreams(target, new Runnable() {
                        public void run() { playFirst(); }
                    });
                } else playFirst();
            } else if (btnSel == 1) {
                Vod.Video target = Vod.TYPE_SERIES.equals(item.type) ? curEp : null;
                if (target != null && !sameVideo(streamVideo, target)) {
                    resolveStreams(target, new Runnable() {
                        public void run() { openDrawer(); }
                    });
                } else openDrawer();
            } else if (btnSel == 2) {
                act.showVodSubtitles(item);
            } else {
                fav = VodRepo.toggleFavorite(item);
                act.toast(fav ? "已加入收藏" : "已取消收藏");
            }
        } else {
            if (curEp != null) playSelected(curEp);
        }
    }

    private void playSelected(final Vod.Video v) {
        if (loadingStreams) { act.toast("线路加载中，请稍候"); return; }
        if (v != null && !sameVideo(streamVideo, v)) {
            resolveStreams(v, new Runnable() {
                public void run() { openDrawer(); }
            });
        } else openDrawer();
    }
}
