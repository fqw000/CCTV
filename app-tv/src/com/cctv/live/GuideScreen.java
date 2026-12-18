package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.KeyEvent;

import java.util.Calendar;
import java.util.List;

/**
 * 电视指南：频道 × 时间 的节目网格。
 *
 * 时间窗 4 小时，按 30 分钟对齐；焦点在节目块间移动，跨出窗口时整窗平移。
 * 节目块用极暗的类型色（UHF 风格），当前时间用 #FF3800 竖线标示。
 */
final class GuideScreen extends Screen {

    private static final int WINDOW_MIN = 240;

    private long windowStart;          // 秒
    private int focusRow = 0;
    private int focusProg = 0;
    private int offsetRow = 0;
    private boolean loaded;
    boolean fromPlayer;   // V10.27：由播放页菜单键呼出，确定键播放后回到播放器
    /** V10.45：焦点频道名跑马灯的帧刷新（仅在焦点频道名超宽时运行）。 */
    private boolean marqueeRunning = false;
    private final Runnable marqueeTick = new Runnable() {
        public void run() {
            if (!marqueeRunning) return;
            invalidate();
            postDelayed(this, 60L);
        }
    };

    private final RectF clipR = new RectF();
    private final Paint pBg = Ui.fill(0xA6000000);
    private final Paint pPanel = Ui.fill(0xF0141416);
    private final Paint pPanelStroke = Ui.stroke(0x20FFFFFF, Ui.dpf(0.8f));
    private final Paint pRowAlt = Ui.fill(0x06FFFFFF);
    private final Paint pRowFocus = Ui.fill(0x09FFFFFF);
    private final Paint pHeader = Ui.fill(0x0AFFFFFF);
    private final Paint pTint = Ui.fill(0xFFFFFFFF);
    private final Paint pRing = Ui.stroke(0xFFFFFFFF, Ui.dpf(2.4f));
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint pRule = Ui.fill(0x14FFFFFF);
    private final Paint pChip = Ui.fill(0x12FFFFFF);
    private final Paint pLogo = Ui.fill(0xFFFFFFFF);
    private final Paint pScrimEdge = Ui.fill(0xE60B0B0C);

    private final Paint tTitle = Ui.text(28f, Ui.ACCENT, true);   // V10.28：主题橙，与直播频道/设置一致
    private final Paint tSub = Ui.text(11.5f, Ui.TEXT3, false);
    private final Paint tTick = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tTag = Ui.text(10.5f, Ui.TEXT, true);
    private final Paint tCat = Ui.text(8.5f, Ui.TEXT4, false);
    private final Paint tNum = Ui.text(11f, Ui.TEXT, true);
    private final Paint tProg = Ui.text(10.5f, 0xFFEDEDF0, false);
    private final Paint tTime = Ui.text(8.5f, 0x99FFFFFF, false);
    private final Paint tNow = Ui.text(9.5f, 0xFFFF8A70, true);

    GuideScreen(MainActivity a) {
        super(a);
    }

    /** 从播放器直接进入指南时，聚焦到正在播放的频道。 */
    void setRow(int row) {
        focusRow = Math.max(0, Math.min(row, Channels.ALL.size() - 1));
        focusProg = 0;
    }

    void onEnterScreen() {
        loaded = false;
        alignToNow();
        // V10.45：进入指南默认把焦点落在「当前正在播放的频道」的「正在播出的节目」。
        // 原实现保留上次 focusRow（或从播放器呼出时由 setRow 指定），普通进入时常停在无关频道。
        int cur = Channels.indexOf(act.currentKey());
        if (cur >= 0 && cur < Channels.ALL.size()) focusRow = cur;
        focusRow = Math.max(0, Math.min(focusRow, Channels.ALL.size() - 1));
        focusProg = progIndexAt(focusRow, now());
        ensureVisible();
        prefetchAll();
        invalidate();
    }

    private long now() { return EpgRepo.nowAdj(); }   // V10.53：按 EPG 源偏移对齐节目表与时间轴

    private void alignToNow() {
        long n = now();
        long half = 30 * 60;
        windowStart = ((n - 20 * 60) / half) * half;
    }

    /**
     * P0-2 ANR 防护：大列表（实测 9578 路）下不能在主线程一次性 prefetch 全部频道
     * （每次同步读 SharedPreferences + JSON 解析）。改为：可见窗口同步预取保证首屏，
     * 其余分帧批量推进（每帧 6 条），让出主线程，避免输入派发超时。
     */
    private int prefetchCursor = 0;
    private final Runnable prefetchTick = new Runnable() {
        public void run() {
            int n = Channels.ALL.size();
            int end = Math.min(n, prefetchCursor + 6);
            for (int i = prefetchCursor; i < end; i++) {
                try { EpgRepo.prefetch(Channels.ALL.get(i).key); } catch (Throwable ignore) {}
            }
            prefetchCursor = end;
            if (prefetchCursor < n) postDelayed(this, 16L);
        }
    };

