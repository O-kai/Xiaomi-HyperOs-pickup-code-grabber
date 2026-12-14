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

        // 二维码区：左右并排（微信 | 支付宝），一眼看清两个收款方式
        // 相比原先上下堆叠的大图，并排后无需滚动即可扫到
        LinearLayout qrRow = new LinearLayout(this);
        qrRow.setOrientation(LinearLayout.HORIZONTAL);
        qrRow.setPadding(0, dp(4), 0, 0);
        qrRow.addView(qrCard("微信", "donate_wechat.png"), qCardLp());
        qrRow.addView(qrCard("支付宝", "donate_alipay.jpg"), qCardLp());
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
     * <p>渠道（支付宝 / 微信 / qq红包）不单独展示：一行的空间优先给昵称、
     * 金额、日期、留言；渠道属于转账信息，展示出来隐私意味更强。
     * 来源只记在下面注释里备查。
     *
     * <p>2026-12-14 首批 5 条，按时间倒序。来源：支付宝 ×2、微信 ×2、qq红包 ×1。
     */
    private static final Supporter[] SUPPORTERS = {
            new Supporter("**阳", new Gift[]{
                    new Gift("5", "2026-12-09", "")}),            // 支付宝 22:35
            new Supporter("279***865", new Gift[]{
                    new Gift("20", "2026-12-04", "大佬，实力不用质疑，给你赞赏哦")}), // 微信
            new Supporter("625***697", new Gift[]{
                    new Gift("6.6", "2026-09-25", "辛苦，早点休息，中秋快乐")}),      // qq红包
            new Supporter("290***748", new Gift[]{
                    new Gift("15", "2026-09-10", "软件模块NB群友打赏")}),            // 微信
            new Supporter("**煜", new Gift[]{
                    new Gift("5", "2026-09-08", "tm这么好的软件怎么不早点告诉我")}), // 支付宝
    };

    /**
     * 感谢墙：顶部一句总数 + 逐个打赏人。
     *
     * <p><b>排版（v4.4.0 收拢）</b>：每笔打赏压到<b>一行</b>——
     * 「昵称 | ¥金额 | 日期 | 留言」横向排开。昵称只在本人第一笔显示，
     * 后续笔留同宽空位对齐，所以多笔的人不再额外占一整行名字。
     *
     * <p>原来一个人单笔要占三行（名字 / 金额日期 / 留言），太占地方；
     * 现在单笔一行、两笔两行，页面短了大半。留言过长时单行截断（省略号），
     * 不换行——换行就又回到"一笔占两行"了。
     */
    private void addThanksWall(LinearLayout root) {
        if (SUPPORTERS == null || SUPPORTERS.length == 0) return;
        UiKit.Palette P = UiKit.palette(this);

        int totalGifts = 0;
        for (Supporter s : SUPPORTERS) totalGifts += s.gifts.length;

        // 顶部总数：人少时不冷清，多笔时补一句笔数
        String summary = "已有 " + SUPPORTERS.length + " 位朋友请作者喝过奶茶";
        if (totalGifts > SUPPORTERS.length) summary += "，共 " + totalGifts + " 笔";
        TextView head = UiKit.text(this, summary, 13f, P.label);
        head.setPadding(0, dp(16), 0, dp(6));
        root.addView(head);

        for (Supporter s : SUPPORTERS) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            // 上下内边距从 12dp 收到 9dp，配合单行排版进一步压高度
            card.setPadding(dp(12), dp(9), dp(12), dp(9));
            card.setBackground(roundRect(P.cardSoft));

            for (int j = 0; j < s.gifts.length; j++) {
                Gift g = s.gifts[j];

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, j == 0 ? 0 : dp(6), 0, 0);

                // 昵称列固定宽度：第一笔写名字，后续笔留空但占位，保证金额/日期对齐
                TextView name = UiKit.text(this, j == 0 ? s.name : "", 13f, UiKit.INK);
                name.setTypeface(null, Typeface.BOLD);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                        dp(78), LinearLayout.LayoutParams.WRAP_CONTENT);
                name.setLayoutParams(nlp);
                row.addView(name);

                // 金额是重点，强调色加粗；固定宽度让日期列对齐
                TextView amt = UiKit.text(this, "¥" + g.amount, 12.5f, P.accentInk);
                amt.setTypeface(null, Typeface.BOLD);
                LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                        dp(40), LinearLayout.LayoutParams.WRAP_CONTENT);
                amt.setLayoutParams(alp);
                row.addView(amt);

                TextView date = UiKit.text(this, g.date, 10.5f, UiKit.INK3);
                date.setSingleLine(true);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        dp(72), LinearLayout.LayoutParams.WRAP_CONTENT);
                date.setLayoutParams(dlp);
                row.addView(date);

                // 留言占剩余宽度，单行截断；没有留言就不加这个控件
                String noteText = g.note == null ? "" : g.note.trim();
                if (!noteText.isEmpty()) {
                    TextView note = UiKit.text(this, noteText, 11f, UiKit.INK3);
                    note.setSingleLine(true);
                    note.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    note.setPadding(dp(4), 0, 0, 0);
                    LinearLayout.LayoutParams nlp2 = new LinearLayout.LayoutParams(
                            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    note.setLayoutParams(nlp2);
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

        TextView tail = UiKit.text(this, "每一份心意都记下了，谢谢你们", 11.5f, UiKit.INK3);
        tail.setPadding(0, dp(12), 0, dp(4));
        root.addView(tail);
    }

    /** 单个收款码卡片：标签 + 等比二维码（左右各占一半宽度） */
    private LinearLayout qrCard(String label, String asset) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(6), dp(12), dp(6), dp(12));
        card.setBackground(roundRect(UiKit.palette(this).cardSoft));

        TextView tag = new TextView(this);
        tag.setText(label);
        tag.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tag.setTextColor(UiKit.INK);
        tag.setTypeface(null, android.graphics.Typeface.BOLD);
        tag.setPadding(0, 0, 0, dp(8));
        card.addView(tag);

        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        // 按卡片宽度等比缩放，避免大图撑破布局 / 小图糊掉
        int w = Math.max(dp(120), (getResources().getDisplayMetrics().widthPixels - dp(96)) / 2);
        img.setLayoutParams(new LinearLayout.LayoutParams(w, w));
        try {
            InputStream is = getAssets().open(asset);
            Bitmap bmp = BitmapFactory.decodeStream(is);
            is.close();
            if (bmp != null) {
                img.setImageBitmap(bmp);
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
