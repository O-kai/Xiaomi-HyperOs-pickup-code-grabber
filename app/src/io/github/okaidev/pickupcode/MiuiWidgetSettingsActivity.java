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
public class MiuiWidgetSettingsActivity extends WidgetSettingsBaseActivity {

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

    /** 配色展开区的容器与箭头 */
    /** 配色按钮那一行（单色 + 四套彩色）：选中态会变，需要就地重画 */

    /**
     * 透明度七块所在的容器。
     *
     * <p>v4.2.1：从「每次点都 recreate 整页」改成「只重画这一条」。
     * 色块底色跟着深/浅主题走，主题一变这条就得重画，但整页不用动。
     */
    /** 「透明度」标题右边那行当前档位（实底/微透…），改档位时要就地改字 */

    /** 「配色」行右边那行小字（色点 + 名称/色值），选色时要实时改 */
    /** 页内展开的色盘（不弹窗，免得盖住下面的实时预览） */
    /** 透明度七块上的文字，颜色跟着配色走 */
    /** 下级的整行容器——上级关掉时要整行变淡 */
    /** 根布局 / 底部预览区：抓完背景只换这一块，不重建整页 */
    /** 屏幕像素尺寸（预览框换算要用） */
    /** 组件在桌面上的位置（v4.1.0）：预览卡片按它的宽高比渲染 */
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
    /** 桌面上到底有没有组件。示例预览要覆盖待取 + 已取，和真实组件分开算。 */
    /** 本次进页面是否已经做过「位置有没有被拖动」的静默检查 */
    /** 从「无障碍设置」回来、服务已开启 → 自动补一次重新校准 */

    /**
     * ScrollView 的固定 ID（v4.2.1）。
     *
     * <p>代码里 new 出来的视图默认没有 ID，而 View 的状态保存（包括滚动位置）
     * 只认「有 ID 的视图」—— 没有 ID 就什么都不存，重建后页面回到最顶上。
     * 这一页虽然已经不再用 {@code recreate()} 刷界面了，但旋转、切换系统深色、
     * 改系统字号这些配置变更仍会重建 Activity，给个固定 ID 就能把滚动位置带回来。
     */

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
    protected int fg(int alpha) {
        return (alpha << 24) | (MiuiPickupWidgetProvider.isLightTheme(this) ? 0x252724 : 0xF6F1E8);
    }

    /**
     * 选一个颜色（只改预览，确定才落盘）。
     *
     * <p>以前是弹窗，弹窗会把下面的实时预览整块盖住 —— 组件拉到最大时预览本就
     * 只剩一条窄带，再盖住就完全看不到效果了。现在色盘在「配色」下面就地展开，
     * 预览始终露在外面，点一个色就能看见一个色。
     */




    /** 展开/收起色盘（不弹窗，预览一直在下面露着） */


    /** 确定：写盘、刷新桌面组件、收起色盘（不重建整页） */


    /** 七段色阶条：每块直接用该档的底色画出来，点到哪块就是哪档 */


    /**
     * 重画七块色阶（不重建整页）。
     *
     * <p>选中的描边、色块本身的底色、文字色都跟「当前档位 + 深/浅主题 + 配色」有关，
     * 这三样任何一个变了都调这里。以前是整页 {@code recreate()}，页面会闪一下、
     * 滚动位置也会被重置。
     */


    /**
     * 换透明度档位（v4.2.1：就地更新，不重建整页）。
     *
     * <p>原来这里 {@code MiuiWidgetPrefs.setAlphaPct → applyToWidget → recreate}，
     * 整页销毁重建一次：预览区会闪、会抖，滚动位置还被重置。
     * 真正需要变的只有「这一条七块 + 预览卡片的背景图」。
     */


    /** 预览卡片换背景（深/浅 × 七档透明度，全在 drawable 里） */
    protected void applyPreviewCardBackground() {
        int res = MiuiPickupWidgetProvider.backgroundRes(this);
        if (previewLarge != null && previewLarge.card != null) {
            previewLarge.card.setBackgroundResource(res);
        }
        if (previewSmall != null && previewSmall.card != null) {
            previewSmall.card.setBackgroundResource(res);
        }
    }

