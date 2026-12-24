package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/** 直播频道：全屏预览 + 底部浮层网格（5 列，UHF 式卡片）。 */
final class ChannelScreen extends Screen {

    private static final int COLS = 5;
    /** 胶囊索引：0 = 搜索；1.. = Channels.CATS（1=收藏，2=全部，3..=分组）。 */
    private static final int CHIP_SEARCH = 0;

    /** 默认聚焦「全部」。 */
    private int catIndex = 2;
    private static int lastCat = -1;   // 记住从哪个分组进入频道列表，便于原路返回（不记搜索位）
    private int chipEntry = 1;
    private int focusRow = 0, focusCol = 0, offsetRow = 0;
    private boolean chipsFocus = false;
    private List<Channels.Ch> list = new ArrayList<Channels.Ch>();
    private boolean[] favs;
    /** V10.42：频道搜索关键字（空=非搜索态）。 */
    private String searchKey = "";
    /** V10.28：作为播放页右键呼出的频道列表浮层（复用首页同一 HUD）。 */
    private boolean overlayMode = false;

    /** V10.43：分组移动模式（长按确定键进入，左右移动，确定保存，返回取消）。 */
    private boolean moveMode = false;
    private List<String> moveCats = new ArrayList<String>();
    /** 分组胶囊滚动平滑动画：当前值向目标值缓动，避免左右切分组时整排胶囊瞬间跳变。 */
    private float chipScrollCur = 0f, chipScrollTarget = 0f;
    private boolean chipScrolling = false;
    private final Runnable chipScrollTick = new Runnable() {
        public void run() {
            if (!chipScrolling) return;
            float d = chipScrollTarget - chipScrollCur;
            if (Math.abs(d) < Ui.dpf(0.6f)) {
                chipScrollCur = chipScrollTarget; chipScrolling = false;
            } else {
                chipScrollCur += d * 0.32f;
                postDelayed(this, 16L);
            }
            invalidate();
        }
    };

    /** V10.45：焦点频道名跑马灯的帧刷新（仅在确有超宽名时运行，避免常态空转）。 */
    private boolean marqueeRunning = false;
    private final Runnable marqueeTick = new Runnable() {
        public void run() {
            if (!marqueeRunning) return;
            invalidate();
            postDelayed(this, 60L);
        }
    };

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
    private final Paint tChipMove = Ui.text(11.5f, 0xFFFFFFFF, true);
    private final Paint tNum = Ui.text(27f, Ui.TEXT, true);
    private final Paint tName = Ui.text(11.5f, Ui.TEXT, true);
    private final Paint tProg = Ui.text(9f, 0xFF9E9EA3, false);
    private final Paint tBadge = Ui.text(8.5f, 0xFFFFB4A3, true);
    private final Paint tSpeed = Ui.text(8.5f, 0xFF5AD67D, true);   // V10.50：测速可用=绿色

    ChannelScreen(MainActivity a) {
        super(a);
    }

    /* ==================== 胶囊 ↔ 分组 ==================== */

    private static int chipCount() { return Channels.CATS.length + 1; }

    private static int chipOfCat(String cat) {
        for (int i = 0; i < Channels.CATS.length; i++) {
            if (Channels.CATS[i].equals(cat)) return i + 1;
        }
        return Math.min(2, Channels.CATS.length);
    }

    private static int chipOfAll() {
        return Math.max(0, chipOfCat(Channels.CAT_ALL));
    }

    /** 胶囊索引 → 分组名；搜索位返回 null。移动模式下分组顺序取本地 moveCats。 */
    private String catAt(int chip) {
        if (chip <= 0) return null;
        int ci = chip - 1;
        if (ci == 0) return Channels.CAT_FAV;
        if (ci == 1) return Channels.CAT_ALL;
        if (moveMode) {
            int gi = ci - 2;
            if (gi >= 0 && gi < moveCats.size()) return moveCats.get(gi);
        }
        if (ci < Channels.CATS.length) return Channels.CATS[ci];
        return Channels.CAT_ALL;
    }

