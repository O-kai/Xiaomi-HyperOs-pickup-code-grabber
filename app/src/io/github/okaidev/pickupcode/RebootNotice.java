package io.github.okaidev.pickupcode;

/**
 * 「要不要提示重启」的判定（纯逻辑，可离线单测）。
 *
 * <p>判断依据：**从上次运行的版本升到当前版本，中间有没有跨过「改了系统进程代码」的版本**。
 *
 * <ul>
 *   <li>跨过（{@code seenCode < HOOK_EPOCH_CODE}）→ 系统进程里跑的还是旧 hook，必须重启才生效 → 提示；</li>
 *   <li>同一 hook 纪元内升级（{@code seenCode >= HOOK_EPOCH_CODE}）→ 只改了 App 内代码 → 不提示；</li>
 *   <li>首次安装 / 没记录过版本（{@code seenCode == 0}）→ 一律提示（LSPosed 只在进程启动注入）。</li>
 * </ul>
 *
 * <p>例：4.4.0(440) 改了 {@code system_server} 里的通知自检与 Flyme 抓取 → 纪元设为 440；
 * 4.4.0.dev(441) 合入 PR #21（libxposed API 102、菜鸟/拼多多 App 内 Hook、背屏宿主 Hook 等）
 * → 纪元置 441；4.5.0(450) 正式发布时纪元置 450，从 440 升上来 {@code shouldNotify(440) == true}，装完提示重启；
 * 同纪元内（seenCode ≥ 450）不提示。
 *
 * <p>所有判断收在独立类里是为了能离线测：这条判断错了，用户要么白重启（烦），
 * 要么漏重启（新功能不生效，以为坏了）。详见 {@code docs/REBOOT-NOTICE.md}。
 */
public final class RebootNotice {

    private RebootNotice() {
    }

    /**
     * 最近一次「改了系统进程代码」的版本码（hook 纪元）。
     *
     * <p>4.4.0(440)：Flyme 抓取、通知钩子自检等 system_server 侧改动。
     * 4.4.0.dev(441)：合入 PR #21——libxposed API 102、菜鸟/拼多多 App 内 Hook、背屏宿主 Hook。
     * 4.5.0(450)：正式发布，纪元置 450；4.5.0.dev(451) 只做 App 内兼容/加固，未改 Hook，纪元保持 450。
     * 4.5.0.dev(451) 后续：静态作用域（scope.list 收敛）与 XposedEntry 新增 ColorOS 短信分支，
     * 属于目标 App Hook 变更 → 纪元抬到 451；从 450 及更早升上来要重启才生效。
     * 以后哪版改了系统进程/目标 App Hook 再把纪元抬到对应版本码。
     */
    public static final int HOOK_EPOCH_CODE = 451;

    /** 当前这一版是否改过系统进程代码（epoch 等于本版 versionCode；供单测/文档自检）。 */
    public static final boolean NEEDS_REBOOT = HOOK_EPOCH_CODE == ReleaseNotes.CURRENT_CODE;

    /**
     * 这次启动要不要提示重启。
     *
     * @param seenCode 上一次运行记录的版本码；0 表示没记过
     *                 （首次安装，或从没写过这个键的旧版本升上来）
     */
    public static boolean shouldNotify(int seenCode) {
        // 首次安装一律提示：LSPosed 只在进程启动时注入，不重启什么都抓不到。
        if (seenCode == 0) return true;
        // 只有从 hook 比当前旧的版本升上来才提示；同纪元内补丁不提示。
        return seenCode < HOOK_EPOCH_CODE;
    }
}
