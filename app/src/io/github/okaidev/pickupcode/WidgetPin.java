package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import java.util.Locale;

/**
 * 桌面小组件的添加 / 重新添加入口（v4.2.1 重写）。
 *
 * <p><b>为什么需要「重新添加」</b>：真机结论（K90 Pro Max / HyperOS）——
 * App 更新后，桌面<b>不会重建</b>已有小组件的视图树，新的 initialLayout 不生效，
 * 表现为「行距被压扁、标题不见」这类明显错乱。系统层面没有让 App 主动重建的 API，
 * 唯一的办法是移除旧的、重新添加一次。
 *
 * <p><b>为什么入口要自己造</b>：HyperOS 长按图标里那条「添加小部件」是桌面自己加的，
 * 只对它服务端清单里的合作应用显示（飞书 / Spotify 那种），标准 AppWidget 的
 * 第三方应用不会出现，也没有任何 manifest 字段能让它出现。所以本模块走两条自己的路：
 * <ul>
 *   <li>静态快捷方式 {@code res/xml/shortcuts.xml}：长按图标就能看到「添加小部件」；</li>
 *   <li>{@link AppWidgetManager#requestPinAppWidget} + 固定结果回调：点一下请求系统落到桌面。</li>
 * </ul>
 *
 * <p><b>HyperOS 的坑</b>：{@code requestPinAppWidget} 会返回 true，但桌面的
 * AddItemActivity 30ms 内自己结束 —— 不弹确认框、也不创建实例，等于被静默吞掉。
 * 所以这里带一个 {@code successCallback}：2.5 秒内收不到「已固定」回调就认为失败，
 * 退回「打开小部件列表 / 看手动步骤」。
 *
 * <p><b>ColorOS 16</b>：第三方 AppWidget 不在「卡片中心」首屏，也不被卡片搜索收录，
 * 而是在「卡片 → 全部卡片 → 最底部 → 插件」二级页。ColorOS 上 requestPinAppWidget
 * 也可能没有确认框，因此 {@link #showGuide} 为 ColorOS 单独写手动步骤。
 */
public final class WidgetPin {

    private static final String TAG = "PICKUPDEBUG";

    /** 长按图标那条快捷方式带过来的 action */
    public static final String ACTION_ADD_WIDGET = "io.github.okaidev.pickupcode.action.ADD_WIDGET";

    /** 小组件设置页的参数：进来后立刻发起一次「放到桌面」请求 */
    public static final String EXTRA_AUTO_PIN = "auto_pin";

    /**
     * MIUI 的「应用权限」页。
     *
     * <p>真机实测：`am start -a miui.intent.action.APP_PERM_EDITOR --es extra_pkgname <pkg>`
     * 直达「取件码助手」的权限列表 →「其他权限」→「设置相关」里就有「桌面快捷方式」。
     * 比让用户自己从设置里翻快得多。
     */
    private static final String ACTION_MIUI_PERM_EDITOR = "miui.intent.action.APP_PERM_EDITOR";

    /**
     * 请求发出去之后，等「系统是否接管」的观察窗口。
     *
     * <p>2026-11-18 真机实测（K90 Pro Max / HyperOS）：
     * <ul>
     *   <li>有「桌面快捷方式」权限：{@code requestPinAppWidget} 6ms 返回，
     *       <b>100ms 后本页就已经失焦</b>（系统把桌面和确认框推到了前台）；</li>
     *   <li>没权限：同样的调用 9ms 返回，之后焦点一直不变，组件数也不变。</li>
     * </ul>
     * 所以这个窗口只是「给系统一个抢焦点的机会」：400ms（实测 100ms 的 4 倍），
     * 命中任一成功信号立刻收手，不弹任何东西。
     *
     * <p>为什么不能「先查权限再决定」：MIUI 的「桌面快捷方式」是自家权限
     * （真机确认它是 {@code MIUIOP(10017)}，既不是标准 runtime 权限、
     * 也不在 AppOps 的公开操作表里），第三方 App 没有任何公开接口能读到它。
     * 系统只把这个状态暴露在「行为」上：给不给弹确认框。
     */
    private static final int PIN_POLL_MS = 100;
    private static final int PIN_POLLS = 4;
    /** ColorOS 的系统确认框比 HyperOS 慢，窗口放宽到 1.5s（15 × 100ms）。 */
    private static final int COLOROS_PIN_POLLS = 15;