    void onEnterScreen() {
        favs = Prefs.favs();
        searchKey = "";
        moveMode = false;
        if (lastCat < 0 || lastCat >= chipCount()) lastCat = chipOfAll();
        catIndex = lastCat;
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

    /** V10.43：从首页「搜索」按钮进入——直接落在搜索胶囊并弹出输入框。 */
    void onEnterSearch() {
        overlayMode = false;
        favs = Prefs.favs();
        searchKey = "";
        moveMode = false;
        catIndex = CHIP_SEARCH;
        chipEntry = CHIP_SEARCH;
        chipsFocus = true;
        focusRow = 0; focusCol = 0; offsetRow = 0;
        rebuild(true);
        invalidate();
        promptSearch();
    }

    private int listIndexOf(String key) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).key.equals(key)) return i;
        return -1;
    }

    /** V10.28：播放页右键呼出——复用本 HUD，焦点落在「全部」分组的当前频道。 */
    void onEnterAsPicker() {
        overlayMode = true;
        favs = Prefs.favs();
        searchKey = "";
        moveMode = false;
        catIndex = chipOfAll();
        chipEntry = catIndex;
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
        String cat = catAt(catIndex);
        if (cat == null) {
            list = searchKey.length() > 0 ? searchList(searchKey) : new ArrayList<Channels.Ch>();
        } else {
            list = Channels.filter(cat, favs);
        }
        if (list.isEmpty()) { focusRow = 0; focusCol = 0; offsetRow = 0; return; }
        int max = list.size() - 1;
        int pos = focusRow * COLS + focusCol;
        if (pos > max) { pos = max; focusRow = pos / COLS; focusCol = pos % COLS; }
        offsetRow = Math.max(0, Math.min(offsetRow, Math.max(0, rows() - visibleRows())));
    }

    private List<Channels.Ch> searchList(String kw) {
        List<Channels.Ch> out = new ArrayList<Channels.Ch>();
        String k = kw.toLowerCase();
        for (int i = 0; i < Channels.ALL.size(); i++) {
            Channels.Ch c = Channels.ALL.get(i);
            String n = c.name == null ? "" : c.name.toLowerCase();
            String t = c.tag == null ? "" : c.tag.toLowerCase();
            String e = c.epgId == null ? "" : c.epgId.toLowerCase();
            if (n.contains(k) || t.contains(k) || e.contains(k)) out.add(c);
        }
        return out;
    }

    private int rows() { return (list.size() + COLS - 1) / COLS; }

    private static final float CARD_H = 90f, GAP_Y = 10f;
    private static final float TITLE_H = 54f;
    private static final float CHIP_TOP = 6f, CHIP_H = 26f, GAP_CHIP = 12f, PAD_BOTTOM = 10f;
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

    /** V10.45：仅当焦点落在频道块且其名称超宽时才跑帧刷新，驱动跑马灯。 */
    private void syncMarquee() {
        boolean need = false;
        if (!chipsFocus && !moveMode && !list.isEmpty()) {
            int idx = focusRow * COLS + focusCol;
            if (idx >= 0 && idx < list.size()) {
                String name = list.get(idx).name;
                if (name != null && name.length() > 0) {
                    float gridW = Ui.panelW(getWidth()) - Ui.dpf(36);
                    float cardW = (gridW - Ui.dpf(12) * (COLS - 1)) / COLS;
                    if (tName.measureText(name) > cardW - Ui.dpf(22)) need = true;
                }
            }
        }
        if (need == marqueeRunning) return;
        marqueeRunning = need;
        if (need) postDelayed(marqueeTick, 60L);
        else removeCallbacks(marqueeTick);
    }

    /** P0-2 ANR 防护：大列表下不全量同步 prefetch，可见窗口同步 + 其余分帧批量。 */
    private int prefetchCursor = 0;
    private final Runnable prefetchTick = new Runnable() {
        public void run() {
            int n = list.size();
            int end = Math.min(n, prefetchCursor + 6);
            for (int i = prefetchCursor; i < end; i++) {
                try { EpgRepo.prefetch(list.get(i).key); } catch (Throwable ignore) {}
            }
            prefetchCursor = end;
            if (prefetchCursor < n) postDelayed(this, 16L);
        }
    };

    void prefetchVisible() {
        removeCallbacks(prefetchTick);
        int n = list.size();
        if (n == 0) return;
        // 同步：可见窗口（focusRow 前后各 3 行）
        int lo = Math.max(0, offsetRow - 3);
        int hi = Math.min(n, lo + 14);
        for (int i = lo; i < hi; i++) {
            try { EpgRepo.prefetch(list.get(i).key); } catch (Throwable ignore) {}
        }
        // 异步补齐
        prefetchCursor = 0;
        postDelayed(prefetchTick, 32L);
    }

    @Override
    void onEpg(String channel) { invalidate(); }

    /* ==================== 绘制 ==================== */

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth(), H = getHeight();
        syncMarquee();

        float sheetX = Ui.panelX(W);
        float sheetW = Ui.panelW(W);
        float contentX = sheetX + Ui.dpf(18);
        float contentRight = sheetX + sheetW - Ui.dpf(18);
        float sh = sheetH(), sheetY = H - sh;
        Ui.rr(c, sheetX, sheetY, sheetX + sheetW, sheetY + sh, Ui.dpf(15), pSheet);
        Ui.rr(c, sheetX, sheetY, sheetX + sheetW, sheetY + sh, Ui.dpf(15), pSheetStroke);
        // V10.45：底部封闭条从 15dp 收到 10dp，减少底部空白
        c.drawRect(sheetX, H - Ui.dpf(10), sheetX + sheetW, H, pSheet);

        String title = moveMode ? "移动分组" : "直播频道";
        Icons.draw(c, Icons.BACK, contentX + Ui.dpf(11), sheetY + Ui.dpf(24),
                Ui.dpf(15), Ui.ACCENT, 2.2f);
        float titleW = tTitle.measureText(title);
        c.drawText(title, contentX + (contentRight - contentX - titleW) / 2f,
                sheetY + Ui.dpf(10) - tTitle.getFontMetrics().ascent, tTitle);
        c.drawRect(contentX, sheetY + Ui.dpf(44),
                contentRight, sheetY + Ui.dpf(44) + Ui.dpf(0.7f), pTitleRule);
        String count = list.size() + " 路";
        c.drawText(count, contentRight - tSub.measureText(count),
                sheetY + Ui.dpf(22), tSub);

        float gridX = contentX, gridW = contentRight - contentX;

        // 胶囊：搜索 / 收藏 / 全部 / 分组...（分组移动模式下按局部顺序绘制）
        // V10.45：分组很多时胶囊总宽会超过面板宽度，计算滚动偏移使当前选中胶囊始终可见，
        // 并裁剪绘制区到面板内，避免溢出到屏幕边缘。
        float chipY = sheetY + Ui.dpf(TITLE_H), chipH = Ui.dpf(26);
        int chipN = chipCount();
        float[] chipW = new float[chipN];
        String[] chipLabel = new String[chipN];
        Paint[] chipPaint = new Paint[chipN];
        float totalW = 0f;
        for (int i = 0; i < chipN; i++) {
            String label;
            if (i == CHIP_SEARCH) {
                label = searchKey.length() > 0 ? "搜索：" + searchKey : "搜索";
            } else {
                String s = catAt(i);
                label = s == null ? "" : s;
            }
            boolean sel = i == catIndex;
            boolean movingThis = moveMode && sel;
            Paint tp = movingThis ? tChipMove : (sel ? tChipOn : tChip);
            if (movingThis) label = "‹ " + label + " ›";
            chipLabel[i] = label;
            chipPaint[i] = tp;
            chipW[i] = tp.measureText(label) + Ui.dpf(22);
            totalW += chipW[i] + Ui.dpf(7);
        }
        // 选中胶囊的中心相对起点位置
        float selCenter = 0f;
        for (int i = 0; i < catIndex && i < chipN; i++) selCenter += chipW[i] + Ui.dpf(7);
        if (catIndex < chipN) selCenter += chipW[catIndex] / 2f;
        float scrollX = 0f;
        if (totalW > gridW) {
            // 让选中胶囊中心尽量落在可视区中央，并夹在 [0, totalW-gridW]
            scrollX = selCenter - gridW / 2f;
            if (scrollX < 0f) scrollX = 0f;
            if (scrollX > totalW - gridW) scrollX = totalW - gridW;
        }
        // 平滑缓动：首帧或布局跳变时直接对齐，否则逐帧逼近目标
        if (!chipScrolling && Math.abs(scrollX - chipScrollCur) > Ui.dpf(220)) chipScrollCur = scrollX;
        chipScrollTarget = scrollX;
        if (Math.abs(scrollX - chipScrollCur) > Ui.dpf(0.6f) && !chipScrolling) {
            chipScrolling = true;
            removeCallbacks(chipScrollTick);
            postDelayed(chipScrollTick, 16L);
        }
        scrollX = chipScrollCur;
        int clipSave = c.save();
        c.clipRect(gridX, chipY - Ui.dpf(4), contentRight, chipY + chipH + Ui.dpf(4));
        float cx = gridX - scrollX;
        for (int i = 0; i < chipN; i++) {
            boolean sel = i == catIndex;
            boolean movingThis = moveMode && sel;
            float cw = chipW[i];
            if (chipsFocus && sel) {
                Ui.rr(c, cx - Ui.dpf(2.5f), chipY - Ui.dpf(2.5f), cx + cw + Ui.dpf(2.5f),
                        chipY + chipH + Ui.dpf(2.5f), (chipH + Ui.dpf(5)) / 2f, pRing);
            }
            Ui.rr(c, cx, chipY, cx + cw, chipY + chipH, chipH / 2f,
                    movingThis ? pAccent : (sel ? pChipOn : pChip));
            Ui.textCenter(c, chipLabel[i], cx + cw / 2f, chipY + chipH / 2f, chipPaint[i]);
            cx += cw + Ui.dpf(7);
        }
        c.restoreToCount(clipSave);

        if (list.isEmpty()) {
            // V10.45：有搜索关键字时明确回显「<关键字> 暂无搜索结果！」；
            // 仅在尚未输入关键字时才提示「输入关键字搜索频道」。
            String empty;
            if (catIndex == CHIP_SEARCH) {
                if (searchKey.length() > 0) empty = searchKey + " 暂无搜索结果！";
                else empty = "输入关键字搜索频道";
            } else {
                empty = "这个分组还没有频道";
            }
            Ui.textCenter(c, Ui.cut(empty, tSub, sheetW - Ui.dpf(48)),
                    W / 2f, sheetY + sh / 2f, Ui.text(12f, Ui.TEXT3, false));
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
        if (Prefs.colorful()) {
            Ui.rr(c, x + Ui.dpf(1), y + Ui.dpf(8), x + Ui.dpf(2.6f), y + h - Ui.dpf(8),
                    Ui.dpf(1), Ui.fill(borderColor));
        }

        tNum.setColor(Prefs.colorful() ? ch.color : 0xFFCFCFD4);
        Ui.textLeft(c, String.valueOf(ch.no), x + Ui.dpf(12), y + Ui.dpf(27), tNum);

        // V10.45：频道名超宽时非焦点截断（省略号），仅焦点项跑马灯滚动。
        Ui.marquee(c, ch.name, tName, x + Ui.dpf(12), y + h - Ui.dpf(30),
                w - Ui.dpf(22), focused, android.os.SystemClock.uptimeMillis());

        String prog = act.nowTitle(ch.key);
        if (prog == null) prog = EpgRepo.isLoading(ch.key) ? "加载节目单…" : "节目数据暂不可用";
        else prog = "正在播出 · " + prog;
        boolean airing = ch.key.equals(act.playingChannel().key);
        float textW = w - Ui.dpf(22) - (airing ? Ui.dpf(14) : 0);
        Ui.textLeft(c, Ui.cut(prog, tProg, textW), x + Ui.dpf(12), y + h - Ui.dpf(13), tProg);

        // V10.50：测速结果——仅可用频道显示绿色延迟，统一绿色。
        if (Prefs.speedCheck()) {
            StreamCheck.Result sr = StreamCheck.resultOf(ch.key);
            if (sr != null && sr.status == StreamCheck.ALIVE) {
                String speed = sr.label();
                float sw = tSpeed.measureText(speed);
                Ui.textLeft(c, speed, x + w - Ui.dpf(10) - sw, y + Ui.dpf(27), tSpeed);
            }
        }

        if (airing) {
            c.drawCircle(x + w - Ui.dpf(13), y + h - Ui.dpf(13), Ui.dpf(2.2f), pLiveDot);
        }

        if (focused) {
            Ui.rr(c, x - Ui.dpf(2), y - Ui.dpf(2), x + w + Ui.dpf(2), y + h + Ui.dpf(2),
                    Ui.dpf(11), pRing);
        }
    }

    /* ==================== 分组移动 ==================== */

    private void enterMoveMode() {
        int gi = catIndex - 3;
        if (gi < 0 || gi >= Channels.CATS.length - 2) return;
        moveCats = new ArrayList<String>();
        for (int i = 2; i < Channels.CATS.length; i++) moveCats.add(Channels.CATS[i]);
        moveMode = true;
        invalidate();
    }

    private void moveGroup(int dir) {
        int gi = catIndex - 3;
        int j = gi + dir;
        if (gi < 0 || gi >= moveCats.size() || j < 0 || j >= moveCats.size()) return;
        String tmp = moveCats.get(gi);
        moveCats.set(gi, moveCats.get(j));
        moveCats.set(j, tmp);
        catIndex = 3 + j;
        rebuild(true);
        invalidate();
    }

    private void confirmMove() {
        int keepChip = catIndex;
        // V10.45：顺序未发生变化时（用户进入移动模式又原样退出），不做保存、不弹提示，
        // 避免「分组顺序已保存」这种无意义的确认消息。
        boolean changed = false;
        for (int i = 0; i < moveCats.size(); i++) {
            if (!moveCats.get(i).equals(Channels.CATS[i + 2])) { changed = true; break; }
        }
        moveMode = false;
        if (!changed) { invalidate(); return; }
        // 仅重排可见分组，隐藏分组保持在原有槽位，避免被甩到末尾
        List<String> full = new ArrayList<String>();
        int vi = 0;
        for (int i = 0; i < Channels.ALL_GROUPS.size(); i++) {
            String g = Channels.ALL_GROUPS.get(i);
            if (ChannelEdit.catHidden(g)) full.add(g);
            else if (vi < moveCats.size()) full.add(moveCats.get(vi++));
        }
        while (vi < moveCats.size()) full.add(moveCats.get(vi++));
        ChannelEdit.setCatOrder(full);
        lastCat = keepChip;
        chipEntry = keepChip;
        act.reloadChannelsFromCache();
        act.toast("分组顺序已保存");
        // reloadChannelsFromCache 会 onEnterScreen 重建；再显式定位回被移动的分组
        if (catIndex != keepChip && keepChip < chipCount()) {
            catIndex = keepChip;
            chipsFocus = true;
            rebuild(true);
        }
        invalidate();
    }

    private void promptSearch() {
        // V10.45：标题栏已有「搜索频道」，不再重复显示输入框上方提示文字
        act.promptInputNoLabel("搜索频道", searchKey, "text", "搜索", new InputScreen.Cb() {
            public void onDone(String v) {
                searchKey = v == null ? "" : v.trim();
                catIndex = CHIP_SEARCH;
                chipsFocus = true;
                rebuild(true);
                if (!list.isEmpty()) { focusRow = 0; focusCol = 0; offsetRow = 0; }
                invalidate();
            }
            public void onCancel() {}
        });
    }

    /* ==================== 遥控 ==================== */

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        int n = list.size();
        if (chipsFocus) {
            if (moveMode) {
                switch (keyCode) {
                    case KeyEvent.KEYCODE_BACK:
                        moveMode = false;
                        invalidate();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        moveGroup(-1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        moveGroup(1);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_NUMPAD_ENTER:
                        if (e != null && e.getRepeatCount() > 0) return true;
                        confirmMove();
                        return true;
                    default:
                        return true;
                }
            }
            int chipN = chipCount();
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    catIndex = (catIndex - 1 + chipN) % chipN;
                    if (catIndex != CHIP_SEARCH) lastCat = catIndex;
                    chipEntry = catIndex;
                    rebuild(true); invalidate(); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    catIndex = (catIndex + 1) % chipN;
                    if (catIndex != CHIP_SEARCH) lastCat = catIndex;
                    chipEntry = catIndex;
                    rebuild(true); invalidate(); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    if (n > 0) { chipsFocus = false; afterMoveSilent(); }
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    // V10.39：分组栏向上键不再返回首页。返回只走 BACK 键（层级返回）。
                    return true;
                case KeyEvent.KEYCODE_BACK:
                    if (overlayMode) act.closeChannelSheet(); else act.goHome();
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    if (e != null && e.getRepeatCount() > 0) return true;
                    // V10.42：搜索胶囊 → 弹输入框按关键字过滤
                    if (catIndex == CHIP_SEARCH) {
                        promptSearch();
                        return true;
                    }
                    // V10.44：聚焦分组时按确定键直接进入移动排序状态（橙色焦点，左右移动，确定固定）
                    if (catIndex >= 3) {
                        enterMoveMode();
                        return true;
                    }
                    chipEntry = catIndex;
                    chipsFocus = false;
                    afterMoveSilent();
                    return true;
                case KeyEvent.KEYCODE_MENU:
                    // 分组栏 MENU 隐藏分组功能易无操作，已取消（隐藏分组统一走 设置-播放列表-分组与频道管理）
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
                else {
                    focusRow = rows() - 1;
                    focusCol = Math.min(COLS - 1, n - 1 - focusRow * COLS);
                    clampPos();
                    afterMove();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if ((focusRow + 1) * COLS + focusCol < n) { focusRow++; clampPos(); afterMove(); }
                else {
                    focusRow = 0; clampPos();
                    offsetRow = 0;
                    afterMove();
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                // 频道区返回：先回到进入时的分组按钮
                catIndex = Math.min(chipEntry, chipCount() - 1);
                rebuild(true);
                chipsFocus = true; invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                int ci = focusRow * COLS + focusCol;
                if (ci >= 0 && ci < list.size()) act.commitChannel(list.get(ci));
                if (overlayMode) act.closeChannelSheet();   // 从播放页呼出：选台后原路回播放器
                else act.enterPlayer();
                return true;
            case KeyEvent.KEYCODE_MENU:
                // 短按菜单只做收藏；长按菜单由系统占用（系统快捷设置），应用不再使用
                if (e != null && e.getRepeatCount() > 0) return true;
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

    /**
     * V10.45：分组栏按菜单 = 隐藏/恢复该分组（等价于设置页分组管理的隐藏）。
     * 仅对播放列表自带的真实分组生效；搜索/收藏/全部 为保留位，不绑定此功能。
     */
    private void toggleChipGroupHide() {
        String cat = catAt(catIndex);
        if (cat == null || Channels.CAT_FAV.equals(cat) || Channels.CAT_ALL.equals(cat)) return;
        boolean hide = ChannelEdit.catHidden(cat);
        if (!hide) {
            int visible = 0;
            for (int i = 0; i < Channels.ALL_GROUPS.size(); i++) {
                if (!ChannelEdit.catHidden(Channels.ALL_GROUPS.get(i))) visible++;
            }
            if (visible <= 1) { act.toast("至少保留一个可见分组"); return; }
        }
        ChannelEdit.setCatHidden(cat, !hide);
        act.reloadChannelsFromCache();
        // 隐藏后该分组可能从胶囊中消失：焦点回退到「全部」
        if (hide == false) {
            catIndex = Math.min(catIndex, chipCount() - 1);
            if (catAt(catIndex) == null || !cat.equals(catAt(catIndex))) catIndex = chipOfAll();
        }
        catIndex = Math.min(catIndex, chipCount() - 1);
        chipEntry = catIndex;
        rebuild(true);
        act.toast(hide ? "已恢复分组 " + cat : "已隐藏分组 " + cat);
        invalidate();
    }

    private void toggleFavOf(Channels.Ch ch) {
        if (ch == null) return;
        int global = Channels.indexOf(ch.key);
        // S6：indexOf 找不到返回 -1，越界保护。
        if (global < 0 || global >= favs.length) return;
        favs = Prefs.toggleFav(favs, global);
        act.toast(favs[global] ? "已收藏 " + ch.name : "已取消收藏 " + ch.name);
    }
}
