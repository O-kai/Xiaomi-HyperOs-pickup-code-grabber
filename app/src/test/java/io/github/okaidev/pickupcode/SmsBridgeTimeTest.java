package io.github.okaidev.pickupcode;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.telephony.SmsMessage;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadow.api.Shadow;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

/** Exercise public SMS Hook entry points and capture the actual Provider payload. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, shadows = SmsBridgeTimeTest.MessageShadow.class)
public class SmsBridgeTimeTest {
    private static final long ORIGINAL = 1_000_000_000_000L;
    private Capture provider;

    public static class Capture extends TodoProvider {
        final List<Bundle> events = new ArrayList<>();
        boolean deliver;
        @Override public boolean onCreate() { return true; }
        @Override public Bundle call(String method, String arg, Bundle extras) {
            events.add(new Bundle(extras));
            if (deliver) return super.call(method, arg, extras);
            Bundle result = new Bundle(); result.putInt("rc", 0); return result;
        }
        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        @Override public Uri insert(Uri u, ContentValues v) { return null; }
        @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
        @Override public int delete(Uri u, String s, String[] a) { return 0; }
        @Override public String getType(Uri u) { return null; }
    }

    @Implements(SmsMessage.class)
    public static class MessageShadow {
        static SmsMessage[] decoded;
        String body;
        long timestamp;
        @Implementation protected String getDisplayOriginatingAddress() { return "1060000"; }
        @Implementation protected String getOriginatingAddress() { return "1060000"; }
        @Implementation protected String getMessageBody() { return body; }
        @Implementation protected long getTimestampMillis() { return timestamp; }
        @Implementation protected static SmsMessage createFromPdu(byte[] pdu, String format) {
            return decoded[pdu[0]];
        }
    }

    @Before public void setUp() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        provider = Robolectric.buildContentProvider(Capture.class)
                .create("io.github.okaidev.pickupcode.provider").get();
        SmsBridge.processArguments(new Object[]{context});
        for (String name : new String[]{"RECENT", "PENDING"}) {
            java.lang.reflect.Field field = SmsBridge.class.getDeclaredField(name);
            field.setAccessible(true);
            Object value = field.get(null);
            if (value instanceof java.util.Map) ((java.util.Map<?, ?>) value).clear();
            else ((java.util.Collection<?>) value).clear();
        }
    }

    @Test public void providerInsertPreservesOriginalDateAndAllowsLaterIdenticalSms() {
        ContentValues values = values(ORIGINAL);
        SmsBridge.processProviderInsert(new Object[]{Uri.parse("content://sms/inbox"), values});
        SmsBridge.processProviderInsert(new Object[]{Uri.parse("content://sms/inbox"), values});
        assertEquals(1, provider.events.size());
        assertEquals(ORIGINAL, provider.events.get(0).getLong("ts"));
        values.put("date", ORIGINAL + 2 * PickupRepository.COMPLETED_REPLAY_WINDOW_MS);
        SmsBridge.processProviderInsert(new Object[]{Uri.parse("content://sms/inbox"), values});
        assertEquals(2, provider.events.size());
        assertEquals(ORIGINAL + 2 * PickupRepository.COMPLETED_REPLAY_WINDOW_MS,
                provider.events.get(1).getLong("ts"));
    }

    @Test public void sentProviderRowsAreIgnored() {
        ContentValues values = values(ORIGINAL);
        values.put("type", 2);
        SmsBridge.processProviderInsert(new Object[]{Uri.parse("content://sms/sent"), values});
        assertTrue(provider.events.isEmpty());
    }

    @Test public void bulkInsertPreservesEachDate() {
        ContentValues second = values(ORIGINAL + 1000);
        second.put("body", "取件码 2-3-4567");
        SmsBridge.processProviderBulkInsert(new Object[]{Uri.parse("content://sms/inbox"),
                new ContentValues[]{values(ORIGINAL), second}});
        assertEquals(2, provider.events.size());
        assertEquals(ORIGINAL, provider.events.get(0).getLong("ts"));
        assertEquals(ORIGINAL + 1000, provider.events.get(1).getLong("ts"));
    }

    @Test public void restoredOldSmsStaysCompletedThroughBridgeAndProvider() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("dedup", Context.MODE_PRIVATE).edit()
                .putStringSet("backend_targets", java.util.Set.of("local")).commit();
        PickupExtractor.init(context);
        provider.deliver = true;
        java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            worker.submit(() -> {
                PickupRepository repository = PickupRepository.get(context);
                PickupDao dao = PickupDatabase.get(context).pickupDao();
                dao.deleteAll();
                ContentValues values = values(ORIGINAL);
                SmsBridge.processProviderInsert(new Object[]{Uri.parse("content://sms/inbox"), values});
                PickupRecord record = repository.findPendingByCodeSync("1-2-3456");
                assertNotNull(record);
                assertEquals(ORIGINAL, record.receivedAt);
                dao.markDone(record.id, System.currentTimeMillis() - java.util.concurrent.TimeUnit.HOURS.toMillis(25));
                // Simulate losing the hook process's in-memory duplicate cache on restart.
                java.lang.reflect.Field recent = SmsBridge.class.getDeclaredField("RECENT");
                recent.setAccessible(true);
                ((java.util.Collection<?>) recent.get(null)).clear();
                SmsBridge.processProviderInsert(new Object[]{Uri.parse("content://sms/inbox"), values});
                assertEquals(2, provider.events.size());
                assertEquals(ORIGINAL, provider.events.get(1).getLong("ts"));
                assertNull(repository.findPendingByCodeSync("1-2-3456"));
                assertEquals(1, repository.countAllSync());
                return null;
            }).get(10, java.util.concurrent.TimeUnit.SECONDS);
        } finally { worker.shutdownNow(); }
    }

    @Test public void invalidOrMissingDatesFallBackToReceptionTime() {
        long start = System.currentTimeMillis();
        for (Long timestamp : new Long[]{null, 0L, -1L, start + 100_000}) {
            ContentValues values = values(ORIGINAL);
            values.put("body", "取件码 " + (provider.events.size() + 1) + "-2-3456");
            if (timestamp == null) values.remove("date"); else values.put("date", timestamp);
            SmsBridge.processProviderInsert(new Object[]{Uri.parse("content://sms/inbox"), values});
        }
        assertEquals(4, provider.events.size());
        for (Bundle event : provider.events) {
            assertTrue(event.getLong("ts") >= start);
            assertTrue(event.getLong("ts") <= System.currentTimeMillis());
        }
    }

    @Test public void decodedMessageAndHandlerRetainTheirSourceDates() {
        SmsBridge.processArguments(new Object[]{message("取件码 1-2-3456", ORIGINAL)});
        android.os.Message handler = android.os.Message.obtain();
        handler.obj = message("取件码 2-3-4567", ORIGINAL + 1000);
        SmsBridge.processArguments(new Object[]{handler});
        assertEquals(2, provider.events.size());
        assertEquals(ORIGINAL, provider.events.get(0).getLong("ts"));
        assertEquals(ORIGINAL + 1000, provider.events.get(1).getLong("ts"));
    }

    @Test public void pduAndMultipartIntentPreserveOriginalDate() {
        MessageShadow.decoded = new SmsMessage[]{message("取件码 1-2-3456", ORIGINAL)};
        SmsBridge.processArguments(new Object[]{new byte[]{0}});
        assertEquals(ORIGINAL, provider.events.get(0).getLong("ts"));
        MessageShadow.decoded = new SmsMessage[]{message("取件码 ", ORIGINAL + 2000),
                message("2-3-4567", ORIGINAL + 1000)};
        Intent intent = new Intent("android.provider.Telephony.SMS_RECEIVED");
        intent.putExtra("pdus", new Object[]{new byte[]{0}, new byte[]{1}});
        intent.putExtra("format", "3gpp");
        SmsBridge.processArguments(new Object[]{intent});
        assertEquals(2, provider.events.size());
        assertEquals("取件码 2-3-4567", provider.events.get(1).getString("body"));
        assertEquals(ORIGINAL + 1000, provider.events.get(1).getLong("ts"));
    }

    private static ContentValues values(long timestamp) {
        ContentValues values = new ContentValues();
        values.put("address", "1060000"); values.put("body", "取件码 1-2-3456");
        values.put("date", timestamp); return values;
    }

    private static SmsMessage message(String body, long timestamp) {
        SmsMessage message = Shadow.newInstanceOf(SmsMessage.class);
        MessageShadow shadow = Shadow.extract(message);
        shadow.body = body; shadow.timestamp = timestamp;
        return message;
    }
}
