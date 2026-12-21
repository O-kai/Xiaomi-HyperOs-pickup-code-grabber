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
 * 页头 32dp 放图标、标题和待取件数；正文一行一条取件码，右侧提供完成按钮。
 * 负一屏固定使用 4 行槽位，行高与 4×2 组件同步；不足 4 条时保留统一行高，
 * 避免组件内容因条数变化而缩放跳动。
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
    /** 与 4×2 v8 布局一致的固定垂直区（dp）：上下 5 + 标题 32 + 分隔线 1。 */
    private static final int FIXED_CHROME_DP = 5 * 2 + 32 + 1;
    /** 显示 4 行所需的至少高度：4 行每行至少约 21dp。 */
    private static final int FOUR_ROWS_MIN_HEIGHT_DP = 21 * 4 + FIXED_CHROME_DP;

    private static final int[] CODE_IDS = {
            R.id.widget_small_code_1, R.id.widget_small_code_2,
            R.id.widget_small_code_3, R.id.widget_small_code_4
    };
    private static final int[] DONE_IDS = {
            R.id.widget_small_done_1, R.id.widget_small_done_2,
            R.id.widget_small_done_3, R.id.widget_small_done_4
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
                RemoteViews closed = buildClosed(app);
                for (int id : ids) {
                    try { mgr.updateAppWidget(id, closed); } catch (Throwable ignored) { }
                }
                return;
            }
            boolean showAll = MiuiWidgetPrefs.showAll(app);
            int limit = showAll ? 50 : MAX_ROWS;
            PickupRepository.get(app).pendingSnapshotAsync(limit, showAll, snap -> {
                if (gen != generation) return;
                for (int id : ids) {
                    try {
                        int[] m = metricsFor(app, id);
                        mgr.updateAppWidget(id, build(app, snap, m[0], m[1]));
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
     * 2×2 统一固定 4 行槽位；行高按卡片可用高度反推，桌面与负一屏同一套规则。
     *
     * @return {固定行数 4, 每行高度 dp}
     */
    private static int[] metricsFor(Context app, int widgetId) {
        int h = 0;
        boolean negative = false;
        try {
            Bundle o = AppWidgetManager.getInstance(app).getAppWidgetOptions(widgetId);
            if (o != null) h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
            negative = MiuiPickupWidgetProvider.isNegativeHost(app, widgetId);
        } catch (Throwable ignored) { }
        Log.i(TAG, "SMALL opts id=" + widgetId + " h=" + h + "dp negative=" + negative);
        // 桌面卡片约 110dp，负一屏约 154dp；宿主 options 在负一屏会滞后，按实测兜底。
        int effective = negative ? Math.max(h, 154) : Math.max(h, 110);
        // 2×2 与负一屏 4×2 使用同一套 4 行垂直基准。四舍五入避免 154dp
        // 卡片的 27.75dp 行高被截成 27dp，最后一行出现 1dp 的底部空隙。
        int rowDp = Math.max(20, Math.round((effective - FIXED_CHROME_DP) / (float) MAX_ROWS));
        return new int[]{MAX_ROWS, rowDp};
    }

    /** 「软件内部记录」关闭后的说明态。 */
    static void showClosedState(Context context) {
        if (context == null) return;
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            int[] ids = mgr.getAppWidgetIds(
                    new ComponentName(context, MiuiSmallPickupWidgetProvider.class));
            if (ids == null || ids.length == 0) return;
            RemoteViews rv = buildClosed(context);
            for (int id : ids) {
                try { mgr.updateAppWidget(id, rv); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }

    private static RemoteViews buildClosed(Context context) {
        RemoteViews rv = newLayout(context);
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
                                     int maxRows, int rowDp) {
        RemoteViews rv = newLayout(context);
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

        // 正文只列取件码，固定 4 行槽位；行数不足只占前几行，不改字号和位置。
        showOnly(rv, R.id.widget_small_list);
        // 2×2 右侧固定留出完成按钮后，可用宽度约 73dp。
        // 13sp 等宽字体能完整容纳常见的 9 字符取件码，避免按钮挤掉尾码。
        float codeSp = Math.min(13f, Math.max(12f, rowDp - 14f));
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            for (int i = 0; i < MAX_ROWS; i++) {
                rv.setViewLayoutHeight(CODE_IDS[i], rowDp, TypedValue.COMPLEX_UNIT_DIP);
            }
        }
        int limit = Math.max(1, Math.min(maxRows, MAX_ROWS));
        int shown = Math.min(items.size(), limit);
        for (int i = 0; i < MAX_ROWS; i++) {
            if (i >= shown) {
                rv.setViewVisibility(CODE_IDS[i], View.GONE);
                rv.setViewVisibility(DONE_IDS[i], View.INVISIBLE);
                rv.setOnClickPendingIntent(DONE_IDS[i], null);
                continue;
            }
            rv.setViewVisibility(CODE_IDS[i], View.VISIBLE);
            PickupRecord record = items.get(i);
            boolean pending = record.isPending();
            boolean strike = showAll && !pending;
            String code = record.code == null ? "" : record.code;
            rv.setTextViewText(CODE_IDS[i],
                    strike ? MiuiPickupWidgetProvider.strikeText(code) : code);
            rv.setTextViewTextSize(CODE_IDS[i],
                    TypedValue.COMPLEX_UNIT_SP, codeSp * codeScale);
            rv.setTextColor(CODE_IDS[i],
                    MiuiPickupWidgetProvider.rowColor(context, i, strike ? 0x66 : 0xFF));
            // 2×2 也提供与 4×2 相同的完成入口。已取记录保留在“全部信息”
            // 模式下但不再显示可点击的勾，避免重复操作。
            rv.setViewVisibility(DONE_IDS[i], pending ? View.VISIBLE : View.INVISIBLE);
            rv.setTextViewTextSize(DONE_IDS[i], TypedValue.COMPLEX_UNIT_SP,
                    14f * Math.min(scale, 1f));
            rv.setTextColor(DONE_IDS[i], 0xFFFFFFFF);
            rv.setOnClickPendingIntent(DONE_IDS[i],
                    pending ? MiuiPickupWidgetProvider.doneAction(context, record.id) : null);
        }
        bindOpen(rv, context);
        return rv;
    }

    /** 桌面与负一屏统一固定 4 行槽位（v4）。 */
    private static RemoteViews newLayout(Context context) {
        return new RemoteViews(context.getPackageName(), R.layout.widget_small_2x2_v4);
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
        int doneBackground = MiuiPickupWidgetProvider.isLightTheme(context)
                ? R.drawable.widget_done_bg_light : R.drawable.widget_done_bg_dark;
        for (int id : DONE_IDS) {
            rv.setInt(id, "setBackgroundResource", doneBackground);
            rv.setTextColor(id, 0xFFFFFFFF);
        }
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
