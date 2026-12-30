package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 统一弹窗套件（P2-5 拆分：从 UiKit 独立出来；UiKit 保留同名入口转调）。
 */
final class UiDialog {
    private UiDialog() { }

    /** 基础弹窗：iconRes 为 0 表示不显示图标；message 为 null 时用 contentView 作为正文 */
    public static Dialog dialog(Activity a, UiKit.Palette p, int iconRes, String title, String message,
                                View contentView, UiKit.Action... actions) {
        return dialog(a, p, iconRes, title, message, contentView, 0, actions);
    }

    /**
     * 长内容弹窗：正文区限制为屏幕高度的 contentPct%（内容再长也能滚动查看）；
     * contentPct 为 0 表示按内容自适应。
     */
    public static Dialog dialog(Activity a, UiKit.Palette p, int iconRes, String title, String message,
                                View contentView, int contentPct, UiKit.Action... actions) {
        return dialog(a, p, iconRes, title, message, null, contentView, contentPct, actions);
    }

    /**
     * 带「固定头部」的长内容弹窗（v4.1.0）。
     *
     * <p>{@code headerView} 放在滚动区<b>外面</b>，跟着标题一起固定；
     * 只有 {@code contentView} 会滚。这样滚动条只覆盖真正能滚的那一块，
     * 不会莫名其妙从顶部一个不可滚的开关旁边开始。
     */
    public static Dialog dialog(Activity a, UiKit.Palette p, int iconRes, String title, String message,
                                View headerView, View contentView, int contentPct, UiKit.Action... actions) {
        Dialog d = new Dialog(a);
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(UiKit.dp(a, 22), UiKit.dp(a, 10), UiKit.dp(a, 22), UiKit.dp(a, 10));

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.bg(p.card, a, 14));
        card.setElevation(UiKit.dp(a, 1));
        card.setPadding(UiKit.dp(a, 20), UiKit.dp(a, 18), UiKit.dp(a, 20), UiKit.dp(a, 16));

        // 标题行（图标 + 标题）
        if (title != null || iconRes != 0) {
            LinearLayout head = new LinearLayout(a);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            if (iconRes != 0) {
                ImageView iv = UiKit.icon(a, iconRes, 22, p.accentInk);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(UiKit.dp(a, 22), UiKit.dp(a, 22));
                lp.setMargins(0, 0, UiKit.dp(a, 10), 0);
                iv.setLayoutParams(lp);
                head.addView(iv);
            }
            TextView t = UiKit.text(a, title == null ? "" : title, 17f, UiKit.INK);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            head.addView(t);
            card.addView(head);
        }

        // 正文
        // v4.5：原来 message 与 contentView 是 else-if 关系——只要传了 message，
        // contentView 就会被静默丢弃（自定义来源弹窗的输入框因此不显示）。
        // 改为两者都可以同时存在：先文字说明，再自定义内容。
        if (message != null && !message.isEmpty()) {
            TextView m = UiKit.text(a, message, 13.5f, UiKit.INK2);
            m.setLineSpacing(UiKit.dp(a, 4), 1.0f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, UiKit.dp(a, 12), 0, 0);
            card.addView(m, lp);
        }
        if (headerView != null) {
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            hlp.setMargins(0, UiKit.dp(a, 12), 0, 0);
            if (headerView.getParent() instanceof ViewGroup) {
                ((ViewGroup) headerView.getParent()).removeView(headerView);
            }
            card.addView(headerView, hlp);
        }
        if (contentView != null) {
            ScrollView sc = new ScrollView(a);
            sc.setClipToPadding(false);
            // v4.6：contentView 可能已经被 addView 到别的容器（调用方常先塞进一个
            // LinearLayout 再传进来）。若已有父容器，必须先 detach，
            // 否则 ScrollView.addView 会抛
            // IllegalStateException: The specified child already has a parent
            // ——这正是「用户自定义规则 → 编辑」闪退的根因。
            if (contentView.getParent() instanceof ViewGroup) {
                ((ViewGroup) contentView.getParent()).removeView(contentView);
            }
            sc.addView(contentView);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, UiKit.dp(a, 12), 0, 0);
            if (contentPct > 0) {
                lp.height = a.getResources().getDisplayMetrics().heightPixels * contentPct / 100;
            }
            sc.setLayoutParams(lp);
            card.addView(sc);
        }

        // 动作按钮行
        if (actions != null && actions.length > 0) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, UiKit.dp(a, 18), 0, UiKit.dp(a, 2));
            row.setLayoutParams(rlp);
            for (UiKit.Action act : actions) {
                TextView btn = UiKit.text(a, act.label, 14f, act.primary ? p.onAccent : p.accentInk);
                btn.setGravity(Gravity.CENTER);
                btn.setTypeface(null, Typeface.BOLD);
                btn.setPadding(UiKit.dp(a, 10), UiKit.dp(a, 11), UiKit.dp(a, 10), UiKit.dp(a, 11));
                btn.setBackground(act.primary
                        ? UiKit.bg(p.accent, a, 8)
                        : UiKit.bg(0x00000000, a, 8));
                btn.setOnClickListener(v -> {
                    if (act.autoDismiss) d.dismiss();
                    if (act.run != null) act.run.run();
                });
                row.addView(btn, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, act.primary ? 1.25f : 1f));
            }
            card.addView(row);
        }

        wrap.addView(card);
        d.setContentView(wrap);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(0x00000000));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setDimAmount(0.45f);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        d.show();
        return d;
    }

    /** 简短信息弹窗（单个「知道了」） */
    public static Dialog info(Activity a, UiKit.Palette p, int iconRes, String title, String message) {
        return dialog(a, p, iconRes, title, message, null, UiKit.primary("知道了", null));
    }

    /** 单选列表弹窗（替代系统 setSingleChoiceItems）：圆点用强调色描边 */
    public static Dialog chooser(Activity a, UiKit.Palette p, int iconRes, String title,
                                CharSequence[] items, int checked, java.util.function.IntConsumer onPick) {
        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        Dialog[] holder = new Dialog[1];
        for (int i = 0; i < items.length; i++) {
            final int idx = i;
            boolean on = i == checked;
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, UiKit.dp(a, 12), 0, UiKit.dp(a, 12));

            TextView dot = UiKit.text(a, "", 12f, p.accent);
            dot.setBackground(on
                    ? UiKit.bg(p.accent, a, 999)
                    : UiKit.bg(0x00000000, a, 999, p.muteInk, 1.8f));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(UiKit.dp(a, 20), UiKit.dp(a, 20));
            dlp.setMargins(0, 0, UiKit.dp(a, 13), 0);
            row.addView(dot, dlp);
            if (on) {
                // 选中：用内嵌白点表示（实心圆 + 白环）
                dot.setBackground(UiKit.bg(p.accent, a, 999));
                dot.setLayoutParams(dlp);
            }

            TextView label = UiKit.text(a, items[i].toString(), 14.5f, on ? UiKit.INK : UiKit.INK2);
            if (on) label.setTypeface(null, Typeface.BOLD);
            row.addView(label, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (i > 0) {
                View line = UiKit.divider(a, p);
                list.addView(line);
            }
            row.setOnClickListener(v -> {
                if (onPick != null) onPick.accept(idx);
                if (holder[0] != null) holder[0].dismiss();
            });
            list.addView(row);
        }
        holder[0] = dialog(a, p, iconRes, title, null, list, UiKit.ghost("取消", null));
        return holder[0];
    }

}
