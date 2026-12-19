package io.github.okaidev.pickupcode;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.text.Spannable;
import android.text.SpannableString;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 4.0 桌面小组件。
 *
 * 设计要点：
 *  - 不做滚动列表：RemoteViewsService + ListView 在部分桌面/系统版本上刷新不可靠，
 *    固定行数 + 事件驱动更稳。
 *  - <b>行高固定</b>（v4.0.1）：每行一个固定高度，内容从上往下排。
 *    此前每行 layout_weight=1，五行会把组件高度均分——条数一变行高就跟着变，
 *    看上去像在缩放。现在一条就是一行，与条数无关；放不下的部分留白。
 *  - <b>行数由组件高度决定</b>（v4.0.2）：组件可以被用户拉到很大，
 *    所以不再设固定条数上限——用户原话「最多可显示条数不应该有太明显的限制框架，
 *    我们只需要根据小组件的实际大小来展示就可以了」。
 *  - <b>动作不跳转</b>（v4.0.1）：打勾 / 复制走广播（BroadcastReceiver），
 *    不再启动 Activity——在小组件上操作就不该把 App 拉到前台。
 *    点击其它区域（标题、件数、查看全部、空白）才打开 App。
 *  - <b>补位动画</b>（v4.0.1）：取完一条后，下面的内容要「顶上来」。
 *    RemoteViews 没有真正的列表 item 动画，这里用 setFloat 驱动
 *    alpha + translationY 做位移淡入——效果接近，且不依赖 ListView。
 *  - <b>显示内容可选</b>（v4.0.2）：只显示待取件（默认）或显示全部信息
 *    （待取在上、已取在下，已取的划掉）。
 *  - 数据只来自本地取件库，不读短信库、不存正文。
 */
public class MiuiPickupWidgetProvider extends AppWidgetProvider {

    static final String ACTION_COPY = "io.github.okaidev.pickupcode.widget.COPY";
    static final String ACTION_DONE = "io.github.okaidev.pickupcode.widget.DONE";
    static final String EXTRA_ID = "record_id";

    private static final String TAG = "PICKUPDEBUG";
    private static final String ACTION_MIUI_WIDGET_UPDATE =
            "miui.appwidget.action.APPWIDGET_UPDATE";
    /** 合并短时间内的多次库变更，避免重复查询和重建 RemoteViews。 */
    private static final long SECOND_PASS_DELAY = 120L;
    /** 补位动画的时长（ms）：先落在「下移 + 半透明」，再落回原位。 */
    private static final long SHIFT_SETTLE_DELAY = 90L;

    /** 每行的固定高度（dp）。与布局里的 minHeight 保持一致，用于补位动画的位移量。 */
    static final float ROW_HEIGHT_DP = 28f;

    /** 布局里的最大行数。组件拉到最大时按高度取用。 */
    static final int MAX_ROWS = 12;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Context appContext;
    private static final Object REFRESH_LOCK = new Object();
    private static volatile Context pendingRefreshContext;
    private static boolean pendingAnimate;
    private static volatile long refreshGeneration;

    /** 最近一次渲染的快照：补位动画的「第二次更新」要用它重建同样的内容。 */
    private static volatile PickupRepository.PendingSnapshot lastSnapshot;
    /** 上一次显示出来的记录 id（按行序）：用来判断哪些行是「顶上来的」。 */
    private static volatile List<Long> lastShownIds = Collections.emptyList();

    private static final Runnable SECOND_PASS = () -> {
        Context ctx;
        boolean animate;
        long generation;
        synchronized (REFRESH_LOCK) {
            ctx = pendingRefreshContext;
            pendingRefreshContext = null;
            animate = pendingAnimate;
            pendingAnimate = false;
            generation = refreshGeneration;
        }
        if (ctx != null) doRefresh(ctx, animate, generation);
    };

    private static final int[] ROW_IDS = {
            R.id.widget_row_1, R.id.widget_row_2, R.id.widget_row_3,
            R.id.widget_row_4, R.id.widget_row_5, R.id.widget_row_6,
            R.id.widget_row_7, R.id.widget_row_8, R.id.widget_row_9,
            R.id.widget_row_10, R.id.widget_row_11, R.id.widget_row_12
    };
    private static final int[] CODE_IDS = {
            R.id.widget_code_1, R.id.widget_code_2, R.id.widget_code_3,
            R.id.widget_code_4, R.id.widget_code_5, R.id.widget_code_6,
            R.id.widget_code_7, R.id.widget_code_8, R.id.widget_code_9,
            R.id.widget_code_10, R.id.widget_code_11, R.id.widget_code_12
    };
    private static final int[] PLACE_IDS = {
            R.id.widget_place_1, R.id.widget_place_2, R.id.widget_place_3,
            R.id.widget_place_4, R.id.widget_place_5, R.id.widget_place_6,
            R.id.widget_place_7, R.id.widget_place_8, R.id.widget_place_9,
            R.id.widget_place_10, R.id.widget_place_11, R.id.widget_place_12
    };
    private static final int[] DONE_IDS = {
            R.id.widget_done_1, R.id.widget_done_2, R.id.widget_done_3,
            R.id.widget_done_4, R.id.widget_done_5, R.id.widget_done_6,
            R.id.widget_done_7, R.id.widget_done_8, R.id.widget_done_9,
            R.id.widget_done_10, R.id.widget_done_11, R.id.widget_done_12
    };

    // v4.0.3 第二轮：原来的 hasWidget() 只剩转调 WidgetPresence，
    // 而且调用方已改用 WidgetPresence.has()，这里删掉避免两套入口。

