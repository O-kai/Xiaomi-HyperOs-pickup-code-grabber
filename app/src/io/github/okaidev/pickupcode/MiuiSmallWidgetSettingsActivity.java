package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 2×2 负一屏小组件的说明 / 添加步骤页（添加未成功时的落点，也方便查看当前规格）。 */
public class MiuiSmallWidgetSettingsActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        UiKit.applyTheme(this);
        super.onCreate(savedInstanceState);
        UiKit.Palette P = UiKit.palette(this);
        getWindow().setStatusBarColor(P.bg);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(P.bg);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(14), dp(14), dp(20), dp(10));
        TextView back = UiKit.text(this, "‹", 30f, P.navInk);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(10), 0, dp(10), dp(4));
        back.setOnClickListener(v -> finish());
        header.addView(back);
        TextView title = UiKit.text(this, "负一屏小组件", 21f, P.navInk);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(header);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setPadding(dp(18), dp(4), dp(18), dp(24));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        sv.addView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        TextView intro = UiKit.text(this,
                "2×2 小组件固定显示「取件码」标题和最新一条待取件码；多条待取时下方会提示总数。"
                        + "主题、透明度与配色跟随负一屏大组件。",
                12.5f, P.muteInk);
        intro.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.setMargins(dp(4), dp(4), dp(4), dp(12));
        box.addView(intro, ilp);

        // 小型示例卡片
        LinearLayout preview = new LinearLayout(this);
        preview.setOrientation(LinearLayout.VERTICAL);
        preview.setGravity(Gravity.CENTER_VERTICAL);
        preview.setPadding(dp(14), dp(12), dp(14), dp(12));
        preview.setBackground(UiKit.bg(0xFF2B2B2B, this, 16));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.widget_mark_dark);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(dp(16), dp(16));
        mlp.setMargins(0, 0, dp(5), 0);
        row.addView(mark, mlp);
        row.addView(UiKit.text(this, "取件码", 13f, 0xFFF6F1E8));
        preview.addView(row);
        TextView code = UiKit.text(this, "16-4-8862", 22f, 0xFFF6F1E8);
        code.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        code.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(10), 0, 0);
        preview.addView(code, clp);
        TextView hint = UiKit.text(this, "共 3 件待取", 10f, 0x99F6F1E8);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, dp(6), 0, 0);
        preview.addView(hint, hlp);
        box.addView(preview, UiKit.cardLp(this, 0f));

        TextView stepsTitle = UiKit.text(this, "添加到负一屏", 13f, P.navInk);
        stepsTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(dp(4), dp(18), dp(4), dp(6));
        box.addView(stepsTitle, slp);
        TextView steps = UiKit.text(this,
                "1. 在桌面长按「取件码助手」图标 → 点「添加负一屏小组件」\n"
                        + "2. 系统确认框点允许，组件会先落到桌面\n"
                        + "3. 回到桌面，长按这个组件并拖到负一屏上松手",
                12.5f, P.muteInk);
        steps.setLineSpacing(dp(4), 1f);
        box.addView(steps, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView done = UiKit.text(this, "知道了", 13.5f, P.accentInk);
        done.setGravity(Gravity.CENTER);
        done.setTypeface(null, Typeface.BOLD);
        done.setPadding(0, dp(12), 0, dp(12));
        done.setBackground(UiKit.bg(P.chipBg, this, 12));
        done.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(0, dp(20), 0, 0);
        box.addView(done, dlp);
    }

    private int dp(float v) {
        return UiKit.dp(this, v);
    }
}
