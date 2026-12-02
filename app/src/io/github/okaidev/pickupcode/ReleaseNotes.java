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
    static final int CURRENT_CODE = 431;
    /** 与 version.properties 的 VERSION_NAME 一致（界面统一带 V 前缀） */
    static final String CURRENT_VERSION = "V4.3.1";

    static final String QQ_GROUP = "901543676";

    /**
     * 本版是否改了 system_server / 短信 Provider 等系统进程代码、**必须重启才生效**。
     *
     * <p>决定「建议重启」卡的分级提醒行为：
     * <ul>
     *   <li>true（关键升级）：用户点掉叉叉后，下次冷启动仍会提醒——属于「重要性高、
     *       值得多次提醒」的场景，直到用户真的重启；</li>
     *   <li>false（一般升级）：点掉叉叉后不再显示，尊重用户的主动关闭。</li>
     * </ul>
     * 4.3.0 改了 SmsProvider 的 hook（去掉 bulkInsert，跑在短信进程），故为 true。
     * 4.3.1 只改了小组件引导（UI 层，App 进程内），不需要重启，故为 false。
     * 以后发版只改这一个字段，不用动提醒逻辑。
     */
    static final boolean NEEDS_REBOOT = false;

    /**
     * 每条 = { 关键标题, 说明 }。标题单独放大加粗，说明保持正文。
     *
     * <p>当前版本 V4.3.0 的要点（随开发进度持续追加，发版前统一排版）：
     * <ol>
     *   <li>取件更准 —— 拼多多通知里带括号的码能认出来；</li>
     *   <li>来源不重复 —— 同一条短信在「完整信息」里只显示一次；</li>
     *   <li>待办也会更新 —— 后来的新信息补进系统待办的空缺项；</li>
     *   <li>历史不重扫 —— 云恢复短信不再把老取件码当新件；</li>
     *   <li>小地方 —— 留白。</li>
     * </ol>
     * 只写用户能感知的价值与功能，不写「闪一下」「弹回桌面」这类开发过程描述。
     * 「更新日志」「QQ 群」不列为更新要点（QQ 群按钮是弹窗常驻入口，另算）。
     */
    static final String[][] HIGHLIGHTS = {
            { "ColorOS 适配", "ColorOS 手机上添加桌面小组件时，引导会显示对应步骤（卡片 → 全部卡片 → 插件）" },
    };

    private ReleaseNotes() { }
}
