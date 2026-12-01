package io.github.okaidev.pickupcode;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 提取规则模型（v2.8.0 规则热更新）：
 * 支持从 JSON 序列化/反序列化，并编译生成所有正则模式对象。
 */
public class ExtractorRules {

    public int version = 1;
    /**
     * v4.2.1：规则内容的定稿时间（ISO 8601，带时区）。
     * 同版本号但内容不同时，用它仲裁「本地 vs 云端」哪份更新——见 RuleIntegrity。
     * 缺失时按最旧处理（向后兼容老版本规则文件）。
     */
    public String updatedAt = "";
    public int minAppVersionCode = 280;
    public String description = "内置默认规则集";

    public List<String> featureWords = new ArrayList<>();
    public List<String> actionWords = new ArrayList<>();
    public List<String> keywordAnchors = new ArrayList<>();
    public List<String> byWords = new ArrayList<>();
    // v4 码形状：横线簇【必须含至少一个横线】——杜绝裸数字被当成取件码（6折/189/1064）
    // 首段形态：字母-数字（M-2）｜字母+数字（D4）｜纯数字（109）
    /**
     * 默认码形正则（v4.0 起由构建脚本从 rules/rules.json 生成）。
     *
     * <p>一段 = 可带 1-2 字母前缀的数字字段（CC3 / M-2 / 1023），也允许纯字母段（a）。
     * 纯字母段只能出现在中间，且后面必须跟数字段——这样 e-mail、订单号一类的文本
     * 不会因为「字母-字母」被当成取件码（回归用例 036-038 锁住这一点）。
     */
    public static final String DEFAULT_DASH_PATTERN = GeneratedRules.DASH_PATTERN;
    /** 默认「字母+数字」码形（无横线簇时的兜底），同样来自 rules/rules.json。 */
    public static final String DEFAULT_ALNUM_PATTERN = GeneratedRules.ALNUM_PATTERN;

    public String dashPatternStr = DEFAULT_DASH_PATTERN;
    public String alnumPatternStr = DEFAULT_ALNUM_PATTERN;
    public List<String> placePrefixes = new ArrayList<>();
    public List<String> placeSuffixes = new ArrayList<>();
    /**
     * 地点成色否决词（v13 规则集新增）：捕获到的"地点"里出现这些词，说明它是半句话而不是门店名。
     *
     * <p>实测反例：「取货码Z-99001，您的包裹已到店」会被夹取成「您的包裹已到店」——
     * 含「包裹」「您的」的绝不可能是门店名。
     *
     * <p>为什么放进规则而不是写死在代码里：这类词是真实反馈驱动的，会持续补充。
     * 写死在代码里每加一个词都要发版；放进规则后改 JSON 就能热更新。
     */
    public List<String> placeRejectWords = new ArrayList<>();
    /** 地点成色：以这些字开头的不是地点（「请到店领取」的「请到店」） */
    public List<String> placeNoisePrefixes = new ArrayList<>();
    /** 地点成色：捕获结果末尾的动词，判否前先剥掉（「店领取」→「店」） */
    public List<String> placeTailVerbs = new ArrayList<>();
    /** 地点成色：剥掉尾部动词后只剩这些泛称，就不是地点（「店」「站」「柜」） */
    public List<String> placeGenericWords = new ArrayList<>();
    /**
     * 尾段噪声词（v13 从 {@code looksLikePlace} 里搬出来）：
     * 含地点后缀词但同时也含这些词，说明是隐私/营销文案而不是地址。
     */
    public List<String> placeTailNoiseWords = new ArrayList<>();
    /**
     * 强负向词：命中即判「非取件短信」——但仅在【无强锚点】时生效
     * （强锚点 = 出现取件码/取货码… 或 凭/出示+合法码形）。
     * 这样「超时收0.50元3.00元封顶」（柜机超时收费说明）不会误杀真正的取件短信。
     */
    public List<String> negativeKeywords = new ArrayList<>();
    /** 排除后缀（数字后紧跟这些字 → 不是取件码）：号/栋/楼/元/折/天/小时/格… */
    public List<String> excludeTailWords = new ArrayList<>();
    /**
     * 可分隔的尾词短语：码与它之间允许有空格/逗号等分隔符。
     *
     * <p>v4.0 v8 规则集新增。原先 excludeTailWords 要求紧邻（码后必须直接跟该词），
     * 于是「取件码 33-2-1188 暂未生成」这种带空格的写法漏过闸门——
     * 而这条短信里的码其实还没生效，抓进去只会给用户添一条假待办。
     * 这类语义词单独成表，避免把既有的「紧邻尾词」语义改宽。
     */
    public List<String> excludeTailPhrases = new ArrayList<>();
    /** 排除前缀（这些词后紧跟的数字 → 不是取件码）：超/满/单号/订单/运单… */
    public List<String> excludeHeadWords = new ArrayList<>();
    /** 「凭/出示+码」之后允许出现的引导字（决定 B 层是否命中，如「至同兴…取件」） */
    public List<String> byLookaheadWords = new ArrayList<>();
    /** 追加特征词（不替换内置词表，供热更新扩充新驿站品牌） */
    public List<String> extraFeatureWords = new ArrayList<>();
    /**
     * 「纯状态通知」短语：命中即整条判定为不是取件短信（v9 规则集新增）。
     *
     * <p>为什么需要单独一张表：电商平台会推「商品待取件提醒」「订单发货通知」
     * 「商品派送通知」这类消息——它们含「取件／快递／驿站」等特征词，
     * 但**根本不给取件凭据**，只是告诉你「有件了／在送了」。
     * 用特征词表拦不住（这些词真的出现在正文里），用 negativeKeywords 也不行
     * （那只在弱兜底阶段生效，且要求无强锚点）。
     *
     * <p>所以单独做一层「整条短信级别」的否决：命中这里任何一个短语，
     * 就直接当作非取件短信，不进提取、不进错题本、不写待办、不发通知。
     *
     * <p>词条刻意用**带平台的完整标题**（「商品待取件提醒」而不是「待取件提醒」）：
     * 「待取件提醒」是菜鸟驿站真实取件短信的常见标题，绝不能整条排除。
     */
    public List<String> notifyOnlyPhrases = new ArrayList<>();

