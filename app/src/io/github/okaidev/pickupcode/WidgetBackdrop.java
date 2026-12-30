package io.github.okaidev.pickupcode;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;

/**
 * 组件背后那块壁纸的「快照」（v4.1.0）。
 *
 * <p><b>为什么要它</b>：早先的做法是让窗口透明、由系统把壁纸画在窗口后面。
 * 那要求预览框必须站在组件在桌面上的坐标上 —— 布局被钉死，页面没法正常排。
 *
 * <p>现在改成：把这整块区域截下来存成一张图。有了图，预览就能放在页面任何位置，
 * 也能按宽度等比缩放，跟桌面上的实际效果仍然一致。
 *
 * <p><b>怎么截</b>：先打开一个全屏透明页（{@link BackdropCaptureActivity}），
 * 此时屏幕上就是真实壁纸，然后 root 跑一次 {@code screencap}，
 * 按 {@link WidgetPlacement} 给出的矩形裁出来。全程不跳桌面、不弹权限框。
 *
 * <p><b>什么时候失效</b>：用户换壁纸。用 {@code getWallpaperId()} 比对即可，
 * 这个 API 不需要任何权限。
 */
public final class WidgetBackdrop {

    private static final String FILE = "widget_backdrop.png";
    private static final String TMP = RuntimePaths.WIDGET_BACKDROP_TMP;
    /**
     * 裁切时四周各外扩多少 dp（v4.1.0）。
     *
     * <p>取 0：实测「尺寸调节」的蓝框就落在格子边界上（K90 上 4×2 的框是
     * 930×479，格子是 960×480），卡车之一圈反而多抓壁纸，
     * 和桌面上那个框对不上。组件卡片本身在格子里还有 margin，
     * 所以按格子裁出来仍然有一圈壁纸，不会显得挤。
     */
    private static final int PAD_DP = 0;
    private static final String PREFS = "widget_backdrop";
    private static final String K_WP_ID = "wallpaper_id";

    /**
     * 本次校准刚算出的矩形，由 {@code realign()} 在打开抓取页前塞进来。
     *
     * <p>为什么不直接在 {@link #capture} 里再读一次缓存：读缓存是另一次独立解析，
     * 和刚才那次校准之间隔着 su 往返，两者可能不是同一份数据 —— 真机上出现过
     * 「位置已经算对了、背景却按旧矩形裁」的错位。用完即清，不影响下一次。
     */
    private static WidgetPlacement pending;

    private WidgetBackdrop() { }

    public static void setPending(WidgetPlacement p) {
        pending = p;
    }

    /** 裁切时四周外扩的像素数（按当前屏幕密度换算） */
    public static int PAD_DP_PX(Context ctx) {
        try {
            return (int) (PAD_DP * ctx.getResources().getDisplayMetrics().density);
        } catch (Throwable t) {
            return 33;
        }
    }

    public static File file(Context ctx) {
        return new File(ctx.getFilesDir(), FILE);
    }