    /** 色阶块本身的底色（实现见 WidgetThemeMath，桌面与负一屏共用） */






    /** 当前生效的配色名（挑色时用临时值，让预览/文案先跟着走） */




    /**
     * 「配色」行下面那行小字。
     *
     * <p>选了具体颜色之后显示的是**颜色本身**（色点 + 色值），不再是「单色」两个字：
     * 「单色」只说明「只有一种颜色」，不说明是哪一种，用户看不出自己选了什么。
     */


    /** 文案前面加一个该配色的色点 */


    /** row(...) 里那一列：0=标题，1=副标题 */


    /** 配色主色（单色时就是主题文字色） */
    protected int paletteTint() {
        int[] pal = MiuiPickupWidgetProvider.rampOf(currentPaletteKey(), currentCustomColor());
        if (pal != null && pal.length > 0) return pal[0] | 0xFF000000;
        return MiuiPickupWidgetProvider.isLightTheme(this) ? 0xFF252724 : 0xFFF6F1E8;
    }

    /** 配色/临时色一变，配色行小字和透明度七块的字色一起跟着变 */


    /** 某档透明度色块叠在底衬上的实际颜色（实现见 WidgetThemeMath） */


    /** 让文字色在给定底色上看得清（实现见 WidgetThemeMath） */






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


    /**
     * 按上级开关的状态刷新下级的可用性。
     *
     * <p>用「变淡 + 不可点」而不是「隐藏」：隐藏会让用户以为没这个功能；
     * 变淡保留位置和当前值，一眼能看出「它还在，只是现在不生效」。
     */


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


    /**
     * 配色按钮行：单色（含自定义）+ 四套彩色。
     *
     * <p>一行五个太挤时按权重让「单色」窄一点（它只有两个字），
     * 四套彩色各占一份 —— 4 个字刚好放得下。
     */


    /** 铺满配色按钮行（可重复调用：选中态变了只重画这一行） */


    /**
     * 重画配色按钮行（延后一拍）。
     *
     * <p>调用点常常正处在「这一行里某个按钮的点击回调」中，
     * 直接 removeAllViews 会把正在分发事件的视图摘掉。等这一轮分发完再动。
     */


    /**
     * 页内色盘（点「单色」时从按钮行下面展开）。
     *
     * <p>不做弹窗：弹窗正好压在实时预览上，把「边调边看」这件事废掉了。
     * 展开在页面里，预览始终在下面露着，选一个色就能看到预览跟着变。
     */




    /**
     * 四套预设：点一下直接生效。
     *
     * <p>v4.2.1：不再 {@code recreate()}。整页重建会让预览闪一下、滚动位置回顶，
     * 而实际要变的只有「配色行的小字 + 配色按钮的选中态 + 透明度七块的字色 + 预览行」。
     */


    /** 分段小标题：左标题、右当前值（都为正文色，靠字号区分层级） */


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

