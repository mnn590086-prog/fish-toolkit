package dev.bandinstall.app;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.Window;

/**
 * 液态玻璃背景：白底 + 几团柔和彩色光斑（苹果墙纸那种感觉）。
 * 纯 Canvas 绘制，无第三方库；作为窗口背景铺在所有内容下面，
 * 半透明白色卡片叠上来就有"毛玻璃"的层次。
 */
public final class GlassBackdrop extends Drawable {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] blobs = {
            // ARGB 颜色
            0x553B82F6, 0x44A78BFA, 0x44F472B6, 0x3338BDF8, 0x33C4B5FD
    };

    public static void applyTo(Window window) {
        window.setBackgroundDrawable(new GlassBackdrop());
    }

    @Override
    public void draw(Canvas canvas) {
        int w = getBounds().width();
        int h = getBounds().height();
        if (w <= 0 || h <= 0) return;

        // 底：白到极浅灰
        paint.setShader(new LinearGradient(0, 0, 0, h,
                0xFFFFFFFF, 0xFFEDEFF5, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        paint.setShader(null);

        // 柔和光斑
        float r1 = Math.max(w, h) * 0.55f;
        paint.setShader(new RadialGradient(w * 0.15f, -h * 0.05f, r1,
                0x663B82F6, 0x003B82F6, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);

        paint.setShader(new RadialGradient(w * 0.95f, h * 0.05f, r1 * 0.9f,
                0x55F472B6, 0x00F472B6, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);

        paint.setShader(new RadialGradient(w * 0.5f, h * 0.95f, r1 * 1.1f,
                0x44A78BFA, 0x00A78BFA, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);

        paint.setShader(new RadialGradient(w * 0.85f, h * 0.65f, r1 * 0.6f,
                0x3334D399, 0x0034D399, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, h, paint);
        paint.setShader(null);
    }

    @Override
    public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        paint.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}
