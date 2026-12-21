package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 桌面小组件设置：字号档位、是否显示地点、最多条数。
 *
 * 改动即时生效（写 WidgetPrefs 后立刻刷小组件），不需要「保存」按钮。
 */
public class MiuiWidgetSettingsActivity extends Activity {

    private UiKit.Palette P;
    private LinearLayout fontSeg;
    private LinearLayout rowsSeg;
    /** 底部预览的两页：4×2 与 2×2，左右滑动切换 */
    private PreviewPage previewLarge;
    private PreviewPage previewSmall;
    private PreviewPager previewPager;
    private final View[] previewDots = new View[2];
    private int previewPageIndex = 0;

    /**
     * 挑颜色时的临时配色：只影响预览，不写盘。
     *
     * <p>用户点一个色块先看效果，点「确定」才真正保存 —— 否则每点一下组件就变一下，
     * 退出后桌面还留着他不要的颜色。
     */
    private String tempPalette;
    private int tempColor;

    /** 配色展开区的容器与箭头 */
    private LinearLayout paletteBox;
    /** 配色按钮那一行（单色 + 四套彩色）：选中态会变，需要就地重画 */
    private LinearLayout paletteRow;
    private LinearLayout settingsCard;
    private LinearLayout bgSeg;

    /**
     * 透明度七块所在的容器。
     *
     * <p>v4.2.1：从「每次点都 recreate 整页」改成「只重画这一条」。
     * 色块底色跟着深/浅主题走，主题一变这条就得重画，但整页不用动。
     */
    private LinearLayout alphaStrip;
    /** 「透明度」标题右边那行当前档位（实底/微透…），改档位时要就地改字 */
    private TextView alphaHeadValue;

    /** 「配色」行右边那行小字（色点 + 名称/色值），选色时要实时改 */
    private TextView paletteValueText;
    /** 页内展开的色盘（不弹窗，免得盖住下面的实时预览） */
    private LinearLayout colorPanel;
    private final java.util.List<View> colorCells = new java.util.ArrayList<>();
    /** 透明度七块上的文字，颜色跟着配色走 */
    private final java.util.List<TextView> alphaChips = new java.util.ArrayList<>();
    private TextView paletteArrow;
    private boolean paletteOpen;
    private UiKit.Switch placeSwitch;
    private UiKit.Switch codeSwitch;
    /** 下级的整行容器——上级关掉时要整行变淡 */
    private LinearLayout placeRow;
    /** 根布局 / 底部预览区：抓完背景只换这一块，不重建整页 */
    private LinearLayout rootView;
    private View previewDock;
    /** 屏幕像素尺寸（预览框换算要用） */
    private int screenW, screenH;
    /** 组件在桌面上的位置（v4.1.0）：预览卡片按它的宽高比渲染 */
    private WidgetPlacement placement;
    /** 单个预览页的视图句柄（4×2 或 2×2）。 */
    private static final class PreviewPage {
        boolean small;
        float scale = 1f;
        FrameLayout card;
        LinearLayout rows;
        TextView title;
        TextView count;
        ImageView mark;
    }
    /** 「重新对齐」进行中：连点会连开抓取页，用标志位挡住 */
    private boolean realigning = false;
    /** 桌面上到底有没有组件。示例预览要覆盖待取 + 已取，和真实组件分开算。 */
    private boolean previewOnDesktop = false;
    /** 本次进页面是否已经做过「位置有没有被拖动」的静默检查 */
    private boolean resumeChecked = false;
    /** 从「无障碍设置」回来、服务已开启 → 自动补一次重新校准 */
    private boolean recalibrateOnResume = false;
    private static final int REQ_BACKDROP = 1001;