    /**
     * 桌面可能的小部件列表页（尽力而为：命中就用，没命中就退回文字步骤）。
     *
     * <p>HyperOS 没有公开这个入口，组件名随版本变。这里只做「碰巧存在就省一步」，
     * 不存在也不会出错 —— 真正的可靠路径永远是「双指捏合 → 添加小部件」。
     */
    private static final String[][] LAUNCHER_WIDGET_PAGES = {
            {"com.miui.home", "com.miui.home.launcher.widget.WidgetsActivity"},
            {"com.miui.home", "com.miui.home.launcher.widgets.WidgetsActivity"},
    };

    /** 系统回调置 true：说明组件真的落到桌面了 */
    private static volatile boolean pinned;
    /** 每次请求递增，用来判断回调是不是这一次的 */
    private static volatile long requestSeq;
    /**
     * 「刚从权限页回来就自动再试一次」的标记。
     *
     * <p>置位的唯一时机是引导弹窗把用户送去「桌面快捷方式」页；
     * 由 {@code WidgetSettingsActivity.onResume} 取走（取一次就清）。
     * 不加这个的话，用户授权回来还得自己再点一遍按钮。
     */
    private static volatile boolean retryAfterPermission;

    private WidgetPin() {
    }

    // ==================== 对外 ====================

    /**
     * 一键添加：先请求系统直接落到桌面，失败再给可执行的退路。
     *
     * <p>由「添加到桌面」按钮和长按图标那条快捷方式调用。
     */
    public static void quickPin(Activity a) {
        quickPin(a, null, null);
    }

    /**
     * @param whenDone    有结果之后要做的事（成功，或引导已经处理完）。
     *                    设置页传 null；长按图标的透明中转页传 {@code finish}。
     * @param onNeedGuide 非 null 时：判定「系统没响应」**不在这里弹引导**，
     *                    而是回调给调用方。
     *                    透明页必须走这条 —— 那个页面没有自己的界面，
     *                    在它上面弹 Dialog 会出现「点不动、也不会自己消失」的僵尸窗口
     *                    （真机实测：输入焦点为空，按钮收不到点击）。
     *                    由调用方跳到正常页面再弹。
     */
    public static void quickPin(Activity a, Runnable whenDone, Runnable onNeedGuide) {
        quickPin(a, PickupWidgetProvider.class, whenDone, onNeedGuide);
    }

