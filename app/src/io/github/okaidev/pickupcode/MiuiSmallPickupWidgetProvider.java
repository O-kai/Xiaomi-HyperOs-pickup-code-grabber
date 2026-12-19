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
import android.widget.RemoteViews;

import java.util.List;

/**
 * 2×2 负一屏小组件（MIUI Widget）。
 *
 * <p>缩小到 2×2 后展示空间有限，只保留最核心的信息：
 * 顶部「取件码」标题 + 最新一条待取件码。多条待取时在下方用一行小字提示总数，
 * 让用户知道还有多少件，但不会把卡片塞满。
 *
 * <p>这种规格与 4×2 负一屏组件共用同一套外观偏好（主题 / 透明度 / 配色 / 隐藏取件码），
 * 数据也来自同一个本地取件库。
 */
public class MiuiSmallPickupWidgetProvider extends AppWidgetProvider {

    private static final String TAG = "PICKUPDEBUG";
    private static final String ACTION_MIUI_WIDGET_UPDATE =
            "miui.appwidget.action.APPWIDGET_UPDATE";
    /** 与 4×2 / 桌面组件一致的合并窗口，避免短信/取件短时间内重复重建。 */
    private static final long REFRESH_DELAY = 120L;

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
            PickupRepository.get(app).pendingSnapshotAsync(1, false, snap -> {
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
        RemoteViews rv = new RemoteViews(context.getPackageName(), R.layout.widget_miui_small_v1);
        applyChrome(rv, context);
        rv.setTextViewText(R.id.widget_small_title, "取件码");
        rv.setTextViewText(R.id.widget_small_code, "记录已关闭");
        rv.setViewVisibility(R.id.widget_small_hint, android.view.View.VISIBLE);
        rv.setTextViewText(R.id.widget_small_hint, "点此重新打开");
        bindOpen(rv, context);
        return rv;
    }

    private static RemoteViews build(Context context, PickupRepository.PendingSnapshot snap) {
        RemoteViews rv = new RemoteViews(context.getPackageName(), R.layout.widget_miui_small_v1);
        applyChrome(rv, context);
        rv.setTextViewText(R.id.widget_small_title, "取件码");

        List<PickupRecord> items = snap == null ? null : snap.items;
        boolean hasRecord = items != null && !items.isEmpty();
        if (!MiuiWidgetPrefs.showCode(context)) {
            rv.setTextViewText(R.id.widget_small_code, "已隐藏取件码");
            rv.setViewVisibility(R.id.widget_small_hint, android.view.View.VISIBLE);
            rv.setTextViewText(R.id.widget_small_hint, "可在 App 内重新开启");
        } else if (!hasRecord) {
            // 2×2 只保留标题与内容本身，不放多余提示。
            rv.setTextViewText(R.id.widget_small_code, "暂无待取件");
            rv.setViewVisibility(R.id.widget_small_hint, android.view.View.GONE);
        } else {
            PickupRecord record = items.get(0);
            rv.setTextViewText(R.id.widget_small_code, record.code == null ? "" : record.code);
            rv.setViewVisibility(R.id.widget_small_hint, android.view.View.GONE);
        }
        bindOpen(rv, context);
        return rv;
    }

    /** 主题 / 透明度 / 配色 / 图标由与 4×2 组件共用的一套偏好决定。 */
    private static void applyChrome(RemoteViews rv, Context context) {
        rv.setInt(R.id.widget_small_card, "setBackgroundResource",
                MiuiPickupWidgetProvider.backgroundRes(context));
        rv.setImageViewResource(R.id.widget_small_mark,
                MiuiPickupWidgetProvider.isLightTheme(context)
                        ? R.drawable.widget_mark_light : R.drawable.widget_mark_dark);
        int mainColor = MiuiPickupWidgetProvider.rowColor(context, 0, 0xFF);
        rv.setTextColor(R.id.widget_small_title, mainColor);
        rv.setTextColor(R.id.widget_small_code, mainColor);
        rv.setTextColor(R.id.widget_small_hint, MiuiPickupWidgetProvider.fg(context, 0x99));
    }

    private static void bindOpen(RemoteViews rv, Context context) {
        PendingIntent open = openApp(context);
        rv.setOnClickPendingIntent(R.id.widget_small_card, open);
        rv.setOnClickPendingIntent(R.id.widget_small_title, open);
        rv.setOnClickPendingIntent(R.id.widget_small_code, open);
        rv.setOnClickPendingIntent(R.id.widget_small_hint, open);
    }

    private static PendingIntent openApp(Context context) {
        Intent open = new Intent(context, PickupListActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, 9101, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
