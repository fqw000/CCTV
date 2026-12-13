package com.cctv.live;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.List;

/** 设置：UHF 式分组行列表，开关用橙色胶囊。 */
final class SettingsScreen extends Screen {

    private static final int HEADER = 0, ROW = 1, TOGGLE = 2, VALUE = 3, ACTION = 4;

    private static final class Item {
        int kind;
        String title, desc, value;
        int action;
        float y;
        boolean focusable;
    }

    private static final int A_PREVIEW = 1, A_COLOR = 2, A_QUALITY = 3, A_REFRESH = 4, A_RECONNECT = 5;

    private final List<Item> items = new ArrayList<Item>();
    private final List<Integer> focusables = new ArrayList<Integer>();
    private int focusIdx = 0;
    private float scroll = 0;

    private final Paint pRow = Ui.fill(0xEB1C1C1E);
    private final Paint pRowF = Ui.fill(0xFFFFFFFF);
    private final Paint pTrack = Ui.fill(0xFF3A3A3C);
    private final Paint pTrackOn = Ui.fill(Ui.ACCENT);
    private final Paint pKnob = Ui.fill(0xFFFFFFFF);
    private final Paint pChevron = Ui.stroke(0xFF8E8E93, Ui.dpf(1.4f));

    private final Paint tH2 = Ui.text(28f, Ui.TEXT, true);
    private final Paint tSec = Ui.text(10f, Ui.TEXT4, true);
    private final Paint tRow = Ui.text(13f, Ui.TEXT, false);
    private final Paint tRowF = Ui.text(13f, 0xFF0A0A0B, true);
    private final Paint tDesc = Ui.text(9.5f, Ui.TEXT3, false);
    private final Paint tDescF = Ui.text(9.5f, 0xFF5A5A5E, false);
    private final Paint tVal = Ui.text(11.5f, Ui.TEXT3, false);
    private final Paint tValF = Ui.text(11.5f, 0xFF3A3A3E, false);

    SettingsScreen(MainActivity a) {
        super(a);
    }

    void onEnterScreen() {
        build();
        focusIdx = 0;
        scroll = 0;
        invalidate();
    }

    private void build() {
        items.clear();
        focusables.clear();

        head("界面");
        row("焦点自动预览", "焦点停留 0.3 秒即在背景预览该频道", TOGGLE, A_PREVIEW);
        row("彩色台标与节目块", "关闭后统一为灰度，降低视觉干扰", TOGGLE, A_COLOR);

        head("节目单");
        row("节目单来源", "api.cntv.cn · 央视官方", VALUE, 0).value = "已连接";
        row("立即刷新节目单", "清除内存缓存并重新拉取当日节目", ACTION, A_REFRESH);

        head("播放");
        row("清晰度", "切换后重新连接当前频道", VALUE, A_QUALITY);
        row("重新连接", "强制重建当前频道的推流", ACTION, A_RECONNECT);

        head("关于");
        row("版本", "CCTV Live V10 · 纯原生 Android TV", VALUE, 0).value = "1.0";
        row("明文通道", "BK 通道可用，无需解密", VALUE, 0).value = Channels.ALL.size() + " 路";
    }

    private void head(String title) {
        Item it = new Item();
        it.kind = HEADER;
        it.title = title;
        it.focusable = false;
        items.add(it);
    }

    private Item row(String title, String desc, int kind, int action) {
        Item it = new Item();
        it.kind = kind;
        it.title = title;
        it.desc = desc;
        it.action = action;
        it.focusable = true;
        items.add(it);
        focusables.add(items.size() - 1);
        return it;
    }

    private void layout() {
        float y = Ui.dpf(96);
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (it.kind == HEADER) {
                y += Ui.dpf(3);
                it.y = y;
                y += Ui.dpf(18);
            } else {
                it.y = y;
                y += Ui.dpf(37) + Ui.dpf(4);
            }
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        layout();
        float W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, H, Ui.fill(Ui.BG));
        float x0 = Ui.dpf(170);
        float w = Math.min(Ui.dpf(600), W - x0 - Ui.dpf(40));

        Ui.drawTextTop(c, "设置", x0, Ui.dpf(42), tH2);

        int focusedItem = -1;
        if (focusIdx >= 0 && focusIdx < focusables.size()) focusedItem = focusables.get(focusIdx);

        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            float y = it.y - scroll;
            if (y < Ui.dpf(70) || y > H - Ui.dpf(10)) continue;

