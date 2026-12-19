package io.github.okaidev.pickupcode;

import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.StrikethroughSpan;

/**
 * 小组件共用的文本处理。
 *
 * <p>删除线统一用系统 {@link StrikethroughSpan}：跨进程安全、保持原字体和字号。
 * 不用组合字符 U+0336——它不被等宽字体支持，会触发字体回退，让已取件行看起来
 * 和正常行像两套字体，还会撑大行高把最后一行挤出去。
 */
public final class WidgetText {

    private WidgetText() {
    }

    /** 已取件文本：一条删除线，字体/字号不变。 */
    public static CharSequence strike(String text) {
        if (text == null || text.isEmpty()) return text;
        SpannableString sp = new SpannableString(text);
        sp.setSpan(new StrikethroughSpan(), 0, text.length(),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
    }
}
