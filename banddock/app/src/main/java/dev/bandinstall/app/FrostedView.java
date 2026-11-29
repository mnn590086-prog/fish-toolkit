package dev.bandinstall.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/**
 * 玻璃卡片容器：半透明白 + 22dp 圆角 + 细白描边。
 * 底色来自窗口的 {@link GlassBackdrop}，卡片叠上去产生"液态玻璃"层次。
 * 不做假模糊：模糊自身内容会毁掉可读性（v0.2.0 的教训）。
 */
public class FrostedView extends FrameLayout {

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final float radius;
    private final float strokeW;

    public FrostedView(Context context) { this(context, null); }

    public FrostedView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public FrostedView(Context context, AttributeSet attrs, int defStyle) {
        super(context, attrs, defStyle);
        float density = getResources().getDisplayMetrics().density;
        radius = 22f * density;
        strokeW = 1f * density;
        fill.setColor(0xB8FFFFFF);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(strokeW);
        stroke.setColor(0x66FFFFFF);
        setWillNotDraw(false);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        rect.set(strokeW, strokeW, getWidth() - strokeW, getHeight() - strokeW);
        canvas.drawRoundRect(rect, radius, radius, fill);
        canvas.drawRoundRect(rect, radius, radius, stroke);
        super.onDraw(canvas);
    }
}