    /**
     * ScrollView 的固定 ID（v4.2.1）。
     *
     * <p>代码里 new 出来的视图默认没有 ID，而 View 的状态保存（包括滚动位置）
     * 只认「有 ID 的视图」—— 没有 ID 就什么都不存，重建后页面回到最顶上。
     * 这一页虽然已经不再用 {@code recreate()} 刷界面了，但旋转、切换系统深色、
     * 改系统字号这些配置变更仍会重建 Activity，给个固定 ID 就能把滚动位置带回来。
     */
    private static final int SCROLL_ID = 0x0A0A0001;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // v4.0：先定主题再 setContentView，否则会先按浅色建界面
        // v4.1.0：这一页要透出真实壁纸，用 wallpaper 变体
        // v4.1.0：这一页恢复成**不透明**页面 —— 背景由「抓下来的那块壁纸」提供，
        // 不再靠窗口透明。这样布局完全自由：预览放哪、放多大都行。
        UiKit.applyTheme(this);
        super.onCreate(savedInstanceState);
        P = UiKit.palette(this);
        getWindow().setStatusBarColor(P.bg);
        try {
            getWindow().getDecorView().setSystemUiVisibility(
                    UiKit.isDark(this) ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        } catch (Throwable ignored) { }

        {
            int ww, hh;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    android.graphics.Rect b = getWindowManager()
                            .getMaximumWindowMetrics().getBounds();
                    ww = b.width();
                    hh = b.height();
                } else {
                    android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
                    getWindowManager().getDefaultDisplay().getRealMetrics(dm);
                    ww = dm.widthPixels;
                    hh = dm.heightPixels;
                }
            } catch (Throwable t) {
                ww = getResources().getDisplayMetrics().widthPixels;
                hh = getResources().getDisplayMetrics().heightPixels;
            }
            screenW = ww;
            screenH = hh;
        }

        // 没有组件时不要用缓存：那是上一个组件的坐标/尺寸，套到「示例预览」上
        // 会得到一条形状奇怪的框（真机上出现过占满整屏的预览）。
        // 负一屏组件不参与桌面位置标定：始终用中性的示例预览。
        final boolean onDesktop = false;
        previewOnDesktop = false;
        WidgetPlacement pl = null;
        placement = null;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(P.bg);
        root.addView(buildHeader());
        rootView = root;

        ScrollView sv = new ScrollView(this);
        // 有 ID 才会保存/恢复滚动位置（见 SCROLL_ID 的说明）
        sv.setId(SCROLL_ID);
        sv.setFillViewport(true);
        sv.setPadding(dp(18), dp(4), dp(18), dp(6));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        // v4.1.0：实时预览固定在底部，不参与滚动 —— 调上面任何一项都能立刻看到，
        // 不会因为滚动把预览滚出屏幕。
        previewDock = buildPreviewDock(pl, onDesktop, screenW, screenH);
        root.addView(previewDock);

        // v4.2.1：从长按图标的「添加小部件」快捷方式进来时，直接把添加请求发出去，
        // 用户少点一次。这时也不自动抓背景 —— 两套界面（抓图页 + 系统添加页）会打架。
        // 从长按「添加负一屏组件」快捷方式进来时，直接展示添加步骤。
        boolean showMiuiGuide = savedInstanceState == null && getIntent() != null
                && getIntent().getBooleanExtra(WidgetAddActivity.EXTRA_SHOW_MIUI_GUIDE, false);
        if (showMiuiGuide) {
            root.postDelayed(this::showMiuiGuide, 260);
        }
        box.addView(buildSettingsCard(), UiKit.cardLp(this, 10));

        // v4.2.1：添加入口 + 一句场景说明（用户原话：把中间那些废话全删掉）。
        //
        // 真机结论（K90 Pro Max / HyperOS 4.0）：Android 桌面在 App 更新后
        // 【不会重建】已有小组件的视图树——只在首次添加时 inflate 一次 initialLayout，
        // 之后的 updateAppWidget 只是往那棵旧树上套数据。布局或逻辑一变，
        // 桌面上那个组件就停在旧版本（连按钮行为也是旧的）。
        // 系统没有让 App 主动重建的 API，只能移除后重新添加。
        TextView readd = UiKit.text(this, "如何添加到负一屏", 13.5f, P.accentInk);
        readd.setGravity(Gravity.CENTER);
        readd.setTypeface(null, Typeface.BOLD);
        readd.setPadding(0, dp(12), 0, dp(12));
        readd.setBackground(UiKit.bg(P.chipBg, this, 12));
        readd.setOnClickListener(v -> showMiuiGuide());
        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp2.setMargins(0, dp(10), 0, 0);
        box.addView(readd, rlp2);

        TextView note = UiKit.text(this,
                "这个组件专门放在负一屏，外观与桌面小组件独立设置。\n"
                        + "如果卡片显示错乱：先从负一屏移除它，再按上面的步骤重新添加。",
                12f, P.muteInk);
        note.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(dp(4), dp(12), dp(4), 0);
        box.addView(note, nlp);

        // v4.2.1：自检入口（用户要求加回）。
        // 页面本身已经精简成「跑一遍 → 复制结果 → 发群」，
        // 这里只放一个不打扰的次级按钮。
        setContentView(root);
        rebuildSegments();
        refreshPreview();
    }

    @Override
    protected void onResume() {
        super.onResume();
    }

    /** 文字色：深色主题白字、浅色主题深字（与组件里的 fg() 同一套口径） */
    private int fg(int alpha) {
        return (alpha << 24) | (MiuiPickupWidgetProvider.isLightTheme(this) ? 0x252724 : 0xF6F1E8);
    }

    /**
     * 选一个颜色（只改预览，确定才落盘）。
     *
     * <p>以前是弹窗，弹窗会把下面的实时预览整块盖住 —— 组件拉到最大时预览本就
     * 只剩一条窄带，再盖住就完全看不到效果了。现在色盘在「配色」下面就地展开，
     * 预览始终露在外面，点一个色就能看见一个色。
     */
    private void pickTempColor(int color) {
        tempPalette = "custom";
        tempColor = color;
        paintColorCells(colorCells, tempColor);
        refreshPreview();        // 只动预览，不落盘
        refreshPaletteTint();    // 配色行的小字和透明度文字跟着变
    }

    private void paintColorCells(java.util.List<View> cells, int selected) {
        for (View v : cells) {
            int color = (int) v.getTag();
            android.graphics.drawable.GradientDrawable d =
                    new android.graphics.drawable.GradientDrawable();
            d.setCornerRadius(dp(10));
            d.setColor(color);
            if (color == selected) d.setStroke(dp(3), P.accentInk);
            else d.setStroke(Math.max(1, dp(1)), 0x22888888);
            v.setBackground(d);
        }
    }

    /** 展开/收起色盘（不弹窗，预览一直在下面露着） */
    private void toggleColorPanel() {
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
            paintColorCells(colorCells, MiuiWidgetPrefs.customColor(this));
        } else if (tempPalette != null) {
            tempPalette = null;
            refreshPreview();
            refreshPaletteTint();
        }
    }

    /** 确定：写盘、刷新桌面组件、收起色盘（不重建整页） */
    private void confirmTempColor() {
        if (tempPalette != null) {
            MiuiWidgetPrefs.setCustomColor(this, tempColor);
            MiuiWidgetPrefs.setPalette(this, "custom");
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

    /** 七段色阶条：每块直接用该档的底色画出来，点到哪块就是哪档 */
    private View buildAlphaStrip() {
        alphaStrip = new LinearLayout(this);
        alphaStrip.setOrientation(LinearLayout.HORIZONTAL);
        fillAlphaStrip();
        return alphaStrip;
    }

    /**
     * 重画七块色阶（不重建整页）。
     *
     * <p>选中的描边、色块本身的底色、文字色都跟「当前档位 + 深/浅主题 + 配色」有关，
     * 这三样任何一个变了都调这里。以前是整页 {@code recreate()}，页面会闪一下、
     * 滚动位置也会被重置。
     */
    private void fillAlphaStrip() {
        if (alphaStrip == null) return;
        int cur = MiuiWidgetPrefs.alphaIndex(this);
        int[] steps = MiuiWidgetPrefs.ALPHA_STEPS;

        // 浅色主题下色块是白的，铺在白页面上从实底到全透几乎没差别（真机反馈）。
        // 给整条铺一块**与主题相反**的底色，透明度差异立刻能看出来。
        boolean lightUi = MiuiPickupWidgetProvider.isLightTheme(this);
        android.graphics.drawable.GradientDrawable trough =
                new android.graphics.drawable.GradientDrawable();
        trough.setCornerRadius(dp(13));
        trough.setColor(lightUi ? 0xFF3A3A3E : 0xFFE8E8EC);
        alphaStrip.setBackground(trough);
        alphaStrip.setPadding(dp(4), dp(4), dp(4), dp(4));

        alphaStrip.removeAllViews();
        alphaChips.clear();
        for (int i = 0; i < steps.length; i++) {
            boolean on = i == cur;
            // 字色取当前配色的主色（和上面「配色」那行同一个色），
            // 但按各自色块的实际底色提亮/压暗，保证七块都看得清。
            TextView t = UiKit.text(this, MiuiWidgetPrefs.ALPHA_NAMES[i], 10.5f,
                    readableOn(paletteTint(), alphaChipBg(steps[i])));
            t.setGravity(Gravity.CENTER);
            t.setIncludeFontPadding(false);

            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setCornerRadius(dp(9));
            bg.setColor(alphaChipColor(steps[i]));
            // 全透明那块在页面底色上看不见，给个细边把形状勾出来
            bg.setStroke(steps[i] == 0 ? Math.max(1, dp(1)) : 0, 0x33888888);
            if (on) bg.setStroke(dp(2), P.accentInk);
            t.setBackground(bg);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            t.setPadding(0, dp(10), 0, dp(10));

            final int idx = i;
            t.setOnClickListener(v -> pickAlpha(idx));
            alphaChips.add(t);
            alphaStrip.addView(t, lp);
        }
    }

    /**
     * 换透明度档位（v4.2.1：就地更新，不重建整页）。
     *
     * <p>原来这里 {@code MiuiWidgetPrefs.setAlphaPct → applyToWidget → recreate}，
     * 整页销毁重建一次：预览区会闪、会抖，滚动位置还被重置。
     * 真正需要变的只有「这一条七块 + 预览卡片的背景图」。
     */
    private void pickAlpha(int idx) {
        if (idx < 0 || idx >= MiuiWidgetPrefs.ALPHA_STEPS.length) return;
        if (MiuiWidgetPrefs.alphaIndex(this) == idx) return;   // 点的是当前档，什么都不用做
        MiuiWidgetPrefs.setAlphaPct(this, MiuiWidgetPrefs.ALPHA_STEPS[idx]);
        applyToWidget();
        applyPreviewCardBackground();
        if (alphaHeadValue != null) {
            alphaHeadValue.setText(MiuiWidgetPrefs.ALPHA_NAMES[MiuiWidgetPrefs.alphaIndex(this)]);
        }
        // 这一拍正在分发这条里某个色块的点击事件，重画要延后
        if (alphaStrip != null) alphaStrip.post(this::fillAlphaStrip);
    }

    /** 预览卡片换背景（深/浅 × 七档透明度，全在 drawable 里） */
    private void applyPreviewCardBackground() {
        int res = MiuiPickupWidgetProvider.backgroundRes(this);
        if (previewLarge != null && previewLarge.card != null) {
            previewLarge.card.setBackgroundResource(res);
        }
        if (previewSmall != null && previewSmall.card != null) {
            previewSmall.card.setBackgroundResource(res);
        }
    }

    /** 色阶块本身的底色：就是该档不透明度叠在主题底色上的样子 */
    private int alphaChipColor(int pct) {
        int a = Math.round(Math.max(0, Math.min(100, pct)) / 100f * 255f);
        return (a << 24) | (MiuiPickupWidgetProvider.isLightTheme(this) ? 0xFFFFFF : 0x1B1B1B);
    }

    private int paletteIndex() {
        String p = currentPaletteKey();
        if ("rainbow".equals(p)) return 1;
        if ("sunset".equals(p)) return 2;
        if ("aurora".equals(p)) return 3;
        if ("sakura".equals(p)) return 4;
        if ("custom".equals(p)) return 5;
        return 0;
    }

    private String paletteKey(int idx) {
        switch (idx) {
            case 1: return "rainbow";
            case 2: return "sunset";
            case 3: return "aurora";
            case 4: return "sakura";
            case 5: return "custom";
            default: return "single";
        }
    }

    /** 当前生效的配色名（挑色时用临时值，让预览/文案先跟着走） */
    private String currentPaletteKey() {
        return tempPalette != null ? tempPalette : MiuiWidgetPrefs.palette(this);
    }

    private int currentCustomColor() {
        return (tempPalette != null && "custom".equals(tempPalette))
                ? tempColor : MiuiWidgetPrefs.customColor(this);
    }

    /**
     * 「配色」行下面那行小字。
     *
     * <p>选了具体颜色之后显示的是**颜色本身**（色点 + 色值），不再是「单色」两个字：
     * 「单色」只说明「只有一种颜色」，不说明是哪一种，用户看不出自己选了什么。
     */
    private String paletteLabel() {
        String key = currentPaletteKey();
        if ("rainbow".equals(key)) return "雨后彩虹";
        if ("sunset".equals(key)) return "夏日夕阳";
        if ("aurora".equals(key)) return "极光夜空";
        if ("sakura".equals(key)) return "樱花初雪";
        if ("custom".equals(key)) {
            return String.format("#%06X", currentCustomColor() & 0xFFFFFF);
        }
        return "单色";
    }

    /** 文案前面加一个该配色的色点 */
    private CharSequence paletteSubText() {
        int[] pal = MiuiPickupWidgetProvider.rampOf(currentPaletteKey(), currentCustomColor());
        int dot = (pal != null && pal.length > 0) ? (pal[0] | 0xFF000000) : fg(0xFF);
        android.text.SpannableString sp =
                new android.text.SpannableString("■ " + paletteLabel());
        sp.setSpan(new android.text.style.ForegroundColorSpan(dot), 0, 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
    }

    /** row(...) 里那一列：0=标题，1=副标题 */
    private TextView findRowSubText(LinearLayout row) {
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

    /** 配色主色（单色时就是主题文字色） */
    private int paletteTint() {
        int[] pal = MiuiPickupWidgetProvider.rampOf(currentPaletteKey(), currentCustomColor());
        if (pal != null && pal.length > 0) return pal[0] | 0xFF000000;
        return MiuiPickupWidgetProvider.isLightTheme(this) ? 0xFF252724 : 0xFFF6F1E8;
    }

    /** 配色/临时色一变，配色行小字和透明度七块的字色一起跟着变 */
    private void refreshPaletteTint() {
        if (paletteValueText != null) paletteValueText.setText(paletteSubText());
        int[] steps = MiuiWidgetPrefs.ALPHA_STEPS;
        for (int i = 0; i < alphaChips.size() && i < steps.length; i++) {
            alphaChips.get(i).setTextColor(readableOn(paletteTint(), alphaChipBg(steps[i])));
        }
    }

    /** 某档透明度色块叠在底衬上的实际颜色 */
    private int alphaChipBg(int pct) {
        boolean light = MiuiPickupWidgetProvider.isLightTheme(this);
        int base = light ? 0xFFFFFF : 0x1B1B1B;
        int trough = light ? 0xFF3A3A3E : 0xFFE8E8EC;
        float a = Math.max(0, Math.min(100, pct)) / 100f;
        int r = Math.round(((base >> 16) & 0xFF) * a + ((trough >> 16) & 0xFF) * (1 - a));
        int g = Math.round(((base >> 8) & 0xFF) * a + ((trough >> 8) & 0xFF) * (1 - a));
        int bl = Math.round((base & 0xFF) * a + (trough & 0xFF) * (1 - a));
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /**
     * 让文字色在给定底色上看得清：色相不变，只调明度。
     *
     * <p>不直接写死黑/白 —— 那样「文字跟着配色走」就断了；
     * 也不原样用 —— 浅色板（樱花、白色单色）压在浅底上会看不见。
     */
    private static int readableOn(int fg, int bg) {
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(fg | 0xFF000000, hsv);
        int out = fg | 0xFF000000;
        boolean darker = relLum(bg) > 0.45f;
        for (int i = 0; i < 18 && contrast(out, bg) < 2.6f; i++) {
            hsv[2] = Math.max(0.05f, Math.min(1f, hsv[2] + (darker ? -0.06f : 0.06f)));
            out = android.graphics.Color.HSVToColor(hsv);
        }
        return out;
    }

    private static float relLum(int c) {
        float[] f = new float[3];
        for (int i = 0; i < 3; i++) {
            float v = ((c >> (16 - i * 8)) & 0xFF) / 255f;
            f[i] = v <= 0.03928f ? v / 12.92f : (float) Math.pow((v + 0.055f) / 1.055f, 2.4f);
        }
        return 0.2126f * f[0] + 0.7152f * f[1] + 0.0722f * f[2];
    }

    private static float contrast(int a, int b) {
        float la = relLum(a) + 0.05f;
        float lb = relLum(b) + 0.05f;
        return Math.max(la, lb) / Math.min(la, lb);
    }

    private int themeIndex() {
        String t = MiuiWidgetPrefs.theme(this);
        return "light".equals(t) ? 1 : "system".equals(t) ? 2 : 0;
    }

    private String themeLabel() {
        int i = themeIndex();
        if (i == 1) return "浅色";
        if (i == 2) {
            return "跟随系统（当前"
                    + (MiuiPickupWidgetProvider.isLightTheme(this) ? "浅色" : "深色") + "）";
        }
        return "深色";
    }

    /** 负一屏入口：先在桌面添加 MIUI 组件，再长按拖到负一屏。 */
    private void showMiuiGuide() {
        String steps = "1. 在桌面长按「取件码助手」图标 → 点「添加负一屏组件」\n"
                + "2. 组件会先出现在桌面上（系统确认框点允许）\n"
                + "3. 回到桌面，长按这个组件并拖到负一屏上松手\n\n"
                + "说明：负一屏的小部件中心里可能搜不到本应用，这是系统的入口差异；"
                + "组件外观与桌面小组件独立设置。";
        UiKit.dialog(this, P, R.drawable.ic_home, "添加到负一屏", steps, null,
                UiKit.primary("知道了", null));
    }

    private View buildHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(14), dp(20), dp(10));
        // v4.1.0：这一页整窗透明（透壁纸），标题栏不加底色就会被壁纸糊住。
        header.setBackgroundColor(P.bg);

        TextView back = UiKit.text(this, "‹", 30f, P.navInk);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(10), 0, dp(10), dp(4));
        back.setOnClickListener(v -> finish());
        header.addView(back);

        TextView title = UiKit.text(this, "负一屏组件", 21f, P.navInk);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return header;
    }

    /**
     * 「重新校准」（v4.1.0，原名「重新对齐」）。
     *
     * <p>把「重测位置」和「重抓背景」合成动作。这两件事对用户是同一件事——
     * 都是「让预览和桌面一致」，拆成两个按钮只会让人犹豫点哪个。
     * 所以原来那张「预览位置」卡片整个去掉了，入口就留在预览区右上角。
     *
     * <p>位置读不到也照样抓背景：至少壁纸那块能对上，不至于白点一下。
     */
    private void realign() {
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

    /**
     * 按上级开关的状态刷新下级的可用性。
     *
     * <p>用「变淡 + 不可点」而不是「隐藏」：隐藏会让用户以为没这个功能；
     * 变淡保留位置和当前值，一眼能看出「它还在，只是现在不生效」。
     */
    private void refreshSubordinateRows() {
        boolean on = MiuiWidgetPrefs.showCode(this);
        if (placeRow != null) {
            placeRow.setAlpha(on ? 1f : 0.4f);
        }
        if (placeSwitch != null) {
            placeSwitch.setEnabled(on);
        }
    }

    /**
     * 设置卡片（v4.2）：所有「组件长什么样」的选项合并成一张。
     *
     * <p>之前是「外观 / 字号 / 显示 / 显示内容」四张卡片，每张都带自己的标题、
     * 内边距和卡片间距，一屏里四个块把页面撑得很长；而它们本质上都在调同一件事。
     * 现在用细分割线分段，一张卡片到底，页面上只留「设置」和「预览」两个区域。
     */
    private View buildSettingsCard() {
        LinearLayout card = UiKit.card(this, P);
        card.setPadding(dp(16), dp(12), dp(16), dp(14));
        settingsCard = card;

        // ---- 配色：与桌面小组件设置页同一套交互（点一下就地展开，不弹窗）----
        LinearLayout paletteHead = UiKit.row(this, P, R.drawable.ic_palette, "配色",
                paletteSubText(), UiKit.chevron(this, P));
        paletteValueText = findRowSubText(paletteHead);
        paletteHead.setOnClickListener(v -> togglePalette());
        card.addView(paletteHead);

        paletteBox = new LinearLayout(this);
        paletteBox.setOrientation(LinearLayout.VERTICAL);
        paletteBox.setVisibility(View.GONE);
        paletteBox.addView(buildPaletteChips());
        card.addView(paletteBox);

        // ---- 组件背景色（原来是「主题」，放在透明度上面）----
        card.addView(UiKit.divider(this, P));
        card.addView(sectionHead("组件背景色", null));
        bgSeg = new LinearLayout(this);
        bgSeg.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(0, 0, 0, dp(4));
        card.addView(bgSeg, blp);

        // ---- 透明度 ----
        card.addView(UiKit.divider(this, P));
        LinearLayout alphaHead = (LinearLayout) sectionHead("透明度",
                MiuiWidgetPrefs.ALPHA_NAMES[MiuiWidgetPrefs.alphaIndex(this)]);
        // 右边那个「实底/微透…」要能就地改字（以前靠 recreate 重画）
        if (alphaHead.getChildCount() > 1
                && alphaHead.getChildAt(1) instanceof TextView) {
            alphaHeadValue = (TextView) alphaHead.getChildAt(1);
        }
        card.addView(alphaHead);
        card.addView(buildAlphaStrip());

        // ---- 字号 ----
        card.addView(UiKit.divider(this, P));
        card.addView(sectionHead("字号", "码和地点一起缩放"));
        fontSeg = new LinearLayout(this);
        fontSeg.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.setMargins(0, 0, 0, dp(4));
        card.addView(fontSeg, flp);

        // ---- 显示 ----
        card.addView(UiKit.divider(this, P));
        codeSwitch = new UiKit.Switch(this, P, MiuiWidgetPrefs.showCode(this));
        codeSwitch.setOnToggle(on -> {
            MiuiWidgetPrefs.setShowCode(this, on);
            refreshSubordinateRows();
            applyToWidget();
            refreshPreview();
        });
        card.addView(UiKit.row(this, P, R.drawable.ic_qr, "显示取件码",
                "关掉后只显示件数", codeSwitch));

        card.addView(UiKit.divider(this, P));
        placeSwitch = new UiKit.Switch(this, P, MiuiWidgetPrefs.showPlace(this));
        placeSwitch.setOnToggle(on -> {
            if (!MiuiWidgetPrefs.showCode(this)) return;
            MiuiWidgetPrefs.setShowPlace(this, on);
            applyToWidget();
            refreshPreview();
        });
        placeRow = UiKit.row(this, P, R.drawable.ic_pin, "显示取件地点",
                "关掉后只显示大号取件码", placeSwitch);
        card.addView(placeRow);
        refreshSubordinateRows();

        // ---- 显示内容 ----
        card.addView(UiKit.divider(this, P));
        card.addView(sectionHead("显示内容", "条数由组件高度决定"));
        rowsSeg = new LinearLayout(this);
        rowsSeg.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, 0, 0, dp(4));
        card.addView(rowsSeg, rlp);

        return card;
    }

    /** 展开/收起配色区，带一次高度过渡，不做成弹窗 */
    private void togglePalette() {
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

    /**
     * 配色按钮行：单色（含自定义）+ 四套彩色。
     *
     * <p>一行五个太挤时按权重让「单色」窄一点（它只有两个字），
     * 四套彩色各占一份 —— 4 个字刚好放得下。
     */
    private View buildPaletteChips() {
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

    /** 铺满配色按钮行（可重复调用：选中态变了只重画这一行） */
    private void fillPaletteRow() {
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

    /**
     * 重画配色按钮行（延后一拍）。
     *
     * <p>调用点常常正处在「这一行里某个按钮的点击回调」中，
     * 直接 removeAllViews 会把正在分发事件的视图摘掉。等这一轮分发完再动。
     */
    private void refreshPaletteRow() {
        if (paletteRow == null) return;
        paletteRow.post(this::fillPaletteRow);
    }

    /**
     * 页内色盘（点「单色」时从按钮行下面展开）。
     *
     * <p>不做弹窗：弹窗正好压在实时预览上，把「边调边看」这件事废掉了。
     * 展开在页面里，预览始终在下面露着，选一个色就能看到预览跟着变。
     */
    private View buildColorPanel() {
        colorPanel = new LinearLayout(this);
        colorPanel.setOrientation(LinearLayout.VERTICAL);
        colorPanel.setVisibility(View.GONE);

        TextView hint = UiKit.text(this, "点一个颜色先看效果，确定后才会保存", 11.5f, P.muteInk);
        hint.setPadding(dp(2), 0, dp(2), dp(7));
        colorPanel.addView(hint);

        final int[] colors = {
                0xFFFFFFFF, 0xFFE5E5EA, 0xFFC7C7CC, 0xFF8E8E93, 0xFF3A3A3C, 0xFF1C1C1E,
                0xFFFFC2D8, 0xFFFF9EC4, 0xFFFF8A80, 0xFFFF6B6B, 0xFFE64980, 0xFFBE4BDB,
                0xFFFFD98E, 0xFFFFB067, 0xFFFFD54A, 0xFF9BE7C4, 0xFF51CF66, 0xFF20C997,
                0xFF8FC7FF, 0xFF4DABF7, 0xFF5C7CFA, 0xFFC6A8FF, 0xFF845EF7, 0xFFA9A2FF,
        };
        colorCells.clear();
        for (int r = 0; r < 4; r++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 6; c++) {
                final int color = colors[r * 6 + c];
                View cell = new View(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
                lp.setMargins(dp(3), dp(3), dp(3), dp(3));
                cell.setTag(color);
                colorCells.add(cell);
                cell.setOnClickListener(v -> pickTempColor(color));
                line.addView(cell, lp);
            }
            colorPanel.addView(line);
        }
        paintColorCells(colorCells, MiuiWidgetPrefs.customColor(this));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        actions.setPadding(0, dp(10), 0, dp(2));

        TextView cancel = UiKit.text(this, "取消", 13f, P.muteInk);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(20), dp(9), dp(20), dp(9));
        cancel.setBackground(UiKit.bg(P.chipBg, this, 10));
        cancel.setOnClickListener(v -> toggleColorPanel());

        TextView ok = UiKit.text(this, "确定", 13f, P.onAccent);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(dp(26), dp(9), dp(26), dp(9));
        ok.setBackground(UiKit.bg(P.accent, this, 10));
        ok.setOnClickListener(v -> confirmTempColor());

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, 0, dp(8), 0);
        actions.addView(cancel, clp);
        actions.addView(ok);
        colorPanel.addView(actions);

        return colorPanel;
    }

    private void addPaletteChip(LinearLayout row, String label, int[] gradient,
                                boolean selected, float weight, Runnable onClick) {
        LinearLayout chip = new LinearLayout(this);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(0, dp(11), 0, dp(11));

        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(dp(11));
        int labelColor;
        if (gradient == null) {
            bg.setColor(0x11000000);
            bg.setStroke(Math.max(1, dp(1)), 0x22888888);
            labelColor = P.navInk;
        } else {
            bg.setOrientation(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT);
            bg.setColors(gradient);
            labelColor = 0xFFFFFFFF;
        }
        if (selected) bg.setStroke(dp(2), P.accentInk);
        chip.setBackground(bg);

        TextView t = UiKit.text(this, label, 10f, labelColor);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(1);
        if (gradient != null) {
            t.setShadowLayer(Math.max(2f, dp(2)), 0, dp(1), 0x99000000);
        }
        chip.addView(t);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.setMargins(dp(1.5f), 0, dp(1.5f), 0);
        chip.setOnClickListener(v -> onClick.run());
        row.addView(chip, lp);
    }

    /**
     * 四套预设：点一下直接生效。
     *
     * <p>v4.2.1：不再 {@code recreate()}。整页重建会让预览闪一下、滚动位置回顶，
     * 而实际要变的只有「配色行的小字 + 配色按钮的选中态 + 透明度七块的字色 + 预览行」。
     */
    private void selectPalette(String key) {
        MiuiWidgetPrefs.setPalette(this, key);
        applyToWidget();
        // 之前可能正停在「挑自定义色」的临时态上：这次选了预设，临时值要作废，
        // 否则 currentPaletteKey() 还返回临时色，预览会继续画那个颜色。
        tempPalette = null;
        if (colorPanel != null) colorPanel.setVisibility(View.GONE);
        refreshPaletteRow();
        refreshPaletteTint();
        refreshPreview();
    }

    /** 分段小标题：左标题、右当前值（都为正文色，靠字号区分层级） */
    private View sectionHead(String title, String value) {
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

    /**
     * 底部固定预览（v4.1.0）。
     *
     * <p>背景完全透明：窗口后面是系统画的真实壁纸，所以这里看到的就是
     * 桌面上那张壁纸的原始渲染 —— 不截图、不读图、不要任何权限。
     *
     * <p>它挂在根布局底部而不是滚动区里：调上面的控件时它始终露着，
     * 不用来回滚。
     */
    /**
     * 底部固定的「实时预览」区（v4.1.0）。
     *
     * <p>不参与滚动：调上面的字号、配色、显示项时它始终露着，改一下就能看到结果。
     *
     * <p><b>桌面上有没有组件，这里都画预览。</b>没有组件时用一块中性渐变当背景，
     * 用户照样能先把样式调好，等他添加了组件，同一套设置直接生效——不让「还没添加」
     * 变成「什么都不能试」。
     *
     * <p>右上角只有一个动作：有组件是「重新对齐」（重测位置 + 重抓背景），
     * 没组件是「添加到桌面」。位置信息不再单独占一行。
     */
    /**
     * 预览用的行颜色：优先取「正在挑但还没确定」的配色。
     *
     * <p>和 {@code MiuiPickupWidgetProvider.rowColor} 同一套规则，区别只在于数据源。
     */
    private int previewRowColor(int index, int alpha) {
        String key = tempPalette != null ? tempPalette : MiuiWidgetPrefs.palette(this);
        int custom = (tempPalette != null && "custom".equals(tempPalette))
                ? tempColor : MiuiWidgetPrefs.customColor(this);
        int[] pal = MiuiPickupWidgetProvider.rampOf(key, custom);
        int rgb;
        if (pal == null) {
            rgb = MiuiPickupWidgetProvider.isLightTheme(this) ? 0x252724 : 0xF6F1E8;
        } else {
            rgb = pal[((index % pal.length) + pal.length) % pal.length];
        }
        return (alpha << 24) | (rgb & 0xFFFFFF);
    }

    /** 件数 / ✓ 的强调色：挑色期间跟随临时配色，确定后跟随已保存配色。 */
    private int previewAccentColor(int alpha) {
        String key = tempPalette != null ? tempPalette : MiuiWidgetPrefs.palette(this);
        int custom = (tempPalette != null && "custom".equals(tempPalette))
                ? tempColor : MiuiWidgetPrefs.customColor(this);
        int[] pal = MiuiPickupWidgetProvider.rampOf(key, custom);
        if (pal != null && pal.length > 0) return (alpha << 24) | (pal[0] & 0xFFFFFF);
        return MiuiPickupWidgetProvider.accentColor(this, alpha);
    }

    private View buildPreviewDock(WidgetPlacement pl, boolean onDesktop,
                                  int screenW, int screenH) {

        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.VERTICAL);
        dock.setBackgroundColor(P.bg);
        dock.setPadding(dp(18), dp(8), dp(18), dp(20));

        View line = new View(this);
        line.setBackgroundColor(0x1A888888);
        dock.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.8f))));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, dp(10), 0, dp(8));
        dock.addView(head, hlp);

        TextView title = UiKit.text(this, "负一屏效果预览 · 示例", 13f, P.muteInk);
        head.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView action = UiKit.text(this, "添加步骤", 12.5f, P.accentInk);
        action.setPadding(dp(14), dp(10), dp(2), dp(10));
        action.setOnClickListener(v -> showMiuiGuide());
        head.addView(action);

        // 4×2 沿用原来的实例尺寸 / 缩放；2×2 用实测卡片尺寸 121×110dp。
        // 两页并排放进横向滑动容器，固定区高度取两页中较大的那张卡片。
        int availW = screenW - dp(18) * 2;
        float density = getResources().getDisplayMetrics().density;
        int[] size = MiuiPickupWidgetProvider.existingWidgetSizeDp(this);
        int sizeW = size != null ? size[0] : 0;
        int sizeH = size != null ? size[1] : 0;
        int largeW = sizeW > 0
                ? Math.min(availW, Math.round(sizeW * density))
                : Math.min(availW, Math.round(dp(349)));
        float largeScale = sizeW > 0
                ? Math.max(0.4f, Math.min(1f, largeW / Math.max(1f, sizeW * density)))
                : 1f;
        int contentH = 10 + 32 + 1 + 28 * 4;
        int effectiveH = Math.max(sizeH, contentH);
        int largeH = Math.round(dp(effectiveH) * largeScale);
        int smallW = Math.min(availW, dp(121));
        int smallH = dp(154);   // 负一屏 2×2 固定 4 行槽位的实际高度
        int pagerH = Math.max(largeH, smallH);

        PreviewPager pager = new PreviewPager(this, availW, pagerH);
        previewPager = pager;
        previewLarge = createLargePreviewPage(pager, largeW, largeH, largeScale);
        previewSmall = createSmallPreviewPage(pager, smallW, smallH);
        pager.setOnPageChanged(() -> {
            previewPageIndex = pager.page();
            updatePreviewDots();
        });
        dock.addView(pager, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, pagerH));

        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        for (int i = 0; i < previewDots.length; i++) {
            View dot = new View(this);
            previewDots[i] = dot;
            dots.addView(dot, new LinearLayout.LayoutParams(dp(6), dp(5)));
        }
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dotLp.setMargins(0, dp(6), 0, 0);
        dock.addView(dots, dotLp);
        pager.setPage(Math.min(previewPageIndex, 1), false);
        updatePreviewDots();

        TextView hint = UiKit.text(this,
                "左右滑动切换 4×2 / 2×2 预览 · 实际尺寸由系统按组件规格决定",
                11.5f, P.muteInk);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hintLp.setMargins(0, dp(4), 0, 0);
        dock.addView(hint, hintLp);
        applyDockInsets(dock);
        return dock;
    }

    /** 统一创建圆角预览卡片：主题/透明度变了只换背景，不重建整页。 */
    private FrameLayout makePreviewCard(int cardW, int cardH, float cornerDp) {
        FrameLayout card = new FrameLayout(this);
        card.setBackgroundResource(MiuiPickupWidgetProvider.backgroundRes(this));
        final float corner = Math.max(4f, cornerDp);
        card.setClipToOutline(true);
        card.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View v, android.graphics.Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), corner);
            }
        });
        return card;
    }

    /** 4×2 预览页：沿用与真实组件一致的负一屏标准排版。 */
    private PreviewPage createLargePreviewPage(PreviewPager pager, int cardW, int cardH, float k) {
        FrameLayout page = new FrameLayout(this);
        FrameLayout card = makePreviewCard(cardW, cardH, dp(16) * k);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cardW, cardH);
        clp.gravity = Gravity.CENTER;
        page.addView(card, clp);

        int padH = Math.round(dp(10) * k);
        int padV = Math.round(dp(5) * k);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(padH, padV, padH, padV);
        card.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(this);
        mark.setImageResource(MiuiPickupWidgetProvider.isLightTheme(this)
                ? R.drawable.widget_mark_light : R.drawable.widget_mark_dark);
        mark.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(
                Math.round(dp(18) * k), Math.round(dp(18) * k));
        markLp.setMargins(Math.round(dp(1) * k), 0, Math.round(dp(6) * k), 0);
        head.addView(mark, markLp);
        TextView title = UiKit.text(this, "取件记录", 18f * k, previewRowColor(0, 0xFF));
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setIncludeFontPadding(false);
        head.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView count = UiKit.text(this, "", 12f * k, previewAccentColor(0xFF));
        count.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        count.setGravity(Gravity.CENTER_VERTICAL);
        count.setIncludeFontPadding(false);
        head.addView(count);
        content.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.round(dp(32) * k)));

        TextView divider = new TextView(this);
        divider.setBackgroundColor(MiuiPickupWidgetProvider.fg(this, 0x1A));
        content.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, (int) (dp(1) * k))));

        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        // 负一屏 4×2 固定 4 行槽位：不足 4 条停在前几行，不拉伸字号和位置。
        content.addView(rows, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28) * 4));

        PreviewPage pp = new PreviewPage();
        pp.small = false;
        pp.scale = k;
        pp.card = card;
        pp.rows = rows;
        pp.title = title;
        pp.count = count;
        pp.mark = mark;
        pager.addPage(page);
        return pp;
    }

    /** 2×2 预览页：只画取件码清单，与新版 2×2 组件同一结构和字号。 */
    private PreviewPage createSmallPreviewPage(PreviewPager pager, int cardW, int cardH) {
        FrameLayout page = new FrameLayout(this);
        FrameLayout card = makePreviewCard(cardW, cardH, dp(16));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(cardW, cardH);
        clp.gravity = Gravity.CENTER;
        page.addView(card, clp);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(7), dp(5), dp(7), dp(5));
        card.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(this);
        mark.setImageResource(MiuiPickupWidgetProvider.isLightTheme(this)
                ? R.drawable.widget_mark_light : R.drawable.widget_mark_dark);
        mark.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        LinearLayout.LayoutParams markLp = new LinearLayout.LayoutParams(dp(12), dp(12));
        markLp.setMargins(0, 0, dp(3), 0);
        head.addView(mark, markLp);
        TextView title = UiKit.text(this, "取件码", 15.5f, previewRowColor(0, 0xFF));
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setIncludeFontPadding(false);
        head.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView count = UiKit.text(this, "", 8.5f, previewAccentColor(0xFF));
        count.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        count.setGravity(Gravity.CENTER_VERTICAL);
        count.setIncludeFontPadding(false);
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        countLp.setMargins(dp(3), 0, 0, 0);
        head.addView(count, countLp);
        content.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(32)));

        TextView divider = new TextView(this);
        divider.setBackgroundColor(MiuiPickupWidgetProvider.fg(this, 0x24));
        LinearLayout.LayoutParams dividerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        content.addView(divider, dividerLp);

        LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        // 负一屏 2×2 固定 4 行槽位：不随可见条数拉伸，与真实组件一致。
        content.addView(rows, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28) * 4));

        PreviewPage pp = new PreviewPage();
        pp.small = true;
        pp.scale = 1f;
        pp.card = card;
        pp.rows = rows;
        pp.title = title;
        pp.count = count;
        pp.mark = mark;
        pager.addPage(page);
        return pp;
    }

    /** 两个小圆点只表示当前页，滑动后跟随切换。 */
    private void updatePreviewDots() {
        for (int i = 0; i < previewDots.length; i++) {
            View dot = previewDots[i];
            if (dot == null) continue;
            boolean on = i == previewPageIndex;
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(3));
            g.setColor(on ? P.accent : 0x33888888);
            dot.setBackground(g);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) dot.getLayoutParams();
            lp.width = dp(on ? 18 : 6);
            lp.height = dp(5);
            lp.setMargins(dp(3), 0, dp(3), 0);
            dot.setLayoutParams(lp);
        }
    }

    /** 底部预览的横向分页器：不依赖 AndroidX，左右拖动松手吸附到最近一页。 */
    private final class PreviewPager extends FrameLayout {
        private final LinearLayout track;
        private final int pageW;
        private final int slop;
        private int page = 0;
        private float downX, downY, startTrans;
        private boolean dragging;
        private Runnable onPageChanged;

        PreviewPager(Context context, int width, int height) {
            super(context);
            pageW = Math.max(1, width);
            slop = ViewConfiguration.get(context).getScaledTouchSlop();
            // 页面靠 translationX 位移；让分页器自己不裁剪，否则第二页会被裁掉。
            setClipChildren(false);
            setClipToPadding(true);
            track = new LinearLayout(context);
            track.setOrientation(LinearLayout.HORIZONTAL);
            track.setClipChildren(false);
            addView(track, new LayoutParams(LayoutParams.WRAP_CONTENT,
                    LayoutParams.MATCH_PARENT));
            setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, height));
        }

        void addPage(View child) {
            if (child instanceof ViewGroup) ((ViewGroup) child).setClipChildren(false);
            track.addView(child, new LinearLayout.LayoutParams(pageW,
                    ViewGroup.LayoutParams.MATCH_PARENT));
        }

        void setOnPageChanged(Runnable r) {
            onPageChanged = r;
        }

        int page() {
            return page;
        }

        void setPage(int target, boolean animate) {
            int n = track.getChildCount();
            if (n == 0) return;
            page = Math.max(0, Math.min(n - 1, target));
            float to = -page * pageW;
            track.animate().cancel();
            if (animate) {
                track.animate().translationX(to).setDuration(220)
                        .setInterpolator(new DecelerateInterpolator()).start();
            } else {
                track.setTranslationX(to);
            }
            if (onPageChanged != null) onPageChanged.run();
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = ev.getY();
                    startTrans = track.getTranslationX();
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getX() - downX;
                    float dy = ev.getY() - downY;
                    if (!dragging && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                        dragging = true;
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        return true;
                    }
                    break;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    break;
                default:
                    break;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = ev.getY();
                    startTrans = track.getTranslationX();
                    dragging = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = ev.getX() - downX;
                    float dy = ev.getY() - downY;
                    if (!dragging && Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy)) {
                        dragging = true;
                        startTrans = track.getTranslationX();
                    }
                    if (dragging) {
                        float min = -(track.getChildCount() - 1) * pageW;
                        track.setTranslationX(Math.max(min,
                                Math.min(0f, startTrans + dx)));
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (dragging) {
                        float dx = ev.getX() - downX;
                        int target = page;
                        if (dx < -pageW * 0.14f) target = page + 1;
                        else if (dx > pageW * 0.14f) target = page - 1;
                        dragging = false;
                        if (getParent() != null) {
                            getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        setPage(target, true);
                    } else {
                        dragging = false;
                    }
                    return true;
                }
                default:
                    return true;
            }
        }
    }


    /**
     * 底部让出系统手势条 / 导航栏。
     *
     * <p>本页是 edge-to-edge 的（内容画到系统栏下面），不处理 insets 的话
     * 预览框会一路画到导航条底下，真机上就是「预览最下面还有一条灰带」——
     * 那其实是系统手势条压在上面。这里按 insets 加内边距，取不到时退一个固定值。
     *
     * <p>v4.2.1：改成**建视图时同步算好**。以前整段放在 {@code post()} 里 ——
     * 第一帧用 20dp、第二帧才换成 nav+10dp，dock 高度一变，上面的预览就往上跳一下，
     * 这就是点按钮时看到的「抖」。
     */
    private void applyDockInsets(View dock) {
        int nav = navBarHeightPx();
        int bottom = Math.max(dp(20), nav > 0 ? nav + dp(10) : dp(30));
        if (dock.getPaddingBottom() != bottom) {
            dock.setPadding(dock.getPaddingLeft(), dock.getPaddingTop(),
                    dock.getPaddingRight(), bottom);
        }
    }

    /** 手势条 / 导航栏高度（px）；拿不到返回 0 */
    private int navBarHeightPx() {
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

    /**
     * 什么时候真的需要「桌面位置读取」。
     *
     * <p>标定（格子尺寸、网格原点、卡片留白）是一次性算出来存本地的，
     * 之后只要有格子就能换算像素 —— 所以关掉服务，挪动/缩放依然算得准。
     * 真正需要它的只有三种时候：
     * ① 还没建立过标定（新装、清过数据）；
     * ② 换了主题/字体/桌面网格，旧标定失效；
     * ③ 没有 root、读不到桌面库。
     * 所以提示只在「现在是估算」时出现，精确态不打扰。
     */
    private void showA11yDialog() {
        showA11yDialog(null);
    }

    /**
     * @param onUseEstimate 点「先用估算」后要做的事（重新校准流程里是继续抓背景）；
     *                      为 null 表示只是解释一下
     */
    private void showA11yDialog(Runnable onUseEstimate) {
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

    private void openA11ySettings() {
        try {
            startActivity(new android.content.Intent(
                    android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(this, "打不开系统设置，请到「设置 → 无障碍」里手动开启",
                    Toast.LENGTH_LONG).show();
        }
    }

    /** 开一次透明页抓背景，回来刷新界面 */
    /**
     * 本 App 的无障碍服务现在是不是开着。
     *
     * <p>覆盖安装会把它从「已启用」里踢出去（系统认为服务变了），
     * 用户不知道，只会觉得「又不准了」。这里读一次做提示，不申请任何权限。
     */
    private boolean a11yEnabled() {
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

    private void captureBackdrop() {
        try {
            android.util.Log.d("PICKUPDEBUG", "captureBackdrop: 启动抓取页");
            startActivityForResult(
                    new android.content.Intent(this, BackdropCaptureActivity.class), REQ_BACKDROP);
        } catch (Throwable t) {
            Toast.makeText(this, "打不开抓取页：" + t, Toast.LENGTH_LONG).show();
        }
    }

    @Override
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

    /**
     * 只重画底部预览区（v4.2.1）。
     *
     * <p>抓完背景回来要换图、可能还要换宽高比，以前是整页 {@code recreate()}：
     * 设置卡片会重新构建、滚动位置也回到顶上。其实上面那块完全没变，
     * 换掉 dock 一块就够。
     */
    private void rebuildPreviewDock() {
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

    /** 状态栏高度：整屏铺满后，标题栏要自己让出这一段 */
    private int statusBarHeight() {
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) { }
        return dp(28);
    }

    /** 4×2 预览加一行：取件码 左 · 取件地址 中 · ✓ 右。 */
    private void addLargePreviewRow(PreviewPage page, int index, boolean picked,
                                    String codeText, String placeText) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        float k = page.scale;
        page.rows.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));

        boolean showCode = MiuiWidgetPrefs.showCode(this);
        boolean showPlace = showCode && MiuiWidgetPrefs.showPlace(this);
        CharSequence codeLabel = picked
                ? MiuiPickupWidgetProvider.strikeText(codeText) : codeText;
        TextView code = UiKit.text(this, "", 17f * k,
                previewRowColor(index, picked ? 0x99 : 0xFF));
        code.setIncludeFontPadding(false);
        code.setGravity(Gravity.CENTER_VERTICAL);
        code.setText(codeLabel);
        code.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        code.setMaxLines(1);
        if (!showCode) code.setText("");
        LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        codeLp.setMargins(Math.round(dp(8) * k), 0, 0, 0);
        row.addView(code, codeLp);

        String detailText = showPlace ? placeText : "";
        TextView place = UiKit.text(this, "", 11f * k,
                previewRowColor(index, picked ? 0x66 : 0x99));
        place.setText(picked
                ? MiuiPickupWidgetProvider.strikeText(detailText) : detailText);
        place.setMaxLines(1);
        place.setEllipsize(android.text.TextUtils.TruncateAt.END);
        place.setIncludeFontPadding(false);
        LinearLayout.LayoutParams placeLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        placeLp.setMargins(Math.round(dp(8) * k), 0, Math.round(dp(6) * k), 0);
        row.addView(place, placeLp);

        TextView check = UiKit.text(this, "✓", 16f * k, previewAccentColor(0xFF));
        check.setGravity(Gravity.CENTER);
        check.setIncludeFontPadding(false);
        check.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        check.setBackgroundResource(MiuiPickupWidgetProvider.isLightTheme(this)
                ? R.drawable.widget_done_bg_light : R.drawable.widget_done_bg_dark);
        if (picked) check.setVisibility(View.INVISIBLE);
        int box = Math.round(dp(28) * k);
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(box, box);
        checkLp.setMargins(0, 0, Math.round(dp(2) * k), 0);
        row.addView(check, checkLp);
    }

    /** 2×2 预览加一行：取件码左、实心完成按钮右，结构与真实 RemoteViews 一致。 */
    private void addSmallPreviewRow(PreviewPage page, int index, boolean picked,
                                    String codeText) {
        float scale = MiuiWidgetPrefs.fontScale(this);
        float codeScale = Math.min(scale, 1f);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView code = UiKit.text(this, "", 13f * codeScale,
                previewRowColor(index, picked ? 0x66 : 0xFF));
        code.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        code.setIncludeFontPadding(false);
        code.setGravity(Gravity.CENTER_VERTICAL);
        code.setMaxLines(1);
        code.setText(picked ? MiuiPickupWidgetProvider.strikeText(codeText) : codeText);
        LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        codeLp.setMargins(0, 0, dp(4), 0);
        row.addView(code, codeLp);

        TextView check = UiKit.text(this, "✓", 14f * Math.min(scale, 1f),
                0xFFFFFFFF);
        check.setGravity(Gravity.CENTER);
        check.setIncludeFontPadding(false);
        check.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        check.setBackgroundResource(MiuiPickupWidgetProvider.isLightTheme(this)
                ? R.drawable.widget_done_bg_light : R.drawable.widget_done_bg_dark);
        if (picked) check.setVisibility(View.INVISIBLE);
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(dp(24), dp(24));
        checkLp.setMargins(dp(4), 0, dp(2), 0);
        row.addView(check, checkLp);

        page.rows.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));
    }

    private void rebuildSegments() {
        if (fontSeg != null) {
            fontSeg.removeAllViews();
            int level = MiuiWidgetPrefs.fontLevel(this);
            addSeg(fontSeg, "小", level == MiuiWidgetPrefs.FONT_SMALL, () -> {
                MiuiWidgetPrefs.setFontLevel(this, MiuiWidgetPrefs.FONT_SMALL);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
            addSeg(fontSeg, "标准", level == MiuiWidgetPrefs.FONT_NORMAL, () -> {
                MiuiWidgetPrefs.setFontLevel(this, MiuiWidgetPrefs.FONT_NORMAL);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
            addSeg(fontSeg, "大", level == MiuiWidgetPrefs.FONT_LARGE, () -> {
                MiuiWidgetPrefs.setFontLevel(this, MiuiWidgetPrefs.FONT_LARGE);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
        }
        if (bgSeg != null) {
            bgSeg.removeAllViews();
            String t = MiuiWidgetPrefs.theme(this);
            addSeg(bgSeg, "深色", "dark".equals(t), () -> pickTheme("dark"));
            addSeg(bgSeg, "浅色", "light".equals(t), () -> pickTheme("light"));
            addSeg(bgSeg, "跟随系统", "system".equals(t), () -> pickTheme("system"));
        }
        if (rowsSeg != null) {
            rowsSeg.removeAllViews();
            // v4.0.2：「显示内容」——待取件（默认）/ 全部信息（含已取件）
            int current = MiuiWidgetPrefs.showMode(this);
            addSeg(rowsSeg, "只看待取件", current == MiuiWidgetPrefs.SHOW_PENDING, () -> {
                MiuiWidgetPrefs.setShowMode(this, MiuiWidgetPrefs.SHOW_PENDING);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
            addSeg(rowsSeg, "全部信息", current == MiuiWidgetPrefs.SHOW_ALL, () -> {
                MiuiWidgetPrefs.setShowMode(this, MiuiWidgetPrefs.SHOW_ALL);
                rebuildSegments();
                refreshPreview();
                applyToWidget();
            });
        }
    }

    /**
     * 换组件背景色（深色 / 浅色 / 跟随系统）—— 就地更新，不重建整页（v4.2.1）。
     *
     * <p>原来这里 {@code setTheme} 之后直接 {@code recreate()}：整页销毁重建，
     * 预览要重新解一次背景图、dock 的底边距还要等一帧才补上，
     * 表现就是「点一下，下面闪一下、抖一下，页面还跳回最顶上」。
     *
     * <p>其实跟主题有关的只有四处：分段按钮的选中态、透明度七块的底色
     * （浅色底 vs 深色底）、预览卡片的背景 drawable、预览里的文字色。
     * 逐个就地换掉，页面的滚动位置和预览图都不用动。
     */
    private void pickTheme(String key) {
        if (key == null || key.equals(MiuiWidgetPrefs.theme(this))) return;
        MiuiWidgetPrefs.setTheme(this, key);
        applyToWidget();
        fillAlphaStrip();          // 七块色阶的底色/字色跟着深浅走
        applyPreviewCardBackground();
        refreshPreview();          // 预览行按新主题重新取色
        refreshPaletteTint();      // 「配色」小字里的色点（单色时取主题文字色）
        // 这一拍正在分发 bgSeg 里某个按钮的点击事件，重建这一段要延后
        if (bgSeg != null) bgSeg.post(this::rebuildSegments);
    }

    private void addSeg(LinearLayout parent, String label, boolean selected, Runnable onClick) {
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

    private void refreshPreview() {
        if (previewLarge == null || previewSmall == null) return;
        refreshLargePreview(previewLarge);
        refreshSmallPreview(previewSmall);
    }

    /** 4×2 预览：字号、地点、显示内容、隐藏取件码、配色全部跟随上方设置。 */
    private void refreshLargePreview(PreviewPage page) {
        float scale = MiuiWidgetPrefs.fontScale(this);
        boolean showAll = MiuiWidgetPrefs.showAll(this);
        boolean showCode = MiuiWidgetPrefs.showCode(this);

        page.title.setTextColor(previewRowColor(0, 0xFF));
        if (page.mark != null) {
            page.mark.setImageResource(MiuiPickupWidgetProvider.isLightTheme(this)
                    ? R.drawable.widget_mark_light : R.drawable.widget_mark_dark);
        }
        page.count.setTextColor(previewAccentColor(0xFF));
        page.title.setText(showAll ? "取件记录" : "取件码");
        page.rows.removeAllViews();
        if (!showCode) {
            page.count.setText("");
            TextView sum = UiKit.text(this,
                    showAll ? "2 件待取 · 1 件已取" : "2 件待取",
                    16f * scale * page.scale, previewRowColor(0, 0xFF));
            sum.setGravity(Gravity.CENTER);
            page.rows.addView(sum, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            return;
        }
        int shown = 0;
        addLargePreviewRow(page, shown++, false, "12-3-4567", "西溪蓝海 6 幢店");
        addLargePreviewRow(page, shown++, false, "58-2-9041", "望江路驿站");
        if (showAll) addLargePreviewRow(page, shown++, true, "09-8-7654", "1 号柜");
        page.count.setText(showAll ? "2 件待取 · 1 件已取" : "2 件待取");
        for (int i = 0; i < page.rows.getChildCount(); i++) {
            View row = page.rows.getChildAt(i);
            if (!(row instanceof LinearLayout)) continue;
            LinearLayout r = (LinearLayout) row;
            if (r.getChildCount() < 3) continue;
            TextView c = (TextView) r.getChildAt(0);
            TextView pl = (TextView) r.getChildAt(1);
            TextView check = (TextView) r.getChildAt(2);
            c.setTextSize(17f * scale * page.scale);
            pl.setTextSize(11f * scale * page.scale);
            check.setTextSize(16f * scale * page.scale);
        }
    }

    /** 2×2 预览：纯取件码清单，页头固定字号防止裁切，码按实际宽度上限缩放。 */
    private void refreshSmallPreview(PreviewPage page) {
        float scale = MiuiWidgetPrefs.fontScale(this);
        boolean showAll = MiuiWidgetPrefs.showAll(this);
        boolean showCode = MiuiWidgetPrefs.showCode(this);

        page.title.setTextColor(previewRowColor(0, 0xFF));
        if (page.mark != null) {
            page.mark.setImageResource(MiuiPickupWidgetProvider.isLightTheme(this)
                    ? R.drawable.widget_mark_light : R.drawable.widget_mark_dark);
        }
        page.title.setText(showAll ? "取件记录" : "取件码");
        page.title.setTextSize(15.5f);
        page.count.setTextSize(8.5f);
        page.count.setTextColor(previewAccentColor(0xFF));
        page.rows.removeAllViews();
        if (!showCode) {
            page.count.setText("");
            TextView sum = UiKit.text(this,
                    showAll ? "2 件待取\n1 件已取" : "2 件待取",
                    16f * scale, previewAccentColor(0xFF));
            sum.setGravity(Gravity.CENTER);
            sum.setIncludeFontPadding(false);
            sum.setMaxLines(2);
            page.rows.addView(sum, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            return;
        }
        page.count.setText(showAll ? "2 待取" : "2 件待取");
        int shown = 0;
        addSmallPreviewRow(page, shown++, false, "12-3-4567");
        addSmallPreviewRow(page, shown++, false, "58-2-9041");
        if (showAll) addSmallPreviewRow(page, shown++, true, "09-8-7654");
    }

    private void applyToWidget() {
        MiuiPickupWidgetProvider.refreshAsync(this);
    }

    private int dp(float v) {
        return UiKit.dp(this, v);
    }
}