    // 编译后的 Pattern 缓存
    public transient Pattern patternKeyword;
    public transient Pattern patternBy;
    public transient Pattern patternAnyToken;
    public transient Pattern patternFeature;
    public transient Pattern patternAction;
    public transient Pattern patternDashShape;
    public transient Pattern patternAlnumShape;
    public transient Pattern patternPlace;
    /** v2：地点回退策略（前缀+后缀词表匹配） */
    public transient Pattern patternPlaceFallback;
    /** v3/v4：负向排除正则（无强锚点时命中即整体阻断） */
    public transient Pattern patternNegative;
    /** v9：纯状态通知正则（命中即整条不是取件短信） */
    public transient Pattern patternNotifyOnly;
    /** v4：URL 区间（其中的数字一律不是取件码） */
    public transient Pattern patternUrl;
    /** v4：掩码手机号（如 159****6739） */
    public transient Pattern patternMaskedPhone;
    /** v4：「码…到/至…取」夹取型（地点+动作双确认） */
    public transient Pattern patternCodeToTake;
    /** v13：地点尾部动词（`[领取…]+$`），null 表示不剥离 */
    public transient Pattern patternPlaceTailVerb;

    /**
     * 内置默认规则集。
     *
     * <p>v4.0 起：默认规则的唯一事实源是 <code>rules/rules.json</code>，
     * 构建时由 <code>generateRules</code> 任务生成 <code>GeneratedRules</code>。
     * 本类不再手工维护词表副本——之前手工写死的 createDefault() 是三副本中最容易漏改的一处，
     * 漏改后系统进程（system_server / telephony）会一直跑旧规则，而界面完全看不出异常。
     *
     * <p>这里不经过 JSON 解析：JVM 单元测试用的 android.jar 里 org.json 只是空壳，
     * 内置默认走 JSON 会让离线回归直接失效。
     */
    public static ExtractorRules createDefault() {
        ExtractorRules r = new ExtractorRules();
        r.version = GeneratedRules.VERSION;
        r.updatedAt = GeneratedRules.UPDATED_AT;
        r.minAppVersionCode = GeneratedRules.MIN_APP_VERSION_CODE;
        r.description = GeneratedRules.DESCRIPTION;
        r.dashPatternStr = GeneratedRules.DASH_PATTERN;
        r.alnumPatternStr = GeneratedRules.ALNUM_PATTERN;
        r.featureWords = asList(GeneratedRules.FEATURE_WORDS);
        r.actionWords = asList(GeneratedRules.ACTION_WORDS);
        r.keywordAnchors = asList(GeneratedRules.KEYWORD_ANCHORS);
        r.byWords = asList(GeneratedRules.BY_WORDS);
        r.byLookaheadWords = asList(GeneratedRules.BY_LOOKAHEAD_WORDS);
        r.placePrefixes = asList(GeneratedRules.PLACE_PREFIXES);
        r.placeSuffixes = asList(GeneratedRules.PLACE_SUFFIXES);
        r.placeRejectWords = asList(GeneratedRules.PLACE_REJECT_WORDS);
        r.placeNoisePrefixes = asList(GeneratedRules.PLACE_NOISE_PREFIXES);
        r.placeTailVerbs = asList(GeneratedRules.PLACE_TAIL_VERBS);
        r.placeGenericWords = asList(GeneratedRules.PLACE_GENERIC_WORDS);
        r.placeTailNoiseWords = asList(GeneratedRules.PLACE_TAIL_NOISE_WORDS);
        r.negativeKeywords = asList(GeneratedRules.NEGATIVE_KEYWORDS);
        r.excludeTailWords = asList(GeneratedRules.EXCLUDE_TAIL_WORDS);
        r.excludeTailPhrases = asList(GeneratedRules.EXCLUDE_TAIL_PHRASES);
        r.excludeHeadWords = asList(GeneratedRules.EXCLUDE_HEAD_WORDS);
        r.extraFeatureWords = asList(GeneratedRules.EXTRA_FEATURE_WORDS);
        r.notifyOnlyPhrases = asList(GeneratedRules.NOTIFY_ONLY_PHRASES);
        r.compile();
        return r;
    }

