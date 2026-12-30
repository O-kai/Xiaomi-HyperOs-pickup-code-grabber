package io.github.okaidev.pickupcode;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.function.IntConsumer;

/**
 * 桌面与负一屏设置页共用的外观控件构造（P2-5 拆分：两端原先各抄一份）。
 * 只负责把控件画出来，状态读写仍由各自 Activity / Prefs 负责。
 */
final class WidgetAppearanceUi {

    private WidgetAppearanceUi() { }

    static void paintColorCells(Activity a, UiKit.Palette P, List<View> cells, int selected) {
        for (View v : cells) {
            int color = (int) v.getTag();
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(UiKit.dp(a, 10));
            d.setColor(color);
            if (color == selected) d.setStroke(UiKit.dp(a, 3), P.accentInk);
            else d.setStroke(Math.max(1, UiKit.dp(a, 1)), 0x22888888);
            v.setBackground(d);
        }
    }

    static LinearLayout buildColorPanel(Activity a, UiKit.Palette P, List<View> cells,
                                        int currentCustom, IntConsumer onPick,
                                        Runnable onCancel, Runnable onConfirm) {
        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setVisibility(View.GONE);

        TextView hint = UiKit.text(a, "点一个颜色先看效果，确定后才会保存", 11.5f, P.muteInk);
        hint.setPadding(UiKit.dp(a, 2), 0, UiKit.dp(a, 2), UiKit.dp(a, 7));
        panel.addView(hint);

        final int[] colors = {
                0xFFFFFFFF, 0xFFE5E5EA, 0xFFC7C7CC, 0xFF8E8E93, 0xFF3A3A3C, 0xFF1C1C1E,
                0xFFFFC2D8, 0xFFFF9EC4, 0xFFFF8A80, 0xFFFF6B6B, 0xFFE64980, 0xFFBE4BDB,
                0xFFFFD98E, 0xFFFFB067, 0xFFFFD54A, 0xFF9BE7C4, 0xFF51CF66, 0xFF20C997,
                0xFF8FC7FF, 0xFF4DABF7, 0xFF5C7CFA, 0xFFC6A8FF, 0xFF845EF7, 0xFFA9A2FF,
        };
        cells.clear();
        for (int r = 0; r < 4; r++) {
            LinearLayout line = new LinearLayout(a);
            line.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 6; c++) {
                final int color = colors[r * 6 + c];
                View cell = new View(a);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, UiKit.dp(a, 34), 1f);
                lp.setMargins(UiKit.dp(a, 3), UiKit.dp(a, 3), UiKit.dp(a, 3), UiKit.dp(a, 3));
                cell.setTag(color);
                cells.add(cell);
                cell.setOnClickListener(v -> onPick.accept(color));
                line.addView(cell, lp);
            }
            panel.addView(line);
        }
        paintColorCells(a, P, cells, currentCustom);

        LinearLayout actions = new LinearLayout(a);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        actions.setPadding(0, UiKit.dp(a, 10), 0, UiKit.dp(a, 2));

        TextView cancel = UiKit.text(a, "取消", 13f, P.muteInk);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(UiKit.dp(a, 20), UiKit.dp(a, 9), UiKit.dp(a, 20), UiKit.dp(a, 9));
        cancel.setBackground(UiKit.bg(P.chipBg, a, 10));
        cancel.setOnClickListener(v -> onCancel.run());

        TextView ok = UiKit.text(a, "确定", 13f, P.onAccent);
        ok.setGravity(Gravity.CENTER);
        ok.setPadding(UiKit.dp(a, 26), UiKit.dp(a, 9), UiKit.dp(a, 26), UiKit.dp(a, 9));
        ok.setBackground(UiKit.bg(P.accent, a, 10));
        ok.setOnClickListener(v -> onConfirm.run());

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, 0, UiKit.dp(a, 8), 0);
        actions.addView(cancel, clp);
        actions.addView(ok);
        panel.addView(actions);
        return panel;
    }

    static void addPaletteChip(Activity a, UiKit.Palette P, LinearLayout row, String label,
                               int[] gradient, boolean selected, float weight, Runnable onClick) {
        LinearLayout chip = new LinearLayout(a);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(0, UiKit.dp(a, 11), 0, UiKit.dp(a, 11));

        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(UiKit.dp(a, 11));
        int labelColor;
        if (gradient == null) {
            bg.setColor(0x11000000);
            bg.setStroke(Math.max(1, UiKit.dp(a, 1)), 0x22888888);
            labelColor = P.navInk;
        } else {
            bg.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
            bg.setColors(gradient);
            labelColor = 0xFFFFFFFF;
        }
        if (selected) bg.setStroke(UiKit.dp(a, 2), P.accentInk);
        chip.setBackground(bg);

        TextView t = UiKit.text(a, label, 10f, labelColor);
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(1);
        if (gradient != null) {
            t.setShadowLayer(Math.max(2f, UiKit.dp(a, 2)), 0, UiKit.dp(a, 1), 0x99000000);
        }
        chip.addView(t);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        lp.setMargins(UiKit.dp(a, 1.5f), 0, UiKit.dp(a, 1.5f), 0);
        chip.setOnClickListener(v -> onClick.run());
        row.addView(chip, lp);
    }

    static void fillAlphaStrip(Activity a, UiKit.Palette P, LinearLayout strip, List<TextView> chips,
                               int cur, int[] steps, String[] names, boolean lightUi,
                               int paletteTint, IntConsumer onPick) {
        if (strip == null) return;
        GradientDrawable trough = new GradientDrawable();
        trough.setCornerRadius(UiKit.dp(a, 13));
        trough.setColor(lightUi ? 0xFF3A3A3E : 0xFFE8E8EC);
        strip.setBackground(trough);
        strip.setPadding(UiKit.dp(a, 4), UiKit.dp(a, 4), UiKit.dp(a, 4), UiKit.dp(a, 4));

        strip.removeAllViews();
        chips.clear();
        for (int i = 0; i < steps.length; i++) {
            boolean on = i == cur;
            TextView t = UiKit.text(a, names[i], 10.5f,
                    WidgetThemeMath.readableOn(paletteTint,
                            WidgetThemeMath.alphaChipBg(lightUi, steps[i])));
            t.setGravity(Gravity.CENTER);
            t.setIncludeFontPadding(false);

            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(UiKit.dp(a, 9));
            bg.setColor(WidgetThemeMath.alphaChipColor(lightUi, steps[i]));
            bg.setStroke(steps[i] == 0 ? Math.max(1, UiKit.dp(a, 1)) : 0, 0x33888888);
            if (on) bg.setStroke(UiKit.dp(a, 2), P.accentInk);
            t.setBackground(bg);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(UiKit.dp(a, 2), 0, UiKit.dp(a, 2), 0);
            t.setPadding(0, UiKit.dp(a, 10), 0, UiKit.dp(a, 10));

            final int idx = i;
            t.setOnClickListener(v -> onPick.accept(idx));
            chips.add(t);
            strip.addView(t, lp);
        }
    }
}
