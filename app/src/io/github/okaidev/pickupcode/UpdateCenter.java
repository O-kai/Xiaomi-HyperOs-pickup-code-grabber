package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 更新调度中心（v3.1.0）：
 *
 * 【为什么要有这个类】
 * 此前「软件更新」与「规则集更新」是两个互不知情的平行入口：
 *   · 软件：LauncherActivity.onResume 触发（回前台就会判闸门）
 *   · 规则：LauncherActivity.onCreate 触发（只有冷启动才判闸门）
 * 体感就是「规则集好像没有自动化」；而菜单里也是两项分散的入口。
 *
 * 【设计：温和版串行，不短路】
 *   ① 所有检查（自动与手动）都先过「允许联网检查」开关（默认关闭）；
 *      自动检查还要各自过 3 天闸门；
 *      关闭时不发任何请求，UI 改为引导去夸克网盘（模块外下载）；
 *   ② 先查软件版本，再查规则集（多花一次请求，但用户即使点「下次再说」，
 *      规则也已经悄悄拉到最新——这是温和版相对短路版的唯一价值点）；
 *   ③ 结果合并成一条反馈：
 *        · 有新 APK      → 弹「🔔 发现新版本」对话框
 *        · 规则有更新     → Toast「规则集已更新至 vN ✓」
 *        · 两者都没有     → Toast「✅ 软件 vX 与规则集 vN 均为最新」
 *
 * 【边界】
 * 只做调度与提示，不下载 APK（跳浏览器 Releases 页）、不上传任何数据。
 */
public class UpdateCenter {

    private static final String TAG = "PICKUPDEBUG";
    private static final String PREFS = "dedup";
    private static final String KEY_UPDATE_LAST = "update_last_check";
    private static final String KEY_RULES_LAST = "rules_last_check";
    private static final String KEY_LAST_APP_VER = "last_app_version_code";

    /** 各自的懒检查间隔：3 天（保持原设计，不做定时循环） */
    private static final long INTERVAL_MS = 3L * 24 * 60 * 60 * 1000;

    private static final String LATEST_URL =
            "https://api.github.com/repos/O-kai/Xiaomi-HyperOs-pickup-code-grabber/releases/latest";
    private static final String RELEASES_URL =
            "https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber/releases";

    /** 规则集的两个互相独立的镜像：内容必须一致，否则拒绝更新 */
    private static final String MIRROR_A =
            "https://cdn.jsdelivr.net/gh/O-kai/Xiaomi-HyperOs-pickup-code-grabber@main/rules/rules.json";
    private static final String MIRROR_B =
            "https://raw.githubusercontent.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber/main/rules/rules.json";

    /**
     * 自动检查（懒加载）：受「允许联网检查」开关约束，各自 3 天一次。
     * 与 App 冷启动 / 回前台同频调用即可。
     */
    public static void maybeCheck(Activity act) {
        if (act == null) return;
        final Context ctx = act.getApplicationContext();
        if (!NetPolicy.autoNetAllowed(ctx)) return; // 关闭联网：不产生任何请求
        // v3.1.0：刚升级过 APK → 清一次规则检查时间戳，强制下次拉齐最新规则
        clearRulesStampIfUpgraded(ctx);
        long now = System.currentTimeMillis();
        boolean needApp = now - sp(ctx).getLong(KEY_UPDATE_LAST, 0L) >= INTERVAL_MS;
        boolean needRules = now - sp(ctx).getLong(KEY_RULES_LAST, 0L) >= INTERVAL_MS;
        if (!needApp && !needRules) return;
        run(act, false, needApp, needRules, null);
    }

    /**
     * 手动检查：仅在「允许联网检查」开启时可用（关闭时 UI 会改为说明框 + 夸克引导）。
     */
    public static void checkNow(Activity act, Runnable onComplete) {
        if (act == null) return;
        if (!NetPolicy.autoNetAllowed(act.getApplicationContext())) return;
        run(act, true, true, true, onComplete);
    }

