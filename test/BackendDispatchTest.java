import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * NotesBackend 新增后端分派的纯 JVM 回归（无 Android 运行时依赖）。
 *
 * <p>为什么用反射：NotesBackend 的方法体里引用了 {@code android.util.Log} 与 {@code Honor}
 * （后者读 {@code android.os.Build}）。直接静态调用在「不带 android.jar」的 JVM 上会触发
 * Android 类初始化失败；反射可以把「Android 不可用」与「分派逻辑本身出错」分开处理：
 * 后者（业务异常）必须让测试失败。</p>
 *
 * <p>覆盖点（全部是固定期望值，不用「非空即可」）：
 * <ol>
 *   <li>{@code BACKEND_OBSIDIAN} / {@code BACKEND_NUBIA} 常量存在且取值正确；</li>
 *   <li>{@code targetPkgOf / targetAppNameOf / dbPathOf} 对新后端返回钉死的字面量；</li>
 *   <li>{@code insertSqlOf / markDoneSqlOf / existsSqlOf / countProbeSqlOf} 对新后端返回 null
 *       （它们不是 SQL 模板后端，落成小米 todo 表比失败更危险）；</li>
 *   <li><b>默认后端钉死 coloros_todo</b>：{@code systemDefaultTodo()} 与 {@code propsBackend()}
 *       都必须是它，且「自动判定」永远不返回两个新后端；</li>
 *   <li>{@code availableTodoTargets()} 里新后端追加在最后，默认勾选不包含它们。</li>
 * </ol>
 *
 * <p>跑法（tools/run_all_tests.sh 已接线）：
 * <pre>
 *   javac -encoding UTF-8 -cp &lt;app classes&gt; -d out test/BackendDispatchTest.java
 *   java -cp out:&lt;app classes&gt; BackendDispatchTest
 * </pre>
 */
