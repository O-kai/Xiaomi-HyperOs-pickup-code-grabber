package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.content.ContentValues;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 打赏页（v2.5.0 新增）：
 *  - 展示 assets 内置的收款码合成图（支付宝在上、微信在下，构建期拼接为一张 PNG）
 *  - 页面下方大按钮「保存图片到本地」：API 29+ 写入 Download/（MediaStore，无需存储权限），
 *    旧版本走公共目录直接写（失败时给出说明）
 *  - 打赏纯自愿，不影响任何功能
 */
public class DonateActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // v4.0：先定主题再 setContentView，否则会先按浅色建界面
        UiKit.applyTheme(this);
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(28), dp(24), dp(8));
        root.setBackgroundColor(UiKit.palette(this).bg);

        TextView title = new TextView(this);
        title.setText("打赏作者");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        title.setTextColor(UiKit.INK);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        TextView desc = new TextView(this);
        desc.setText("如果这个模块帮你省去了到处找取件码的麻烦，可以考虑请作者喝杯奶茶～\n"
                + "支付宝 / 微信扫码皆可，金额随意，心意最重要。\n"
                + "打赏纯属自愿，不影响任何功能。");
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        desc.setTextColor(UiKit.INK2);
        desc.setLineSpacing(dp(3), 1.0f);
        desc.setPadding(0, dp(10), 0, dp(12));
        root.addView(desc);

        // 二维码区：左右并排。
        // 原图是竖版，四周有大块纯色留白；只裁掉最外侧的边角空白，
        // 【保留微信绿底 / 支付宝蓝底、顶部品牌提示与底部品牌字样】——
        // 整张收款码的品牌视觉要完整，不能只剩一个白卡片。
        // 卡片上不加「微信 / 支付宝」小标题：原图里已经有品牌字样，重复。
        LinearLayout qrRow = new LinearLayout(this);
        qrRow.setOrientation(LinearLayout.HORIZONTAL);
        qrRow.setPadding(0, dp(4), 0, 0);
        qrRow.addView(qrCard("donate_wechat.png", 0.08f, 0.03f, 0.92f, 0.81f), qCardLp());
        qrRow.addView(qrCard("donate_alipay.jpg", 0.04f, 0.03f, 0.96f, 0.99f), qCardLp());
        root.addView(qrRow);

        TextView hint = new TextView(this);
        hint.setText("长按二维码可保存到相册，或点下方按钮保存到 Download 目录");
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hint.setTextColor(UiKit.INK3);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(10), 0, 0);
        root.addView(hint);

        // v4.4.0：感谢墙。整页已经在 ScrollView 里，直接往内容区追加即可，
        // 不再嵌滚动容器 —— 嵌套 ScrollView 会让手势打架。
        addThanksWall(root);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(root);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(UiKit.palette(this).bg);
        page.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.0f));

        // 页面下方的大按钮：保存到本地
        TextView save = new TextView(this);
        save.setText("保存收款码到本地（Download 目录）");
        save.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        save.setTextColor(UiKit.inkOn(UiKit.palette(this).accent));
        save.setBackgroundColor(UiKit.palette(this).accent);
        save.setPadding(dp(16), dp(14), dp(16), dp(14));
        save.setGravity(Gravity.CENTER);
        save.setOnClickListener(v -> saveQrToDownload());
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        saveLp.setMargins(dp(16), dp(8), dp(16), dp(16));
        save.setLayoutParams(saveLp);
        page.addView(save);

        setContentView(page);
    }

    // ================================================================
    //  感谢墙（v4.4.0）
    // ================================================================

    /**
     * 一笔打赏：金额、日期、留言（可为空）。
     *
     * <p>金额用字符串而不是 int：真机记录里有 6.6 元这类小数，
     * 存成 int 要么丢精度、要么得额外处理格式化，直接存原文最省事也最准。
     */
    private static final class Gift {
        final String amount;
        final String date;
        final String note;

        Gift(String amount, String date, String note) {
            this.amount = amount;
            this.date = date;
            this.note = note;
        }
    }

    /** 一位打赏人：昵称 + 若干笔（按时间倒序，最新的在前） */
    private static final class Supporter {
        final String name;
        final Gift[] gifts;

        Supporter(String name, Gift[] gifts) {
            this.name = name;
            this.gifts = gifts;
        }
    }

    /**
     * 打赏记录（唯一数据源）。
     *
     * <p><b>维护规则</b>：
     * <ol>
     *   <li>昵称照打赏人给的写（含其自行脱敏的 * 号），不用真实姓名；</li>
     *   <li>同一人的多笔合并到同一个 {@link Supporter} 里，按时间倒序；</li>
     *   <li>人之间按「最新一笔」的时间倒序——刚打赏过的人排最前；</li>
     *   <li>金额写原文（含小数，如 "6.6"）；留言为空时那行不显示；</li>
     *   <li>不做「累计金额」——合并后每笔都看得到，累计是多余的。</li>
     * </ol>
     *
     * <p><b>用户提供的原始数据（完整保留，不要删）</b>——展示时可能省略渠道、
     * 把时间精确到日，但这里留全，方便日后回顾或补充：
     *
     * <pre>
     * **阳，支付宝，2026-12-09 22:35:11，5元
     * **煜，支付宝，2026-09-08 03:20:12，5元，"tm这么好的软件怎么不早点告诉我"
     * 625***697，qq红包，2026-09-25 04:50，6.6元，"辛苦，早点休息，中秋快乐"
     * 290***748，微信，2026-09-10 17:05:30，15元，"软件模块NB群友打赏"
     * 279***865，微信，2026-12-04 00:31:39，20元，"大佬，实力不用质疑，给你赞赏哦"
     * </pre>
     *
     * <p>展示规则：渠道不单独上墙（一行空间优先给昵称/金额/日期/留言，
     * 且渠道属转账信息，展示隐私意味更强）；时间只精确到日够用；
     * 留言完整展示、按长度缩放字号并换行，不截断。
     */
    private static final Supporter[] SUPPORTERS = {
            new Supporter("**阳", new Gift[]{
                    new Gift("5", "2026-12-09", "")}),            // 支付宝 22:35:11
            new Supporter("279***865", new Gift[]{
                    new Gift("20", "2026-12-04", "大佬，实力不用质疑，给你赞赏哦")}), // 微信 00:31:39
            new Supporter("625***697", new Gift[]{
                    new Gift("6.6", "2026-09-25", "辛苦，早点休息，中秋快乐")}),      // qq红包 04:50
            new Supporter("290***748", new Gift[]{
                    new Gift("15", "2026-09-10", "软件模块NB群友打赏")}),            // 微信 17:05:30
            new Supporter("**煜", new Gift[]{
                    new Gift("5", "2026-09-08", "tm这么好的软件怎么不早点告诉我")}), // 支付宝 03:20:12
    };

    /**
     * 感谢墙：顶部总数 + 感谢语，接着逐个打赏人，最后一句遗漏提示。
     *
     * <p><b>排版</b>：每笔打赏一行「昵称 | ¥金额 | 日期 | 留言」横向排开。
     * 昵称只在本人第一笔显示，后续笔留同宽空位对齐。
     *
     * <p>留言<b>完整展示、不截断</b>：按字数分级缩放字号（≤12 字 11sp、13-24 字 10sp、
     * 更多 9.5sp），允许换行到最多 4 行。用户明确要求「每一份心意都记下来」，
     * 宁可多占两行，也不能把话截掉。
     */
    private void addThanksWall(LinearLayout root) {
        if (SUPPORTERS == null || SUPPORTERS.length == 0) return;
        UiKit.Palette P = UiKit.palette(this);

        int totalGifts = 0;
        for (Supporter s : SUPPORTERS) totalGifts += s.gifts.length;

        // 顶部总数 + 感谢语合并成一行，避免两行太占地方
        String summary = "已有 " + SUPPORTERS.length + " 位朋友请作者喝过奶茶";
        if (totalGifts > SUPPORTERS.length) summary += "（共 " + totalGifts + " 笔）";
        summary += " · 每一份心意都记下了，谢谢你们";
        TextView head = UiKit.text(this, summary, 12f, P.label);
        head.setLineSpacing(dp(1), 1.05f);
        head.setPadding(0, dp(16), 0, dp(8));
        root.addView(head);

        for (Supporter s : SUPPORTERS) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(12), dp(9), dp(12), dp(9));
            card.setBackground(roundRect(P.cardSoft));

            for (int j = 0; j < s.gifts.length; j++) {
                Gift g = s.gifts[j];

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                // 留言可能换行，整行顶部对齐，避免长留言把昵称/金额拉到垂直居中
                row.setGravity(Gravity.TOP);
                row.setPadding(0, j == 0 ? 0 : dp(6), 0, 0);

                // 昵称列 74dp：真机最长 279***865 共 9 字符需要约 70dp，
                // 留几 dp 给金额间距，否则会显示成「279***865¥20」黏在一起
                TextView name = UiKit.text(this, j == 0 ? s.name : "", 13f, UiKit.INK);
                name.setTypeface(null, Typeface.BOLD);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                name.setLayoutParams(new LinearLayout.LayoutParams(
                        dp(74), LinearLayout.LayoutParams.WRAP_CONTENT));
                row.addView(name);

                TextView amt = UiKit.text(this, "¥" + g.amount, 12.5f, P.accentInk);
                amt.setTypeface(null, Typeface.BOLD);
                amt.setSingleLine(true);
                amt.setLayoutParams(new LinearLayout.LayoutParams(
                        dp(40), LinearLayout.LayoutParams.WRAP_CONTENT));
                row.addView(amt);

                TextView date = UiKit.text(this, g.date, 10.5f, UiKit.INK3);
                date.setSingleLine(true);
                date.setLayoutParams(new LinearLayout.LayoutParams(
                        dp(72), LinearLayout.LayoutParams.WRAP_CONTENT));
                row.addView(date);

                // 留言：完整显示，按字数分级缩放字号，最多 4 行，不省略
                String noteText = g.note == null ? "" : g.note.trim();
                if (!noteText.isEmpty()) {
                    float sp = noteText.length() <= 12 ? 11f
                            : noteText.length() <= 24 ? 10f : 9.5f;
                    TextView note = UiKit.text(this, noteText, sp, UiKit.INK3);
                    note.setMaxLines(4);              // 兜底：极端长留言也不至于撑爆页面
                    note.setLineSpacing(dp(1), 1.05f);
                    note.setPadding(dp(4), 0, 0, 0);
                    note.setLayoutParams(new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    row.addView(note);
                }

                card.addView(row);
            }

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(6), 0, 0);
            root.addView(card, lp);
        }

        // 底部：漏记找回的话术。措辞轻、把责任揽在自己身上，别让人觉得被忽视。
        TextView missing = UiKit.text(this,
                "如果有小伙伴打赏了却没出现在这里，欢迎找作者补上 —— 可能是我遗漏了",
                11f, UiKit.INK3);
        missing.setLineSpacing(dp(2), 1.05f);
        missing.setPadding(0, dp(14), 0, dp(4));
        root.addView(missing);
    }

    /**
     * 单个收款码卡片：裁掉原图四周多余的纯色留白后等比显示。
     *
     * <p>裁剪只去掉边缘空白，<b>保留完整品牌视觉</b>——微信绿底、支付宝蓝底、
     * 顶部「推荐使用…」与底部品牌字样都在。曾经裁成纯白卡片只留码，
     * 用户反馈「场景不合适」，收款码的品牌背景本身就是可信度的一部分。
     *
     * <p>裁剪只作用于「显示」；{@link #saveQrToDownload()} 保存的是 assets 原图，
     * 用户拿到的仍是完整收款码，不影响扫码。
     *
     * @param cropL/cropT/cropR/cropB 裁剪区占原图宽高的比例（0~1）
     */
    private LinearLayout qrCard(String asset,
                                float cropL, float cropT, float cropR, float cropB) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(6), dp(10), dp(6), dp(10));
        card.setBackground(roundRect(UiKit.palette(this).cardSoft));

        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        // 卡片宽度撑满可用空间；高度 240dp（比原先的正方形 190dp 更高），
        // 让保留品牌背景的竖图也能放大显示，码更清晰。
        int w = Math.max(dp(120), (getResources().getDisplayMetrics().widthPixels - dp(96)) / 2);
        int h = dp(240);
        img.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        try {
            InputStream is = getAssets().open(asset);
            Bitmap src = BitmapFactory.decodeStream(is);
            is.close();
            if (src != null) {
                int l = (int) (src.getWidth() * cropL);
                int t = (int) (src.getHeight() * cropT);
                int r = (int) (src.getWidth() * cropR);
                int b = (int) (src.getHeight() * cropB);
                Bitmap cropped = Bitmap.createBitmap(src, l, t,
                        Math.max(1, r - l), Math.max(1, b - t));
                img.setImageBitmap(cropped);
            } else {
                img.setBackgroundColor(UiKit.palette(this).cardSoft);
            }
        } catch (Throwable t) {
            img.setBackgroundColor(UiKit.palette(this).cardSoft);
        }
        card.addView(img);
        return card;
    }

    /** 两个卡片等宽、各留间距 */
    private LinearLayout.LayoutParams qCardLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        return lp;
    }

    /** 圆角背景（用于卡片容器） */
    private android.graphics.drawable.Drawable roundRect(String color) {
        android.graphics.drawable.GradientDrawable gd =
                new android.graphics.drawable.GradientDrawable();
        gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        gd.setColor(Color.parseColor(color));
        gd.setCornerRadius(dp(14));
        return gd;
    }

    private TextView errorLabel(String msg) {
        TextView err = new TextView(this);
        err.setText("" + msg);
        err.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        err.setTextColor(UiKit.DANGER);
        err.setPadding(0, dp(8), 0, dp(8));
        return err;
    }

    /** 保存两张收款码到 Download（API 29+ 走 MediaStore，无需存储权限） */
    private void saveQrToDownload() {
        int ok = saveOne("donate_wechat.png", "取件码助手_微信收款码.png");
        int ok2 = saveOne("donate_alipay.jpg", "取件码助手_支付宝收款码.jpg");
        if (ok > 0 && ok2 > 0) {
            toast("已保存到 Download 目录\n（打赏随意，心意最重要）");
        } else if (ok + ok2 > 0) {
            toast("已保存 1 张到 Download 目录");
        } else {
            toast("保存失败，请检查存储权限");
        }
    }

    /** 保存单张资源图到 Download，返回 1 成功 / 0 失败 */
    private int saveOne(String asset, String name) {
        try {
            InputStream is = getAssets().open(asset);
            Bitmap bmp = BitmapFactory.decodeStream(is);
            is.close();
            if (bmp == null) return 0;
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "image/png");
                cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS);
                Uri uri = getContentResolver().insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return 0;
                OutputStream os = getContentResolver().openOutputStream(uri);
                bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                os.close();
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS);
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, name);
                FileOutputStream fos = new FileOutputStream(f);
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                fos.close();
            }
            return 1;
        } catch (Throwable t) {
            return 0;
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    /** v4.0.0：接受 int 颜色（用于跟随配色的强调色等） */
    private android.graphics.drawable.Drawable roundRect(int color) {
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        gd.setColor(color);
        gd.setCornerRadius(dp(14));
        return gd;
    }

    private int dp(int v) {

        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }
}
