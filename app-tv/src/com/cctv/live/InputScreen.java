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
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * V10.29/V10.31：输入系统按 UHF IPA 表单语言重设计。
 *  - 标题栏：左侧橙色返回箭头 + 居中标题 + 分割线；
 *  - 字段标签在输入框上方（灰小字），输入框带 i.e./例如 占位符；
 *  - 底部单一主按钮（保存/确定）缩小并水平居中，面板高度按内容收缩；
 *  - 遥控器方向键在字段与按钮间移动焦点，确认键在字段时下移到按钮、在按钮时提交；
 *  - 提交前按类型校验：名称非空、URL 必须为合法 http(s) 地址；失败显示红字并保留输入。
 */
final class InputScreen extends FrameLayout {

    interface Cb { void onDone(String text); void onCancel(); }
    interface Cb2 { void onDone(String name, String url); void onCancel(); }
    /** V10.53：EPG 源专用回调，带偏移量（分钟）。 */
    interface Cb3 { void onDone(String name, String url, int offsetMin); void onCancel(); }

    private final LinearLayout panel;
    private final LinearLayout field1Row;
    private final LinearLayout epgOffsetRow;  // V10.58：EPG 偏移量「文字+调整按钮」同一行
    private final TextView titleView, label1, label2, label3, errView;
    private final EditText field1, field2;
    private final TextView stepper;   // V10.53：EPG 偏移量步进器（左右键 ±5 分钟）
    private boolean offsetAdjusting = false;  // V10.58：true=已进入调整模式，左右键才改数值
    private final TextView ok;
    private final GradientDrawable bgField1, bgField2, bgStep, bgOk;
    private final View divider;

    // V10.57：EPG 弹窗左右布局——名称/URL 两列并排（label 在上、输入框在下）。
    // 仅 epgMode 显示；其它模式用原有垂直字段，互不干扰。
    private final LinearLayout epgRow;      // 水平容器：两列
    private final TextView epgLabel1, epgLabel2;
    private final EditText epgField1, epgField2;
    private final GradientDrawable bgEpgField1, bgEpgField2;

    private Cb cb;
    private Cb2 cb2;
    private Cb3 cb3;
    private boolean pairMode = false;
    private boolean epgMode = false;   // V10.53：EPG 源模式（三字段：名称/URL/偏移量）
    private boolean rowLayout = false; // V10.58：左右布局（EPG 源 + 添加播放列表共用 epgRow 容器）
    private int offsetMin = 0;
    private boolean urlField = false;
    private boolean nameRequired = true;
    private int focus = 0;   // 字段索引 0/1/2，==字段数 时为主按钮
    /** V10.44/V10.54：软键盘遮挡时弹窗上移量（px），只保证焦点输入框露出。 */
    private int imeInset = 0;

    InputScreen(MainActivity a) {
        super(a);
        // V10.55：遮罩维持 E8。真因不是遮罩偏浅，而是焦点切到「确定」按钮后回落到
        // 底层设置页、把卡片画成焦点态白底；修复见下方 setFocusable 与 applyFocus 的 requestFocus。
        setBackgroundColor(0xE808080A);
        setVisibility(View.GONE);
        setClickable(true);
        // V10.55：自身可持有焦点，焦点切到「确定」按钮时由本 View 持焦，
        // 避免焦点回落到设置页导致底层卡片重绘为焦点态白底（看起来像背景溢出）
        setFocusable(true);
        setFocusableInTouchMode(true);

        // V10.31：垂直流式布局，软键盘 adjustResize 时控件自然排列，不再重叠。
        // 面板改为固定上限宽度并水平居中，减少右侧空白；高度由内容决定。
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        panel = col;
        GradientDrawable panelBg = new GradientDrawable();
        panelBg.setCornerRadius(Ui.dpf(16));
        panelBg.setColor(0xFF1C1C1E);
        panelBg.setStroke(Ui.dp(1), 0x20FFFFFF);
        panel.setBackground(panelBg);
        int panelWpx = Math.min(Ui.dp(520), Math.max(Ui.dp(280), (int) Ui.panelW(Ui.screenW)));
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(
                panelWpx, LayoutParams.WRAP_CONTENT);
        pp.gravity = Gravity.CENTER;
        addView(panel, pp);

        // 标题栏：橙色返回箭头 + 居中标题（同一水平行）
        FrameLayout bar = new FrameLayout(a);
        TextView back = new TextView(a);
        back.setText("‹");
        back.setTextColor(Ui.ACCENT);
        back.setTextSize(28f);
        back.setPadding(Ui.dp(12), 0, 0, 0);
        FrameLayout.LayoutParams bk = new FrameLayout.LayoutParams(Ui.dp(40), Ui.dp(40));
        bk.gravity = Gravity.LEFT | Gravity.CENTER_VERTICAL;
        bar.addView(back, bk);
        titleView = new TextView(a);
        titleView.setTextColor(Ui.ACCENT);
        titleView.setTextSize(16f);
        titleView.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams tp = new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, Ui.dp(40));
        tp.leftMargin = Ui.dp(40); tp.rightMargin = Ui.dp(40);
        bar.addView(titleView, tp);
        addRow(bar, Ui.dp(40), 0, 0, 0, 0);

