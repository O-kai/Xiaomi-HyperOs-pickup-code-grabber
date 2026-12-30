package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 桌面 / 负一屏组件设置页的公共基类（P2-5 拆分：两端原先各有一份完全相同的实现）。
 *
 * <p>只把真正共用的外观设置、预览抓背景、无障碍引导与主题分段上移；
 * 两端不同的预览渲染（单卡 / 双页）与偏好存储由子类实现。
 */
abstract class WidgetSettingsBaseActivity extends Activity {

    protected static final int FONT_SMALL = 0;
    protected static final int FONT_NORMAL = 1;
    protected static final int FONT_LARGE = 2;
    protected static final int SHOW_PENDING = 0;
    protected static final int SHOW_ALL = 1;
    protected static final int REQ_BACKDROP = 1001;
    protected static final int SCROLL_ID = 0x0A0A0001;

    protected UiKit.Palette P;
    protected LinearLayout fontSeg;
    protected LinearLayout rowsSeg;
    protected String tempPalette;
    protected int tempColor;
    protected LinearLayout paletteBox;
    protected LinearLayout paletteRow;
    protected LinearLayout settingsCard;
    protected LinearLayout bgSeg;
    protected LinearLayout alphaStrip;
    protected TextView alphaHeadValue;
    protected TextView paletteValueText;
    protected LinearLayout colorPanel;
    protected final List<View> colorCells = new ArrayList<>();
    protected final List<TextView> alphaChips = new ArrayList<>();
    protected TextView paletteArrow;
    protected boolean paletteOpen;
    protected UiKit.Switch placeSwitch;
    protected UiKit.Switch codeSwitch;
    protected LinearLayout placeRow;
    protected LinearLayout rootView;
    protected View previewDock;
    protected int screenW, screenH;
    protected WidgetPlacement placement;
    protected boolean realigning = false;
    protected boolean previewOnDesktop = false;
    protected boolean resumeChecked = false;
    protected boolean recalibrateOnResume = false;

    // ===== 子类必须提供的偏好 / Provider / 预览差异 =====
    protected abstract int prefFontLevel();
    protected abstract void prefSetFontLevel(int level);
    protected abstract String prefTheme();
    protected abstract void prefSetTheme(String v);
    protected abstract int prefShowMode();
    protected abstract void prefSetShowMode(int mode);
    protected abstract boolean prefShowCode();
    protected abstract String prefPalette();
    protected abstract void prefSetPalette(String v);
    protected abstract int prefCustomColor();
    protected abstract void prefSetCustomColor(int color);
    protected abstract int prefAlphaIndex();
    protected abstract int[] prefAlphaSteps();
    protected abstract String[] prefAlphaNames();
    protected abstract void prefSetAlphaPct(int pct);
    protected abstract boolean prefIsLightTheme();
    protected abstract int[] prefRampOf(String key, int color);
    protected abstract void prefRefreshWidget();
    protected abstract int fg(int alpha);
    protected abstract int paletteTint();
    protected abstract void applyPreviewCardBackground();
    protected abstract void refreshPreview();
    protected abstract View buildPreviewDock(WidgetPlacement pl, boolean onDesktop, int screenW, int screenH);

    protected void pickTempColor(int color) {
        tempPalette = "custom";
        tempColor = color;
        paintColorCells(colorCells, tempColor);
        refreshPreview();        // 只动预览，不落盘
        refreshPaletteTint();    // 配色行的小字和透明度文字跟着变
    }

    protected void paintColorCells(java.util.List<View> cells, int selected) {
        WidgetAppearanceUi.paintColorCells(this, P, cells, selected);
    }

    protected void toggleColorPanel() {
        if (colorPanel == null) return;
        boolean open = colorPanel.getVisibility() != View.VISIBLE;
        if (settingsCard != null) {
            android.transition.TransitionManager.beginDelayedTransition(
                    settingsCard, new android.transition.AutoTransition().setDuration(180));
        }
        colorPanel.setVisibility(open ? View.VISIBLE : View.GONE);
        if (open) {
            // 打开时按「当前自定义色」把色盘画好，但**不**改预览：
            // 用户还没点，没理由让预览先跳到一个他没选的颜色。
            paintColorCells(colorCells, prefCustomColor());
        } else if (tempPalette != null) {
            tempPalette = null;
            refreshPreview();
            refreshPaletteTint();
        }
    }