    protected View buildPreviewDock(WidgetPlacement pl, boolean onDesktop,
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
                ViewGroup.LayoutParams.MATCH_PARENT, dp(26)));

        TextView divider = new TextView(this);
        divider.setBackgroundColor(MiuiPickupWidgetProvider.fg(this, 0x24));
        LinearLayout.LayoutParams dividerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dividerLp.setMargins(0, dp(3), 0, 0);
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


    /** 手势条 / 导航栏高度（px）；拿不到返回 0 */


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


    /**
     * @param onUseEstimate 点「先用估算」后要做的事（重新校准流程里是继续抓背景）；
     *                      为 null 表示只是解释一下
     */




    /** 开一次透明页抓背景，回来刷新界面 */
    /**
     * 本 App 的无障碍服务现在是不是开着。
     *
     * <p>覆盖安装会把它从「已启用」里踢出去（系统认为服务变了），
     * 用户不知道，只会觉得「又不准了」。这里读一次做提示，不申请任何权限。
     */






    /**
     * 只重画底部预览区（v4.2.1）。
     *
     * <p>抓完背景回来要换图、可能还要换宽高比，以前是整页 {@code recreate()}：
     * 设置卡片会重新构建、滚动位置也回到顶上。其实上面那块完全没变，
     * 换掉 dock 一块就够。
     */


    /** 状态栏高度：整屏铺满后，标题栏要自己让出这一段 */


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

        // 与桌面标准组件同款：半透明圆底 + 勾 + 阴影；深色主题白勾，浅色主题深勾。
        boolean lightTheme = MiuiPickupWidgetProvider.isLightTheme(this);
        TextView check = UiKit.text(this, "✓", 14f * k, lightTheme ? 0xFF1C1C1E : 0xFFFFFFFF);
        check.setGravity(Gravity.CENTER);
        check.setIncludeFontPadding(false);
        check.setShadowLayer(dp(4), 0, dp(1.5f), lightTheme ? 0xE6FFFFFF : 0xCC000000);
        check.setBackgroundResource(R.drawable.widget_done_bg);
        if (picked) check.setVisibility(View.INVISIBLE);
        int box = Math.round(dp(24) * k);
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(box, box);
        checkLp.setMargins(0, 0, Math.round(dp(2) * k), 0);
        row.addView(check, checkLp);
    }

    /** 2×2 预览加一行：只有取件码，行高按权重铺满正文（与真实组件一致）。 */
    private void addSmallPreviewRow(PreviewPage page, int index, boolean picked,
                                    String codeText) {
        float scale = MiuiWidgetPrefs.fontScale(this);
        float codeScale = Math.min(scale, 1f);
        TextView code = UiKit.text(this, "", 17f * codeScale,
                previewRowColor(index, picked ? 0x66 : 0xFF));
        code.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        code.setIncludeFontPadding(false);
        code.setGravity(Gravity.CENTER_VERTICAL);
        code.setMaxLines(1);
        code.setText(picked ? MiuiPickupWidgetProvider.strikeText(codeText) : codeText);
        page.rows.addView(code, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(28)));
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




    protected void refreshPreview() {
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
            // 勾与桌面组件一样不随字体缩放，保持 14sp × 预览比例
            check.setTextSize(14f * page.scale);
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





    // ===== WidgetSettingsBaseActivity 的偏好 / Provider 钩子 =====
    @Override protected int prefFontLevel() { return MiuiWidgetPrefs.fontLevel(this); }
    @Override protected void prefSetFontLevel(int level) { MiuiWidgetPrefs.setFontLevel(this, level); }
    @Override protected String prefTheme() { return MiuiWidgetPrefs.theme(this); }
    @Override protected void prefSetTheme(String v) { MiuiWidgetPrefs.setTheme(this, v); }
    @Override protected int prefShowMode() { return MiuiWidgetPrefs.showMode(this); }
    @Override protected void prefSetShowMode(int mode) { MiuiWidgetPrefs.setShowMode(this, mode); }
    @Override protected boolean prefShowCode() { return MiuiWidgetPrefs.showCode(this); }
    @Override protected String prefPalette() { return MiuiWidgetPrefs.palette(this); }
    @Override protected void prefSetPalette(String v) { MiuiWidgetPrefs.setPalette(this, v); }
    @Override protected int prefCustomColor() { return MiuiWidgetPrefs.customColor(this); }
    @Override protected void prefSetCustomColor(int color) { MiuiWidgetPrefs.setCustomColor(this, color); }
    @Override protected int prefAlphaIndex() { return MiuiWidgetPrefs.alphaIndex(this); }
    @Override protected int[] prefAlphaSteps() { return MiuiWidgetPrefs.ALPHA_STEPS; }
    @Override protected String[] prefAlphaNames() { return MiuiWidgetPrefs.ALPHA_NAMES; }
    @Override protected void prefSetAlphaPct(int pct) { MiuiWidgetPrefs.setAlphaPct(this, pct); }
    @Override protected boolean prefIsLightTheme() { return MiuiPickupWidgetProvider.isLightTheme(this); }
    @Override protected int[] prefRampOf(String key, int color) { return MiuiPickupWidgetProvider.rampOf(key, color); }
    @Override protected void prefRefreshWidget() { MiuiPickupWidgetProvider.refreshAsync(this); }

}