public class BackendDispatchTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("PASS  " + name);
        } else {
            fail++;
            System.out.println("FAIL  " + name + (detail == null ? "" : "  -> " + detail));
        }
    }

    private static Class<?> cls(String name) throws Exception {
        return Class.forName("io.github.okaidev.pickupcode." + name);
    }

    private static String stringConst(Class<?> c, String name) throws Exception {
        return (String) c.getField(name).get(null);
    }

    private static Object invoke(Class<?> c, String method, Class<?>[] types, Object... args)
            throws Exception {
        Method m = c.getMethod(method, types);
        try {
            return m.invoke(null, args);
        } catch (InvocationTargetException e) {
            Throwable t = e.getCause() == null ? e : e.getCause();
            throw new Exception(method + " threw: " + t, t);
        }
    }

    /**
     * 调无 Context 的 *Of 方法。只吞 "Android 类不存在" 这类 JVM 环境错误；
     * 业务异常必须冒出来让测试失败，否则分派写错也会被误判成"正确地不生成 SQL"。
     *
     * @param arity 1=只有 backend；2=backend+code；3=backend+content+title
     */
    private static String callOf(Class<?> notes, String method, String backend, int arity) {
        try {
            Class<?>[] types;
            Object[] args;
            if (arity == 3) {
                types = new Class<?>[]{String.class, String.class, String.class};
                args = new Object[]{backend, "取件码 0-0-1234", "0-0-1234"};
            } else if (arity == 2) {
                types = new Class<?>[]{String.class, String.class};
                args = new Object[]{backend, "0-0-1234"};
            } else {
                types = new Class<?>[]{String.class};
                args = new Object[]{backend};
            }
            Object r = invoke(notes, method, types, args);
            return r == null ? null : String.valueOf(r);
        } catch (Throwable t) {
            Throwable cause = unwrap(t);
            if (isAndroidMissing(cause)) return null;
            throw t instanceof RuntimeException ? (RuntimeException) t
                    : new RuntimeException(method + " failed", t);
        }
    }

    private static Throwable unwrap(Throwable t) {
        if (t instanceof InvocationTargetException && t.getCause() != null) return t.getCause();
        return t;
    }

    /**
     * 「Android 类缺失」的兜底判据（**故意收紧**）。
     *
     * <p>早先 message 为 null/空也当成环境错误吞掉，于是「方法返回 null」这类断言会假通过 ——
     * 分派写错抛了空 message 的异常，测试却报 PASS。现在只有 message 里确实含
     * {@code android/} 或 {@code Honor} 才认为是不带 android.jar 的环境问题。</p>
     */
    private static boolean isAndroidMissing(Throwable t) {
        if (!(t instanceof NoClassDefFoundError || t instanceof ExceptionInInitializerError)) {
            return false;
        }
        String msg = t.getMessage();
        if (msg == null || msg.trim().isEmpty()) return false;
        return msg.contains("android/") || msg.contains("Honor");
    }

    public static void main(String[] args) throws Exception {
        Class<?> notes = cls("NotesBackend");

        // ---- 常量 ----
        String obsidian = stringConst(notes, "BACKEND_OBSIDIAN");
        String nubia = stringConst(notes, "BACKEND_NUBIA");
        check("BACKEND_OBSIDIAN 常量", "obsidian".equals(obsidian), obsidian);
        check("BACKEND_NUBIA 常量", "nubia_notes".equals(nubia), nubia);

        // NubiaNotesBackend 里也有同名常量，必须与后端表一致（防漂移）
        try {
            String nubiaConst = stringConst(cls("NubiaNotesBackend"), "BACKEND_NUBIA");
            check("Nubia 常量与后端表一致", nubia.equals(nubiaConst), nubiaConst);
        } catch (Throwable t) {
            check("Nubia 常量与后端表一致", false, String.valueOf(t));
        }

        // ---- 目标包名：钉死字面量 ----
        String pkgObs = callOf(notes, "targetPkgOf", obsidian, 1);
        String pkgNub = callOf(notes, "targetPkgOf", nubia, 1);
        check("Obsidian targetPkgOf 为 md.obsidian", "md.obsidian".equals(pkgObs), String.valueOf(pkgObs));
        check("Nubia targetPkgOf 为 cn.nubia.notepad.preset",
                "cn.nubia.notepad.preset".equals(pkgNub), String.valueOf(pkgNub));

        String nameObs = callOf(notes, "targetAppNameOf", obsidian, 1);
        String nameNub = callOf(notes, "targetAppNameOf", nubia, 1);
        check("Obsidian targetAppNameOf 为 Obsidian 库（Markdown 任务）",
                "Obsidian 库（Markdown 任务）".equals(nameObs), String.valueOf(nameObs));
        check("Nubia targetAppNameOf 为 nubia 记事本",
                "nubia 记事本".equals(nameNub), String.valueOf(nameNub));

        // ---- 库路径：Obsidian 是空串（不是 null），nubia 是已确认路径 ----
        String dbObs = callOf(notes, "dbPathOf", obsidian, 1);
        String dbNub = callOf(notes, "dbPathOf", nubia, 1);
        check("Obsidian dbPathOf 为空串",
                dbObs != null && dbObs.isEmpty(), String.valueOf(dbObs));
        check("Nubia dbPathOf 为已确认的 notepad.db 路径",
                "/data/user/0/cn.nubia.notepad.preset/databases/notepad.db".equals(dbNub),
                String.valueOf(dbNub));

        // ---- 不落 SQL：四个模板方法对新后端都必须是 null ----
        String insertObs = callOf(notes, "insertSqlOf", obsidian, 3);
        String insertNub = callOf(notes, "insertSqlOf", nubia, 3);
        check("Obsidian insertSqlOf 返回 null", insertObs == null, String.valueOf(insertObs));
        check("Nubia insertSqlOf 返回 null", insertNub == null, String.valueOf(insertNub));

        String doneObs = callOf(notes, "markDoneSqlOf", obsidian, 2);
        String doneNub = callOf(notes, "markDoneSqlOf", nubia, 2);
        check("Obsidian markDoneSqlOf 返回 null", doneObs == null, String.valueOf(doneObs));
        check("Nubia markDoneSqlOf 返回 null", doneNub == null, String.valueOf(doneNub));

        String existsObs = callOf(notes, "existsSqlOf", obsidian, 2);
        String existsNub = callOf(notes, "existsSqlOf", nubia, 2);
        check("Obsidian existsSqlOf 返回 null", existsObs == null, String.valueOf(existsObs));
        check("Nubia existsSqlOf 返回 null（JVM 上未加载 profile）",
                existsNub == null, String.valueOf(existsNub));

        String countObs = callOf(notes, "countProbeSqlOf", obsidian, 1);
        String countNub = callOf(notes, "countProbeSqlOf", nubia, 1);
        check("Obsidian countProbeSqlOf 返回 null", countObs == null, String.valueOf(countObs));
        check("Nubia countProbeSqlOf 返回 null（JVM 上未加载 profile）",
                countNub == null, String.valueOf(countNub));

        // ---- 默认后端钉死 coloros_todo（不是「只要不是新后端就行」） ----
        String sysDefault = safeCall(notes, "systemDefaultTodo", new Class<?>[0]);
        check("默认待办后端未变", "coloros_todo".equals(sysDefault), String.valueOf(sysDefault));
        check("systemDefaultTodo 不返回 Obsidian", !obsidian.equals(sysDefault), String.valueOf(sysDefault));
        check("systemDefaultTodo 不返回 nubia", !nubia.equals(sysDefault), String.valueOf(sysDefault));

        String props = safeCall(notes, "propsBackend", new Class<?>[0]);
        check("propsBackend 默认未变", "coloros_todo".equals(props), String.valueOf(props));
        check("propsBackend 不返回 Obsidian", !obsidian.equals(props), String.valueOf(props));
        check("propsBackend 不返回 nubia", !nubia.equals(props), String.valueOf(props));

        // ---- availableTodoTargets：新后端追加在最后，默认不选中 ----
        // v4.3.1：nubia 只在 nubia/红魔/中兴系机型露出（别的机器上没有那个库，
        // 露出来等于「勾了没反应」），Obsidian 与 ROM 无关、始终可选。
        // JVM 上 Build.BRAND 为 null，因此这里按「非 nubia 机型」断言 3 个目标。
        Object availRaw = invoke(notes, "availableTodoTargets", new Class<?>[0]);
        java.util.List<?> avail = availRaw instanceof java.util.List
                ? (java.util.List<?>) availRaw : null;
        boolean nubiaRom;
        try {
            nubiaRom = Boolean.TRUE.equals(
                    invoke(cls("NubiaNotesBackend"), "looksLikeNubia", new Class<?>[0]));
        } catch (Throwable t) {
            nubiaRom = false;   // 反射失败就按「非 nubia」继续，不掩盖下面的大小断言
        }
        int want = nubiaRom ? 4 : 3;
        check("availableTodoTargets 在 JVM 上是 " + want + " 个目标（2 旧 + "
                        + (nubiaRom ? "nubia + " : "") + "obsidian）",
                avail != null && avail.size() == want,
                avail == null ? "null" : String.valueOf(avail));
        if (avail != null && avail.size() == want) {
            check("availableTodoTargets 首个仍为 coloros_todo",
                    "coloros_todo".equals(String.valueOf(avail.get(0))), String.valueOf(avail.get(0)));
            check("availableTodoTargets 最后一个为 obsidian",
                    "obsidian".equals(String.valueOf(avail.get(avail.size() - 1))),
                    String.valueOf(avail.get(avail.size() - 1)));
            check("非 nubia 机型不露出 nubia_notes",
                    nubiaRom || !avail.contains("nubia_notes"), String.valueOf(avail));
        }

        // 默认勾选（ctx==null 的保守分支）= 内部记录 + 系统默认后端，不含两个新后端
        java.util.Set<?> defSel = selectionOrDefault(notes);
        check("默认勾选含内部记录", defSel != null && defSel.contains("local"),
                defSel == null ? "null" : String.valueOf(defSel));
        check("默认勾选含 coloros_todo", defSel != null && defSel.contains("coloros_todo"),
                defSel == null ? "null" : String.valueOf(defSel));
        check("默认勾选不含 nubia_notes", defSel != null && !defSel.contains("nubia_notes"),
                defSel == null ? "null" : String.valueOf(defSel));
        check("默认勾选不含 obsidian", defSel != null && !defSel.contains("obsidian"),
                defSel == null ? "null" : String.valueOf(defSel));

        // ---- vivo 待办：2026-12-07 标记法实测后的新后端 ----
        // 它走通用 SQL 模板（与 nubia/obsidian 不同），表名与库路径必须钉死，
        // 否则会像之前那样落到不存在的文件或 todo 表。
        String vivo = stringConst(notes, "BACKEND_VIVO_TODO");
        check("BACKEND_VIVO_TODO 常量", "vivo_todo".equals(vivo), vivo);
        String dbVivo = callOf(notes, "dbPathOf", vivo, 1);
        check("vivo dbPathOf 指向 user_de 的 calendar.db",
                "/data/user_de/0/com.android.providers.calendar/databases/calendar.db".equals(dbVivo),
                String.valueOf(dbVivo));
        String insVivo = callOf(notes, "insertSqlOf", vivo, 3);
        check("vivo insertSqlOf 写入 Todos 表且 status=0（未完成）",
                insVivo != null && insVivo.contains("INSERT INTO Todos")
                        && insVivo.contains("calendar_id")
                        && insVivo.contains(" 0, (SELECT COALESCE(MAX(sort_order)"),
                String.valueOf(insVivo));
        String doneVivo = callOf(notes, "markDoneSqlOf", vivo, 2);
        check("vivo markDoneSqlOf 置 status=1（已完成）",
                doneVivo != null && doneVivo.contains("UPDATE Todos") && doneVivo.contains("status=1"),
                String.valueOf(doneVivo));
        String existsVivo = callOf(notes, "existsSqlOf", vivo, 2);
        check("vivo existsSqlOf 只认未完成（status=0）",
                existsVivo != null && existsVivo.contains("COUNT(*) FROM Todos")
                        && existsVivo.contains("status=0"),
                String.valueOf(existsVivo));
        String countVivo = callOf(notes, "countProbeSqlOf", vivo, 1);
        check("vivo countProbeSqlOf 查 Todos",
                countVivo != null && countVivo.contains("COUNT(*) FROM Todos"),
                String.valueOf(countVivo));
        String nameVivo = callOf(notes, "targetAppNameOf", vivo, 1);
        check("vivo targetAppNameOf 文案",
                "vivo 待办（日历 Todos 表）".equals(nameVivo), String.valueOf(nameVivo));

        System.out.println();
        System.out.println("TOTAL pass=" + pass + " fail=" + fail);
        if (fail > 0) System.exit(1);
    }

    /**
     * 调 {@code selection(Context)} 并传 null —— 该分支只返回
     * {@code {local, systemDefaultTodo()}}，不碰 Android API，正是「新装默认勾选」。
     * 用参数个数找方法，避免在测试里写出 {@code android.content.Context} 这个类字面量。
     */
    private static java.util.Set<?> selectionOrDefault(Class<?> notes) throws Exception {
        for (Method m : notes.getMethods()) {
            if (!"selection".equals(m.getName()) || m.getParameterCount() != 1) continue;
            Object r = m.invoke(null, new Object[]{null});
            return r instanceof java.util.Set ? (java.util.Set<?>) r : null;
        }
        return null;
    }

    /** 自动判定方法：Android 类缺失时返回 null（由 check_backend_structure.py 静态补位） */
    private static String safeCall(Class<?> c, String method, Class<?>[] types, Object... args) {
        try {
            Object r = invoke(c, method, types, args);
            return r == null ? null : String.valueOf(r);
        } catch (Throwable t) {
            if (isAndroidMissing(unwrap(t))) return null;
            throw t instanceof RuntimeException ? (RuntimeException) t
                    : new RuntimeException(method + " failed", t);
        }
    }
}
