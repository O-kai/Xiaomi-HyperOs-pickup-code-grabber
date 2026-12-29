package io.github.okaidev.pickupcode;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Notification selection uses record identities; completing a parcel cannot select a later one. */
final class NotificationSelection {
    private static final String KEY_MANUAL = "manual";
    private static final String KEY_IDS = "ids";

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("pickup_notification", Context.MODE_PRIVATE);
    }
    static boolean manual(Context context) { return prefs(context).getBoolean(KEY_MANUAL, false); }
    static Set<String> ids(Context context) {
        return new HashSet<>(prefs(context).getStringSet(KEY_IDS, java.util.Collections.emptySet()));
    }
    static synchronized void save(Context context, Set<String> ids) {
        prefs(context).edit().putBoolean(KEY_MANUAL, true).putStringSet(KEY_IDS, new HashSet<>(ids)).apply();
    }
    static synchronized void automatic(Context context) {
        // This preference file also stores privacy_keep_raw. Only reset the
        // notification selection state when returning to automatic mode.
        prefs(context).edit().remove(KEY_MANUAL).remove(KEY_IDS).apply();
    }
    /** Manual choices apply to existing parcels; later arrivals always join the reminder. */
    static synchronized void includeNew(Context context, java.util.Collection<Long> newIds) {
        if (!manual(context) || newIds.isEmpty()) return;
        Set<String> selected = ids(context);
        for (long id : newIds) selected.add(Long.toString(id));
        save(context, selected);
    }
    static List<PickupRecord> filter(Context context, List<PickupRecord> pending) {
        boolean manual = manual(context);
        Set<String> ids = ids(context);
        List<PickupRecord> result = new ArrayList<>();
        for (PickupRecord record : pending) {
            if (record.isPending() && record.isTest == 0
                    && (!manual || ids.contains(Long.toString(record.id)))) result.add(record);
        }
        return result;
    }
}
