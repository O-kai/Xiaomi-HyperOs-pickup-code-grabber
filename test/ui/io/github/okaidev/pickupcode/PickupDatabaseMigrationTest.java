package io.github.okaidev.pickupcode;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import androidx.room.Room;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import java.io.File;
import static org.junit.Assert.*;

/** Open a genuine v1 file through Room's v3 migration and schema validation. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class PickupDatabaseMigrationTest {
    @Test public void upgradePreservesRecordsAndPersistsLinksAcrossReopen() {
        checkUpgrade(1);
    }

    @Test public void officialV2PreservesRawSources() {
        checkUpgrade(2);
    }

    @Test public void forkV2PreservesMergedEventLinks() {
        checkUpgrade(3);
    }

    private void checkUpgrade(int fixture) {
        Context context = RuntimeEnvironment.getApplication();
        String name = "migration-fixture.db";
        File file = context.getDatabasePath(name);
        file.getParentFile().mkdirs();
        try {
            try (SQLiteDatabase old = SQLiteDatabase.openOrCreateDatabase(file, null)) {
                old.execSQL("CREATE TABLE pickup_records (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,"
                        + "code TEXT NOT NULL,source TEXT,place TEXT,received_at INTEGER NOT NULL,"
                        + "created_at INTEGER NOT NULL,last_seen_at INTEGER NOT NULL,status TEXT,"
                        + "picked_at INTEGER NOT NULL,event_hash TEXT,backend TEXT,sync_state TEXT,"
                        + "sync_error TEXT,is_test INTEGER NOT NULL)");
                old.execSQL("CREATE UNIQUE INDEX index_pickup_records_event_hash ON pickup_records(event_hash)");
                old.execSQL("CREATE INDEX index_pickup_records_status_received_at ON pickup_records(status,received_at)");
                old.execSQL("INSERT INTO pickup_records VALUES"
                        + "(7,'1-2-3456','短信','测试站',100,101,102,'PENDING',0,'sms-hash',NULL,'NONE',NULL,0),"
                        + "(9,'2-3-4567','拼多多','另一测试站',200,201,202,'PICKED_UP',300,'app-hash',NULL,'OK',NULL,0),"
                        + "(11,'3-4-5678','导入','—',400,401,402,'PENDING',0,NULL,NULL,'NONE',NULL,0)");
                old.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)");
                old.execSQL("INSERT INTO room_master_table VALUES(42,'5bfd74184f2992a30997e1d4651a9c9e')");
                if (fixture == 2) {
                    old.execSQL("ALTER TABLE pickup_records ADD COLUMN raw_sources TEXT");
                    old.execSQL("UPDATE pickup_records SET raw_sources='[]' WHERE id=7");
                } else if (fixture == 3) {
                    old.execSQL("CREATE TABLE pickup_events (event_hash TEXT NOT NULL PRIMARY KEY, "
                            + "record_id INTEGER NOT NULL REFERENCES pickup_records(id) ON DELETE CASCADE)");
                    old.execSQL("CREATE INDEX index_pickup_events_record_id ON pickup_events(record_id)");
                    old.execSQL("INSERT INTO pickup_events VALUES ('fork-merged', 7)");
                }
                old.setVersion(Math.min(fixture, 2));
            }
            PickupDatabase upgraded = open(context, name);
            try {
                PickupDao dao = upgraded.pickupDao();
                assertEquals(3, dao.countAll());
                PickupRecord pending = dao.findByEventHash("sms-hash");
                assertEquals(7, pending.id);
                assertEquals("测试站", pending.place);
                assertEquals(100, pending.receivedAt);
                assertEquals(101, pending.createdAt);
                assertEquals(102, pending.lastSeenAt);
                assertTrue(pending.isPending());
                assertEquals(fixture == 2 ? "[]" : null, pending.rawSources);
                if (fixture == 3) assertEquals(7, dao.findByEventHash("fork-merged").id);
                PickupRecord picked = dao.findByEventHash("app-hash");
                assertEquals(9, picked.id);
                assertFalse(picked.isPending());
                assertEquals(300, picked.pickedAt);
                assertNull(dao.byId(11).eventHash);
                dao.insertEvent(new PickupEvent("merged-notification", pending.id));
                dao.markDone(pending.id, 500);
            } finally { upgraded.close(); }
            PickupDatabase reopened = open(context, name);
            try {
                PickupDao dao = reopened.pickupDao();
                assertEquals(3, dao.countAll());
                assertEquals(7, dao.findByEventHash("merged-notification").id);
                assertFalse(dao.findByEventHash("merged-notification").isPending());
                dao.delete(7);
                assertNull(dao.findByEventHash("merged-notification"));
                assertNull(dao.findByEventHash("sms-hash"));
                try (Cursor cursor = reopened.getOpenHelper().getReadableDatabase()
                        .query("SELECT COUNT(*) FROM pickup_events WHERE record_id=7")) {
                    assertTrue(cursor.moveToFirst()); assertEquals(0, cursor.getInt(0));
                }
            } finally { reopened.close(); }
        } finally { context.deleteDatabase(name); }
    }

    private static PickupDatabase open(Context context, String name) {
        return Room.databaseBuilder(context, PickupDatabase.class, name)
                .addMigrations(PickupDatabase.MIGRATION_1_2, PickupDatabase.MIGRATION_2_3).allowMainThreadQueries().build();
    }
}