    /** 按指定 Provider 发起「添加到桌面」请求（桌面标准组件 / 负一屏 MIUI 组件）。 */
    public static void quickPin(Activity a, Class<? extends android.appwidget.AppWidgetProvider> providerClass,
                                Runnable whenDone, Runnable onNeedGuide) {
        if (a == null) return;
        AppWidgetManager mgr = AppWidgetManager.getInstance(a);
        ComponentName provider = new ComponentName(a, providerClass);

        if (!mgr.isRequestPinAppWidgetSupported()) {
            // 明确不支持（个别 ROM / 桌面），别装作成功
            if (!openWidgetPicker(a)) fail(a, "这个系统不支持一键添加", whenDone, onNeedGuide);
            else if (whenDone != null) whenDone.run();
            return;
        }

        final long seq = ++requestSeq;
        pinned = false;
        Log.i(TAG, "PIN enter from " + a.getClass().getSimpleName() + " provider="
                + providerClass.getSimpleName() + " widgets=" + countWidgets(a, providerClass));
        final int before = countWidgets(a, providerClass);
        try {
            Intent cb = new Intent(a, WidgetPinReceiver.class)
                    .setAction(WidgetPinReceiver.ACTION_PINNED);
            PendingIntent pi = PendingIntent.getBroadcast(a, 1001, cb,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            mgr.requestPinAppWidget(provider, null, pi);
            Log.i(TAG, "PIN requested");
        } catch (Throwable t) {
            Log.w(TAG, "PIN request failed: " + t);
            fail(a, "发起添加请求失败", whenDone, onNeedGuide);
            return;
        }

        Toast.makeText(a, "正在请求系统放到桌面…", Toast.LENGTH_SHORT).show();
        watchPin(a, seq, providerClass, before, 0, whenDone, onNeedGuide);
    }

    /**
     * 盯着这次请求的结果（v4.2.1）。
     *
     * <p>三种「成功/正在成功」的信号，命中任一条就闭嘴、不再打扰用户：
     * <ol>
     *   <li>收到系统「已固定」回调；</li>
     *   <li>桌面上真的多了一个本 App 的组件（部分 ROM 不回回调，但组件确实加上了）；</li>
     *   <li>本页失去焦点 —— 说明系统界面（确认框 / 桌面）已经接管，用户在操作了。</li>
     * </ol>
     * 只有「等待窗口内一直握着焦点、一个组件也没多出来」才判定为被系统吞掉，
     * 这时才弹「去打开桌面快捷方式」的引导。
     *
     * <p>等待窗口：{@link #PIN_POLLS} × {@link #PIN_POLL_MS}（400ms）；
     * ColorOS 的系统确认框更慢，单独放宽到 15 次（1.5s）。
     */
    private static void watchPin(Activity a, long seq,
                                 Class<? extends android.appwidget.AppWidgetProvider> providerClass,
                                 int before, int step,
                                 Runnable whenDone, Runnable onNeedGuide) {
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            Log.i(TAG, "PIN watch step=" + step + " focus=" + a.hasWindowFocus()
                    + " widgets=" + countWidgets(a, providerClass) + " finishing=" + a.isFinishing());
            if (pinned || seq != requestSeq) {               // 已经加上了 / 又发起了新请求
                done(whenDone);
                return;
            }
            if (a.isFinishing() || a.isDestroyed()) {
                done(whenDone);
                return;
            }
            if (countWidgets(a, providerClass) > before) {    // 桌面上真的多了一个
                done(whenDone);
                return;
            }
            if (!a.hasWindowFocus()) {                       // 系统界面接管了，别插嘴
                done(whenDone);
                return;
            }
            // ColorOS 的系统确认框比 HyperOS 慢，给它 1.5 秒；仍无响应再走手动引导。
            // isColorOs() 内部有缓存，递归里反复调用不会重复反射。
            int pollLimit = isColorOs() ? COLOROS_PIN_POLLS : PIN_POLLS;
            if (step < pollLimit) {
                watchPin(a, seq, providerClass, before, step + 1, whenDone, onNeedGuide);
                return;
            }
            // 等待窗口内既没新增组件、本页又一直握着焦点 → 系统把请求吞了
            if (openWidgetPicker(a)) {
                done(whenDone);
                return;
            }
            fail(a, "系统没有响应这次添加", whenDone, onNeedGuide);
        }, PIN_POLL_MS);
    }

    /** 判定失败：能给调用方处理就交给它，否则就地弹引导 */
    private static void fail(Activity a, String reason, Runnable whenDone, Runnable onNeedGuide) {
        if (onNeedGuide != null) {
            onNeedGuide.run();
            return;
        }
        showGuide(a, reason, whenDone);
    }

    /** 供正常页面（小组件设置页）主动弹一次引导用 */
    static void showGuideFor(Activity a) {
        showGuide(a, null, null);
    }

    private static void done(Runnable whenDone) {
        if (whenDone != null) whenDone.run();
    }

    /** 本 App 当前有几个组件实例（用来判断「这次到底加上没有」） */
    private static int countWidgets(android.content.Context ctx,
                                    Class<? extends android.appwidget.AppWidgetProvider> providerClass) {
        try {
            return AppWidgetManager.getInstance(ctx).getAppWidgetIds(
                    new ComponentName(ctx, providerClass)).length;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 系统回调：组件已经落到桌面 */
    public static void onPinned(android.content.Context ctx) {
        pinned = true;
        try {
            PickupWidgetProvider.refreshAsync(ctx);
        } catch (Throwable ignored) { }
        Toast.makeText(ctx, "已添加到桌面", Toast.LENGTH_SHORT).show();
    }

    // ==================== 内部 ====================

    /**
     * 是否 ColorOS（OPPO / OnePlus / realme）。
     *
     * <p>ColorOS 16 的第三方 AppWidget 不在「卡片中心」首屏，也不被卡片搜索收录；
     * 它藏在「卡片 → 全部卡片 → 最底部 → 插件」二级页里。这个入口和 HyperOS
     * 完全不同，所以引导必须分开写。
     *
     * <p>判定结果与机型绑定、运行期不会变，缓存一次即可——
     * {@link #watchPin} 的递归里会频繁调用，没必要每次反射读系统属性。
     */
    private static boolean isColorOs() {
        int cached = colorOsCache;
        if (cached < 0) {
            cached = detectColorOs() ? 1 : 0;
            colorOsCache = cached;
        }
        return cached == 1;
    }

    /** 未判定 = -1；判定结果只可能是 0 / 1 */
    private static volatile int colorOsCache = -1;

    private static boolean detectColorOs() {
        try {
            String brand = (Build.BRAND + " " + Build.MANUFACTURER).toLowerCase(Locale.ROOT);
            if (brand.contains("oppo") || brand.contains("oneplus") || brand.contains("realme")) {
                return true;
            }
            String rom = systemProperty("ro.build.version.opporom");
            if (rom == null || rom.isEmpty()) {
                rom = systemProperty("ro.build.version.oplusrom");
            }
            return rom != null && !rom.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    private static String systemProperty(String key) {
        try {
            Class<?> clazz = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method get = clazz.getMethod("get", String.class);
            Object value = get.invoke(null, key);
            return value instanceof String ? (String) value : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void launchHome(Activity a) {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(home);
        } catch (Throwable t) {
            a.moveTaskToBack(true);
        }
    }

    /**
     * 试着打开桌面的「小部件列表」页。
     *
     * @return true = 已经打开了；false = 这个 ROM 上没有已知入口
     */
    private static boolean openWidgetPicker(Activity a) {
        for (String[] page : LAUNCHER_WIDGET_PAGES) {
            try {
                Intent it = new Intent();
                it.setComponent(new ComponentName(page[0], page[1]));
                if (it.resolveActivity(a.getPackageManager()) == null) continue;
                a.startActivity(it);
                return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    private static boolean hasWidgetPicker(Activity a) {
        for (String[] page : LAUNCHER_WIDGET_PAGES) {
            try {
                Intent it = new Intent();
                it.setComponent(new ComponentName(page[0], page[1]));
                if (it.resolveActivity(a.getPackageManager()) != null) return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    /**
     * 桌面路径按 HyperOS 实测写。负一屏是否接受标准组件由系统决定。
     *
     * <p>「桌面快捷方式」是这一整套里最关键的一道开关：真机实测，关着时
     * requestPinAppWidget 会返回 true 却什么都不发生（桌面 AddItemActivity
     * 立刻自己结束）。打开后同样的调用会正常弹出系统确认框。
     */
    private static void showGuide(Activity a, String reason, Runnable onDismiss) {
        UiKit.Palette p = UiKit.palette(a);
        String prefix = reason == null ? "" : reason + "。\n\n";
        boolean colorOs = isColorOs();
        String steps;
        if (colorOs) {
            // ColorOS 16 实测：卡片中心首屏和搜索都找不到第三方 AppWidget，
            // 必须进「全部卡片 → 最底部 → 插件」二级页。
            // 末尾加一句兜底：ColorOS 12~15 的入口未必一样（只在 16 上验证过），
            // realme UI 也是独立定制，给一个「找不到就长按桌面」的退路。
            steps = prefix
                    + "ColorOS 手动添加步骤：\n"
                    + "第 1 步：回到桌面，双指捏合（或长按空白处）\n"
                    + "第 2 步：点底部「卡片」→ 选「全部卡片」\n"
                    + "第 3 步：一直拉到列表最底部，点「插件」\n"
                    + "第 4 步：找到「取件码助手 · 4×2」，点一下或长按拖到桌面\n\n"
                    + "不要在卡片中心搜索“取件码”：它只索引系统卡片，\n"
                    + "第三方组件只在「插件」页。\n\n"
                    + "如果底部没有「卡片」：长按桌面空白处 →「小部件」，\n"
                    + "在不同 ColorOS 版本上入口可能略有差异。";
        } else {
            steps = prefix
                    + "手动添加步骤：\n"
                    + "第 1 步：点下面的按钮直达权限页 →「其他权限」→「桌面快捷方式」→ 打开\n"
                    + "　　　　（HyperOS 默认关闭；关着时系统会静默丢弃添加请求）\n"
                    + "第 2 步：回到桌面，双指捏合 →「添加小部件」\n"
                    + "第 3 步：搜索「安卓小部件」，找到「取件码助手」，长按拖到桌面。\n\n"
                    + "想放到负一屏，可从负一屏右上角「+」查找「安卓小部件」。"
                    + "若系统只允许添加到桌面，建议放在桌面第 1 页。";
        }

        if (colorOs) {
            // 主按钮 autoDismiss=false：用户切到桌面后还能划回来对着步骤操作，
            // 不会「点一下就没了、只能凭记忆」。
            android.app.Dialog dlg = UiKit.dialog(a, p, R.drawable.ic_grid, "添加到桌面", steps, null,
                    new UiKit.Action("回到桌面", true, false, () -> launchHome(a)),
                    UiKit.ghost("知道了", null));
            if (onDismiss != null) dlg.setOnDismissListener(x -> onDismiss.run());
            return;
        }

        boolean perm = canOpenPermissionEditor(a);
        boolean picker = !perm && hasWidgetPicker(a);
        String primaryLabel = perm ? "去打开「桌面快捷方式」"
                : (picker ? "打开小部件列表" : "立即重试");
        android.app.Dialog dlg = UiKit.dialog(a, p, R.drawable.ic_grid, "添加到桌面", steps, null,
                UiKit.primary(primaryLabel, () -> {
                    if (perm) {
                        if (!openPermissionEditor(a)) openAppDetails(a);
                    } else if (!openWidgetPicker(a)) {
                        quickPin(a);
                    }
                }),
                UiKit.ghost("知道了", null));
        if (onDismiss != null) dlg.setOnDismissListener(x -> onDismiss.run());
    }

    /**
     * 打开 MIUI 的「应用权限」页（真机实测可直达本 App 的权限列表）。
     *
     * @return true = 已跳转
     */
    private static boolean openPermissionEditor(Activity a) {
        try {
            Intent it = new Intent(ACTION_MIUI_PERM_EDITOR)
                    .putExtra("extra_pkgname", a.getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (it.resolveActivity(a.getPackageManager()) == null) return false;
            a.startActivity(it);
            retryAfterPermission = true;   // 用户回来时自动再试一次
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 取走「授权回来要自动重试」的标记（取一次即清） */
    public static boolean consumePermissionRetry() {
        boolean r = retryAfterPermission;
        retryAfterPermission = false;
        return r;
    }

    private static boolean canOpenPermissionEditor(Activity a) {
        try {
            Intent it = new Intent(ACTION_MIUI_PERM_EDITOR);
            return it.resolveActivity(a.getPackageManager()) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 兜底：系统「应用信息」页（任何 ROM 都有） */
    private static boolean openAppDetails(Activity a) {
        try {
            Intent it = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + a.getPackageName()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(it);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
