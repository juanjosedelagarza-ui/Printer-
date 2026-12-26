package com.amalia.stickers;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

public class DrawingView extends View {

    private static class Action {
        final boolean isText;
        final Path path;
        final int color;
        final float widthRatio;
        final String text;
        final float xRatio;
        final float yRatio;
        final float textSizeRatio;

        Action(Path path, int color, float widthRatio) {
            this.isText = false;
            this.path = path;
            this.color = color;
            this.widthRatio = widthRatio;
            this.text = null;
            this.xRatio = 0;
            this.yRatio = 0;
            this.textSizeRatio = 0;
        }

        Action(String text, float xRatio, float yRatio, float textSizeRatio) {
            this.isText = true;
            this.path = null;
            this.color = Color.BLACK;
            this.widthRatio = 0;
            this.text = text;
            this.xRatio = xRatio;
            this.yRatio = yRatio;
            this.textSizeRatio = textSizeRatio;
        }
    }

    private final List<Action> actions = new ArrayList<>();
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Path activePath = null;
    private float lastX = 0f, lastY = 0f;
    private int currentColor = Color.BLACK;
    private float currentWidthRatio = 0.014f;

    public DrawingView(Context context) {
        super(context);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        textPaint.setColor(Color.BLACK);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextAlign(Paint.Align.CENTER);

        hintPaint.setColor(Color.parseColor("#B0B7C3"));
        hintPaint.setTextAlign(Paint.Align.CENTER);
        hintPaint.setTypeface(Typeface.DEFAULT_BOLD);
    }

    public void setPenMode(boolean eraser, float widthRatio) {
        currentColor = eraser ? Color.WHITE : Color.BLACK;
        currentWidthRatio = widthRatio;
    }

    public void addText(String text) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty()) return;

        int textCount = 0;
        for (Action a : actions) {
            if (a.isText) textCount++;
        }
        float[] ySlots = new float[]{0.52f, 0.28f, 0.76f};
        float yRatio = ySlots[textCount % ySlots.length];

        float sizeRatio = 0.16f;
        textPaint.setTextSize(100f * sizeRatio);
        float measured = textPaint.measureText(clean);
        if (measured > 86f && measured > 0f) {
            sizeRatio = sizeRatio * (86f / measured);
        }
        sizeRatio = Math.max(0.06f, sizeRatio);

        actions.add(new Action(clean, 0.5f, yRatio, sizeRatio));
        invalidate();
    }

    public void undo() {
        if (!actions.isEmpty()) {
            actions.remove(actions.size() - 1);
            invalidate();
        }
    }

    public void clear() {
        actions.clear();
        activePath = null;
        invalidate();
    }

    public boolean isEmpty() {
        return actions.isEmpty();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = MeasureSpec.getSize(widthMeasureSpec);
        int maxH = Math.round(320f * getResources().getDisplayMetrics().density);
        int h = Math.min(w, maxH);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawColor(Color.WHITE);

        int w = getWidth();
        int h = getHeight();
        if (actions.isEmpty()) {
            hintPaint.setTextSize(w * 0.055f);
            canvas.drawText("Dibuja tu sticker aquí", w / 2f, h / 2f + hintPaint.getTextSize() * 0.3f, hintPaint);
            return;
        }
        renderActions(canvas, w, h, 1f);
    }

    private void renderActions(Canvas canvas, int w, int h, float scale) {
        for (Action a : actions) {
            if (a.isText) {
                textPaint.setTextSize(w * a.textSizeRatio);
                canvas.drawText(a.text, w * a.xRatio, h * a.yRatio, textPaint);
            } else {
                strokePaint.setColor(a.color);
                strokePaint.setStrokeWidth(Math.max(2f, w * a.widthRatio));
                canvas.save();
                canvas.scale(scale, scale);
                canvas.drawPath(a.path, strokePaint);
                canvas.restore();
            }
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int w = getWidth();
        if (w <= 0) return false;
        float x = event.getX();
        float y = event.getY();

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                activePath = new Path();
                activePath.moveTo(x, y);
                activePath.lineTo(x + 0.1f, y + 0.1f);
                lastX = x;
                lastY = y;
                actions.add(new Action(activePath, currentColor, currentWidthRatio));
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (activePath != null) {
                    activePath.quadTo(lastX, lastY, (x + lastX) / 2f, (y + lastY) / 2f);
                    lastX = x;
                    lastY = y;
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                if (activePath != null) {
                    activePath.lineTo(x, y);
                    activePath = null;
                }
                performClick();
                invalidate();
                return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    public Bitmap exportBitmap() {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) {
            Bitmap empty = Bitmap.createBitmap(384, 240, Bitmap.Config.ARGB_8888);
            empty.eraseColor(Color.WHITE);
            return empty;
        }
        int outW = 384;
        int outH = Math.max(1, Math.round(384f * h / (float) w));
        float scale = outW / (float) w;

        Bitmap bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);
        for (Action a : actions) {
            if (a.isText) {
                textPaint.setTextSize(outW * a.textSizeRatio);
                c.drawText(a.text, outW * a.xRatio, outH * a.yRatio, textPaint);
            } else {
                strokePaint.setColor(a.color);
                strokePaint.setStrokeWidth(Math.max(2f, w * a.widthRatio));
                c.save();
                c.scale(scale, scale);
                c.drawPath(a.path, strokePaint);
                c.restore();
            }
        }
        return bmp;
    }
}
