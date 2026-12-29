package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.widget.TextView;
import android.widget.Toast;

/** Setup help for the system-rendered island and rear-screen notification. */
final class XiaomiSurfaces {
    private static final String PREFS = "dedup";
    private static final String KEY_ISLAND = "xiaomi_island_enabled";
    private static final String KEY_REAR = "xiaomi_rear_enabled";

    private XiaomiSurfaces() { }

    private static boolean pref(Context ctx, String key) {
        if (ctx == null) return false;
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(key, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setPref(Context ctx, String key, boolean on) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(key, on).apply();
            // Rebuild the current reminder when a surface is enabled so legacy
            // per-code notifications do not coexist with the aggregate card.
            if (active(ctx)) {
                Notifier.refresh(ctx, true, () -> { });
            } else {
                Notifier.refreshExisting(ctx, () -> { });
            }
        } catch (Throwable ignored) { }
    }

    /** 超级岛开关（默认关，独立于背屏）。 */
    static boolean islandEnabled(Context ctx) { return pref(ctx, KEY_ISLAND); }

    static void setIslandEnabled(Context ctx, boolean on) { setPref(ctx, KEY_ISLAND, on); }

    /** 背屏开关（默认关，独立于超级岛）。 */
    static boolean rearEnabled(Context ctx) { return pref(ctx, KEY_REAR); }

    static void setRearEnabled(Context ctx, boolean on) { setPref(ctx, KEY_REAR, on); }

    /** 两个开关都未生效时撤下聚合通知（1001/1003）；按取件码分条通知不受影响。 */
    private static void cancelSummaryIfInactive(Context ctx) {
        if (active(ctx)) return;
        try {
            android.app.NotificationManager nm =
                    ctx.getSystemService(android.app.NotificationManager.class);
            if (nm != null) {
                nm.cancel(Notifier.PICKUP_ID);
                nm.cancel(Notifier.LEGACY_REAR_ID);
            }
        } catch (Throwable ignored) { }
    }

    /** 任一开关打开且系统确有对应能力时，启用聚合通知 / 岛 / 背屏链路。 */
    static boolean active(Context ctx) {
        boolean island = islandEnabled(ctx) && HyperIsland.protocol(ctx) >= 2;
        boolean rear = rearEnabled(ctx) && RearScreen.available(ctx);
        return island || rear;
    }

    static void prompt(Activity activity) {
        boolean supported = HyperIsland.protocol(activity) >= 2;
        String status = supported
                ? "已检测到焦点通知协议；实际展示还取决于通知权限、超级岛开关与系统鉴权。"
                : "当前系统未报告焦点通知能力，将使用普通取件通知。";
        String help = "超级岛：" + (islandEnabled(activity) ? "已开启" : "已关闭")
                + "　背屏：" + (rearEnabled(activity) ? "已开启" : "已关闭") + "\n\n"
                + "两个开关互相独立、默认都关闭。关闭时通知按取件码分条；"
                + "任意一个开启后，通知会合并为一条聚合提醒来承载超级岛 / 背屏参数。\n"
                + "超级岛开启即生效；背屏还需在下方点「启用背屏」并重启一次。\n\n"
                + status + "\n\n"
                + "收到取件码后，通知显示取件码与待取件数；标记已取后同步更新。"
                + "按系统能力适配 HyperOS 2 / 3 / 4，背屏提供独立大字卡片与操作按钮。"
                + "锁屏公开通知和息屏文案只显示件数。\n\n"
                + "如果普通通知正常但没有上岛：\n"
                + "先在系统通知设置中允许本应用通知，并打开可用的焦点通知 / 超级岛选项。\n\n"
                + "已使用 HyperCeiler 的设备，还可检查：\n"
                + "• 系统界面 → 控制中心 → 移除焦点通知白名单，再在「配置焦点通知列表」中选择「取件码助手」。\n"
                + "• 小米服务框架 → 解锁焦点通知白名单签名验证。\n"
                + "这两项分别处理展示白名单与鉴权；修改后按 HyperCeiler 提示重启作用域。"
                + "不同版本的入口可能有变化。\n\n"
                + "17 Pro / Pro Max 背屏还需单独开启本应用的背屏通知。"
                + "本应用自带背屏卡片，息屏仅显示待取件数。"
                + "「启用背屏」需要 root，只修改本应用的背屏开关；首次开启后请重启手机加载配置。";
        UiKit.Palette palette = UiKit.palette(activity);
        TextView body = UiKit.text(activity, help, 13.5f, UiKit.INK2);
        body.setLineSpacing(UiKit.dp(activity, 4), 1f);
        UiKit.dialog(activity, palette, R.drawable.ic_bell, "超级岛与背屏", null, body, 50,
                UiKit.primary("通知设置", () -> openNotificationSettings(activity)),
                RearScreen.available(activity)
                        ? UiKit.ghost("启用背屏", () -> enableRearScreen(activity))
                        : UiKit.ghost("HyperCeiler 项目", () -> openHyperCeiler(activity)));
    }

    private static void enableRearScreen(Activity activity) {
        Toast.makeText(activity, "正在通过 root 开启本应用背屏通知", Toast.LENGTH_SHORT).show();
        android.content.Context context = activity.getApplicationContext();
        new Thread(() -> {
            boolean ok = RearScreenSettings.enable(context);
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                Toast.makeText(activity, ok
                        ? "背屏开关已开启；首次开启后请重启手机加载配置"
                        : "未能开启，请检查 root 授权与系统背屏支持", Toast.LENGTH_LONG).show();
            });
        }, "pickup-rear-settings").start();
    }

    private static void openNotificationSettings(Activity activity) {
        try {
            activity.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName()));
        } catch (RuntimeException ignored) {
            Toast.makeText(activity, "请在系统设置中打开本应用的通知设置", Toast.LENGTH_LONG).show();
        }
    }

    private static void openHyperCeiler(Activity activity) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://github.com/ReChronoRain/HyperCeiler")));
        } catch (RuntimeException ignored) {
            Toast.makeText(activity, "请用浏览器查看 HyperCeiler 项目", Toast.LENGTH_LONG).show();
        }
    }
}
