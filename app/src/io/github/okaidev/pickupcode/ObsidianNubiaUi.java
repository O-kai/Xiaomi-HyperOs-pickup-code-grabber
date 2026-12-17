package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 可选后端（Obsidian / nubia 记事本）的设置弹窗。
 *
 * <p>刻意不做成常驻页面：入口只在「取件码写入目标」弹窗里，避免打乱现有设置页结构。
 * 两个后端都是 opt-in，这里只负责配置、侦察与「测试写入」，不改默认写入目标。
 */
public final class ObsidianNubiaUi {

    private ObsidianNubiaUi() { }

    /** 共用主配置，与 TodoWriter / ObsidianBackend 保持一致。 */
    private static final String PREFS = "dedup";

    /**
     * 把一次可能很慢的 root 操作挪到后台线程，结果回主线程弹提示。
     *
     * <p>这些操作会走 {@link RootShell}（全局串行、单条命令超时 15s，
     * 首次还要建 shell 并可能弹 Magisk 授权框），在主线程同步执行会直接卡界面甚至 ANR。</p>
     */
    private static void runAsync(Activity a, String busyText, java.util.concurrent.Callable<String[]> job) {
        final android.app.ProgressDialog pd = new android.app.ProgressDialog(a);
        pd.setMessage(busyText);
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            String title = "完成";
            String detail = "";
            try {
                String[] r = job.call();
                if (r != null && r.length >= 2) { title = r[0]; detail = r[1]; }
            } catch (Throwable t) {
                title = "执行失败";
                detail = String.valueOf(t);
            }
            final String ft = title;
            final String fd = detail;
            a.runOnUiThread(() -> {
                try { pd.dismiss(); } catch (Throwable ignored) { }
                note(a, ft, fd);
            });
        }, "pickup-obs-ui").start();
    }

    /** 后台任务返回 {标题, 详情} */
    private static String[] msg(String title, String detail) {
        return new String[]{title, detail == null ? "" : detail};
    }

    // ==================== Obsidian 设置 ====================

    /** 打开「Obsidian 库」配置弹窗。 */
    public static void showObsidianSettings(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        final UiKit.Palette p = UiKit.palette(activity);
        SharedPreferences sp = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);

        EditText vault = edit(activity, p,
                sp.getString(ObsidianBackend.KEY_VAULT, ""),
                "例如 /storage/emulated/0/Documents/Obsidian/MyVault");
        EditText file = edit(activity, p,
                sp.getString(ObsidianBackend.KEY_FILE, ObsidianBackend.DEFAULT_FILE),
                "默认「取件码待办.md」；每日笔记模式下忽略");
        EditText tags = edit(activity, p,
                sp.getString(ObsidianBackend.KEY_TAGS, ""),
                "示例：取件,快递");

        content.addView(labeled(activity, p, "库根目录（绝对路径）", vault));
        content.addView(UiKit.divider(activity, p));
        content.addView(labeled(activity, p, "库内目标文件（相对路径）", file));
        content.addView(UiKit.divider(activity, p));
        content.addView(labeled(activity, p, "附加标签（逗号分隔，可留空）", tags));
        content.addView(UiKit.divider(activity, p));
        final UiKit.Switch daily = addSwitchRow(content, activity, p, "使用每日笔记",
                sp.getInt(ObsidianBackend.KEY_DAILY, 0) == 1,
                "目标文件自动变成当天日期；该模式不自动清理");

        UiKit.dialog(activity, p, R.drawable.ic_target, "配置 Obsidian 库",
                "取件码会追加成库里的 Markdown 任务，可用 Tasks 插件筛选。"
                        + "路径只存本地，不上传。\n\n"
                        + "写入前只清理本模块写过、且已勾选的条目"
                        + "（你自己的任务不动，改前留一份 .bak）。",
                content, 0,
                UiKit.keepOpen("保存设置", () ->
                        saveObsidian(activity, vault, file, tags, daily)),
                UiKit.keepOpen("探测", () ->
                        probeObsidian(activity, vault)),
                UiKit.keepOpen("测试写入", () ->
                        testWriteObsidian(activity, vault, file, tags, daily)),
                UiKit.ghost("取消", null));
    }

    /** 保存 Obsidian 配置；校验不通过时弹窗不关闭，用户输入还在。 */
    private static void saveObsidian(Activity a, EditText vault, EditText file,
                                     EditText tags, UiKit.Switch daily) {
        String vaultPath = safeText(vault);
        String err = ObsidianStore.validateVaultPath(vaultPath);
        if (err != null) {
            note(a, "库路径不能用", err);
            return;
        }
        String rel = safeText(file);
        if (rel.isEmpty()) rel = ObsidianBackend.DEFAULT_FILE;
        if (ObsidianStore.joinSafe(vaultPath, rel) == null) {
            note(a, "文件名不能用", "只允许相对路径、中文、字母数字与「_ - . /」，且不能包含 ..");
            return;
        }
        SharedPreferences sp = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit()
                .putString(ObsidianBackend.KEY_VAULT, vaultPath)
                .putString(ObsidianBackend.KEY_FILE, rel)
                .putInt(ObsidianBackend.KEY_DAILY, daily.isChecked() ? 1 : 0)
                .putString(ObsidianBackend.KEY_TAGS, ObsidianBackend.normalizeTags(safeText(tags)))
                .apply();
        NotesBackend.invalidateCache();
        ProcessSync.push(a);
        note(a, "已保存 Obsidian 设置",
                "目标：" + ObsidianBackend.relFile(a) + "\n库：" + ObsidianBackend.vaultPath(a));
    }

    /** 只读探测库路径（不创建文件）。root 调用放后台线程。 */
    private static void probeObsidian(final Activity a, final EditText vault) {
        final String vaultPath = safeText(vault);
        String err = ObsidianStore.validateVaultPath(vaultPath);
        if (err != null) {
            note(a, "库路径不能用", err);
            return;
        }
        runAsync(a, "正在探测库…", () -> {
            ObsidianStore.Result r = ObsidianStore.probe(vaultPath);
            return msg(r.ok ? "库探测通过" : "库探测失败", r.detail);
        });
    }

    /**
     * 测试写入：只有合成取件码（0-0-TEST）与合法目标路径同时满足时才追加一条测试任务。
     * 目标路径校验不通过时只做只读探测，绝不盲写。
     */
    private static void testWriteObsidian(final Activity a, final EditText vault, final EditText file,
                                          final EditText tags, final UiKit.Switch daily) {
        final String vaultPath = safeText(vault);
        String err = ObsidianStore.validateVaultPath(vaultPath);
        if (err != null) {
            note(a, "库路径不能用", err);
            return;
        }
        String rel = daily.isChecked() ? ObsidianBackend.dailyFileName() : safeText(file);
        if (rel.isEmpty()) rel = ObsidianBackend.DEFAULT_FILE;
        final String target = ObsidianStore.joinSafe(vaultPath, rel);
        if (target == null) {
            runAsync(a, "正在探测库…", () -> msg("只做只读探测",
                    "目标文件校验未通过，已跳过测试写入。\n\n"
                            + ObsidianStore.probe(vaultPath).detail));
            return;
        }
        // 标签走同一个 getter，保证「留空 = 用默认标签」与正式写入一致
        final String tagsLine = ObsidianBackend.normalizeTags(
                safeText(tags).isEmpty() ? ObsidianBackend.DEFAULT_TAGS : safeText(tags));
        runAsync(a, "正在测试写入…", () -> {
            String line = ObsidianBackend.buildTaskLine(
                    "取件码 0-0-TEST｜测试写入｜测试地点",
                    ObsidianBackend.emojiOf(a),
                    "",
                    tagsLine);
            synchronized (ObsidianStore.writeLockFor(target)) {
                ObsidianStore.Result r = ObsidianStore.appendText(a, target, line + "\n",
                        ObsidianBackend.fileHeader());
                return msg(r.ok ? "测试写入成功" : "测试写入失败", r.detail);
            }
        });
    }

    // ==================== nubia 侦察 ====================

    /**
     * 打开 nubia 记事本只读侦察弹窗。
     *
     * <p>侦察要跑 {@code pm list packages} + 每个候选包一次 {@code ls}，全在 root 通道上；
     * 在主线程同步做会把界面卡住十几秒，所以先弹进度、后台跑完再弹结果。</p>
     */
    public static void showNubiaRecon(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        final android.app.ProgressDialog pd = new android.app.ProgressDialog(activity);
        pd.setMessage("正在侦察 nubia 记事本…");
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            String text;
            try {
                NubiaNotesBackend.Recon recon = NubiaNotesBackend.recon();
                StringBuilder sb = new StringBuilder();
                sb.append("候选包：").append(recon.pkgs.isEmpty() ? "无" : recon.pkgs.size()).append('\n');
                for (String n : recon.notes) sb.append("· ").append(n).append('\n');
                for (String[] entry : recon.dbLists) {
                    sb.append("· ").append(entry[0]).append('\n').append(entry[1]).append('\n');
                }
                if (recon.raw.length() > 0) sb.append('\n').append(recon.raw);
                text = sb.toString();
            } catch (Throwable t) {
                text = "侦察失败：" + t;
            }
            final String out = text;
            activity.runOnUiThread(() -> {
                try { pd.dismiss(); } catch (Throwable ignored) { }
                showReconDialog(activity, out);
            });
        }, "pickup-nubia-recon").start();
    }

    /** 侦察结果弹窗（必须在主线程调用） */
    private static void showReconDialog(Activity activity, String text) {
        if (activity.isFinishing()) return;
        final UiKit.Palette p = UiKit.palette(activity);
        final String shown = clip(sanitize(text), 8000);
        TextView output = UiKit.text(activity, shown, 13f, UiKit.INK2);
        output.setLineSpacing(UiKit.dp(activity, 3), 1f);
        output.setTextIsSelectable(true);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(output);

        UiKit.dialog(activity, p, R.drawable.ic_target, "侦察 nubia 记事本",
                "这是只读检查，不会改动记事本里的内容。结果只显示在本机，"
                        + "可以「复制结果」发给作者。",
                content, 65,
                UiKit.keepOpen("复制结果", () ->
                        copyText(activity, "nubia 侦察结果", shown)),
                UiKit.keepOpen("保存侦察结果", () ->
                        saveNubiaProfile(activity)),
                UiKit.ghost("关闭", null));
    }

    /** 保存已确认的 nubia profile，并把 nubia 加入多选目标（保留原有目标）。 */
    private static void saveNubiaProfile(Activity a) {
        NubiaNotesBackend.saveProfile(a, NubiaNotesBackend.knownProfile(a));
        java.util.Set<String> sel = NotesBackend.selection(a);
        sel.add(NubiaNotesBackend.BACKEND_NUBIA);
        NotesBackend.saveSelection(a, sel);
        NotesBackend.invalidateCache();
        ProcessSync.push(a);
        if (a instanceof LauncherActivity) ((LauncherActivity) a).afterTargetChanged();
        note(a, "已保存侦察结果",
                "nubia 记事本已加入写入目标；原有目标保持不变。");
    }

    // ==================== 公共小工具 ====================

    /** 输入框本身；外部文本一律先经过 sanitize。 */
    private static EditText edit(Context c, UiKit.Palette p, String value, String hint) {
        EditText e = new EditText(c);
        e.setText(sanitize(value == null ? "" : value));
        e.setHint(sanitize(hint == null ? "" : hint));
        e.setTextSize(14f);
        e.setTextColor(UiKit.INK);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);
        e.setPadding(UiKit.dp(c, 10), UiKit.dp(c, 8), UiKit.dp(c, 10), UiKit.dp(c, 8));
        e.setBackground(UiKit.bg(p.cardSoft, c, 10, p.line, 1f));
        return e;
    }

    /** 把输入框套进「标题 + 输入框」的竖向容器里。 */
    private static LinearLayout labeled(Context c, UiKit.Palette p, String label, EditText e) {
        LinearLayout wrap = new LinearLayout(c);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, UiKit.dp(c, 6), 0, UiKit.dp(c, 6));
        wrap.addView(UiKit.text(c, label, 13.5f, p.label));
        wrap.addView(e, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return wrap;
    }

    /** 加一行开关（标题 + 说明 + 右侧开关）到 parent，返回开关实例供读取状态。 */
    private static UiKit.Switch addSwitchRow(LinearLayout parent, Context c, UiKit.Palette p,
                                             String label, boolean checked, String hint) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, UiKit.dp(c, 6), 0, UiKit.dp(c, 6));
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(UiKit.text(c, label, 13.5f, p.label));
        col.addView(UiKit.text(c, hint, 11.5f, UiKit.INK3));
        row.addView(col, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        UiKit.Switch sw = new UiKit.Switch(c, p, checked);
        row.addView(sw, new LinearLayout.LayoutParams(UiKit.dp(c, 52), UiKit.dp(c, 31)));
        UiKit.bindSwitchRow(row, sw, label);
        parent.addView(row);
        return sw;
    }

    private static String safeText(EditText e) {
        return sanitize(e == null ? "" : e.getText().toString());
    }

    /** 统一清洗：去掉控制字符（保留换行/制表，供侦察结果排版）。 */
    private static String sanitize(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\n' || ch == '\r' || ch == '\t' || ch >= 0x20) out.append(ch);
        }
        return out.toString();
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "\n…（内容过长，已截断）";
    }

    /** 简短提示弹窗；校验失败时主设置弹窗用 keepOpen 保留，这里只弹一层说明。 */
    private static Dialog note(Activity a, String title, String message) {
        return UiKit.info(a, UiKit.palette(a), R.drawable.ic_target, title, sanitize(message));
    }

    /** 复制一段文本到剪贴板（侦察结果反馈用） */
    private static void copyText(Activity a, String label, String text) {
        if (a == null || text == null || text.isEmpty()) return;
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    a.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return;
            cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text));
            android.widget.Toast.makeText(a, "已复制，可直接粘贴发出去",
                    android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            android.widget.Toast.makeText(a, "复制失败：" + t.getMessage(),
                    android.widget.Toast.LENGTH_SHORT).show();
        }
    }
}
