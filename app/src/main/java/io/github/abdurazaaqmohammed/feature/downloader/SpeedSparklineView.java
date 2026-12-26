package io.github.abdurazaaqmohammed.feature.downloader;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

import androidx.annotation.NonNull;

import com.google.android.material.color.MaterialColors;

/**
 * Lightweight zero-dependency sparkline chart visualizing real-time multi-threaded
 * download throughput (bytes/sec) with peak line and gradient fill.
 */
final class SpeedSparklineView extends View {

    private static final int MAX_SAMPLES = 40;

    private final long[] samples = new long[MAX_SAMPLES];
    private int count = 0;
    private long peakBytesPerSec = 0L;

    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path linePath = new Path();
    private final Path fillPath = new Path();

    private final float density;
    private int accentColor;
    private int lastTop = -1;
    private int lastBottom = -1;

    SpeedSparklineView(@NonNull Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        accentColor = MaterialColors.getColor(context, com.google.android.material.R.attr.colorPrimary, 0xFF3B82F6);
        int outline = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, 0x44888888);

        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(2.2f * density);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        linePaint.setColor(accentColor);

        fillPaint.setStyle(Paint.Style.FILL);

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(accentColor);

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setStrokeWidth(1f * density);
        gridPaint.setColor(outline);
        gridPaint.setPathEffect(new DashPathEffect(new float[]{4f * density, 4f * density}, 0f));
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int defaultHeight = (int) (48f * density + 0.5f) + getPaddingTop() + getPaddingBottom();
        int desiredWidth = getSuggestedMinimumWidth() + getPaddingLeft() + getPaddingRight();
        int measuredWidth = resolveSize(desiredWidth, widthMeasureSpec);
        int measuredHeight = resolveSize(Math.max(defaultHeight, getSuggestedMinimumHeight()), heightMeasureSpec);
        setMeasuredDimension(measuredWidth, measuredHeight);
    }

    void addSample(long bytesPerSec) {
        long val = Math.max(0L, bytesPerSec);
        if (val > peakBytesPerSec) {
            peakBytesPerSec = val;
        }
        if (count < MAX_SAMPLES) {
            samples[count++] = val;
        } else {
            System.arraycopy(samples, 1, samples, 0, MAX_SAMPLES - 1);
            samples[MAX_SAMPLES - 1] = val;
        }
        invalidate();
    }

    long getPeakBytesPerSec() {
        return peakBytesPerSec;
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        int left = getPaddingLeft();
        int right = getWidth() - getPaddingRight();
        int top = getPaddingTop();
        int bottom = getHeight() - getPaddingBottom();
        float drawW = right - left;
        float drawHFull = bottom - top;
        if (drawW <= 0f || drawHFull <= 0f) return;

        if (top != lastTop || bottom != lastBottom) {
            lastTop = top;
            lastBottom = bottom;
            int topAlpha = (accentColor & 0x00FFFFFF) | 0x44000000;
            int botAlpha = (accentColor & 0x00FFFFFF) | 0x04000000;
            fillPaint.setShader(new LinearGradient(0f, top, 0f, bottom, topAlpha, botAlpha, Shader.TileMode.CLAMP));
        }

        float padTop = drawHFull * 0.12f;
        float padBot = drawHFull * 0.10f;
        float contentTop = top + padTop;
        float contentBottom = bottom - padBot;
        float drawH = Math.max(1f, contentBottom - contentTop);

        // Mid & baseline grid
        canvas.drawLine(left, contentTop + drawH * 0.5f, right, contentTop + drawH * 0.5f, gridPaint);
        canvas.drawLine(left, contentBottom, right, contentBottom, gridPaint);

        if (count == 0) return;

        long maxVal = 1L;
        for (int i = 0; i < count; i++) {
            if (samples[i] > maxVal) maxVal = samples[i];
        }

        linePath.reset();
        fillPath.reset();

        if (count == 1) {
            float dotRadius = 3.2f * density;
            float ratio = (float) samples[0] / (float) maxVal;
            float y = contentTop + drawH * (1f - ratio);
            float xEnd = Math.max(left, right - dotRadius);
            float leadLen = Math.min(drawW * 0.2f, 24f * density);
            float xStart = Math.max(left, xEnd - leadLen);

            linePath.moveTo(xStart, y);
            linePath.lineTo(xEnd, y);

            fillPath.moveTo(xStart, contentBottom);
            fillPath.lineTo(xStart, y);
            fillPath.lineTo(xEnd, y);
            fillPath.lineTo(xEnd, contentBottom);
            fillPath.close();

            canvas.drawPath(fillPath, fillPaint);
            canvas.drawPath(linePath, linePaint);
            canvas.drawCircle(xEnd, y, dotRadius, dotPaint);
            return;
        }

        float stepX = drawW / (MAX_SAMPLES - 1);
        float startX = right - (count - 1) * stepX;

        for (int i = 0; i < count; i++) {
            float x = startX + i * stepX;
            float ratio = (float) samples[i] / (float) maxVal;
            float y = contentTop + drawH * (1f - ratio);
            if (i == 0) {
                linePath.moveTo(x, y);
                fillPath.moveTo(x, contentBottom);
                fillPath.lineTo(x, y);
            } else {
                linePath.lineTo(x, y);
                fillPath.lineTo(x, y);
            }
        }
        fillPath.lineTo(right, contentBottom);
        fillPath.close();

        canvas.drawPath(fillPath, fillPaint);
        canvas.drawPath(linePath, linePaint);
    }
}
