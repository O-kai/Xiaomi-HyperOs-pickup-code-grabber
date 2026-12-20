package io.github.okaidev.pickupcode;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Hook 侧轻量轨迹（跨进程诊断用）。
 *
 * <p>为什么要有它：{@code DiagEvents} 只有短信进入模块 App 之后才记录。
 * 如果短信到了 Hook、但转发 Provider 失败（或 Hook 压根没装上），App 侧看不到任何东西。
 * 这里在 Hook 进程里往一个很小的根可读文件追加一行（只记时间/类型/长度/发件人哈希，
 * 不记短信正文），导出诊断时由 App 用 root 读出来对账。
 *
 * <p>资源与隐私：只在「进程加载 / 每条短信 / 转发结果」时各写一行，文件上限约 32KB，
 * 超过就从头重写；写入失败（目录不可写、SELinux 拦截）时静默跳过，绝不影响主流程。
 */
final class HookTrace {

    private static final long MAX_BYTES = 32L * 1024;
    private static final Object LOCK = new Object();

    private HookTrace() {
    }

    /** 写一行轨迹：ts|type|a|b（字段内不允许换行/竖线）。 */
    static void note(String type, String a, String b) {
        try {
            String line = System.currentTimeMillis() + "|" + clean(type) + "|"
                    + clean(a) + "|" + clean(b) + "\n";
            synchronized (LOCK) {
                writeLine(RuntimePaths.HOOK_TRACE_FILE, line);
                writeLine(RuntimePaths.HOOK_TRACE_RADIO_FILE, line);
            }
        } catch (Throwable ignored) {
            // 诊断轨迹永远不能影响短信处理；失败时只靠 logcat
        }
    }

    /** 写一份轨迹文件；某一份不可写（目录权限/SELinux）时静默跳过，不影响另一份。 */
    private static void writeLine(String path, String line) {
        try {
            File f = new File(path);
            try {
                if (f.exists() && f.length() > MAX_BYTES) {
                    FileOutputStream reset = new FileOutputStream(f, false);
                    try {
                        reset.write(line.getBytes("UTF-8"));
                        reset.flush();
                    } finally {
                        reset.close();
                    }
                    return;
                }
            } catch (Throwable ignored) {
                // 超过上限重置失败时，退回普通追加
            }
            FileOutputStream fo = new FileOutputStream(f, true);
            try {
                fo.write(line.getBytes("UTF-8"));
                fo.flush();
            } finally {
                fo.close();
            }
        } catch (Throwable ignored) {
            // 这一份不可写就跳过
        }
    }

    private static String clean(String s) {
        if (s == null) return "";
        String x = s.replace('\n', ' ').replace('\r', ' ').replace('|', '/');
        return x.length() <= 80 ? x : x.substring(0, 80);
    }
}
