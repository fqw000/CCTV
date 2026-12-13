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

    private final RectF clipR = new RectF();
    private final Paint pBg = Ui.fill(Ui.BG);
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

    private final Paint tTitle = Ui.text(28f, Ui.TEXT, true);
    private final Paint tSub = Ui.text(11.5f, Ui.TEXT3, false);
    private final Paint tTick = Ui.text(10f, Ui.TEXT3, false);
    private final Paint tTag = Ui.text(10.5f, Ui.TEXT, true);
    private final Paint tCat = Ui.text(8.5f, Ui.TEXT4, false);
    private final Paint tNum = Ui.text(11f, Ui.TEXT, true);
    private final Paint tProg = Ui.text(10.5f, 0xFFEDEDF0, false);
    private final Paint tTime = Ui.text(8.5f, 0x99FFFFFF, false);
    private final Paint tEmpty = Ui.text(9.5f, Ui.TEXT4, false);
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
        focusRow = Math.min(focusRow, Channels.ALL.size() - 1);
        focusProg = progIndexAt(focusRow, now());
        prefetchAll();
        invalidate();
    }

    private long now() { return System.currentTimeMillis() / 1000L; }

    private void alignToNow() {
        long n = now();
        long half = 30 * 60;
        windowStart = ((n - 20 * 60) / half) * half;
    }

    void prefetchAll() {
        for (int i = 0; i < Channels.ALL.size(); i++) EpgRepo.prefetch(Channels.ALL.get(i).key);
    }

    @Override
    void onEpg(String channel) {
        loaded = true;
        invalidate();
    }

    /* ==================== 几何 ==================== */

    private float x0() { return Ui.dpf(170); }
    private float chW() { return Ui.dpf(116); }
    private float rowH() { return Ui.dpf(44); }
    private float gridX() { return x0() + chW(); }
    private float gridW() { return getWidth() - gridX() - Ui.dpf(24); }
    private float top() { return Ui.dpf(112); }
    private int rowsVisible() { return Math.max(1, (int) Math.floor((getHeight() - Ui.dpf(30) - top()) / rowH())); }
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
        List<EpgRepo.Program> l = progs(focusRow);
        if (l == null || l.isEmpty()) return;
        if (focusProg >= l.size()) focusProg = l.size() - 1;
        EpgRepo.Program p = l.get(focusProg);
        long end = windowStart + WINDOW_MIN * 60L;
        if (p.start < windowStart) {
            windowStart = (p.start / 1800) * 1800;
        } else if (p.end > end) {
            windowStart = (p.end / 1800) * 1800 - WINDOW_MIN * 60L;
        }
        int vis = rowsVisible();
        if (focusRow < offsetRow) offsetRow = focusRow;
        if (focusRow >= offsetRow + vis) offsetRow = focusRow - vis + 1;
    }

    /* ==================== 绘制 ==================== */

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, pBg);

        float x0 = x0(), top = top(), rh = rowH();
        float gx = gridX(), gw = gridW();

        // 标题
        Ui.drawTextTop(c, "电视指南", x0, Ui.dpf(36), tTitle);

        // 表头时间轴
        c.drawRect(x0, top - Ui.dpf(26), W - Ui.dpf(24), top, pHeader);
        Paint.FontMetrics tfm = tTick.getFontMetrics();
        for (long t = (windowStart + 1799) / 1800 * 1800; t <= windowStart + WINDOW_MIN * 60L; t += 1800) {
            float x = xOf(t);
            if (x < gx + 2) continue;
            c.drawRect(x, top - Ui.dpf(26), x + Ui.dpf(0.6f), top + rowsVisible() * rh, pRule);
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(t * 1000L);
            String lab = String.format("%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
            if (x + Ui.dpf(5) + tTick.measureText(lab) < W - Ui.dpf(26)) {
                c.drawText(lab, x + Ui.dpf(5), top - Ui.dpf(8), tTick);
            }
        }
        // 频道列与网格的分隔
        c.drawRect(gx - Ui.dpf(0.6f), top - Ui.dpf(26), gx, top + rowsVisible() * rh, pRule);

        int vis = rowsVisible();
        for (int r = offsetRow; r < Math.min(Channels.ALL.size(), offsetRow + vis); r++) {
            float ry = top + (r - offsetRow) * rh;
            if (r == focusRow) c.drawRect(x0, ry, W - Ui.dpf(24), ry + rh, pRowFocus);
            else if (r % 2 == 1) c.drawRect(x0, ry, W - Ui.dpf(24), ry + rh, pRowAlt);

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

        // 底部：焦点节目信息 + 按键提示
        String info = Channels.ALL.get(focusRow).name + " · " + nowTitleOf(focusRow);
        c.drawText(Ui.cut(info, tSub, gw * 0.62f), x0, H - Ui.dpf(12), tSub);
        String hint = "确定 播放 · 菜单 回到现在 · 返回 侧边栏";
        c.drawText(hint, W - Ui.dpf(24) - tSub.measureText(hint), H - Ui.dpf(12), tSub);
    }

    private String nowTitleOf(int row) {
        EpgRepo.Program p = EpgRepo.now(Channels.ALL.get(row).key);
        return p == null ? "暂无节目单" : p.title;
    }

    private void drawChannelCell(Canvas c, Channels.Ch ch, float x, float y, float rh, boolean focused) {
        float lw = Ui.dpf(39), lh = Ui.dpf(27);
        float ly = y + (rh - lh) / 2f;
        pLogo.setColor(Prefs.colorful() ? ch.color : 0xFF3A3A3C);
        Ui.rr(c, x, ly, x + lw, ly + lh, Ui.dpf(6), pLogo);
        Ui.textCenter(c, String.valueOf(ch.no), x + lw / 2f, ly + lh / 2f, tNum);

        Ui.textLeft(c, ch.tag, x + lw + Ui.dpf(8), y + rh / 2f - Ui.dpf(4), tTag);
        Ui.textLeft(c, ch.cat, x + lw + Ui.dpf(8), y + rh / 2f + Ui.dpf(9), tCat);
    }

    private void drawRowPrograms(Canvas c, int r, float y, float rh, float gx, float gw) {
        List<EpgRepo.Program> l = progs(r);
        clipR.set(gx, y, gx + gw, y + rh);
        int save = c.save();
        c.clipRect(clipR);

        if (l == null) {
            boolean loading = EpgRepo.isLoading(Channels.ALL.get(r).key);
            String txt = loading ? "加载节目单…" : "暂无节目单";
            float bw = gw / 8f;
            for (int i = 0; i < 8; i++) {
                Ui.rr(c, gx + i * bw + Ui.dpf(1), y + Ui.dpf(3), gx + (i + 1) * bw - Ui.dpf(3),
                        y + rh - Ui.dpf(3), Ui.dpf(6), pTint);
                c.drawText(txt, gx + i * bw + Ui.dpf(6), y + rh / 2f + Ui.dpf(3), tEmpty);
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
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (count > 0 && focusProg > 0) { focusProg--; ensureVisible(); invalidate(); return true; }
                act.focusNav();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (count > 0 && focusProg < count - 1) { focusProg++; ensureVisible(); invalidate(); return true; }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (focusRow > 0) {
                    long mid = focusTime();
                    focusRow--;
                    focusProg = progIndexAt(focusRow, mid);
                    ensureVisible();
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (focusRow < Channels.ALL.size() - 1) {
                    long mid = focusTime();
                    focusRow++;
                    focusProg = progIndexAt(focusRow, mid);
                    ensureVisible();
                    invalidate();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                act.playChannel(Channels.ALL.get(focusRow));
                act.enterPlayer();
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
