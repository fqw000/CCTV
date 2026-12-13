package com.cctv.live;

import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

/** 页面基类：每个页面自身持有焦点并处理方向键，Activity 只负责页面切换与全局键。 */
abstract class Screen extends View {

    final MainActivity act;
    private float touchX, touchY, touchT;

    Screen(MainActivity a) {
        super(a);
        act = a;
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    /**
     * V10.14 手机触摸：滑动 = 方向键，轻点 = 确定键。
     * 复用现有遥控逻辑，触屏与遥控走同一套 handleKey，横竖屏均可操作。
     */
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getAction()) {
            case MotionEvent.ACTION_DOWN:
                touchX = e.getX(); touchY = e.getY(); touchT = System.currentTimeMillis();
                return true;
            case MotionEvent.ACTION_UP:
                float dx = e.getX() - touchX, dy = e.getY() - touchY;
                float adx = Math.abs(dx), ady = Math.abs(dy);
                int TH = (int) (Ui.dpf(30));
                int key;
                if (adx > ady && adx > TH) key = dx > 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT;
                else if (ady > TH) key = dy > 0 ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP;
                else if (System.currentTimeMillis() - touchT < 500) key = KeyEvent.KEYCODE_DPAD_CENTER;
                else return true;
                return handleKey(key, null);
            default:
                return true;
        }
    }

    /** 进入页面（切页或从播放器返回）。 */
    void onEnter() {}

    /** EPG 数据到达（UI 线程）。 */
    void onEpg(String channel) {}

    /** 内容区是否占满整屏（true 时不显示侧边栏）。 */
    boolean fullBleed() { return false; }

    abstract boolean handleKey(int keyCode, KeyEvent event);

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        return handleKey(keyCode, event) || super.onKeyDown(keyCode, event);
    }
}
