package mx.lienzo.app.render;

import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;

import mx.lienzo.core.engine.WorldCamera;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.Rect2D;

/**
 * Renderizador vectorial compartido de plantillas de fondo con nivel de detalle (LOD).
 * Funciona de manera idéntica sobre Canvas acelerado por GPU (144 Hz) y Canvas software (PNG/PDF).
 */
public final class TemplateRenderer {

    private final Paint majorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint minorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path dashPath = new Path();

    // Búferes reutilizables para agrupar segmentos y puntos en una sola llamada GPU.
    private float[] lineBuf = new float[2048];
    private float[] pointBuf = new float[2048];

    public TemplateRenderer() {
        majorPaint.setStyle(Paint.Style.STROKE);
        minorPaint.setStyle(Paint.Style.STROKE);
        dotPaint.setStyle(Paint.Style.FILL);
    }

    /**
     * Dibuja el patrón vectorial en el rectángulo visible usando la cámara actual.
     */
    public void drawTemplate(
            Canvas canvas,
            WorldCamera camera,
            int viewW,
            int viewH,
            Enums.TemplateType template,
            Enums.CellSizePreset cellSize,
            Enums.ThemeId theme,
            boolean forcePrintableLight) {
        if (template == null || template == Enums.TemplateType.BLANK) {
            return;
        }

        boolean dark = !forcePrintableLight && theme != null && theme.isDark();
        int majorColor = dark ? 0x33ECEAE4 : 0x2B1A1A1A;
        int minorColor = dark ? 0x1EECEAE4 : 0x1A1A1A1A;
        int dotColor = dark ? 0x48ECEAE4 : 0x3F1A1A1A;

        double pxPerPt = camera.getPxPerPt();
        Rect2D vis = camera.getVisibleWorldRect(viewW, viewH);

        float strokeW = Math.max(1.0f, Math.min(2.2f, (float) (0.55 * pxPerPt)));
        majorPaint.setColor(majorColor);
        majorPaint.setStrokeWidth(strokeW);
        minorPaint.setColor(minorColor);
        minorPaint.setStrokeWidth(Math.max(0.8f, strokeW * 0.75f));
        dotPaint.setColor(dotColor);

        switch (template) {
            case RULED:
                drawRuled(canvas, camera, vis, viewW, cellSize, pxPerPt);
                break;
            case GRID:
                drawGrid(canvas, camera, vis, viewW, viewH, cellSize, pxPerPt);
                break;
            case DOTS:
                drawDots(canvas, camera, vis, cellSize, pxPerPt);
                break;
            case KANJI_GRID:
                drawKanjiGrid(canvas, camera, vis, viewW, viewH, cellSize, pxPerPt);
                break;
            default:
                break;
        }
    }

    private void drawRuled(Canvas canvas, WorldCamera cam, Rect2D vis, int viewW,
                           Enums.CellSizePreset cellSize, double pxPerPt) {
        double spacingPt = (cellSize != null ? cellSize.ruledSpacingPt : Enums.CellSizePreset.MEDIUM.ruledSpacingPt);
        // LOD: si los renglones quedan muy juntos al alejar el zoom, duplicar el paso.
        while (spacingPt * pxPerPt < 14.0) {
            spacingPt *= 2.0;
        }
        double startY = Math.floor(vis.minY / spacingPt) * spacingPt;
        int count = 0;
        for (double y = startY; y <= vis.maxY; y += spacingPt) {
            float sy = cam.worldToScreenY(y);
            ensureLines(count + 4);
            lineBuf[count++] = 0f;
            lineBuf[count++] = sy;
            lineBuf[count++] = viewW;
            lineBuf[count++] = sy;
        }
        if (count > 0) {
            canvas.drawLines(lineBuf, 0, count, majorPaint);
        }
    }

    private void drawGrid(Canvas canvas, WorldCamera cam, Rect2D vis, int viewW, int viewH,
                          Enums.CellSizePreset cellSize, double pxPerPt) {
        double spacingPt = (cellSize != null ? cellSize.gridSpacingPt : Enums.CellSizePreset.MEDIUM.gridSpacingPt);
        while (spacingPt * pxPerPt < 14.0) {
            spacingPt *= 2.0;
        }
        int count = 0;
        double startX = Math.floor(vis.minX / spacingPt) * spacingPt;
        for (double x = startX; x <= vis.maxX; x += spacingPt) {
            float sx = cam.worldToScreenX(x);
            ensureLines(count + 4);
            lineBuf[count++] = sx;
            lineBuf[count++] = 0f;
            lineBuf[count++] = sx;
            lineBuf[count++] = viewH;
        }
        double startY = Math.floor(vis.minY / spacingPt) * spacingPt;
        for (double y = startY; y <= vis.maxY; y += spacingPt) {
            float sy = cam.worldToScreenY(y);
            ensureLines(count + 4);
            lineBuf[count++] = 0f;
            lineBuf[count++] = sy;
            lineBuf[count++] = viewW;
            lineBuf[count++] = sy;
        }
        if (count > 0) {
            canvas.drawLines(lineBuf, 0, count, majorPaint);
        }
    }

