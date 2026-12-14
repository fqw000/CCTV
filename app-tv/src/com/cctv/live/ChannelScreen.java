package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/** 直播频道：全屏预览 + 底部浮层网格（5 列，UHF 式卡片）。 */
final class ChannelScreen extends Screen {

    private static final int COLS = 5;

    /** 默认聚焦「全部」（收藏已移到最左）。 */
    private int catIndex = 1;
    private static int lastCat = 1;   // 记住从哪个分组进入频道列表，便于原路返回
    private int chipEntry = 1;
    private int focusRow = 0, focusCol = 0, offsetRow = 0;
    private boolean chipsFocus = false;
    private List<Channels.Ch> list = new ArrayList<Channels.Ch>();
    private boolean[] favs;
    /** V10.28：作为播放页右键呼出的频道列表浮层（复用首页同一 HUD）。 */
    private boolean overlayMode = false;

    private final Paint pCard = Ui.fill(0x0FFFFFFF);
    private final Paint pCardF = Ui.fill(0x26FFFFFF);
    private final Paint pRing = Ui.stroke(0xFFFFFFFF, Ui.dpf(2f));
    private final Paint pSheet = Ui.fill(0xE6101012);
    private final Paint pSheetStroke = Ui.stroke(0x12FFFFFF, Ui.dpf(0.6f));
    private final Paint pTitleRule = Ui.fill(0x14FFFFFF);   // V10.30：标题栏分割线
    private final Paint pChip = Ui.fill(0x12FFFFFF);
    private final Paint pChipOn = Ui.fill(0xFFFFFFFF);
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    private final Paint pAccentDim = Ui.fill(0x59FF3800);
    private final Paint pLiveDot = Ui.fill(0xFFFF5A4D);

    private final Paint tTitle = Ui.text(28f, Ui.ACCENT, true);
    private final Paint tSub = Ui.text(11.5f, Ui.TEXT3, false);
    private final Paint tChip = Ui.text(11.5f, Ui.TEXT2, false);
    private final Paint tChipOn = Ui.text(11.5f, 0xFF0A0A0B, true);
    private final Paint tNum = Ui.text(27f, Ui.TEXT, true);
    private final Paint tName = Ui.text(11.5f, Ui.TEXT, true);
    private final Paint tProg = Ui.text(9f, 0xFF9E9EA3, false);
    private final Paint tBadge = Ui.text(8.5f, 0xFFFFB4A3, true);

    ChannelScreen(MainActivity a) {
        super(a);
    }

    void onEnterScreen() {
        favs = Prefs.favs();
        catIndex = Math.min(lastCat, Channels.CATS.length - 1);
        chipEntry = catIndex;
        rebuild(false);
        // V10.14：进入频道页焦点在「分组」上，向下键才进入频道区域（与遥控器一致）
        chipsFocus = true;
        int idx = listIndexOf(act.playingChannel().key);
        if (idx >= 0) { focusRow = idx / COLS; focusCol = idx % COLS; }
        offsetRow = Math.max(0, focusRow - visibleRows() + 1);
        prefetchVisible();
        invalidate();
    }

