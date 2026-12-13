package com.cctv.live;

import android.view.KeyEvent;
import android.view.View;

/** 页面基类：每个页面自身持有焦点并处理方向键，Activity 只负责页面切换与全局键。 */
abstract class Screen extends View {

    final MainActivity act;

    Screen(MainActivity a) {
        super(a);
        act = a;
        setFocusable(true);
        setFocusableInTouchMode(true);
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
