package io.github.okaidev.pickupcode;

/**
 * 「要不要提示重启」的判定（纯逻辑，可离线单测）。
 *
 * <p>判断依据只有一条：**当前这个版本本身改没改系统进程代码**。
 * 改了 → 装完必须重启才生效 → 提示；没改 → 不提示。
 *
 * <p><b>发版时只回答一个问题</b>：这一版改没改「系统进程代码」？
 * <ul>
 *   <li>改了（XposedEntry / NotiHook / 短信 Provider 相关）→ {@code NEEDS_REBOOT = true}</li>
 *   <li>只改 UI / 规则 / 文档 → {@code NEEDS_REBOOT = false}</li>
 * </ul>
 *
 * <p>抽成独立类是为了能离线测：这条判断错了，用户要么白重启（烦），
 * 要么漏重启（新功能不生效，以为坏了）。
 *
 * <p>详见 {@code docs/REBOOT-NOTICE.md}。
 */
public final class RebootNotice {

    private RebootNotice() {
    }

    /**
     * 本版是否改了系统进程代码、必须重启才生效。
     *
     * <p>4.3.0 改了 SmsProvider 的 Hook（去掉 bulkInsert，跑在短信进程）→ true。
     * 4.3.1 原本只改小组件引导（UI 层）→ false；
     * 后来合入魅族轮的通知钩子自检，{@code NotiHook} 在 system_server 里跑，
     * 又变回 true——不重启的话自检永远等不到回执，体检会一直说「没找到注入凭证」。
     */
    public static final boolean NEEDS_REBOOT = true;

    /**
     * 这次启动要不要提示重启。
     *
     * @param seenCode 上一次运行记录的版本码；0 表示没记过
     *                 （首次安装，或从没写过这个键的旧版本升上来）
     */
    public static boolean shouldNotify(int seenCode) {
        // 首次安装一律提示：LSPosed 只在进程启动时注入，不重启什么都抓不到。
        if (seenCode == 0) return true;
        // 之后只看「这一版改没改 hook」——简单直接，不追溯从哪升上来。
        return NEEDS_REBOOT;
    }
}
