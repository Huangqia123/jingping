package com.huangqia.screencast;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

/**
 * 波浪形不确定进度条：正弦波持续向右流动。
 */
public class WaveBar extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path p1 = new Path();
    private final Path p2 = new Path();
    private float phase = 0f;

    public WaveBar(Context c) { super(c); init(); }
    public WaveBar(Context c, android.util.AttributeSet a) { super(c, a); init(); }

    private void init() {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(6f);
        paint.setColor(Color.parseColor("#5C6BC0"));
        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    public void setAccent(int color) {
        paint.setColor(color);
        invalidate();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            phase += 0.05f;
            invalidate();
            postDelayed(this, 16);
        }
    };

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); post(tick); }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(tick); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        float amp = h / 2f - 4f;
        float mid = h / 2f;
        float len = (float) (Math.PI * 2 / Math.max(1, w / 60f));
        float shift = phase * 60f;

        build(p1, 0, mid, amp, len, shift, 0f);
        paint.setAlpha(90);
        canvas.drawPath(p1, paint);

        build(p2, 0, mid, amp, len, -shift * 1.4f, 1.2f);
        paint.setAlpha(220);
        canvas.drawPath(p2, paint);
    }

    private void build(Path path, float x0, float mid, float amp, float len, float shift, float offset) {
        path.reset();
        for (float x = x0; x <= getWidth(); x += 4f) {
            float y = mid + amp * (float) Math.sin(len * x + shift + offset);
            if (x == x0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
    }
}
