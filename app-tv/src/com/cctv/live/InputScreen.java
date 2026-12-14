package com.cctv.live;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * V10.27：文本输入改为调用系统输入法，移除自绘软键盘。
 * 遥控器/物理键盘可直接输入；触屏点击输入框弹出系统 IME。
 */
final class InputScreen extends FrameLayout {

    interface Cb { void onDone(String text); void onCancel(); }

    private final TextView titleView;
    private final EditText field;
    private final Button ok, cancel;
    private Cb cb;

    InputScreen(MainActivity a) {
        super(a);
        setBackgroundColor(0xD908080A);
        setVisibility(View.GONE);
        setClickable(true);

        FrameLayout panel = new FrameLayout(a);
        panel.setBackgroundColor(0xFF1C1C1E);
        LayoutParams pp = new LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                Ui.dp(190));
        pp.gravity = Gravity.CENTER;
        pp.leftMargin = Ui.dp(60); pp.rightMargin = Ui.dp(60);
        addView(panel, pp);

        titleView = new TextView(a);
        titleView.setTextColor(Color.WHITE);
        titleView.setTextSize(16f);
        titleView.setPadding(Ui.dp(20), Ui.dp(12), Ui.dp(20), Ui.dp(4));
        panel.addView(titleView, new LayoutParams(
                LayoutParams.MATCH_PARENT, Ui.dp(44)));

        field = new EditText(a);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(0xFF8E8E93);
        field.setSingleLine(true);
        field.setTextSize(16f);
        field.setBackgroundColor(0xFF2C2C2E);
        field.setPadding(Ui.dp(12), Ui.dp(8), Ui.dp(12), Ui.dp(8));
        LayoutParams fp = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(48));
        fp.topMargin = Ui.dp(52);
        fp.leftMargin = Ui.dp(20); fp.rightMargin = Ui.dp(20);
        panel.addView(field, fp);
        field.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    done(); return true;
                }
                return false;
            }
        });

        ok = new Button(a);
        ok.setText("确定");
        ok.setTextColor(0xFF0A0A0B);
        ok.setBackgroundColor(0xFFFF3800);
        LayoutParams op = new LayoutParams(Ui.dp(130), Ui.dp(44));
        op.topMargin = Ui.dp(112); op.leftMargin = Ui.dp(20);
        panel.addView(ok, op);
        ok.setOnClickListener(new OnClickListener() {
            public void onClick(View v) { done(); }
        });

        cancel = new Button(a);
        cancel.setText("取消");
        cancel.setTextColor(Color.WHITE);
        cancel.setBackgroundColor(0xFF3A3A3C);
        LayoutParams cp = new LayoutParams(Ui.dp(130), Ui.dp(44));
        cp.topMargin = Ui.dp(112); cp.rightMargin = Ui.dp(20);
        cp.gravity = Gravity.RIGHT;
        panel.addView(cancel, cp);
        cancel.setOnClickListener(new OnClickListener() {
            public void onClick(View v) { close(); }
        });
    }

    void open(String t, String initial, Cb callback) {
        titleView.setText(t == null ? "" : t);
        field.setText(initial == null ? "" : initial);
        field.setSelection(field.length());
        cb = callback;
        setVisibility(View.VISIBLE);
        field.postDelayed(new Runnable() {
            public void run() {
                field.requestFocus();
                InputMethodManager im = (InputMethodManager) getContext()
                        .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (im != null) im.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
            }
        }, 120L);
        invalidate();
    }

    void close() {
        InputMethodManager im = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(field.getWindowToken(), 0);
        setVisibility(View.GONE);
        cb = null;
    }

    private void done() {
        String v = field.getText().toString();
        Cb saved = cb;
        close();
        if (saved != null) saved.onDone(v);
    }

    boolean handleKey(int keyCode, KeyEvent e) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            Cb saved = cb;
            close();
            if (saved != null) saved.onCancel();
            return true;
        }
        return false;
    }
}
