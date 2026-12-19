package io.github.okaidev.pickupcode;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.widget.RemoteViews;

import java.util.List;

/**
 * 2×2 负一屏小组件（MIUI Widget）。
 *
 * <p>2×2 卡片很窄（约 121×110dp），只展示最核心的取件码清单：
 * 页头 26dp 放图标、标题和待取件数；正文一行一条取件码，不显示地址。
 * 默认保证 3 行，宿主给到更高空间时显示 4 行；1~3 条待取时按实际条数由权重均分铺满，
 * 不会在底部留出大片空白。
 *
 * <p>外观与 4×2 组件共用同一套偏好（主题 / 透明度 / 配色 / 字号 / 隐藏取件码 /
 * 显示全部信息），数据也来自同一个本地取件库。
 */
public class MiuiSmallPickupWidgetProvider extends AppWidgetProvider {

    private static final String TAG = "PICKUPDEBUG";
    private static final String ACTION_MIUI_WIDGET_UPDATE =
            "miui.appwidget.action.APPWIDGET_UPDATE";
    /** 与 4×2 / 桌面组件一致的合并窗口，避免短信/取件短时间内重复重建。 */
    private static final long REFRESH_DELAY = 120L;
    /** 布局里预留的最大行数（实际显示 3 或 4 行，由宿主高度决定）。 */
    private static final int MAX_ROWS = 4;
    /** 布局固定尺寸（dp）：上下 5 + 标题 26 + 分隔线 3+1。 */
    private static final int FIXED_CHROME_DP = 5 * 2 + 26 + 4;
    /** 显示 4 行所需的至少高度：4 行每行至少约 21dp。 */
    private static final int FOUR_ROWS_MIN_HEIGHT_DP = 21 * 4 + FIXED_CHROME_DP;

    private static final int[] CODE_IDS = {
            R.id.widget_small_code_1, R.id.widget_small_code_2,
            R.id.widget_small_code_3, R.id.widget_small_code_4
    };

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();
    private static Context pendingCtx;
    private static long generation;