    /** 数组常量 -> 可变列表（词表在 compile() 后不再改动） */
    private static List<String> asList(String[] arr) {
        List<String> list = new ArrayList<>();
        if (arr != null) {
            for (String s : arr) {
                if (s != null && !s.isEmpty()) list.add(s);
            }
        }
        return list;
    }

    public static ExtractorRules fromJson(String jsonStr) throws Exception {
        JSONObject obj = new JSONObject(jsonStr);
        ExtractorRules r = new ExtractorRules();
        r.version = obj.optInt("version", 1);
        r.updatedAt = obj.optString("updatedAt", "");
        r.minAppVersionCode = obj.optInt("minAppVersionCode", 280);
        r.description = obj.optString("description", "");

        r.featureWords = jsonArrayToList(obj.optJSONArray("featureWords"));
        r.actionWords = jsonArrayToList(obj.optJSONArray("actionWords"));
        r.keywordAnchors = jsonArrayToList(obj.optJSONArray("keywordAnchors"));
        r.byWords = jsonArrayToList(obj.optJSONArray("byWords"));

        r.dashPatternStr = obj.optString("dashPattern", r.dashPatternStr);
        r.alnumPatternStr = obj.optString("alnumPattern", r.alnumPatternStr);

        r.placePrefixes = jsonArrayToList(obj.optJSONArray("placePrefixes"));
        r.placeSuffixes = jsonArrayToList(obj.optJSONArray("placeSuffixes"));
        r.negativeKeywords = jsonArrayToList(obj.optJSONArray("negativeKeywords"));

        // v3.1.0：三个「不能为空」的词表在此做兜底，与下面 excludeTail/Head 的处理方式一致。
        // compile() 里已改为对空表抛异常（防止规则损坏后门禁失效），
        // 这里先回落到内置默认，避免一个手滑的空数组就让整份热更规则被拒。
        ExtractorRules fallback = createDefault();
        if (r.featureWords == null || r.featureWords.isEmpty()) {
            r.featureWords = fallback.featureWords;
        }
        if (r.placeSuffixes == null || r.placeSuffixes.isEmpty()) {
            r.placeSuffixes = fallback.placeSuffixes;
        }
        if (r.placePrefixes == null || r.placePrefixes.isEmpty()) {
            r.placePrefixes = fallback.placePrefixes;
        }

        // ===== v4 新增字段：缺失时回落到内置默认（保证老 rules.json 也能安全加载）=====
        List<String> tail = jsonArrayToList(obj.optJSONArray("excludeTailWords"));
        r.excludeTailWords = tail.isEmpty() ? fallback.excludeTailWords : tail;
        List<String> tailPhrases = jsonArrayToList(obj.optJSONArray("excludeTailPhrases"));
        r.excludeTailPhrases = tailPhrases.isEmpty() ? fallback.excludeTailPhrases : tailPhrases;
        List<String> head = jsonArrayToList(obj.optJSONArray("excludeHeadWords"));
        r.excludeHeadWords = head.isEmpty() ? fallback.excludeHeadWords : head;
        List<String> byLook = jsonArrayToList(obj.optJSONArray("byLookaheadWords"));
        r.byLookaheadWords = byLook.isEmpty() ? fallback.byLookaheadWords : byLook;
        r.extraFeatureWords = jsonArrayToList(obj.optJSONArray("extraFeatureWords"));
        r.notifyOnlyPhrases = jsonArrayToList(obj.optJSONArray("notifyOnlyPhrases"));

        // ===== v13 新增字段：地点成色词表，缺失时回落到内置默认 =====
        // 老规则（v12 及以前）没有这几个字段，必须能安全加载——回落到编译内置的那份，
        // 行为与加字段之前完全一致。
        List<String> placeReject = jsonArrayToList(obj.optJSONArray("placeRejectWords"));
        r.placeRejectWords = placeReject.isEmpty() ? fallback.placeRejectWords : placeReject;
        List<String> placeNoisePre = jsonArrayToList(obj.optJSONArray("placeNoisePrefixes"));
        r.placeNoisePrefixes = placeNoisePre.isEmpty() ? fallback.placeNoisePrefixes : placeNoisePre;
        List<String> placeTailVerb = jsonArrayToList(obj.optJSONArray("placeTailVerbs"));
        r.placeTailVerbs = placeTailVerb.isEmpty() ? fallback.placeTailVerbs : placeTailVerb;
        List<String> placeGeneric = jsonArrayToList(obj.optJSONArray("placeGenericWords"));
        r.placeGenericWords = placeGeneric.isEmpty() ? fallback.placeGenericWords : placeGeneric;
        List<String> placeTailNoise = jsonArrayToList(obj.optJSONArray("placeTailNoiseWords"));
        r.placeTailNoiseWords = placeTailNoise.isEmpty() ? fallback.placeTailNoiseWords : placeTailNoise;

        r.compile();
        return r;
    }

