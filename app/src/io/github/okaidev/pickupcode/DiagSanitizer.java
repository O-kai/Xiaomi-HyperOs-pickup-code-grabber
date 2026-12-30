package io.github.okaidev.pickupcode;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 诊断报告脱敏（P2-5 拆分：从 Diagnostics.java 独立出来，便于单独测试与维护）。
 */
final class DiagSanitizer {

    private DiagSanitizer() { }

    // ==================== 脱敏规则 ====================
    // v3.2.0 重做的理由（踩坑记录，两个方向的毛病都有）：
    //   ① 漏：旧版只有一条 \b\d{1,4}-\d{1,2}-\d{1,5}\b，实际支持的码形远不止这一种——
    //      裸数字码（267961 / 72778）、字母码（A88123）、两段码（4869-9777）
    //      在导出报告里全是明文。
    //   ② 误伤：同一条规则也命中报告自己的「生成时间 2026-10-04」，把日期打成 XX-X-XXXX，
    //      读者没法判断报告是哪天导出的。
    //   设计取舍：宁可漏脱敏，也绝不把版本号 / 时间戳 / 文件路径 / 行号 / PID 搞乱。
    //   因此分两类处理：
    //     · 形状独特的（多段横线码、字母码）→ 不需要锚定，认形状就脱敏；
    //     · 形状烂大街的（3~9 位裸数字）→ 必须有语境锚点（关键词/竖线分隔位）才脱敏，
    //       否则 logcat 的 PID、"近 400 行"、堆栈行号全会被打成 ***。
    private static final Pattern P_PHONE = Pattern.compile("(?<!\\d)(?:1[3-9]\\d{9}|106\\d{6,})(?!\\d)");

    /**
     * `pm list users` 的输出形态：{@code UserInfo{0:张三:4c13}}，第 2 段是真实姓名。
     *
     * <p>为什么必须掩：诊断报告是要发给别人看的。这条本来是排查 XSpace / 应用分身的
     * 副产物（要确认这台机器有几个用户），却把手机主人的姓名原样带了出去。
     * 编号有排查价值，姓名没有。
     */
    private static final Pattern P_USERINFO =
            Pattern.compile("UserInfo\\{(\\d+):([^}:]*):");
    /** 身份证：18 位，末位可为 X；前后不许再接字母/数字，避免误伤哈希串或纳秒时间戳 */
    private static final Pattern P_IDCARD = Pattern.compile("(?<![0-9A-Za-z])\\d{17}[\\dXx](?![0-9A-Za-z])");
    /**
     * 码 token 本体：可选字母前缀 + 3~9 位数字 + 可选 1~3 段横线尾巴。
     * 覆盖 267961 / 72778 / A88123 / 4869-9777 / 16-4-9626 / 12-34-56-7890。
     * 尾部 (?![\\dA-Za-z*]) 是关键：13 位时间戳 ts=1750000000000 只按 9 位切一刀时
     * 会被这条断言挡掉；同时挡住已经被 P_PHONE 打成 138****8888 的号码残骸。
     */
    private static final String CODE_TOKEN = "([A-Za-z]?\\d{3,9}(?:-\\d{1,5}){0,3})(?![\\dA-Za-z*])";
    /** 取件语境关键词（左侧锚点）。顺序有意义：长的写前面，Java 正则按序择先 */
    private static final String CTX_HEAD = "(?:取件码|取货码|提货码|取件凭证|取件单|取件号|"
            + "凭此码|凭码|验证码|校验码|取件|提货|取货|口令|code|CODE|Code|📦)";
    /** 取件语境关键词（右侧锚点，如「267961，请到 XX 小区驿站取件」） */
    private static final String CTX_TAIL = "(?:凭此码|凭码|凭短信码|码取件|为您取件|请取件|取件|提货|取货|到期|有效期)";
    /** ① 多段横线码（3~4 段）：16-4-9626 / 2-3-05025。
     *  前后不能再接数字或横线（否则会从长 token 上切一段下来误脱敏）；
     *  并显式排除「年-月-日」——报告头部的生成时间必须原样保留；
     *  只收 3 段及以上，两段的时间戳 10-04（logcat 行首）不碰。 */
    private static final Pattern P_CODE = Pattern.compile(
            "(?<![0-9/\\-])(?!(?:19|20)\\d{2}-)(?:\\d{1,4}-){2,3}\\d{1,5}(?![0-9\\-])");
    /** ② 字母码：A88123。必须整段只有「一个字母 + 4~6 位数字」，否则 SHA/十六进制串会被误伤 */
    private static final Pattern P_CODE_ALPHA = Pattern.compile("(?<![0-9A-Za-z])[A-Za-z]\\d{4,6}(?![\\dA-Za-z*])");
    /** ③ 去重指纹位："<码>|<地点>"（dedup skip / 📦…｜… 这类模板行），竖线是强结构信号 */
    private static final Pattern P_CODE_SEP = Pattern.compile("(?<![0-9A-Za-z])" + CODE_TOKEN + "(?=[|｜])");
    /** ④ 左语境：「取件码为 267961」「code=A88123」「📦 267961」 */
    private static final Pattern P_CODE_CTX = Pattern.compile(
            CTX_HEAD + "\\s*(?:为|是|:|：|=|#|no|is|号|码)?\\s*" + CODE_TOKEN);
    /** ⑤ 右语境：码后面隔 0~12 个非数字字符内出现取件类词。限行内（[^\\d\\n]）以免跨行误伤 */
    private static final Pattern P_CODE_TAIL = Pattern.compile(
            CODE_TOKEN + "[^\\d\\n]{0,12}?" + CTX_TAIL);
    private static final String PHONE_MASK = "138****8888";

