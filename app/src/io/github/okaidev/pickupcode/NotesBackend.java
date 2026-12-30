package io.github.okaidev.pickupcode;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

/**
 * 取件码写入后端（v2.7.0 多 ROM 支持，来自社区 ColorOS 适配的上游整合）：
 * 不同 ROM 的「待办」落在完全不同的 App 与私有库里，本类集中管理目标选择与各库的 SQL 模板：
 *
 *  - xiaomi       小米 HyperOS/MIUI：小米笔记 com.miui.notes → todo.db 的 todo 表，
 *                 置顶 = custom_sort_id = MAX+0x100000，标记完成 = is_finish=1。
 *  - coloros_todo ColorOS 16：日历「待办」存系统 CalendarProvider 的 tasks.db Tasks 表
 *                 （/data/data/com.android.providers.calendar/databases/tasks.db），
 *                 content=待办文本；完成 = 写 finish_time（completed 列不使用）。
 *                 注意 ColorOS 16 便签的待办已整体迁移至日历，便签 todo 表为遗留空表不可用；
 *                 官方任务接口 content://com.oplus.task 需平台签名权限，第三方无法调用 → 走 root 直写。
 *  - coloros_note ColorOS 便签置顶笔记（nearme_note.db rich_notes，top_time 置顶），
 *                 需要「便签笔记」而非「日历待办」时手动选用。
 *
 * 后端选择优先级：
 *  1) 用户手动指定（设置页「写入目标」→ SharedPreferences backend_override，模块 App 进程可读）；
 *  2) 自动识别（小米 ROM / 已装小米笔记 → xiaomi；否则 coloros_todo）。
 *  Hook 所在系统进程拿不到模块 SharedPreferences，兜底直写按 ROM 属性自动判定（propsBackend）。
 *
 * 真机侦察 2026-09（一加 9 Pro / ColorOS 16，docs/16-coloros-adaptation.md）：
 *  - tasks.db 字段约定取自日历 App 手动创建的样本：无提醒待办 sort_time≈create_time，
 *    mutators=com.coloros.calendar，create_package=com.coloros.calendar_&lt;ver&gt;_&lt;hash&gt;，timezone=UTC，
 *    完成只写 finish_time（completed 恒为 0）。
 *
 * 本类所有 SQL/路径构建均按「后端字符串」分派（*Of 系列），支持无 Context 调用——
 * 供 SystemDirectWriter（Hook 所在系统进程）在模块 App 被冻结时直写兜底。
 */
public class NotesBackend {

    private static final String TAG = "PICKUPDEBUG";

    public static final String PKG_XIAOMI = "com.miui.notes";
    public static final String PKG_COLOROS_NOTE = "com.coloros.note";
    public static final String PKG_COLOROS_CALENDAR = "com.coloros.calendar";
    /** nubia 记事本（写入由 {@link NubiaNotesBackend} 完成） */
    public static final String PKG_NUBIA = "cn.nubia.notepad.preset";
    /** Obsidian 官方包名（「查看待办」跳转用；写入是 Markdown 文件） */
    public static final String PKG_OBSIDIAN = "md.obsidian";

    public static final String BACKEND_XIAOMI = "xiaomi";
    public static final String BACKEND_COLOROS_TODO = "coloros_todo";
    public static final String BACKEND_COLOROS_NOTE = "coloros_note";
    /** nubia/红魔 记事本：opt-in 后端，配置由 {@link NubiaNotesBackend} 管理 */
    public static final String BACKEND_NUBIA = "nubia_notes";

    /**
     * vivo / iQOO 系统待办（OriginOS 5+）。
     *
     * <p>⭐ 2026-12-07 标记法实测（V2606A / Android 17）：待办【不在】原子笔记的
     * notes_todo，而在 CalendarProvider 的 {@code user_de/0/.../calendar.db} 的
     * {@code Todos} 表里；同一个库里还有 {@code notes_todo_migration}，说明旧表被迁移过。
     * 真机实测：**status=0 才是未完成**；正文存 {@code title}，时间戳是毫秒。
     * （最初误判为 1，2026-12-07 19:33 的截图显示按 1 写进去直接成了「已完成」。）
     */
    public static final String BACKEND_VIVO_TODO = "vivo_todo";
    public static final String DB_VIVO_TODO = "/data/user_de/0/com.android.providers.calendar/databases/calendar.db";
    public static final String TABLE_VIVO_TODO = "Todos";
    /** Obsidian 库 Markdown 任务：opt-in 后端，路径由 {@link ObsidianBackend} 管理 */
    public static final String BACKEND_OBSIDIAN = "obsidian";

    /**
     * 荣耀 MagicOS 的日历待办（v4.1.0）。
     *
     * <p><b>只登记「日历待办」一个后端</b>：荣耀的备忘录待办已经迁进日历
     * （与 ColorOS 16 同一个产品决策），而备忘录私有库的表结构没有真机样本，
     * 硬塞一个后端只会让用户在便签里找不到东西。等有样本再加，不提前占位。
     *
     * <p>这个后端的写入不走本类的 SQL 模板——它必须经 {@link HonorWriter}：
     * 先试 CalendarProvider，失败再按实际表结构拼 SQL。
     */
    public static final String BACKEND_HONOR_TODO = "honor_todo";

