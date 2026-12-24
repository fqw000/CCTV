package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.KeyEvent;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 设置（V10.27）：与频道/指南同语言的 HUD 浮层。
 * 层级返回由本页自行消费，Activity 不再抢先回首页。
 */
final class SettingsScreen extends Screen {

    private static final int HEADER = 0, ROW = 1, TOGGLE = 2, VALUE = 3, ACTION = 4;

    private static final int M_MAIN = 0, M_EPG = 1, M_PL = 2, M_PL_EDIT = 3,
            M_UA = 4, M_KEYS = 5, M_ADV = 6, M_SRC_DETAIL = 7, M_CAT = 8, M_FILE = 9,
            M_SPEED = 10,  // V10.50：频道测速页
            M_SPEED_PICK = 12;  // V10.58/T6：测速页播放列表选择（展示所有列表）
    // V10.59：原 M_ABOUT=11 独立关于页已取消，关于文本内嵌到帮助与关于分组。
    private int mode = M_MAIN;

    private static final class Item {
        int kind, action;
        int icon;                       // V10.29：UHF 风格左侧语义图标
        String title, desc, value;
        float y;
        boolean focusable;
        boolean chevron;                // V10.44：仅确有下一级页面的菜单才画 >
        int group;                      // V10.48：所属分组序号（HEADER 顺序）
    }

    // V10.29：UHF 分组卡片布局常量
    private static final float ROW_H = 42f, HEAD_H = 26f, CARD_GAP = 12f;

    private static final int A_PREVIEW = 1, A_COLOR = 2, A_QUALITY = 3, A_REFRESH = 4,
            A_RECONNECT = 5, A_SOFT = 6, A_EPG_MANAGE = 7, A_PL_MANAGE = 8,
            A_UA = 9, A_KEYS = 10, A_LINE = 11, A_KEYSOUND = 12, A_DEBUG = 13,
            A_LOGO = 14, A_CLEAR = 15, A_TMDB = 16, A_PROXY = 17, A_ADV = 18,
            A_VERSION = 19, A_CAT = 20, A_PL_REFRESH = 21,
            A_SPEED = 22, A_HIDE_DEAD = 23, A_SPEED_ENABLE = 24,   // V10.50：频道测速 / 隐藏失效频道
            A_AUTO_UPDATE = 25,  // V10.52：启动后自动静默更新
            A_EPG_AUTO = 27,     // V10.58/T4：全局 EPG 自动更新开关
            A_THIRD_CORE = 29;   // media3：第三方内核（22 已归 A_SPEED，改用 29）
    // V10.59：原 A_ABOUT=26 已取消。

    private final List<Item> items = new ArrayList<Item>();
    private final List<Integer> focusables = new ArrayList<Integer>();
    private int focusIdx = 0;
    private float scroll = 0;

    /** V10.48：设置主页左右分栏——左栏分组导航，右栏该分组的子菜单。 */
    private int mainGroup = 0;          // 当前分组索引（对应 HEADER 顺序）
    private boolean mainLeft = false;   // true=焦点在左栏分组，false=焦点在右栏菜单项
    private float mainScroll = 0;       // 右栏子菜单滚动偏移（长列表底部不遮挡）

    private int sel = 0;
    /** V10.55：源管理页（管理播放列表 / 管理电视指南）整体滚动偏移，源行与按钮一起滚。 */
    private float srcScroll = 0;
    /** V10.55：按键功能说明页滚动偏移（内容超高时上下键浏览）。 */
    private float keysScroll = 0;
    private float keysMaxScroll = 0;
    private float[] keysRowTops = null;   // 各组卡片的自然顶部，用于整行吸附
    private int keysRow = 0;              // 当前浏览到的组行索引
    private int editingIndex = 0;
    /** V10.29：源详情页状态。 */
    private boolean detailEpg = false;   // true=EPG 源详情，false=播放列表详情
    private int detailIndex = 0;
    /** V10.31：本帧实际面板底边；内容少时按内容收缩，主列表仍铺满。 */
    private float panelBottom = 0f;
    /** V10.44：软键盘高度（px），面板在可用区域内重新计算，避免输入时被遮挡。 */
    private int imeInset = 0;

    void setImeInset(int px) {
        if (px < 0) px = 0;
        if (px == imeInset) return;
        imeInset = px;
        invalidate();
    }

    private float effH() {
        return Math.max(Ui.dpf(180f), getHeight() - imeInset);
    }

    /** V10.50：测速页轮询（进度刷新）；离开页面自动停止。 */
    private void speedTick() {
        if (speedTicking) return;
        speedTicking = true;
        postDelayed(speedTickRun, 200L);
    }

    private void stopSpeedTick() {
        speedTicking = false;
        removeCallbacks(speedTickRun);
    }

    /* V10.50：频道测速页状态 */
    private int speedListIdx = 0;      // 当前选中的播放列表索引
    private int speedFocus = 0;        // 0=列表选择 1=开始按钮 2=结果区
    private int speedPickSel = 0;      // V10.58/T6：测速页列表选择页的焦点行
    private int catManageRestorePl = -1;  // V10.58/T7：从播放列表编辑页进入分组管理时，记录待恢复的生效列表索引
    private final Runnable speedTickRun = new Runnable() {
        public void run() {
            if (mode != M_SPEED) return;
            invalidate();
            postDelayed(this, 200L);
        }
    };
    private boolean speedTicking = false;

    /** V10.43：分组管理滚动与移动模式状态。 */
    private int catScroll = 0;
    private boolean catMoveMode = false;
    private List<String> catMoveList = new ArrayList<String>();
    /** V10.44：长按确定进入移动的可靠实现——按下先挂起改名，出现长按重复事件则改为进入移动模式。 */
    private int pendingRenameSel = -1;
    private String pendingRenameName;
    private final android.os.Handler uiH =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable renameTask = new Runnable() {
        public void run() {
            if (pendingRenameSel >= 0 && pendingRenameName != null) {
                String nm = pendingRenameName;
                pendingRenameSel = -1;
                pendingRenameName = null;
                renameCat(nm);
            }
        }
    };

    private void cancelPendingRename() {
        pendingRenameSel = -1;
        pendingRenameName = null;
        uiH.removeCallbacks(renameTask);
    }

    /** V10.44：确定键抬起 —— 短按立即执行改名（长按已在重复事件里转为移动模式）。 */
    void onKeyUp(int keyCode) {
        if (mode == M_CAT && !catMoveMode && pendingRenameSel >= 0 && isConfirm(keyCode)) {
            uiH.removeCallbacks(renameTask);
            renameTask.run();
        }
    }

    /** V10.43：应用内文件浏览（本地播放列表导入）。 */
    private File fileDir;
    private int fileSel = 0, fileScroll = 0;
    private static final class FileEntry {
        File f; int type;   // 0=上级目录 1=目录 2=文件
        FileEntry(File f, int t) { this.f = f; this.type = t; }
    }
    private final List<FileEntry> fileEntries = new ArrayList<FileEntry>();

    private static final float CAT_ROW_H = 42f, FILE_ROW_H = 40f;
    private static final float CAT_BTN_H = 44f, CAT_BTN_PAD = 20f;

    private final Paint pDim = Ui.fill(0x9E000000);
    private final Paint pPanel = Ui.fill(0xF0171719);
    private final Paint pStroke = Ui.stroke(0x20FFFFFF, Ui.dpf(0.8f));
    private final Paint pRow = Ui.fill(0xEC1D1D20);
    private final Paint pRowF = Ui.fill(0xFFFFFFFF);
    private final Paint pTrack = Ui.fill(0xFF3A3A3C);
    private final Paint pTrackOn = Ui.fill(Ui.ACCENT);
    private final Paint pKnob = Ui.fill(0xFFFFFFFF);
    private final Paint pChevron = Ui.stroke(0xFF8E8E93, Ui.dpf(1.4f));
    private final Paint pAccent = Ui.fill(Ui.ACCENT);
    // V10.29：UHF 分组卡片语言
    private final Paint pCard = Ui.fill(0xFF2C2C2E);      // 分组卡片底（深灰）
    private final Paint pSep = Ui.fill(0x14FFFFFF);       // 行间细分割线
    private final Paint pFocusRing = Ui.stroke(Ui.ACCENT, Ui.dpf(2f)); // V10.31：当前值焦点框
    private final Paint pRing = Ui.stroke(0xFFFFFFFF, Ui.dpf(2f));    // V10.50：测速页白色焦点框