    void prefetchAll() {
        removeCallbacks(prefetchTick);
        int n = Channels.ALL.size();
        if (n == 0) return;
        // 同步：可见窗口（前后各 3 行），保证首屏有节目
        int vis = rowsVisible() + 6;
        int lo = Math.max(0, offsetRow - 3);
        int hi = Math.min(n, lo + vis);
        for (int i = lo; i < hi; i++) {
            try { EpgRepo.prefetch(Channels.ALL.get(i).key); } catch (Throwable ignore) {}
        }
        // 异步：其余分帧补齐
        prefetchCursor = 0;
        postDelayed(prefetchTick, 32L);
    }

    @Override
    void onEpg(String channel) {
        loaded = true;
        // V10.28：从播放页呼出时，EPG 是异步到达的。数据到位后把焦点重新
        // 落到当前频道的「正在播出」节目，避免停留在 index 0。
        if (fromPlayer && focusRow >= 0 && focusRow < Channels.ALL.size()
                && Channels.ALL.get(focusRow).key.equals(channel)) {
            focusProg = progIndexAt(focusRow, now());
            ensureVisible();
        }
        invalidate();
    }

    /* ==================== 几何 ==================== */

    /** V10.31：面板水平真正居中，左右边距相等。 */
    private float panelW() { return Ui.panelW(getWidth()); }
    private float panelX() { return Ui.panelX(getWidth()); }
    private float x0() { return panelX() + Ui.dpf(18); }   // 内容区相对面板内缩 18dp
    private float chW() { return Ui.dpf(116); }
    /** V10.31：行高按可用高度均分，保证最后一行完整落在面板内。 */
    private float availH() { return Math.max(Ui.dpf(38), getHeight() - top() - Ui.dpf(2)); }
    private float rowH() { return availH() / rowsVisible(); }
    private float gridX() { return x0() + chW(); }
    private float gridW() { return panelW() - Ui.dpf(36) - chW(); }
    private float contentRight() { return x0() + panelW() - Ui.dpf(36); }
    private float panelTop() { return getHeight() * 0.30f; }   // V10.28：与直播频道/设置浮层顶部对齐
    // V10.30：标题栏(0~44)+信息行(48~64)+表头(66~92)，表头底=网格顶，标题不再被遮挡
    private float top() { return panelTop() + Ui.dpf(92); }
    /** V10.31：行数向下取整保证末行不裁切，剩余高度由 rowH() 均分吸收。 */
    private int rowsVisible() { return Math.max(1, (int) Math.floor(availH() / Ui.dpf(38))); }
    private float pxPerMin() { return gridW() / WINDOW_MIN; }

    private float xOf(long sec) {
        return gridX() + (sec - windowStart) / 60f * pxPerMin();
    }

    private long secOf(float x) {
        return windowStart + (long) ((x - gridX()) / pxPerMin() * 60f);
    }

    /* ==================== 数据 ==================== */

    private List<EpgRepo.Program> progs(int row) {
        if (row < 0 || row >= Channels.ALL.size()) return null;
        return EpgRepo.cached(Channels.ALL.get(row).key);
    }

    private int progIndexAt(int row, long t) {
        List<EpgRepo.Program> l = progs(row);
        if (l == null) return 0;
        for (int i = 0; i < l.size(); i++) {
            EpgRepo.Program p = l.get(i);
            if (p.start <= t && t < p.end) return i;
        }
        for (int i = 0; i < l.size(); i++) if (l.get(i).start > t) return i;
        return Math.max(0, l.size() - 1);
    }

    private void ensureVisible() {
        // V10.46：行可见性必须先于 EPG 数据判断处理。
        // 原实现在 l==null/empty（频道无节目单）时直接 return，跳过了 offsetRow 调整，
        // 导致焦点移到「数据不可用」频道时该行不滚入可视区——表现为「焦点移动了但画面没动，
        // 直到移到下一个有节目单的频道才显示」。这既影响上下移动，也影响进入时定位到无单频道。
        int vis = rowsVisible();
        if (focusRow < offsetRow) offsetRow = focusRow;
        else if (focusRow >= offsetRow + vis) offsetRow = focusRow - vis + 1;
        if (offsetRow < 0) offsetRow = 0;

        List<EpgRepo.Program> l = progs(focusRow);
        if (l == null || l.isEmpty()) return;   // 时间窗平移依赖节目数据，无数据则不动
        if (focusProg >= l.size()) focusProg = l.size() - 1;
        EpgRepo.Program p = l.get(focusProg);
        long end = windowStart + WINDOW_MIN * 60L;
        if (p.start < windowStart) {
            windowStart = (p.start / 1800) * 1800;
        } else if (p.end > end) {
            windowStart = (p.end / 1800) * 1800 - WINDOW_MIN * 60L;
        }
    }

