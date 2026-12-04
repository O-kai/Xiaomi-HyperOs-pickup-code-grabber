package io.github.okaidev.pickupcode;

/**
 * 通知钩子自检的协议常量（v4.3.1）。
 *
 * <p>为什么单独一个类：这套标记要在三个地方用——App 侧发通知（{@link Diagnostics}）、
 * system_server 侧认标记（{@link NotiHook} / {@link NotiRelay}）、Provider 侧落探针
 * （{@link TodoProvider}）。前两个依赖 Xposed API、后一个依赖 Room，
 * 而离线回归只给 android.jar，两边都得写替身。常量放在这个<b>零依赖</b>的类里，
 * 回归链靠 {@code -sourcepath} 直接编到它，不必再往两套替身清单里加东西。
 */
final class NotiSelfTest {

    private NotiSelfTest() { }

    /** 通知正文里的自检标记，后面跟一次性随机 token */
    static final String PREFIX = "PICKUP-SELFTEST:";

    /** 回执落盘的文件名（App 私有 files 目录，只存 token，不进提取链路） */
    static final String FILE = "noti_selftest.json";

    /** 自检通知的渠道与通知 id：MIN 级、不响不弹，几秒后撤销 */
    static final String CHANNEL_ID = "pickup_selftest";
    static final String CHANNEL_NAME = "自检（静默）";
    static final int NOTI_ID = 0x5E1F;
}
