package io.github.okaidev.pickupcode;

import android.content.Context;

/**
 * 待办内容与来源的纯文本规则（P2-5 拆分：从 TodoWriter 独立出来）。
 * 不碰 IO / root，便于离线单测；TodoWriter 保留同名入口转调。
 */
public final class TodoContent {

    private TodoContent() { }

    private static final String PREFS = "dedup";

    /** 黑名单默认关键词（唯一来源） */
    public static final String DEFAULT_BLACKLIST = "12306,验证码,余额,充值,账单,银行,优惠券,退订";

    /** 模板模式：0=极简（仅取件码） 1=完整（默认） 2=自定义模板 */
    public static final int MODE_MIN = 0;
    public static final int MODE_FULL = 1;
    public static final int MODE_CUSTOM = 2;

    /** 自定义模板的默认内容（也是「完整」模式的实际写法） */
    public static final String TPL_DEFAULT = "取件码 {code}｜{source}｜{place}｜{time}";

    /** 黑名单：正文含任一关键词则跳过（默认常见误报词） */
    public static boolean isBlacklisted(Context ctx, String body) {
        if (body == null || body.isEmpty()) return false;
        String list = ctx == null ? DEFAULT_BLACKLIST
                : ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("blacklist", DEFAULT_BLACKLIST);
        if (list == null || list.isEmpty()) return false;
        for (String kw : list.split("[,，、;；\\s]+")) {
            if (kw.isEmpty()) continue;
            if (body.contains(kw)) return true;
        }
        return false;
    }

    static String tail(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= max ? s : s.substring(s.length() - max);
    }

    /** 简单 SQL 单引号转义 */
    public static String escape(String s) {
        if (s == null) return "";
        return s.replace("'", "''").replace("\0", "");
    }

    /** 去重集合容量淘汰：按插入序移除最旧指纹（保持既有 500 条上限行为，便于离线单测）。 */
    static void trimSeen(java.util.Set<String> seen, int max) {
        while (seen.size() > max) {
            java.util.Iterator<String> it = seen.iterator();
            it.next();
            it.remove();
        }
    }

    /** 按模板构建待办内容 */
    public static String buildContent(int mode, String customTpl, String code, String source, String place, String time) {
        switch (mode) {
            case MODE_MIN:
                return code;
            case MODE_CUSTOM:
                String tpl = customTpl == null || customTpl.isEmpty() ? TPL_DEFAULT : customTpl;
                return tpl.replace("{code}", code)
                        .replace("{source}", source)
                        .replace("{place}", place)
                        .replace("{time}", time);
            case MODE_FULL:
            default:
                return "取件码 " + code + "｜" + source + "｜" + place + "｜" + time;
        }
    }

    /** 笔记标题（ColorOS rich_notes 的 summary_title 展示用）：取内容首个「｜」前的短句 */
    public static String buildTitle(String code, String content) {
        if (content == null) return code;
        int cut = content.indexOf('｜');
        String t = cut > 0 ? content.substring(0, cut) : content;
        return t.length() > 40 ? t.substring(0, 40) : t;
    }

    /** 取短信中的括号品牌名（限 12 字以内防误吃正文括号）；无则 null */
    static String bracketBrand(String text, char open, char close) {
        int l = text.indexOf(open);
        if (l < 0) return null;
        int r = text.indexOf(close, l + 1);
        if (r <= l) return null;
        String inner = text.substring(l + 1, r).trim();
        if (inner.isEmpty() || inner.length() > 12) return null;
        // 排除明显不是品牌名的内容（含数字/网址/标点的多半是正文）
        if (inner.contains("http") || inner.contains("www.")) return null;
        // v6.1：括号里含数字 → 是取件码/编号之类的正文，不是品牌名。
        // 实测「包裹待签收【取件码-7-7-6622】，手机号已加密…」——
        // 原逻辑把「取件码-7-7-6622」整个当成来源写进待办。
        // 品牌名（菜鸟驿站/兔喜生活/驿小哥…）不会含数字，这条判据足够安全。
        for (int i = 0; i < inner.length(); i++) {
            if (Character.isDigit(inner.charAt(i))) return null;
        }
        return inner;
    }

