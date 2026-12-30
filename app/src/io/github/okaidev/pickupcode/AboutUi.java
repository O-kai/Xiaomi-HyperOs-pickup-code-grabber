package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.graphics.Typeface;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 版本信息 / 用户协议 / 关于模块 弹窗（P2-5 拆分：从 LauncherActivity 独立出来）。
 */
final class AboutUi {

    private AboutUi() { }

    static void showVersion(Activity a, UiKit.Palette P, String msg, Runnable openRepo) {
        UiKit.dialog(a, P, R.drawable.ic_box, "项目版本信息", msg, null,
                UiKit.primary("知道了", null),
                UiKit.ghost("项目仓库", openRepo));
    }

    static void showAgreement(Activity a, UiKit.Palette P, Runnable openLicense) {
        UiKit.dialog(a, P, R.drawable.ic_file, "用户协议与隐私说明",
                AppTexts.AGREEMENT, null,
                UiKit.primary("我知道了", null),
                UiKit.ghost("完整协议", openLicense));
    }

    static void showAbout(Activity a, UiKit.Palette P, String versionLabel,
                          Runnable onAgreement, Runnable onChangelog) {
        // v4.1.0：作者与版本固定在顶部，只有「合作者」列表滚动。
        LinearLayout head = new LinearLayout(a);
        head.setOrientation(LinearLayout.VERTICAL);

        TextView ver = UiKit.text(a, "取件码助手 " + versionLabel, 15.5f, UiKit.INK);
        ver.setTypeface(null, Typeface.BOLD);
        head.addView(ver);

        TextView desc = UiKit.text(a,
                "自动提取快递取件码，写入系统待办，并在 App 内留一份可查的记录",
                12.5f, UiKit.INK3);
        desc.setLineSpacing(UiKit.dp(a, 2), 1.05f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(0, UiKit.dp(a, 6), 0, 0);
        head.addView(desc, dlp);

        TextView platforms = UiKit.text(a,
                "支持 HyperOS / MIUI · ColorOS · MagicOS · Flyme",
                12f, UiKit.INK3);
        platforms.setLineSpacing(UiKit.dp(a, 2), 1.05f);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.setMargins(0, UiKit.dp(a, 4), 0, 0);
        head.addView(platforms, plp);

        TextView authorTag = UiKit.text(a, "作者", 11.5f, P.label);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.setMargins(0, UiKit.dp(a, 14), 0, UiKit.dp(a, 4));
        head.addView(authorTag, alp);

        TextView authorName = UiKit.text(a, "欧锴（O-kai）", 16f, P.accentInk);
        authorName.setTypeface(null, Typeface.BOLD);
        head.addView(authorName);

        TextView authorRole = UiKit.text(a, "项目发起与主要开发", 12f, UiKit.INK3);
        authorRole.setPadding(UiKit.dp(a, 18), UiKit.dp(a, 3), 0, 0);
        head.addView(authorRole);

        TextView coTag = UiKit.text(a, "合作者", 11.5f, P.label);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, UiKit.dp(a, 14), 0, UiKit.dp(a, 3));
        head.addView(coTag, clp);

        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        for (int k = 0; k < AppTexts.CREDITS.length; k++) {
            String[] c = AppTexts.CREDITS[k];
            addCredit(a, P, list, k + 1, c[0], c[1], c[2]);
        }

        TextView tail = UiKit.text(a, AppTexts.ABOUT_TAIL, 12f, UiKit.INK3);
        tail.setLineSpacing(UiKit.dp(a, 3), 1.05f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, UiKit.dp(a, 12), 0, 0);
        list.addView(tail, tlp);

        UiKit.dialog(a, P, R.drawable.ic_info, "关于模块",
                null, head, list, 46,
                UiKit.primary("知道了", null),
                UiKit.ghost("用户协议", onAgreement),
                UiKit.ghost("更新日志", onChangelog));
    }

    /** 关于页里的一条合作者：名字独占一行并加粗，职责与说明缩进到下一行。 */
    private static void addCredit(Activity a, UiKit.Palette P, LinearLayout parent,
                                  int no, String name, String role, String detail) {
        TextView line = UiKit.text(a, no + ". " + name + " · " + role, 13.5f, UiKit.INK);
        line.setTypeface(null, Typeface.BOLD);
        line.setLineSpacing(UiKit.dp(a, 2), 1.05f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, UiKit.dp(a, 8), 0, 0);
        parent.addView(line, lp);

        TextView sub = UiKit.text(a, detail, 12f, UiKit.INK3);
        sub.setLineSpacing(UiKit.dp(a, 3), 1.05f);
        sub.setPadding(UiKit.dp(a, 18), UiKit.dp(a, 2), 0, 0);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        parent.addView(sub, slp);
    }
}
