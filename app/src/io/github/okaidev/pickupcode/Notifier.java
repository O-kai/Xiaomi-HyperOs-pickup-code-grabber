package io.github.okaidev.pickupcode;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 通知（平台 API，无 androidx 依赖）：
 * 写入待办后弹通知；点击 = 复制取件码到剪贴板 + 打开目标待办 App
 * （v2.7.0：小米笔记 / ColorOS 日历 / ColorOS 便签，由 NotesBackend 当前后端决定）。
 */
public class Notifier {

    private static final String TAG = "PICKUPDEBUG";
    private static final String CHANNEL_ID = "pickup";

    static final int PICKUP_ID = 1001;
    static final int LEGACY_REAR_ID = 1003;
    private static final AtomicLong REVISION = new AtomicLong();
    private static final AtomicLong ALERT_REVISION = new AtomicLong();
    private static final Handler REFRESH_HANDLER = new Handler(Looper.getMainLooper());
    private static final Object REFRESH_LOCK = new Object();
    private static final long REFRESH_DEBOUNCE_MS = 160L;
    private static Context pendingRefreshContext;
    private static boolean refreshScheduled;

    private static final String CHANNEL_QUIET = "pickup_quiet";

    /** 收件通知开关的 prefs key；默认开（用户 2026-11-27 要求：默认弹、可手动关） */
    public static final String KEY_PICKUP_NOTIFY = "pickup_notify";

    /** 用户是否允许弹出取件码通知（默认 true；关掉后待办/内部记录/小组件照常） */
    public static boolean isEnabled(Context ctx) {
        if (ctx == null) return true;
        try {
            return ctx.getSharedPreferences("dedup", Context.MODE_PRIVATE)
                    .getBoolean(KEY_PICKUP_NOTIFY, true);
        } catch (Throwable t) {
            return true;   // 读不到就按开处理，不因为 prefs 异常让用户漏通知
        }
    }

