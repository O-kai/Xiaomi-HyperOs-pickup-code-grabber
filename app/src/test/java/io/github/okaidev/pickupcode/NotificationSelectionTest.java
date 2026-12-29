package io.github.okaidev.pickupcode;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Looper;
import android.provider.Settings;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
@LooperMode(LooperMode.Mode.PAUSED)
public class NotificationSelectionTest {
    private Context context;
    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        // Each Robolectric application needs repositories bound to its own DB and looper.
        org.robolectric.util.ReflectionHelpers.setStaticField(PickupRepository.class, "INSTANCE", null);
        org.robolectric.util.ReflectionHelpers.setStaticField(PickupDatabase.class, "INSTANCE", null);
        NotificationSelection.automatic(context);
        NotesBackend.saveSelection(context, Collections.singleton(NotesBackend.TARGET_LOCAL));
        Settings.System.putInt(context.getContentResolver(), "notification_focus_protocol", 4);
        // Surface notifications are opt-in in production. Enable both capabilities explicitly
        // here because these tests assert the aggregate island/rear payloads.
        XiaomiSurfaces.setIslandEnabled(context, true);
        XiaomiSurfaces.setRearEnabled(context, true);
        PackageInfo host = new PackageInfo();
        host.packageName = RearHostHook.HOST;
        host.applicationInfo = new ApplicationInfo();
        host.applicationInfo.packageName = host.packageName;
        shadowOf(context.getPackageManager()).installPackage(host);
        context.getSystemService(NotificationManager.class).cancelAll();
    }

    @org.junit.After public void clearProcessSingletons() {
        org.robolectric.util.ReflectionHelpers.setStaticField(PickupRepository.class, "INSTANCE", null);
        org.robolectric.util.ReflectionHelpers.setStaticField(PickupDatabase.class, "INSTANCE", null);
    }

    @Test public void automaticSelectionKeepsPrivacyPreference() {
        Privacy.setKeepRaw(context, false);
        try {
            NotificationSelection.save(context, Collections.singleton("7"));
            NotificationSelection.automatic(context);
            assertFalse(Privacy.keepRaw(context));
            assertFalse(NotificationSelection.manual(context));
            assertTrue(NotificationSelection.ids(context).isEmpty());
        } finally {
            Privacy.setKeepRaw(context, true);
        }
    }

    @Test public void ordinaryNotificationIsClearedAfterSurfaceDisabledAndCompletion() throws Exception {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        // The default path uses one notification per code. After disabling both
        // Xiaomi surfaces, a completion refresh must still remove that tag.
        XiaomiSurfaces.setIslandEnabled(context, false);
        XiaomiSurfaces.setRearEnabled(context, false);
        manager.cancelAll();
        Notifier.notifyCodes(context, Collections.singletonList("9-9-9999"), null);
        assertTrue(hasTag(manager, "pickup:9-9-9999"));
        awaitRefresh();
        assertFalse(hasTag(manager, "pickup:9-9-9999"));
        assertNull(notification(Notifier.PICKUP_ID));
    }

    @Test public void oneNotificationCarriesSelectedIslandAndAllPendingRear() throws Exception {
        PickupRecord one = record(1, "12-3-4567"), two = record(2, "58-2-9041");
        NotificationSelection.save(context, Collections.singleton("2"));
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.notify(1003, new Notification.Builder(context, "pickup_rear").build());
        snapshot(one, two);
        assertEquals(1, manager.getActiveNotifications().length);
        Notification shared = notification(Notifier.PICKUP_ID);
        assertEquals(two.code, shared.extras.getString(Notification.EXTRA_TITLE));
        assertTrue(shared.extras.containsKey(HyperIsland.PARAM));
        android.widget.RemoteViews views = shared.extras.getParcelable(RearScreen.VIEW);
        android.view.View card = views.apply(context, new android.widget.FrameLayout(context));
        assertEquals("2 件待取", ((android.widget.TextView) card.findViewById(R.id.rear_count)).getText());
        assertEquals(one.code, ((android.widget.TextView) card.findViewById(R.id.rear_code)).getText());
        assertEquals(two.code, shadowOf(shared.actions[0].actionIntent).getSavedIntent().getStringExtra("done"));
        assertTrue(card.findViewById(R.id.rear_done).performClick());
        assertEquals(one.code, shadowOf((android.app.Application) context).getBroadcastIntents()
                .stream().filter(i -> i.hasExtra("done")).findFirst().get().getStringExtra("done"));
        org.json.JSONObject rearParams = new org.json.JSONObject(shared.extras.getString(RearScreen.PARAM))
                .getJSONObject("rear_param_v1");
        assertTrue(rearParams.getBoolean("enableFloat"));
        assertFalse(rearParams.getBoolean("disable_popup"));
        snapshot(two);
        rearParams = new org.json.JSONObject(notification(Notifier.PICKUP_ID).extras.getString(RearScreen.PARAM))
                .getJSONObject("rear_param_v1");
        assertFalse(rearParams.getBoolean("enableFloat"));
        assertFalse(rearParams.getBoolean("disable_popup"));
        snapshot(one);
        assertEquals(0, manager.getActiveNotifications().length);
        NotificationSelection.save(context, Collections.emptySet());
        snapshot(one);
        assertEquals(0, manager.getActiveNotifications().length);
    }

    @Test public void automaticSelectionResumesAndIgnoresCompletedOrTestRows() {
        PickupRecord one = record(1, "12-3-4567"), two = record(2, "58-2-9041");
        two.isTest = 1;
        assertEquals(1, NotificationSelection.filter(context, Arrays.asList(one, two)).size());
        NotificationSelection.save(context, Collections.singleton("2"));
        assertTrue(NotificationSelection.filter(context, Arrays.asList(one, two)).isEmpty());
        NotificationSelection.automatic(context);
        snapshot(one);
        assertNotNull(notification(Notifier.PICKUP_ID));
    }

    @Test public void addressEnrichmentUpdatesSameRecordAndRefreshesRear() throws Exception {
        PickupRepository repository = PickupRepository.get(context);
        ExecutorService io = Executors.newSingleThreadExecutor();
        try {
            io.submit(() -> repository.ingest("App:PDD", "取件码 12-3-4567", Collections.singletonList("12-3-4567"), "拼多多", "—", false)).get();
            io.submit(() -> repository.ingest("App:PDD", "取件码 12-3-4567", Collections.singletonList("12-3-4567"), "拼多多", "示例驿站 · 测试路", false)).get();
            CompletableFuture<PickupRepository.PendingSnapshot> result = new CompletableFuture<>();
            repository.pendingSnapshotAsync(12, result::complete);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!result.isDone() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            PickupRepository.PendingSnapshot current = result.get(1, TimeUnit.SECONDS);
            assertEquals(1, current.pendingTotal);
            assertEquals("示例驿站 · 测试路", current.items.get(0).place);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue(notification(Notifier.PICKUP_ID).extras.containsKey(RearScreen.VIEW));
        } finally { io.shutdownNow(); }
    }

    @Test public void rearGateOnlyShortCircuitsOwnPackageAndPreservesOthers() throws Throwable {
        for (String pkg : new String[]{RuntimePaths.PKG, RuntimePaths.PKG + ".other", "com.xunmeng.pinduoduo", null}) {
            java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            io.github.libxposed.api.XposedInterface.Chain chain = (io.github.libxposed.api.XposedInterface.Chain)
                    java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[]{io.github.libxposed.api.XposedInterface.Chain.class}, (proxy, method, args) -> {
                                if ("getArg".equals(method.getName())) return pkg;
                                if ("proceed".equals(method.getName())) { calls.incrementAndGet(); return false; }
                                throw new AssertionError(method.getName());
                            });
            boolean own = RuntimePaths.PKG.equals(pkg);
            assertEquals(own, RearHostHook.hooker().intercept(chain));
            assertEquals(own ? 0 : 1, calls.get());
        }
    }

    @Test @Config(sdk = 34) public void rearActivityClickUsesMainDisplayAndBroadcastKeepsItsOptions() throws Throwable {
        for (int kind : new int[]{0, 1, 2}) {
            boolean activity = kind != 1;
            android.app.PendingIntent pending = activity ? RearScreen.openList(context)
                    : android.app.PendingIntent.getBroadcast(context, 42,
                            new android.content.Intent(context, RearReminderReceiver.class),
                            android.app.PendingIntent.FLAG_IMMUTABLE);
            shadowOf(pending).setCreatorPackage(kind == 2 ? "com.example.other" : RuntimePaths.PKG);
            android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic().setLaunchDisplayId(1);
            android.util.Pair<android.content.Intent, android.app.ActivityOptions> launch =
                    android.util.Pair.create(new android.content.Intent(), options);
            java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            io.github.libxposed.api.XposedInterface.Chain chain = (io.github.libxposed.api.XposedInterface.Chain)
                    java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                            new Class<?>[]{io.github.libxposed.api.XposedInterface.Chain.class}, (proxy, method, args) -> {
                                if ("getArg".equals(method.getName())) return ((Integer) args[0]) == 1 ? pending : launch;
                                if ("proceed".equals(method.getName())) { calls.incrementAndGet(); return true; }
                                throw new AssertionError(method.getName());
                            });
            assertEquals(true, RearHostHook.openOnMainScreen().intercept(chain));
            assertEquals(1, calls.get());
            assertEquals(kind == 0 ? 0 : 1, options.getLaunchDisplayId());
        }
    }

    @Test public void swipeHidesBothUntilExplicitRestoreAndCompletionClearsBoth() throws Exception {
        PickupRepository repository = PickupRepository.get(context);
        ExecutorService io = Executors.newSingleThreadExecutor();
        try {
            io.submit(() -> repository.ingest("App:PDD", "测试取件", Collections.singletonList("12-3-4567"), "拼多多", "测试驿站", false)).get();
            awaitRefresh();
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            manager.cancel(Notifier.PICKUP_ID);
            awaitRefresh();
            assertEquals(0, manager.getActiveNotifications().length);
            awaitRefresh(true);
            assertEquals(1, manager.getActiveNotifications().length);
            Notification shared = notification(Notifier.PICKUP_ID);
            assertTrue(shared.extras.containsKey(RearScreen.AOD));
            assertTrue((shared.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0);
            assertEquals(1, (int) io.submit(() -> repository.markDoneByCodeSync("12-3-4567")).get());
            awaitRefresh();
            assertEquals(0, manager.getActiveNotifications().length);
        } finally { io.shutdownNow(); }
    }

    @Test public void newArrivalJoinsManualSelectionWithoutSelectingExcludedParcels() throws Exception {
        PickupRepository repository = PickupRepository.get(context);
        ExecutorService io = Executors.newSingleThreadExecutor();
        try {
            io.submit(() -> {
                PickupDatabase.get(context).pickupDao().deleteAll();
                repository.ingest("App:PDD", "one", Collections.singletonList("1-1-1001"), "拼多多", "—", false);
                repository.ingest("App:PDD", "two", Collections.singletonList("1-1-1002"), "拼多多", "—", false);
            }).get();
            awaitRefresh();
            long first = io.submit(() -> repository.findPendingByCodeSync("1-1-1001").id).get();
            NotificationSelection.save(context, Collections.singleton(Long.toString(first)));
            context.getSystemService(NotificationManager.class).cancel(Notifier.PICKUP_ID);
            // An address update must not turn an excluded existing parcel into an arrival.
            io.submit(() -> repository.ingest("App:PDD", "two", Collections.singletonList("1-1-1002"), "拼多多", "测试站", false)).get();
            awaitRefresh();
            assertNull(notification(Notifier.PICKUP_ID));
            io.submit(() -> repository.ingest("App:PDD", "three", Collections.singletonList("1-1-1003"), "拼多多", "测试站", false)).get();
            // This ordinary refresh supersedes the asynchronous arrival query. It must carry its alert forward.
            awaitRefresh();
            assertNotNull(notification(Notifier.PICKUP_ID));
            String text = notification(Notifier.PICKUP_ID).extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString();
            assertTrue(text, text.contains("1-1-1001"));
            assertTrue(text, text.contains("1-1-1003"));
            assertFalse(text, text.contains("1-1-1002"));
            org.json.JSONObject params = new org.json.JSONObject(notification(Notifier.PICKUP_ID)
                    .extras.getString(HyperIsland.PARAM)).getJSONObject("param_v2");
            assertTrue(params.getBoolean("islandFirstFloat"));
            assertTrue(NotificationSelection.manual(context));
            assertEquals(2, NotificationSelection.ids(context).size());
        } finally { io.shutdownNow(); }
    }

    @Test public void restoredPendingParcelCanCreateIslandAfterLastReminderWasRemoved() throws Exception {
        PickupRepository repository = PickupRepository.get(context);
        ExecutorService io = Executors.newSingleThreadExecutor();
        try {
            long id = io.submit(() -> {
                PickupDatabase.get(context).pickupDao().deleteAll();
                repository.ingest("App:PDD", "one", Collections.singletonList("2-2-2001"), "拼多多", "测试站", false);
                return repository.findPendingByCodeSync("2-2-2001").id;
            }).get();
            awaitRefresh();
            io.submit(() -> repository.markDoneSync(id)).get();
            awaitRefresh();
            assertNull(notification(Notifier.PICKUP_ID));
            NotificationSelection.save(context, Collections.emptySet());
            CompletableFuture<Integer> restored = new CompletableFuture<>();
            repository.restorePendingAsync(id, restored::complete);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!restored.isDone() && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10);
            }
            assertEquals(1, (int) restored.get(1, TimeUnit.SECONDS));
            awaitRefresh();
            assertEquals("2-2-2001", notification(Notifier.PICKUP_ID).extras.getString(Notification.EXTRA_TITLE));
            assertTrue(NotificationSelection.ids(context).contains(Long.toString(id)));
        } finally { io.shutdownNow(); }
    }

    private void awaitRefresh() throws Exception { awaitRefresh(false); }

    private void awaitRefresh(boolean restore) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Notifier.refresh(context, restore, () -> done.complete(null));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!done.isDone() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10);
        }
        done.get(1, TimeUnit.SECONDS);
    }

    private void snapshot(PickupRecord... records) {
        Notifier.postSnapshot(context, new PickupRepository.PendingSnapshot(Arrays.asList(records), records.length, records.length, false), true);
    }
    private boolean hasTag(NotificationManager manager, String tag) {
        for (android.service.notification.StatusBarNotification value : manager.getActiveNotifications()) {
            if (tag.equals(value.getTag())) return true;
        }
        return false;
    }

    private Notification notification(int id) {
        for (android.service.notification.StatusBarNotification value : context.getSystemService(NotificationManager.class).getActiveNotifications())
            if (value.getId() == id) return value.getNotification();
        return null;
    }
    private PickupRecord record(long id, String code) {
        PickupRecord value = new PickupRecord(); value.id = id; value.code = code;
        value.place = "示例驿站"; return value;
    }
}
