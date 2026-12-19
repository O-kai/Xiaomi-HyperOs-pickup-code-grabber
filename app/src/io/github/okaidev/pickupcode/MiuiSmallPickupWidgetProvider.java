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
 * <p>2×2 卡片实际约 121×110dp，宽度只够完整放一个 9 位取件码，行内并排放地址会被截断。
 * 因此改为竖排的待取件速览，并按条数切换正文结构：
 * <ul>
 *   <li>1 条：居中大字展示取件码 + 地址；</li>
 *   <li>2 条：两条「码在上、地址在下」等高铺满；</li>
 *   <li>3 条及以上：首条带地址，后两条精简为取件码，页头显示总待取数；</li>
 *   <li>空 / 隐藏取件码 / 记录已关闭：各有明确的状态文案。</li>
 * </ul>
 *
 * <p>外观与 4×2 组件共用同一套偏好（主题 / 透明度 / 配色 / 字号 / 显示地点 /
 * 隐藏取件码 / 显示全部信息），数据也来自同一个本地取件库。
 */
public class MiuiSmallPickupWidgetProvider extends AppWidgetProvider {

    private static final String TAG = "PICKUPDEBUG";
    private static final String ACTION_MIUI_WIDGET_UPDATE =
            "miui.appwidget.action.APPWIDGET_UPDATE";
    /** 与 4×2 / 桌面组件一致的合并窗口，避免短信/取件短时间内重复重建。 */
    private static final long REFRESH_DELAY = 120L;
    /** 2×2 最多展示 3 条，与 4×2 的三行阅读节奏一致。 */
    private static final int MAX_ROWS = 3;

    private static final int[] CODE2_IDS = {
            R.id.widget_small_code2_1, R.id.widget_small_code2_2
    };
    private static final int[] PLACE2_IDS = {
            R.id.widget_small_place2_1, R.id.widget_small_place2_2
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
                RemoteViews rv = build(app, snap);
                for (int id : ids) {
                    try {
                        mgr.updateAppWidget(id, rv);
                    } catch (Throwable t) {
                        Log.w(TAG, "small widget update failed id=" + id + ": " + t);
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "small widget refresh failed: " + t);
        }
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
        rv.setTextViewTextSize(R.id.widget_small_title, TypedValue.COMPLEX_UNIT_SP, 14f);
        rv.setTextViewText(R.id.widget_small_count, "");
        showOnly(rv, R.id.widget_small_empty);
        rv.setTextViewText(R.id.widget_small_empty_title, "取件记录已关闭");
        rv.setTextViewTextSize(R.id.widget_small_empty_title,
                TypedValue.COMPLEX_UNIT_SP, 14f);
        rv.setTextColor(R.id.widget_small_empty_title,
                MiuiPickupWidgetProvider.rowColor(context, 0, 0xE6));
        rv.setTextViewText(R.id.widget_small_empty_sub, "点此重新打开");
        rv.setTextViewTextSize(R.id.widget_small_empty_sub,
                TypedValue.COMPLEX_UNIT_SP, 9.5f);
        rv.setTextColor(R.id.widget_small_empty_sub,
                MiuiPickupWidgetProvider.fg(context, 0x99));
        bindOpen(rv, context);
        return rv;
    }

    private static RemoteViews build(Context context, PickupRepository.PendingSnapshot snap) {
        RemoteViews rv = newLayout(context);
        applyChrome(rv, context);

        boolean showAll = snap != null && snap.showAll;
        boolean showCode = MiuiWidgetPrefs.showCode(context);
        boolean showPlace = showCode && MiuiWidgetPrefs.showPlace(context);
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
                TypedValue.COMPLEX_UNIT_SP, 14f);
        rv.setTextViewTextSize(R.id.widget_small_count,
                TypedValue.COMPLEX_UNIT_SP, 9f);
        rv.setTextColor(R.id.widget_small_count,
                MiuiPickupWidgetProvider.accentColor(context, 0xFF));

        // 隐藏取件码：不逐条列码与地址，正文直接给汇总数字（与 4×2 同一语义）。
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

