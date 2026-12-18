package io.github.okaidev.pickupcode;

import android.content.Context;

import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

@Database(entities = {PickupRecord.class, PickupEvent.class}, version = 3, exportSchema = false)
public abstract class PickupDatabase extends RoomDatabase {

    private static volatile PickupDatabase INSTANCE;

    public abstract PickupDao pickupDao();

    /**
     * v4.2.1：加一列存来源原文。
     *
     * <p>绝对不能 destructive migration —— 用户的取件记录是事实源，
     * 清库等于把历史全删了（这条红线已经写过）。
     */
    static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override
        public void migrate(SupportSQLiteDatabase db) {
            // 不能写 NOT NULL DEFAULT ''：Room 认为 String 字段可空，
            // 校验时会因为 notNull/defaultValue 对不上而整个迁移失败（真机踩过）。
            // 旧记录这里就是 NULL，RawSources.parse(null) 会当空处理。
            db.execSQL("ALTER TABLE pickup_records ADD COLUMN raw_sources TEXT");
        }
    };

    static final Migration MIGRATION_2_3 = new Migration(2, 3) {
        @Override public void migrate(SupportSQLiteDatabase db) {
            try (android.database.Cursor columns = db.query("PRAGMA table_info(pickup_records)")) {
                boolean hasRawSources = false;
                while (columns.moveToNext()) {
                    if ("raw_sources".equals(columns.getString(1))) {
                        hasRawSources = true;
                        break;
                    }
                }
                if (!hasRawSources) MIGRATION_1_2.migrate(db);
            }
            db.execSQL("CREATE TABLE IF NOT EXISTS `pickup_events` "
                    + "(`event_hash` TEXT NOT NULL, `record_id` INTEGER NOT NULL, "
                    + "PRIMARY KEY(`event_hash`), FOREIGN KEY(`record_id`) "
                    + "REFERENCES `pickup_records`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)");
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_pickup_events_record_id` "
                    + "ON `pickup_events` (`record_id`)");
            db.execSQL("INSERT OR IGNORE INTO pickup_events(event_hash,record_id) "
                    + "SELECT event_hash,id FROM pickup_records WHERE event_hash IS NOT NULL");
        }
    };

    public static PickupDatabase get(Context context) {
        if (INSTANCE == null) {
            synchronized (PickupDatabase.class) {
                if (INSTANCE == null) {
                    INSTANCE = Room.databaseBuilder(
                            context.getApplicationContext(),
                            PickupDatabase.class,
                            "pickup_records.db"
                    )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build();
                }
            }
        }
        return INSTANCE;
    }
}
