package io.github.okaidev.pickupcode;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;
import androidx.room.PrimaryKey;

/** Every merged channel event follows its parcel's completion state. No message text is stored. */
@Entity(tableName = "pickup_events",
        foreignKeys = @ForeignKey(entity = PickupRecord.class,
                parentColumns = "id", childColumns = "record_id",
                onDelete = ForeignKey.CASCADE),
        indices = @Index("record_id"))
public class PickupEvent {
    @PrimaryKey @NonNull
    @ColumnInfo(name = "event_hash")
    public String eventHash = "";

    @ColumnInfo(name = "record_id")
    public long recordId;

    public PickupEvent(@NonNull String eventHash, long recordId) {
        this.eventHash = eventHash;
        this.recordId = recordId;
    }
}
