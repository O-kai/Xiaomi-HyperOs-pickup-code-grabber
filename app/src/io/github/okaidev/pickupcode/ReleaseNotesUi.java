package io.github.okaidev.pickupcode;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 更新日志 / 本次更新弹窗（2026-12-31 从 LauncherActivity 拆出）。
 *
 * <p>只展示 {@link ReleaseNotes#HIGHLIGHTS} 当前版本的要点：一屏、不滚动；
 * 点任意处关闭，点公众号行复制公众号名。从首页版本号位置展开、关闭时收回。
 */
final class ReleaseNotesUi {

    private ReleaseNotesUi() {
    }

    static void show(LauncherActivity a, View headerSub, boolean auto) {
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);

        // 软件公众号放在第一眼就能看见的位置（与设置页 / 更多选项一致）
        LinearLayout wechat = UiKit.row(a, a.P, R.drawable.ic_chat, "软件公众号",
                "微信搜索：欧锴的宝藏屋", a.copyPill(a::copyWechatOfficial));
        wechat.setOnClickListener(v2 -> a.copyWechatOfficial());
        wrap.addView(wechat);

        wrap.addView(UiKit.divider(a, a.P));

        // 只放当前版本要点、一屏显示完、不滚动。
        // 标题一行、说明紧接着下一行，全部左对齐 —— 不做左右两列（对不齐、显得乱）。
        for (String[] h : ReleaseNotes.HIGHLIGHTS) {
            LinearLayout item = new LinearLayout(a);
            item.setOrientation(LinearLayout.VERTICAL);

            TextView key = UiKit.text(a, h[0], 15f, a.P.accentInk);
            key.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            item.addView(key);

            TextView detail = UiKit.text(a, h[1], 12.5f, UiKit.INK2);
            detail.setLineSpacing(a.dp(3), 1f);
            detail.setPadding(0, a.dp(4), 0, 0);
            item.addView(detail);

            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ilp.setMargins(0, a.dp(10), 0, 0);
            wrap.addView(item, ilp);

            if (h != ReleaseNotes.HIGHLIGHTS[ReleaseNotes.HIGHLIGHTS.length - 1]) {
                View sep = new View(a);
                sep.setBackgroundColor(a.P.line);
                LinearLayout.LayoutParams splp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 1);
                splp.setMargins(0, a.dp(9), 0, 0);
                wrap.addView(sep, splp);
            }
        }

        final android.app.Dialog[] holder = new android.app.Dialog[1];
        holder[0] = UiKit.dialog(a, a.P, R.drawable.ic_sparkle,
                auto ? "本次更新" : "更新日志",
                ReleaseNotes.CURRENT_VERSION + " · 点首屏版本号可随时回看",
                wrap, 0);
        final android.app.Dialog dlg = holder[0];

        if (dlg != null) {
            android.view.Window w = dlg.getWindow();
            if (w != null) {
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT);
                w.setGravity(Gravity.CENTER);
                // contentView 默认贴在 decor 顶部；把整张卡片放到真正的屏幕中央
                android.view.View decor = w.getDecorView();
                android.view.View content = decor.findViewById(android.R.id.content);
                if (content instanceof ViewGroup) {
                    ViewGroup cg = (ViewGroup) content;
                    if (cg.getChildCount() > 0) {
                        android.view.View child = cg.getChildAt(0);
                        ViewGroup.LayoutParams clp = child.getLayoutParams();
                        // UiKit.dialog 的外层容器高度是 MATCH_PARENT，
                        // 改 layoutParams.gravity 没用 —— 要改容器自身的 gravity。
                        if (child instanceof LinearLayout) {
                            ((LinearLayout) child).setGravity(Gravity.CENTER_VERTICAL);
                        }
                        if (clp instanceof android.widget.FrameLayout.LayoutParams) {
                            ((android.widget.FrameLayout.LayoutParams) clp).gravity = Gravity.CENTER;
                            child.setLayoutParams(clp);
                        }
                    }
                }
            }

            // 从首页版本号那里展开；关闭时收回到版本号。
            // 注意：必须缩放【整张白色卡片】，不能只缩放内容 ——
            // 只缩内容的话卡片不动，看着就不像从版本号长出来。
            final android.view.View[] card = { null };
            if (w != null) {
                android.view.View content = w.getDecorView().findViewById(android.R.id.content);
                if (content instanceof ViewGroup) {
                    ViewGroup outer = (ViewGroup) content;
                    if (outer.getChildCount() > 0 && outer.getChildAt(0) instanceof ViewGroup) {
                        ViewGroup shell = (ViewGroup) outer.getChildAt(0);
                        if (shell.getChildCount() > 0) card[0] = shell.getChildAt(0);
                    }
                }
            }

            Runnable playOpen = () -> {
                if (!dlg.isShowing() || card[0] == null) return;
                int[] p1 = new int[2], p2 = new int[2];
                if (headerSub != null) headerSub.getLocationOnScreen(p1);
                card[0].getLocationOnScreen(p2);
                // headerSub 本身是 MATCH_PARENT 宽，它的中心就是屏幕中心 ——
                // 用它会「只往上缩」。版本号文字在左边缘，取文字中心。
                float verX = p1[0] + a.dp(36);
                float verY = p1[1] + (headerSub == null ? 0 : headerSub.getHeight() / 2f);
                float curX = p2[0] + card[0].getWidth() / 2f;
                float curY = p2[1] + card[0].getHeight() / 2f;
                card[0].setPivotX(card[0].getWidth() / 2f);
                card[0].setPivotY(card[0].getHeight() / 2f);
                card[0].setScaleX(0.06f);
                card[0].setScaleY(0.06f);
                card[0].setAlpha(0f);
                card[0].setTranslationX(verX - curX);
                card[0].setTranslationY(verY - curY);
                card[0].animate().scaleX(1f).scaleY(1f).alpha(1f)
                        .translationX(0f).translationY(0f)
                        .setDuration(280)
                        .setInterpolator(new android.view.animation.DecelerateInterpolator(1.3f))
                        .start();
            };
            if (card[0] != null) card[0].post(playOpen);

            final boolean[] closing = { false };
            Runnable closeWithAnim = () -> {
                if (closing[0]) return;
                closing[0] = true;
                if (card[0] == null) {
                    if (dlg.isShowing()) dlg.dismiss();
                    return;
                }
                int[] p1 = new int[2], p2 = new int[2];
                if (headerSub != null) headerSub.getLocationOnScreen(p1);
                card[0].getLocationOnScreen(p2);
                float verX = p1[0] + a.dp(36);
                float verY = p1[1] + (headerSub == null ? 0 : headerSub.getHeight() / 2f);
                float curX = p2[0] + card[0].getWidth() / 2f;
                float curY = p2[1] + card[0].getHeight() / 2f;
                card[0].animate().scaleX(0.06f).scaleY(0.06f).alpha(0f)
                        .translationX(verX - curX).translationY(verY - curY)
                        .setDuration(200)
                        .setInterpolator(new android.view.animation.AccelerateInterpolator())
                        .withEndAction(() -> {
                            if (dlg.isShowing()) dlg.dismiss();
                        }).start();
            };

            // 点内容任意处关闭（QQ 群那一行有自己的监听，不会误关）
            wrap.setOnClickListener(v2 -> closeWithAnim.run());
            // 卡片外面：把窗口撑成全屏，未被子 View 消费的点击都算「点空白」
            if (w != null) {
                w.getDecorView().setOnTouchListener((vv, ev) -> {
                    if (ev.getActionMasked() == android.view.MotionEvent.ACTION_DOWN) {
                        vv.performClick();
                        closeWithAnim.run();
                        return true;
                    }
                    return false;
                });
            }
        }
    }
}