    public String toJson() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("version", version);
            obj.put("updatedAt", updatedAt == null ? "" : updatedAt);
            obj.put("minAppVersionCode", minAppVersionCode);
            obj.put("description", description);

            obj.put("featureWords", listToJsonArray(featureWords));
            obj.put("actionWords", listToJsonArray(actionWords));
            obj.put("keywordAnchors", listToJsonArray(keywordAnchors));
            obj.put("byWords", listToJsonArray(byWords));

            obj.put("dashPattern", dashPatternStr);
            obj.put("alnumPattern", alnumPatternStr);

            obj.put("placePrefixes", listToJsonArray(placePrefixes));
            obj.put("placeSuffixes", listToJsonArray(placeSuffixes));
            obj.put("placeRejectWords", listToJsonArray(placeRejectWords));
            obj.put("placeNoisePrefixes", listToJsonArray(placeNoisePrefixes));
            obj.put("placeTailVerbs", listToJsonArray(placeTailVerbs));
            obj.put("placeGenericWords", listToJsonArray(placeGenericWords));
            obj.put("placeTailNoiseWords", listToJsonArray(placeTailNoiseWords));
            obj.put("negativeKeywords", listToJsonArray(negativeKeywords));
            obj.put("excludeTailWords", listToJsonArray(excludeTailWords));
            obj.put("excludeTailPhrases", listToJsonArray(excludeTailPhrases));
            obj.put("excludeHeadWords", listToJsonArray(excludeHeadWords));
            obj.put("byLookaheadWords", listToJsonArray(byLookaheadWords));
            obj.put("extraFeatureWords", listToJsonArray(extraFeatureWords));
            obj.put("notifyOnlyPhrases", listToJsonArray(notifyOnlyPhrases));

