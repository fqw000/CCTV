package com.cctv.live;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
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
 * V10.28：输入系统重设计。
 *  - 支持单字段与「名称 + URL」双字段（同一弹窗，不再分两次弹窗）；
 *  - 遥控器焦点可在输入框与确定/取消之间移动，确定不再默认高亮误导；
 *  - 提交前按类型校验：名称非空、URL 必须为合法 http(s) 地址；
 *  - 校验失败在弹窗内显示红字错误，保留输入不关闭。
 */
final class InputScreen extends FrameLayout {

    interface Cb { void onDone(String text); void onCancel(); }
    interface Cb2 { void onDone(String name, String url); void onCancel(); }

    private final TextView titleView;
    private final EditText field1, field2;
    private final TextView errView;
    private final Button ok, cancel;
    private final GradientDrawable bgField1, bgField2, bgOk, bgCancel;

    private Cb cb;
    private Cb2 cb2;
    private boolean pairMode = false;
    private boolean urlField = false;     // field2 是否为 URL 字段（需校验）
    private boolean nameRequired = true;  // field1 是否必填
    private int focus = 0;                // 0=字段1 1=字段2 2=确定 3=取消

    InputScreen(MainActivity a) {
        super(a);
        setBackgroundColor(0xD908080A);
        setVisibility(View.GONE);
        setClickable(true);

        FrameLayout panel = new FrameLayout(a);
        panel.setBackgroundColor(0xFF1C1C1E);
        LayoutParams pp = new LayoutParams(
                LayoutParams.MATCH_PARENT, Ui.dp(300));
        pp.gravity = Gravity.CENTER;
        pp.leftMargin = Ui.dp(60); pp.rightMargin = Ui.dp(60);
        addView(panel, pp);

        titleView = new TextView(a);
        titleView.setTextColor(Ui.ACCENT);
        titleView.setTextSize(17f);
        titleView.setPadding(Ui.dp(20), Ui.dp(12), Ui.dp(20), Ui.dp(4));
        panel.addView(titleView, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(40)));