    /* ==================== 绘制 ==================== */

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        float pt = panelTop();
        syncMarquee();
        c.drawRect(0, 0, W, H, pBg);
        // V10.30：面板左右边距与设置/直播频道统一（px=contentX-6, pw=min(820,...)）
        float px = panelX(), pw = panelW();
        Ui.rr(c, px, pt, px + pw, H, Ui.dpf(16), pPanel);
        Ui.rr(c, px, pt, px + pw, H, Ui.dpf(16), pPanelStroke);
        c.drawRect(px, H - Ui.dpf(16), px + pw, H, pPanel);

        float x0 = x0(), top = top(), rh = rowH();
        float gx = gridX(), gw = gridW();

        // V10.30：UHF 标题栏——橙色返回箭头 + 居中标题 + 分割线（与设置/直播频道统一）
        Icons.draw(c, Icons.BACK, x0 + Ui.dpf(11), pt + Ui.dpf(24), Ui.dpf(15), Ui.ACCENT, 2.2f);
        float titleW = tTitle.measureText("电视指南");
        c.drawText("电视指南", x0 + (pw - Ui.dpf(36) - titleW) / 2f,
                pt + Ui.dpf(10) - tTitle.getFontMetrics().ascent, tTitle);
        c.drawRect(x0, pt + Ui.dpf(44), contentRight(), pt + Ui.dpf(44) + Ui.dpf(0.7f), pRule);

        // 焦点频道名 + 节目名；无有效 EPG 时明确提示（标题下方独立行）
        String nowTitle = nowTitleOf(focusRow);
        String info = Channels.ALL.get(focusRow).name + " · "
                + ("暂无节目单".equals(nowTitle) ? "暂无节目单" : nowTitle);
        Ui.drawTextTop(c, Ui.cut(info, tSub, pw - Ui.dpf(72)),
                x0, pt + Ui.dpf(50), tSub);

        // 表头时间轴
        c.drawRect(x0, top - Ui.dpf(26), contentRight(), top, pHeader);
        Paint.FontMetrics tfm = tTick.getFontMetrics();
        for (long t = (windowStart + 1799) / 1800 * 1800; t <= windowStart + WINDOW_MIN * 60L; t += 1800) {
            float x = xOf(t);
            if (x < gx + 2) continue;
            c.drawRect(x, top - Ui.dpf(26), x + Ui.dpf(0.6f), top + rowsVisible() * rh, pRule);
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(t * 1000L);
            String lab = String.format("%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
            if (x + Ui.dpf(5) + tTick.measureText(lab) < contentRight() - Ui.dpf(2)) {
                c.drawText(lab, x + Ui.dpf(5), top - Ui.dpf(8), tTick);
            }
        }
        // 频道列与网格的分隔
        c.drawRect(gx - Ui.dpf(0.6f), top - Ui.dpf(26), gx, top + rowsVisible() * rh, pRule);

        int vis = rowsVisible();
        for (int r = offsetRow; r < Math.min(Channels.ALL.size(), offsetRow + vis); r++) {
            float ry = top + (r - offsetRow) * rh;
            if (r == focusRow) c.drawRect(x0, ry, contentRight(), ry + rh, pRowFocus);
            else if (r % 2 == 1) c.drawRect(x0, ry, contentRight(), ry + rh, pRowAlt);

            drawChannelCell(c, Channels.ALL.get(r), x0, ry, rh, r == focusRow);
            drawRowPrograms(c, r, ry, rh, gx, gw);
        }

        // 当前时间线
        float nx = xOf(now());
        if (nx >= gx && nx <= gx + gw) {
            c.drawRect(nx - Ui.dpf(0.8f), top - Ui.dpf(26), nx + Ui.dpf(0.8f),
                    top + Math.min(vis, Channels.ALL.size() - offsetRow) * rh, pAccent);
            c.drawCircle(nx, top - Ui.dpf(26), Ui.dpf(3), pAccent);
        }

        // V10.14：底部信息行与操作提示已移到上方/取消（按键说明见设置页）
    }