        divider = new View(a);
        divider.setBackgroundColor(0x20FFFFFF);
        addRow(divider, 1, 0, Ui.dp(18), 0, Ui.dp(18));

        // 字段标签（灰小字）+ 输入框；V10.43：单字段模式输入框与「确定」合并到同一行，按钮在右侧
        label1 = makeLabel(a);
        addRow(label1, Ui.dp(18), Ui.dp(10), Ui.dp(18), 0, Ui.dp(18));
        bgField1 = fieldBg();
        field1 = makeField(a, bgField1);
        field1Row = new LinearLayout(a);
        field1Row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams f1p = new LinearLayout.LayoutParams(0, Ui.dp(40), 1f);
        field1Row.addView(field1, f1p);
        bgOk = buttonBg(false);
        ok = new TextView(a);
        ok.setText("保存");
        ok.setTextColor(Color.WHITE);
        ok.setBackground(bgOk);
        ok.setGravity(Gravity.CENTER);
        ok.setTextSize(14f);
        ok.setClickable(true);
        ok.setOnClickListener(new OnClickListener() { public void onClick(View v) { done(); } });
        LinearLayout.LayoutParams okInline = new LinearLayout.LayoutParams(Ui.dp(96), Ui.dp(40));
        okInline.leftMargin = Ui.dp(8);
        field1Row.addView(ok, okInline);
        addRow(field1Row, Ui.dp(40), Ui.dp(3), Ui.dp(18), 0, Ui.dp(18));

        label2 = makeLabel(a);
        addRow(label2, Ui.dp(18), Ui.dp(10), Ui.dp(18), 0, Ui.dp(18));
        bgField2 = fieldBg();
        field2 = makeField(a, bgField2);
        addRow(field2, Ui.dp(40), Ui.dp(3), Ui.dp(18), 0, Ui.dp(18));