    /** 来源识别（v2.9.1 重构 / v4 增强，来自用户洞察）：
     *  策略1（首选）：取短信开头的括号品牌名——真实来源就是它
     *               （同时支持全角【】与半角[]，欢猫驿站/兔喜生活等新品牌零规则自动支持）
     *  策略2（回退）：无括号时按正文关键字判定 */
    public static String resolveSource(String sender, String body) {
        String t = (body == null ? "" : body);
        // v13：通知通道优先按包名判定，且必须放在括号品牌之前。
        // 淘宝通知正文以「【订单物流】」开头——那不是品牌名，是通知标题；
        // 若先走括号策略就会把来源写成「订单物流」，而不是用户要的「淘宝通知」。
        if (sender != null && sender.startsWith("通知:")) {
            return AppLabels.notiSource(sender.substring(3));
        }
        // 策略1a：全角【】品牌名（限 12 字以内防误吃正文括号）
        String brand = bracketBrand(t, '【', '】');
        if (brand != null) return brand;
        // 策略1b：半角 [] 品牌名（部分驿站短信用 [兔喜生活] 形式）
        brand = bracketBrand(t, '[', ']');
        if (brand != null) return brand;
        // 策略2：关键字回退
        if (t.contains("妈妈驿站")) return "妈妈驿站";
        if (t.contains("兔喜")) return "兔喜生活";
        if (t.contains("申通")) return "申通快递";
        if (t.contains("圆通")) return "圆通速递";
        if (t.contains("中通")) return "中通快递";
        if (t.contains("顺丰") || t.contains("SF")) return "顺丰速运";
        if (t.contains("京东")) return "京东快递";
        if (t.contains("极兔")) return "极兔速递";
        if (t.contains("韵达")) return "韵达快递";
        if (t.contains("邮政") || t.contains("EMS")) return "中国邮政";
        if (t.contains("丰巢") || t.contains("柜")) return "丰巢快递柜";
        if (t.contains("菜鸟") || t.contains("驿站")) return "菜鸟驿站";
        // v6.1：识别不出来源时不再回显发送方号码。
        // 号码（1069888877 之类）对用户没有任何意义，写进待办只是噪音；
        // 按「识别不到就不显示」的原则统一显示「—」。
        return "—";
    }

    /** 地点提取（委托 PickupExtractor 动态规则引擎处理） */
    public static String extractPlace(String body) {
        return PickupExtractor.extractPlace(null, body);
    }

    /** 【推荐】地点提取，显式携带发送方（用户规则指定地点时需同一套号码匹配） */
    public static String extractPlace(String sender, String body) {
        return PickupExtractor.extractPlace(sender, body);
    }

    /** 简单 SQL 单引号转义（供 NotesBackend 组 SQL 用） */
    public static String sqlEscapePub(String s) {
        return sqlEscape(s);
    }

    private static String sqlEscape(String s) {
        if (s == null) return "";
        return s.replace("'", "''").replace("\0", "");
    }    /** 取件码入参白名单（新增后端在做文件/SQL 拼接前的统一防线） */
    public static boolean isValidCode(String s) {
        if (s == null) return false;
        String c = s.trim();
        // 至少含一个字母/数字：拒绝 "---" 这类只有横线的串（2026-12-31 审批收紧）。
        return c.length() >= 3 && c.length() <= 20
                && c.matches("(?=.*[A-Za-z0-9])[A-Za-z0-9-]{3,20}");
    }

    /** 文件里是否已有一条承载同一个取件码的任务行（按码而非整行比对，时间戳会变） */
    static boolean containsSameCode(String fileText, String content) {
        if (fileText == null || content == null || content.trim().isEmpty()) return false;
        String code = ObsidianBackend.firstCode(content);
        for (String raw : fileText.split("\n")) {
            String s = raw.trim();
            if (!(s.startsWith(ObsidianBackend.TODO.trim()) || s.startsWith(ObsidianBackend.DONE.trim()))) {
                continue;
            }
            // 按「带边界的取件码」比对：4-9626 是 16-4-9626 的子串，
            // 用 contains 会把新包裹判成「已存在」而根本不写。
            if (code.isEmpty() ? s.contains(content.trim()) : ObsidianBackend.containsCode(s, code)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Obsidian 文件里是否还有一条**承载该取件码的未完成任务行**。
     *
     * <p>早先是「文件里含这个码 且 文件里有 {@code - [ ]}」，两个条件互不相干：
     * 别的任务行 + 别处出现的码就能骗过它，于是真的新包裹会被判成「已有」而不写。</p>
     */
    static boolean fileHasOpenTask(String fileText, String code) {
        if (fileText == null || code == null || code.trim().isEmpty()) return false;
        for (String raw : fileText.split("\n")) {
            String s = raw.trim();
            if (!s.startsWith(ObsidianBackend.TODO.trim())) continue;
            if (ObsidianBackend.containsCode(s, code)) return true;
        }
        return false;
    }

}