            return obj.toString(2);
        } catch (Throwable t) {
            return "{}";
        }
    }

    public void compile() {
        String dash = dashPatternStr;
        String alnum = alnumPatternStr;

        // A: 关键词锚定正则
        // v6.1：锚点与码之间的分隔符补上「-」。
        // 实测【包裹待签收【取件码-6-4-3009】…】——横线直接连在「取件码」后面，
        // 原分隔符类不含「-」，于是把横线一起抓进捕获组得到 "-6-4-3009"，
        // 形状校验判为非法而丢弃，整条短信静默漏抓。
        String kwOr = String.join("|", keywordAnchors);
        // v13：分隔符类补上全角/半角圆括号。拼多多真机通知写的是
        // 「请凭取件码（1-3-0924）及时取件」，旧分隔符表里有【】「」《》却没有 ()（），
        // TierA 锚定不到码；一旦通知标题同时是「商品待取件提醒」（notifyOnlyPhrases 命中），
        // Tier0 一票否决，连 TierD 弱兜底都跑不到，整条漏抓。
        String pKw = "(?:" + kwOr + ")[为是：:\\s]*[\"'“”「」《》【】\\[\\]（）()\\s\\-—–]*"
                + "([A-Za-z0-9-]{3,20}(?:\\s*[,，、;；]\\s*[A-Za-z0-9-]{3,20})*)";
        patternKeyword = Pattern.compile(pKw);

        // B: 凭/出示 + 码（后接引导字由 byLookaheadWords 驱动，如「凭552577至…取件」）
        // v10：一条短信多个码。「请凭1-3-1257, 2-4-0274等取件码」这种写法，
        // 锚点在码前面、码之间用顿号/逗号分隔、末尾用「等」收口——
        // 原来只捕获一个 token，后面的码全丢。改成抓码簇再逐个拆。
        String byOr = String.join("|", byWords);
        String lookOr = byLookaheadWords == null || byLookaheadWords.isEmpty()
                ? "到去取领取票至"
                : String.join("", byLookaheadWords);
        String codeAtom = "(?:" + dash + "|" + alnum + ")";
        String pBy = "(?:" + byOr + ")[\\s\"'“”「」《》【】\\[\\]]*"
                + "(" + codeAtom + "(?:\\s*[,，、;；]\\s*" + codeAtom + ")*)"
                + "(?=[\\s\"'“”「」《》【】\\[\\]，。,]|[等均都]|[" + lookOr + "]|$)";
        patternBy = Pattern.compile(pBy);

        // C: 全文候选 token
        // v6.1：前向断言原本是 (?<![A-Za-z0-9-])，把「取件码-6-4-3009」里的 6-4-3009
        // 也排除了——因为它前面紧邻分隔用的横线。现改为「前面不能是字母数字」，
        // 横线只作为码内分隔符看待；后向保持原样（后面不能再接码字符）。
        // 安全性：URL/单号/手机号等仍由 isExcludedToken 做语义排除。
        String pAny = "(?<![A-Za-z0-9])(" + dash + "|" + alnum + ")(?![A-Za-z0-9-])";
        patternAnyToken = Pattern.compile(pAny);

        // 特征词 = 内置词表 + 热更新追加词
        StringBuilder feat = new StringBuilder(String.join("|", featureWords));
        if (extraFeatureWords != null && !extraFeatureWords.isEmpty()) {
            feat.append("|").append(String.join("|", extraFeatureWords));
        }
        // v3.1.0：特征词表为空时不能放行。
        // Pattern.compile("") 会变成「匹配一切」，Tier0 门禁就此消失——
        // 实测此时「您的收货码为654321」「您的停车码为223344」「缴费凭证号882311」
        // 这类完全无关的短信都会被提出来，且 hasFeatureWords 对每条短信都返回 true，
        // 把错题本灌满无关短信。更糟的是冒烟测试只跑 extractWithRules、不测门禁语义，
        // 实测 runSmokeTest 在这种情况下仍返回 true（拦不住）。
        // 因此这里直接抛异常：fromJson 会失败 → 调用方回退到内置默认规则（安全方向）。
        if (feat.length() == 0) {
            throw new IllegalArgumentException("featureWords 与 extraFeatureWords 不能同时为空"
                    + "（否则 Tier0 特征门禁会失效，退化成匹配一切）");
        }
        patternFeature = Pattern.compile(feat.toString());
        patternAction = Pattern.compile(String.join("|", actionWords));

        patternDashShape = Pattern.compile(dash);
        patternAlnumShape = Pattern.compile("^" + alnum + "$");

        // v4：URL 区间 / 掩码手机号 / 「码…到…取」夹取型
        patternUrl = Pattern.compile("https?://\\S+");
        patternMaskedPhone = Pattern.compile("1[3-9]\\d\\*{2,}\\d{2,4}");
        patternCodeToTake = Pattern.compile(
                "(?<![A-Za-z0-9-])(" + dash + "|" + alnum + ")(?![A-Za-z0-9-])[^，。；]{0,4}?(?:到|至)[^，。；]{2,30}?取");

        // 地点提取正则（v2 双策略）：
        // 策略1（首选，来自用户洞察）："到/至……取" 动词夹取——地点天然被两个动词包住，
        //   不依赖结尾词表，任意结尾（门面房/小平房/文化广场东侧…）都能吃进来；
        // 策略2（回退）：旧"前缀+后缀词"匹配，策略1 未命中时兜底。
        String preOr = String.join("|", placePrefixes);
        String sufOr = String.join("|", placeSuffixes);
        // v3.1.0：前后缀词表任一为空时，策略2 会退化成 (?:)(...)(?:)，
        // 即「匹配任意 2~30 个汉字」——短信里随便一段中文都会被当成地点。
        // 与 featureWords 同理，这里直接拒绝加载，让规则回落到内置默认。
        if (placeSuffixes == null || placeSuffixes.isEmpty()) {
            throw new IllegalArgumentException("placeSuffixes 不能为空"
                    + "（否则地点回退策略会退化成匹配任意中文）");
        }
        String pPlaceSqueeze = "(?:已到达|到达|已到|到|至)([\\u4e00-\\u9fa5A-Za-z0-9]{2,30}?)(?=取|领取|取件|取货|，|。|,|$)";
        String pPlaceSuffix = "(?:" + preOr + ")([\\u4e00-\\u9fa5A-Za-z0-9]{2,30}?(?:" + sufOr + "))";
        patternPlace = Pattern.compile(pPlaceSqueeze);
        patternPlaceFallback = Pattern.compile(pPlaceSuffix);

        // v13：地点尾部动词的正则（「店领取」→「店」）。
        // 空表时置 null 表示不剥离——绝不能编译出 "[]+$" 这种非法或放行一切的正则。
        if (placeTailVerbs != null && !placeTailVerbs.isEmpty()) {
            StringBuilder cls = new StringBuilder();
            for (String v : placeTailVerbs) {
                if (v == null || v.isEmpty()) continue;
                for (char c : v.toCharArray()) {
                    // 转义字符类里的元字符，避免规则写坏导致整份规则加载失败
                    if ("\\]^-".indexOf(c) >= 0) cls.append('\\');
                    cls.append(c);
                }
            }
            patternPlaceTailVerb = (cls.length() == 0)
                    ? null : Pattern.compile("[" + cls + "]+$");
        } else {
            patternPlaceTailVerb = null;
        }

        if (negativeKeywords != null && !negativeKeywords.isEmpty()) {
            patternNegative = Pattern.compile(String.join("|", negativeKeywords));
        } else {
            patternNegative = null;
        }
        // v9：纯状态通知（电商发货/派送/待取件提醒）——整条否决，不参与后续提取
        if (notifyOnlyPhrases != null && !notifyOnlyPhrases.isEmpty()) {
            patternNotifyOnly = Pattern.compile(String.join("|", notifyOnlyPhrases));
        } else {
            patternNotifyOnly = null;
        }
    }

    private static List<String> jsonArrayToList(JSONArray arr) {
        List<String> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i);
                if (s != null && !s.isEmpty()) list.add(s);
            }
        }
        return list;
    }

    private static JSONArray listToJsonArray(List<String> list) {
        JSONArray arr = new JSONArray();
        if (list != null) {
            for (String s : list) arr.put(s);
        }
        return arr;
    }
}
