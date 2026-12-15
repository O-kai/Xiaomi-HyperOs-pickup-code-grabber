package io.github.okaidev.pickupcode;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 联网策略总开关（v4.4.0：默认关闭，用户显式打开才允许联网）。
 *
 * 核心原则：网络只是增益，不是依赖——
 *  - 规则引擎内置编译默认规则 + APK assets 内置档案 + 本地缓存三级回退，
 *    断网时引擎照常全功能运行；
 *  - 「允许联网检查」开关（默认关）控制全部联网行为：
 *      1) 软件版本检查（3 天一次）
 *      2) 规则集热更新（3 天一次 + 手动检查 / 强制覆盖）
 *  - 关闭 = 不访问网络：自动检查停止，手动检查/规则检查也改为引导去夸克网盘；
 *    核心功能（提取/写入/通知/体检）完全不受影响。
 *
 * v4.4.0 升级行为：老用户升级后一次性重置为关（KEY_OFF_RESET_DONE 标记），
 * 之后用户自己打开过的状态不再被覆盖。
 */
public class NetPolicy {

    private static final String PREFS = "dedup";
    private static final String KEY_AUTO_NET = "auto_net_allowed";
    private static final String KEY_OFF_RESET_DONE = "net_off_reset_v440";

    /** 是否允许联网（默认 false；老用户升级首次读取时统一重置为 false 一次） */
    public static boolean autoNetAllowed(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_OFF_RESET_DONE, false)) {
            // 4.4.0 升级迁移：不论此前是否开过，统一重置为关
            sp.edit().putBoolean(KEY_AUTO_NET, false)
                    .putBoolean(KEY_OFF_RESET_DONE, true).apply();
            return false;
        }
        return sp.getBoolean(KEY_AUTO_NET, false);
    }

    /** 设置联网开关（用户主动切换） */
    public static void setAutoNetAllowed(Context ctx, boolean allowed) {
        if (ctx == null) return;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_NET, allowed)
                .putBoolean(KEY_OFF_RESET_DONE, true).apply();
    }

    /** 当前是否处于离线模式（供 UI 展示） */
    public static boolean isOfflineMode(Context ctx) {
        return !autoNetAllowed(ctx);
    }
}