    /**
     * 没有可用的系统待办后端（魅族 Flyme 等未适配 ROM）。
     *
     * <p>语义是「明确没有」而不是「随便挑一个」：拿到这个值时必须跳过写入，
     * 绝不能落回小米库的默认路径——那会往一个不存在的 todo.db 里写数据。
     * 用户侧的表现是「系统待办」一栏只剩「软件内部记录」，首页与小组件照常可用。
     */
    public static final String BACKEND_NONE = "none";
    /**
     * 多选目标里的「软件内部记录」（v4.0.3 第二轮）。
     *
     * <p><b>它不是第三个后端，而是本地库这一侧的开关</b>：
     * 打开 = 取件码落进 Room 本地库，于是首页顶部出现「待取件」、
     * 桌面小组件也有内容可显示；关闭 = 本地库清空、首页整块消失、
     * 桌面小组件随之退场。
     *
     * <p>为什么不能把「桌面小组件」当成一个写入目标：小组件读的是本地库，
     * 它没有自己的库要写。它能显示什么，完全由本地库这一侧决定。
     * 把它当独立目标会造出一个自相矛盾的状态——数据在库里、桌面看得见、
     * 首页却看不见。
     */
    public static final String TARGET_LOCAL = "local";

    /**
     * 旧版多选里的「桌面小组件」值。
     *
     * @deprecated v4.0.3 第二轮起，小组件不再是写入目标，
     *         只是 {@link #TARGET_LOCAL} 的展示投影。仅用于迁移旧设置。
     */
    @Deprecated
    public static final String TARGET_WIDGET = "widget";

    /**
     * 旧版单选的「仅小组件」值。
     *
     * @deprecated v4.0.3 起改成多选（{@code backend_targets}），
     *         这个常量只用于把老用户的设置迁移过来，别再写新逻辑。
     */
    @Deprecated
    public static final String BACKEND_WIDGET_ONLY = "widget_only";

    /** 手动覆盖的 SharedPreferences 名/键（与主配置一致） */
    private static final String PREFS = "dedup";
    private static final String KEY_OVERRIDE = "backend_override";
    /** v4.0.3：多选的目标集合（含 {@link #TARGET_LOCAL}） */
    private static final String KEY_TARGETS = "backend_targets";
    /**
     * 「本地记录这一位已经按新模型初始化过」的标记。
     *
     * <p>迁移时要把 {@link #TARGET_LOCAL} 补成「开」——老用户的本地库里
     * 本来就有数据，如果因为集合里没有这个新值就当成「关闭」，一升级
     * 就会把记录清空。只有用户自己动手关过才算关，所以这个补位只做一次。
     */
    private static final String KEY_LOCAL_INIT = "local_target_initialized";

    /** 检测结果缓存（进程级） */
    private static volatile String cached;

    /** 当前应使用的后端（含用户手动覆盖；模块 App 进程内调用） */
    public static String detect(Context ctx) {
        String b = cached;
        if (b != null) return b;
        synchronized (NotesBackend.class) {
            if (cached != null) return cached;
            cached = resolve(ctx);
            Log.i(TAG, "NotesBackend detect: " + cached);
            return cached;
        }
    }

    /**
     * 设置页切换「写入目标」后调用，使下次 detect() 重新判定
     */
    public static void invalidateCache() {
        cached = null;
    }

    /**
     * 「软件内部记录」打开了吗。
     *
     * <p>这一位同时决定三件事：本地库要不要落数据、首页顶部要不要出现「待取件」、
     * 桌面小组件有没有内容可显示。三者是同一个决定的三种表现，不是三个开关。
     */
    public static boolean localSelected(Context ctx) {
        return selection(ctx).contains(TARGET_LOCAL);
    }

    /**
     * 只改「软件内部记录」这一位，别的勾选保持不动。
     *
     * <p>调用方<b>必须</b>先确认关掉之后还剩至少一个目标（{@link #canTurnLocalOff}），
     * 否则这里会因为集合变空而静默不保存，界面与落盘状态就会对不上。
     */
    public static void setLocalSelected(Context ctx, boolean on) {
        if (ctx == null) return;
        java.util.Set<String> sel = selection(ctx);
        if (on) {
            sel.add(TARGET_LOCAL);
        } else {
            sel.remove(TARGET_LOCAL);
        }
        if (sel.isEmpty()) {
            Log.w(TAG, "setLocalSelected ignored: would leave no target at all");
            return;
        }
        saveSelection(ctx, sel);
    }

    /** 关掉「软件内部记录」之后还会不会剩下至少一个待办目标 */
    public static boolean canTurnLocalOff(Context ctx) {
        return !todoTargets(ctx).isEmpty();
    }

    /**
     * 「主目标」——只读场景（诊断显示、跳转 App、导入历史）用它。
     *
     * <p>写入是另一回事：那是多目标循环，见 {@link #todoTargets(Context)}。
     * 这里取用户勾选的第一个可用目标；一个都没勾（只写小组件）时回落到
     * 系统默认目标，因为这些只读场景仍然需要一个具体的库位置。
     */
    private static String resolve(Context ctx) {
        try {
            java.util.List<String> t = todoTargets(ctx);
            if (!t.isEmpty()) return t.get(0);
        } catch (Throwable ignored) { }
        return systemDefaultTodo();
    }

