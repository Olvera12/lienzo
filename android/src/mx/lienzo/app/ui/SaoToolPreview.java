package mx.lienzo.app.ui;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;

import mx.lienzo.core.engine.SaoArcController;
import mx.lienzo.core.model.Enums;

import java.util.Locale;
import java.util.Random;

/** Muestra de la herramienta en el núcleo del menú circular. */
final class SaoToolPreview {
    private static final int PAPER = 0xFFF5EFE3;
    private static final int GRAPHITE = 0xFF282421;
    private static final float[] PENCIL_GRAIN = makePencilGrain();

    private final Paint surface = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float[] pencilPoints = new float[PENCIL_GRAIN.length];
    private final DashPathEffect dash = new DashPathEffect(new float[] { 2.6f, 1.9f }, 0f);
    private int lastTenths = Integer.MIN_VALUE;
    private String widthLabel = "";

    SaoToolPreview() {
        text.setTextAlign(Paint.Align.CENTER);
        mark.setStrokeCap(Paint.Cap.ROUND);
    }

    void draw(Canvas canvas, float x, float y, float r, int alpha, Enums.ToolType tool,
              int ink, float width, String toolLabel) {
        boolean lightInk = tool.isWritingTool() && Color.luminance(ink) > 0.24f;
        surface.setColor(withAlpha(lightInk ? GRAPHITE : PAPER, alpha));
        canvas.drawCircle(x, y, r, surface);

        float normalized = SaoArcController.widthPtToNormalized(tool, width);
        float markY = y - r * 0.23f;
        mark.setColor(withAlpha(tool.isWritingTool() ? ink : GRAPHITE, alpha));
        mark.setStyle(Paint.Style.FILL);
        switch (tool) {
            case PEN:
                drawInk(canvas, x, markY, r, r * (0.06f + normalized * 0.21f));
                break;
            case PENCIL:
                drawPencil(canvas, x, markY, r, r * (0.10f + normalized * 0.28f));
                break;
            case HIGHLIGHTER:
                float halfWidth = r * (0.06f + normalized * 0.23f);
                path.reset();
                path.moveTo(x - r * 0.59f, markY + halfWidth);
                path.lineTo(x - r * 0.46f, markY - halfWidth);
                path.lineTo(x + r * 0.59f, markY - halfWidth);
                path.lineTo(x + r * 0.46f, markY + halfWidth);
                path.close();
                canvas.drawPath(path, mark);
                break;
            case PRECISION_ERASER:
            case STROKE_ERASER:
                drawErasure(canvas, x, markY, r, normalized, tool == Enums.ToolType.PRECISION_ERASER);
                break;
            case LASSO:
                mark.setStyle(Paint.Style.STROKE);
                mark.setStrokeWidth(r * 0.045f);
                mark.setPathEffect(dash);
                canvas.drawOval(x - r * 0.46f, markY - r * 0.25f,
                        x + r * 0.46f, markY + r * 0.25f, mark);
                mark.setPathEffect(null);
                break;
        }

        text.setColor(withAlpha(lightInk ? PAPER : GRAPHITE, alpha));
        text.setTextSize(r * 0.31f);
        text.setFakeBoldText(true);
        canvas.drawText(toolLabel, x, y + r * 0.34f, text);
        if (tool != Enums.ToolType.LASSO) {
            int tenths = Math.round(width * 10f);
            if (tenths != lastTenths) {
                lastTenths = tenths;
                widthLabel = String.format(Locale.US, "%.1f pt", tenths / 10f);
            }
            text.setTextSize(r * 0.27f);
            text.setFakeBoldText(false);
            canvas.drawText(widthLabel, x, y + r * 0.65f, text);
        }
    }

    private void drawInk(Canvas canvas, float x, float y, float r, float thickness) {
        path.reset();
        path.moveTo(x - r * 0.61f, y + r * 0.15f);
        path.cubicTo(x - r * 0.30f, y - r * 0.48f, x - r * 0.13f, y - thickness,
                x - r * 0.11f, y);
        path.cubicTo(x - r * 0.04f, y + r * 0.28f, x + r * 0.27f, y + thickness,
                x + r * 0.61f, y - r * 0.18f);
        path.cubicTo(x + r * 0.24f, y + r * 0.25f + thickness, x - r * 0.13f, y + r * 0.33f,
                x - r * 0.18f, y + thickness * 0.45f);
        path.cubicTo(x - r * 0.22f, y - r * 0.24f + thickness, x - r * 0.40f, y - r * 0.20f,
                x - r * 0.61f, y + r * 0.15f);
        path.close();
        canvas.drawPath(path, mark);
    }

    private void drawPencil(Canvas canvas, float x, float y, float r, float thickness) {
        for (int i = 0; i < pencilPoints.length; i += 2) {
            float across = PENCIL_GRAIN[i];
            pencilPoints[i] = x + across * r * 0.65f;
            pencilPoints[i + 1] = y - across * r * 0.21f + PENCIL_GRAIN[i + 1] * thickness;
        }
        mark.setStrokeWidth(r * 0.033f);
        mark.setAlpha(Math.round(mark.getAlpha() * 0.70f));
        canvas.drawPoints(pencilPoints, mark);
    }

    private void drawErasure(Canvas canvas, float x, float y, float r, float size, boolean precision) {
        mark.setStrokeWidth(r * 0.065f);
        if (precision) {
            float gap = r * (0.11f + 0.35f * size);
            canvas.drawLine(x - r * 0.58f, y, x - gap, y, mark);
            canvas.drawLine(x + gap, y, x + r * 0.58f, y, mark);
        } else {
            mark.setPathEffect(dash);
            mark.setAlpha(mark.getAlpha() / 2);
            canvas.drawLine(x - r * 0.58f, y, x + r * 0.58f, y, mark);
            mark.setPathEffect(null);
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (Math.round(Color.alpha(color) * alpha / 255f) << 24);
    }

    private static float[] makePencilGrain() {
        Random random = new Random(19);
        float[] grain = new float[400];
        for (int i = 0; i < grain.length; i += 2) {
            float x = random.nextFloat() * 2f - 1f;
            grain[i] = x;
            grain[i + 1] = (random.nextFloat() - random.nextFloat()) * (1f - x * x);
        }
        return grain;
    }
}
