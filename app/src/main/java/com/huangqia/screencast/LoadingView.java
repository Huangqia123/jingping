package com.huangqia.screencast;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

/**
 * 类 Material 的加载动画：旋转的同时在圆与多边形之间来回变形。
 */
public class LoadingView extends View {

    private Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float t = 0f;
    private final Path path = new Path();

    public LoadingView(Context c) { super(c); init(); }
    public LoadingView(Context c, AttributeSet a) { super(c, a); init(); }

    private void init() {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#5C6BC0"));
        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    public void setAccent(int color) { paint.setColor(color); invalidate(); }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            t += 0.022f;
            invalidate();
            postDelayed(this, 16);
        }
    };

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); post(tick); }

    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(tick); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        float cx = w / 2f, cy = h / 2f;
        float baseR = Math.min(w, h) / 2f - 6f;
        // 圆 ↔ 五边形 之间插值
        float morph = (float) (Math.sin(t * 1.6f) * 0.5f + 0.5f);
        morph = morph * morph * (3 - 2 * morph);
        int sides = 5;
        float rot = t * 1.2f;
        path.reset();
        int steps = 240;
        for (int i = 0; i <= steps; i++) {
            float a = (float) (i * 2 * Math.PI / steps) + rot;
            float circleR = baseR;
            float polyR = polygonRadius(a, baseR, sides, rot);
            float r = circleR + (polyR - circleR) * morph * 0.55f;
            float x = cx + (float) Math.cos(a) * r;
            float y = cy + (float) Math.sin(a) * r;
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        path.close();
        canvas.drawPath(path, paint);
    }

    /** 极坐标下五边形的边界半径 */
    private float polygonRadius(float angle, float R, int sides, float rot) {
        float seg = (float) (2 * Math.PI / sides);
        float a = (float) ((angle - rot) % seg);
        if (a < 0) a += seg;
        float half = seg / 2f;
        // 边中点最近，顶点最远
        float d = Math.abs(a - half) / half; // 0=边中点, 1=顶点
        return R * (0.86f + 0.14f * d);
    }
}
