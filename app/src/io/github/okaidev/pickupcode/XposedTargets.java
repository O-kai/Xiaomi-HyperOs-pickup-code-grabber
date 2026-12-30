package io.github.okaidev.pickupcode;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 静态作用域（{@code staticScope=true}）下模块允许注入的目标包单一事实源。
 *
 * <p>为什么需要：{@code scope.list} 是 LSPosed 的静态作用域清单，开启静态作用域后
 * 用户不能再手动勾选清单外的应用。如果这里与 {@code scope.list} 不一致，就会出现
 * 「用户看到可选但模块不注入」或「模块支持但用户选不了」的静默失效。
 *
 * <p>维护规则：新增/删除可选应用时，改 {@link #PACKAGES}（或 {@link #LAUNCHERS}）
 * 并同步 {@code app/resources/META-INF/xposed/scope.list}；
 * {@code ScopeListTest} 会强制两者一致（{@code system} 单独表示 system_server），
 * 漏改会单测失败。
 */
final class XposedTargets {

    /** 桌面进程：读取小组件真实矩形（LauncherProbe）。 */
    static final Set<String> LAUNCHERS = Set.of(
            "com.meizu.flyme.launcher",
            "com.miui.home",
            "com.hihonor.home",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher",
            "com.coloros.launcher",
            "com.oppo.launcher",
            "com.bbk.launcher2",
            "com.sec.android.app.launcher");

    /** 模块实际会安装 Hook 的全部目标包（不含 system_server 的 "system"）。 */
    static final Set<String> PACKAGES = build();

    private XposedTargets() {
    }

    static Set<String> packages() {
        return PACKAGES;
    }

    private static Set<String> build() {
        // 故意写字面量而不引用各常量类：XposedTargets 要保持纯 Java，
        // 避免被离线规则回归的 -sourcepath 隐式编译时拖入 Android/Xposed 依赖。
        // 与代码常量的一致性由 ScopeListTest 断言（常量在测试里内联比较）。
        Set<String> out = new LinkedHashSet<>(LAUNCHERS);
        out.add("com.xiaomi.subscreencenter");
        out.add("com.cainiao.wireless");
        out.add("com.xunmeng.pinduoduo");
        out.add("com.android.mms");
        out.add("com.oplus.mms");
        out.add("com.hihonor.mms");
        out.add("com.android.phone");
        out.add("com.android.providers.telephony");
        out.add("com.miui.notes");
        out.add("com.meizu.mms");
        out.add("com.meizu.flyme.mms");
        out.add("com.meizu.phone");
        return Collections.unmodifiableSet(out);
    }
}
