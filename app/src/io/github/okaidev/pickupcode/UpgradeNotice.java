package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 首页「建议重启一次」提示卡（P2-5 拆分：从 LauncherActivity 独立出来）。
 * 判定逻辑见 docs/REBOOT-NOTICE.md；仅影响首页提示，不改变 Hook 行为。
 */
final class UpgradeNotice {

    private static final String PREFS = "dedup";
    private static final String KEY_SEEN_VERSION_CODE = "seen_version_code";
    private static final String KEY_SEEN_VERSION_NAME = "seen_version_name";
    private static final String KEY_REBOOT_DISMISSED = "reboot_notice_dismissed";

    private UpgradeNotice() { }

    private static boolean systemHookFresh(long lastUpdateTime) {
        if (lastUpdateTime <= 0) return false;
        try {
            long uptime = android.os.SystemClock.elapsedRealtime();
            long bootWallClock = System.currentTimeMillis() - uptime;
            return bootWallClock > lastUpdateTime + 5_000L;
        } catch (Throwable t) {
            return false;
        }
    }

    static void maybeAdd(Activity a, LinearLayout box, UiKit.Palette P) {
        final int cur = AppVersion.code(a);
        if (cur <= 0) return;
        final String curName = AppVersion.dotted(a);

        SharedPreferences sp = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final int seen = sp.getInt(KEY_SEEN_VERSION_CODE, 0);
        final String seenName = sp.getString(KEY_SEEN_VERSION_NAME, "");

        boolean upgraded = false;
        long lastUpdateTime = 0L;
        try {
            PackageInfo pi = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
            upgraded = pi.lastUpdateTime - pi.firstInstallTime > 60_000L;
            lastUpdateTime = pi.lastUpdateTime;
        } catch (Throwable ignored) { }
        if (systemHookFresh(lastUpdateTime)) {
            sp.edit().putInt(KEY_SEEN_VERSION_CODE, cur)
                    .putString(KEY_SEEN_VERSION_NAME, curName)
                    .putInt(KEY_REBOOT_DISMISSED, 0).apply();
            return;
        }
        final boolean needReboot = RebootNotice.shouldNotify(seen);
        if (!needReboot) {
            sp.edit().putInt(KEY_SEEN_VERSION_CODE, cur)
                    .putString(KEY_SEEN_VERSION_NAME, curName).apply();
            return;
        }
        final boolean firstInstall = seen == 0 && !upgraded;

        final String head;
        if (seen != 0 && seenName != null && !seenName.isEmpty()) {
            head = "V" + seenName + " → V" + curName;
        } else {
            head = (upgraded ? "已更新到 V" : "已安装 V") + curName;
        }

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(UiKit.bg(P.chipBg, a, 14));
        card.setPadding(UiKit.dp(a, 14), UiKit.dp(a, 11), UiKit.dp(a, 8), UiKit.dp(a, 11));

        ImageView ic = UiKit.icon(a, R.drawable.ic_refresh, 18, P.accentInk);
        card.addView(ic);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.setMargins(UiKit.dp(a, 10), 0, UiKit.dp(a, 6), 0);

        TextView t = UiKit.text(a, head + " · 建议重启一次", 13f, P.accentInk);
        t.setTypeface(null, Typeface.BOLD);
        col.addView(t);

        TextView sub = UiKit.text(a,
                firstInstall
                        ? "LSPosed 要在重启后才会注入本模块；首次使用请先勾选作用域，"
                        + "尤其带「推荐应用」标记的「系统框架」那项"
                        : "短信和通知的识别代码要重启才换。没重启时「一键链路测试」能通过，"
                        + "但实际收发可能抓不到。重启后这条自动消失。",
                11.5f, P.label);
        sub.setLineSpacing(UiKit.dp(a, 1), 1f);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, UiKit.dp(a, 3), 0, 0);
        col.addView(sub, slp);
        card.addView(col, clp);

        TextView close = UiKit.text(a, "✕", 13f, P.muteInk);
        close.setGravity(Gravity.CENTER);
        close.setPadding(UiKit.dp(a, 10), UiKit.dp(a, 8), UiKit.dp(a, 10), UiKit.dp(a, 8));
        close.setOnClickListener(v -> {
            sp.edit().putInt(KEY_REBOOT_DISMISSED, cur).apply();
            box.removeView(card);
        });
        card.addView(close);

        box.addView(card, UiKit.cardLp(a, 12));
    }
}