    public static boolean exists(Context ctx) {
        try {
            File f = file(ctx);
            return f.exists() && f.length() > 1024;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 读缓存的图；没有就返回 null */
    public static Bitmap load(Context ctx) {
        try {
            File f = file(ctx);
            if (!f.exists() || f.length() <= 1024) return null;
            return BitmapFactory.decodeFile(f.getAbsolutePath());
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 当前壁纸是不是和快照时不一样了。
     *
     * <p>{@code getWallpaperId} 不需要权限，每次设置壁纸都会变，
     * 正好当「该重新截一张」的信号。
     */
    public static boolean isStale(Context ctx) {
        try {
            android.app.WallpaperManager wm =
                    android.app.WallpaperManager.getInstance(ctx);
            int now = wm.getWallpaperId(android.app.WallpaperManager.FLAG_SYSTEM);
            int old = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getInt(K_WP_ID, -1);
            return old != now;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void markFresh(Context ctx) {
        try {
            android.app.WallpaperManager wm =
                    android.app.WallpaperManager.getInstance(ctx);
            int id = wm.getWallpaperId(android.app.WallpaperManager.FLAG_SYSTEM);
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putInt(K_WP_ID, id).apply();
        } catch (Throwable ignored) { }
    }

    /**
     * 截一张并存下来。**必须在透壁纸的全屏页里调用**，否则截到的是设置页自己。
     *
     * @return true = 成功
     */
    public static boolean capture(Context ctx) {
        WidgetPlacement pl = pending;
        pending = null;                       // 只用一次，避免下次误用旧值
        if (pl == null) pl = WidgetPlacement.cached(ctx);
        if (pl == null) pl = WidgetPlacement.fallback(ctx);

        // 1) 系统截屏到临时文件（root 通道，不切桌面）
        String out;
        try {
            out = RootShell.exec(
                    "rm -f " + TMP + "; "
                            + "screencap -p " + TMP + " >/dev/null 2>&1; "
                            + "chmod 644 " + TMP + " 2>/dev/null; "
                            + "ls -l " + TMP + " 2>/dev/null | wc -c", 20000);
        } catch (Throwable t) {
            return false;
        }
        if (out == null || out.trim().isEmpty() || "0".equals(out.trim())) return false;

        // 2) 解码 + 按组件矩形裁剪
        Bitmap full = null;
        Bitmap crop = null;
        try {
            // 2026-12-31：高分屏整屏 PNG 直接解码可能 OOM；先读边界，宽度超过 1600 时
            // 按 2 的幂降采样（裁剪比例不变，pad 按缩放比换算）。
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(TMP, bounds);
            int sample = 1;
            while (bounds.outWidth > 0 && bounds.outWidth / sample > 1600) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            full = BitmapFactory.decodeFile(TMP, opts);
            if (full == null) return false;

            int w = full.getWidth();
            int h = full.getHeight();
            int logicalW = pl.screenW > 0 ? pl.screenW : w;
            int logicalH = pl.screenH > 0 ? pl.screenH : h;
            float scale = w / (float) Math.max(1, logicalW);
            int pad = (int) (PAD_DP * ctx.getResources().getDisplayMetrics().density * scale);

            // 裁「整块格子」（桌面那个蓝框），不是卡片本身：
            // 卡片在格子里还有留白，只裁卡片会把圆角切掉，预览就看不到边缘了。
            // 拿不到格子框时退回卡片区域。
            float fl = pl.left, ft = pl.top, fr = pl.right, fb = pl.bottom;
            // 用 previewCropRatios 而不是 previewRatios：后者不夹屏幕边界
            // （它要保证卡片在框里四边等距），这里有真实像素，必须夹回屏幕内。
            float[] frame = pl.previewCropRatios(ctx);
            if (frame != null) {
                fl = frame[0];
                ft = frame[1];
                fr = frame[2];
                fb = frame[3];
            }

            // 截图比逻辑屏幕高时（部分 ROM 会把系统手势条算进 screencap），
            // 按逻辑屏高换算，否则比例会被拉长、底部把导航条一起裁进来。
            int left = clamp((int) (w * fl) - pad, 0, w - 1);
            int right = clamp((int) (w * fr) + pad, left + 1, w);
            int top = clamp((int) (h * ft) - pad, 0, h - 1);
            // 底部保护已经由 previewCropRatios 负责（那里按屏幕比例让出了手势条），
            // 这里只兜住位图边界 —— 再夹一次会和矩形不是同一个比例，卡片会错位。
            int bottom = clamp((int) (h * fb) + pad, top + 1, h);

            android.util.Log.d("PICKUPDEBUG", "backdrop: shot=" + w + "x" + h
                    + " screen=" + logicalW + "x" + logicalH
                    + " crop=" + left + "," + top + "-" + right + "," + bottom);
            crop = Bitmap.createBitmap(full, left, top, right - left, bottom - top);

            // 3) 压一下再存：预览用不上原分辨率，省内存
            int outW = Math.min(720, crop.getWidth());
            int outH = Math.max(1, (int) (crop.getHeight() * (outW / (float) crop.getWidth())));
            Bitmap scaled = Bitmap.createScaledBitmap(crop, outW, outH, true);

            FileOutputStream fos = new FileOutputStream(file(ctx));
            scaled.compress(Bitmap.CompressFormat.PNG, 100, fos);
            fos.close();
            if (scaled != crop) scaled.recycle();

            markFresh(ctx);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (crop != null && crop != full) crop.recycle();
            if (full != null) full.recycle();
            try {
                RootShell.exec("rm -f " + TMP, 5000);
            } catch (Throwable ignored) { }
        }
    }

    private static int dp(Context ctx, float v) {
        try {
            return Math.round(v * ctx.getResources().getDisplayMetrics().density);
        } catch (Throwable t) {
            return Math.round(v * 3f);
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