    /** 本机默认的待办后端（不看用户选择） */
    public static String systemDefaultTodo() {
        if (isMiuiRom()) return BACKEND_XIAOMI;
        if (Honor.isHonor()) return BACKEND_HONOR_TODO;
        if (Flyme.isFlyme()) return BACKEND_NONE;   // 魅族：备忘录库未适配，不猜路径
        // vivo / iQOO：标记法实测确认 Todos 表可用（AOSP calendar 那个 tasks.db 是空库）
        if (isVivoRom()) return BACKEND_VIVO_TODO;
        return BACKEND_COLOROS_TODO;
    }

    /**
     * 云同步所属的账号体系。
     *
     * <p>用来向用户解释「系统待办为什么值得开着」：它写进的是系统级的库，
     * 会跟着这个账号同步到同账号的其他设备；而 App 内部的记录只在本机。
     * 小米是小米账号，ColorOS 是 OPPO 账号（HeyTap 云服务）。
     */
    public static String cloudAccountName() {
        if (isMiuiRom()) return "小米账号";
        if (Honor.isHonor()) return "荣耀账号";
        if (Flyme.isFlyme()) return "魅族账号";
        if (isVivoRom()) return "vivo 账号";
        return "OPPO 账号";
    }

    /**
     * 本机可选的「待办类」目标（不含小组件）。
     *
     * <p>小米只有小米笔记待办；ColorOS 有两个——日历待办与便签笔记。
     * 两个是各自独立的 SQLite 库、独立的 SQL，<b>可以同时写</b>，
     * 所以这里允许都勾上（要不要都写由用户决定）。
     */
    public static java.util.List<String> availableTodoTargets() {
        java.util.List<String> l = new java.util.ArrayList<>();
        if (isMiuiRom()) {
            l.add(BACKEND_XIAOMI);
        } else if (Honor.isHonor()) {
            l.add(BACKEND_HONOR_TODO);
        } else if (Flyme.isFlyme()) {
            // 魅族：Flyme 备忘录库结构没有实测，这里【不】给出待办目标。
            // 列表为空时 normalize() 只保留 TARGET_LOCAL，用户得到的是
            // 「取件码照常抓、落在内部库、首页与小组件可用」，而不是一个写不进去的开关。
        } else if (isVivoRom()) {
            // vivo / iQOO：标记法实测确认待办在 calendar.db 的 Todos 表（见 BACKEND_VIVO_TODO）
            l.add(BACKEND_VIVO_TODO);
        } else if (NubiaNotesBackend.looksLikeNubia()) {
            // 努比亚 / 红魔 / 中兴系：系统待办只有记事本，不该再列出 ColorOS 的两个库
            // （那台机器上没有它们，勾了必然写不出去）。
            l.add(BACKEND_NUBIA);
        } else {
            l.add(BACKEND_COLOROS_TODO);
            l.add(BACKEND_COLOROS_NOTE);
        }
        // v4.3.1：两个新后端都是 opt-in，只追加在现有目标之后，绝不自动选中；
        // systemDefaultTodo()/propsBackend()/resolveByPackage() 都保持不变。
        // Obsidian 与 ROM 无关（目标是共享存储里的 .md），始终可选，排在最后。
        l.add(BACKEND_OBSIDIAN);
        return l;
    }