    private static void run(final Activity act, final boolean force,
                            final boolean checkApp, final boolean checkRules,
                            final Runnable onComplete) {
        final Context ctx = act.getApplicationContext();
        // v3.1.0：时间戳只在真正拿到结果后才记（见 stampOnSuccess）。
        // 修复前是发起网络请求【之前】就写入，于是断网点一次手动检查
        // → 之后 3 天内自动检查都认为「刚查过」，用户恢复了网络也得干等。

        new Thread(() -> {
            // ① 软件版本
            String latest = null;
            if (checkApp) {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(LATEST_URL).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(10000);
                    c.setRequestProperty("User-Agent", "pickupcode-updater");
                    c.setRequestProperty("Accept", "application/vnd.github+json");
                    if (c.getResponseCode() == 200) {
                        Matcher m = Pattern
                                .compile("\"tag_name\"\\s*:\\s*\"v([0-9]+\\.[0-9]+\\.[0-9]+)\"")
                                .matcher(readAll(c.getInputStream()));
                        if (m.find()) latest = m.group(1);
                    }
                } catch (Throwable ignored) { }
            }

            // ② 规则集（软件即使有新版本也照拉——温和版：用户可以选择不升级软件）
            final int[] rulesResult = {0}; // 0=未查 1=已更新 2=已是最新 3=网络失败 4=完整性未通过
            if (checkRules) {
                rulesResult[0] = fetchRules(ctx);
            }

            final String latestVer = latest;
            final int rr = rulesResult[0];
            // v3.1.0：拿到结果才记时间戳（详见 stampOnSuccess 注释）
            // v4.0：只有「已更新 / 已是最新」才算拿到可用结果；
            // 网络失败与完整性校验失败都不记，下次仍可重试。
            stampOnSuccess(ctx, checkApp, latestVer != null, checkRules, rr == 1 || rr == 2);
            act.runOnUiThread(() -> {
                // 网络请求最长 10s；回来时 Activity 可能已被关闭，不能对已销毁窗口弹 Dialog。
                if (act.isFinishing() || act.isDestroyed()) return;
                String cur = currentVersion(ctx);
                boolean hasNewApp = latestVer != null && compareVersions(latestVer, cur) > 0;

                if (hasNewApp) {
                    new AlertDialog.Builder(act)
                            .setTitle("发现新版本 v" + latestVer)
                            .setMessage("当前版本：v" + cur
                                    + "\n最新版本：v" + latestVer
                                    + "\n\n更新内容见 Releases 页说明；下载安装后记得在 LSPosed 里确认模块仍已启用。"
                                + "\n国内打不开可到「设置 → 点击获取最新版本」走夸克网盘。")
                            .setPositiveButton("打开下载页", (d, w) -> {
                                try {
                                    act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL)));
                                } catch (Throwable ignored) { }
                            })
                            .setNegativeButton("下次再说", null)
                            .show();
                }

                // 规则结果提示（有 APK 弹窗时，Toast 仍照常给出规则结论）
                if (checkRules && force) {
                    if (rr == 1) {
                        toast(ctx, "规则集已更新至 v" + PickupExtractor.getActiveRulesVersion() + " ✓");
                    } else if (rr == 2) {
                        toast(ctx, "软件" + (hasNewApp ? "可升级至 v" + latestVer : "已是最新 v" + cur)
                                + "，规则集已是最新（v" + PickupExtractor.getActiveRulesVersion() + "）");
                    } else if (rr == 3) {
                        toast(ctx, "网络不可用，未获取到最新规则；可去夸克网盘下载最新版");
                    } else if (rr == 4) {
                        toast(ctx, "规则集完整性校验未通过，已拒绝更新\n"
                                + "两个镜像内容不一致，可能是网络被劫持或文件已损坏");
                    }
                } else if (force && !hasNewApp && latestVer == null) {
                    toast(ctx, "检查失败：GitHub 未响应；可去夸克网盘下载最新版");
                }

                if (onComplete != null) onComplete.run();
            });
        }).start();
    }

    /**
     * v3.1.0：只有真正拿到了结果才记「上次检查时间」。
     * 网络失败时不记 —— 否则用户在断网时点一次手动检查，
     * 就会把随后 3 天的自动检查一起「锁死」。
     */
    private static void stampOnSuccess(Context ctx, boolean checkApp, boolean gotAppResult,
                                       boolean checkRules, boolean gotRulesResult) {
        long now = System.currentTimeMillis();
        SharedPreferences.Editor e = sp(ctx).edit();
        if (checkApp && gotAppResult) e.putLong(KEY_UPDATE_LAST, now);
        if (checkRules && gotRulesResult) e.putLong(KEY_RULES_LAST, now);
        e.apply();
    }

    /** 拉规则；返回 1=已更新 2=已是最新 3=失败 */
    /**
     * v4.5：拉取最新规则集。改为 public，供首页「官方规则集」徽标点击时直接调用
     * （原先只在内部 run() 里用，用户无法单独触发规则更新）。
     *
     * <p>v4.0 收口：加了完整性校验。两个互相独立的镜像必须给出完全一致的
     * 内容；同版本号的规则必须与 APK 内置的摘要一致。任何一项对不上就
     * <b>拒绝应用</b>并明确告知用户——一份被改坏的规则可能让提取引擎
     * 把错误内容当成取件码写进待办。
     *
     * @return 0=未查 1=已更新 2=已是最新 3=网络失败 4=完整性校验未通过（已拒绝）
     */
    public static int fetchRules(Context ctx) {
        if (!NetPolicy.autoNetAllowed(ctx)) return 0;  // v4.4.0：关闭联网时不发请求
        String fromA = fetchFrom(MIRROR_A);
        String fromB = fetchFrom(MIRROR_B);

        int fetchedVersion = -1;
        String probe = fromA != null ? fromA : fromB;
        if (probe != null) {
            try {
                fetchedVersion = ExtractorRules.fromJson(probe).version;
            } catch (Throwable ignored) {
                fetchedVersion = -1;
            }
        }

        // v4.2.1：锚定的「内置版本」必须真的是 APK 里的版本（GeneratedRules.VERSION），
        // 不能传当前生效版本——本地热更过、APK 没重打时两者不同，
        // 会把正常的同版本更新误判成 BUNDLED_MISMATCH。
        // 另外：本地已热更到与 APK 内置【不同版本】时，跳过锚定，交给 decide() 时间戳仲裁。
        int integrity = RuleIntegrity.verify(fromA, fromB, bundledRulesHash(ctx),
                fetchedVersion, GeneratedRules.VERSION);
        if (integrity == RuleIntegrity.NO_CONTENT) return 3;
        if (integrity == RuleIntegrity.MIRROR_MISMATCH) {
            Log.w(TAG, "RULES INTEGRITY: two mirrors disagree, update refused");
            return 4;
        }
        if (integrity == RuleIntegrity.BUNDLED_MISMATCH) {
            Log.w(TAG, "RULES INTEGRITY: same version but different hash, update refused");
            return 4;
        }
        if (integrity == RuleIntegrity.SINGLE_SOURCE) {
            Log.w(TAG, "RULES INTEGRITY: only one mirror reachable, cross-check skipped");
        }

        String fetched = fromA != null ? fromA : fromB;
        if (fetched == null) return 3;
        try {
            ExtractorRules cand = ExtractorRules.fromJson(fetched);
            // minAppVersionCode 是【构建号】语义（数字），必须用 versionCode 比，
            // 不能拿点分版本号去比——那是两套体系。
            int appVer = AppVersion.code(ctx);
            if (appVer > 0 && cand.minAppVersionCode > appVer) return 2; // 不兼容，静默跳过

            // v4.2.1：版本优先、时间兜底、hash 断同。
            // 本地 hash 必须从缓存文件【原文】算（跟云端同格式），不能用 toJson()——
            // 序列化后的字段顺序/空白不同会让「同内容」被误判成「不同内容」。
            ExtractorRules local = PickupExtractor.getActiveRules();
            int localVersion = local == null ? 0 : local.version;
            String localUpdated = local == null ? "" : local.updatedAt;
            String localHash = localRulesRawHash(ctx);
            String remoteHash = RuleIntegrity.sha256(fetched);

            int decision = RuleIntegrity.decide(cand.version, localVersion,
                    cand.updatedAt, localUpdated, remoteHash, localHash);
            if (decision == RuleIntegrity.APPLY_REMOTE) {
                if (PickupExtractor.applyNewRules(ctx, fetched)) {
                    try { ProcessSync.push(ctx); } catch (Throwable ignored) { }
                    return 1;
                }
            } else if (decision == RuleIntegrity.CONFLICT) {
                Log.w(TAG, "RULES CONFLICT: same version=" + cand.version
                        + " and same updatedAt=" + cand.updatedAt
                        + " but different content — refused, keep local");
                return 4;   // 真冲突，拒绝自动处理
            }
            // KEEP_LOCAL：本地更新或云端更旧，不降级、不写盘
            return 2;
        } catch (Throwable t) {
            return 3;
        }
    }

    /**
     * v4.2.1：强制用云端规则覆盖本地（用户长按「官方规则集」触发）。
     *
     * <p>用途：本机测试版规则时间戳较晚时，普通仲裁会一直保留本地，
     * 用户拉不到云端正式版。这里跳过「版本/时间仲裁」，但**保留**双镜像一致性、
     * smoke test 与 minAppVersionCode 闸门——只改「谁赢」，不放宽安全检查。
     *
     * @return 0=未查 1=已更新 2=已是最新（内容相同） 3=网络失败 4=完整性未通过
     */
    public static int fetchRulesForced(Context ctx) {
        if (!NetPolicy.autoNetAllowed(ctx)) return 0;  // v4.4.0：关闭联网时不发请求
        String a = fetchFrom(MIRROR_A);
        String b = fetchFrom(MIRROR_B);
        String fetched = a != null ? a : b;
        if (fetched == null) return 3;
        // 双镜像不一致仍拒绝（防 CDN 劫持）
        if (a != null && b != null && !RuleIntegrity.sha256(a).equals(RuleIntegrity.sha256(b))) {
            Log.w(TAG, "FORCED RULES: mirrors disagree, refused");
            return 4;
        }
        try {
            ExtractorRules cand = ExtractorRules.fromJson(fetched);
            int appVer = AppVersion.code(ctx);
            if (appVer > 0 && cand.minAppVersionCode > appVer) return 4;
            // 内容完全一样就不写盘
            if (!RuleIntegrity.sha256(fetched).equalsIgnoreCase(localRulesRawHash(ctx))
                    && PickupExtractor.applyNewRules(ctx, fetched)) {
                try { ProcessSync.push(ctx); } catch (Throwable ignored) { }
                return 1;
            }
            return 2;
        } catch (Throwable t) {
            return 3;
        }
    }

    /** 从单个镜像拉一份文本（失败返回 null） */
    private static String fetchFrom(String url) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", "PickupCode-UpdateCenter");
            if (c.getResponseCode() == 200) {
                String text = readAll(c.getInputStream());
                if (text != null && !text.trim().isEmpty()) return text;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** 本地生效规则缓存文件的原文摘要（与云端同格式，供同版本内容比对） */
    private static String localRulesRawHash(Context ctx) {
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), "rules_active.json");
            if (!f.exists()) return "";
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return RuleIntegrity.sha256(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return "";
        }
    }

    /** APK 内置规则文件的摘要（构建期生成，用于同版本锚定） */
    private static String bundledRulesHash(Context ctx) {
        try {
            InputStream in = ctx.getAssets().open("rules/rules.sha256");
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            String hash = RuleIntegrity.parseHashFile(
                    new String(bos.toByteArray(), StandardCharsets.UTF_8));
            return hash.isEmpty() ? null : hash;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 升级 APK 后清一次规则时间戳，保证「装完新包会拉一次最新规则」 */
    private static void clearRulesStampIfUpgraded(Context ctx) {
        try {
            // versionCode 只用于「App 是不是换了」这一件事：它单调递增，
            // 装新包必然变大，所以变化即代表升级。
            int ver = AppVersion.code(ctx);
            int last = sp(ctx).getInt(KEY_LAST_APP_VER, 0);
            if (ver > 0 && last != ver) {
                sp(ctx).edit()
                        .putInt(KEY_LAST_APP_VER, ver)
                        .putLong(KEY_RULES_LAST, 0L)
                        .apply();
            }
        } catch (Throwable ignored) { }
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String currentVersion(Context ctx) {
        // v4.0.1：点分版本号是唯一事实源，版本比较也统一走它
        return AppVersion.dotted(ctx);
    }

    /**
     * 比较两个版本号（如 3.9.4 与 4.0.0）。
     *
     * <p>v4.0.1：实现搬到 {@link AppVersion#compare}，与版本号解析同源。
     * 原先这里是另一份手写实现——展示与比较两套解析，改格式时容易只改一边。
     */
    private static int compareVersions(String a, String b) {
        return AppVersion.compare(a, b);
    }

    private static void toast(Context ctx, String s) {
        try { Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { }
    }

    /** 单次响应体上限：规则/版本 JSON 只有几 KB，异常响应不应把内存吃穿 */
    private static final int MAX_RESPONSE_CHARS = 2 * 1024 * 1024;

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (bos.size() + n > MAX_RESPONSE_CHARS) {
                throw new java.io.IOException("response too large");
            }
            bos.write(buf, 0, n);
        }
        in.close();
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }
}