    private final Paint tH1 = Ui.text(28f, Ui.ACCENT, true);   // V10.28：主标题统一橙色 28sp
    private final Paint tH2 = Ui.text(19f, Ui.ACCENT, true);   // 二级标题同主题橙
    private final Paint tSec = Ui.text(10f, Ui.TEXT3, false);   // V10.29：分组小标题用灰色（UHF）
    private final Paint tRow = Ui.text(12.5f, Ui.TEXT, false);
    private final Paint tRowF = Ui.text(12.5f, 0xFF0A0A0B, true);
    private final Paint tDesc = Ui.text(9f, Ui.TEXT3, false);
    private final Paint tDescF = Ui.text(9f, 0xFF5A5A5E, false);
    /** V10.54：上次更新时间格式化（仅 UI 主线程使用）。 */
    private final java.text.SimpleDateFormat luFmt =
            new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault());

    private String lastUpdateText(String kind, String url) {
        long t = Sources.lastUpdate(kind, url);
        if (t <= 0) return null;
        try { return luFmt.format(new java.util.Date(t)); }
        catch (Throwable ignore) { return null; }
    }
    private final Paint tVal = Ui.text(11f, Ui.TEXT3, false);
    private final Paint tValF = Ui.text(11f, 0xFF3A3A3E, false);
    private final Paint tBody = Ui.text(11f, Ui.TEXT2, false);
    private final Paint tKeyCap = Ui.text(11f, Ui.TEXT, true);

    SettingsScreen(MainActivity a) { super(a); }

    void onEnterScreen() {
        act.hideUaInline();
        stopSpeedTick();
        mode = M_MAIN;
        catMoveMode = false;
        catScroll = 0;
        fileDir = null;
        fileEntries.clear();
        build();
        focusIdx = 0;
        mainGroup = 0;
        // V10.58/T2：首次进入设置焦点落在左栏「界面」分组，不再直接落到右栏「焦点预热」。
        // 二级页原路返回走 mode=M_MAIN;build()，不经过此处，保留返回前的焦点位置。
        mainLeft = true;
        scroll = 0;
        invalidate();
    }

    /** V10.48：build 期间记录当前分组序号，供左右分栏分组导航使用。 */
    private int buildGroup = -1;

    private void build() {
        items.clear(); focusables.clear();
        buildGroup = -1;

        head("界面", Icons.PALETTE);
        row("焦点预热", "焦点停留即预取线路，默认开启", TOGGLE, A_PREVIEW).icon = Icons.BULB;
        row("彩色元素", "关闭后统一灰度", TOGGLE, A_COLOR).icon = Icons.PALETTE;
        row("按键音", "遥控器导航反馈音", TOGGLE, A_KEYSOUND).icon = Icons.SOUND;

        head("电视指南", Icons.EPG);
        row("管理电视指南", "生效 / 编辑 / 删除 / 添加 EPG 源", VALUE, A_EPG_MANAGE)
                .icon = Icons.EPG;
        row("自动更新", "启动后联网更新 EPG（按源开关生效）", TOGGLE, A_EPG_AUTO)
                .icon = Icons.REFRESH;
        row("更新当前节目单", "重新下载当前生效 EPG，校验有效后覆盖", ACTION, A_REFRESH)
                .icon = Icons.REFRESH;

        head("播放列表", Icons.LIST);
        row("管理播放列表", "单选生效 · 支持 m3u / m3u8 / txt 本地导入", VALUE, A_PL_MANAGE)
                .icon = Icons.LIST;
        row("更新当前播放列表", "重新下载并校验当前播放列表后覆盖", ACTION, A_PL_REFRESH)
                .icon = Icons.REFRESH;
        row("自动更新", "启动后后台静默更新已开启自动更新的播放列表", TOGGLE, A_AUTO_UPDATE)
                .icon = Icons.REFRESH;
        row("全局 User Agent", "播放列表未定义时使用", VALUE, A_UA).icon = Icons.USER;
        row("频道测速", "检测第三方线路可用性 · 显示结果 / 隐藏失效", VALUE, A_SPEED)
                .icon = Icons.SIGNAL;
        row("显示测速结果", "开启后启动及更新时后台静默测速", TOGGLE, A_SPEED_ENABLE)
                .icon = Icons.BULB;
        row("隐藏失效频道", "仅隐藏测速失败的频道 · 不删除", TOGGLE, A_HIDE_DEAD)
                .icon = Icons.CHECKCIRCLE;
        row("分组与频道管理", "改名 / 合并 / 排序 / 隐藏 / 恢复默认", VALUE, A_CAT).icon = Icons.SLIDERS;

        head("内置官方频道", Icons.SIGNAL);
        row("清晰度", "仅内置官方频道生效（第三方清晰度由源决定）", VALUE, A_QUALITY).icon = Icons.QUALITY;
        row("播放线路", "BK 优先 / 仅官网 · 仅内置官方频道", VALUE, A_LINE)
                .icon = Icons.SIGNAL;
        row("播放器内核", "系统 VideoView / IJK FFmpeg / Media3+FFmpeg · 仅内置官方", VALUE, A_SOFT)
                .icon = Icons.CHIP;

        head("播放", Icons.PLAY);
        // media3 分支：第三方内核独立选择（系统 / IJK / Media3+FFmpeg）
        row("第三方内核", "系统 VideoView / IJK / Media3+FFmpeg · 仅第三方频道", VALUE, A_THIRD_CORE)
                .icon = Icons.CHIP;
        row("重新连接", "强制重建当前推流", ACTION, A_RECONNECT).icon = Icons.LINK;

        head("高级", Icons.SLIDERS);
        row("TMDB / 代理", "占位配置：API Key、TMDB 代理、raw 代理", VALUE, A_ADV)
                .icon = Icons.KEY;
        row("调试信息", "关闭后 HUD 不显示运行过程信息", TOGGLE, A_DEBUG).icon = Icons.BULB;
        row("清除缓存", "EPG / 播放列表 / 台标缓存", ACTION, A_CLEAR).icon = Icons.STORAGE;

        head("帮助与关于", Icons.HELP);
        row("按键功能说明", "遥控器 / 触摸操作一览", ACTION, A_KEYS).icon = Icons.HELP;
        row("版本信息", "CCTV Live 版本号与构建信息", VALUE, A_VERSION).icon = Icons.TAG;

        // V10.44：只有真正会进入下一级页面的项才显示右侧 >
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.kind != VALUE) continue;
            it.chevron = it.action == A_EPG_MANAGE || it.action == A_PL_MANAGE
                    || it.action == A_UA || it.action == A_ADV || it.action == A_CAT
                    || it.action == A_SPEED;   // V10.58：频道测速右侧统一用 >
        }
        // V10.48：约束焦点落在当前分组内，避免二级页返回后右栏无焦点高亮。
        if (mainGroup < 0) mainGroup = 0;
        if (mainGroup >= groupCount()) mainGroup = groupCount() - 1;
        if (focusIdx < groupFirstFocus(mainGroup) || focusIdx > groupLastFocus(mainGroup))
            focusIdx = groupFirstFocus(mainGroup);
    }

    private String appVersion() {
        try {
            return act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName;
        } catch (Exception e) { return "unknown"; }
    }

    private void head(String title, int icon) {
        buildGroup++;
        Item it = new Item();
        it.kind = HEADER; it.title = title; it.focusable = false;
        it.group = buildGroup; it.icon = icon;
        items.add(it);
    }

    private Item row(String title, String desc, int kind, int action) {
        Item it = new Item();
        it.kind = kind; it.title = title; it.desc = desc; it.action = action; it.focusable = true;
        it.group = buildGroup;
        items.add(it); focusables.add(items.size() - 1);
        return it;
    }

    /** V10.48：分组数量（= HEADER 数），以及某分组的首个可聚焦项在 focusables 中的下标。 */
    private int groupCount() { return buildGroup + 1; }
    private int groupFirstFocus(int g) {
        for (int k = 0; k < focusables.size(); k++) {
            if (items.get(focusables.get(k)).group == g) return k;
        }
        return 0;
    }
    private int groupLastFocus(int g) {
        int last = groupFirstFocus(g);
        for (int k = 0; k < focusables.size(); k++) {
            if (items.get(focusables.get(k)).group == g) last = k;
        }
        return last;
    }

    /** 列表可用区顶部：标题（panelTop+10 起、约 34dp 高）下方留 10dp 间距。 */
    private float listTop() { return panelTop() + Ui.dpf(54); }

    private void layout() {
        float y = listTop() + Ui.dpf(4);
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.kind == HEADER) { it.y = y; y += Ui.dpf(HEAD_H); }
            else { it.y = y; y += Ui.dpf(ROW_H); }
        }
    }

    /** 最大面板区域的顶部：主列表/指南/频道统一基准。 */
    private float basePanelTop() { return effH() * 0.30f; }

    /** V10.31：面板水平真正居中，左右边距相等。 */
    private float panelX() { return Ui.panelX(getWidth()); }
    private float panelW() { return Ui.panelW(getWidth()); }

    /** V10.48：面板内全区（左右各内缩 18dp），左栏从这里起。 */
    private float fullX() { return panelX() + Ui.dpf(18); }
    private float fullW() { return panelW() - Ui.dpf(36); }
    /** V10.48：左栏分组导航宽度与间距。 */
    private float navW() { return Math.min(Ui.dpf(176), fullW() * 0.34f); }
    private float navGap() { return Ui.dpf(14); }
    private float navRight() { return fullX() + navW(); }
    /** V10.48：右栏内容区起点/宽度——所有二级页标题与内容都落在这里。 */
    private float cx() { return navRight() + navGap(); }
    private float cw() { return fullX() + fullW() - cx(); }

    /**
     * V10.48：左右分栏后面板统一占满高度——左栏 7 个分组始终有稳定空间，
     * 右栏二级页内容从顶部开始（苹果设置页范式）。
     */
    private float contentHeightForMode() {
        return effH() - basePanelTop();
    }

    /**
     * V10.31：内容少的二级页不只缩短高度，还在最大面板区域内垂直下移，
     * 避免窗口悬空过高、底部留下大片空白；主列表仍从基准顶部铺到底部。
     */
    private float panelTop() {
        float base = basePanelTop();
        float maxH = effH() - base;
        float ch = contentHeightForMode();
        if (ch >= maxH) return base;
        // V10.31：下移到底，但保留 24dp 底部内边距，避免贴死屏幕边缘。
        return Math.max(base, effH() - ch - Ui.dpf(24));
    }

    private float panelBottomForMode() {
        return Math.min(effH(), panelTop() + contentHeightForMode());
    }

    /**
     * V10.29：UHF 式标题栏——左侧橙色返回箭头 + 居中标题 + 下方细分割线。
     * 返回内容区起始 y。
     */
    private float titleBar(Canvas c, String title, Paint tp) {
        float x0 = fullX(), w = fullW(), top = panelTop();
        // 返回箭头（橙色）
        Icons.draw(c, Icons.BACK, x0 + Ui.dpf(11), top + Ui.dpf(24),
                Ui.dpf(15), Ui.ACCENT, 2.2f);
        // 居中标题
        float tw = tp.measureText(title);
        c.drawText(title, x0 + (w - tw) / 2f, top + Ui.dpf(30), tp);
        float lineY = top + Ui.dpf(44);
        c.drawRect(x0, lineY, x0 + w, lineY + Ui.dpf(0.7f), pSep);
        return top + Ui.dpf(58);
    }

    @Override
    protected void onDraw(Canvas c) {
        float W = getWidth();
        c.drawRect(0, 0, W, getHeight(), pDim);
        float H = effH();
        float px = panelX(), pw = panelW();
        panelBottom = panelBottomForMode();
        Ui.rr(c, px, panelTop(), px + pw, panelBottom, Ui.dpf(16), pPanel);
        Ui.rr(c, px, panelTop(), px + pw, panelBottom, Ui.dpf(16), pStroke);
        c.drawRect(px, panelBottom - Ui.dpf(16), px + pw, panelBottom, pPanel);

        // V10.48：左栏分组导航在所有模式（含二级页）统一显示。
        // 标题栏由各 draw 方法自行绘制（二级页标题各异），此处只画左栏；
        // 左栏纵向起点固定为标题栏下方，避免与标题栏重叠。
        float navTop = panelTop() + Ui.dpf(58);
        drawNavColumn(c, navTop);

        if (mode == M_EPG) { drawSources(c, true); return; }
        if (mode == M_PL) { drawSources(c, false); return; }
        if (mode == M_SRC_DETAIL) { drawSourceDetail(c); return; }
        if (mode == M_PL_EDIT) { drawPlEdit(c); return; }
        if (mode == M_UA) { drawUaPage(c); return; }
        if (mode == M_KEYS) { drawKeys(c); return; }
        if (mode == M_ADV) { drawAdv(c); return; }
        if (mode == M_CAT) { drawCatManage(c); return; }
        if (mode == M_FILE) { drawFilePicker(c); return; }
        if (mode == M_SPEED) { drawSpeed(c); return; }
        if (mode == M_SPEED_PICK) { drawSpeedPick(c); return; }

        // 主页标题栏（二级页已在各自 draw 内绘制）
        float contentTop = titleBar(c, "设置", tH1);
        drawMainMenu(c, contentTop);
    }

    /** V10.48：左栏分组导航（含语义图标）；二级页保留显示但焦点恒落右栏。 */
    private void drawNavColumn(Canvas c, float contentTop) {
        int gc = groupCount();
        if (mainGroup < 0) mainGroup = 0;
        if (mainGroup >= gc) mainGroup = gc - 1;

        float nx = fullX(), nr = navRight();
        float ny = contentTop + Ui.dpf(4);
        float rowH = Ui.dpf(40);
        float bottom = Math.min(ny + gc * rowH + Ui.dpf(6), panelBottom - Ui.dpf(16));

        // 两栏之间的竖直细分割线
        c.drawRect(nr + navGap() / 2f, contentTop, nr + navGap() / 2f + Ui.dpf(0.7f),
                panelBottom - Ui.dpf(16), pSep);

        Ui.rr(c, nx, ny, nr, bottom, Ui.dpf(10), pCard);
        for (int g = 0; g < gc; g++) {
            Item h = null;
            for (int i = 0; i < items.size(); i++) {
                Item t = items.get(i);
                if (t.kind == HEADER && t.group == g) { h = t; break; }
            }
            if (h == null) continue;
            float yy = ny + g * rowH;
            if (yy + rowH > bottom + Ui.dpf(2)) break;
            boolean gf = hasFocus() && mode == M_MAIN && mainLeft && g == mainGroup;
            boolean gsel = g == mainGroup;
            if (gf) Ui.rr(c, nx + Ui.dpf(3), yy + Ui.dpf(2), nr - Ui.dpf(3),
                    yy + rowH - Ui.dpf(2), Ui.dpf(8), pRowF);
            else if (gsel) Ui.rr(c, nx + Ui.dpf(3), yy + Ui.dpf(2), nr - Ui.dpf(3),
                    yy + rowH - Ui.dpf(2), Ui.dpf(8), pRow);
            Paint gp = gf ? tRowF : (gsel ? tRow : tSec);
            if (h.icon != 0)
                Icons.draw(c, h.icon, nx + Ui.dpf(15), yy + rowH / 2f, Ui.dpf(13),
                        gf ? 0xFF0A0A0B : (gsel ? Ui.ACCENT : Ui.TEXT2), 1.6f);
            Ui.textLeft(c, Ui.cut(h.title, gp, navW() - Ui.dpf(46)),
                    nx + Ui.dpf(28), yy + rowH / 2f, gp);
            if (g > 0)
                c.drawRect(nx + Ui.dpf(10), yy, nr - Ui.dpf(10), yy + Ui.dpf(0.6f), pSep);
        }
    }

    /** V10.48：主页右栏——当前分组的子菜单（左栏由 drawNavColumn 统一绘制）。 */
    private void drawMainMenu(Canvas c, float contentTop) {
        int gc = groupCount();
        if (mainGroup < 0) mainGroup = 0;
        if (mainGroup >= gc) mainGroup = gc - 1;

        float menuX = cx(), menuW = cw();

        String curTitle = "";
        for (int i = 0; i < items.size(); i++) {
            Item h = items.get(i);
            if (h.kind == HEADER && h.group == mainGroup) { curTitle = h.title; break; }
        }
        float viewTop = contentTop;
        float viewBot = panelBottom - Ui.dpf(12);
        float ry = contentTop + Ui.dpf(4);
        c.drawText(curTitle, menuX + Ui.dpf(2), ry + Ui.dpf(10), tH2);
        ry += Ui.dpf(20);

        List<Integer> groupItems = new ArrayList<Integer>();
        for (int k = 0; k < focusables.size(); k++) {
            int idx = focusables.get(k);
            if (items.get(idx).group == mainGroup) groupItems.add(idx);
        }
        float rh = Ui.dpf(ROW_H);
        float contentBot = ry + groupItems.size() * rh;
        float maxScroll = Math.max(0f, contentBot - viewBot);
        if (mainScroll > maxScroll) mainScroll = maxScroll;
        if (mainScroll < 0) mainScroll = 0;

        int clipSave = c.save();
        c.clipRect(menuX - Ui.dpf(2), viewTop, menuX + menuW + Ui.dpf(2), viewBot);
        if (!groupItems.isEmpty())
            Ui.rr(c, menuX, ry - mainScroll, menuX + menuW, contentBot - mainScroll, Ui.dpf(10), pCard);

        int focusedItem = -1;
        if (focusIdx >= 0 && focusIdx < focusables.size()) focusedItem = focusables.get(focusIdx);

        for (int k = 0; k < groupItems.size(); k++) {
            int i = groupItems.get(k);
            Item it = items.get(i);
            float y = ry + k * rh - mainScroll;
            boolean f = hasFocus() && !mainLeft && i == focusedItem;
            if (f) Ui.rr(c, menuX, y, menuX + menuW, y + rh, Ui.dpf(10), pRowF);
            if (k > 0)
                c.drawRect(menuX + Ui.dpf(12), y, menuX + menuW - Ui.dpf(12), y + Ui.dpf(0.6f), pSep);

            float cy = y + rh / 2f;
            if (it.icon != 0)
                Icons.draw(c, it.icon, menuX + Ui.dpf(16), cy, Ui.dpf(15),
                        f ? 0xFF0A0A0B : Ui.TEXT2, 1.7f);

            float tx = menuX + Ui.dpf(36);
            boolean hasDesc = it.desc != null && it.desc.length() > 0;
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            if (hasDesc) {
                c.drawText(it.title, tx, cy - Ui.dpf(2), tp);
                c.drawText(Ui.cut(it.desc, dp, menuW - Ui.dpf(168)), tx, cy + Ui.dpf(11), dp);
            } else Ui.textLeft(c, it.title, tx, cy, tp);

            float valueRight = menuX + menuW - Ui.dpf(12);
            if (it.kind == TOGGLE) {
                boolean on = toggleOn(it.action);
                float tw = Ui.dpf(30), th = Ui.dpf(17);
                float ty = y + (rh - th) / 2f;
                Ui.rr(c, valueRight - tw, ty, valueRight, ty + th, th / 2f, on ? pTrackOn : pTrack);
                float kr = th / 2f - Ui.dpf(1.5f);
                float kx = on ? valueRight - th / 2f : valueRight - tw + th / 2f;
                c.drawCircle(kx, ty + th / 2f, kr, pKnob);
            } else if (it.kind == VALUE) {
                String v = Ui.cut(valueOf(it), f ? tValF : tVal, Ui.dpf(120));
                Paint vp = f ? tValF : tVal;
                float vw = vp.measureText(v);
                float vRight = it.chevron ? valueRight - Ui.dpf(12) : valueRight;
                Ui.textLeft(c, v, vRight - vw, cy, vp);
                if (it.chevron)
                    Icons.draw(c, Icons.CHEVRON, valueRight - Ui.dpf(2), cy, Ui.dpf(9),
                            f ? 0xFF3A3A3E : 0xFF6E6E73, 1.4f);
            }
            // ACTION 项没有二级菜单，不画 >
        }

        // V10.59/T2：关于项目文本直接显示在「帮助与关于」分组的版本信息下方，
        // 不再用独立二级页。
        if ("帮助与关于".equals(curTitle)) drawAboutInline(c, menuX, ry + groupItems.size() * rh - mainScroll, menuW);
        c.restoreToCount(clipSave);
        drawScrollArrows(c, menuX + menuW, viewTop, viewBot, mainScroll, maxScroll);
    }

    /** V10.59/T2：关于项目文本内嵌到帮助与关于分组底部（卡片 + 灰色说明文字）。 */
    private void drawAboutInline(Canvas c, float x, float top, float w) {
        String[] lines = {
                "CCTV Live · Android TV 直播客户端",
                "作者：wangqifei · 项目：fqw000/CCTV（GitHub）",
                "站点：wangqifei.eu.org · 版本：V" + appVersion(),
                "仅供学习交流，请勿用于商业用途。",
                "直播源与节目数据来自网络，版权归原作者所有。"
        };
        float pad = Ui.dpf(10), lh = Ui.dpf(17);
        float cardTop = top + Ui.dpf(8);
        float cardH = pad * 2 + lh * lines.length;
        Ui.rr(c, x, cardTop, x + w, cardTop + cardH, Ui.dpf(10), pCard);
        for (int i = 0; i < lines.length; i++) {
            Ui.textLeft(c, lines[i], x + pad,
                    cardTop + pad + lh * i + lh * 0.78f, tDesc);
        }
    }

    private boolean toggleOn(int a) {
        switch (a) {
            case A_PREVIEW: return Prefs.preview();
            case A_LOGO: return Prefs.showLogo();
            case A_KEYSOUND: return Prefs.keySound();
            case A_DEBUG: return Prefs.debug();
            case A_COLOR: return Prefs.colorful();
            case A_SPEED_ENABLE: return Prefs.speedCheck();
            case A_HIDE_DEAD: return Prefs.hideDead();
            case A_AUTO_UPDATE: return Prefs.autoUpdate();
            case A_EPG_AUTO: return Prefs.epgAutoUpdate();
            default: return false;
        }
    }

    private static String coreLabel(int core) {
        if (core == Prefs.CORE_MEDIA3) return "Media3+FFmpeg（可截屏）";
        if (core == Prefs.CORE_IJK) return "IJK FFmpeg";
        return "系统 VideoView";
    }

    private String valueOf(Item it) {
        switch (it.action) {
            case A_QUALITY: return Prefs.qualityLabel();
            case A_LINE: return new String[]{"BK 优先·兜底", "仅官网"}[Prefs.lineMode()];
            case A_SOFT: return coreLabel(Prefs.playerCore());
            case A_THIRD_CORE: return coreLabel(Prefs.thirdCore());
            case A_CAT: return "管理";
            case A_EPG_MANAGE: return Sources.currentEpg().name;
            case A_PL_MANAGE: return Sources.currentPlaylist().name;
            // V10.55：右侧直接显示实际 UA 内容（过长由 Ui.cut 统一截断）
            case A_UA: return Sources.globalUa();
            case A_SPEED: return StreamCheck.running() ? "测速中…" : "";
            case A_ADV: return "配置";
            case A_VERSION: return "V" + appVersion();
            default: return it.value;
        }
    }

    /* ==================== EPG / 播放列表管理 ==================== */

    /** V10.29：管理页改为 UHF 单选生效态；点任一源进入详情页操作集。 */
    private void drawSources(Canvas c, boolean epg) {
        float H = getHeight();
        float x0 = cx(), w = cw();
        float y = titleBar(c, epg ? "管理电视指南" : "管理播放列表", tH2);
        int n = sourceCount(epg);

        // 底部操作按钮（独立卡片行）：添加 / 本地导入（仅播放列表）/ 更新所有 / 清除缓存（仅EPG）
        String[] btnLabels;
        int[] btnIcons;
        if (epg) {
            // V10.55：更新所有EPG 下方增加「清除EPG缓存」按钮，只清 EPG 缓存
            btnLabels = new String[]{"添加 EPG 源", "更新所有EPG", "清除EPG缓存"};
            btnIcons = new int[]{Icons.PLUS, Icons.REFRESH, Icons.STORAGE};
        } else {
            btnLabels = new String[]{"添加播放列表", "从本地文件导入播放列表", "更新所有播放列表"};
            btnIcons = new int[]{Icons.PLUS, Icons.FOLDER, Icons.REFRESH};
        }

        // V10.55：整体滚动容器——源行与底部按钮保持正常尺寸，一起滚动。
        // 内容顶部基准 = titleBar 返回 y；可视区 = [y, panelBottom-内边距]。
        float viewTop = y;
        float viewBot = panelBottom - Ui.dpf(12);
        float rowH = Ui.dpf(SRC_ROW_H), btnH = Ui.dpf(SRC_BTN_H), btnGap = Ui.dpf(SRC_BTN_GAP);
        // 内容自然坐标（向下累加），绘制时统一减 srcScroll
        float cardTopBase = y + Ui.dpf(28);          // 第 0 个源行的顶部（未减滚动）
        srcEnsureVisible(cardTopBase, viewTop, viewBot);

        float secY = y + Ui.dpf(10) - srcScroll;      // 分组标题
        float cardTop = cardTopBase - srcScroll;      // 源卡片顶
        float cardBot = cardTop + n * rowH;

        c.save();
        c.clipRect(x0 - Ui.dpf(2), viewTop, x0 + w + Ui.dpf(2), viewBot);

        c.drawText(epg ? "我的 EPG 源" : "我的播放列表", x0 + Ui.dpf(2), secY + Ui.dpf(12), tSec);
        Ui.rr(c, x0, cardTop, x0 + w, cardBot, Ui.dpf(10), pCard);

        for (int i = 0; i < n; i++) {
            float ry = cardTop + i * rowH;
            boolean f = hasFocus() && sel == i;
            if (f) Ui.rr(c, x0, ry, x0 + w, ry + rowH, Ui.dpf(10), pRowF);
            if (i > 0)
                c.drawRect(x0 + Ui.dpf(12), ry, x0 + w - Ui.dpf(12), ry + Ui.dpf(0.6f), pSep);

            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            float cy = ry + rowH / 2f;
            Icons.draw(c, epg ? Icons.EPG : Icons.LIST, x0 + Ui.dpf(22), cy,
                    Ui.dpf(15), f ? 0xFF0A0A0B : Ui.TEXT2, 1.7f);
            float tx = x0 + Ui.dpf(44);
            c.drawText(sourceName(epg, i), tx, cy - Ui.dpf(2), tp);
            String su = sourceUrl(epg, i);
            c.drawText(Ui.cut(su, dp, w - Ui.dpf(200)), tx, cy + Ui.dpf(11), dp);

            // V10.54：外部源在 URL 行右侧显示「上次更新 MM-dd HH:mm」，内置源不显示
            String up = lastUpdateText(epg ? "ep" : "pl", su);
            if (up != null) {
                String label = "更新 " + up;
                float uw = dp.measureText(label);
                float ux = x0 + w - Ui.dpf(38) - uw;
                if (ux > tx + Ui.dpf(60)) c.drawText(label, ux, cy + Ui.dpf(11), dp);
            }

            // 右侧单选生效态：生效=橙色实心圆点，其它=空心
            float rr = x0 + w - Ui.dpf(24);
            if (isActive(epg, i)) {
                c.drawCircle(rr, ry + rowH / 2f, Ui.dpf(8), f ? pTrack : pAccent);
                c.drawCircle(rr, ry + rowH / 2f, Ui.dpf(8), Ui.stroke(0xFFFFFFFF, Ui.dpf(1.6f)));
                c.drawCircle(rr, ry + rowH / 2f, Ui.dpf(3.4f), f ? pAccent : Ui.fill(0xFF0A0A0B));
            } else {
                c.drawCircle(rr, ry + rowH / 2f, Ui.dpf(8), Ui.stroke(f ? 0xFF3A3A3E : 0xFF6E6E73, Ui.dpf(1.6f)));
            }
        }

        // 底部操作按钮：紧随源列表，一起滚动
        float btnY = cardBot + Ui.dpf(12);
        for (int k = 0; k < btnLabels.length; k++) {
            boolean bf = hasFocus() && sel == n + k;
            Ui.rr(c, x0, btnY, x0 + w, btnY + btnH, Ui.dpf(10), bf ? pRowF : pCard);
            Icons.draw(c, btnIcons[k], x0 + Ui.dpf(22), btnY + btnH / 2f, Ui.dpf(15),
                    bf ? 0xFF0A0A0B : Ui.ACCENT, 2f);
            Ui.textLeft(c, btnLabels[k], x0 + Ui.dpf(44), btnY + btnH / 2f,
                    bf ? tRowF : tRow);
            btnY += btnH + btnGap;
        }
        c.restore();

        // V10.55：可滚方向显示橙色小箭头（源管理页内容超高时）
        float srcTotal = (btnY - btnGap) - (y + Ui.dpf(10));
        float srcMax = Math.max(0f, srcTotal - (viewBot - viewTop));
        drawScrollArrows(c, x0 + w, viewTop, viewBot, srcScroll, srcMax);
    }

    /** V10.29：源详情页——UHF 式操作列表（生效/编辑/刷新或管理/删除）。 */
    private void drawSourceDetail(Canvas c) {
        float x0 = cx(), w = cw();
        String name = sourceName(detailEpg, detailIndex);
        float y = titleBar(c, name, tH2);

        // V10.31：官方源不展示“删除”操作，避免误导用户。
        // V10.57：EPG 详情页「自动更新」；V10.59：播放列表详情页同样加「自动更新」+「重新拉取播放列表」。
        int n = detailActionCount();
        int[] icons = new int[n];
        String[] labels = new String[n];
        icons[0] = Icons.CHECKCIRCLE;
        labels[0] = "生效";
        icons[1] = Icons.DOC;
        labels[1] = "编辑详细信息";
        icons[2] = detailEpg ? Icons.REFRESH : Icons.EPG;
        labels[2] = detailEpg ? "重新拉取节目单" : "管理 EPG";
        int autoIdx = 3;   // EPG / 播放列表详情页「自动更新」开关所在行（统一第 4 行）
        int delIdx = -1, refetchIdx = -1;
        icons[3] = Icons.CLOCK;
        labels[3] = "自动更新";
        if (detailEpg) {
            if (n > 4) { delIdx = 4; icons[4] = Icons.TRASH; labels[4] = "删除"; }
        } else {
            if (n > 4) { refetchIdx = 4; icons[4] = Icons.REFRESH; labels[4] = "重新拉取播放列表"; }
            if (n > 5) { delIdx = 5; icons[5] = Icons.TRASH; labels[5] = "删除"; }
        }

        c.drawText("设置", x0 + Ui.dpf(2), y + Ui.dpf(12), tSec);
        float cardTop = y + Ui.dpf(18);
        float rowH = Ui.dpf(48);
        Ui.rr(c, x0, cardTop, x0 + w, cardTop + labels.length * rowH, Ui.dpf(10), pCard);
        for (int i = 0; i < labels.length; i++) {
            float ry = cardTop + i * rowH;
            boolean f = hasFocus() && sel == i;
            if (f) Ui.rr(c, x0, ry, x0 + w, ry + rowH, Ui.dpf(10), pRowF);
            if (i > 0)
                c.drawRect(x0 + Ui.dpf(12), ry, x0 + w - Ui.dpf(12), ry + Ui.dpf(0.6f), pSep);
            Icons.draw(c, icons[i], x0 + Ui.dpf(22), ry + rowH / 2f, Ui.dpf(15),
                    f ? 0xFF0A0A0B : (i == delIdx ? 0xFFFF5A4D : Ui.TEXT2), 1.7f);
            Paint tp = f ? tRowF : tRow;
            Ui.textLeft(c, labels[i], x0 + Ui.dpf(44), ry + rowH / 2f, tp);
            // V10.44：仅「编辑详细信息」「管理 EPG」有下一级页面，其余即时操作不画 >
            boolean hasSub = i == 1 || (i == 2 && !detailEpg);
            if (hasSub) {
                Icons.draw(c, Icons.CHEVRON, x0 + w - Ui.dpf(18), ry + rowH / 2f, Ui.dpf(9),
                        f ? 0xFF3A3A3E : 0xFF6E6E73, 1.4f);
            }
            // V10.57/59：详情页「自动更新」行右侧画开关（EPG 与播放列表共用）
            if (i == autoIdx) {
                boolean on = false;
                if (detailEpg) {
                    on = detailIndex >= 0 && detailIndex < Sources.epgSources().size()
                            && Sources.epgSources().get(detailIndex).autoUpdate;
                } else {
                    List<Sources.Playlist> pls = Sources.playlists();
                    on = detailIndex >= 0 && detailIndex < pls.size() && pls.get(detailIndex).autoUpdate;
                }
                float tw = Ui.dpf(30), th = Ui.dpf(17);
                float ty = ry + (rowH - th) / 2f;
                float valueRight = x0 + w - Ui.dpf(12);
                Ui.rr(c, valueRight - tw, ty, valueRight, ty + th, th / 2f, on ? pTrackOn : pTrack);
                float kr = th / 2f - Ui.dpf(1.5f);
                float kx = on ? valueRight - th / 2f : valueRight - tw + th / 2f;
                c.drawCircle(kx, ty + th / 2f, kr, pKnob);
            }
        }
    }

    private int sourceCount(boolean epg) {
        return epg ? Sources.epgSources().size() : Sources.playlists().size();
    }
    private String sourceName(boolean epg, int i) {
        return epg ? Sources.epgSources().get(i).name : Sources.playlists().get(i).name;
    }
    private String sourceUrl(boolean epg, int i) {
        return epg ? Sources.epgSources().get(i).url : Sources.playlists().get(i).url;
    }
    private boolean isActive(boolean epg, int i) {
        if (epg) return Sources.epgSel() == i;
        return Sources.plSel() == i;
    }

    /** V10.31：官方电视指南与内置官方频道不可删除；其它内置预设仍允许管理。 */
    private boolean lockedSource(boolean epg, int i) {
        if (i < 0) return false;
        String u = sourceUrl(epg, i);
        if (!epg) return u != null && u.startsWith("builtin://official");
        String n = sourceName(epg, i);
        return (n != null && n.indexOf("官方") >= 0)
                || (u != null && u.indexOf("api.cntv.cn") >= 0);
    }

    /** V10.31：详情页操作数量；锁定源不提供“删除”。V10.59：播放列表详情页多「自动更新」+「重新拉取」。 */
    private int detailActionCount() {
        if (detailEpg) return lockedSource(true, detailIndex) ? 4 : 5;
        // 播放列表：生效/编辑/管理EPG/自动更新（非锁定再加重新拉取、删除）
        return lockedSource(false, detailIndex) ? 4 : 6;
    }

    /** V10.59：播放列表设置页行索引——0..4 字段，5 分组与频道管理（无滚动需求时共 6 行）。 */
    private static final int PL_EDIT_FIELDS = 5, PL_ROW_CAT = 5, PL_EDIT_ROWS = 6;
    private float plEditScroll = 0;   // V10.59：播放列表设置页滚动偏移

    private void drawPlEdit(Canvas c) {
        float H = getHeight();
        float x0 = cx(), w = cw();
        Sources.Playlist p = Sources.playlists().get(editingIndex);
        float y0 = titleBar(c, "播放列表设置", tH2);
        String[] labels = {"名称", "URL", "User-Agent", "Referer", "自定义 Header"};
        String[] vals = {p.name, p.url, p.ua, p.referer, p.headers};

        float rowH = Ui.dpf(48);
        float viewTop = y0, viewBot = panelBottom - Ui.dpf(12);
        // V10.59：焦点行走入可视区
        float cardTopBase = y0 + Ui.dpf(18);
        float itemTop = cardTopBase + sel * rowH;
        plEditScroll = scrollIntoView(plEditScroll, itemTop, rowH, viewTop, viewBot);
        if (sel == 0) plEditScroll = 0;

        c.save();
        c.clipRect(x0 - Ui.dpf(2), viewTop, x0 + w + Ui.dpf(2), viewBot);
        c.drawText("详细信息", x0 + Ui.dpf(2), y0 + Ui.dpf(12) - plEditScroll, tSec);
        float cardTop = cardTopBase - plEditScroll;
        Ui.rr(c, x0, cardTop, x0 + w, cardTop + PL_EDIT_ROWS * rowH, Ui.dpf(10), pCard);
        for (int i = 0; i < PL_EDIT_FIELDS; i++) {
            float y = cardTop + i * rowH;
            boolean f = hasFocus() && sel == i;
            if (f) Ui.rr(c, x0, y, x0 + w, y + rowH, Ui.dpf(10), pRowF);
            if (i > 0) c.drawRect(x0 + Ui.dpf(12), y, x0 + w - Ui.dpf(12), y + Ui.dpf(0.6f), pSep);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            String v = vals[i] == null || vals[i].length() == 0 ? "（未设置）" : vals[i];
            c.drawText(labels[i], x0 + Ui.dpf(16), y + Ui.dpf(18), tp);
            c.drawText(Ui.cut(v, dp, w - Ui.dpf(160)), x0 + Ui.dpf(16), y + Ui.dpf(37), dp);
        }

        // V10.58/T7：分组与频道管理（作用于正在编辑的列表）
        drawPlEditActionRow(c, x0, w, cardTop + PL_ROW_CAT * rowH, rowH,
                "分组与频道管理", PL_ROW_CAT, Icons.SLIDERS, -1);
        c.restore();
        // V10.59：可滚方向橙色小箭头
        float cardBot = cardTop + PL_EDIT_ROWS * rowH;
        float maxScroll = Math.max(0f, (cardBot + Ui.dpf(4)) - viewBot);
        drawScrollArrows(c, x0 + w, viewTop, viewBot, plEditScroll, maxScroll + plEditScroll);
    }

    /** toggleState: 1=开 0=关 -1=非开关行（画 chevron）。 */
    private void drawPlEditActionRow(Canvas c, float x0, float w, float y, float rowH,
                                     String label, int row, int icon, int toggleState) {
        boolean f = hasFocus() && sel == row;
        if (f) Ui.rr(c, x0, y, x0 + w, y + rowH, Ui.dpf(10), pRowF);
        c.drawRect(x0 + Ui.dpf(12), y, x0 + w - Ui.dpf(12), y + Ui.dpf(0.6f), pSep);
        Paint tp = f ? tRowF : tRow;
        Ui.textLeft(c, label, x0 + Ui.dpf(16), y + rowH / 2f, tp);
        if (toggleState >= 0) {
            boolean on = toggleState == 1;
            float tw = Ui.dpf(30), th = Ui.dpf(17);
            float ty = y + (rowH - th) / 2f;
            float valueRight = x0 + w - Ui.dpf(12);
            Ui.rr(c, valueRight - tw, ty, valueRight, ty + th, th / 2f, on ? pTrackOn : pTrack);
            float kr = th / 2f - Ui.dpf(1.5f);
            float kx = on ? valueRight - th / 2f : valueRight - tw + th / 2f;
            c.drawCircle(kx, ty + th / 2f, kr, pKnob);
        } else {
            Icons.draw(c, Icons.CHEVRON, x0 + w - Ui.dpf(18), y + rowH / 2f, Ui.dpf(9),
                    f ? 0xFF3A3A3E : 0xFF6E6E73, 1.4f);
        }
    }

    /** V10.58/T7：对「正在编辑的列表」做分组与频道管理——临时把该列表切为生效，进入管理页，返回后恢复原生效列表。 */
    private void openCatManageForEditing() {
        catManageRestorePl = Sources.plSel();
        if (catManageRestorePl != editingIndex) {
            Sources.setActiveOnly(editingIndex);
            act.applyPlaylistChange();
        }
        catScroll = 0;
        sel = 0;
        mode = M_CAT;
    }

    /** 从分组管理返回：若是编辑页进入的，恢复原生效列表并回到编辑页。 */
    private void leaveCatManage() {
        if (catManageRestorePl >= 0) {
            if (catManageRestorePl != Sources.plSel()) {
                Sources.setActiveOnly(catManageRestorePl);
                act.applyPlaylistChange();
            }
            catManageRestorePl = -1;
            sel = PL_ROW_CAT;
            mode = M_PL_EDIT;
        } else {
            mode = M_MAIN;
            build();
        }
    }

    /** V10.31：User Agent 页内输入——输入框即卡片，下方“确定 / 恢复默认”。 */
    private void drawUaPage(Canvas c) {
        float x0 = cx(), w = cw();
        float y0 = titleBar(c, "全局 User Agent", tH2);

        // V10.44：文案更明确，且输入框由 Canvas 卡片统一画一个框（避免内外双边框）
        c.drawText("输入UserAgent", x0 + Ui.dpf(2), y0 + Ui.dpf(12), tSec);
        float cardTop = y0 + Ui.dpf(18), cardH = Ui.dpf(84);
        Ui.rr(c, x0, cardTop, x0 + w, cardTop + cardH, Ui.dpf(10), pCard);
        if (sel == 0) Ui.rr(c, x0, cardTop, x0 + w, cardTop + cardH, Ui.dpf(10), pFocusRing);
        // 原生 EditText 覆盖在卡片内，负责实际输入（本身无边框/背景）。
        act.layoutUaInline(x0, cardTop + Ui.dpf(6), w, cardH - Ui.dpf(12));

        // V10.44：两个按钮缩小宽度并整体居中，不占满整行
        float by = cardTop + cardH + Ui.dpf(14);
        float gap = Ui.dpf(14), bw = Ui.dpf(132), bh = Ui.dpf(40);
        float startX = x0 + (w - (bw * 2 + gap)) / 2f;
        String[] labels = {"确定", "恢复默认"};
        for (int i = 0; i < labels.length; i++) {
            float bx = startX + i * (bw + gap);
            boolean f = sel == i + 1;
            Ui.rr(c, bx, by, bx + bw, by + bh, Ui.dpf(10), f ? pAccent : pCard);
            Ui.textCenter(c, labels[i], bx + bw / 2f, by + bh / 2f, f ? tRowF : tRow);
        }
    }

    /** V10.31：UA 页内输入的焦点/确认键处理；文本键由 MainActivity 交给 EditText。 */
    boolean handleUaInlineKey(int keyCode, KeyEvent e) {
        if (mode != M_UA) return false;
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                // V10.44：输入状态先退回按钮焦点，再按一次才返回上级页面
                if (sel == 0) {
                    sel = 1;
                    applyUaInlineFocus();
                    return true;
                }
                act.hideUaInline();
                mode = M_MAIN;
                build();
                sel = 0;
                invalidate();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (sel > 0) sel--;
                applyUaInlineFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (sel < 2) sel++;
                applyUaInlineFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                // 输入框内交给 EditText 移动光标；按钮间左右切换。
                if (sel == 0) return false;
                sel = (sel == 1) ? 2 : 1;
                applyUaInlineFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (sel == 0) {
                    // 在当前值上按确定才弹软键盘；平时方向键可直达下方按钮。
                    act.focusUaInline(true, true);
                } else if (sel == 1) {
                    Sources.globalUa(act.uaInlineText());
                    toast("已保存 User Agent");
                    invalidate();
                } else {
                    // V10.44：恢复默认不清空输入框，改为填入并显示 VLC 默认 UA
                    Sources.globalUa("");
                    act.setUaInlineText(Sources.DEFAULT_UA);
                    toast("已恢复默认 User Agent");
                    invalidate();
                }
                return true;
            default:
                return false;
        }
    }

    private void applyUaInlineFocus() {
        act.focusUaInline(sel == 0);
        invalidate();
    }

    /** V10.28：文本详情页；showReset=true 时提供「恢复默认」可焦点按钮（全局 UA）。 */
    private void drawTextPage(Canvas c, String title, String value, boolean showReset) {
        float x0 = cx(), w = cw();
        float y0 = titleBar(c, title, tH2);

        c.drawText("当前值", x0 + Ui.dpf(2), y0 + Ui.dpf(12), tSec);
        float cardTop = y0 + Ui.dpf(18);
        Ui.rr(c, x0, cardTop, x0 + w, cardTop + Ui.dpf(84), Ui.dpf(10), pCard);
        String[] lines = Ui.wrap(value, tBody, w - Ui.dpf(28), 3);
        for (int i = 0; i < lines.length; i++)
            c.drawText(lines[i], x0 + Ui.dpf(16), cardTop + Ui.dpf(26) + i * Ui.lineHeight(tBody), tBody);

        if (showReset) {
            boolean on = hasFocus() && sel == 1;
            float by = cardTop + Ui.dpf(96);
            Ui.rr(c, x0, by, x0 + Ui.dpf(180), by + Ui.dpf(44), Ui.dpf(10), on ? pRowF : pCard);
            Icons.draw(c, Icons.REFRESH, x0 + Ui.dpf(24), by + Ui.dpf(22), Ui.dpf(14),
                    on ? 0xFF0A0A0B : Ui.TEXT2, 1.7f);
            Ui.textLeft(c, "恢复默认", x0 + Ui.dpf(44), by + Ui.dpf(22), on ? tRowF : tRow);
        }
    }

    /** V10.50：频道测速页——选列表 / 开始 / 进度 / 结果统计。结果由 StreamCheck 轮询刷新。 */
    private void drawSpeed(Canvas c) {
        float x0 = cx(), w = cw(), top = panelTop();
        float y = titleBar(c, "频道测速", tH2);

        List<Sources.Playlist> pls = Sources.playlists();
        if (speedListIdx < 0) speedListIdx = 0;
        if (speedListIdx >= pls.size()) speedListIdx = pls.size() - 1;

        // ---- 播放列表选择行：右侧统一 >，点击进入列表选择页（V10.58/T6）----
        float rowH = Ui.dpf(50);
        float cy = y + Ui.dpf(10);
        boolean listFocus = hasFocus() && speedFocus == 0;
        Ui.rr(c, x0, cy, x0 + w, cy + rowH, Ui.dpf(10), listFocus ? pRowF : pCard);
        if (listFocus) Ui.rr(c, x0 - Ui.dpf(2), cy - Ui.dpf(2),
                x0 + w + Ui.dpf(2), cy + rowH + Ui.dpf(2), Ui.dpf(11), pRing);
        Paint lp = listFocus ? tRowF : tRow;
        Ui.textLeft(c, "播放列表", x0 + Ui.dpf(16), cy + rowH / 2f, lp);
        Sources.Playlist cur = pls.isEmpty() ? null : pls.get(speedListIdx);
        String lname = cur == null ? "（无）" : cur.name;
        Ui.textLeft(c, Ui.cut(lname, lp, w - Ui.dpf(110)), x0 + w - Ui.dpf(36)
                - lp.measureText(Ui.cut(lname, lp, w - Ui.dpf(110))), cy + rowH / 2f, lp);
        Icons.draw(c, Icons.CHEVRON, x0 + w - Ui.dpf(20), cy + rowH / 2f, Ui.dpf(9),
                listFocus ? 0xFF3A3A3E : Ui.TEXT3, 1.6f);
        cy += rowH + Ui.dpf(14);

        // ---- 开始/停止测速按钮：缩短不占整行，焦点用统一橙色按钮样式（V10.58/T6）----
        boolean btnFocus = hasFocus() && speedFocus == 1;
        boolean running = StreamCheck.running();
        float btnH = Ui.dpf(44);
        float btnW = Ui.dpf(200);
        float btnX = x0 + (w - btnW) / 2f;
        Ui.rr(c, btnX, cy, btnX + btnW, cy + btnH, Ui.dpf(10),
                btnFocus ? pAccent : pCard);
        String btnText = running
                ? "停止测速（" + StreamCheck.progressDone() + "/" + StreamCheck.progressTotal() + "）"
                : "开始测速";
        Ui.textCenter(c, btnText, btnX + btnW / 2f, cy + btnH / 2f,
                btnFocus ? tRowF : tRow);
        cy += btnH + Ui.dpf(18);

        // ---- 进度 / 结果 ----
        String tag = StreamCheck.listTag(cur == null ? null : cur.url);
        long last = StreamCheck.lastCheckAt(tag);
        int total = StreamCheck.progressTotal();
        int done = StreamCheck.progressDone();
        int alive = StreamCheck.progressAlive();
        int dead = StreamCheck.progressDead();

        c.drawText("测速结果", x0 + Ui.dpf(2), cy + Ui.dpf(10), tSec);
        cy += Ui.dpf(22);
        float cardH = Ui.dpf(100);
        Ui.rr(c, x0, cy, x0 + w, cy + cardH, Ui.dpf(10), pCard);

        // V10.58/T6 结果区重排：
        // 第1行「已检测 X/Y 路」+ 时间；第2行进度条（完成后不隐藏）；第3行 可用/失效 居中。
        int a = 0, d = 0, n = 0, shownTotal = total;
        if (running && total > 0) {
            a = alive; d = dead; n = done; shownTotal = total;
        } else if (last > 0) {
            List<Channels.Ch> chans = PlaylistRepo.channelsOf(cur);
            for (int i = 0; i < chans.size(); i++) {
                StreamCheck.Result r = StreamCheck.resultOf(chans.get(i).key);
                if (r == null || r.status == StreamCheck.NONE) continue;
                n++;
                if (r.status == StreamCheck.ALIVE) a++; else d++;
            }
            shownTotal = n;
        }

        if ((running && total > 0) || last > 0) {
            // 第1行：已检测 X/Y 路 + 检测时间（并入其后，取消原第4行）
            String line1 = "已检测 " + n + "/" + shownTotal + " 路";
            if (last > 0) line1 += "  ·  " + timeText(last);
            Ui.textLeft(c, line1, x0 + Ui.dpf(16), cy + Ui.dpf(20), tBody);

            // 第2行：进度条（测速完成后继续显示）
            float pct = shownTotal > 0 ? (float) n / shownTotal : 0f;
            float barY = cy + Ui.dpf(38);
            Ui.rr(c, x0 + Ui.dpf(16), barY, x0 + w - Ui.dpf(16), barY + Ui.dpf(7),
                    Ui.dpf(3.5f), pTrack);
            if (pct > 0) Ui.rr(c, x0 + Ui.dpf(16), barY,
                    x0 + Ui.dpf(16) + (w - Ui.dpf(32)) * pct, barY + Ui.dpf(7),
                    Ui.dpf(3.5f), pTrackOn);

            // 第3行：可用 / 失效 水平居中（各占半区居中）
            Paint pAlive = Ui.text(13f, 0xFF5AD67D, true);
            Paint pDead = Ui.text(13f, 0xFFFF8A70, true);
            String sAlive = "可用 " + a, sDead = "失效 " + d;
            Ui.textCenter(c, sAlive, x0 + w / 4f, cy + Ui.dpf(70), pAlive);
            Ui.textCenter(c, sDead, x0 + w * 3f / 4f, cy + Ui.dpf(70), pDead);
        } else {
            Ui.textCenter(c, "尚未测速，点击「开始测速」", x0 + w / 2f,
                    cy + cardH / 2f, tDesc);
        }
    }

    /** V10.58/T6：测速页播放列表选择——复用「我的播放列表」列表样式，展示所有列表单选。 */
    private void drawSpeedPick(Canvas c) {
        float x0 = cx(), w = cw();
        float y = titleBar(c, "选择播放列表", tH2);
        List<Sources.Playlist> pls = Sources.playlists();
        int n = pls.size();
        if (speedPickSel < 0) speedPickSel = 0;
        if (speedPickSel >= n) speedPickSel = Math.max(0, n - 1);

        c.drawText("选择要测速的播放列表", x0 + Ui.dpf(2), y + Ui.dpf(12), tSec);
        float cardTop = y + Ui.dpf(18), rowH = Ui.dpf(50);
        Ui.rr(c, x0, cardTop, x0 + w, cardTop + Math.max(1, n) * rowH, Ui.dpf(10), pCard);
        for (int i = 0; i < n; i++) {
            float ry = cardTop + i * rowH;
            boolean f = hasFocus() && speedPickSel == i;
            if (f) Ui.rr(c, x0, ry, x0 + w, ry + rowH, Ui.dpf(10), pRowF);
            if (i > 0) c.drawRect(x0 + Ui.dpf(12), ry, x0 + w - Ui.dpf(12), ry + Ui.dpf(0.6f), pSep);
            Paint tp = f ? tRowF : tRow;
            Ui.textLeft(c, Ui.cut(pls.get(i).name, tp, w - Ui.dpf(80)),
                    x0 + Ui.dpf(16), ry + rowH / 2f, tp);
            // 当前测速选中项：右侧橙色实心圆点
            if (i == speedListIdx) {
                float rr = x0 + w - Ui.dpf(24);
                c.drawCircle(rr, ry + rowH / 2f, Ui.dpf(7), f ? pAccent : pAccent);
            }
        }
        if (n == 0) Ui.textCenter(c, "暂无播放列表", x0 + w / 2f, cardTop + rowH / 2f, tDesc);
    }

    private String timeText(long millis) {
        if (millis <= 0) return "—";
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                "MM-dd HH:mm", java.util.Locale.US);
        return f.format(new java.util.Date(millis));
    }

    /** V10.50：从测速页选中列表启动测速；完成弹窗由回调处理（退出页面也继续）。 */
    private void startSpeedFromPage() {
        List<Sources.Playlist> pls = Sources.playlists();
        if (speedListIdx < 0 || speedListIdx >= pls.size()) return;
        Sources.Playlist p = pls.get(speedListIdx);
        List<Channels.Ch> chans;
        String headerSpec;
        if (Sources.plSel() == speedListIdx) {
            // 当前生效列表：直接用活动表 + 已注入的 header
            chans = Channels.ALL;
            headerSpec = null;   // 由 StreamCheck 按 key 取 PlaylistRepo.headersOf
        } else {
            chans = PlaylistRepo.channelsOf(p);
            headerSpec = PlaylistRepo.headersOf(p);
        }
        final Sources.Playlist fp = p;
        String tag = StreamCheck.listTag(p.url);
        StreamCheck.check(chans, tag, false, headerSpec, null,
                new StreamCheck.DoneCb() {
                    public void onDone(int alive, int dead, int total) {
                        String msg = "测速完成 · " + fp.name + "：可用 " + alive
                                + " / 失效 " + dead + (total == 0 ? "（无可测频道）" : "");
                        toast(msg);
                        if (Prefs.hideDead()) act.reapplyChannelTable();
                        invalidate();
                    }
                });
        toast("开始测速 · " + p.name);
    }

    private void drawAdv(Canvas c) {
        float H = getHeight();
        float x0 = cx(), w = cw();
        float y0 = titleBar(c, "TMDB / 代理", tH2);
        String[] labels = {"TMDB API Key", "TMDB 代理地址", "raw 代理地址"};
        String[] vals = {Prefs.tmdbKey(), Prefs.tmdbProxy(), Prefs.rawProxy()};

        c.drawText("占位配置", x0 + Ui.dpf(2), y0 + Ui.dpf(12), tSec);
        float cardTop = y0 + Ui.dpf(18), rowH = Ui.dpf(48);
        Ui.rr(c, x0, cardTop, x0 + w, cardTop + labels.length * rowH, Ui.dpf(10), pCard);
        for (int i = 0; i < labels.length; i++) {
            float y = cardTop + i * rowH;
            boolean f = hasFocus() && sel == i;
            if (f) Ui.rr(c, x0, y, x0 + w, y + rowH, Ui.dpf(10), pRowF);
            if (i > 0) c.drawRect(x0 + Ui.dpf(12), y, x0 + w - Ui.dpf(12), y + Ui.dpf(0.6f), pSep);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            String v = vals[i] == null || vals[i].length() == 0 ? "（未设置）" : vals[i];
            c.drawText(labels[i], x0 + Ui.dpf(16), y + Ui.dpf(18), tp);
            c.drawText(Ui.cut(v, dp, w - Ui.dpf(160)), x0 + Ui.dpf(16), y + Ui.dpf(37), dp);
        }
        // V10.55：raw 代理提示已移到「raw 代理地址」编辑弹窗的输入框上方，此处不再显示
    }

    /* ==================== V10.43 分组与频道管理 ==================== */

    private int countOfCat(String cat) {
        int n = 0;
        for (int i = 0; i < Channels.ALL.size(); i++) {
            if (cat.equals(Channels.ALL.get(i).cat)) n++;
        }
        return n;
    }

    /**
     * 分组管理页：
     *  - 内容少时 HUD 高度贴合内容并整体下移到底（保底 24dp 底部内边距）
     *  - 分组多超过上限高度时保持上限高度，列表内部滚动，底部按钮固定
     *  - 底部居中「恢复默认」按钮；页面不显示任何按键说明
     */
    private void drawCatManage(Canvas c) {
        float x0 = cx(), w = cw();
        float y0 = titleBar(c, catMoveMode ? "移动分组" : "分组与频道管理", tH2);
        List<String> groups = catMoveMode ? catMoveList : Channels.ALL_GROUPS;
        int n = groups.size();
        boolean focusBtn = hasFocus() && sel >= n;

        c.drawText("分组", x0 + Ui.dpf(2), y0 + Ui.dpf(12), tSec);
        float listTop = y0 + Ui.dpf(18);
        float rowH = Ui.dpf(CAT_ROW_H);
        float btnBottom = panelBottom - Ui.dpf(CAT_BTN_PAD);
        float btnTop = btnBottom - Ui.dpf(CAT_BTN_H);
        float listBottom = btnTop - Ui.dpf(12);
        float viewH = Math.max(rowH, listBottom - listTop);
        int vis = Math.max(1, (int) Math.floor(viewH / rowH));
        int rows = Math.max(1, n);

        if (sel >= 0 && sel < n) {
            if (sel < catScroll) catScroll = sel;
            if (sel >= catScroll + vis) catScroll = sel - vis + 1;
        }
        int maxScroll = Math.max(0, rows - vis);
        if (catScroll > maxScroll) catScroll = maxScroll;
        if (catScroll < 0) catScroll = 0;

        float cardBottom = rows <= vis ? listTop + rows * rowH : listBottom;
        Ui.rr(c, x0, listTop, x0 + w, cardBottom, Ui.dpf(10), pCard);

        if (n == 0) {
            Ui.textCenter(c, "暂无分组", x0 + w / 2f, listTop + rowH / 2f, tBody);
        }
        c.save();
        c.clipRect(x0, listTop, x0 + w, listBottom);
        for (int i = catScroll; i < Math.min(n, catScroll + vis); i++) {
            float y = listTop + (i - catScroll) * rowH;
            boolean f = hasFocus() && sel == i;
            String nm = groups.get(i);
            boolean hide = ChannelEdit.catHidden(nm);
            if (f) {
                Ui.rr(c, x0, y, x0 + w, y + rowH, Ui.dpf(10),
                        catMoveMode ? pAccent : pRowF);
            }
            if (i > 0) c.drawRect(x0 + Ui.dpf(12), y, x0 + w - Ui.dpf(12), y + Ui.dpf(0.6f), pSep);
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            String label = nm;
            if (catMoveMode && f) label = "‹ " + nm + " ›";
            Ui.textLeft(c, Ui.cut(label, tp, w - Ui.dpf(110)), x0 + Ui.dpf(16),
                    y + rowH / 2f, tp);
            String cnt = hide ? "已隐藏" : countOfCat(nm) + " 路";
            Ui.textLeft(c, cnt, x0 + w - Ui.dpf(20) - dp.measureText(cnt),
                    y + rowH / 2f, dp);
        }
        c.restore();

        // 底部居中「恢复默认」按钮
        float bw = Ui.dpf(200), bx = x0 + (w - bw) / 2f;
        Ui.rr(c, bx, btnTop, bx + bw, btnBottom, Ui.dpf(10), focusBtn ? pAccent : pCard);
        Ui.textCenter(c, "恢复默认", bx + bw / 2f, (btnTop + btnBottom) / 2f,
                focusBtn ? tRowF : tRow);
    }

    private void startCatMove() {
        if (sel < 0 || sel >= Channels.ALL_GROUPS.size()) return;
        catMoveList = new ArrayList<String>(Channels.ALL_GROUPS);
        catMoveMode = true;
    }

    private void toggleCatHide(String display) {
        boolean hide = ChannelEdit.catHidden(display);
        if (!hide) {
            int visible = 0;
            for (int i = 0; i < Channels.ALL_GROUPS.size(); i++) {
                if (!ChannelEdit.catHidden(Channels.ALL_GROUPS.get(i))) visible++;
            }
            if (visible <= 1) { toast("至少保留一个可见分组"); return; }
        }
        ChannelEdit.setCatHidden(display, !hide);
        act.reloadChannelsFromCache();
        int n = Channels.ALL_GROUPS.size();
        if (sel > n) sel = n;
        invalidate();
    }

    private void renameCat(final String display) {
        act.promptInput("分组改名", display, "text", new InputScreen.Cb() {
            public void onDone(String v) {
                String to = v == null ? "" : v.trim();
                if (to.length() == 0) return;
                if (Channels.CAT_ALL.equals(to) || Channels.CAT_FAV.equals(to)) {
                    toast("该名称为系统保留分组，请换一个名称");
                    return;
                }
                // 改成已有分组名 = 合并
                ChannelEdit.renameGroup(display, to);
                act.reloadChannelsFromCache();
                sel = 0;
                catScroll = 0;
                invalidate();
            }
            public void onCancel() {}
        });
    }

    private void resetCatEdits() {
        ChannelEdit.clear();
        act.reloadChannelsFromCache();
        sel = 0;
        catScroll = 0;
        catMoveMode = false;
        toast("已恢复默认分组与频道");
        invalidate();
    }

    /* ==================== V10.43 本地播放列表文件浏览 ==================== */

    private static boolean isPlaylistFile(String name) {
        if (name == null) return false;
        String l = name.toLowerCase();
        return l.endsWith(".m3u") || l.endsWith(".m3u8") || l.endsWith(".txt");
    }

    private static boolean canList(File f) {
        if (f == null || !f.isDirectory() || !f.canRead()) return false;
        try {
            return f.listFiles() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    void openLocalFilePicker() {
        File root = null;
        String[] cands = {
                android.os.Environment.getExternalStorageDirectory() == null ? null
                        : android.os.Environment.getExternalStorageDirectory().getAbsolutePath(),
                "/storage/emulated/0", "/sdcard"
        };
        for (int i = 0; i < cands.length; i++) {
            String p = cands[i];
            if (p == null) continue;
            File f = new File(p);
            if (canList(f)) { root = f; break; }
        }
        if (root == null) {
            File ext = act.getExternalFilesDir(null);
            if (ext != null && ext.isDirectory()) {
                root = ext;
                act.toast("无法访问共享存储，仅显示应用目录");
            } else {
                act.toast("无法读取本地存储");
                return;
            }
        }
        fileDir = root;
        fileSel = 0;
        fileScroll = 0;
        loadFileDir();
        mode = M_FILE;
        invalidate();
    }

    private void loadFileDir() {
        fileEntries.clear();
        if (fileDir == null) return;
        File parent = fileDir.getParentFile();
        if (parent != null && parent.isDirectory() && parent.canRead()) {
            fileEntries.add(new FileEntry(parent, 0));
        }
        File[] fs = fileDir.listFiles();
        List<File> dirs = new ArrayList<File>();
        List<File> files = new ArrayList<File>();
        if (fs != null) {
            for (int i = 0; i < fs.length; i++) {
                File f = fs[i];
                String nm = f.getName();
                if (nm.startsWith(".")) continue;
                if (f.isDirectory()) dirs.add(f);
                else if (f.isFile() && isPlaylistFile(nm)) files.add(f);
            }
        }
        Comparator<File> cmp = new Comparator<File>() {
            public int compare(File a, File b) {
                return a.getName().toLowerCase().compareTo(b.getName().toLowerCase());
            }
        };
        Collections.sort(dirs, cmp);
        Collections.sort(files, cmp);
        for (int i = 0; i < dirs.size(); i++) fileEntries.add(new FileEntry(dirs.get(i), 1));
        for (int i = 0; i < files.size(); i++) fileEntries.add(new FileEntry(files.get(i), 2));
    }

    private void fileUp() {
        if (fileDir == null) { mode = M_PL; invalidate(); return; }
        File parent = fileDir.getParentFile();
        if (parent != null && parent.isDirectory() && parent.canRead()) {
            fileDir = parent;
            fileSel = 0;
            fileScroll = 0;
            loadFileDir();
        } else {
            mode = M_PL;
        }
        invalidate();
    }

    private void drawFilePicker(Canvas c) {
        float x0 = cx(), w = cw();
        float y0 = titleBar(c, "选择播放列表文件", tH2);
        String path = fileDir == null ? "" : fileDir.getAbsolutePath();
        c.drawText(Ui.cut(path, tSec, w - Ui.dpf(4)), x0 + Ui.dpf(2), y0 + Ui.dpf(12), tSec);

        float listTop = y0 + Ui.dpf(18);
        float rowH = Ui.dpf(FILE_ROW_H);
        float listBottom = panelBottom - Ui.dpf(20);
        int n = fileEntries.size();
        int vis = Math.max(1, (int) Math.floor((listBottom - listTop) / rowH));
        if (fileSel < fileScroll) fileScroll = fileSel;
        if (fileSel >= fileScroll + vis) fileScroll = fileSel - vis + 1;
        int maxS = Math.max(0, n - vis);
        if (fileScroll > maxS) fileScroll = maxS;
        if (fileScroll < 0) fileScroll = 0;

        int rows = Math.max(3, n);
        float cardBottom = n <= vis ? listTop + rows * rowH : listBottom;
        Ui.rr(c, x0, listTop, x0 + w, Math.min(listBottom, cardBottom), Ui.dpf(10), pCard);
        if (n == 0) {
            Ui.textCenter(c, "此目录没有 m3u / m3u8 / txt 文件", x0 + w / 2f,
                    listTop + rowH, tBody);
            return;
        }
        c.save();
        c.clipRect(x0, listTop, x0 + w, listBottom);
        for (int i = fileScroll; i < Math.min(n, fileScroll + vis); i++) {
            float y = listTop + (i - fileScroll) * rowH;
            FileEntry e = fileEntries.get(i);
            boolean f = hasFocus() && fileSel == i;
            if (f) Ui.rr(c, x0, y, x0 + w, y + rowH, Ui.dpf(10), pRowF);
            if (i > 0) c.drawRect(x0 + Ui.dpf(12), y, x0 + w - Ui.dpf(12), y + Ui.dpf(0.6f), pSep);
            int icon = e.type == 0 ? Icons.BACK : (e.type == 1 ? Icons.FOLDER : Icons.DOC);
            Icons.draw(c, icon, x0 + Ui.dpf(22), y + rowH / 2f, Ui.dpf(14),
                    f ? 0xFF0A0A0B : Ui.TEXT2, 1.7f);
            String label = e.type == 0 ? "返回上级" : e.f.getName();
            Paint tp = f ? tRowF : tRow, dp = f ? tDescF : tDesc;
            Ui.textLeft(c, Ui.cut(label, tp, w - Ui.dpf(110)), x0 + Ui.dpf(44),
                    y + rowH / 2f, tp);
            if (e.type == 2) {
                String sz = Math.max(1, (e.f.length() + 1023) / 1024) + " KB";
                Ui.textLeft(c, sz, x0 + w - Ui.dpf(18) - dp.measureText(sz),
                        y + rowH / 2f, dp);
            }
        }
        c.restore();
    }

    private void onFileEntryPicked(FileEntry e) {
        if (e == null) return;
        if (e.type == 0) {
            fileDir = e.f;
            fileSel = 0;
            fileScroll = 0;
            loadFileDir();
            invalidate();
            return;
        }
        if (e.type == 1) {
            if (!canList(e.f)) { toast("无法读取该目录"); return; }
            fileDir = e.f;
            fileSel = 0;
            fileScroll = 0;
            loadFileDir();
            invalidate();
            return;
        }
        String err = act.importLocalPlaylist(e.f);
        if (err != null) {
            toast(err);
            return;
        }
        mode = M_PL;
        sel = Sources.plSel();
        invalidate();
    }

    private void drawKeys(Canvas c) {
        float H = getHeight();
        float x0 = cx(), w = cw();
        float y0 = titleBar(c, "按键功能说明", tH2);
        String[][] groups = {
                {"首页", "左右 选择 · 确定 进入 · 上下 换台 · 返回 二次确认退出"},
                {"直播频道", "上下左右 移动焦点 · 确定 播放 · 菜单 收藏\n分组上确定进入移动排序（左右移动、确定固定）"},
                {"分组移动", "直播频道：聚焦分组按确定进入，左右移动，再按确定固定\n分组管理：聚焦分组长按确定进入，上下移动，确定保存"},
                {"分组管理", "确定 改名（同名=合并）· 菜单 隐藏/恢复\n底部 恢复默认 一键取消隐藏/合并/排序"},
                {"播放页 · HUD 收起", "上下 换台 · 确定 暂停/播放（恢复重新拉实时流）\n左 播放控件 · 右 频道列表 · 菜单 电视指南 · 返回 退出"},
                {"播放页 · 控件 HUD", "上下左右 移动焦点 · 确定 执行 · 返回 关闭\n线路/分辨率就地选择；系统/IJK 切换官方内核，第三方在设置页切换"},
                {"电视指南", "上下 频道 · 左右 节目 · 确定 播放 · 菜单 回到当前时间 · 返回 上层"},
                {"设置", "上下 选择 · 确定 进入/切换 · 返回 逐层返回上级"},
                {"手机触摸", "滑动 = 方向键 · 轻点 = 确定；横竖屏自适应"}
        };
        // V10.28：标签宽度随文字自适应、正文裁切到剩余宽度、卡片高度按行数算，
        // 解决「文字溢出标签、内部背景溢出父面板」。
        Paint tKeyTag = Ui.text(9.5f, 0xFF0A0A0B, true);
        float viewTop = y0 + Ui.dpf(4);
        float viewBot = panelBottom - Ui.dpf(14);

        // V10.55：先按自然行高算总内容高度 + 记录各组行顶（供整行吸附），得出可滚动范围
        float totalH = 0f;
        keysRowTops = new float[groups.length];
        for (int gi = 0; gi < groups.length; gi++) {
            int lineN = Math.min(2, groups[gi][1].split("\\n").length);
            keysRowTops[gi] = Ui.dpf(8) + totalH;
            totalH += Ui.dpf(9 + 15 * lineN + 8) + Ui.dpf(4);
        }
        keysMaxScroll = Math.max(0f, totalH - (viewBot - viewTop));
        if (keysScroll < 0) keysScroll = 0;
        if (keysScroll > keysMaxScroll) keysScroll = keysMaxScroll;

        c.save();
        c.clipRect(x0 - Ui.dpf(2), viewTop, x0 + w + Ui.dpf(2), viewBot);
        float y = y0 + Ui.dpf(8) - keysScroll;
        for (String[] g : groups) {
            String[] lines = g[1].split("\\n");
            int lineN = Math.min(2, lines.length);
            float cardH = Ui.dpf(9 + 15 * lineN + 8);
            Ui.rr(c, x0, y, x0 + w, y + cardH, Ui.dpf(8), pCard);
            // V10.55：以卡片垂直中心为基准，标签与正文都垂直居中
            float cy = y + cardH / 2f;

            // 标签：宽度按文字度量，最多占卡片 34%，框与文字均相对 cy 居中
            float maxTagW = w * 0.34f;
            String tagText = Ui.cut(g[0], tKeyTag, maxTagW - Ui.dpf(12));
            float tagW = Math.min(maxTagW, tKeyTag.measureText(tagText) + Ui.dpf(14));
            float tagTop = cy - Ui.dpf(9.5f);
            Ui.rr(c, x0 + Ui.dpf(10), tagTop, x0 + Ui.dpf(10) + tagW,
                    tagTop + Ui.dpf(19), Ui.dpf(6), pAccent);
            // Ui.textCenter 的 cy 即文字块垂直中心，直接传卡片中心（内建 FontMetrics 居中）
            Ui.textCenter(c, tagText, x0 + Ui.dpf(10) + tagW / 2f, cy, tKeyTag);

            // 正文：从标签右侧 + 间距开始，按行组整体垂直居中；裁切到卡片右边界内
            float textX = x0 + Ui.dpf(10) + tagW + Ui.dpf(10);
            float textW = x0 + w - Ui.dpf(12) - textX;
            for (int i = 0; i < lineN; i++) {
                float baseline = lineN == 1 ? cy + Ui.dpf(4)
                        : cy + Ui.dpf(-6 + i * 15);
                c.drawText(Ui.cut(lines[i], tBody, textW), textX, baseline, tBody);
            }
            y += cardH + Ui.dpf(4);
        }
        c.restore();

        // V10.55：可滚方向显示橙色小箭头
        drawScrollArrows(c, x0 + w, viewTop, viewBot, keysScroll, keysMaxScroll);
    }

    private void ensureVisible() {
        if (mode != M_MAIN) return;
        layout();
        if (focusIdx < 0 || focusIdx >= focusables.size()) return;
        Item it = items.get(focusables.get(focusIdx));
        float H = effH();
        float top = it.y - scroll, bottom = top + Ui.dpf(ROW_H);
        if (top < listTop()) scroll -= (listTop() - top);
        if (bottom > H - Ui.dpf(24)) scroll += (bottom - (H - Ui.dpf(24)));
        if (scroll < 0) scroll = 0;
    }

    /** V10.55：源管理页行高（源行/按钮统一常量，供绘制与滚动计算共用）。 */
    private static final float SRC_ROW_H = 50f, SRC_BTN_H = 46f, SRC_BTN_GAP = 12f;

    /** 焦点项在内容中的自然 top（未减滚动），sel<n 为源行，否则为按钮。 */
    private float srcItemTop(int index, boolean epg, float contentTop) {
        if (index < sourceCount(epg)) return contentTop + index * Ui.dpf(SRC_ROW_H);
        int n = sourceCount(epg);
        int k = index - n;   // 按钮序号
        float srcBlock = contentTop + n * Ui.dpf(SRC_ROW_H) + Ui.dpf(12);
        return srcBlock + k * (Ui.dpf(SRC_BTN_H) + Ui.dpf(SRC_BTN_GAP));
    }

    /* ---- V10.55：通用像素滚动工具（所有「内容大于可视高度」的页面共用） ---- */

    /**
     * 把一个自然坐标下的项 [itemTop, itemTop+itemH] 滚入可视区 [viewTop, viewBot]。
     * @param cur 当前滚动偏移（px）
     * @return 调整后的滚动偏移，恒 >= 0
     */
    private static float scrollIntoView(float cur, float itemTop, float itemH,
                                         float viewTop, float viewBot) {
        float top = itemTop - cur;
        if (top < viewTop) cur -= (viewTop - top);
        if (top + itemH > viewBot) cur += (top + itemH - viewBot);
        if (cur < 0) cur = 0;
        return cur;
    }

    /** 右栏子菜单：保证当前 focusIdx 所在行在可视区内。 */
    private void scrollMainIntoView(float contentTop) {
        if (mainLeft || mode != M_MAIN) return;
        List<Integer> groupItems = new ArrayList<Integer>();
        for (int k = 0; k < focusables.size(); k++) {
            int idx = focusables.get(k);
            if (items.get(idx).group == mainGroup) groupItems.add(idx);
        }
        int k = groupItems.indexOf(focusIdx);
        if (k < 0) return;
        float viewTop = contentTop;
        float viewBot = panelBottom - Ui.dpf(12);
        float itemTop = contentTop + Ui.dpf(4) + Ui.dpf(20) + k * Ui.dpf(ROW_H);
        mainScroll = scrollIntoView(mainScroll, itemTop, Ui.dpf(ROW_H), viewTop, viewBot);
    }

    /** V10.55：画一个橙色实心小三角箭头（up=true 朝上，否则朝下）。 */
    private void drawTriArrow(Canvas c, float cx, float cy, boolean up, float size) {
        Path p = new Path();
        if (up) {
            p.moveTo(cx, cy - size);
            p.lineTo(cx - size, cy + size * 0.7f);
            p.lineTo(cx + size, cy + size * 0.7f);
        } else {
            p.moveTo(cx, cy + size);
            p.lineTo(cx - size, cy - size * 0.7f);
            p.lineTo(cx + size, cy - size * 0.7f);
        }
        p.close();
        c.drawPath(p, Ui.fill(Ui.ACCENT));
    }

    /** V10.55：可滚方向上在右缘显示橙色小箭头（上/下），替代滚动条；不可滚方向不显示。 */
    private void drawScrollArrows(Canvas c, float rightX, float viewTop, float viewBot,
                                  float scroll, float maxScroll) {
        float s = Ui.dpf(5);
        float ax = rightX - Ui.dpf(4);
        if (scroll > Ui.dpf(1)) drawTriArrow(c, ax, viewTop + Ui.dpf(10), true, s);
        if (scroll < maxScroll - Ui.dpf(1)) drawTriArrow(c, ax, viewBot - Ui.dpf(10), false, s);
    }

    /** 源管理页整体滚动——焦点项（源或按钮）滚入可视区，源与按钮一起滚。
     *  @param contentTop 第 0 个源行的自然顶部（内容基准）
     *  @param viewTop/viewBot 可视区上下边界 */
    private void srcEnsureVisible(float contentTop, float viewTop, float viewBot) {
        if (sel < 0) return;
        // V10.55：焦点回到第 0 项时强制滚到顶，让分组标题「我的EPG源/我的播放列表」完整露出
        if (sel == 0) { srcScroll = 0; return; }
        int n = sourceCount(mode == M_EPG);
        float itemTop = srcItemTop(sel, mode == M_EPG, contentTop);
        float itemH = Ui.dpf(sel < n ? SRC_ROW_H : SRC_BTN_H);
        srcScroll = scrollIntoView(srcScroll, itemTop, itemH, viewTop, viewBot);
    }

    /* ==================== 按键 ==================== */

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            switch (mode) {
                // V10.59：焦点在右栏子菜单时先退回左栏父级分组；再按一次才回首屏。
                case M_MAIN:
                    if (!mainLeft) { mainLeft = true; scroll = 0; invalidate(); }
                    else act.goHome();
                    break;
                case M_PL_EDIT: mode = M_PL; sel = editingIndex; break;
                // V10.29：详情页原路返回管理列表，并定位回该源
                case M_SRC_DETAIL:
                    mode = detailEpg ? M_EPG : M_PL;
                    sel = detailIndex;
                    break;
                case M_UA:
                    // V10.44：输入状态先退回按钮焦点，再按一次才返回上级
                    return handleUaInlineKey(KeyEvent.KEYCODE_BACK, e);
                case M_CAT:
                    // 移动模式下返回 = 取消移动（不保存）；否则返回（V10.58/T7：可能是编辑页进入的）
                    if (catMoveMode) catMoveMode = false;
                    else leaveCatManage();
                    break;
                case M_FILE:
                    fileUp();
                    break;
                case M_SPEED_PICK:
                    mode = M_SPEED; break;   // V10.58/T6：列表选择返回测速页
                case M_SPEED:
                    stopSpeedTick(); mode = M_MAIN; build(); break;   // 测速任务后台继续
                default: mode = M_MAIN; build(); break;
            }
            invalidate(); return true;
        }
        // V10.29：源详情页操作集
        if (mode == M_SRC_DETAIL) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(detailActionCount() - 1, sel + 1);
            else if (isConfirm(keyCode)) detailAction(sel);
            invalidate(); return true;
        }
        if (mode == M_UA) return handleUaInlineKey(keyCode, e);
        // V10.43：分组管理——长按确定移动 / 确定改名 / 菜单隐藏 / 底部恢复默认
        if (mode == M_CAT) {
            int n = Channels.ALL_GROUPS.size();
            if (catMoveMode) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int dir = keyCode == KeyEvent.KEYCODE_DPAD_UP ? -1 : 1;
                    int j = sel + dir;
                    if (sel >= 0 && sel < catMoveList.size() && j >= 0 && j < catMoveList.size()) {
                        String tmp = catMoveList.get(sel);
                        catMoveList.set(sel, catMoveList.get(j));
                        catMoveList.set(j, tmp);
                        sel = j;
                    }
                    invalidate();
                    return true;
                }
                if (isConfirm(keyCode)) {
                    if (e != null && e.getRepeatCount() > 0) return true;
                    ChannelEdit.setCatOrder(catMoveList);
                    catMoveMode = false;
                    act.reloadChannelsFromCache();
                    if (sel > Math.max(0, Channels.ALL_GROUPS.size() - 1)) {
                        sel = Math.max(0, Channels.ALL_GROUPS.size() - 1);
                    }
                    toast("分组顺序已保存");
                    invalidate();
                    return true;
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(n, sel + 1);
            else if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (e != null && e.getRepeatCount() > 0) return true;
                if (sel < n) toggleCatHide(Channels.ALL_GROUPS.get(sel));
            } else if (isConfirm(keyCode)) {
                if (e != null && e.getRepeatCount() > 0) {
                    // 长按确认 → 进入移动模式（取消挂起的改名）
                    cancelPendingRename();
                    if (sel < n) startCatMove();
                } else if (sel >= n) {
                    cancelPendingRename();
                    resetCatEdits();
                } else if (sel < n) {
                    // 短按：挂起改名，松键时立即执行；若持续按住出现重复事件则改为移动分组
                    pendingRenameSel = sel;
                    pendingRenameName = Channels.ALL_GROUPS.get(sel);
                    uiH.removeCallbacks(renameTask);
                    uiH.postDelayed(renameTask, 900L);
                }
            } else {
                cancelPendingRename();
            }
            invalidate(); return true;
        }
        if (mode == M_SPEED_PICK) {
            int n = Sources.playlists().size();
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) speedPickSel = Math.max(0, speedPickSel - 1);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) speedPickSel = Math.min(Math.max(0, n - 1), speedPickSel + 1);
            else if (isConfirm(keyCode)) {
                if (e != null && e.getRepeatCount() > 0) return true;
                if (n > 0) speedListIdx = speedPickSel;
                mode = M_SPEED;
            }
            invalidate(); return true;
        }
        if (mode == M_SPEED) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                speedFocus = speedFocus <= 0 ? 0 : speedFocus - 1;
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                speedFocus = Math.min(1, speedFocus + 1);
            } else if (isConfirm(keyCode)) {
                if (e != null && e.getRepeatCount() > 0) return true;
                if (speedFocus == 0) {
                    // V10.58/T6：列表行确定 → 进入列表选择页（展示所有播放列表）
                    speedPickSel = speedListIdx;
                    mode = M_SPEED_PICK;
                } else if (StreamCheck.running()) {
                    StreamCheck.cancel();
                    toast("正在停止测速…");
                } else {
                    startSpeedFromPage();
                }
            }
            invalidate(); return true;
        }
        if (mode == M_FILE) {
            int n = fileEntries.size();
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (fileSel > 0) fileSel--;
                invalidate();
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (fileSel < Math.max(0, n - 1)) fileSel++;
                invalidate();
            } else if (isConfirm(keyCode)) {
                if (e != null && e.getRepeatCount() > 0) return true;
                if (fileSel >= 0 && fileSel < n) onFileEntryPicked(fileEntries.get(fileSel));
            }
            invalidate(); return true;
        }
        if (mode == M_KEYS || mode == M_ADV) {
            if (mode == M_KEYS) {
                // V10.55：按整行滚动浏览（行顶吸附），保证滚到顶/底时文字完整不被裁
                int rows = keysRowTops == null ? 0 : keysRowTops.length;
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) keysRow++;
                else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) keysRow--;
                else if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) keysRow = 0;
                if (keysRow < 0) keysRow = 0;
                if (rows > 0 && keysRow > rows - 1) keysRow = rows - 1;
                if (rows > 0) keysScroll = keysRowTops[keysRow] - Ui.dpf(8);
                if (keysScroll < 0) keysScroll = 0;
                if (keysScroll > keysMaxScroll) keysScroll = keysMaxScroll;
                invalidate(); return true;
            }
            int n = mode == M_ADV ? 3 : 1;
            if (isConfirm(keyCode)) editAdv(sel);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(n - 1, sel + 1);
            invalidate(); return true;
        }
        if (mode == M_PL_EDIT) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(PL_EDIT_ROWS - 1, sel + 1);
            else if (isConfirm(keyCode)) {
                if (sel == PL_ROW_CAT) {
                    openCatManageForEditing();   // V10.58/T7：对正在编辑的列表做分组管理
                } else editPlField(sel);
            }
            invalidate(); return true;
        }
        if (mode == M_EPG || mode == M_PL) {
            boolean epg = mode == M_EPG;
            int n = sourceCount(epg);
            // V10.55：EPG 新增「清除EPG缓存」按钮 → maxSel = n+2
            int maxSel = epg ? n + 2 : n + 2;
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) sel = Math.max(0, sel - 1);
            else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) sel = Math.min(maxSel, sel + 1);
            else if (isConfirm(keyCode)) {
                // V10.29：点源进详情页；添加仍是直接表单
                if (sel < n) {
                    detailEpg = epg; detailIndex = sel; sel = 0; mode = M_SRC_DETAIL;
                } else if (sel == n) addSource(epg);
                else if (epg && sel == n + 1) act.updateAllEpg();
                else if (epg && sel == n + 2) act.clearEpgCache();   // V10.55：只清 EPG 缓存
                else if (!epg && sel == n + 1) act.pickLocalPlaylist();  // V10.43：本地导入
                else act.updateAllPlaylists();                      // V10.44：更新所有播放列表
            }
            invalidate(); return true;
        }

        // V10.48：主页左右分栏导航。左栏切换分组，右栏在当前分组内移动菜单项。
        int gc = groupCount();
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (mainLeft) {
                    mainGroup = Math.max(0, mainGroup - 1);
                    focusIdx = groupFirstFocus(mainGroup);
                    mainScroll = 0;
                } else if (focusIdx > groupFirstFocus(mainGroup)) {
                    focusIdx--;
                    scrollMainIntoView(panelTop() + Ui.dpf(58));
                }
                invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (mainLeft) {
                    mainGroup = Math.min(gc - 1, mainGroup + 1);
                    focusIdx = groupFirstFocus(mainGroup);
                    mainScroll = 0;
                } else if (focusIdx < groupLastFocus(mainGroup)) {
                    focusIdx++;
                    scrollMainIntoView(panelTop() + Ui.dpf(58));
                }
                invalidate(); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (!mainLeft) { mainLeft = true; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (mainLeft) { mainLeft = false; mainScroll = 0; invalidate(); }
                return true;
            case KeyEvent.KEYCODE_BACK:
                act.goHome(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (mainLeft) {
                    // 左栏确定 → 进入右栏当前分组的首个菜单项
                    mainLeft = false;
                    mainScroll = 0;
                    focusIdx = groupFirstFocus(mainGroup);
                    invalidate();
                } else activate();
                return true;
            default:
                return false;
        }
    }

    private static boolean isConfirm(int c) {
        return c == KeyEvent.KEYCODE_DPAD_CENTER || c == KeyEvent.KEYCODE_ENTER
                || c == KeyEvent.KEYCODE_NUMPAD_ENTER;
    }

    private void toast(String s) { act.toast(s); }

    private void activateSource(boolean epg, final int i) {
        if (epg) {
            activateEpgValidated(i);
        } else {
            Sources.setActiveOnly(i);
            toast("正在切换播放列表…");
            act.applyPlaylistChange();
            invalidate();
        }
    }

    /** V10.28：选中 EPG 后先临时切源并验证，拉到有效节目单才清缓存生效；
     *  失败则回滚到原来源，绝不「负更新」（不覆盖当前可用数据）。 */
    private void activateEpgValidated(final int target) {
        final int old = Sources.epgSel();
        Sources.epgSel(target);
        toast("正在验证节目单…");
        EpgRepo.probe(new EpgRepo.ProbeCb() {
            public void onResult(boolean ok) {
                if (ok) {
                    EpgRepo.clear();
                    toast("电视指南已生效 · " + Sources.epgSources().get(target).name);
                    act.refreshEpg();
                } else {
                    Sources.epgSel(old);
                    toast("节目单无效，已保留原来源");
                }
                invalidate();
            }
        });
    }

    private void addSource(final boolean epg) {
        // V10.28：名称 + URL 合并到同一弹窗（参考 UHF），不再分两次弹窗。
        if (epg) {
            // V10.53：添加 EPG 源时带偏移量步进器（默认 0，±5 分钟）
            act.promptEpg("添加电视指南", "", "https://", 0, new InputScreen.Cb3() {
                public void onDone(String name, String url, int offset) {
                    List<Sources.EpgSource> l = Sources.epgSources();
                    l.add(new Sources.EpgSource(name, url, false, offset));
                    Sources.saveEpgSources(l);
                    activateEpgValidated(l.size() - 1);
                    toast("已添加并生效" + (offset != 0 ? " · 偏移 " + offset + " 分钟" : ""));
                    invalidate();
                }
                public void onCancel() {}
            });
        } else {
            act.promptPair("添加播放列表", "", "https://", new InputScreen.Cb2() {
                public void onDone(String name, String url) {
                    List<Sources.Playlist> l = Sources.playlists();
                    l.add(new Sources.Playlist(name, url, false));
                    Sources.savePlaylists(l);
                    Sources.setActiveOnly(l.size() - 1);
                    act.applyPlaylistChange();
                    toast("已添加并生效"); invalidate();
                }
                public void onCancel() {}
            });
        }
    }

    /** V10.29：源详情页操作分派。 */
    private void detailAction(int which) {
        final int i = detailIndex;
        final boolean epg = detailEpg;
        switch (which) {
            case 0:  // 生效（V10.43：恢复单选生效，砍掉多列表共存）
                activateSource(epg, i);
                break;
            case 1:  // 编辑详细信息
                if (epg) {
                    editEpg(i);
                } else {
                    editingIndex = i; sel = 0; plEditScroll = 0; mode = M_PL_EDIT;
                }
                break;
            case 2:  // EPG=重新拉取 / 播放列表=管理 EPG
                if (epg) {
                    EpgRepo.gc();
                    act.updateCurrentEpg();
                } else {
                    // UHF「管理 EPG」语义：跳到电视指南管理页
                    mode = M_EPG; sel = Sources.epgSel();
                }
                break;
            case 3:  // V10.57/59：详情页「自动更新」开关（EPG 与播放列表统一）
                if (epg) {
                    List<Sources.EpgSource> l = Sources.epgSources();
                    if (i >= 0 && i < l.size()) {
                        Sources.EpgSource s = l.get(i);
                        s.autoUpdate = !s.autoUpdate;
                        Sources.saveEpgSources(l);
                        toast(s.autoUpdate ? "已开启该源的自动更新" : "已关闭该源的自动更新");
                    }
                } else {
                    List<Sources.Playlist> l = Sources.playlists();
                    if (i >= 0 && i < l.size()) {
                        Sources.Playlist pl = l.get(i);
                        pl.autoUpdate = !pl.autoUpdate;
                        Sources.savePlaylists(l);
                        toast(pl.autoUpdate ? "已开启该列表的自动更新" : "已关闭该列表的自动更新");
                    }
                }
                break;
            case 4:  // V10.59：播放列表=重新拉取 / V10.57：EPG 删除
                if (epg) {
                    if (!lockedSource(epg, i)) {
                        deleteSource(epg, i);
                        mode = M_EPG;
                        sel = Math.max(0, Math.min(detailIndex, sourceCount(epg)));
                    }
                } else {
                    act.updatePlaylistAt(i);   // 立即重新拉取该列表（校验后覆盖缓存）
                }
                break;
            case 5:  // V10.59：播放列表删除（非锁定源）
                if (!epg && !lockedSource(epg, i)) {
                    deleteSource(epg, i);
                    mode = M_PL;
                    sel = Math.max(0, Math.min(detailIndex, sourceCount(epg)));
                }
                break;
            default: break;
        }
        invalidate();
    }

    private void deleteSource(boolean epg, int i) {
        if (epg) {
            List<Sources.EpgSource> l = Sources.epgSources();
            if (l.get(i).builtin) { toast("内置来源不可删除"); return; }
            l.remove(i); Sources.saveEpgSources(l);
            if (Sources.epgSel() >= l.size()) Sources.epgSel(Math.max(0, l.size() - 1));
        } else {
            List<Sources.Playlist> l = Sources.playlists();
            if (l.get(i).builtin) { toast("内置列表不可删除"); return; }
            l.remove(i); Sources.savePlaylists(l);
            if (Sources.plSel() >= l.size()) Sources.plSel(Math.max(0, l.size() - 1));
        }
        sel = Math.max(0, Math.min(sel, sourceCount(epg)));
        toast("已删除"); invalidate();
    }

    private void editEpg(final int i) {
        final List<Sources.EpgSource> l = Sources.epgSources();
        final Sources.EpgSource s = l.get(i);
        // V10.53：编辑详细信息带偏移量步进器（第二个调整入口）
        act.promptEpg("编辑电视指南", s.name, s.url, s.offsetMin, new InputScreen.Cb3() {
            public void onDone(String name, String url, int offset) {
                s.name = name; s.url = url; s.offsetMin = Sources.EpgSource.clampOffset(offset);
                Sources.saveEpgSources(l);
                invalidate();
                // 编辑后按「验证有效才生效」的语义处理（含偏移变更，即时生效无需重拉）
                if (Sources.epgSel() == i) activateEpgValidated(i);
                else toast("已保存" + (offset != 0 ? " · 偏移 " + offset + " 分钟" : ""));
            }
            public void onCancel() {}
        });
    }

    private void editPlField(final int which) {
        final List<Sources.Playlist> l = Sources.playlists();
        final Sources.Playlist p = l.get(editingIndex);
        String[] titles = {"名称", "URL", "User-Agent", "Referer", "自定义 Header"};
        String init = which == 0 ? p.name : which == 1 ? p.url
                : which == 2 ? p.ua : which == 3 ? p.referer : p.headers;
        String vtype = which == 0 ? "name" : which == 1 ? "url" : "text";
        // V10.55：Header 编辑页把格式说明放到输入框上方；其余字段标题栏已有同名文字，
        // 输入框上方提示隐藏，避免重复（标题栏"名称"与上方"名称"重复）。
        final String hint = which == 4 ? "Header 格式：Name: Value，多条用 | 分隔" : null;
        act.promptInputWithHint(titles[which], init, vtype, hint, new InputScreen.Cb() {
            public void onDone(String v) {
                if (which == 0) p.name = v;
                else if (which == 1) p.url = v;
                else if (which == 2) p.ua = v;
                else if (which == 3) p.referer = v;
                else p.headers = v;
                Sources.savePlaylists(l);
                // URL 变更且该列表正在使用 → 立即生效
                if (which == 1 && Sources.plSel() == editingIndex) act.applyPlaylistChange();
                toast("已保存"); invalidate();
            }
            public void onCancel() {}
        });
    }

    private void editAdv(final int i) {
        String[] titles = {"TMDB API Key", "TMDB 代理地址", "raw 代理地址"};
        String init = i == 0 ? Prefs.tmdbKey() : i == 1 ? Prefs.tmdbProxy() : Prefs.rawProxy();
        // V10.55：raw 代理提示移到 raw 地址编辑页输入框上方；其余字段隐藏上方提示避免与标题重复
        String hint = i == 2 ? "raw 代理用于 raw.githubusercontent.com 地址，可留空" : null;
        act.promptInputWithHint(titles[i], init, "text", hint, new InputScreen.Cb() {
            public void onDone(String v) {
                if (i == 0) Prefs.tmdbKey(v);
                else if (i == 1) Prefs.tmdbProxy(v);
                else Prefs.rawProxy(v);
                toast("已保存（占位配置）"); invalidate();
            }
            public void onCancel() {}
        });
    }

    /** V10.58/T9：内置官方专属设置守卫——非内置官方生效列表时拒绝修改并提示。 */
    /**
     * 梳理 5.3 修复：原判断"当前生效播放列表是否内置"，导致自定义列表生效时
     * 即使正在看内置官方频道也无法切内核/清晰度/线路。改为判断"当前频道是否官方"
     * （与 PlaylistRepo.custom 的实际分流口径一致），消除 guard 维度错位。
     */
    private boolean builtinOnlyGuard() {
        String key = act.currentKey();
        boolean official = key != null && !PlaylistRepo.custom(key);
        if (!official) {
            toast("仅对内置官方频道生效，请切到官方频道后再设置");
        }
        return official;
    }

    private void activate() {
        if (focusIdx < 0 || focusIdx >= focusables.size()) return;
        Item it = items.get(focusables.get(focusIdx));
        switch (it.action) {
            case A_PREVIEW: Prefs.preview(!Prefs.preview()); toast(Prefs.preview() ? "已开启焦点预热" : "已关闭焦点预热"); break;
            case A_LOGO: Prefs.showLogo(!Prefs.showLogo()); break;
            case A_COLOR: Prefs.colorful(!Prefs.colorful()); break;
            case A_KEYSOUND: Prefs.keySound(!Prefs.keySound()); toast(Prefs.keySound() ? "按键音已开启" : "按键音已关闭"); break;
            case A_DEBUG: Prefs.debug(!Prefs.debug()); Diag.uiEnabled = Prefs.debug(); toast(Prefs.debug() ? "调试信息已开启" : "调试信息已关闭"); break;
            case A_SOFT:
                if (!builtinOnlyGuard()) break;
                // 融合：三内核轮转（media3）+ 串行化切换（主线 native 崩溃修复）。
                int nextCore = (Prefs.playerCore() + 1) % 3;
                act.switchPlayerCore(nextCore);
                break;
            case A_THIRD_CORE:
                // 第三方内核独立轮转，同一串行化通道，避免与官方切换竞态。
                int nextThird = (Prefs.thirdCore() + 1) % 3;
                act.switchThirdCore(nextThird);
                break;
            case A_QUALITY: if (builtinOnlyGuard()) act.cycleQuality(); break;
            case A_LINE: if (builtinOnlyGuard()) act.openLinePickerFromSettings(); break;
            case A_REFRESH: EpgRepo.gc(); act.updateCurrentEpg(); break;
            case A_RECONNECT: act.reconnect(); toast("正在重新连接…"); break;
            case A_CLEAR: act.clearCache(); break;
            case A_EPG_MANAGE: sel = Sources.epgSel(); srcScroll = 0; mode = M_EPG; break;
            case A_PL_MANAGE: sel = Sources.plSel(); srcScroll = 0; mode = M_PL; break;
            case A_PL_REFRESH: act.updateCurrentPlaylist(); break;
            case A_UA:
                sel = 0; mode = M_UA;
                act.showUaInline(Sources.globalUa());
                break;
            case A_ADV: sel = 0; mode = M_ADV; break;
            case A_KEYS: keysScroll = 0; keysRow = 0; mode = M_KEYS; break;
            case A_CAT: sel = 0; mode = M_CAT; break;
            case A_SPEED:
                speedListIdx = Sources.plSel();
                speedFocus = 0;
                mode = M_SPEED;
                speedTick();   // 进入时启动轮询，测速页离开会自动停止
                break;
            case A_SPEED_ENABLE:
                Prefs.speedCheck(!Prefs.speedCheck());
                toast(Prefs.speedCheck() ? "频道测速已开启 · 后台自动检测" : "频道测速已关闭");
                if (Prefs.speedCheck()) act.startSpeedCheckCurrent(true);
                break;
            case A_HIDE_DEAD:
                Prefs.hideDead(!Prefs.hideDead());
                // V10.58/T5：开启时若当前生效列表尚无测速结果，先后台触发一次测速
                if (Prefs.hideDead()) act.ensureSpeedForCurrent();
                act.reapplyChannelTable();
                toast(Prefs.hideDead() ? "已隐藏测速失效频道 · 正在后台测速" : "已显示全部频道");
                break;
            case A_AUTO_UPDATE:
                Prefs.autoUpdate(!Prefs.autoUpdate());
                if (Prefs.autoUpdate()) { act.scheduleSilentUpdate(2000L); act.scheduleHourlySilent(); }
                else { act.cancelSilentUpdate(); act.cancelHourlySilent(); }
                toast(Prefs.autoUpdate() ? "自动更新已开启 · 仅更新各列表允许的源" : "自动更新已关闭");
                break;
            case A_VERSION: toast("CCTV Live V" + appVersion()); break;
            case A_EPG_AUTO:
                Prefs.epgAutoUpdate(!Prefs.epgAutoUpdate());
                toast(Prefs.epgAutoUpdate() ? "EPG 自动更新已开启" : "EPG 自动更新已关闭");
                break;
            default: break;
        }
        invalidate();
    }
}