    /**
     * 读取用户勾选的目标集合（{@link #TARGET_LOCAL} + 若干待办后端）。
     *
     * <p>缺失时先尝试从旧的单选 {@code backend_override} 迁移过来：
     * <ul>
     *   <li>{@code widget_only} → 只留内部记录（不写任何待办，旧行为等价）</li>
     *   <li>某个具体后端 → 勾它 + 内部记录（旧行为的等价形式）</li>
     *   <li>空/自动 → 系统默认后端 + 内部记录</li>
     * </ul>
     *
     * <p><b>升级补位</b>：老版本的集合里有 {@code widget}（小组件），
     * 没有 {@code local}（内部记录）。{@link #normalize} 会把 {@code widget}
     * 换成 {@code local}；但如果用户当时手动关掉了小组件，集合里就一个本地位都没有。
     * 这时必须补上 {@code local}——本地库里本来就有他的记录，不补就等于
     * 一升级就清空数据。补位只做一次（{@link #KEY_LOCAL_INIT}），
     * 之后用户自己关掉不会再被加回来。
     */
    public static java.util.Set<String> selection(Context ctx) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (ctx == null) {
            out.add(TARGET_LOCAL);
            out.add(systemDefaultTodo());
            return out;
        }
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            java.util.Set<String> stored = sp.getStringSet(KEY_TARGETS, null);
            if (stored != null && !stored.isEmpty()) {
                out.addAll(normalize(stored));
                if (!sp.getBoolean(KEY_LOCAL_INIT, false)) {
                    boolean added = out.add(TARGET_LOCAL);
                    sp.edit().putBoolean(KEY_LOCAL_INIT, true).apply();
                    if (added) Log.i(TAG, "local target backfilled on upgrade -> " + out);
                }
                if (out.isEmpty()) {
                    // 存了一堆本机不认识的脏值：回到默认，但不清用户数据
                    out.add(TARGET_LOCAL);
                    out.add(systemDefaultTodo());
                }
                // 归一只在内存里做是不够的：磁盘上留着 widget 这种废弃值，
                // 下次排查配置时看到的和真正生效的对不上。变了就写回去。
                if (!out.equals(stored)) {
                    sp.edit().putStringSet(KEY_TARGETS, new java.util.LinkedHashSet<>(out)).apply();
                    Log.i(TAG, "selection normalized on disk -> " + out);
                }
                return out;
            }
            // 迁移旧单选
            String old = sp.getString(KEY_OVERRIDE, "");
            java.util.Set<String> migrated = new java.util.LinkedHashSet<>();
            if (BACKEND_WIDGET_ONLY.equals(old)) {
                migrated.add(TARGET_WIDGET);
            } else if (BACKEND_XIAOMI.equals(old) || BACKEND_COLOROS_TODO.equals(old)
                    || BACKEND_COLOROS_NOTE.equals(old) || BACKEND_HONOR_TODO.equals(old)
                    || BACKEND_NUBIA.equals(old) || BACKEND_OBSIDIAN.equals(old)
                    || BACKEND_VIVO_TODO.equals(old)) {
                migrated.add(old);
                migrated.add(TARGET_WIDGET);
            } else {
                migrated.add(systemDefaultTodo());
                migrated.add(TARGET_WIDGET);
            }
            out.addAll(normalize(migrated));
            sp.edit().putStringSet(KEY_TARGETS, new java.util.LinkedHashSet<>(out))
                    .putBoolean(KEY_LOCAL_INIT, true)
                    .remove(KEY_OVERRIDE).apply();
            Log.i(TAG, "selection migrated from '" + old + "' -> " + out);
            return out;
        } catch (Throwable t) {
            out.clear();
            out.add(TARGET_LOCAL);
            out.add(systemDefaultTodo());
            return out;
        }
    }

    /**
     * 旧值 / 脏值归一。
     *
     * <p>{@code widget} 是旧模型里的「桌面小组件」，新模型下它就是
     * {@code local}（小组件只是本地记录的投影），所以直接换掉而不是丢掉。
     */
    private static java.util.Set<String> normalize(java.util.Set<String> raw) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        java.util.List<String> avail = availableTodoTargets();
        for (String t : raw) {
            if (t == null || t.trim().isEmpty()) continue;
            if (TARGET_WIDGET.equals(t)) {
                out.add(TARGET_LOCAL);
            } else if (TARGET_LOCAL.equals(t) || BACKEND_NUBIA.equals(t)
                    || BACKEND_OBSIDIAN.equals(t) || BACKEND_VIVO_TODO.equals(t)
                    || avail.contains(t)) {
                // 两个新后端始终合法（即使某些 ROM 上 avail 尚未枚举到也保留用户勾选）
                out.add(t);
            }
        }
        return out;
    }

    /** 保存勾选（调用方保证非空） */
    public static void saveSelection(Context ctx, java.util.Set<String> sel) {
        if (ctx == null || sel == null || sel.isEmpty()) return;
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putStringSet(KEY_TARGETS, new java.util.LinkedHashSet<>(sel))
                    .apply();
            invalidateCache();
        } catch (Throwable t) {
            Log.w(TAG, "saveSelection failed: " + t);
        }
    }

    /**
     * 要写的待办目标（0~N 个）。空 = 只留本地记录，不碰系统待办。
     */
    public static java.util.List<String> todoTargets(Context ctx) {
        java.util.Set<String> sel = selection(ctx);
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String t : availableTodoTargets()) {
            if (sel.contains(t)) out.add(t);
        }
        return out;
    }

    /**
     * 无 Context 的后端判定（Hook 所在系统进程用）：纯 ROM 属性推断。
     * 小米 ROM → xiaomi；其余（ColorOS/OPPO 系）→ coloros_todo。
     */
    public static String propsBackend() {
        if (isMiuiRom()) return BACKEND_XIAOMI;
        if (Honor.isHonor()) return BACKEND_HONOR_TODO;
        if (Flyme.isFlyme()) return BACKEND_NONE;   // 系统进程直写兜底：魅族没有可信库路径
        if (isVivoRom()) return BACKEND_VIVO_TODO;  // 实测 Todos 表在 user_de 的 calendar.db
        return BACKEND_COLOROS_TODO;
    }

    private static String resolveByPackage(Context ctx) {
        boolean hasMiuiNotes = false;
        try {
            hasMiuiNotes = ctx.getPackageManager().getPackageInfo(PKG_XIAOMI, 0) != null;
        } catch (Throwable t) { }
        if (hasMiuiNotes || isMiuiRom()) return BACKEND_XIAOMI;
        if (Flyme.isFlyme()) return BACKEND_NONE;
        if (isVivoRom()) return BACKEND_VIVO_TODO;
        return BACKEND_COLOROS_TODO;
    }

    /**
     * 用户查看结果应打开的 App 包名（通知「查看待办」跳转用）。
     *
     * <p>v4.0.3 第二轮：一个待办目标都没勾时回本 App——
     * 那条取件码只存在于内部记录里，跳到小米笔记只会让用户找不到东西。
     */
    public static String targetPkg(Context ctx) {
        java.util.List<String> targets = todoTargets(ctx);
        if (targets.isEmpty()) return RuntimePaths.PKG;
        return targetPkgOf(targets.get(0));
    }

    public static String targetPkgOf(String b) {
        if (BACKEND_WIDGET_ONLY.equals(b)) return RuntimePaths.PKG;   // 旧值：只写小组件时回本 App
        if (BACKEND_NONE.equals(b)) return RuntimePaths.PKG;          // 无系统后端：回本 App
        if (BACKEND_OBSIDIAN.equals(b)) return PKG_OBSIDIAN;
        if (BACKEND_VIVO_TODO.equals(b)) return "com.bbk.calendar";
        if (BACKEND_NUBIA.equals(b)) return PKG_NUBIA;
        if (BACKEND_HONOR_TODO.equals(b)) return Honor.PKG_CALENDAR;
        if (BACKEND_COLOROS_NOTE.equals(b)) return PKG_COLOROS_NOTE;
        if (b != null && b.startsWith("coloros")) return PKG_COLOROS_CALENDAR;
        return PKG_XIAOMI;
    }

    /** 直写目标库路径（su sqlite3） */
    public static String dbPath(Context ctx) { return dbPathOf(detect(ctx)); }

    public static String dbPathOf(String b) {
        // 未适配 ROM（魅族）：没有可信的库路径 → 空串，调用方据此跳过写入。
        // 这里不做任何「默认落到小米库」的兜底，那是把数据写进不存在的文件。
        if (BACKEND_NONE.equals(b)) return "";
        if (BACKEND_OBSIDIAN.equals(b)) {
            // Obsidian 不是数据库后端（目标是 .md 文件），返回空串避免拼出畸形命令
            return "";
        }
        if (BACKEND_VIVO_TODO.equals(b)) return DB_VIVO_TODO;
        if (BACKEND_NUBIA.equals(b)) {
            return NubiaNotesBackend.primaryDbPath();
        }
        if (BACKEND_HONOR_TODO.equals(b)) {
            // 真机侦察：荣耀的待办在独立的 task.db（calendar.db 是日历事件库）
            return Honor.DB_TASK;
        }
        if (BACKEND_COLOROS_NOTE.equals(b)) {
            return "/data/user/0/" + PKG_COLOROS_NOTE + "/databases/nearme_note.db";
        }
        if (BACKEND_COLOROS_TODO.equals(b)) {
            return "/data/user/0/com.android.providers.calendar/databases/tasks.db";
        }
        return "/data/user/0/" + PKG_XIAOMI + "/databases/todo.db";
    }

    /** 写入前的自愈 chmod（su 子进程 DAC 特权补齐）。ColorOS 下以 root 直写无需放开 */
    public static String chmodCmd(Context ctx) { return chmodCmdOf(detect(ctx)); }

    public static String chmodCmdOf(String b) {
        if (BACKEND_XIAOMI.equals(b)) {
            return "chmod 711 /data/user/0/" + PKG_XIAOMI
                    + "; chmod 771 /data/user/0/" + PKG_XIAOMI + "/databases"
                    + "; chmod 666 /data/user/0/" + PKG_XIAOMI + "/databases/todo.db; ";
        }
        return "";
    }

    /**
     * 写库后把小米笔记 DB 从临时 666 恢复为 660（2026-12-31 审批 P2-2）。
     *
     * <p>666 只在 su 子进程缺少 DAC 特权时才需要；长期保持 world-writable 会让同机
     * 任意 App 都能改用户待办库。现在在同一个子 shell 里写前放开、写后恢复：
     * 目标 App 仍以属主身份读写，su 超时/异常时子 shell 被强杀可能残留 666，
     * 下次成功写入会再次恢复。目录保持 711/771（其他 App 只有 x 无 w，无法创建/列目录）。
     */
    public static String restoreChmodCmdOf(String b) {
        if (BACKEND_XIAOMI.equals(b)) {
            return "chmod 660 /data/user/0/" + PKG_XIAOMI + "/databases/todo.db 2>/dev/null; ";
        }
        return "";
    }

    /**
     * 把 chmod 前缀与写库命令包成子 shell：写前放开、写后恢复权限，并原样返回 sqlite 退出码。
     * 调用方（RootShell / su -c）拿到的 $? 仍是写库命令的结果。
     */
    public static String wrapChmodOf(String b, String body) {
        String chmod = chmodCmdOf(b);
        if (chmod == null || chmod.isEmpty()) return body;
        return "( " + chmod + body + "; __pc_rc=$?; " + restoreChmodCmdOf(b)
                + "exit $__pc_rc )";
    }

    /** 新增一条置顶待办/笔记。title 仅 coloros_note 用（列表标题），其余后端忽略 */
    public static String insertSql(Context ctx, String content, String title) {
        return insertSqlOf(detect(ctx), content, title);
    }

    public static String insertSqlOf(String b, String content, String title) {
        // 新后端不走 NotesBackend 的 sqlite3 模板：Obsidian 是文本文件；
        // nubia 的 SQL 由 NubiaNotesBackend.buildWrite() 按已确认 profile 生成。
        // 返回 null 而不是落到小米 todo 表，避免调用方拼出打错库的 SQL。
        if (BACKEND_NUBIA.equals(b) || BACKEND_OBSIDIAN.equals(b)) return null;
        requireHonorWriter(b, "新增待办 SQL");
        String esc = TodoWriter.sqlEscapePub(content);
        String now = "(strftime('%s','now')*1000)";
        if (BACKEND_VIVO_TODO.equals(b)) {
            // 真机实测：status=0 才是「未完成」。用户建完 PCDIAG7788 时没打勾，
            // 我们却在扫描时读到 status=1 + completed_date（他中途勾上了）——
            // 按 1 写进去，新条目直接显示成已完成（2026-12-07 19:33 截图证实）。
            // calendar_id 绝不写死 4——那是这台机器上账号的 id，换账号就是脏数据。
            return "INSERT INTO Todos (title, calendar_id, status, sort_order, is_all_day,"
                    + " created, modified, deleted, _sync_id, dirty)\nVALUES ('" + esc + "',"
                    + " COALESCE((SELECT calendar_id FROM Todos WHERE deleted=0 ORDER BY _id DESC LIMIT 1),"
                    + " (SELECT _id FROM Calendars WHERE deleted=0 ORDER BY _id LIMIT 1)),"
                    + " 0, (SELECT COALESCE(MAX(sort_order),0)+1 FROM Todos WHERE deleted=0),"
                    + " 1, " + now + ", " + now + ", 0, lower(hex(randomblob(16))), 1);\n";
        }
        if (BACKEND_COLOROS_NOTE.equals(b)) {
            String t = TodoWriter.sqlEscapePub(title);
            // raw_text 会被便签按 HTML 渲染：来源/地点来自短信或用户规则，可能含 < > & 等字符，
            // 必须先做 HTML 转义再拼进 <div>，否则会破坏便签排版甚至被当成标签解析（D13）。
            // text / summary_content 仍保持纯文本（原样，仅 SQL 转义）。
            String raw = TodoWriter.sqlEscapePub(
                    "<head><meta name=\"feature_list\" content=\"\"></head><div>"
                            + htmlEscape(content) + "<br></div>");
            return "INSERT INTO rich_notes (local_id, global_id, text, raw_text, html_text, folder_id,"
                    + " timestamp, create_time, update_time, top_time, recycle_time, alarm_time, state, deleted,"
                    + " skin_id, skin_id_pre, recycle_time_pre, alarm_time_pre, extra, version, is_local, is_preset,"
                    + " from_package, web_notes, sysVersion, encrypted, encrypted_pre, encryptSysVersion,"
                    + " attachment_extra, summary_title, summary_content, summary_phone_name, summary_phone_number,"
                    + " summary_attachment, summary_attachment_size, summary_speech_flag, summary_speech_type,"
                    + " summary_show_icon, summary_note_type_flag, is_cover_paint_not_char_count, is_summary_edit,"
                    + " is_paint_pic, summary_version, all_attachment_file_name, attachment_lrc,"
                    + " sys_protocol_version, file_download_time)\nVALUES ("
                    + UUID_SQL + ", " + UUID_SQL + ", '" + esc + "', '" + raw + "', '',"
                    + " '00000000_0000_0000_0000_000000000000',"
                    + " " + now + ", " + now + ", " + now + ", " + now + ", 0, 0, 0, 0,"
                    + " 'color_skin_white', 'color_skin_white', 0, 0,"
                    + " '{\"encryptStatus\":-1,\"featureList\":[],\"moveOutFromPaintFolder\":0,\"pageResults\":[]}',"
                    + " 0, 1, 0, NULL, NULL, NULL, 0, 0, NULL, '[]',"
                    + " '" + t + "', '" + esc + "', '', '', '[]', 0, 0, 0, 0, 0, 0, 0, 0, 3, '', '', 0, 0);\n";
        }
        if (BACKEND_COLOROS_TODO.equals(b)) {
            // 日历待办：字段约定来自日历 App 亲手建的两条样本（无提醒快捷待办）
            return "INSERT INTO Tasks (local_id, global_id, local_global_id, dirty, content, allDay, star,"
                    + " mutators, create_package, create_time, update_time, sort_time, color, timezone,"
                    + " sys_version, force_reminder, canPartiallyUpdate, deleted)\nVALUES ("
                    + UUID_SQL + ", " + UUID_SQL + ", " + UUID_SQL + ", 1,"
                    + " '" + esc + "', 1, 0,"
                    + " 'com.coloros.calendar',"
                    + " 'com.coloros.calendar_10325_7e18a2f30df7f24934d856fca0ba721bc94c728898f30cccbbab398606c921ac',"
                    + " " + now + ", " + now + ", " + now + ", 2, 'UTC', 1, 0, 0, 0);\n";
        }
        return "INSERT INTO todo (content, plain_text, is_finish, list_type, type, category, folder_id, source,"
                + " input_type, remind_type, priority, hide_type, custom_sort_id, sort_id, version, local_status,"
                + " server_status, words_count, create_time, last_modified_time)\nVALUES ('" + esc + "', '" + esc
                // v4.2.1：排序基准只算「未完成」待办，跟小米笔记手动新增用同一套水位。
                // 原来算全部（含已完成）会把水位虚高：手动新增基于未完成算 block，
                // 追不上我们抬高的全局水位 → 新手动待办插到列表中间（真机验证）。
                + "', 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,"
                + " (SELECT COALESCE(MAX(custom_sort_id), 0) FROM todo WHERE is_finish=0) + 1048576,"
                + " 0, 1, 0, 0, 0, " + now + ", " + now + ");\n";
    }

    /** 标记已取件：只允许修改有目标回执的待办/笔记。 */
    public static String markDoneSql(Context ctx, String code) {
        String backend = detect(ctx);
        return markDoneSqlOf(backend, code, TodoLinks.notesWhere(ctx, backend, code));
    }

    /** A code alone is insufficient: retained as a safe no-op for old diagnostic callers. */
    @Deprecated public static String markDoneSqlOf(String b, String code) {
        return markDoneSqlOf(b, code, null);
    }

    static String markDoneSqlOf(String b, String code, String ownedWhere) {
        if (BACKEND_NUBIA.equals(b) || BACKEND_OBSIDIAN.equals(b)) return null;
        requireHonorWriter(b, "标记完成 SQL");
        String match = ownedWhere == null ? "0" : ownedWhere;
        if (BACKEND_COLOROS_NOTE.equals(b)) {
            return "UPDATE rich_notes SET text = text || '（已取件）',"
                    + " summary_content = summary_content || '（已取件）',"
                    + " top_time = 0, update_time = strftime('%s','now')*1000"
                    + " WHERE deleted = 0 AND " + match
                    + " AND text NOT LIKE '%已取件%';\n";
        }
        if (BACKEND_VIVO_TODO.equals(b)) {
            // status 0→1 才是「已完成」；completed_date 用毫秒
            return "UPDATE Todos SET status=1, completed_date=strftime('%s','now')*1000,"
                    + " modified=strftime('%s','now')*1000"
                    + " WHERE deleted=0 AND status=0 AND " + match + ";\n";
        }
        if (BACKEND_COLOROS_TODO.equals(b)) {
            return "UPDATE Tasks SET finish_time = strftime('%s','now')*1000,"
                    + " update_time = strftime('%s','now')*1000"
                    + " WHERE deleted = 0 AND finish_time IS NULL AND " + match + ";\n";
        }
        return "UPDATE todo SET is_finish=1, mark_finish_time=strftime('%s','now')*1000 "
                + "WHERE is_finish=0 AND " + match + ";";
    }

    /** 体检/兜底用：目标表里是否已存在同一完整取件码的未完成待办（进程外去重） */
    public static String existsSqlOf(String b, String code) {
        return existsSqlOf(b, code, null);
    }

    static String existsSqlOf(String b, String code, String ownedWhere) {
        if (BACKEND_NUBIA.equals(b) || BACKEND_OBSIDIAN.equals(b)) return null;
        requireHonorWriter(b, "去重查询");
        String match = ownedWhere == null ? TodoMatch.legacyClause(TodoLinks.column(b), code) : ownedWhere;
        if (BACKEND_VIVO_TODO.equals(b)) {
            return "SELECT COUNT(*) FROM Todos WHERE deleted=0 AND status=0 AND " + match + ";";
        }
        if (BACKEND_COLOROS_TODO.equals(b)) {
            return "SELECT COUNT(*) FROM Tasks WHERE deleted=0 AND finish_time IS NULL"
                    + " AND " + match + ";";
        }
        if (BACKEND_COLOROS_NOTE.equals(b)) {
            return "SELECT COUNT(*) FROM rich_notes WHERE deleted=0 AND " + match
                    + " AND text NOT LIKE '%已取件%';";
        }
        return "SELECT COUNT(*) FROM todo WHERE is_finish=0 AND " + match + ";";
    }

    private static String pendingPredicate(String backend) {
        if (BACKEND_COLOROS_NOTE.equals(backend)) return "deleted=0 AND text NOT LIKE '%已取件%'";
        if (BACKEND_COLOROS_TODO.equals(backend)) return "deleted=0 AND finish_time IS NULL";
        if (BACKEND_VIVO_TODO.equals(backend)) return "deleted=0 AND status=0";
        return "is_finish=0";
    }

    static String selectOwnedContentSql(String backend, String owned) {
        return "SELECT rowid || '|' || " + TodoLinks.column(backend) + " FROM "
                + TodoLinks.table(backend) + " WHERE " + pendingPredicate(backend)
                + " AND " + owned + " ORDER BY rowid DESC LIMIT 1;";
    }

    static String fillOwnedContentSql(String backend, long id, String oldContent, String newContent) {
        String value = TodoMatch.quote(newContent);
        String assignments;
        if (BACKEND_VIVO_TODO.equals(backend)) {
            assignments = "title=" + value + ", modified=strftime('%s','now')*1000";
        } else if (BACKEND_COLOROS_NOTE.equals(backend)) {
            assignments = "text=" + value + ", summary_content=" + value
                    + ", update_time=strftime('%s','now')*1000";
        } else if (BACKEND_COLOROS_TODO.equals(backend)) {
            assignments = "content=" + value + ", update_time=strftime('%s','now')*1000";
        } else {
            assignments = "content=" + value + ", plain_text=" + value
                    + ", last_modified_time=strftime('%s','now')*1000";
        }
        return "UPDATE " + TodoLinks.table(backend) + " SET " + assignments
                + " WHERE " + pendingPredicate(backend) + " AND rowid=" + id
                + " AND " + TodoLinks.column(backend) + "=" + TodoMatch.quote(oldContent)
                + ";\nSELECT changes();\n";
    }

    /** 体检用：目标表存在性/count 探针 SQL */
    public static String countProbeSql(Context ctx) { return countProbeSqlOf(detect(ctx)); }

    public static String countProbeSqlOf(String b) {
        if (BACKEND_OBSIDIAN.equals(b)) return null;        // 文本后端，无 count 探针
        if (BACKEND_NUBIA.equals(b)) {
            // 可能为 null（profile 未加载）：调用方不得把 null 拼进 shell 命令
            return NubiaNotesBackend.countProbeSqlOfConfigured();
        }
        if (BACKEND_HONOR_TODO.equals(b)) {
            // 荣耀的表名不固定（Tasks / task / todo…），通用 count 探针给不出准确条数。
            // 体检里荣耀走 Diagnostics.checkHonorDb 单独探测，这里只是给「不该走到」的调用方
            // 一个不会误伤数据的只读语句。
            return "SELECT COUNT(*) FROM sqlite_master WHERE type='table';";
        }
        if (BACKEND_COLOROS_NOTE.equals(b)) return "SELECT COUNT(*) FROM rich_notes;";
        if (BACKEND_COLOROS_TODO.equals(b)) return "SELECT COUNT(*) FROM Tasks;";
        if (BACKEND_VIVO_TODO.equals(b)) return "SELECT COUNT(*) FROM " + TABLE_VIVO_TODO + ";";
        return "SELECT COUNT(*) FROM todo;";
    }

    /**
     * 荣耀后端的 SQL 必须由 {@link HonorWriter} 现场生成（它要先读表结构）。
     *
     * <p>这里刻意抛异常而不是返回空串：空串在 sqlite 里等价于「什么都没做但退出码 0」，
     * 会被上层当成写入成功——那正是最难查的一类故障（去重指纹已落盘、待办却不存在）。
     * 抛出来至少能在日志里一眼看到调用链。
     */
    private static void requireHonorWriter(String b, String what) {
        if (BACKEND_HONOR_TODO.equals(b)) {
            throw new IllegalStateException(
                    "honor_todo 的" + what + "必须经 HonorWriter 生成（需要先读表结构），"
                            + "不能走 NotesBackend 的静态模板");
        }
    }

    /** ColorOS 便签 raw_text 是 HTML 片段：把正文里的标记字符转成实体，避免破坏渲染。 */
    static String htmlEscape(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&#39;"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 体检文案用：目标 App 的通俗名 */
    public static String targetAppName(Context ctx) { return targetAppNameOf(detect(ctx)); }

    public static String targetAppNameOf(String b) {
        if (BACKEND_OBSIDIAN.equals(b)) return "Obsidian 库（Markdown 任务）";
        if (BACKEND_NUBIA.equals(b)) return "nubia 记事本";
        if (BACKEND_HONOR_TODO.equals(b)) {
            return "荣耀日历待办（" + Honor.PKG_CALENDAR_PROVIDER + "）";
        }
        if (BACKEND_VIVO_TODO.equals(b)) return "vivo 待办（日历 Todos 表）";
        if (BACKEND_COLOROS_NOTE.equals(b)) return "ColorOS 便签";
        if (BACKEND_COLOROS_TODO.equals(b)) return "日历待办（com.android.providers.calendar）";
        if (BACKEND_NONE.equals(b)) return "无系统待办（仅内部记录）";
        return "小米笔记";
    }

    /** SQL 内联 UUID v4（SQLite 表达式） */
    private static final String UUID_SQL =
            "lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4' ||"
                    + " substr(lower(hex(randomblob(2))),2) || '-' ||"
                    + " substr('89ab', abs(random()) % 4 + 1, 1) || substr(lower(hex(randomblob(2))),2) || '-' ||"
                    + " lower(hex(randomblob(6)))";

    /** vivo / iQOO（OriginOS、Funtouch）——待办库与 ColorOS 完全不同，暂未适配 */
    private static volatile Boolean vivoRom;

    public static boolean isVivoRom() {
        Boolean c = vivoRom;
        if (c != null) return c;
        boolean v;
        try {
            String brand = (android.os.Build.BRAND + " " + android.os.Build.MANUFACTURER)
                    .toLowerCase(java.util.Locale.ROOT);
            v = brand.contains("vivo") || brand.contains("iqoo");
        } catch (Throwable t) {
            v = false;
        }
        vivoRom = v;
        return v;
    }

    private static boolean isMiuiRom() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            String miui = (String) sp.getMethod("get", String.class).invoke(null, "ro.miui.ui.version.name");
            String miOs = (String) sp.getMethod("get", String.class).invoke(null, "ro.mi.os.version.name");
            return (miui != null && !miui.isEmpty()) || (miOs != null && !miOs.isEmpty());
        } catch (Throwable t) {
            return false;
        }
    }
}