    protected void confirmTempColor() {
        if (tempPalette != null) {
            prefSetCustomColor(tempColor);
            prefSetPalette("custom");
        }
        tempPalette = null;
        applyToWidget();
        // 收起色盘和配色区 —— 和原来 recreate 之后折叠态一致，也是「选完了」的反馈
        if (colorPanel != null) colorPanel.setVisibility(View.GONE);
        paletteOpen = false;
        if (paletteBox != null) paletteBox.setVisibility(View.GONE);
        refreshPaletteRow();
        refreshPaletteTint();
        refreshPreview();
    }

    protected View buildAlphaStrip() {
        alphaStrip = new LinearLayout(this);
        alphaStrip.setOrientation(LinearLayout.HORIZONTAL);
        fillAlphaStrip();
        return alphaStrip;
    }

    protected void fillAlphaStrip() {
        WidgetAppearanceUi.fillAlphaStrip(this, P, alphaStrip, alphaChips,
                prefAlphaIndex(), prefAlphaSteps(), prefAlphaNames(),
                prefIsLightTheme(), paletteTint(), this::pickAlpha);
    }

    protected void pickAlpha(int idx) {
        if (idx < 0 || idx >= prefAlphaSteps().length) return;
        if (prefAlphaIndex() == idx) return;   // 点的是当前档，什么都不用做
        prefSetAlphaPct(prefAlphaSteps()[idx]);
        applyToWidget();
        applyPreviewCardBackground();
        if (alphaHeadValue != null) {
            alphaHeadValue.setText(prefAlphaNames()[prefAlphaIndex()]);
        }
        // 这一拍正在分发这条里某个色块的点击事件，重画要延后
        if (alphaStrip != null) alphaStrip.post(this::fillAlphaStrip);
    }

    protected int alphaChipColor(int pct) {
        return WidgetThemeMath.alphaChipColor(prefIsLightTheme(), pct);
    }

    protected int paletteIndex() {
        return WidgetThemeMath.paletteIndex(currentPaletteKey());
    }

    protected String paletteKey(int idx) {
        return WidgetThemeMath.paletteKey(idx);
    }

    protected String currentPaletteKey() {
        return tempPalette != null ? tempPalette : prefPalette();
    }

    protected int currentCustomColor() {
        return (tempPalette != null && "custom".equals(tempPalette))
                ? tempColor : prefCustomColor();
    }

    protected String paletteLabel() {
        return WidgetThemeMath.paletteLabel(currentPaletteKey(), currentCustomColor());
    }