    static String sanitize(String s) {
        if (s == null) return "";
        // v4.3.2 隐私兜底：`pm list users` 的输出形态是 UserInfo{0:张三:4c13}，
        // 中间那段就是手机主人的真实姓名。源头已经不再输出整行了，但报告里还有
        // 别的段会带上 pm/am 的原始输出（候选扫描、深度探测），这里统一掩掉——
        // 只要形状是「UserInfo{数字:任意:」，中间那段一律替换成 *。
        s = P_USERINFO.matcher(s).replaceAll("UserInfo{$1:***:");
        s = P_PHONE.matcher(s).replaceAll(PHONE_MASK);
        s = maskIdCards(s);
        s = maskToken(s, P_CODE);          // 多段横线码
        s = maskToken(s, P_CODE_ALPHA);    // 字母码 A88123
        s = maskToken(s, P_CODE_SEP);      // 指纹位 <码>|<地点>
        s = maskToken(s, P_CODE_CTX);      // 左语境
        s = maskToken(s, P_CODE_TAIL);     // 右语境
        return s;
    }

    /** 身份证：保留前 6 位（地区）与后 4 位（校验线索），中间 8 位全掩码 */
    private static String maskIdCards(String s) {
        Matcher m = P_IDCARD.matcher(s);
        StringBuffer sbf = new StringBuffer();
        while (m.find()) {
            String id = m.group();
            String masked = id.length() >= 10
                    ? id.substring(0, 6) + "********" + id.substring(id.length() - 4)
                    : maskCode(id);
            m.appendReplacement(sbf, Matcher.quoteReplacement(masked));
        }
        m.appendTail(sbf);
        return sbf.toString();
    }

    /**
     * 有捕获组就只把捕获组（码本身）换成掩码。
     * 注意不能简单 appendReplacement(mask(group1))——那会把【整段命中】替换掉，
     * 连带把语境关键词、连接符、分隔符（"取件码为"、"，请凭此码"）一起吃掉，
     * 报告文本会被啃得莫名其妙、也没法再人工核对。
     * 所以按 start(1)/end(1) 在原命中里就地替换，前后原样保留。
     */
    private static String maskToken(String s, Pattern p) {
        Matcher m = p.matcher(s);
        StringBuffer sbf = new StringBuffer();
        while (m.find()) {
            String whole = m.group();
            String masked = whole;
            if (m.groupCount() >= 1 && m.group(1) != null) {
                int a = m.start(1) - m.start();
                int b = m.end(1) - m.start();
                masked = whole.substring(0, a) + maskCode(m.group(1)) + whole.substring(b);
            } else {
                masked = maskCode(whole);
            }
            m.appendReplacement(sbf, Matcher.quoteReplacement(masked));
        }
        m.appendTail(sbf);
        return sbf.toString();
    }

    /** 码掩码：字母保留、数字全换 *——既看不出真值，又保留长度/分段形状便于排查 */
    private static String maskCode(String token) {
        if (token == null || token.isEmpty()) return "***";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            sb.append(Character.isDigit(c) ? '*' : c);
        }
        return sb.toString();
    }

}