        bgField1 = fieldBg();
        field1 = makeField(a, bgField1);
        LayoutParams f1 = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(46));
        f1.topMargin = Ui.dp(50); f1.leftMargin = Ui.dp(20); f1.rightMargin = Ui.dp(20);
        panel.addView(field1, f1);

        bgField2 = fieldBg();
        field2 = makeField(a, bgField2);
        LayoutParams f2 = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(46));
        f2.topMargin = Ui.dp(104); f2.leftMargin = Ui.dp(20); f2.rightMargin = Ui.dp(20);
        panel.addView(field2, f2);

        errView = new TextView(a);
        errView.setTextColor(0xFFFF8A70);
        errView.setTextSize(11f);
        errView.setPadding(Ui.dp(20), Ui.dp(4), Ui.dp(20), Ui.dp(2));
        LayoutParams ep = new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(24));
        ep.topMargin = Ui.dp(154);
        panel.addView(errView, ep);

        bgOk = buttonBg(false);
        ok = new Button(a);
        ok.setText("确定");
        ok.setTextColor(Color.WHITE);
        ok.setBackground(bgOk);
        LayoutParams op = new LayoutParams(Ui.dp(140), Ui.dp(46));
        op.topMargin = Ui.dp(186); op.leftMargin = Ui.dp(20);
        panel.addView(ok, op);
        ok.setOnClickListener(new OnClickListener() { public void onClick(View v) { done(); } });

        bgCancel = buttonBg(false);
        cancel = new Button(a);
        cancel.setText("取消");
        cancel.setTextColor(Color.WHITE);
        cancel.setBackground(bgCancel);
        LayoutParams cp = new LayoutParams(Ui.dp(140), Ui.dp(46));
        cp.topMargin = Ui.dp(186); cp.rightMargin = Ui.dp(20);
        cp.gravity = Gravity.RIGHT;
        panel.addView(cancel, cp);
        cancel.setOnClickListener(new OnClickListener() { public void onClick(View v) { close(); } });

        field1.setOnEditorActionListener(actionListener);
        field2.setOnEditorActionListener(actionListener);
        applyFocus();
    }

    private GradientDrawable fieldBg() {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(Ui.dpf(6));
        d.setColor(0xFF2C2C2E);
        d.setStroke(0, 0);
        return d;
    }

    private GradientDrawable buttonBg(boolean on) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(Ui.dpf(6));
        d.setColor(on ? Ui.ACCENT : 0xFF3A3A3C);
        return d;
    }

    private EditText makeField(Context c, GradientDrawable bg) {
        EditText e = new EditText(c);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(0xFF8E8E93);
        e.setSingleLine(true);
        e.setTextSize(15f);
        e.setBackground(bg);
        e.setPadding(Ui.dp(12), Ui.dp(8), Ui.dp(12), Ui.dp(8));
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        return e;
    }

    private final TextView.OnEditorActionListener actionListener =
            new TextView.OnEditorActionListener() {
        public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                done(); return true;
            }
            return false;
        }
    };

    /** 单字段模式（兼容旧调用）。validateType: name / url / ua / text / key */
    void open(String t, String initial, String validateType, Cb callback) {
        pairMode = false;
        cb = callback; cb2 = null;
        setupCommon(t, validateType);
        titleView.setText(t == null ? "" : t);
        field1.setText(initial == null ? "" : initial);
        field1.setSelection(field1.length());
        field2.setVisibility(View.GONE);
        urlField = "url".equals(validateType);
        nameRequired = !"ua".equals(validateType) && !"key".equals(validateType)
                && !"text".equals(validateType);
        focus = 0;
        applyFocus();
        showAndIme();
    }

    /** 双字段模式：名称 + URL，同一弹窗。 */
    void openPair(String t, String nInit, String uInit, Cb2 callback) {
        pairMode = true;
        cb2 = callback; cb = null;
        setupCommon(t, "pair");
        titleView.setText(t == null ? "" : t);
        field1.setHint("名称");
        field1.setText(nInit == null ? "" : nInit);
        field2.setVisibility(View.VISIBLE);
        field2.setHint("URL（http:// 或 https://）");
        field2.setText(uInit == null ? "https://" : uInit);
        field1.setSelection(field1.length());
        urlField = true;
        nameRequired = true;
        focus = 0;
        applyFocus();
        showAndIme();
    }

    private void setupCommon(String t, String validateType) {
        errView.setText("");
        setVisibility(View.VISIBLE);
        field2.setInputType("url".equals(validateType) || "pair".equals(validateType)
                ? InputType.TYPE_TEXT_VARIATION_URI : InputType.TYPE_CLASS_TEXT);
    }

    private void showAndIme() {
        field1.postDelayed(new Runnable() {
            public void run() {
                field1.requestFocus();
                InputMethodManager im = (InputMethodManager) getContext()
                        .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (im != null) im.showSoftInput(field1, InputMethodManager.SHOW_IMPLICIT);
            }
        }, 120L);
    }

    private void applyFocus() {
        int max = pairMode ? 3 : 2;
        if (focus < 0) focus = 0;
        if (focus > max) focus = max;
        setFieldFocus(bgField1, focus == 0);
        setFieldFocus(bgField2, pairMode && focus == 1);
        bgOk.setColor(focus == (pairMode ? 2 : 1) ? Ui.ACCENT : 0xFF3A3A3C);
        ok.setTextColor(focus == (pairMode ? 2 : 1) ? 0xFF0A0A0B : Color.WHITE);
        bgCancel.setColor(focus == (pairMode ? 3 : 2) ? 0xFFFFFFFF : 0xFF3A3A3C);
        cancel.setTextColor(focus == (pairMode ? 3 : 2) ? 0xFF0A0A0B : Color.WHITE);
    }

    private void setFieldFocus(GradientDrawable d, boolean on) {
        d.setColor(on ? 0xFF3A3A3C : 0xFF2C2C2E);
        d.setStroke(on ? Ui.dp(2) : 0, on ? Ui.ACCENT : 0);
    }

    /** 校验：返回 null 表示通过，否则返回错误文案。 */
    private String validate() {
        String a = field1.getText().toString().trim();
        if (nameRequired && a.length() == 0) return "名称不能为空";
        if (pairMode) {
            String u = field2.getText().toString().trim();
            if (!isValidUrl(u)) return "URL 无效：请输入 http:// 或 https:// 开头的完整地址";
        } else if (urlField) {
            if (!isValidUrl(a)) return "URL 无效：请输入 http:// 或 https:// 开头的完整地址";
        }
        return null;
    }

    private static boolean isValidUrl(String s) {
        if (s == null || s.length() < 12) return false;
        String l = s.toLowerCase();
        if (!l.startsWith("http://") && !l.startsWith("https://")) return false;
        try {
            java.net.URL u = new java.net.URL(s);
            String host = u.getHost();
            return host != null && host.length() > 0 && host.contains(".")
                    && host.indexOf(' ') < 0;
        } catch (Exception e) {
            return false;
        }
    }

    void close() {
        InputMethodManager im = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(field1.getWindowToken(), 0);
        setVisibility(View.GONE);
        cb = null; cb2 = null;
    }

    private void done() {
        String err = validate();
        if (err != null) {
            errView.setText(err);
            focus = urlField && pairMode ? 1 : 0;
            applyFocus();
            return;
        }
        String a = field1.getText().toString().trim();
        String b = field2.getText().toString().trim();
        Cb saved = cb; Cb2 saved2 = cb2;
        close();
        if (saved2 != null) saved2.onDone(a, b);
        else if (saved != null) saved.onDone(a);
    }

    boolean handleKey(int keyCode, KeyEvent e) {
        int max = pairMode ? 3 : 2;
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                Cb saved = cb; Cb2 saved2 = cb2;
                close();
                if (saved != null) saved.onCancel();
                if (saved2 != null) saved2.onCancel();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                focus = Math.max(0, focus - 1); applyFocus(); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                focus = Math.min(max, focus + 1); applyFocus(); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                focus = (focus == max) ? max - 1 : 0; applyFocus(); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                focus = (focus < max) ? focus + 1 : max; applyFocus(); return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (focus <= (pairMode ? 1 : 0)) {
                    // 焦点在输入框：移到确定，避免与输入法确认冲突
                    focus = pairMode ? 2 : 1; applyFocus();
                } else if (focus == (pairMode ? 2 : 1)) done();
                else close();
                return true;
        }
        return false;
    }
}
