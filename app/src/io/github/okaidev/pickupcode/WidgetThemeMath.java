package io.github.okaidev.pickupcode;

/**
 * 小组件外观的纯颜色计算（P2-5 拆分：桌面与负一屏设置页原本各抄一份）。
 * 不依赖 Android View / Context，便于单测与两端行为完全一致。
 */
final class WidgetThemeMath {

    private WidgetThemeMath() { }

    /** 让文字色在给定底色上看得清：色相不变，只调明度。 */
    static int readableOn(int fg, int bg) {
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(fg | 0xFF000000, hsv);
        int out = fg | 0xFF000000;
        boolean darker = relLum(bg) > 0.45f;
        for (int i = 0; i < 18 && contrast(out, bg) < 2.6f; i++) {
            hsv[2] = Math.max(0.05f, Math.min(1f, hsv[2] + (darker ? -0.06f : 0.06f)));
            out = android.graphics.Color.HSVToColor(hsv);
        }
        return out;
    }

    static float relLum(int c) {
        float[] f = new float[3];
        for (int i = 0; i < 3; i++) {
            float v = ((c >> (16 - i * 8)) & 0xFF) / 255f;
            f[i] = v <= 0.03928f ? v / 12.92f : (float) Math.pow((v + 0.055f) / 1.055f, 2.4f);
        }
        return 0.2126f * f[0] + 0.7152f * f[1] + 0.0722f * f[2];
    }

    static float contrast(int a, int b) {
        float la = relLum(a) + 0.05f;
        float lb = relLum(b) + 0.05f;
        return Math.max(la, lb) / Math.min(la, lb);
    }

    /** 色阶块本身的底色：就是该档不透明度叠在主题底色上的样子 */
    static int alphaChipColor(boolean light, int pct) {
        int a = Math.round(Math.max(0, Math.min(100, pct)) / 100f * 255f);
        return (a << 24) | (light ? 0xFFFFFF : 0x1B1B1B);
    }

    /** 某档透明度色块叠在底衬上的实际颜色 */
    static int alphaChipBg(boolean light, int pct) {
        int base = light ? 0xFFFFFF : 0x1B1B1B;
        int trough = light ? 0xFF3A3A3E : 0xFFE8E8EC;
        float a = Math.max(0, Math.min(100, pct)) / 100f;
        int r = Math.round(((base >> 16) & 0xFF) * a + ((trough >> 16) & 0xFF) * (1 - a));
        int g = Math.round(((base >> 8) & 0xFF) * a + ((trough >> 8) & 0xFF) * (1 - a));
        int bl = Math.round((base & 0xFF) * a + (trough & 0xFF) * (1 - a));
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    static int paletteIndex(String key) {
        if ("rainbow".equals(key)) return 1;
        if ("sunset".equals(key)) return 2;
        if ("aurora".equals(key)) return 3;
        if ("sakura".equals(key)) return 4;
        if ("custom".equals(key)) return 5;
        return 0;
    }

    static String paletteKey(int idx) {
        switch (idx) {
            case 1: return "rainbow";
            case 2: return "sunset";
            case 3: return "aurora";
            case 4: return "sakura";
            case 5: return "custom";
            default: return "single";
        }
    }

    static String paletteLabel(String key, int customColor) {
        if ("rainbow".equals(key)) return "雨后彩虹";
        if ("sunset".equals(key)) return "夏日夕阳";
        if ("aurora".equals(key)) return "极光夜空";
        if ("sakura".equals(key)) return "樱花初雪";
        if ("custom".equals(key)) return String.format("#%06X", customColor & 0xFFFFFF);
        return "单色";
    }
}