        int shown = Math.min(items.size(), MAX_ROWS);
        if (shown == 1) {
            showOnly(rv, R.id.widget_small_hero);
            PickupRecord record = items.get(0);
            boolean strike = showAll && !record.isPending();
            String code = record.code == null ? "" : record.code;
            rv.setTextViewText(R.id.widget_small_hero_code,
                    strike ? MiuiPickupWidgetProvider.strikeText(code) : code);
            rv.setTextViewTextSize(R.id.widget_small_hero_code,
                    TypedValue.COMPLEX_UNIT_SP, 17.5f * codeScale);
            rv.setTextColor(R.id.widget_small_hero_code,
                    MiuiPickupWidgetProvider.rowColor(context, 0, strike ? 0x66 : 0xFF));
            String place = placeOf(record);
            if (showPlace && !place.isEmpty()) {
                rv.setViewVisibility(R.id.widget_small_hero_place, View.VISIBLE);
                rv.setTextViewText(R.id.widget_small_hero_place,
                        strike ? MiuiPickupWidgetProvider.strikeText(place) : place);
                rv.setTextViewTextSize(R.id.widget_small_hero_place,
                        TypedValue.COMPLEX_UNIT_SP, 10f * scale);
                rv.setTextColor(R.id.widget_small_hero_place,
                        MiuiPickupWidgetProvider.rowColor(context, 0, strike ? 0x66 : 0x99));
            } else {
                rv.setViewVisibility(R.id.widget_small_hero_place, View.GONE);
            }
        } else if (shown == 2) {
            // 两条：每条都是「码在上 · 地址在下」，等高铺满正文。
            showOnly(rv, R.id.widget_small_list2);
            for (int i = 0; i < 2; i++) {
                PickupRecord record = items.get(i);
                boolean strike = showAll && !record.isPending();
                String code = record.code == null ? "" : record.code;
                rv.setTextViewText(CODE2_IDS[i],
                        strike ? MiuiPickupWidgetProvider.strikeText(code) : code);
                rv.setTextViewTextSize(CODE2_IDS[i],
                        TypedValue.COMPLEX_UNIT_SP, 17f * codeScale);
                rv.setTextColor(CODE2_IDS[i],
                        MiuiPickupWidgetProvider.rowColor(context, i, strike ? 0x66 : 0xFF));
                String place = placeOf(record);
                if (showPlace && !place.isEmpty()) {
                    rv.setViewVisibility(PLACE2_IDS[i], View.VISIBLE);
                    rv.setTextViewText(PLACE2_IDS[i],
                            strike ? MiuiPickupWidgetProvider.strikeText(place) : place);
                    rv.setTextViewTextSize(PLACE2_IDS[i],
                            TypedValue.COMPLEX_UNIT_SP, 9.5f * scale);
                    rv.setTextColor(PLACE2_IDS[i],
                            MiuiPickupWidgetProvider.rowColor(context, i, strike ? 0x66 : 0x99));
                } else {
                    rv.setViewVisibility(PLACE2_IDS[i], View.GONE);
                }
            }
        } else {
            // 三条：首条带地址，后两条精简为取件码，三行按权重铺满。
            showOnly(rv, R.id.widget_small_list3);
            PickupRecord first = items.get(0);
            boolean strike0 = showAll && !first.isPending();
            String code0 = first.code == null ? "" : first.code;
            rv.setTextViewText(R.id.widget_small_code3_1,
                    strike0 ? MiuiPickupWidgetProvider.strikeText(code0) : code0);
            rv.setTextViewTextSize(R.id.widget_small_code3_1,
                    TypedValue.COMPLEX_UNIT_SP, 16f * codeScale);
            rv.setTextColor(R.id.widget_small_code3_1,
                    MiuiPickupWidgetProvider.rowColor(context, 0, strike0 ? 0x66 : 0xFF));
            String place0 = placeOf(first);
            if (showPlace && !place0.isEmpty()) {
                rv.setViewVisibility(R.id.widget_small_place3_1, View.VISIBLE);
                rv.setTextViewText(R.id.widget_small_place3_1,
                        strike0 ? MiuiPickupWidgetProvider.strikeText(place0) : place0);
                rv.setTextViewTextSize(R.id.widget_small_place3_1,
                        TypedValue.COMPLEX_UNIT_SP, 9f * scale);
                rv.setTextColor(R.id.widget_small_place3_1,
                        MiuiPickupWidgetProvider.rowColor(context, 0, strike0 ? 0x66 : 0x99));
            } else {
                rv.setViewVisibility(R.id.widget_small_place3_1, View.GONE);
            }
            for (int i = 1; i < 3; i++) {
                PickupRecord record = items.get(i);
                boolean strike = showAll && !record.isPending();
                String code = record.code == null ? "" : record.code;
                int codeId = i == 1 ? R.id.widget_small_code3_2 : R.id.widget_small_code3_3;
                rv.setTextViewText(codeId,
                        strike ? MiuiPickupWidgetProvider.strikeText(code) : code);
                rv.setTextViewTextSize(codeId, TypedValue.COMPLEX_UNIT_SP, 15f * codeScale);
                rv.setTextColor(codeId,
                        MiuiPickupWidgetProvider.rowColor(context, i, strike ? 0x66 : 0xFF));
            }
        }
        bindOpen(rv, context);
        return rv;
    }

    private static String placeOf(PickupRecord record) {
        if (record == null || record.place == null) return "";
        return record.place.trim();
    }

    private static RemoteViews newLayout(Context context) {
        return new RemoteViews(context.getPackageName(), R.layout.widget_small_2x2_v2);
    }

    /** 只显示正文中的一种状态，其余容器收起。 */
    private static void showOnly(RemoteViews rv, int visibleId) {
        int[] groups = {
                R.id.widget_small_list2, R.id.widget_small_list3,
                R.id.widget_small_hero, R.id.widget_small_empty,
                R.id.widget_small_summary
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