    private String nowTitleOf(int row) {
        EpgRepo.Program p = EpgRepo.now(Channels.ALL.get(row).key);
        return p == null ? "暂无节目单" : p.title;
    }

    /** V10.45：仅当焦点行频道名超宽时跑帧刷新，驱动跑马灯。 */
    private void syncMarquee() {
        boolean need = false;
        if (focusRow >= 0 && focusRow < Channels.ALL.size()) {
            Channels.Ch ch = Channels.ALL.get(focusRow);
            String title = (ch.name != null && ch.name.length() > 0) ? ch.name : ch.tag;
            if (title != null && title.length() > 0) {
                float textW = chW() - Ui.dpf(39) - Ui.dpf(12);
                if (tTag.measureText(title) > textW) need = true;
            }
        }
        if (need == marqueeRunning) return;
        marqueeRunning = need;
        if (need) postDelayed(marqueeTick, 60L);
        else removeCallbacks(marqueeTick);
    }

    private void drawChannelCell(Canvas c, Channels.Ch ch, float x, float y, float rh, boolean focused) {
        float lw = Ui.dpf(39), lh = Ui.dpf(27);
        float ly = y + (rh - lh) / 2f;
        pLogo.setColor(Prefs.colorful() ? ch.color : 0xFF3A3A3C);
        Ui.rr(c, x, ly, x + lw, ly + lh, Ui.dpf(6), pLogo);
        Ui.textCenter(c, String.valueOf(ch.no), x + lw / 2f, ly + lh / 2f, tNum);

        // V10.35：左列显示完整频道名 ch.name，与直播频道页（ChannelScreen）一致。
        // 原实现优先用 ch.tag（短标签，如「湖南」），导致卫星频道名不完整（应为「湖南卫视」）。
        // tag 仅作 fallback（name 为空时）。分类作为副行。
        String title = (ch.name != null && ch.name.length() > 0) ? ch.name : ch.tag;
        float textX = x + lw + Ui.dpf(8);
        float textW = chW() - lw - Ui.dpf(12);
        // V10.45：频道名焦点时跑马灯，非焦点截断（与直播频道页一致）
        Ui.marquee(c, title, tTag, textX, y + rh / 2f - Ui.dpf(4), textW,
                focused, android.os.SystemClock.uptimeMillis());
        Ui.textLeft(c, Ui.cut(ch.cat == null ? "" : ch.cat, tCat, textW), textX, y + rh / 2f + Ui.dpf(9), tCat);
    }

    private void drawRowPrograms(Canvas c, int r, float y, float rh, float gx, float gw) {
        List<EpgRepo.Program> l = progs(r);
        clipR.set(gx, y, gx + gw, y + rh);
        int save = c.save();
        c.clipRect(clipR);

        if (l == null || l.isEmpty()) {
            // V10.47：原实现仅用 TEXT4 暗灰裸文字（与背景几乎同色），焦点时无任何
            // 视觉反馈，无法分辨焦点所在行。改为渲染成与正常节目块一致的样式：
            // 暗底 + 白字 + 焦点白色选中边框（复用 pTint / pRing）。
            boolean focused = (r == focusRow);
            float bx = gx + Ui.dpf(1);
            float by = y + Ui.dpf(3);
            float bw = gw - Ui.dpf(3);
            float bh = rh - Ui.dpf(6);
            pTint.setColor(0xFF1A1A1C);   // 与正常节目块底色一致
            Ui.rr(c, bx, by, bx + bw, by + bh, Ui.dpf(6), pTint);
            tProg.setColor(focused ? 0xFFFFFFFF : 0xFF9A9A9E);
            Ui.textLeft(c, Ui.cut("数据暂不可用", tProg, bw - Ui.dpf(14)),
                    bx + Ui.dpf(7), y + rh / 2f, tProg);
            if (focused) {
                Ui.rr(c, bx, by, bx + bw, by + bh, Ui.dpf(6), pRing);
            }
            c.restoreToCount(save);
            return;
        }

        for (int i = 0; i < l.size(); i++) {
            EpgRepo.Program p = l.get(i);
            float bx = xOf(p.start);
            float bw = (p.end - p.start) / 60f * pxPerMin();
            if (bx + bw < gx || bx > gx + gw) continue;

            boolean focused = (r == focusRow && i == focusProg);
            boolean airing = p.start <= now() && now() < p.end;
            int base = Channels.tintOf(p.title, Channels.ALL.get(r).color);
            if (!Prefs.colorful()) base = 0xFF1A1A1C;
            pTint.setColor(focused ? Ui.mix(base, 0xFFFFFFFF, 0.10f) : base);
            Ui.rr(c, bx + Ui.dpf(1), y + Ui.dpf(3), bx + bw - Ui.dpf(2), y + rh - Ui.dpf(3),
                    Ui.dpf(6), pTint);

            if (airing) {
                Ui.rr(c, bx + Ui.dpf(1), y + Ui.dpf(3), bx + Ui.dpf(2.6f), y + rh - Ui.dpf(3),
                        Ui.dpf(1), pAccent);
            }

            float avail = bw - Ui.dpf(12);
            if (avail > Ui.dpf(24)) {
                float padL = bx + Ui.dpf(7);
                tProg.setColor(focused ? 0xFFFFFFFF : 0xFFEDEDF0);
                tTime.setColor(focused ? 0xCCFFFFFF : 0x99FFFFFF);
                c.drawText(Ui.cut(p.title, tProg, avail), padL, y + Ui.dpf(16), tProg);
                if (bw > Ui.dpf(70)) {
                    c.drawText(hhmm(p.start), padL, y + rh - Ui.dpf(8), tTime);
                }
            }

            if (focused) {
                Ui.rr(c, bx + Ui.dpf(1), y + Ui.dpf(3), bx + bw - Ui.dpf(2), y + rh - Ui.dpf(3),
                        Ui.dpf(6), pRing);
            }
        }
        c.restoreToCount(save);
    }

