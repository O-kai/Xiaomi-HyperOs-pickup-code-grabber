package io.github.okaidev.pickupcode;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restore the shared notification silently after boot or an update. */
public final class RearReminderReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action) && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        if (!RearScreen.available(context)) return;
        PendingResult pending = goAsync();
        Notifier.refresh(context.getApplicationContext(), true, () -> {
            if (pending != null) pending.finish();
        });
    }
}
