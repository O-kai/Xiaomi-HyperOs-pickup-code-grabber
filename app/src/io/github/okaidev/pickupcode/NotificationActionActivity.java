package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/**
 * 通知动作的受控入口（4.0 Stage 0）。
 *
 * 旧实现把 "copy" / "done" 两个 extra 直接交给 exported 的 LauncherActivity：
 * 任意 App 都能 startActivity 并传 done=<code>，触发 root SQL 把用户待办标记完成。
 *
 * 现在：
 *  - 本 Activity exported=false，只能由本 App 的 PendingIntent 启动；
 *  - copy：前台剪贴板 + 打开目标待办 App；
 *  - done：保留旧通知 PendingIntent 的兼容入口；新通知通过
 *    {@link NotificationDoneReceiver} 直接在后台标记，不启动页面；
 *  - LauncherActivity 不再读取这两个 extra。
 */
public class NotificationActionActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = getIntent();
        if (intent == null) {
            finish();
            return;
        }
        String copy = intent.getStringExtra("copy");
        if (copy != null && !copy.trim().isEmpty()) {
            handleCopy(copy.trim());
            return;
        }
        String done = intent.getStringExtra("done");
        if (done != null && !done.trim().isEmpty()) {
            handleDone(done.trim());
            return;
        }
        finish();
    }

    private void handleCopy(String codes) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("pickupcode", codes));
            Toast.makeText(this, "已复制取件码：" + codes, Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
        openTarget();
        finish();
    }

    private void handleDone(String code) {
        boolean valid = code.length() <= 20
                && code.length() >= 3
                && code.matches("[A-Za-z0-9-]+");
        if (!valid) {
            Toast.makeText(this, "无效的取件码", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        PickupActions.markDoneByCode(this, code, (localChanged, backendRc) -> {
            if (localChanged > 0 || backendRc == 0) {
                Notifier.cancelPerCode(getApplicationContext(), code);
            }
            String msg;
            if (localChanged <= 0 && backendRc != 0) {
                msg = "标记失败";
            } else if (backendRc == 0 || NotesBackend.todoTargets(this).isEmpty()) {
                msg = "已标记已取件：" + code;
            } else {
                msg = "已在本机标记，系统待办同步失败";
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            if (backendRc == 0) {
                openTarget();
            }
            finish();
        });
    }

    private void openTarget() {
        try {
            Intent notes = getPackageManager().getLaunchIntentForPackage(NotesBackend.targetPkg(this));
            if (notes == null || NotesBackend.localSelected(this)) {
                startActivity(new Intent(this, PickupListActivity.class));
            } else {
                notes.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(notes);
            }
        } catch (Throwable ignored) {
        }
    }
}
