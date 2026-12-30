package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

/**
 * 外部链接与反馈渠道（P2-5 拆分：从 LauncherActivity 独立出来）。
 * 所有入口仍在 LauncherActivity 保留同名私有方法转调，行为不变。
 */
final class AppLinks {

    static final String REPO_URL = "https://github.com/O-kai/Xiaomi-HyperOs-pickup-code-grabber";
    static final String ISSUES_URL = REPO_URL + "/issues";
    static final String COOLAPK_URL = "https://coolapk.com/u/1222904";
    static final String CHANGELOG_URL = REPO_URL + "/blob/main/CHANGELOG.md";
    /** 夸克网盘分享页（国内用户的更新下载渠道；由作者提供链接，填入此处即可） */
    static final String QUARK_URL = "https://pan.quark.cn/s/0f6549448079";
    static final String QQ_GROUP = "901543676";
    static final String WECHAT_OFFICIAL = "欧锴的宝藏屋";

    private AppLinks() { }

    static void openUrl(Activity a, String url) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            Toast.makeText(a, "未找到可用的浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    static void copyQqGroup(Activity a) {
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("qq_group", QQ_GROUP));
            Toast.makeText(a, "群号已复制：" + QQ_GROUP + "\n进群请备注「取件码助手」", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(a, "复制失败，群号：" + QQ_GROUP, Toast.LENGTH_SHORT).show();
        }
    }

    static void copyWechatOfficial(Activity a) {
        final String name = WECHAT_OFFICIAL;
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("wechat_official", name));
            Toast.makeText(a, "已复制公众号：" + name + "\n微信搜索即可关注", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(a, "复制失败，公众号：" + name, Toast.LENGTH_SHORT).show();
        }
    }

    static void openQuarkDownload(Activity a) {
        String url = QUARK_URL == null ? "" : QUARK_URL.trim();
        if (url.isEmpty()) {
            Toast.makeText(a, "夸克网盘链接暂未配置", Toast.LENGTH_SHORT).show();
            return;
        }
        openUrl(a, url);
    }

    static void copyQuarkLink(Activity a) {
        String url = QUARK_URL == null ? "" : QUARK_URL.trim();
        if (url.isEmpty()) {
            Toast.makeText(a, "夸克网盘链接暂未配置", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("quark_share", url));
            Toast.makeText(a, "链接已复制：" + url, Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(a, "复制失败：" + url, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 反馈渠道选择（排查向导失败时的出口）。
     * 留 QQ 群、公众号和酷安三个；不再提供 GitHub Issues 入口。
     */
    static void showFeedbackChannels(Activity a, UiKit.Palette p) {
        UiKit.chooser(a, p, R.drawable.ic_chat, "联系作者",
                new CharSequence[]{
                        "QQ 群：" + QQ_GROUP + "（复制群号）",
                        "公众号：" + WECHAT_OFFICIAL + "（复制名称）",
                        "酷安（开发者主页）"
                }, -1, which -> {
                    if (which == 0) copyQqGroup(a);
                    else if (which == 1) copyWechatOfficial(a);
                    else openUrl(a, COOLAPK_URL);
                });
    }
}
