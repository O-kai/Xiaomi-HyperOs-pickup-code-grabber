import java.lang.reflect.Method;

/**
 * 诊断报告脱敏回归（v4.3.2，隐私缺陷）。
 *
 * <p><b>为什么有这个测试</b>：真机上导出的诊断报告里出现过
 * {@code USERS=Users: UserInfo{0:金沈锴:4c13} running} —— 手机主人的真实姓名
 * 被原样带进报告，而报告是要发给别人看的。
 *
 * <p>根因有两层，都被这个测试钉住：
 * <ol>
 *   <li>深度探测那行把 {@code pm list users} 的整行原样打了出来（源头）；</li>
 *   <li>{@link io.github.okaidev.pickupcode.Diagnostics#sanitize} 只处理手机号 /
 *       身份证 / 取件码，压根不认识用户名这种形态（兜底）。</li>
 * </ol>
 *
 * <p>跑法：tools/run_all_tests.sh 已接线。退出码 0 = 全部通过。
 */
public class DiagnosticsSanitizeTest {

    private static int pass = 0;
    private static int fail = 0;

    public static void main(String[] a) throws Exception {
        Method sanitize = Class.forName("io.github.okaidev.pickupcode.Diagnostics")
                .getMethod("sanitize", String.class);

        // 1) 用户名必须掩掉，编号要留着（编号是排查 XSpace / 应用分身用的）
        String r1 = (String) sanitize.invoke(null,
                "USERS=Users: \tUserInfo{0:金沈锴:4c13} running");
        check("用户名被掩码", r1.contains("UserInfo{0:***:"), r1);
        check("用户名原文不残留", !r1.contains("金沈锴"), r1);
        check("用户编号保留", r1.contains("0"), r1);

        // 2) 多个用户（XSpace / 分身）都要掩，不能只处理第一个
        String r2 = (String) sanitize.invoke(null,
                "UserInfo{0:张三:4c13} UserInfo{666:李四:4c13} UserInfo{999:王五:4c13}");
        check("多用户全部掩码",
                r2.contains("UserInfo{0:***:") && r2.contains("UserInfo{666:***:")
                        && r2.contains("UserInfo{999:***:"), r2);
        check("三个名字都不残留",
                !r2.contains("张三") && !r2.contains("李四") && !r2.contains("王五"), r2);

        // 3) 空名字（部分 ROM 不填）不能把整行搞坏
        String r3 = (String) sanitize.invoke(null, "UserInfo{0::4c13}");
        check("空名字不抛异常且格式完好", r3.contains("UserInfo{0:***:4c13}"), r3);

        // 4) 原有脱敏不能被破坏：手机号仍然要掩
        String r4 = (String) sanitize.invoke(null, "联系电话 13812345678");
        check("手机号仍然掩码", !r4.contains("13812345678"), r4);

        // 5) 正常文本不能被误伤
        String r5 = (String) sanitize.invoke(null, "取件码助手 V4.3.1 运行正常");
        check("普通文本原样保留", r5.contains("V4.3.1") && r5.contains("运行正常"), r5);

        // 6) 106 服务号（短信发送方常见）也要掩码
        String r6 = (String) sanitize.invoke(null, "发送方 1069888877 通知");
        check("106 服务号掩码", !r6.contains("1069888877"), r6);

        System.out.println();
        System.out.println("TOTAL=" + (pass + fail) + " PASS=" + pass + " FAIL=" + fail);
        if (fail > 0) System.exit(1);
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            pass++;
            System.out.println("PASS  " + name);
        } else {
            fail++;
            System.out.println("FAIL  " + name + "  实际=" + detail);
        }
    }
}