            if (it.kind == HEADER) {
                c.drawText(it.title, x0, y + Ui.dpf(14), tSec);
                continue;
            }

            boolean f = hasFocus() && i == focusedItem;
            Ui.rr(c, x0, y, x0 + w, y + Ui.dpf(37), Ui.dpf(8), f ? pRowF : pRow);

            float tx = x0 + Ui.dpf(14);
            boolean hasDesc = it.desc != null && it.desc.length() > 0;
            Paint tp = f ? tRowF : tRow;
            Paint dp = f ? tDescF : tDesc;
            if (hasDesc) {
                c.drawText(it.title, tx, y + Ui.dpf(15.5f), tp);
                c.drawText(Ui.cut(it.desc, dp, w - Ui.dpf(160)), tx, y + Ui.dpf(28), dp);
            } else {
                Ui.textLeft(c, it.title, tx, y + Ui.dpf(18.5f), tp);
            }

            float rx = x0 + w - Ui.dpf(14);
            if (it.kind == TOGGLE) {
                boolean on = it.action == A_PREVIEW ? Prefs.preview() : Prefs.colorful();
                float tw = Ui.dpf(28), th = Ui.dpf(16);
                float ty = y + (Ui.dpf(37) - th) / 2f;
                Ui.rr(c, rx - tw, ty, rx, ty + th, th / 2f, on ? pTrackOn : pTrack);
                float kr = th / 2f - Ui.dpf(1.5f);
                float kx = on ? rx - tw + th / 2f + Ui.dpf(1.5f) + th / 2f - Ui.dpf(1.5f) : rx - tw + th / 2f;
                c.drawCircle(kx, ty + th / 2f, kr, pKnob);
            } else if (it.kind == VALUE) {
                String v = it.action == A_QUALITY ? act.qualityLabel() : it.value;
                Paint vp = f ? tValF : tVal;
                float vw = vp.measureText(v);
                c.drawText(v, rx - vw, y + Ui.dpf(22.5f), vp);
                Icons.draw(c, Icons.CHEVRON, rx - Ui.dpf(3), y + Ui.dpf(18.5f), Ui.dpf(9),
                        f ? 0xFF8E8E93 : 0xFF6E6E73, 1.4f);
            } else if (it.kind == ACTION) {
                Icons.draw(c, Icons.CHEVRON, rx - Ui.dpf(3), y + Ui.dpf(18.5f), Ui.dpf(9),
                        f ? 0xFF8E8E93 : 0xFF6E6E73, 1.4f);
            }
        }

        Ui.drawTextTop(c, "确定 切换 · 返回 侧边栏", x0, H - Ui.dpf(22),
                Ui.text(10f, Ui.TEXT4, false));
    }

    private void ensureVisible() {
        layout();
        if (focusIdx < 0 || focusIdx >= focusables.size()) return;
        Item it = items.get(focusables.get(focusIdx));
        float H = getHeight();
        float top = it.y - scroll;
        float bottom = top + Ui.dpf(37);
        if (top < Ui.dpf(90)) scroll -= (Ui.dpf(90) - top);
        if (bottom > H - Ui.dpf(34)) scroll += (bottom - (H - Ui.dpf(34)));
        if (scroll < 0) scroll = 0;
    }

    @Override
    public boolean handleKey(int keyCode, KeyEvent e) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_UP:
                if (focusIdx > 0) { focusIdx--; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (focusIdx < focusables.size() - 1) { focusIdx++; ensureVisible(); invalidate(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                act.focusNav();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                activate();
                return true;
            default:
                return false;
        }
    }

    private void activate() {
        if (focusIdx < 0 || focusIdx >= focusables.size()) return;
        Item it = items.get(focusables.get(focusIdx));
        switch (it.action) {
            case A_PREVIEW:
                Prefs.preview(!Prefs.preview());
                act.toast(Prefs.preview() ? "已开启焦点预览" : "已关闭焦点预览");
                break;
            case A_COLOR:
                Prefs.colorful(!Prefs.colorful());
                break;
            case A_QUALITY:
                act.toast("当前固定 1080P · BK 明文通道");
                break;
            case A_REFRESH:
                EpgRepo.gc();
                act.refreshEpg();
                act.toast("正在重新拉取节目单…");
                break;
            case A_RECONNECT:
                act.reconnect();
                act.toast("正在重新连接…");
                break;
            default:
                break;
        }
        invalidate();
    }
}