        // V10.58/T11：EPG 偏移量——「文字 + 调整按钮」放同一行（标签左、按钮右），仅 epgMode 显示
        epgOffsetRow = new LinearLayout(a);
        epgOffsetRow.setOrientation(LinearLayout.HORIZONTAL);
        epgOffsetRow.setVisibility(View.GONE);
        label3 = makeLabel(a);
        label3.setText("EPG 偏移量");
        label3.setGravity(Gravity.CENTER_VERTICAL);
        epgOffsetRow.addView(label3, new LinearLayout.LayoutParams(Ui.dp(92), LayoutParams.MATCH_PARENT));
        bgStep = fieldBg();
        stepper = new TextView(a);
        stepper.setTextColor(Color.WHITE);
        stepper.setTextSize(14f);
        stepper.setBackground(bgStep);
        stepper.setGravity(Gravity.CENTER);
        stepper.setPadding(Ui.dp(10), Ui.dp(4), Ui.dp(10), Ui.dp(4));
        stepper.setVisibility(View.GONE);
        epgOffsetRow.addView(stepper, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        addRow(epgOffsetRow, Ui.dp(40), Ui.dp(10), Ui.dp(18), 0, Ui.dp(18));

        errView = new TextView(a);
        errView.setTextColor(0xFFFF8A70);
        errView.setTextSize(10.5f);
        errView.setPadding(0, Ui.dp(2), 0, Ui.dp(2));
        addRow(errView, Ui.dp(18), Ui.dp(4), Ui.dp(18), 0, Ui.dp(18));

        // V10.57：EPG 专用左右布局——每组「文字 + 输入框」各占一行（标签在左、输入框在右），
        // 插在 divider 之后(label1 之前)。两行垂直堆叠，与原上下布局的字段顺序一致。
        epgRow = new LinearLayout(a);
        epgRow.setOrientation(LinearLayout.VERTICAL);
        epgRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams epgRowP =
                new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        epgRowP.topMargin = Ui.dp(12);   // V10.57：分割线与首行留白，避免拥挤
        epgRowP.leftMargin = Ui.dp(18); epgRowP.rightMargin = Ui.dp(18);
        ((LinearLayout) panel).addView(epgRow, 2, epgRowP);
        epgLabel1 = makeLabel(a);
        epgLabel2 = makeLabel(a);
        bgEpgField1 = fieldBg(); bgEpgField2 = fieldBg();
        epgField1 = makeField(a, bgEpgField1);
        epgField2 = makeField(a, bgEpgField2);
        LinearLayout.LayoutParams rowP = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, Ui.dp(40));
        rowP.bottomMargin = Ui.dp(12);   // V10.57：名称行与 URL 行之间留白
        epgRow.addView(makeEpgFieldRow(epgLabel1, epgField1), rowP);
        LinearLayout.LayoutParams rowP2 = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, Ui.dp(40));
        rowP2.bottomMargin = Ui.dp(10);  // V10.57：URL 行与偏移量标题之间留白
        epgRow.addView(makeEpgFieldRow(epgLabel2, epgField2), rowP2);
        epgField1.setOnEditorActionListener(actionListener);
        epgField2.setOnEditorActionListener(actionListener);

        field1.setOnEditorActionListener(actionListener);
        field2.setOnEditorActionListener(actionListener);
        applyFocus();
    }

    /** 把“确定/保存”按钮挂到输入框右侧（单字段模式）。 */
    private void attachOkInline() {
        detachOk();
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(96), Ui.dp(40));
        p.leftMargin = Ui.dp(8);
        field1Row.addView(ok, p);
    }

    /** 把“确定/保存”按钮放到面板底部居中（双字段模式）。 */
    private void attachOkBottom() {
        detachOk();
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(150), Ui.dp(40));
        p.gravity = Gravity.CENTER_HORIZONTAL;
        p.topMargin = Ui.dp(10); p.bottomMargin = Ui.dp(16);
        panel.addView(ok, p);
    }

    private void detachOk() {
        View parent = (View) ok.getParent();
        if (parent instanceof LinearLayout) ((LinearLayout) parent).removeView(ok);
    }

    /** V10.57：EPG 左右布局的一行——左侧标签（定宽）+ 右侧输入框（占满余宽）。 */
    private LinearLayout makeEpgFieldRow(TextView label, EditText field) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(78), LayoutParams.MATCH_PARENT));
        field.setLayoutParams(new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        row.addView(label);
        row.addView(field);
        return row;
    }

    /** 当前使用的字段（左右布局用 epgField*，其余用 field*）。 */
    private EditText curField(int idx) {
        if (rowLayout) return idx == 0 ? epgField1 : epgField2;
        return idx == 0 ? field1 : field2;
    }
    private GradientDrawable curBg(int idx) {
        if (rowLayout) return idx == 0 ? bgEpgField1 : bgEpgField2;
        return idx == 0 ? bgField1 : bgField2;
    }

    /** 以 LinearLayout 规则添加一行（上/左/下/右 margin 单位 dp）。 */
    private void addRow(View v, int hPx, float mt, float ml, float mb, float mr) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, hPx);
        p.topMargin = Ui.dp(mt); p.bottomMargin = Ui.dp(mb);
        p.leftMargin = Ui.dp(ml); p.rightMargin = Ui.dp(mr);
        ((LinearLayout) panel).addView(v, p);
    }

    /** V10.31：固定宽度、水平居中的行（用于底部主按钮）。 */
    private void addCenteredRow(View v, int wPx, int hPx, float mt, float mb) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(wPx, hPx);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        p.topMargin = Ui.dp(mt); p.bottomMargin = Ui.dp(mb);
        ((LinearLayout) panel).addView(v, p);
    }

    private TextView makeLabel(Context c) {
        TextView t = new TextView(c);
        t.setTextColor(0xFF8E8E93);
        t.setTextSize(11f);
        t.setPadding(Ui.dp(2), 0, 0, 0);
        return t;
    }

    private GradientDrawable fieldBg() {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(Ui.dpf(8));
        d.setColor(0xFF2C2C2E);
        d.setStroke(0, 0);
        return d;
    }

    private GradientDrawable buttonBg(boolean on) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(Ui.dpf(10));
        d.setColor(on ? Ui.ACCENT : 0xFF3A3A3C);
        return d;
    }

    private EditText makeField(Context c, GradientDrawable bg) {
        EditText e = new EditText(c);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(0xFF6E6E73);
        e.setSingleLine(true);
        e.setTextSize(14f);
        e.setBackground(bg);
        e.setPadding(Ui.dp(10), Ui.dp(4), Ui.dp(10), Ui.dp(4));
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        return e;
    }

    private final TextView.OnEditorActionListener actionListener =
            new TextView.OnEditorActionListener() {
        public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                if (v == field1 && pairMode) { focus = 1; applyFocus(); }
                else done();
                return true;
            }
            return false;
        }
    };

    /** V10.44/V10.54：软键盘弹出时上移面板，只保证「当前焦点输入框」露出；收起后复位。 */
    void setImeInset(int px) {
        if (px < 0) px = 0;
        if (px == imeInset) return;
        imeInset = px;
        applyImeShift();
    }

    /**
     * V10.54：以焦点输入框的底部为基准，把它顶到键盘上方可见区。
     * 保存按钮在输入阶段用不到（结束输入键盘收起后自然露出），故不做整面板压缩。
     */
    private void applyImeShift() {
        if (panel == null) return;
        if (imeInset <= 0) { panel.setTranslationY(0f); return; }
        // 当前正在输入的字段：focus==0 → field1，其余输入框字段 → field2
        EditText active = null;
        if ((pairMode || epgMode)) {
            if (focus == 0) active = curField(0);
            else if (focus == 1) active = curField(1);
        } else {
            active = field1;
        }
        if (active == null || active.getVisibility() != View.VISIBLE) return;

        // 面板顶部当前位置（未平移前的真实位置 = getTop - 现有 translationY）
        float panelTopBase = panel.getTop() - panel.getTranslationY();
        // 焦点输入框底部相对面板顶部的偏移（含其所在行的 margin）
        float fieldBottomInPanel = active.getBottom() - panel.getTop();
        float fieldBottomBase = panelTopBase + fieldBottomInPanel;
        // 键盘上沿之上留 10dp 余量
        float targetBottom = getHeight() - imeInset - Ui.dpf(10);
        float shift = fieldBottomBase - targetBottom;
        if (shift < 0) shift = 0;
        // 面板顶部最多上移到屏幕顶留 4dp
        float maxShift = Math.max(0f, panelTopBase - Ui.dpf(4));
        if (shift > maxShift) shift = maxShift;
        panel.setTranslationY(-shift);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        applyImeShift();
    }

    /** 单字段模式（兼容旧调用）。validateType: name / url / ua / text / key */
    void open(String t, String initial, String validateType, Cb callback) {
        open(t, initial, validateType, null, callback);
    }

    /** V10.44：可自定义主按钮文案（如搜索页显示「搜索」）。 */
    void open(String t, String initial, String validateType, String okLabel, Cb callback) {
        open(t, initial, validateType, okLabel, callback, true);
    }

    /** V10.45：showLabel=false 时不显示输入框上方的提示文字（标题栏已有相同文字时避免重复）。 */
    void open(String t, String initial, String validateType, String okLabel,
              Cb callback, boolean showLabel) {
        pairMode = false;
        cb = callback; cb2 = null;
        setupCommon(t, validateType);
        titleView.setText(t == null ? "" : t);
        label1.setText(t == null ? "请输入" : t);
        label1.setVisibility(showLabel ? View.VISIBLE : View.GONE);
        label2.setVisibility(View.GONE);
        field1.setVisibility(View.VISIBLE);
        field2.setVisibility(View.GONE);
        field1.setHint(hintFor(validateType));
        field1.setText(initial == null ? "" : initial);
        field1.setSelection(field1.length());
        ok.setText(okLabel == null || okLabel.length() == 0 ? "确定" : okLabel);
        attachOkInline();
        urlField = "url".equals(validateType);
        nameRequired = !"ua".equals(validateType) && !"key".equals(validateType)
                && !"text".equals(validateType);
        focus = 0;
        applyFocus();
        showAndIme();
    }

    /** V10.55：单字段弹窗，输入框上方提示文字自定义（Header 编辑页显示格式说明，其余字段可传 null 走隐藏）。 */
    void openWithHint(String t, String initial, String validateType, String hint, Cb callback) {
        boolean hasHint = hint != null && hint.length() > 0;
        open(t, initial, validateType, null, callback, hasHint);
        if (hasHint) label1.setText(hint);
    }

    /** 双字段模式：名称 + URL，同一页面（UHF 表单）。V10.58：改左右布局（每组文字+输入框一行）。 */
    void openPair(String t, String nInit, String uInit, Cb2 callback) {
        pairMode = true;
        rowLayout = true;   // V10.58：复用左右布局容器
        cb2 = callback; cb = null; cb3 = null;
        setupCommon(t, "pair");
        titleView.setText(t == null ? "" : t);
        epgLabel1.setText("名称");
        epgLabel2.setText("URL 地址");
        epgRow.setVisibility(View.VISIBLE);
        label1.setVisibility(View.GONE);
        field1Row.setVisibility(View.GONE);
        label2.setVisibility(View.GONE);
        field2.setVisibility(View.GONE);
        epgOffsetRow.setVisibility(View.GONE);   // 添加播放列表无偏移量行
        epgField1.setHint("例如：我的节目源");
        epgField2.setHint("i.e. https://example.com/list.m3u8");
        epgField1.setText(nInit == null ? "" : nInit);
        epgField2.setText(uInit == null ? "https://" : uInit);
        epgField1.setSelection(epgField1.length());
        ok.setText("保存");
        attachOkBottom();
        urlField = true;
        nameRequired = true;
        focus = 0;
        applyFocus();
        showAndIme();
    }

    /** V10.53：EPG 源专用模式——名称 + URL + 偏移量步进器（默认 0，±5 分钟），同一页面。 */
    void openEpgPair(String t, String nInit, String uInit, int offset, Cb3 callback) {
        epgMode = true;
        pairMode = true;
        rowLayout = true;   // V10.58：EPG 源也走左右布局
        cb3 = callback; cb2 = null; cb = null;
        offsetMin = Sources.EpgSource.clampOffset(offset);
        setupCommon(t, "pair");
        titleView.setText(t == null ? "" : t);
        // V10.57：左右布局——名称列 + URL 列并排，隐藏原垂直字段
        epgLabel1.setText("名称");
        epgLabel2.setText("URL 地址");
        epgRow.setVisibility(View.VISIBLE);
        label1.setVisibility(View.GONE);
        field1Row.setVisibility(View.GONE);
        label2.setVisibility(View.GONE);
        field2.setVisibility(View.GONE);
        epgOffsetRow.setVisibility(View.VISIBLE);
        stepper.setVisibility(View.VISIBLE);
        offsetAdjusting = false;
        refreshStepper();
        epgField1.setHint("例如：我的节目源");
        epgField2.setHint("i.e. https://example.com/epg.xml");
        epgField1.setText(nInit == null ? "" : nInit);
        epgField2.setText(uInit == null ? "https://" : uInit);
        epgField1.setSelection(epgField1.length());
        ok.setText("保存");
        attachOkBottom();
        urlField = true;
        nameRequired = true;
        focus = 0;
        applyFocus();
        showAndIme();
    }

    private void refreshStepper() {
        // V10.58/T11：调整模式下用橙色高亮提示用户左右键已激活
        stepper.setText(offsetAdjusting
                ? "<    " + offsetMin + " 分钟    >"
                : "−        " + offsetMin + " 分钟        +");
        stepper.setTextColor(offsetAdjusting ? Ui.ACCENT : Color.WHITE);
    }

    private static String hintFor(String type) {
        if ("url".equals(type)) return "i.e. https://example.com/list.m3u8";
        if ("ua".equals(type)) return "i.e. VLC/3.0.18 LibVLC/3.0.18";
        return "请输入";
    }

    private void setupCommon(String t, String validateType) {
        errView.setText("");
        setVisibility(View.VISIBLE);
        int it = "url".equals(validateType) || "pair".equals(validateType)
                ? InputType.TYPE_TEXT_VARIATION_URI : InputType.TYPE_CLASS_TEXT;
        field2.setInputType(it);
        epgField2.setInputType(it);
        if (!rowLayout) {
            // V10.58：非左右布局模式（单字段 open）恢复垂直字段布局，隐藏左右布局行
            epgRow.setVisibility(View.GONE);
            label1.setVisibility(View.VISIBLE);
            field1Row.setVisibility(View.VISIBLE);
            label2.setVisibility(View.VISIBLE);
            field2.setVisibility(View.VISIBLE);
        }
    }

    private void showAndIme() {
        curField(0).postDelayed(new Runnable() {
            public void run() {
                if (focus == 0) curField(0).requestFocus();
                showIme(curField(focus <= 1 ? focus : 0));
            }
        }, 120L);
    }

    /** V10.44：显式弹出软键盘（进入输入状态）。 */
    private void showIme(EditText f) {
        if (f == null) return;
        InputMethodManager im = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.showSoftInput(f, InputMethodManager.SHOW_IMPLICIT);
        pokeIme();
    }

    private void pokeIme() {
        if (getContext() instanceof MainActivity) ((MainActivity) getContext()).pokeIme();
    }

    private int fieldCount() { return epgMode ? 3 : (pairMode ? 2 : 1); }

    private void applyFocus() {
        int max = fieldCount();   // ==字段数为按钮
        if (focus < 0) focus = 0;
        if (focus > max) focus = max;
        setFieldFocus(curBg(0), focus == 0);
        setFieldFocus(curBg(1), pairMode && focus == 1);
        setFieldFocus(bgStep, epgMode && focus == 2);
        boolean onBtn = focus == max;
        bgOk.setColor(onBtn ? Ui.ACCENT : 0xFF3A3A3C);
        ok.setTextColor(onBtn ? 0xFF0A0A0B : Color.WHITE);
        if (onBtn || (epgMode && focus == 2)) {
            hideIme();
            // 焦点在按钮/步进器时不再让输入框持有焦点，避免字母键误输入；
            // V10.55：由本弹窗 View 接管焦点，防止焦点回落到设置页画出焦点态白卡片（背景溢出）
            curField(0).clearFocus();
            curField(1).clearFocus();
            requestFocus();
        } else {
            EditText f = curField(focus);
            if (f.getVisibility() == View.VISIBLE) f.requestFocus();
        }
        // V10.54：焦点在输入框间切换时，按新焦点重新对齐键盘上沿
        if (imeInset > 0 && !onBtn && !(epgMode && focus == 2)) {
            panel.post(new Runnable() {
                public void run() { applyImeShift(); }
            });
        }
    }

    private void setFieldFocus(GradientDrawable d, boolean on) {
        d.setColor(on ? 0xFF3A3A3C : 0xFF2C2C2E);
        d.setStroke(on ? Ui.dp(2) : 0, on ? Ui.ACCENT : 0);
    }

    private void hideIme() {
        InputMethodManager im = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(curField(0).getWindowToken(), 0);
        pokeIme();
    }

    /** 校验：返回 null 表示通过，否则返回错误文案。 */
    private String validate() {
        String a = curField(0).getText().toString().trim();
        if (nameRequired && a.length() == 0) return "名称不能为空";
        if (pairMode) {
            String u = curField(1).getText().toString().trim();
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
        hideIme();
        setVisibility(View.GONE);
        cb = null; cb2 = null; cb3 = null;
        epgMode = false;
        pairMode = false;
        rowLayout = false;
        epgRow.setVisibility(View.GONE);
        epgOffsetRow.setVisibility(View.GONE);
        stepper.setVisibility(View.GONE);
        offsetAdjusting = false;
    }

    private void done() {
        String err = validate();
        if (err != null) {
            errView.setText(err);
            focus = urlField && pairMode ? 1 : 0;
            applyFocus();
            return;
        }
        // V10.57：close() 会清 epgMode，须在 close 之前读取当前布局的字段值
        String a = curField(0).getText().toString().trim();
        String b = curField(1).getText().toString().trim();
        Cb saved = cb; Cb2 saved2 = cb2; Cb3 saved3 = cb3;
        int off = offsetMin;
        close();
        if (saved3 != null) saved3.onDone(a, b, off);
        else if (saved2 != null) saved2.onDone(a, b);
        else if (saved != null) saved.onDone(a);
    }

    /**
     * 遥控器按键（V10.44 交互修正）：
     *  - 字段上按确定：进入输入状态（弹出软键盘，光标可在字段内左右移动）；
     *  - 同一行输入框+按钮：光标到最右继续右移 → 焦点跳到右侧按钮；按钮上左键回输入框；
     *  - 返回键：先结束输入状态（收起键盘、焦点移到按钮），再按才关闭弹窗；
     *  - 双字段模式：上下键在字段与底部按钮间移动。
     * 返回 true 表示已消费（Activity 不再交给输入法）。
     */
    boolean handleKey(int keyCode, KeyEvent e) {
        int max = fieldCount();
        // V10.58/T1：统一所有输入框的光标逻辑——单/双字段都用当前焦点字段做「到边缘再跳焦点」判断。
        // 原实现仅 pairMode 才取 cur，单字段模式 cur=null，光标到右边缘不会跳到按钮。
        // epgMode focus==2 是偏移量步进器，已在上方单独处理左右±5。
        EditText cur = (focus < max) ? curField(focus) : null;
        // V10.58/T11：EPG 偏移量步进器——焦点在按钮上先按「确定」进入调整模式，
        // 进入后左右键才 ±5 分钟；按「返回」退出调整模式（不收起整个弹窗）。
        if (epgMode && focus == 2) {
            if (offsetAdjusting) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    offsetMin = Sources.EpgSource.clampOffset(offsetMin - 5);
                    refreshStepper();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    offsetMin = Sources.EpgSource.clampOffset(offsetMin + 5);
                    refreshStepper();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    offsetAdjusting = false;
                    refreshStepper();
                    return true;
                }
            }
            // 未进入调整模式：左右键不吞（留给上下切换），确定键在下方 CENTER 分支进入调整
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                return true;   // 步进器上左右键不移动焦点，也不改数值
            }
        }
        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK: {
                if (focus < max) {
                    // 先结束输入状态：收起软键盘并把焦点移到确定/保存按钮
                    focus = max;
                    applyFocus();
                    return true;
                }
                Cb saved = cb; Cb2 saved2 = cb2; Cb3 saved3 = cb3;
                close();
                if (saved != null) saved.onCancel();
                if (saved2 != null) saved2.onCancel();
                if (saved3 != null) saved3.onCancel();
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_UP:
                if (pairMode) { focus = Math.max(0, focus - 1); applyFocus(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (pairMode) { focus = Math.min(max, focus + 1); applyFocus(); }
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (focus == max) {
                    // 从按钮回到输入框（不自动弹键盘，方向键可继续移动光标）
                    focus = epgMode ? 2 : max - 1;   // V10.57：EPG 按钮上方是步进器
                    applyFocus();
                    return true;
                }
                if (pairMode && focus == 1 && cur != null
                        && cur.getSelectionStart() <= 0 && cur.getSelectionEnd() <= 0) {
                    focus = 0;
                    curField(0).requestFocus();
                    applyFocus();
                    return true;
                }
                return false;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (focus == max) return true;
                if (cur != null) {
                    int selEnd = cur.getSelectionEnd();
                    int len = cur.getText().length();
                    boolean atEnd = selEnd >= len && cur.getSelectionStart() == selEnd;
                    if (atEnd) {
                        if (!pairMode) {
                            // 同一行布局：光标在末尾继续右移 → 焦点到右侧按钮
                            focus = max;
                            applyFocus();
                            return true;
                        }
                        if (focus == 0) {
                            focus = 1;
                            curField(1).requestFocus();
                            applyFocus();
                            return true;
                        }
                        focus = max;
                        applyFocus();
                        return true;
                    }
                }
                return false;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (epgMode && focus == 2) {
                    // V10.58/T11：第一次确定进入调整模式（左右键改数值），再按确定才到保存按钮
                    if (!offsetAdjusting) {
                        offsetAdjusting = true;
                        refreshStepper();
                    } else {
                        offsetAdjusting = false;
                        focus = max;
                        applyFocus();
                    }
                    return true;
                }
                if (focus < max) {
                    // 进入输入状态：弹出软键盘，焦点留在输入框
                    EditText f = curField(focus == 0 ? 0 : 1);
                    f.requestFocus();
                    applyFocus();
                    showIme(f);
                } else {
                    done();
                }
                return true;
            default:
                return false;
        }
    }
}