    private int listIndexOf(String key) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).key.equals(key)) return i;
        return -1;
    }

    /** V10.28：播放页右键呼出——复用本 HUD，焦点落在「全部」分组的当前频道。 */
    void onEnterAsPicker() {
        overlayMode = true;
        favs = Prefs.favs();
        int all = 0;
        for (int i = 0; i < Channels.CATS.length; i++)
            if (Channels.CAT_ALL.equals(Channels.CATS[i])) { all = i; break; }
        catIndex = all;
        chipEntry = all;
        rebuild(false);
        // 焦点直接落在网格中的当前频道，不再停留在分组胶囊
        chipsFocus = false;
        int idx = listIndexOf(act.playingChannel().key);
        if (idx >= 0) { focusRow = idx / COLS; focusCol = idx % COLS; }
        else { focusRow = 0; focusCol = 0; }
        offsetRow = Math.max(0, focusRow - visibleRows() + 1);
        prefetchVisible();
        invalidate();
    }

    void onExitPicker() { overlayMode = false; }

    private void rebuild(boolean keepFocus) {
        String cat = Channels.CATS[catIndex];
        list = Channels.filter(cat, favs);
        if (list.isEmpty()) { focusRow = 0; focusCol = 0; offsetRow = 0; return; }
        int max = list.size() - 1;
        int pos = focusRow * COLS + focusCol;
        if (pos > max) { pos = max; focusRow = pos / COLS; focusCol = pos % COLS; }
        offsetRow = Math.max(0, Math.min(offsetRow, Math.max(0, rows() - visibleRows())));
    }

    private int rows() { return (list.size() + COLS - 1) / COLS; }

    /**
     * 浮层高度按可用空间算，而不是写死：
     * 顶部让出标题区（140dp），余下放分类胶囊 + 整数行卡片，屏幕多高就撑几行（2~4 行），
     * 避免 1080P 上浮层只占 2 行、上方空出一大片。
     */
    private static final float CARD_H = 90f, GAP_Y = 10f;
    // V10.28：标题行移入浮层内部，与电视指南/设置一致（标题位置统一）。
    // 标题 28sp 从 +10 起、字高约 34dp（底部约 +44dp），留 10dp 间距 → 胶囊从 +54 起，不再与标题重叠。
    private static final float TITLE_H = 54f;
    private static final float CHIP_TOP = 6f, CHIP_H = 26f, GAP_CHIP = 12f, PAD_BOTTOM = 16f;
    private static final float TOP_LIMIT = 104f;

    private float sheetFixed() {
        return Ui.dpf(TITLE_H + CHIP_TOP + CHIP_H + GAP_CHIP + PAD_BOTTOM);
    }

    private int visibleRows() {
        float avail = getHeight() - Ui.dpf(TOP_LIMIT);
        int r = (int) Math.floor((avail - sheetFixed() + Ui.dpf(GAP_Y)) / (Ui.dpf(CARD_H) + Ui.dpf(GAP_Y)));
        return Math.max(2, Math.min(4, r));
    }

    private float sheetH() {
        int v = visibleRows();
        return sheetFixed() + v * Ui.dpf(CARD_H) + (v - 1) * Ui.dpf(GAP_Y);
    }

    void prefetchVisible() {
        for (int i = 0; i < list.size(); i++) EpgRepo.prefetch(list.get(i).key);
    }

    @Override
    void onEpg(String channel) { invalidate(); }

    /* ==================== 绘制 ==================== */

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();

        // V10.31：浮层水平真正居中，左右边距与设置/指南一致
        float sheetX = Ui.panelX(W);
        float sheetW = Ui.panelW(W);
        // 内容区与设置/指南一致：面板左右各内缩 18dp
        float contentX = sheetX + Ui.dpf(18);
        float contentRight = sheetX + sheetW - Ui.dpf(18);
        float sh = sheetH(), sheetY = H - sh;
        Ui.rr(c, sheetX, sheetY, sheetX + sheetW, sheetY + sh, Ui.dpf(15), pSheet);
        Ui.rr(c, sheetX, sheetY, sheetX + sheetW, sheetY + sh, Ui.dpf(15), pSheetStroke);
        c.drawRect(sheetX, H - Ui.dpf(15), sheetX + sheetW, H, pSheet);

        // V10.30：UHF 标题栏——橙色返回箭头 + 居中标题 + 分割线（与设置/指南统一）
        Icons.draw(c, Icons.BACK, contentX + Ui.dpf(11), sheetY + Ui.dpf(24),
                Ui.dpf(15), Ui.ACCENT, 2.2f);
        float titleW = tTitle.measureText("直播频道");
        c.drawText("直播频道", contentX + (contentRight - contentX - titleW) / 2f,
                sheetY + Ui.dpf(10) - tTitle.getFontMetrics().ascent, tTitle);
        c.drawRect(contentX, sheetY + Ui.dpf(44),
                contentRight, sheetY + Ui.dpf(44) + Ui.dpf(0.7f), pTitleRule);
        String count = list.size() + " 路";
        c.drawText(count, contentRight - tSub.measureText(count),
                sheetY + Ui.dpf(22), tSub);

        float gridX = contentX, gridW = contentRight - contentX;

        // 分类胶囊
        float chipY = sheetY + Ui.dpf(TITLE_H), chipH = Ui.dpf(26), cx = gridX;
        for (int i = 0; i < Channels.CATS.length; i++) {
            String label = Channels.CATS[i];
            Paint tp = i == catIndex ? tChipOn : tChip;
            float cw = tp.measureText(label) + Ui.dpf(22);
            if (chipsFocus && i == catIndex) {
                Ui.rr(c, cx - Ui.dpf(2.5f), chipY - Ui.dpf(2.5f), cx + cw + Ui.dpf(2.5f),
                        chipY + chipH + Ui.dpf(2.5f), (chipH + Ui.dpf(5)) / 2f, pRing);
            }
            Ui.rr(c, cx, chipY, cx + cw, chipY + chipH, chipH / 2f,
                    i == catIndex ? pChipOn : pChip);
            Ui.textCenter(c, label, cx + cw / 2f, chipY + chipH / 2f, tp);
            cx += cw + Ui.dpf(7);
        }

        if (list.isEmpty()) {
            Ui.textCenter(c, "这个分类还没有频道", W / 2f, sheetY + sh / 2f,
                    Ui.text(12f, Ui.TEXT3, false));
            return;
        }

        // 网格
        float gridY = chipY + chipH + Ui.dpf(12);
        float gapX = Ui.dpf(12), cardW = (gridW - gapX * (COLS - 1)) / COLS;
        float cardH = Ui.dpf(90), gapY = Ui.dpf(10);
        int vis = visibleRows();

        for (int r = offsetRow; r < Math.min(rows(), offsetRow + vis); r++) {
            for (int col = 0; col < COLS; col++) {
                int idx = r * COLS + col;
                if (idx >= list.size()) break;
                Channels.Ch ch = list.get(idx);
                float bx = gridX + col * (cardW + gapX);
                float by = gridY + (r - offsetRow) * (cardH + gapY);
                drawCard(c, ch, bx, by, cardW, cardH, !chipsFocus && r == focusRow && col == focusCol);
            }
        }
    }

    /** 序号与左边框用不同色相，避免相邻卡片看起来同色。 */
    private static int shifted(int color, int no) {
        int r = (color >> 16) & 0xFF, g = (color >> 8) & 0xFF, b = color & 0xFF;
        switch (no % 3) {
            case 0: return 0xFF000000 | (g << 16) | (b << 8) | r;
            case 1: return 0xFF000000 | (b << 16) | (r << 8) | g;
            default: return 0xFF000000 | ((r + g) / 2 << 16) | ((g + b) / 2 << 8) | ((b + r) / 2);
        }
    }

    private void drawCard(Canvas c, Channels.Ch ch, float x, float y, float w, float h, boolean focused) {
        Ui.rr(c, x, y, x + w, y + h, Ui.dpf(9), focused ? pCardF : pCard);

        int borderColor = shifted(ch.color, ch.no);
        // 左侧类型色条
        if (Prefs.colorful()) {
            Ui.rr(c, x + Ui.dpf(1), y + Ui.dpf(8), x + Ui.dpf(2.6f), y + h - Ui.dpf(8),
                    Ui.dpf(1), Ui.fill(borderColor));
        }

        tNum.setColor(Prefs.colorful() ? ch.color : 0xFFCFCFD4);
        Ui.textLeft(c, String.valueOf(ch.no), x + Ui.dpf(12), y + Ui.dpf(27), tNum);

        // V10.28：取消频道列表台标/水印，卡片右上角留空，只保留频道号与名称。
        Ui.textLeft(c, ch.name, x + Ui.dpf(12), y + h - Ui.dpf(30), tName);

        String prog = act.nowTitle(ch.key);
        if (prog == null) prog = EpgRepo.isLoading(ch.key) ? "加载节目单…" : "节目数据暂不可用";
        else prog = "正在播出 · " + prog;
        boolean airing = ch.key.equals(act.playingChannel().key);
        // 正在播的台右下角有红点，文字要提前让位，否则会被红点压掉最后几个字
        float textW = w - Ui.dpf(22) - (airing ? Ui.dpf(14) : 0);
        Ui.textLeft(c, Ui.cut(prog, tProg, textW), x + Ui.dpf(12), y + h - Ui.dpf(13), tProg);

        if (airing) {
            c.drawCircle(x + w - Ui.dpf(13), y + h - Ui.dpf(13), Ui.dpf(2.2f), pLiveDot);
        }

        if (focused) {
            Ui.rr(c, x - Ui.dpf(2), y - Ui.dpf(2), x + w + Ui.dpf(2), y + h + Ui.dpf(2),
                    Ui.dpf(11), pRing);
        }
    }

    /* ==================== 遥控 ==================== */

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        int n = list.size();
        if (chipsFocus) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    catIndex = (catIndex - 1 + Channels.CATS.length) % Channels.CATS.length;
                    lastCat = catIndex; chipEntry = catIndex;
                    rebuild(true); invalidate(); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    catIndex = (catIndex + 1) % Channels.CATS.length;
                    lastCat = catIndex; chipEntry = catIndex;
                    rebuild(true); invalidate(); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (n > 0) { chipsFocus = false; afterMoveSilent(); }
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_BACK:
                    if (overlayMode) act.closeChannelSheet(); else act.goHome();
                    return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                chipEntry = catIndex;
                chipsFocus = false;
                afterMoveSilent();
                return true;
                case KeyEvent.KEYCODE_MENU:
                    // 分组上按菜单：收藏/取消当前正在播放的频道（与频道区一致）
                    toggleFavPlaying();
                    return true;
                default:
                    return false;
            }
        }

        if (n == 0) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { chipsFocus = true; invalidate(); return true; }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_BACK) {
                if (overlayMode) act.closeChannelSheet(); else act.goHome();
                return true;
            }
            return false;
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (focusCol > 0) { focusCol--; }
                else if (focusRow > 0) { focusRow--; focusCol = COLS - 1; clampPos(); }
                else { chipsFocus = true; invalidate(); return true; }
                afterMove();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (focusRow * COLS + focusCol + 1 < n) {
                    focusCol++;
                    if (focusCol >= COLS) { focusCol = 0; focusRow++; }
                    afterMove();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (focusRow > 0) { focusRow--; clampPos(); afterMove(); }
                else { chipsFocus = true; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if ((focusRow + 1) * COLS + focusCol < n) { focusRow++; clampPos(); afterMove(); }
                else {
                    // 最后一行向下：回卷到第一行（同一列）
                    focusRow = 0; clampPos();
                    offsetRow = 0;
                    afterMove();
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                // 频道区返回：先回到进入时的分组按钮
                catIndex = Math.min(chipEntry, Channels.CATS.length - 1);
                rebuild(true);
                chipsFocus = true; invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                // 换到焦点所在频道（焦点逗留预览可能还没触发）
                int ci = focusRow * COLS + focusCol;
                if (ci >= 0 && ci < list.size()) act.commitChannel(list.get(ci));
                if (overlayMode) act.closeChannelSheet();   // 从播放页呼出：选台后原路回播放器
                else act.enterPlayer();
                return true;
            case KeyEvent.KEYCODE_MENU:
                toggleFav();
                return true;
            default:
                return false;
        }
    }

    private void clampPos() {
        int n = list.size();
        if (focusRow * COLS + focusCol >= n) focusCol = (n - 1) % COLS;
    }

    private void afterMoveSilent() {
        // 从分组进入频道区：不触发预览换台，只定位到当前播放频道所在位置
        int idx = listIndexOf(act.playingChannel().key);
        if (idx >= 0) { focusRow = idx / COLS; focusCol = idx % COLS; }
        int vis = visibleRows();
        if (focusRow < offsetRow) offsetRow = focusRow;
        if (focusRow >= offsetRow + vis) offsetRow = focusRow - vis + 1;
        invalidate();
    }

    private void afterMove() {
        int n = list.size();
        int idx = focusRow * COLS + focusCol;
        if (idx >= n) return;
        int vis = visibleRows();
        if (focusRow < offsetRow) offsetRow = focusRow;
        if (focusRow >= offsetRow + vis) offsetRow = focusRow - vis + 1;
        invalidate();
        EpgRepo.prefetch(list.get(idx).key);
        act.previewChannel(list.get(idx));
    }

    private void toggleFav() {
        int idx = focusRow * COLS + focusCol;
        if (idx >= list.size()) return;
        Channels.Ch ch = list.get(idx);
        toggleFavOf(ch);
        rebuild(true);
        invalidate();
    }

    /** 分组上按菜单：收藏/取消当前正在播放的频道。 */
    private void toggleFavPlaying() {
        toggleFavOf(act.playingChannel());
        rebuild(true);
        invalidate();
    }

    private void toggleFavOf(Channels.Ch ch) {
        if (ch == null) return;
        int global = Channels.indexOf(ch.key);
        favs = Prefs.toggleFav(favs, global);
        act.toast(favs[global] ? "已收藏 " + ch.name : "已取消收藏 " + ch.name);
    }
}
