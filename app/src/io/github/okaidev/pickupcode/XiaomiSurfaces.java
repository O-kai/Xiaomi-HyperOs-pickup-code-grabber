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
    private static final String KEY_ENABLED = "xiaomi_surfaces_enabled";

    private XiaomiSurfaces() { }

    /** 超级岛与背屏默认关闭：关闭时通知走 4.4.0 的按取件码分条逻辑。 */
    static boolean isEnabled(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_ENABLED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    static void setEnabled(Context ctx, boolean on) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_ENABLED, on).apply();
            if (!on) {
                android.app.NotificationManager nm =
                        ctx.getSystemService(android.app.NotificationManager.class);
                if (nm != null) {
                    nm.cancel(Notifier.PICKUP_ID);
                    nm.cancel(Notifier.LEGACY_REAR_ID);
                }
            }
        } catch (Throwable ignored) { }
    }

    /** 开关打开且系统确有对应能力时，才启用聚合通知 / 岛 / 背屏链路。 */
    static boolean active(Context ctx) {
        return isEnabled(ctx) && (HyperIsland.protocol(ctx) >= 2 || RearScreen.available(ctx));
    }

    static void prompt(Activity activity) {
        boolean supported = HyperIsland.protocol(activity) >= 2;
        String status = supported
                ? "已检测到焦点通知协议；实际展示还取决于通知权限、超级岛开关与系统鉴权。"
                : "当前系统未报告焦点通知能力，将使用普通取件通知。";
        String help = (isEnabled(activity)
                ? "当前已开启（测试功能）：通知合并为一条聚合提醒，并附带超级岛 / 背屏参数。"
                : "当前已关闭：按取件码分条通知；打开右侧开关后才使用聚合通知与超级岛 / 背屏。")
                + "\n\n" + status + "\n\n"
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