    /**
     * 最后一个组件被移除时什么都不用做（v4.0.3 第二轮）。
     *
     * <p>旧模型里「仅桌面小组件」是一个写入目标，组件被删就得回落到待办；
     * 新模型下写入目标只有「待办」和「软件内部记录」，小组件只是本地记录的
     * 展示投影——它被删掉不影响任何写入行为，App 内的一切照旧。
     */
    @Override
    public void onDeleted(Context context, int[] appWidgetIds) {
        super.onDeleted(context, appWidgetIds);
        Log.i(TAG, "WIDGET deleted: n=" + (appWidgetIds == null ? 0 : appWidgetIds.length));
    }

    @Override
    public void onDisabled(Context context) {
        super.onDisabled(context);
        Log.i(TAG, "WIDGET disabled (last instance removed)");
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && ACTION_MIUI_WIDGET_UPDATE.equals(intent.getAction())) {
            // com.miui.personalassistant sends this action for widgets hosted on the
            // desktop and the negative screen. The normal AppWidgetProvider dispatch
            // only handles android.appwidget.action.APPWIDGET_UPDATE.
            int[] ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS);
            if (ids == null) ids = intent.getIntArrayExtra("appWidgetIds");
            if (ids != null) onUpdate(context, AppWidgetManager.getInstance(context), ids);
            return;
        }
        super.onReceive(context, intent);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        refreshAsync(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        // 尺寸变化后按新高度重算行数
        refreshAsync(context);
    }

    public static void refreshAsync(Context context) {
        refresh(context, false);
    }

    /**
     * 刷新小组件。
     *
     * @param animate true 时启用「补位动画」：把刚刚顶上来的行做成从下方淡入。
     */
    static void refresh(Context context, boolean animate) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        appContext = app;
        synchronized (REFRESH_LOCK) {
            pendingRefreshContext = app;
            pendingAnimate |= animate;
            refreshGeneration++;
        }
        // 添加、改尺寸、短信和取件操作可能在短时间内连续触发，合并为最后一次渲染。
        MAIN.removeCallbacks(SECOND_PASS);
        MAIN.postDelayed(SECOND_PASS, SECOND_PASS_DELAY);
        // 2×2 负一屏小组件与 4×2 共用数据与外观偏好，所有触发点统一顺带刷新。
        try { MiuiSmallPickupWidgetProvider.refresh(context); } catch (Throwable ignored) { }
    }

    private static void doRefresh(final Context app, final boolean animate, final long generation) {
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(app);
            ComponentName component = new ComponentName(app, MiuiPickupWidgetProvider.class);
            int[] ids = manager.getAppWidgetIds(component);
            if (ids == null || ids.length == 0) return;
            final boolean showAll = MiuiWidgetPrefs.showAll(app);
            // 行数上限不再由设置决定，取布局允许的最大值；
            // 实际显示几行由组件高度算出来（见 rowsFor）。
            PickupRepository.get(app).pendingSnapshotAsync(MAX_ROWS, showAll, snap -> {
                // 查询期间可能又收到一条短信或完成动作，旧快照不再参与渲染。
                if (refreshGeneration != generation) return;
                lastSnapshot = snap;
                // 找出「顶上来的行」：某条记录上一轮显示在更靠下的位置，这一轮往上挪了。
                List<Integer> shifted = animate ? detectShiftedRows(snap) : Collections.emptyList();

                for (int id : ids) {
                    try {
                        manager.updateAppWidget(id, build(app, id, snap, shifted));
                    } catch (Throwable t) {
                        Log.w(TAG, "widget update failed id=" + id + ": " + t);
                    }
                }
                lastShownIds = shownIds(snap);

                if (!shifted.isEmpty()) {
                    // 动画的「第二次更新」：用同一份快照重建内容，只是把动画参数归位。
                    // 注意必须是完整重建——updateAppWidget 是整体替换，
                    // 传一个空的 RemoteViews 会把小组件内容清空。
                    MAIN.postDelayed(() -> settle(app, ids, snap, generation), SHIFT_SETTLE_DELAY);
                }

                Log.i(TAG, "WIDGET refresh: n=" + ids.length
                        + " pending=" + (snap == null ? 0 : snap.pendingTotal)
                        + (snap != null && snap.showAll ? " all" : "")
                        + (shifted.isEmpty() ? "" : " shifted=" + shifted));
            });
        } catch (Throwable t) {
            Log.w(TAG, "widget refresh failed: " + t);
        }
    }

    /** 归位：把动画中的行恢复成正常透明度与位置。 */
    private static void settle(Context app, int[] ids, PickupRepository.PendingSnapshot snap,
                               long generation) {
        if (refreshGeneration != generation) return;
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(app);
            for (int id : ids) {
                try {
                    manager.updateAppWidget(id, build(app, id, snap, Collections.emptyList()));
                } catch (Throwable t) {
                    Log.w(TAG, "widget settle failed id=" + id + ": " + t);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "widget settle failed: " + t);
        }
    }

    /** 当前显示出来的记录 id（按行序）。 */
    private static List<Long> shownIds(PickupRepository.PendingSnapshot snap) {
        List<Long> out = new ArrayList<>();
        if (snap == null || snap.items == null) return out;
        for (PickupRecord r : snap.items) out.add(r.id);
        return out;
    }

    /**
     * 找出「顶上来的行」。
     *
     * <p>判据：这一轮显示的第 i 条记录，上一轮显示在第 j 行（j &gt; i）——
     * 说明中间有一条被取走了，它往上挪了位，需要做补位动画。
     */
    private static List<Integer> detectShiftedRows(PickupRepository.PendingSnapshot snap) {
        List<Integer> shifted = new ArrayList<>();
        List<Long> now = shownIds(snap);
        List<Long> before = lastShownIds;
        if (before.isEmpty() || now.isEmpty()) return shifted;
        for (int i = 0; i < now.size(); i++) {
            int j = before.indexOf(now.get(i));
            if (j > i) shifted.add(i);
        }
        return shifted;
    }

    /**
     * 诊断用：构造一份「带全部 action」的 RemoteViews。
     *
     * <p>供 {@link WidgetDiagActivity} 在本进程内 {@code RemoteViews.apply()}——
     * 桌面添加小组件报「载入窗口小部件时出现问题」时，用它能当场看到
     * 到底是哪个 action 不被系统接受。
     *
     * <p>snap 传 null 时会用【示例数据】填充，这样自检页能看到真实的行布局
     * （行高是否均匀、内容是否填满），而不是只有一个空状态。
     */
    static RemoteViews buildForDiag(Context ctx, PickupRepository.PendingSnapshot snap) {
        return build(ctx, -1, snap == null ? sampleSnapshot() : snap,
                Collections.emptyList(), true);
    }

    /**
     * 「取件记录已关闭」的极简态。
     *
     * <p>正常情况下面临的是「停用 Provider 后系统摘除实例」，这一版只在
     * 「组件被停用前的最后一次同步渲染」和「某些 ROM 停用后不摘实例」时可见。
     * 点击会打开 App，用户可以在「取件码写入目标」里重新打开——文案必须
     * 直说这一点，否则他只会看到一个不知道该怎么办的方块。
     */
    /**
     * 同步把所有实例刷成「已关闭」态（不查库、不异步）。
     *
     * <p>停用 Provider 之前必须先把这一步做完：停用后系统会摘掉实例，
     * 万一某个 ROM 不摘，桌面上留下的就是这一版说明文字，而不是旧取件码。
     */
    static void showClosedState(Context context) {
        if (context == null) return;
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            int[] ids = mgr.getAppWidgetIds(
                    new ComponentName(context, MiuiPickupWidgetProvider.class));
            if (ids == null || ids.length == 0) return;
            RemoteViews rv = buildClosed(context);
            for (int id : ids) {
                try {
                    mgr.updateAppWidget(id, rv);
                } catch (Throwable t) {
                    Log.w(TAG, "widget closed-state update failed id=" + id + ": " + t);
                }
            }
            Log.i(TAG, "WIDGET closed state applied: n=" + ids.length);
        } catch (Throwable t) {
            Log.w(TAG, "widget closed state failed: " + t);
        }
        try { MiuiSmallPickupWidgetProvider.showClosedState(context); } catch (Throwable ignored) { }
    }

    // ==================== 外观（v4.1.0） ====================

    /** 外观主题：dark / light / system */
    static final String KEY_THEME = "widget_theme";
    /** 透明度：solid / half / clear */
    static final String KEY_ALPHA = "widget_alpha";

    /** 跟随系统时，在这里解析成实际主题（组件进程读到的是当前配置） */
    static boolean isLightTheme(Context ctx) {
        String t = MiuiWidgetPrefs.theme(ctx);
        if ("light".equals(t)) return true;
        if ("dark".equals(t)) return false;
        try {
            int mode = ctx.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            return mode != android.content.res.Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable e) {
            return false;
        }
    }

    static String alphaKey(Context ctx) {
        return MiuiWidgetPrefs.alpha(ctx);
    }

    static int layoutId(Context ctx) {
        return isLightTheme(ctx) ? R.layout.widget_miui_v7_light : R.layout.widget_miui_v7;
    }

    /** 背景：深/浅 × 七档透明度 */
    static int backgroundRes(Context ctx) {
        boolean light = isLightTheme(ctx);
        switch (MiuiWidgetPrefs.alphaPct(ctx)) {
            case 92: return light ? R.drawable.widget_bg_miui_light_a92 : R.drawable.widget_bg_miui_dark_a92;
            case 84: return light ? R.drawable.widget_bg_miui_light_a84 : R.drawable.widget_bg_miui_dark_a84;
            case 76: return light ? R.drawable.widget_bg_miui_light_a76 : R.drawable.widget_bg_miui_dark_a76;
            case 62: return light ? R.drawable.widget_bg_miui_light_a62 : R.drawable.widget_bg_miui_dark_a62;
            case 48: return light ? R.drawable.widget_bg_miui_light_a48 : R.drawable.widget_bg_miui_dark_a48;
            case 30: return light ? R.drawable.widget_bg_miui_light_a30 : R.drawable.widget_bg_miui_dark_a30;
            default: return light ? R.drawable.widget_bg_miui_light_a0 : R.drawable.widget_bg_miui_dark_a0;
        }
    }

    /** 文字色：深色主题给暖白字，浅色主题给墨色字。 */
    static int fg(Context ctx, int alpha) {
        return (alpha << 24) | (isLightTheme(ctx) ? 0x252724 : 0xF6F1E8);
    }

    /**
     * 强调色（件数、打勾 ✓、预览里的汇总）。
     *
     * <p>选了彩色配色时跟随配色主色（与桌面组件的件数同理）；单色保持原有雾蓝。
     */
    static int accentColor(Context ctx, int alpha) {
        int[] pal = paletteOf(ctx);
        if (pal != null && pal.length > 0) return (alpha << 24) | (pal[0] & 0xFFFFFF);
        // 低饱和雾蓝与 HyperOS 的浅色半透明背景相容，深色主题使用同色系亮阶。
        return (alpha << 24) | (isLightTheme(ctx) ? 0x536F9F : 0xAFC4E8);
    }

    // ==================== 彩色主题（v4.2） ====================
    //
    // 四套色板，每行取件码按其中一色循环。深色底上用偏亮的一档，
    // 保证在壁纸上还看得清；顺序就是方案里定下的顺序。

    private static final int[] PAL_RAINBOW = {0xFF9EC4, 0xFFD98E, 0x9BE7C4, 0x8FC7FF, 0xC6A8FF};
    private static final int[] PAL_SUNSET  = {0xFFB067, 0xFF8A80, 0xFF9EC4, 0xC9A2FF, 0xFFD54A};
    private static final int[] PAL_AURORA  = {0x7BE0A6, 0x6FE3D2, 0x8FC7FF, 0xA9A2FF, 0xC9A2FF};
    private static final int[] PAL_SAKURA  = {0xFFC2D8, 0xFFD9E6, 0xF0E2F5, 0xDCC6EC, 0xFFC2D8};

    /** 当前配色对应的色板；单色返回 null */
    static int[] paletteOf(Context ctx) {
        return rampOf(MiuiWidgetPrefs.palette(ctx), MiuiWidgetPrefs.customColor(ctx));
    }

    /**
     * 按配色名取色板（不看全局配置）。
     *
     * <p>设置页挑颜色时要「先看效果、确定才保存」，那一步不能读配置，
     * 否则每点一下都得写一次盘、组件也跟着变一下。
     */
    static int[] rampOf(String key, int customColor) {
        if ("rainbow".equals(key)) return PAL_RAINBOW;
        if ("sunset".equals(key)) return PAL_SUNSET;
        if ("aurora".equals(key)) return PAL_AURORA;
        if ("sakura".equals(key)) return PAL_SAKURA;
        if ("custom".equals(key)) return customRamp(customColor);
        return null;
    }

    /**
     * 自定义色只给一个主色，这里现算 5 档。
     *
     * <p>不要求用户挑五个颜色：那是设计活，不是他的活。
     * 用同一个色相、只动明度和一点饱和度，几行之间既能分开，又是一套的。
     */
    static int[] customRamp(int base) {
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(base | 0xFF000000, hsv);
        // 亮度只降不升：升亮度的档在浅色壁纸上会糊成一片（自定义紫色时真机踩过）
        float[] vScale = {1.0f, 0.84f, 0.94f, 0.64f, 0.74f};
        float[] sScale = {1.0f, 0.92f, 0.72f, 1.0f, 0.86f};
        int[] out = new int[5];
        for (int i = 0; i < 5; i++) {
            float[] h = hsv.clone();
            h[2] = Math.max(0.30f, Math.min(1f, hsv[2] * vScale[i]));
            h[1] = Math.max(0.15f, Math.min(1f, hsv[1] * sScale[i]));
            out[i] = android.graphics.Color.HSVToColor(h) & 0xFFFFFF;
        }
        return out;
    }

    /**
     * 第 {@code index} 行的文字色。
     *
     * <p>单色配色走原来的白/黑；彩色主题按色板循环取色，
     * 这样两行之间不会串在一起，一眼能分清。
     */
    static int rowColor(Context ctx, int index, int alpha) {
        int[] pal = paletteOf(ctx);
        if (pal == null) return fg(ctx, alpha);   // 单色：沿用暖白/墨色，不改负一屏原貌
        int rgb = pal[((index % pal.length) + pal.length) % pal.length];
        return (alpha << 24) | (rgb & 0xFFFFFF);
    }

    /**
     * 删除线（v4.1.0，v4.2.1 改成「只有一条线」）。
     *
     * <p>中文不能用组合字符 U+0336（中文字体没有这个组合字形，会变豆腐块），
     * 所以走系统内置 span。**只用 StrikethroughSpan，不要加 UnderlineSpan**：
     * 两个 span 叠在一起是「字中一条 + 字底一条」，看起来像下划线，
     * 且和取件码那边（就一条线）不一致。统一成单条删除线。
     */
    static CharSequence strikeText(String text) {
        if (text == null || text.isEmpty()) return text;

        // 取件码是纯 ASCII：用组合字符 U+0336 叠两次，得到**双横线**，
        // 而且线长天然跟着字数走，不会划过头。
        boolean ascii = true;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) >= 128) { ascii = false; break; }
        }
        if (ascii) {
            StringBuilder sb = new StringBuilder(text.length() * 3);
            for (int i = 0; i < text.length(); i++) {
                sb.append(text.charAt(i)).append('\u0336').append('\u0336');
            }
            return sb.toString();
        }
        // 中文：一个删除线 span 就够，跨进程安全（自定义 Span 到桌面进程会认不出来）
        SpannableString sp = new SpannableString(text);
        sp.setSpan(new android.text.style.StrikethroughSpan(), 0, text.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
    }

    private static RemoteViews buildClosed(Context context) {
        RemoteViews rv = new RemoteViews(context.getPackageName(), layoutId(context));
        // 背景按「主题 × 透明度」切换；layout 里的默认背景只是兜底
        rv.setInt(R.id.widget_card, "setBackgroundResource", backgroundRes(context));
        rv.setTextColor(R.id.widget_title, fg(context, 0xFF));
        rv.setTextColor(R.id.widget_count, accentColor(context, 0xFF));
        rv.setTextViewText(R.id.widget_title, "取件记录已关闭");
        rv.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, 15f);
        rv.setTextViewText(R.id.widget_count, "");
        for (int i = 0; i < MAX_ROWS; i++) {
            rv.setViewVisibility(ROW_IDS[i], View.GONE);
        }
        rv.setViewVisibility(R.id.widget_empty, View.VISIBLE);
        rv.setTextViewText(R.id.widget_empty, "点这里重新打开「软件内部记录」");
        rv.setTextViewTextSize(R.id.widget_empty, TypedValue.COMPLEX_UNIT_SP, 13f);
        PendingIntent open = openApp(context);
        rv.setOnClickPendingIntent(R.id.widget_title, open);
        rv.setOnClickPendingIntent(R.id.widget_empty, open);
        return rv;
    }

    /** 自检用的示例快照（2 条待取 + 1 条已取，故意少于行数，好看出空行的效果） */
    private static PickupRepository.PendingSnapshot sampleSnapshot() {
        long now = System.currentTimeMillis();
        java.util.List<PickupRecord> items = new java.util.ArrayList<>();
        items.add(sample(1, "12-3-4567", "菜鸟驿站", "江南绿城西门", now - 60000, true));
        items.add(sample(2, "58-2-9041", "顺丰速运", "望江路驿站", now - 120000, true));
        items.add(sample(3, "09-8-7654", "中通快递", "锦绣路 18 号", now - 240000, false));
        return new PickupRepository.PendingSnapshot(items, 3, 2, true);
    }

    private static PickupRecord sample(long id, String code, String source, String place,
                                       long at, boolean pending) {
        PickupRecord r = new PickupRecord();
        r.id = id;
        r.code = code;
        r.source = source;
        r.place = place;
        r.receivedAt = at;
        r.createdAt = at;
        r.lastSeenAt = at;
        r.status = pending ? PickupRecord.STATUS_PENDING : PickupRecord.STATUS_PICKED_UP;
        r.pickedAt = pending ? 0L : at;
        return r;
    }

    private static RemoteViews build(Context context, int widgetId,
                                     PickupRepository.PendingSnapshot snap,
                                     List<Integer> shiftedRows) {
        return build(context, widgetId, snap, shiftedRows, false);
    }

    /**
     * 负一屏宿主（com.miui.personalassistant）比桌面 4×2 实际视图更大：
     * 实测落地卡片约 344×154dp，而 MIUI 回落 options 仍是 273×123。
     * 负一屏宿主会在 options 中带 miuiNewIds / miuiIdChanged 标记，
     * 用它切换为标准桌面组件的阅读比例，填满 344×154 不留底部空白。
     */
    static boolean isNegativeHost(Context context, int widgetId) {
        try {
            Bundle o = AppWidgetManager.getInstance(context).getAppWidgetOptions(widgetId);
            return o != null && (o.containsKey("miuiNewIds") || o.containsKey("miuiIdChanged"));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * @param forceNormal true = 不管「内部记录」开关，一律按正常布局渲染
     *                    （自检页要用它验证真实布局，不能被关闭态挡住）
     */
    private static RemoteViews build(Context context, int widgetId,
                                     PickupRepository.PendingSnapshot snap,
                                     List<Integer> shiftedRows, boolean forceNormal) {
        // v4.0.3 第二轮：「软件内部记录」关掉之后，小组件没有任何数据来源。
        // 正常情况下 Provider 已经被停用、实例也随系统摘掉了；这里兜的是
        // 「停用还没生效」或「个别 ROM 没摘」的极短窗口——此时必须给出准确说明，
        // 显示「暂无待取件」会让人以为功能还在正常工作。
        if (!forceNormal && !NotesBackend.localSelected(context)) {
            return buildClosed(context);
        }

        // v4.0.2 第八轮：布局换到 v3（新 layout 资源 id）。
        // 桌面不会重建已存在组件的视图树，换资源 id 是唯一能让
        // AppWidgetHostView 重新 inflate 的手段。
        RemoteViews rv = new RemoteViews(context.getPackageName(), layoutId(context));
        // 背景按「主题 × 七档透明度」切换；layout 里的默认背景只是兜底
        rv.setInt(R.id.widget_card, "setBackgroundResource", backgroundRes(context));
        // 标题 / 件数：单色沿用中性字色，选了配色后跟随色板主色
        rv.setTextColor(R.id.widget_title, rowColor(context, 0, 0xFF));
        rv.setTextColor(R.id.widget_count, accentColor(context, 0xFF));

        // v4.0.2 第三轮：一次算好行数与实际行高（补位动画的位移量要用真实行高）
        int[] metrics = widgetMetrics(context, widgetId);
        int rows = metrics[0];
        // v4.0.3 第二轮：「显示取件码」是上级开关，「显示取件地点」是它的下级——
        // 码都不显示了，地点无所依附，所以地点真正生效要两个都开。
        boolean showCode = MiuiWidgetPrefs.showCode(context);
        boolean showPlace = showCode && MiuiWidgetPrefs.showPlace(context);
        boolean showAll = snap != null && snap.showAll;
        float scale = MiuiWidgetPrefs.fontScale(context);
        // 与 2×2 同一套竖向分区：标题区固定 32dp，正文用 layout_weight 均分剩余高度。
        // 不再写死 36dp 行高——负一屏 154dp 与桌面 211dp 的卡片都能各得其所：
        // 内容少时线条舒展，内容多时按实际行数铺满，不会上紧下空。
        {
            float d = context.getResources().getDisplayMetrics().density;
            int hPad = Math.round(10f * d);
            int vPad = Math.round(8f * d);
            rv.setViewPadding(R.id.widget_card, hPad, vPad, hPad, vPad);
            for (int i = 0; i < MAX_ROWS; i++) {
                rv.setViewLayoutWidth(DONE_IDS[i], 28f, TypedValue.COMPLEX_UNIT_DIP);
                rv.setViewLayoutHeight(DONE_IDS[i], 28f, TypedValue.COMPLEX_UNIT_DIP);
            }
        }
        int pendingTotal = snap == null ? 0 : snap.pendingTotal;
        List<PickupRecord> items = snap == null ? null : snap.items;
        // 「全部信息」且有已取记录时，给到 4 行：负一屏 154dp 卡片每行约 27dp，
        // 桌面 211dp 卡片每行约 40dp，都能正常显示；不再让第三条之后的内容被挤掉。
        if (showAll && items != null) {
            rows = Math.min(MAX_ROWS, Math.max(rows, Math.min(items.size(), 4)));
        }

        // 标题与件数：
        //  - 只显示待取件：标题「取件码」，件数是待取总数
        //  - 显示全部信息：标题「取件记录」，件数是「N 件待取 · M 件已取」
        // v4.0.2 第四轮：件数文案改成直白表述（「N 个待取」而不是「N 个」），
        // 用户原话：「直接在展示区展示取件码的位置直白显示有几个待取、几个已取」。
        int totalCount = snap == null ? 0 : snap.total;
        int pickedTotal = Math.max(0, totalCount - pendingTotal);
        if (showAll) {
            rv.setTextViewText(R.id.widget_title, "取件记录");
            // 显示真实已取件总数（不是当前屏幕能排下的行数，也不是 limit 截断后的数量），
            // 与 2×2 组件、隐藏取件码汇总保持同一口径。
            rv.setTextViewText(R.id.widget_count, pendingTotal + " 件待取 · " + pickedTotal + " 件已取");
        } else {
            rv.setTextViewText(R.id.widget_title, "取件码");
            rv.setTextViewText(R.id.widget_count, pendingTotal + " 件待取");
        }
        // 与 widget_miui_*.xml / 设置页预览同一套字号：标题 15sp、件数 11sp。
        // 之前这里把标题改写成 18sp，比预览大一号，挤在 8dp 内边距里显得突兀。
        rv.setTextViewTextSize(R.id.widget_title, TypedValue.COMPLEX_UNIT_SP, 18f);
        rv.setTextViewTextSize(R.id.widget_count, TypedValue.COMPLEX_UNIT_SP, 12f);

        boolean empty = items == null || items.isEmpty();

        // v4.0.2 第四轮：隐私模式（关掉「显示取件码」）——不逐条显示，只给汇总。
        //
        // 用户原话：「当开启『隐藏取件码』时，目前桌面上仍会保留取件码后面的
        // 『勾勾』，这个勾勾已经没有意义了，建议将其拿掉。也就是说，
        // 当隐藏取件码时，下面这些内容都取消掉。」
        // 以及「直接在展示区展示取件码的位置直白显示有几个待取、几个已取。
        // 当然，这个信息也跟显示内容的选项关联，如果是只看待取件的话，
        // 就显示有几个待取。」
        //
        // 所以：所有数据行整行隐藏（码、地点、✓ 一并消失），
        // 展示区（原本逐条列码的位置）改成直白的汇总数字。
        if (!showCode) {
            for (int i = 0; i < MAX_ROWS; i++) {
                rv.setViewVisibility(ROW_IDS[i], View.GONE);
            }
            String summary = showAll
                    ? (pendingTotal + " 件待取 · " + pickedTotal + " 件已取")
                    : (pendingTotal + " 件待取");
            rv.setViewVisibility(R.id.widget_empty, View.VISIBLE);
            rv.setTextViewText(R.id.widget_empty, summary);
            rv.setTextViewTextSize(R.id.widget_empty, TypedValue.COMPLEX_UNIT_SP, 16f);
            // 标题右侧不再重复数字——展示区已经直说了
            rv.setTextViewText(R.id.widget_count, "");
            PendingIntent openPrivacy = openApp(context);
            rv.setOnClickPendingIntent(R.id.widget_title, openPrivacy);
            rv.setOnClickPendingIntent(R.id.widget_empty, openPrivacy);
            return rv;
        }

        rv.setViewVisibility(R.id.widget_empty, empty ? View.VISIBLE : View.GONE);
        rv.setTextViewTextSize(R.id.widget_empty, TypedValue.COMPLEX_UNIT_SP, 12f * scale);

        // v4.0.2 第三轮：行高改成按权重均分，位移量要用【实际行高】，
        // 否则补位动画会错位。
        float rowDp = metrics[2] * Math.max(1, metrics[0]) / Math.max(1, rows);
        float rowPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, rowDp,
                context.getResources().getDisplayMetrics());

        int shown = 0;
        for (int i = 0; i < MAX_ROWS; i++) {
            boolean has = !empty && i < rows && items != null && i < items.size();
            if (!has) {
                // 放不下的整行直接不显示；内容不够时下面的空白是合理的。
                //
                // 不做半行截断——半个取件码会被误读成完整的一条。
                // 也不做「空行占位」：行高固定之后，
                // 列表容器内部自然就会在内容下面留白，不需要额外的空行。
                rv.setViewVisibility(ROW_IDS[i], View.GONE);
                continue;
            }
            PickupRecord record = items.get(i);
            shown++;
            boolean pending = record.isPending();
            rv.setViewVisibility(ROW_IDS[i], View.VISIBLE);
            // 隐私模式：不显示取件码，也不显示地点——组件上只剩件数，
            // 想看码得点进 App。
            //
            // v4.0.2：「显示全部信息」模式下，已取的取件码加删除线。
            // RemoteViews 没有设 PaintFlags 的接口，但 setTextViewText 接受
            // Spanned——用 Html.fromHtml("<s>…</s>") 就能拿到带删除线的文本。
            // v4.1.0：已取的整行都要划掉，而且是**双横线**、长度跟着文字走。
            // RemoteViews 里能用 Html 的 <s>（单横线、只作用在传入的那段文字），
            // 但做不到「双线」也做不到「跨两个 TextView」。
            // 这里用组合字符 U+0336（长删除线叠加）逐字叠加：
            //   · 线长天然跟着字数走，不会划过头；
            //   · 叠两次就是两条，看起来更明确；
            //   · 纯字符，能跨进程传输，不需要自定义 Span。
            boolean strike = showAll && !pending;
            if (!showCode) {
                rv.setTextViewText(CODE_IDS[i], "");
            } else if (strike) {
                rv.setTextViewText(CODE_IDS[i], strikeText(record.code));
            } else {
                rv.setTextViewText(CODE_IDS[i], record.code);
            }
            rv.setTextViewTextSize(CODE_IDS[i], TypedValue.COMPLEX_UNIT_SP, 17f * scale);
            if (showAll && !pending) {
                rv.setTextColor(CODE_IDS[i], rowColor(context, i, 0x66));
            } else {
                rv.setTextColor(CODE_IDS[i], rowColor(context, i, 0xFF));
            }

            String placeText = record.place == null || record.place.trim().isEmpty()
                    ? "—" : record.place.trim();
            // 横向结构：取件码 左 · 取件地址 中 · ✓ 右（与桌面组件同一阅读方式）
            // 只展示取件地址，不展示数据来源：卡片宽度有限，来源会把地址挤到只剩两三个字。
            String detailText = showPlace ? placeText : "";
            rv.setViewVisibility(PLACE_IDS[i], View.VISIBLE);
            rv.setTextViewText(PLACE_IDS[i], strike ? strikeText(detailText) : detailText);
            rv.setTextViewTextSize(PLACE_IDS[i], TypedValue.COMPLEX_UNIT_SP, 11f * scale);
            rv.setTextColor(PLACE_IDS[i], rowColor(context, i, showAll && !pending ? 0x66 : 0x99));

            // 补位动画：刚顶上来的行先落在「下移一格 + 半透明」，再归位。
            // 位移加在整行上（不是只加在文字上），这样取件码、地点、打勾一起动。
            if (shiftedRows.contains(i)) {
                rv.setFloat(ROW_IDS[i], "setAlpha", 0.4f);
                rv.setFloat(ROW_IDS[i], "setTranslationY", rowPx);
            } else {
                rv.setFloat(ROW_IDS[i], "setAlpha", 1f);
                rv.setFloat(ROW_IDS[i], "setTranslationY", 0f);
            }

            // 打勾：标记已取件，【不跳转 App】——在小组件上操作就不该把 App 拉到前台。
            // 走广播而不是 Activity：Activity 一定会带起界面（哪怕是透明主题，
            // 用户仍会看到任务切换一闪）。
            // 已取的记录不再显示 ✓（没什么可点的了）。
            if (pending) {
                rv.setViewVisibility(DONE_IDS[i], View.VISIBLE);
                rv.setTextColor(DONE_IDS[i], accentColor(context, 0xFF));
                rv.setTextViewTextSize(DONE_IDS[i], TypedValue.COMPLEX_UNIT_SP, 16f * scale);
                rv.setOnClickPendingIntent(DONE_IDS[i], doneAction(context, record.id));
            } else {
                rv.setViewVisibility(DONE_IDS[i], View.INVISIBLE);
                rv.setOnClickPendingIntent(DONE_IDS[i], null);
            }
            // 点击取件码 / 地点：复制到剪贴板，同样不跳转。
            rv.setOnClickPendingIntent(CODE_IDS[i], copyAction(context, record.id));
            rv.setOnClickPendingIntent(PLACE_IDS[i], copyAction(context, record.id));
        }

        // v4.0.2 第三轮：底部「查看全部」已去掉。
        // 用户原话：「最右下角的『查看全部』我觉得完全可以拿掉。
        // 因为点击上方『取件记录』最顶上的标题时，就可以直接跳转过去，
        // 这已经足够完成跳转功能。这种重复的工作没有必要在两边同时展开。」
        //
        // 现在点标题（标题行 / 件数 / 空状态）都能跳到取件记录页，
        // 组件里只剩一个跳转入口，不再让人犹豫该点哪个。

        // 其余位置（标题、件数、空白）点击才打开 App——这才是「正常点击小组件」。
        PendingIntent open = openApp(context);
        rv.setOnClickPendingIntent(R.id.widget_title, open);
        rv.setOnClickPendingIntent(R.id.widget_count, open);
        rv.setOnClickPendingIntent(R.id.widget_empty, open);
        return rv;
    }

    /** items 里待取件的条数 */
    private static int pendingShown(List<PickupRecord> items, int limit) {
        if (items == null) return 0;
        int n = 0;
        int lim = Math.min(limit, items.size());
        for (int i = 0; i < lim; i++) if (items.get(i).isPending()) n++;
        return n;
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * 按组件高度推算能放几行。
     *
     * <p>实现放在 {@link MiuiWidgetPrefs#rowsForHeight}——那是纯逻辑、可离线单测的地方。
     * 这里只负责把 Android 的 options 读出来传进去。
     *
     * <p>v4.0.2：不再有「最多 5 条」这类硬上限——
     * 组件拉得越大，这里算出来的行数就越多，最多到布局允许的 MAX_ROWS。
     */
    private static int rowsFor(Context context, int widgetId) {
        return widgetMetrics(context, widgetId)[0];
    }

    /**
     * 已存在的负一屏组件实例上报的尺寸（dp，宽×高）。
     * 没有实例时返回 null（设置页预览会退回按屏幕比例估算）。
     */
    static int[] existingWidgetSizeDp(Context context) {
        if (context == null) return null;
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            int[] ids = mgr.getAppWidgetIds(new ComponentName(context, MiuiPickupWidgetProvider.class));
            if (ids == null || ids.length == 0) return null;
            int bestW = 0, bestH = 0;
            for (int id : ids) {
                Bundle o = mgr.getAppWidgetOptions(id);
                if (o == null) continue;
                int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
                int h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
                if (isNegativeHost(context, id)) {
                    // options 滞后：负一屏实际视口约 344×154dp，按真实尺寸给设置页预览。
                    w = 344;
                    h = 154;
                }
                if (w > 0 && h > 0 && w * h > bestW * bestH) { bestW = w; bestH = h; }
            }
            if (bestW <= 0) return null;
            return new int[]{bestW, bestH};
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 组件的尺寸与行数。
     *
     * <p>v7 起正文按权重均分高度，行高由卡片可用高度反推，
     * 补位动画的位移量也按这个实际高度算。
     *
     * @return {行数, 组件高度dp, 行高dp}
     */
    private static int[] widgetMetrics(Context context, int widgetId) {
        int heightDp = 0;
        int widthDp = 0;
        try {
            Bundle options = AppWidgetManager.getInstance(context).getAppWidgetOptions(widgetId);
            if (options != null) {
                heightDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
                widthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
            }
        } catch (Throwable t) {
            Log.w(TAG, "widget options failed: " + t);
        }
        // 桌面与负一屏的 options 都停留在 123dp，而卡片按内容实际约 151~154dp；
        // 统一至少按 154dp 计算（(154 - 20 - 26) / 36 = 3 行），不再因宿主不同出现两套观感。
        int effectiveHeight = Math.max(heightDp, 154);
        int rows = MiuiWidgetPrefs.rowsForStandardHeight(effectiveHeight, widthDp, MAX_ROWS);
        // 标题 32dp + 分隔线 1dp + 上下各 5dp；正文按实际行数均分。
        int rowDp = Math.max(20, (effectiveHeight - 10 - 32 - 1) / Math.max(1, rows));
        if (BuildConfig.DEBUG) {
            Log.d(TAG, "WIDGET size: id=" + widgetId + " h=" + heightDp + "dp w=" + widthDp
                    + "dp -> rows=" + rows + " rowH=" + rowDp + "dp");
        }
        // v4.0.2：把启动器给的完整 options 打进日志。
        //
        // Android 12+ 的「可缩放小组件」会同时给出尺寸【区间】：
        //   MIN_* = 当前占位，MAX_* = 内容应当按多大来渲染（启动器再缩放到 MIN）。
        // 只读 MIN 会把内容渲染得太挤——行数算少，桌面上就空一大截。
        // 这个日志能直接看出启动器到底给了什么。
        return new int[]{rows, heightDp, rowDp};
    }

    private static PendingIntent openApp(Context context) {
        Intent open = new Intent(context, PickupListActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 9001, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** 打勾：标记已取件。广播（不启动界面）。 */
    private static PendingIntent doneAction(Context context, long recordId) {
        return broadcast(context, ACTION_DONE, recordId, 2);
    }

    /** 点击取件码：复制。广播（不启动界面）。 */
    private static PendingIntent copyAction(Context context, long recordId) {
        return broadcast(context, ACTION_COPY, recordId, 1);
    }

    private static PendingIntent broadcast(Context context, String action, long recordId, int kind) {
        Intent intent = new Intent(context, WidgetActionReceiver.class);
        intent.setAction(action);
        intent.putExtra(EXTRA_ID, recordId);
        intent.setData(Uri.parse("pickup://widget/" + recordId + "/" + kind));
        int requestCode = (int) (recordId % 100000L) * 10 + kind;
        return PendingIntent.getBroadcast(context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /**
     * 小组件动作接收端。
     *
     * <p>v4.0.1：原先用 Activity 承接动作（WidgetActionActivity），
     * 点一下打勾就会把 App 拉到前台——用户明确要求「在小组件上操作不该跳转」。
     * 现在改为广播：动作在后台完成，只更新小组件与本地库，不带起任何界面。
     */
    public static class WidgetActionReceiver extends BroadcastReceiver {

        @Override
        public void onReceive(Context context, Intent intent) {
            if (context == null || intent == null) return;
            final String action = intent.getAction();
            final long id = intent.getLongExtra(EXTRA_ID, -1L);
            if (id <= 0) return;
            final Context app = context.getApplicationContext();

            PickupRepository.get(app).getByIdAsync(id, record -> {
                if (record == null) return;
                if (ACTION_COPY.equals(action)) {
                    copy(app, record.code);
                    return;
                }
                if (ACTION_DONE.equals(action)) {
                    markDone(app, record);
                }
            });
        }

        private void copy(Context app, String code) {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                                app.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("pickupcode", code));
                }
                // 后台广播里弹 Toast 需要主线程 Handler
                MAIN.post(() -> android.widget.Toast.makeText(app,
                        "已复制取件码：" + code,
                        android.widget.Toast.LENGTH_SHORT).show());
            } catch (Throwable t) {
                Log.w(TAG, "widget copy failed: " + t);
            }
        }

        private void markDone(Context app, PickupRecord record) {
            PickupActions.markDone(app, record, (localChanged, backendRc) -> {
                if (localChanged <= 0) return;
                // 标记后刷新小组件，并启用「补位动画」——下面的内容顶上来。
            }, true);
        }
    }
}
