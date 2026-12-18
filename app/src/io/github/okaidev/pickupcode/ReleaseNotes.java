package io.github.okaidev.pickupcode;

/**
 * 更新日志的唯一数据源（v4.2.0 起）。
 *
 * <p>用户明确要求：**不显示历史版本、不出现上下滑动**。所以这里只保留当前版本，
 * 内容压到一屏；历史版本的来龙去脉写在 CHANGELOG.md 里，不在弹窗里堆叠。
 *
 * <p>发版时只改三处：
 * <ol>
 *   <li>{@link #CURRENT_CODE} / {@link #CURRENT_VERSION}；</li>
 *   <li>{@link #HIGHLIGHTS} —— 只写关键改动，不关键的合并成最后一句；</li>
 *   <li>version.properties 的两个字段（独立写，不推导）。</li>
 * </ol>
 *
 * <h3>持续迭代的维护规则（2026-11-27 用户明确要求）</h3>
 * 更新日志不是发版前突击写的一次性文档，而是**开发过程中持续累积**的产出：
 * <ol>
 *   <li><b>边做边记</b>：每完成一个用户可感知的改动，就往 {@link #HIGHLIGHTS} 加一条，
 *       不用等发版。这样手机上随时装机，点开版本号就能看到当前版本走到哪了；</li>
 *   <li><b>一条一个价值</b>：写「用户能感知什么」，不写「改了哪个类/哪个正则」；
 *       技术细节进 CHANGELOG.md，弹窗只放结论；</li>
 *   <li><b>控制条数</b>：最多五条 —— 多了要滚动，用户明确说不要滚动。
 *       超出时把同类项合并，最后一条「小地方」兜住零散改进并留白；</li>
 *   <li><b>顺序按价值</b>：最大的更新放第一条，不按改代码的时间排；</li>
 *   <li><b>收尾排版</b>：发版前统一润色用词，但内容在开发过程中就已经齐了，
 *       不是到最后一刻才补。</li>
 * </ol>
 */
final class ReleaseNotes {

    /** 与 version.properties 的 VERSION_CODE 一致 */
    static final int CURRENT_CODE = 441;
    /** 与 version.properties 的 VERSION_NAME 一致（界面统一带 V 前缀） */
    static final String CURRENT_VERSION = "V4.4.0.dev";

    static final String QQ_GROUP = "901543676";

    /**
     * 每条 = { 关键标题, 说明 }。标题单独放大加粗，说明保持正文。
     *
     * <p>当前为开发期（V4.4.0.dev，基于 4.4.0 之后的修复）；
     * 随开发进度持续追加，发版前按结算结果统一排版。
     */
    static final String[][] HIGHLIGHTS = {
            { "努比亚记事本修复", "正文 XML 写回后保持应用可写权限；同一包裹只按未勾选项判重，补全不会误改已完成项" },
            { "Obsidian 修复", "按货柜聚合不再写出双复选框；已完成项不参与分组与判重，清理同时识别 [X]" },
            { "写入更稳", "修复 Shell 尾分号导致的语法错误；XML / Markdown 写入保持原子替换与并发锁" },
    };

    private ReleaseNotes() { }
}
