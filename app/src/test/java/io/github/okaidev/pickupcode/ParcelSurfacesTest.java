package io.github.okaidev.pickupcode;

import android.app.Notification;
import android.content.Context;
import android.provider.Settings;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Arrays;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Real RemoteViews inflation and notification payload checks, using synthetic parcels only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, qualifiers = "mdpi")
public class ParcelSurfacesTest {
    private Context context;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("pickup_widget", 0).edit().clear().commit();
        Settings.System.putInt(context.getContentResolver(), "notification_focus_protocol", 3);
        // Production defaults keep both Xiaomi surfaces off. These tests exercise their
        // payloads directly, so opt in explicitly without changing product defaults.
        XiaomiSurfaces.setIslandEnabled(context, true);
        XiaomiSurfaces.setRearEnabled(context, true);
        WidgetPrefs.setShowMode(context, WidgetPrefs.SHOW_ALL);
    }

    private Notification notification(String code) {
        PickupRepository.PendingSnapshot pending = new PickupRepository.PendingSnapshot(
                Arrays.asList(snapshot(code).items.get(0), snapshot("58-2-9041").items.get(0)), 2, 2, false);
        return Notifier.build(context, Arrays.asList(code, "58-2-9041"), "示例驿站", 2, true, pending);
    }

    @Test public void unsupportedSystemKeepsOrdinaryNotificationWithoutXiaomiExtras() {
        Settings.System.putInt(context.getContentResolver(), "notification_focus_protocol", 0);
        Notification notification = notification("12-3-4567");
        assertFalse(notification.extras.containsKey(HyperIsland.PARAM));
        assertNotNull(notification.contentIntent);
        assertEquals(2, notification.actions.length);
    }

    @Test public void islandPayloadReferencesOnlyBundledIconsAndOwnPendingIntents() throws Exception {
        Notification notification = notification("12-3-4567");
        JSONObject params = new JSONObject(notification.extras.getString(HyperIsland.PARAM))
                .getJSONObject("param_v2");
        String picture = params.getJSONObject("param_island").getJSONObject("smallIslandArea")
                .getJSONObject("picInfo").getString("pic");
        android.os.Bundle pictures = notification.extras.getBundle("miui.focus.pics");
        JSONObject big = params.getJSONObject("param_island").getJSONObject("bigIslandArea");
        assertFalse(big.getJSONObject("imageTextInfoLeft").has("picInfo"));
        JSONObject islandText = big.getJSONObject("imageTextInfoLeft").getJSONObject("textInfo");
        assertEquals("12-3-4567", islandText.getString("title"));
        assertTrue(islandText.getBoolean("narrowFont"));
        assertFalse(islandText.has("frontTitle"));
        assertFalse(islandText.has("content"));
        assertFalse(params.has("textButton"));
        assertEquals(1, params.getJSONArray("actions").length());
        assertEquals("miui.focus.action_open", params.getJSONArray("actions").getJSONObject(0).getString("action"));
        assertEquals("miui.focus.action_done", params.getJSONObject("hintInfo").getJSONObject("actionInfo").getString("action"));
        android.graphics.drawable.Icon left = pictures.getParcelable(picture);
        android.graphics.drawable.Icon right = pictures.getParcelable(big.getJSONObject("picInfo").getString("pic"));
        assertEquals(R.drawable.pickup_brand, left.getResId());
        assertEquals(notification.getSmallIcon().getResId(), right.getResId());
        Notification.Action done = notification.extras.getBundle("miui.focus.actions")
                .getParcelable("miui.focus.action_done");
        assertEquals("已取件", done.title);
        assertEquals(R.drawable.ic_pickup_collect, done.getIcon().getResId());
        assertEquals(R.drawable.ic_pickup_card, notification.actions[1].getIcon().getResId());
        assertEquals(notification.actions[0].actionIntent, done.actionIntent);
        for (int i = 0; i < params.getJSONArray("actions").length(); i++) {
            String key = params.getJSONArray("actions").getJSONObject(i).getString("action");
            Notification.Action action = notification.extras.getBundle("miui.focus.actions").getParcelable(key);
            assertNotNull(action);
            assertEquals(context.getPackageName(), action.actionIntent.getCreatorPackage());
        }
        assertFalse(params.getBoolean("filterWhenNoPermission"));
    }

    @Test public void newerSystemProtocolsKeepTheStandardTemplateAndNotificationActions() throws Exception {
        // HyperOS marketing versions and notification protocol versions are independent.
        for (int protocol : new int[]{2, 3, 4, 5}) {
            Settings.System.putInt(context.getContentResolver(), "notification_focus_protocol", protocol);
            Notification notification = notification("12-3-4567");
            JSONObject params = new JSONObject(notification.extras.getString(HyperIsland.PARAM))
                    .getJSONObject("param_v2");
            assertEquals("express", params.getString("business"));
            assertEquals("12-3-4567", params.getJSONObject("baseInfo").getString("title"));
            assertNotNull(notification.contentIntent);
            assertEquals(2, notification.actions.length);
        }
    }

    @Test public void lockscreenAndAodContainOnlyCount() throws Exception {
        Notification notification = notification("12-3-4567");
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility);
        assertNotNull(notification.publicVersion);
        assertFalse(notification.publicVersion.extras.toString().contains("12-3-4567"));
        assertFalse(notification.publicVersion.extras.containsKey(HyperIsland.PARAM));
        JSONObject params = new JSONObject(notification.extras.getString(HyperIsland.PARAM))
                .getJSONObject("param_v2");
        assertEquals("2 件待取", params.getString("aodTitle"));
    }

    @Test public void rearScreenShowsParcelDetailsInCardAndAodOnlyWhenHostExists() throws Exception {
        assertFalse(notification("12-3-4567").extras.containsKey(RearScreen.VIEW));
        android.content.pm.PackageInfo host = new android.content.pm.PackageInfo();
        host.packageName = "com.xiaomi.subscreencenter";
        host.applicationInfo = new android.content.pm.ApplicationInfo();
        host.applicationInfo.packageName = host.packageName;
        shadowOf(context.getPackageManager()).installPackage(host);
        Notification notification = notification("12-3-4567");
        JSONObject rear = new JSONObject(notification.extras.getString(RearScreen.PARAM))
                .getJSONObject("rear_param_v1");
        assertEquals("express", rear.getString("business"));
        assertTrue(rear.getBoolean("enableFloat"));
        android.widget.RemoteViews card = notification.extras.getParcelable(RearScreen.VIEW);
        View visible = card.apply(context, new FrameLayout(context));
        assertEquals("12-3-4567", ((TextView) visible.findViewById(R.id.rear_code)).getText().toString());
        assertTrue(visible.findViewById(R.id.rear_done).hasOnClickListeners());
        android.widget.RemoteViews aod = notification.extras.getParcelable(RearScreen.AOD);
        View sleeping = aod.apply(context, new FrameLayout(context));
        assertEquals("2 件待取", ((TextView) sleeping.findViewById(R.id.rear_count)).getText().toString());
        // AOD is privacy-safe. Only the pending count is exposed while asleep.
        assertEquals("", ((TextView) sleeping.findViewById(R.id.rear_code)).getText().toString());
        assertEquals("", ((TextView) sleeping.findViewById(R.id.rear_place)).getText().toString());
        assertNull(sleeping.findViewById(R.id.rear_done));
        assertFalse(notification.publicVersion.extras.containsKey(RearScreen.VIEW));
        assertFalse(notification.publicVersion.extras.containsKey(RearScreen.AOD));
    }

    @Test public void rearCardFitsLongCodesAndKeepsUpdatesSilent() throws Exception {
        Notification base = notification("12-3-4567");
        android.os.Bundle extras = RearScreen.extras(context, "AB12-CD34-EF56-GH7890", "示例驿站", 2,
                base.actions[1], base.actions[0], false);
        assertFalse(new JSONObject(extras.getString(RearScreen.PARAM))
                .getJSONObject("rear_param_v1").getBoolean("enableFloat"));
        assertTrue(new JSONObject(extras.getString(RearScreen.PARAM))
                .getJSONObject("rear_param_v1").getBoolean("disable_popup"));
        android.widget.RemoteViews remote = extras.getParcelable(RearScreen.VIEW);
        View card = remote.apply(context, new FrameLayout(context));
        card.measure(View.MeasureSpec.makeMeasureSpec(224, 1073741824),
                View.MeasureSpec.makeMeasureSpec(196, 1073741824));
        card.layout(0, 0, 224, 196);
        TextView code = card.findViewById(R.id.rear_code);
        assertTrue(code.getPaint().measureText(code.getText().toString()) <= code.getWidth() + 1);
        assertTrue(card.findViewById(R.id.rear_done).getBottom() <= 196);
    }

    @Test @Config(sdk = 34) public void rearOpenClickLaunchesParcelListWithoutCopyingOrCompleting() throws Exception {
        Notification base = notification("12-3-4567");
        android.os.Bundle payload = RearScreen.pendingExtras(context, "12-3-4567", "示例驿站", 2,
                base.actions[1], base.actions[0], false);
        android.widget.RemoteViews remote = payload.getParcelable(RearScreen.VIEW);
        View card = remote.apply(context, new FrameLayout(context));
        assertTrue(card.findViewById(R.id.rear_open).performClick());
        android.content.Intent opened = shadowOf((android.app.Application) context).getNextStartedActivity();
        assertNotNull(opened);
        assertEquals(PickupListActivity.class.getName(), opened.getComponent().getClassName());
        assertEquals(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP,
                opened.getFlags() & (android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP));
        assertFalse(opened.hasExtra("copy"));
        assertFalse(opened.hasExtra("done"));
        android.app.ActivityOptions options = org.robolectric.util.ReflectionHelpers.callStaticMethod(
                android.app.ActivityOptions.class, "fromBundle",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(android.os.Bundle.class,
                        shadowOf(RearScreen.openList(context)).getOptions()));
        assertEquals(android.view.Display.DEFAULT_DISPLAY, options.getLaunchDisplayId());
        assertEquals(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                options.getPendingIntentCreatorBackgroundActivityStartMode());
    }

    @Test @Config(sdk = 34) public void rearCardAndAodAvoid17ProMaxCameraCutout() throws Exception {
        org.robolectric.shadows.ShadowBuild.setDevice("popsicle");
        Notification base = notification("12-3-4567");
        android.os.Bundle extras = RearScreen.extras(context, "AB12-CD34-EF56-GH7890", "示例驿站", 2,
                base.actions[1], base.actions[0], true);
        for (String key : Arrays.asList(RearScreen.VIEW, RearScreen.AOD)) {
            android.widget.RemoteViews remote = extras.getParcelable(key);
            View card = remote.apply(context, new FrameLayout(context));
            card.measure(View.MeasureSpec.makeMeasureSpec(347, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(212, View.MeasureSpec.EXACTLY));
            card.layout(0, 0, 347, 212);
            View content = card.findViewById(R.id.rear_content);
            assertTrue(content.getLeft() >= 106);
            assertTrue(content.getRight() <= 347);
            TextView code = card.findViewById(R.id.rear_code);
            if (code != null) {
                assertTrue(code.getPaint().measureText(code.getText().toString()) <= code.getWidth() + 1);
                assertTrue(code.getBottom() <= 212);
                assertTrue(card.findViewById(R.id.rear_place).getBottom() <= 212);
                View done = card.findViewById(R.id.rear_done);
                if (done != null) assertTrue(done.getBottom() <= 212);
            }
        }
    }

    @Test public void updatingNotificationDoesNotRetargetAnOldCodePendingIntent() {
        Notification old = notification("12-3-4567");
        notification("99-1-2345");
        assertEquals("12-3-4567", shadowOf(old.contentIntent).getSavedIntent().getStringExtra("copy"));
        assertFalse(shadowOf(old.contentIntent).getSavedIntent().getComponent().getClassName()
                .endsWith("LauncherActivity"));
    }

    @Test public void silentStateUpdateDoesNotExpandIslandAgain() throws Exception {
        Notification notification = Notifier.build(context, Arrays.asList("12-3-4567"), "示例驿站", 1, false, snapshot("12-3-4567"));
        JSONObject params = new JSONObject(notification.extras.getString(HyperIsland.PARAM)).getJSONObject("param_v2");
        assertFalse(params.getBoolean("enableFloat"));
        assertTrue((notification.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0);
    }

    private PickupRepository.PendingSnapshot snapshot(String code) {
        PickupRecord record = new PickupRecord();
        record.id = 1; record.code = code; record.place = "示例驿站";
        record.status = PickupRecord.STATUS_PENDING;
        return new PickupRepository.PendingSnapshot(Arrays.asList(record), 1, 1, false);
    }
    @Test public void dismissWhileDatabaseReadIsPendingDoesNotResurrectReminder() {
        android.app.NotificationManager manager = context.getSystemService(android.app.NotificationManager.class);
        manager.notify(Notifier.PICKUP_ID, notification("12-3-4567"));
        manager.cancel(Notifier.PICKUP_ID);
        Notifier.postSnapshot(context, snapshot("12-3-4567"), false);
        assertEquals(0, manager.getActiveNotifications().length);
    }

    @Test public void completingLastParcelClearsExistingReminder() {
        android.app.NotificationManager manager = context.getSystemService(android.app.NotificationManager.class);
        manager.notify(Notifier.PICKUP_ID, notification("12-3-4567"));
        Notifier.postSnapshot(context, new PickupRepository.PendingSnapshot(
                java.util.Collections.emptyList(), 0, 0, false), false);
        assertEquals(0, manager.getActiveNotifications().length);
    }

    @Test public void completingOneParcelReplacesCodeWithoutAlertingAgain() {
        android.app.NotificationManager manager = context.getSystemService(android.app.NotificationManager.class);
        manager.notify(Notifier.PICKUP_ID, notification("12-3-4567"));
        Notifier.postSnapshot(context, snapshot("58-2-9041"), false);
        Notification updated = manager.getActiveNotifications()[0].getNotification();
        assertEquals("58-2-9041", updated.extras.getString(Notification.EXTRA_TITLE));
        assertTrue((updated.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0);
    }
}