    protected CharSequence paletteSubText() {
        int[] pal = prefRampOf(currentPaletteKey(), currentCustomColor());
        int dot = (pal != null && pal.length > 0) ? (pal[0] | 0xFF000000) : fg(0xFF);
        android.text.SpannableString sp =
                new android.text.SpannableString("■ " + paletteLabel());
        sp.setSpan(new android.text.style.ForegroundColorSpan(dot), 0, 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
    }

    protected TextView findRowSubText(LinearLayout row) {
        for (int i = 0; i < row.getChildCount(); i++) {
            View v = row.getChildAt(i);
            if (!(v instanceof LinearLayout)) continue;
            LinearLayout col = (LinearLayout) v;
            if (col.getChildCount() >= 2 && col.getChildAt(1) instanceof TextView) {
                return (TextView) col.getChildAt(1);
            }
        }
        return null;
    }

    protected void refreshPaletteTint() {
        if (paletteValueText != null) paletteValueText.setText(paletteSubText());
        int[] steps = prefAlphaSteps();
        for (int i = 0; i < alphaChips.size() && i < steps.length; i++) {
            alphaChips.get(i).setTextColor(readableOn(paletteTint(), alphaChipBg(steps[i])));
        }
    }

    protected int alphaChipBg(int pct) {
        return WidgetThemeMath.alphaChipBg(prefIsLightTheme(), pct);
    }

    protected static int readableOn(int fg, int bg) {
        return WidgetThemeMath.readableOn(fg, bg);
    }

    protected int themeIndex() {
        String t = prefTheme();
        return "light".equals(t) ? 1 : "system".equals(t) ? 2 : 0;
    }

    protected String themeLabel() {
        int i = themeIndex();
        if (i == 1) return "浅色";
        if (i == 2) {
            return "跟随系统（当前"
                    + (prefIsLightTheme() ? "浅色" : "深色") + "）";
        }
        return "深色";
    }

    protected void realign() {
        if (realigning) return;
        realigning = true;
        // 这里以前会弹「正在重新校准…」的 Toast：它正好停在屏幕下方，
        // 450ms 后的截图会把它一起拍进背景图，预览底部就多出一条灰条。
        // 抓取页本身会闪一下，够当反馈了，不再用 Toast。

        new Thread(() -> {
            WidgetPlacement p = null;
            try {
                p = WidgetPlacement.remeasure(this);
            } catch (Throwable t) {
                android.util.Log.w("PICKUPDEBUG", "realign 读位置失败: " + t);
            }
            final WidgetPlacement got = p;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    realigning = false;
                    return;
                }
                if (got == null) {
                    Toast.makeText(this,
                            "没读到桌面位置（需要 root 或无障碍权限），先按原有位置更新背景",
                            Toast.LENGTH_LONG).show();
                    captureBackdrop();
                    return;
                }
                // 把这次算出的矩形直接带给抓取页，避免它再读一次缓存读到别的值
                WidgetBackdrop.setPending(got);

                boolean exact = got.fromLauncher || got.fromCalib;
                if (!exact && a11yEnabled()) {
                    // 服务开着，但这一刻桌面不在前台、还没读到 → 回桌面停一下就好
                    Toast.makeText(this,
                            "位置还是估算的：回桌面停一秒再进来，就能对上",
                            Toast.LENGTH_LONG).show();
                    captureBackdrop();
                    return;
                }
                if (!exact) {
                    // 没有标定、服务也关着：这才是真的需要用户开权限的场景。
                    // 不直接抓背景 —— 先让他决定，免得抓完再弹窗、页面又被重建。
                    realigning = false;
                    showA11yDialog(() -> {
                        realigning = true;
                        captureBackdrop();
                    });
                    return;
                }
                // 走到这里交给抓取页；回来后整页 recreate，realigning 自然复位
                captureBackdrop();
            });
        }, "realign").start();
    }

    protected void refreshSubordinateRows() {
        boolean on = prefShowCode();
        if (placeRow != null) {
            placeRow.setAlpha(on ? 1f : 0.4f);
        }
        if (placeSwitch != null) {
            placeSwitch.setEnabled(on);
        }
    }

    protected void togglePalette() {
        paletteOpen = !paletteOpen;
        if (settingsCard != null) {
            android.transition.TransitionManager.beginDelayedTransition(
                    settingsCard, new android.transition.AutoTransition()
                            .setDuration(180));
        }
        paletteBox.setVisibility(paletteOpen ? View.VISIBLE : View.GONE);
        if (!paletteOpen) {
            if (colorPanel != null) colorPanel.setVisibility(View.GONE);
            if (tempPalette != null) {
                tempPalette = null;
                refreshPreview();
                refreshPaletteTint();
            }
        }
    }

    protected View buildPaletteChips() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        paletteRow = new LinearLayout(this);
        paletteRow.setOrientation(LinearLayout.HORIZONTAL);
        paletteRow.setPadding(0, dp(2), 0, dp(8));
        fillPaletteRow();
        box.addView(paletteRow);

        box.addView(buildColorPanel());
        return box;
    }

    protected void fillPaletteRow() {
        if (paletteRow == null) return;
        paletteRow.removeAllViews();
        String cur = currentPaletteKey();
        boolean single = "single".equals(cur) || "custom".equals(cur);
        addPaletteChip(paletteRow, "单色", null, single, 0.72f, this::toggleColorPanel);
        addPaletteChip(paletteRow, "雨后彩虹", new int[]{0xFFFF9EC4, 0xFFC6A8FF},
                "rainbow".equals(cur), 1f, () -> selectPalette("rainbow"));
        addPaletteChip(paletteRow, "夏日夕阳", new int[]{0xFFFFB067, 0xFFFFD54A},
                "sunset".equals(cur), 1f, () -> selectPalette("sunset"));
        addPaletteChip(paletteRow, "极光夜空", new int[]{0xFF7BE0A6, 0xFFC9A2FF},
                "aurora".equals(cur), 1f, () -> selectPalette("aurora"));
        addPaletteChip(paletteRow, "樱花初雪", new int[]{0xFFFFC2D8, 0xFFDCC6EC},
                "sakura".equals(cur), 1f, () -> selectPalette("sakura"));
    }

    protected void refreshPaletteRow() {
        if (paletteRow == null) return;
        paletteRow.post(this::fillPaletteRow);
    }

    protected View buildColorPanel() {
        colorPanel = WidgetAppearanceUi.buildColorPanel(this, P, colorCells,
                prefCustomColor(), this::pickTempColor, this::toggleColorPanel, this::confirmTempColor);
        return colorPanel;
    }

    protected void addPaletteChip(LinearLayout row, String label, int[] gradient,
                                boolean selected, float weight, Runnable onClick) {
        WidgetAppearanceUi.addPaletteChip(this, P, row, label, gradient, selected, weight, onClick);
    }

    protected void selectPalette(String key) {
        prefSetPalette(key);
        applyToWidget();
        // 之前可能正停在「挑自定义色」的临时态上：这次选了预设，临时值要作废，
        // 否则 currentPaletteKey() 还返回临时色，预览会继续画那个颜色。
        tempPalette = null;
        if (colorPanel != null) colorPanel.setVisibility(View.GONE);
        refreshPaletteRow();
        refreshPaletteTint();
        refreshPreview();
    }

    protected View sectionHead(String title, String value) {
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(0, dp(10), 0, dp(8));
        h.addView(UiKit.text(this, title, 14f, P.navInk),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (value != null) {
            h.addView(UiKit.text(this, value, 12f, P.muteInk));
        }
        return h;
    }

    protected void applyDockInsets(View dock) {
        int nav = navBarHeightPx();
        int bottom = Math.max(dp(20), nav > 0 ? nav + dp(10) : dp(30));
        if (dock.getPaddingBottom() != bottom) {
            dock.setPadding(dock.getPaddingLeft(), dock.getPaddingTop(),
                    dock.getPaddingRight(), bottom);
        }
    }

    protected int navBarHeightPx() {
        int nav = 0;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsets in = getWindowManager()
                        .getCurrentWindowMetrics().getWindowInsets();
                if (in != null) {
                    nav = in.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom;
                }
            }
        } catch (Throwable ignored) { }
        if (nav == 0) {
            try {
                int id = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
                if (id > 0) nav = getResources().getDimensionPixelSize(id);
            } catch (Throwable ignored) { }
        }
        return nav;
    }

    protected void showA11yDialog() {
        showA11yDialog(null);
    }

    protected void showA11yDialog(Runnable onUseEstimate) {
        if (isFinishing() || isDestroyed()) return;

        if (a11yEnabled()) {
            // 已经开了、只是服务还没读到桌面：这时候再引导去开权限只会让人困惑
            UiKit.dialog(this, P, R.drawable.ic_pin, "已经开启，还差一步",
                    "「取件码助手 - 桌面位置读取」是开着的，但刚才桌面被这个页面盖住，"
                            + "服务读不到它。\n\n"
                            + "回桌面看一眼再回来（或点右上角「重新校准」前先回一次桌面），"
                            + "预览就会按实际位置对齐。",
                    (View) null,
                    UiKit.primary("知道了", () -> { }));
            return;
        }

        UiKit.dialog(this, P, R.drawable.ic_pin, "让预览和桌面完全对齐",
                "现在的位置是按桌面网格估算的，可能偏几十像素。\n\n"
                        + "「取件码助手 - 桌面位置读取」是系统的无障碍服务，只读桌面窗口里"
                        + "我们自己这个组件的位置和尺寸，不读其它应用的内容，也不替你执行任何操作。\n\n"
                        + "开启后按桌面实际位置对齐；不开启也能用 —— 已经存下的网格参数仍然有效，"
                        + "但换主题、改桌面网格之后会失准。",
                (View) null,
                UiKit.ghost("先用估算", () -> {
                    if (onUseEstimate != null) onUseEstimate.run();
                }),
                UiKit.primary("去开启", () -> {
                    recalibrateOnResume = true;
                    openA11ySettings();
                }));
    }

    protected void openA11ySettings() {
        try {
            startActivity(new android.content.Intent(
                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(this, "打不开系统设置，请到「设置 → 无障碍」里手动开启",
                    Toast.LENGTH_LONG).show();
        }
    }

    protected boolean a11yEnabled() {
        try {
            android.view.accessibility.AccessibilityManager am =
                    (android.view.accessibility.AccessibilityManager)
                            getSystemService(ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            for (android.accessibilityservice.AccessibilityServiceInfo info
                    : am.getEnabledAccessibilityServiceList(
                            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)) {
                android.content.pm.ResolveInfo ri = info.getResolveInfo();
                if (ri != null && ri.serviceInfo != null
                        && getPackageName().equals(ri.serviceInfo.packageName)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    protected void captureBackdrop() {
        try {
            android.util.Log.d("PICKUPDEBUG", "captureBackdrop: 启动抓取页");
            startActivityForResult(
                    new android.content.Intent(this, BackdropCaptureActivity.class), REQ_BACKDROP);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开抓取页：" + t, Toast.LENGTH_LONG).show();
        }
    }

    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_BACKDROP) {
            // v4.2.1：以前靠整页 recreate 把这个标志位「自然复位」，
            // 现在不重建页面了，得手动清 —— 否则「重新校准」点过一次就再用不了，
            // onResume 里的位置检查也会被它一直挡住。
            realigning = false;
            if (resultCode == RESULT_OK) rebuildPreviewDock();
            else Toast.makeText(this,
                    "没抓到背景（可能需要 root 授权），可以再试一次", Toast.LENGTH_LONG).show();
        }
    }

    protected void rebuildPreviewDock() {
        if (rootView == null || previewDock == null) return;
        int index = rootView.indexOfChild(previewDock);
        if (index < 0) return;

        boolean onDesktop = WidgetPlacement.hasWidget(this);
        previewOnDesktop = onDesktop;
        WidgetPlacement pl = onDesktop ? WidgetPlacement.cached(this) : null;
        if (pl == null) pl = WidgetPlacement.fallback(this);
        placement = pl;

        rootView.removeViewAt(index);
        previewDock = buildPreviewDock(pl, onDesktop, screenW, screenH);
        rootView.addView(previewDock, index);
        refreshPreview();
    }

    protected int statusBarHeight() {
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) { }
        return dp(28);
    }

    protected void rebuildSegments() {
        if (fontSeg != null) {
            fontSeg.removeAllViews();
            int level = prefFontLevel();
            addSeg(fontSeg, "小", level == FONT_SMALL, () -> {
                prefSetFontLevel(FONT_SMALL);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
            addSeg(fontSeg, "标准", level == FONT_NORMAL, () -> {
                prefSetFontLevel(FONT_NORMAL);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
            addSeg(fontSeg, "大", level == FONT_LARGE, () -> {
                prefSetFontLevel(FONT_LARGE);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
        }
        if (bgSeg != null) {
            bgSeg.removeAllViews();
            String t = prefTheme();
            addSeg(bgSeg, "深色", "dark".equals(t), () -> pickTheme("dark"));
            addSeg(bgSeg, "浅色", "light".equals(t), () -> pickTheme("light"));
            addSeg(bgSeg, "跟随系统", "system".equals(t), () -> pickTheme("system"));
        }
        if (rowsSeg != null) {
            rowsSeg.removeAllViews();
            // v4.0.2：「显示内容」——待取件（默认）/ 全部信息（含已取件）
            int current = prefShowMode();
            addSeg(rowsSeg, "只看待取件", current == SHOW_PENDING, () -> {
                prefSetShowMode(SHOW_PENDING);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
            addSeg(rowsSeg, "全部信息", current == SHOW_ALL, () -> {
                prefSetShowMode(SHOW_ALL);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
        }
    }

    protected void pickTheme(String key) {
        if (key == null || key.equals(prefTheme())) return;
        prefSetTheme(key);
        applyToWidget();
        fillAlphaStrip();          // 七块色阶的底色/字色跟着深浅走
        applyPreviewCardBackground();
        refreshPreview();          // 预览行按新主题重新取色
        refreshPaletteTint();      // 「配色」小字里的色点（单色时取主题文字色）
        // 这一拍正在分发 bgSeg 里某个按钮的点击事件，重建这一段要延后
        if (bgSeg != null) bgSeg.post(this::rebuildSegments);
    }

    protected void addSeg(LinearLayout parent, String label, boolean selected, Runnable onClick) {
        TextView tv = UiKit.text(this, label, 13.5f, selected ? P.onAccent : P.accentInk);
        tv.setGravity(Gravity.CENTER);
        tv.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        tv.setPadding(0, dp(10), 0, dp(10));
        GradientDrawable bg = UiKit.bg(selected ? P.accent : P.chipBg, this, 12);
        tv.setBackground(bg);
        tv.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3), 0, dp(3), 0);
        parent.addView(tv, lp);
    }

    protected void applyToWidget() {
        prefRefreshWidget();
    }

    protected int dp(float v) {
        return UiKit.dp(this, v);
    }
}