    private void drawDots(Canvas canvas, WorldCamera cam, Rect2D vis,
                          Enums.CellSizePreset cellSize, double pxPerPt) {
        double spacingPt = (cellSize != null ? cellSize.gridSpacingPt : Enums.CellSizePreset.MEDIUM.gridSpacingPt);
        while (spacingPt * pxPerPt < 16.0) {
            spacingPt *= 2.0;
        }
        float dotRadius = Math.max(1.2f, Math.min(3.5f, (float) (0.75 * pxPerPt)));
        dotPaint.setStrokeWidth(dotRadius * 2f);
        dotPaint.setStrokeCap(Paint.Cap.ROUND);

        int count = 0;
        double startX = Math.floor(vis.minX / spacingPt) * spacingPt;
        double startY = Math.floor(vis.minY / spacingPt) * spacingPt;
        for (double y = startY; y <= vis.maxY; y += spacingPt) {
            float sy = cam.worldToScreenY(y);
            for (double x = startX; x <= vis.maxX; x += spacingPt) {
                float sx = cam.worldToScreenX(x);
                ensurePoints(count + 2);
                pointBuf[count++] = sx;
                pointBuf[count++] = sy;
            }
        }
        if (count > 0) {
            canvas.drawPoints(pointBuf, 0, count, dotPaint);
        }
    }

    /**
     * Dibuja cuadrícula guía japonesa para practicar Kanji:
     * casillas cuadradas con ligera separación entre columnas (para furigana/respiración)
     * y cruz interior 2×2 punteada con ocultamiento LOD cuando el zoom se aleja demasiado.
     */
    private void drawKanjiGrid(
            Canvas canvas,
            WorldCamera cam,
            Rect2D vis,
            int viewW,
            int viewH,
            Enums.CellSizePreset cellSize,
            double pxPerPt) {
        double cellPt = (cellSize != null ? cellSize.kanjiCellPt : Enums.CellSizePreset.MEDIUM.kanjiCellPt);
        double gapPt = cellPt * 0.16; // Franja fina entre columnas para notas o furigana.
        double pitchX = cellPt + gapPt;
        double pitchY = cellPt;

        double cellPx = cellPt * pxPerPt;
        if (cellPx < 10.0) {
            // LOD extremo: cuando las casillas son diminutas, dibujar solo la grilla macro.
            drawGrid(canvas, cam, vis, viewW, viewH, cellSize, pxPerPt);
            return;
        }

        boolean showInnerCross = cellPx >= 34.0;
        double startCol = Math.floor(vis.minX / pitchX);
        double endCol = Math.ceil(vis.maxX / pitchX);
        double startRow = Math.floor(vis.minY / pitchY);
        double endRow = Math.ceil(vis.maxY / pitchY);

        int majorCount = 0;
        for (double col = startCol; col <= endCol; col++) {
            double leftPt = col * pitchX;
            double rightPt = leftPt + cellPt;
            float sx0 = cam.worldToScreenX(leftPt);
            float sx1 = cam.worldToScreenX(rightPt);

            // Bordes verticales izquierdo y derecho de la columna de Kanji.
            ensureLines(majorCount + 8);
            lineBuf[majorCount++] = sx0; lineBuf[majorCount++] = 0f;
            lineBuf[majorCount++] = sx0; lineBuf[majorCount++] = viewH;
            lineBuf[majorCount++] = sx1; lineBuf[majorCount++] = 0f;
            lineBuf[majorCount++] = sx1; lineBuf[majorCount++] = viewH;
        }

        // Líneas horizontales solo dentro de cada columna de casillas (dejando limpia la franja furigana).
        for (double row = startRow; row <= endRow; row++) {
            float sy = cam.worldToScreenY(row * pitchY);
            for (double col = startCol; col <= endCol; col++) {
                double leftPt = col * pitchX;
                float sx0 = cam.worldToScreenX(leftPt);
                float sx1 = cam.worldToScreenX(leftPt + cellPt);
                ensureLines(majorCount + 4);
                lineBuf[majorCount++] = sx0; lineBuf[majorCount++] = sy;
                lineBuf[majorCount++] = sx1; lineBuf[majorCount++] = sy;
            }
        }
        if (majorCount > 0) {
            canvas.drawLines(lineBuf, 0, majorCount, majorPaint);
        }

        // Cruz interior 2×2 punteada dentro de cada casilla Kanji.
        if (showInnerCross) {
            float dash = Math.max(3f, (float) (cellPx * 0.08));
            minorPaint.setPathEffect(new DashPathEffect(new float[] { dash, dash }, 0f));
            dashPath.reset();
            for (double col = startCol; col <= endCol; col++) {
                double leftPt = col * pitchX;
                float sx0 = cam.worldToScreenX(leftPt);
                float sx1 = cam.worldToScreenX(leftPt + cellPt);
                float sxMid = (sx0 + sx1) * 0.5f;

                dashPath.moveTo(sxMid, 0f);
                dashPath.lineTo(sxMid, viewH);

                for (double row = startRow; row <= endRow; row++) {
                    float syMid = cam.worldToScreenY((row + 0.5) * pitchY);
                    dashPath.moveTo(sx0, syMid);
                    dashPath.lineTo(sx1, syMid);
                }
            }
            canvas.drawPath(dashPath, minorPaint);
            minorPaint.setPathEffect(null);
        }
    }

    private void ensureLines(int needed) {
        if (needed <= lineBuf.length) return;
        int cap = lineBuf.length;
        while (cap < needed) cap *= 2;
        float[] next = new float[cap];
        System.arraycopy(lineBuf, 0, next, 0, lineBuf.length);
        lineBuf = next;
    }

    private void ensurePoints(int needed) {
        if (needed <= pointBuf.length) return;
        int cap = pointBuf.length;
        while (cap < needed) cap *= 2;
        float[] next = new float[cap];
        System.arraycopy(pointBuf, 0, next, 0, pointBuf.length);
        pointBuf = next;
    }
}