    static String hhmm(long sec) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(sec * 1000L);
        return String.format("%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
    }

    /* ==================== 遥控 ==================== */

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        List<EpgRepo.Program> l = progs(focusRow);
        int count = l == null ? 0 : l.size();

        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                // V10.45：两段式返回——焦点不在第一行时先回到第一行，第一行才交给上层退出。
                // 播放页浮层（fromPlayer）的返回由 MainActivity 统一关闭，不走这里。
                if (!fromPlayer && (focusRow != 0 || offsetRow != 0)) {
                    focusRow = 0;
                    offsetRow = 0;
                    focusProg = progIndexAt(focusRow, now());
                    ensureVisible();
                    invalidate();
                    return true;
                }
                return false;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (count > 0 && focusProg > 0) { focusProg--; ensureVisible(); invalidate(); return true; }
                if (!fromPlayer) act.goHome();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (count > 0 && focusProg < count - 1) { focusProg++; ensureVisible(); invalidate(); return true; }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                // V10.44：顶部继续上移 → 滚动到最后一行；底部继续下移 → 回到第一行
                if (!Channels.ALL.isEmpty()) {
                    long mid = focusTime();
                    if (focusRow > 0) focusRow--;
                    else focusRow = Channels.ALL.size() - 1;
                    focusProg = progIndexAt(focusRow, mid);
                    ensureVisible();
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (!Channels.ALL.isEmpty()) {
                    long mid = focusTime();
                    if (focusRow < Channels.ALL.size() - 1) focusRow++;
                    else focusRow = 0;
                    focusProg = progIndexAt(focusRow, mid);
                    ensureVisible();
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                Channels.Ch ch = Channels.ALL.get(focusRow);
                // V10.33：已结束的官方节目 → 回看；正在播出/未来 → 直播。
                // 回看窗口约 7~13 天，超出时服务端 404，由取流层报错提示。
                EpgRepo.Program focused = (l != null && focusProg < l.size()) ? l.get(focusProg) : null;
                boolean ended = focused != null && focused.end <= now();
                // V10.42：官方频道走 BK/VDN 时移；第三方频道按 M3U catchup-source 模板回看
                if (ended && PlaylistRepo.custom(ch.key)) {
                    if (ch.catchup.length() > 0) act.playReplayCustom(ch, focused.start, focused.end);
                    else act.toast("该第三方源未提供回看（catchup）");
                } else if (ended) {
                    act.playReplay(ch, focused.start, focused.end);
                } else {
                    act.playChannel(ch);
                }
                if (fromPlayer) act.closeGuideSheetPublic();
                else act.enterPlayer();
                return true;
            case KeyEvent.KEYCODE_MENU:
                alignToNow();
                focusProg = progIndexAt(focusRow, now());
                invalidate();
                return true;
            default:
                return false;
        }
    }

    private long focusTime() {
        List<EpgRepo.Program> l = progs(focusRow);
        if (l == null || l.isEmpty()) return now();
        if (focusProg >= l.size()) focusProg = l.size() - 1;
        EpgRepo.Program p = l.get(focusProg);
        return (p.start + p.end) / 2;
    }
}