    private static void notifyPerCode(Context ctx, List<String> codes, String titleExtra) {
        if (codes == null || codes.isEmpty()) return;
        // v4.2.1：统一关断点。三个调用方（已写待办 / 仅内部记录 / 写入失败）都走这里，
        // 关掉后不再弹通知栏，但待办、内部记录、小组件完全不受影响。
        if (!isEnabled(ctx)) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm0 = ctx.getSystemService(NotificationManager.class);
                if (nm0 != null) {
                    NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "取件码通知",
                            NotificationManager.IMPORTANCE_HIGH);
                    ch.setDescription("收到快递取件码时提醒");
                    nm0.createNotificationChannel(ch);
                    // 同一条短信里的第 2、3 个码走静默渠道：一次来三个码不该响三声，
                    // 但每一条都要在通知栏里各占一行，别拼成一条
                    NotificationChannel quiet = new NotificationChannel(CHANNEL_QUIET,
                            "取件码通知（静默）", NotificationManager.IMPORTANCE_LOW);
                    quiet.setDescription("同一条短信里的其余取件码，只显示不响铃");
                    quiet.setSound(null, null);
                    quiet.enableVibration(false);
                    nm0.createNotificationChannel(quiet);
                }
            }

            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            for (int i = 0; i < codes.size(); i++) {
                String code = codes.get(i);
                if (code == null || code.trim().isEmpty()) continue;

                String text = titleExtra == null || titleExtra.isEmpty()
                        ? "点击复制并查看待办" : titleExtra + " · 点击复制";
                String channel = i == 0 ? CHANNEL_ID : CHANNEL_QUIET;

                Intent open = new Intent(ctx, NotificationActionActivity.class);
                open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                open.setData(Uri.parse("pickupcode://notification/copy/" + Uri.encode(code)));
                open.putExtra("copy", code);
                PendingIntent pi = PendingIntent.getActivity(ctx, 1000 + i, open,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

                Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                        ? new Notification.Builder(ctx, channel)
                        : new Notification.Builder(ctx);
                b.setSmallIcon(R.drawable.ic_pickup_parcel);
                b.setContentTitle(code);
                b.setContentText(text);
                b.setStyle(new Notification.BigTextStyle().bigText(text));
                b.setContentIntent(pi);
                b.setAutoCancel(true);
                b.setWhen(System.currentTimeMillis());

                // 动作按钮：已取件（Activity 通道，可唤醒冻结进程）/ 查看待办
                Intent done = new Intent(ctx, NotificationActionActivity.class);
                done.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                done.setData(Uri.parse("pickupcode://notification/done/" + Uri.encode(code)));
                done.putExtra("done", code);
                PendingIntent pd = PendingIntent.getActivity(ctx, 1100 + i, done,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                b.addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_agenda, "已取件", pd).build());

                Intent notesIntent = ctx.getPackageManager().getLaunchIntentForPackage(NotesBackend.targetPkg(ctx));
                if (notesIntent != null) {
                    PendingIntent pn = PendingIntent.getActivity(ctx, 1200 + i, notesIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                    b.addAction(new Notification.Action.Builder(
                            android.R.drawable.ic_menu_agenda, "查看待办", pn).build());
                }

                // id 跟着取件码走（不用序号）：同一个码重复通知是更新同一条，
                // 不会因为两次短信条数不同而互相覆盖错位
                nm.notify("pickup:" + code, 2000, b.build());
            }
        } catch (Throwable t) {
            Log.e(TAG, "notify err: " + t);
        }
    }

    public static void notifyCodes(Context ctx, List<String> codes, String titleExtra) {
        if (ctx == null || codes == null || codes.isEmpty() || !isEnabled(ctx)) return;
        Context app = ctx.getApplicationContext();
        if (!XiaomiSurfaces.active(app)) {
            notifyPerCode(app, codes, titleExtra);
            return;
        }
        long revision = REVISION.incrementAndGet();
        List<String> fallback = new ArrayList<>(codes);
        if (!NotesBackend.localSelected(app)) {
            post(app, fallback, titleExtra, fallback.size(), true, null);
            return;
        }
        ALERT_REVISION.accumulateAndGet(revision, Math::max);
        PickupRepository.get(app).pendingSnapshotAsync(Integer.MAX_VALUE, snapshot -> {
            if (REVISION.get() != revision) return;
            postSnapshot(app, snapshot, consumeAlert(revision));
        });
    }

    /** Keep an existing reminder consistent after completion/deletion, without resurrecting a swipe. */
    static void refreshExisting(Context ctx) {
        if (ctx == null) return;
        synchronized (REFRESH_LOCK) {
            pendingRefreshContext = ctx.getApplicationContext();
            if (refreshScheduled) return;
            refreshScheduled = true;
        }
        REFRESH_HANDLER.postDelayed(() -> {
            Context app;
            synchronized (REFRESH_LOCK) {
                app = pendingRefreshContext;
                pendingRefreshContext = null;
                refreshScheduled = false;
            }
            if (app != null) refresh(app, false, () -> { });
        }, REFRESH_DEBOUNCE_MS);
    }

    static void refreshExisting(Context ctx, Runnable finished) {
        REFRESH_HANDLER.removeCallbacksAndMessages(null);
        synchronized (REFRESH_LOCK) {
            pendingRefreshContext = null;
            refreshScheduled = false;
        }
        refresh(ctx, false, finished);
    }

    static void refresh(Context ctx, boolean restore, Runnable finished) {
        try {
            NotificationManager manager = ctx.getSystemService(NotificationManager.class);
            if (!XiaomiSurfaces.active(ctx)) {
                cleanupInactive(ctx, manager, finished);
                return;
            }
            long revision = REVISION.incrementAndGet();
            if (!isEnabled(ctx)) {
                consumeAlert(revision);
                cancelAllPickupNotifications(manager);
                finished.run();
                return;
            }
            if (!NotesBackend.localSelected(ctx)) {
                consumeAlert(revision);
                cancelAllPickupNotifications(manager);
                finished.run();
                return;
            }
            PickupRepository.get(ctx).pendingSnapshotAsync(Integer.MAX_VALUE, snapshot -> {
                try {
                    if (REVISION.get() != revision) return;
                    java.util.Set<String> pendingTags = new java.util.HashSet<>();
                    for (PickupRecord record : snapshot.items) pendingTags.add("pickup:" + record.code);
                    for (android.service.notification.StatusBarNotification n : manager.getActiveNotifications()) {
                        String tag = n.getTag();
                        if (tag != null && tag.startsWith("pickup:") && !pendingTags.contains(tag)) {
                            manager.cancel(tag, n.getId());
                        }
                    }
                    boolean alert = consumeAlert(revision);
                    // Switching to aggregate surfaces must retire legacy per-code
                    // notifications. They otherwise coexist with the island/rear card.
                    cancelPerCodeNotifications(manager);
                    postSnapshot(ctx, snapshot, alert, restore);
                } finally { finished.run(); }
            });
        } catch (Exception e) {
            Log.w(TAG, "notification refresh failed: " + e.getClass().getSimpleName());
            finished.run();
        }
    }

    static void postSnapshot(Context ctx, PickupRepository.PendingSnapshot snapshot, boolean alert) {
        postSnapshot(ctx, snapshot, alert, false);
    }

    /** Explicit selection may restore a dismissed notification. Rear screen always uses all pending. */
    static void pushSelected(Context context) {
        if (!XiaomiSurfaces.active(context)) return;
        Context app = context.getApplicationContext();
        long revision = REVISION.incrementAndGet();
        ALERT_REVISION.accumulateAndGet(revision, Math::max);
        PickupRepository.get(app).pendingSnapshotAsync(Integer.MAX_VALUE, snapshot -> {
            if (REVISION.get() == revision) postSnapshot(app, snapshot, consumeAlert(revision));
        });
    }

    static void pendingAvailable(Context context, java.util.Collection<Long> ids) {
        if (!XiaomiSurfaces.active(context)) return;
        NotificationSelection.includeNew(context, ids);
        pushSelected(context);
    }

    private static boolean consumeAlert(long revision) {
        long requested = ALERT_REVISION.get();
        return requested > 0 && requested <= revision && ALERT_REVISION.compareAndSet(requested, 0);
    }

    private static void postSnapshot(Context ctx, PickupRepository.PendingSnapshot snapshot,
                                     boolean alert, boolean restore) {
        NotificationManager manager = ctx.getSystemService(NotificationManager.class);
        manager.cancel(LEGACY_REAR_ID);
        // A normal refresh must respect a swipe made during the database read.
        if (!alert && !restore && !hasActiveReminder(ctx)) return;
        List<PickupRecord> selected = NotificationSelection.filter(ctx, snapshot.items);
        List<String> codes = new ArrayList<>();
        for (PickupRecord item : selected) if (codes.size() < 12) codes.add(item.code);
        if (codes.isEmpty() || !isEnabled(ctx) || !XiaomiSurfaces.active(ctx)) {
            cancelAllPickupNotifications(manager);
            return;
        }
        PickupRecord first = selected.get(0);
        String place = first.place == null || first.place.isEmpty() ? first.source : first.place;
        post(ctx, codes, place, selected.size(), alert, snapshot);
    }

    /** Remove ordinary per-code reminders when a surface refresh takes ownership. */
    private static void cancelPerCodeNotifications(NotificationManager manager) {
        if (manager == null) return;
        for (android.service.notification.StatusBarNotification n : manager.getActiveNotifications()) {
            String tag = n.getTag();
            if (tag != null && tag.startsWith("pickup:")) {
                manager.cancel(tag, n.getId());
            }
        }
    }

    /** Remove every reminder owned by this app, including legacy rear summaries. */
    private static void cancelAllPickupNotifications(NotificationManager manager) {
        if (manager == null) return;
        manager.cancel(PICKUP_ID);
        manager.cancel(LEGACY_REAR_ID);
        cancelPerCodeNotifications(manager);
    }

    /** Clean the ordinary notification path when island/rear surfaces are disabled. */
    private static void cleanupInactive(Context ctx, NotificationManager manager, Runnable finished) {
        long revision = REVISION.incrementAndGet();
        // A pending alert belongs to the aggregate path. Clear it while that
        // path is inactive so a later toggle cannot replay an old sound.
        consumeAlert(revision);
        if (!isEnabled(ctx) || !NotesBackend.localSelected(ctx)) {
            cancelAllPickupNotifications(manager);
            if (finished != null) finished.run();
            return;
        }
        PickupRepository.get(ctx).pendingSnapshotAsync(Integer.MAX_VALUE, false, snapshot -> {
            try {
                if (REVISION.get() != revision) return;
                java.util.Set<String> pendingTags = new java.util.HashSet<>();
                for (PickupRecord record : snapshot.items) {
                    pendingTags.add("pickup:" + record.code);
                }
                manager.cancel(PICKUP_ID);
                manager.cancel(LEGACY_REAR_ID);
                for (android.service.notification.StatusBarNotification n : manager.getActiveNotifications()) {
                    String tag = n.getTag();
                    if (tag != null && tag.startsWith("pickup:") && !pendingTags.contains(tag)) {
                        manager.cancel(tag, n.getId());
                    }
                }
            } finally {
                if (finished != null) finished.run();
            }
        });
    }

    private static boolean hasActiveReminder(Context context) {
        for (android.service.notification.StatusBarNotification notification :
                context.getSystemService(NotificationManager.class).getActiveNotifications()) {
            if (notification.getId() == PICKUP_ID) return true;
        }
        return false;
    }

    static Notification build(Context ctx, List<String> codes, String place, int count, boolean alert,
                              PickupRepository.PendingSnapshot pending) {
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID, "取件码通知",
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("收到取件码时提醒，支持小米超级岛");
        ctx.getSystemService(NotificationManager.class).createNotificationChannel(channel);
        String first = codes.get(0);
        String summary = count + " 件待取";
        String text = place == null || place.isEmpty() ? summary : place + " · " + summary;
        PendingIntent copy = action(ctx, "copy", first, 10);
        PendingIntent done = action(ctx, "done", first, 11);
        Intent listIntent = new Intent(ctx, PickupListActivity.class);
        if (!NotesBackend.localSelected(ctx)) {
            Intent backend = ctx.getPackageManager().getLaunchIntentForPackage(NotesBackend.targetPkg(ctx));
            if (backend != null) listIntent = backend;
        }
        PendingIntent list = PendingIntent.getActivity(ctx, 12, listIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Action openAction = new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_pickup_card),
                "查看全部", list).build();
        Notification.Action doneAction = new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(ctx, R.drawable.ic_pickup_collect),
                "已取件", done).build();
        Notification publicVersion = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_pickup_parcel).setContentTitle(summary)
                .setContentText("解锁后查看取件码").setContentIntent(list).build();
        Notification.Builder builder = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_pickup_parcel).setColor(0xFF315CE8)
                .setContentTitle(first).setContentText(text).setContentIntent(copy)
                .setStyle(new Notification.BigTextStyle().bigText(text + "\n" + String.join("  ·  ", codes)))
                .setSubText("取件码助手").setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(publicVersion)
                .setOnlyAlertOnce(!alert).setAutoCancel(false)
                .addAction(doneAction).addAction(openAction);
        if (XiaomiSurfaces.islandEnabled(ctx) && HyperIsland.protocol(ctx) >= 2) {
            try {
                builder.addExtras(HyperIsland.extras(ctx, first,
                        place == null || place.isEmpty() ? "点击查看取件记录" : place,
                        count, openAction, doneAction, alert));
            } catch (org.json.JSONException e) {
                Log.w(TAG, "island parameters unavailable");
            }
        }
        if (XiaomiSurfaces.rearEnabled(ctx) && pending != null && !pending.items.isEmpty()
                && RearScreen.available(ctx)) {
            // The rear card counts every parcel. Its first code may differ from the island selection.
            PickupRecord rear = pending.items.get(0);
            try {
                Notification.Action rearDone = new Notification.Action.Builder(
                        doneAction.getIcon(), doneAction.title, action(ctx, "done", rear.code, 11)).build();
                builder.addExtras(RearScreen.pendingExtras(ctx, rear.code,
                        rear.place == null ? "—" : rear.place, pending.pendingTotal,
                        openAction, rearDone, alert && !hasActiveReminder(ctx)));
            } catch (org.json.JSONException | RuntimeException e) {
                Log.w(TAG, "rear parameters unavailable: " + e.getClass().getSimpleName());
            }
        }
        return builder.build();
    }

    private static PendingIntent action(Context ctx, String key, String code, int request) {
        boolean done = "done".equals(key);
        Intent intent = new Intent(ctx, done ? NotificationDoneReceiver.class : NotificationActionActivity.class)
                .setData(Uri.parse("pickupcode://notification/" + key + "/" + Uri.encode(code)))
                .putExtra(key, code);
        if (done) return PendingIntent.getBroadcast(ctx, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return PendingIntent.getActivity(ctx, request, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void post(Context ctx, List<String> codes, String place, int count, boolean alert,
                             PickupRepository.PendingSnapshot pending) {
        try {
            Notification notification = build(ctx, codes, place, count, alert, pending);
            ctx.getSystemService(NotificationManager.class).notify(PICKUP_ID, notification);
            Log.i(TAG, "NOTIFY pending=" + count + " alert=" + alert);
        } catch (Exception e) {
            Log.e(TAG, "notify failed: " + e.getClass().getSimpleName());
        }
    }

    /**
     * v3.1.0：写入失败通知。
     *
     * 此前「提取到取件码但没写进待办」是完全静默的，用户只看到待办里什么都没有，
     * 分不清是没抓到还是写失败，也无从下手。常见原因：目标待办表不存在（用户从没建过）、
     * root 未授权、sqlite3 未部署——这些都需要用户自己动手处理，给出提示才有意义。
     *
     * 用独立 notification id，避免覆盖正常取件通知；点击直达主界面（可展开体检卡）。
     */
    public static void notifyWriteFailed(Context ctx, String reason) {
        if (ctx == null || !isEnabled(ctx)) return;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel("pickup_error", "写入失败提示",
                        NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("取件码已识别但未能写入待办时提醒");
                ctx.getSystemService(NotificationManager.class).createNotificationChannel(ch);
            }
            String text = reason != null && !reason.trim().isEmpty() ? reason.trim() : "原因未知";
            if (text.length() > 160) text = text.substring(0, 160) + "…";

            Intent open = new Intent(ctx, LauncherActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(ctx, 500, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(ctx, "pickup_error")
                    : new Notification.Builder(ctx);
            b.setSmallIcon(R.drawable.ic_pickup_parcel);
            b.setContentTitle("取件码已识别，但未能写入待办");
            b.setContentText(text);
            b.setStyle(new Notification.BigTextStyle().bigText(
                    text + "\n\n可打开模块点「排查问题向导」按向导处理，"
                            + "或点上方体检卡查看详情。"));
            b.setContentIntent(pi);
            b.setAutoCancel(true);
            b.setOngoing(false);

            NotificationManager nm =
                    (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(1002, b.build());
            Log.w(TAG, "NOTIFY-FAIL: " + text);
        } catch (Throwable t) {
            Log.e(TAG, "notifyWriteFailed err: " + t);
        }
    }
}