    private static final Runnable RUN = () -> {
        Context ctx;
        long gen;
        synchronized (LOCK) {
            ctx = pendingCtx;
            pendingCtx = null;
            gen = generation;
        }
        if (ctx != null) doRefresh(ctx, gen);
    };

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && ACTION_MIUI_WIDGET_UPDATE.equals(intent.getAction())) {
            // 小米桌面 / 负一屏宿主用这个 action 推送刷新。
            int[] ids = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS);
            if (ids == null) ids = intent.getIntArrayExtra("appWidgetIds");
            if (ids != null) onUpdate(context, AppWidgetManager.getInstance(context), ids);
            return;
        }
        super.onReceive(context, intent);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        refresh(context);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        refresh(context);
    }

    /** 合并短时间内的多次刷新请求（与 4×2 组件同样走 120ms 延迟）。 */
    static void refresh(Context context) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        synchronized (LOCK) {
            pendingCtx = app;
            generation++;
        }
        MAIN.removeCallbacks(RUN);
        MAIN.postDelayed(RUN, REFRESH_DELAY);
    }

    private static void doRefresh(final Context app, final long gen) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(app);
            ComponentName cn = new ComponentName(app, MiuiSmallPickupWidgetProvider.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            if (ids == null || ids.length == 0) return;
            if (!NotesBackend.localSelected(app)) {
                for (int id : ids) {
                    try {
                        mgr.updateAppWidget(id,
                                buildClosed(app, MiuiPickupWidgetProvider.isNegativeHost(app, id)));
                    } catch (Throwable ignored) { }
                }
                return;
            }
            boolean showAll = MiuiWidgetPrefs.showAll(app);
            int limit = showAll ? 50 : MAX_ROWS;
            PickupRepository.get(app).pendingSnapshotAsync(limit, showAll, snap -> {
                if (gen != generation) return;
                for (int id : ids) {
                    try {
                        boolean negative = MiuiPickupWidgetProvider.isNegativeHost(app, id);
                        mgr.updateAppWidget(id, build(app, snap, rowsFor(app, id), negative));
                    } catch (Throwable t) {
                        Log.w(TAG, "small widget update failed id=" + id + ": " + t);
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "small widget refresh failed: " + t);
        }
    }

    /**
     * 2×2 正文显示几行。
     *
     * <p>桌面 2×2 卡片约 110dp 高，正文 70dp 放 3 行（每行约 23dp）最舒服；
     * 负一屏 2×2 视口更高（约 154dp）时正文 114dp，可从容放下 4 行。
     * 只用宿主上报高度与负一屏判定，拿不到时保守按 3 行（保证不裁切）。
     */
    private static int rowsFor(Context app, int widgetId) {
        int h = 0;
        boolean negative = false;
        try {
            Bundle o = AppWidgetManager.getInstance(app).getAppWidgetOptions(widgetId);
            if (o != null) h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
            negative = MiuiPickupWidgetProvider.isNegativeHost(app, widgetId);
        } catch (Throwable ignored) { }
        Log.i(TAG, "SMALL opts id=" + widgetId + " h=" + h + "dp negative=" + negative);
        int effective = Math.max(h, 110);
        // 负一屏 2×2 宿主 options 可能滞后（4×2 实测同样滞后），按已测得的 154dp 视口兜底。
        if (negative) effective = Math.max(effective, 154);
        return effective >= FOUR_ROWS_MIN_HEIGHT_DP ? 4 : 3;
    }

    /** 「软件内部记录」关闭后的说明态。 */
    static void showClosedState(Context context) {
        if (context == null) return;
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            int[] ids = mgr.getAppWidgetIds(
                    new ComponentName(context, MiuiSmallPickupWidgetProvider.class));
            if (ids == null || ids.length == 0) return;
            for (int id : ids) {
                try {
                    mgr.updateAppWidget(id, buildClosed(context,
                            MiuiPickupWidgetProvider.isNegativeHost(context, id)));
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }

    private static RemoteViews buildClosed(Context context, boolean negative) {
        RemoteViews rv = newLayout(context, negative);
        applyChrome(rv, context);
        rv.setTextViewText(R.id.widget_small_title, "取件码");
        rv.setTextViewTextSize(R.id.widget_small_title, TypedValue.COMPLEX_UNIT_SP, 15.5f);
        rv.setTextViewText(R.id.widget_small_count, "");
        showOnly(rv, R.id.widget_small_empty);
        rv.setTextViewText(R.id.widget_small_empty_title, "取件记录已关闭");
        rv.setTextViewTextSize(R.id.widget_small_empty_title,
                TypedValue.COMPLEX_UNIT_SP, 14f);
        rv.setTextColor(R.id.widget_small_empty_title,
                MiuiPickupWidgetProvider.rowColor(context, 0, 0xE6));
        rv.setTextViewText(R.id.widget_small_empty_sub, "点此重新打开");
        rv.setTextViewTextSize(R.id.widget_small_empty_sub,
                TypedValue.COMPLEX_UNIT_SP, 9f);
        rv.setTextColor(R.id.widget_small_empty_sub,
                MiuiPickupWidgetProvider.fg(context, 0x99));
        bindOpen(rv, context);
        return rv;
    }

    private static RemoteViews build(Context context, PickupRepository.PendingSnapshot snap,
                                     int maxRows, boolean negative) {
        RemoteViews rv = newLayout(context, negative);
        applyChrome(rv, context);

        boolean showAll = snap != null && snap.showAll;
        boolean showCode = MiuiWidgetPrefs.showCode(context);
        int pendingTotal = snap == null ? 0 : snap.pendingTotal;
        int totalCount = snap == null ? 0 : snap.total;
        int pickedTotal = Math.max(0, totalCount - pendingTotal);
        float scale = MiuiWidgetPrefs.fontScale(context);
        // 取件码横向空间已接近卡片内宽上限，字号放大时不再放大码本身，避免末尾被截掉。
        float codeScale = Math.min(scale, 1f);

        String title = showAll ? "取件记录" : "取件码";
        rv.setTextViewText(R.id.widget_small_title, title);
        // 页头宽度固定且紧凑，字号不随偏好放大，保证标题与件数始终完整可见。
        rv.setTextViewTextSize(R.id.widget_small_title,
                TypedValue.COMPLEX_UNIT_SP, 15.5f);
        rv.setTextViewTextSize(R.id.widget_small_count,
                TypedValue.COMPLEX_UNIT_SP, 8.5f);
        rv.setTextColor(R.id.widget_small_count,
                MiuiPickupWidgetProvider.accentColor(context, 0xFF));

        // 隐藏取件码：不逐条列码，正文直接给汇总数字（与 4×2 同一语义）。
        if (!showCode) {
            rv.setTextViewText(R.id.widget_small_count, "");
            showOnly(rv, R.id.widget_small_summary);
            // 全部信息模式在 2×2 宽度下放不下「·」分隔的一行，直接分两行更工整。
            String summary = showAll
                    ? (pendingTotal + " 件待取\n" + pickedTotal + " 件已取")
                    : (pendingTotal + " 件待取");
            rv.setTextViewText(R.id.widget_small_summary, summary);
            rv.setTextViewTextSize(R.id.widget_small_summary,
                    TypedValue.COMPLEX_UNIT_SP, 16f * scale);
            rv.setTextColor(R.id.widget_small_summary,
                    MiuiPickupWidgetProvider.accentColor(context, 0xFF));
            bindOpen(rv, context);
            return rv;
        }

        // 2×2 页头宽度有限：只放最需要的待取件数，标题不会被挤掉。
        rv.setTextViewText(R.id.widget_small_count,
                pendingTotal + (showAll ? " 待取" : " 件待取"));

        List<PickupRecord> items = snap == null ? null : snap.items;
        if (items == null || items.isEmpty()) {
            showOnly(rv, R.id.widget_small_empty);
            rv.setTextViewText(R.id.widget_small_empty_title,
                    showAll ? "暂无取件记录" : "暂无待取件");
            rv.setTextViewTextSize(R.id.widget_small_empty_title,
                    TypedValue.COMPLEX_UNIT_SP, 14f * scale);
            rv.setTextColor(R.id.widget_small_empty_title,
                    MiuiPickupWidgetProvider.rowColor(context, 0, 0xE6));
            rv.setTextViewText(R.id.widget_small_empty_sub, "收到短信后自动显示");
            rv.setTextViewTextSize(R.id.widget_small_empty_sub,
                    TypedValue.COMPLEX_UNIT_SP, 9f * scale);
            rv.setTextColor(R.id.widget_small_empty_sub,
                    MiuiPickupWidgetProvider.fg(context, 0x88));
            bindOpen(rv, context);
            return rv;
        }

        // 正文只列取件码，一行一条；隐藏多余行让权重把现有条目铺满。
        showOnly(rv, R.id.widget_small_list);
        int limit = Math.max(1, Math.min(maxRows, MAX_ROWS));
        int shown = Math.min(items.size(), limit);
        for (int i = 0; i < MAX_ROWS; i++) {
            if (i >= shown) {
                rv.setViewVisibility(CODE_IDS[i], View.GONE);
                continue;
            }
            rv.setViewVisibility(CODE_IDS[i], View.VISIBLE);
            PickupRecord record = items.get(i);
            boolean strike = showAll && !record.isPending();
            String code = record.code == null ? "" : record.code;
            rv.setTextViewText(CODE_IDS[i],
                    strike ? MiuiPickupWidgetProvider.strikeText(code) : code);
            rv.setTextViewTextSize(CODE_IDS[i],
                    TypedValue.COMPLEX_UNIT_SP, 17f * codeScale);
            rv.setTextColor(CODE_IDS[i],
                    MiuiPickupWidgetProvider.rowColor(context, i, strike ? 0x66 : 0xFF));
        }
        bindOpen(rv, context);
        return rv;
    }

    /**
     * 负一屏用固定 4 行槽位（v4）：不足 4 条时内容停在第一、二行，不拉伸字号和位置；
     * 桌面仍用权重铺满（v3），与用户已满意的效果一致。
     */
    private static RemoteViews newLayout(Context context, boolean negative) {
        return new RemoteViews(context.getPackageName(),
                negative ? R.layout.widget_small_2x2_v4 : R.layout.widget_small_2x2_v3);
    }

    /** 只显示正文中的一种状态，其余容器收起。 */
    private static void showOnly(RemoteViews rv, int visibleId) {
        int[] groups = {
                R.id.widget_small_list, R.id.widget_small_empty, R.id.widget_small_summary
        };
        for (int id : groups) {
            rv.setViewVisibility(id, id == visibleId ? View.VISIBLE : View.GONE);
        }
    }

    /** 主题 / 透明度 / 配色 / 图标由与 4×2 组件共用的一套偏好决定。 */
    private static void applyChrome(RemoteViews rv, Context context) {
        rv.setInt(R.id.widget_small_card, "setBackgroundResource",
                MiuiPickupWidgetProvider.backgroundRes(context));
        rv.setImageViewResource(R.id.widget_small_mark,
                MiuiPickupWidgetProvider.isLightTheme(context)
                        ? R.drawable.widget_mark_light : R.drawable.widget_mark_dark);
        rv.setTextColor(R.id.widget_small_title,
                MiuiPickupWidgetProvider.rowColor(context, 0, 0xFF));
        rv.setInt(R.id.widget_small_divider, "setBackgroundColor",
                MiuiPickupWidgetProvider.fg(context, 0x24));
    }

    private static void bindOpen(RemoteViews rv, Context context) {
        rv.setOnClickPendingIntent(R.id.widget_small_card, openApp(context));
    }

    private static PendingIntent openApp(Context context) {
        Intent open = new Intent(context, PickupListActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 9101, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
