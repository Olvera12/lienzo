package mx.lienzo.core.engine;

import mx.lienzo.core.model.FillRegion;
import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;

import java.util.UUID;

/**
 * Motor matemático puro (Java 11) de transformación afín uniforme (mover y escalar) para Lazo.
 *
 * Restringe el escalado a similitud uniforme bloqueada en [0.15× .. 8.0×] desde las 4 esquinas
 * opuestas para impedir deformación de tipografía y anchos de trazo. Durante el arrastre se usa
 * como previsualización por matriz de Canvas a 144 Hz; al soltar se hornea con nuevos UUIDs.
 */
public final class SelectionTransform {

    public static final int HANDLE_NONE = -1;
    public static final int HANDLE_NW = 0;
    public static final int HANDLE_NE = 1;
    public static final int HANDLE_SE = 2;
    public static final int HANDLE_SW = 3;

    public static final double MIN_SCALE = 0.15;
    public static final double MAX_SCALE = 8.0;

    private SelectionTransform() {
    }

    /** Detecta si (wx, wy) toca alguna de las 4 esquinas de la caja seleccionada. */
    public static int hitTestCornerHandle(Rect2D bounds, double wx, double wy, double hitRadiusWorld) {
        if (bounds == null || bounds.isEmpty()) return HANDLE_NONE;
        double rSq = hitRadiusWorld * hitRadiusWorld;
        double[] hx = { bounds.minX, bounds.maxX, bounds.maxX, bounds.minX };
        double[] hy = { bounds.minY, bounds.minY, bounds.maxY, bounds.maxY };
        for (int i = 0; i < 4; i++) {
            double dx = wx - hx[i];
            double dy = wy - hy[i];
            if (dx * dx + dy * dy <= rSq) {
                return i;
            }
        }
        return HANDLE_NONE;
    }

    /** Devuelve la esquina ancla opuesta { anchorX, anchorY } para un handle de esquina [0..3]. */
    public static double[] getOppositeAnchor(Rect2D bounds, int handle) {
        switch (handle) {
            case HANDLE_NW: return new double[] { bounds.maxX, bounds.maxY };
            case HANDLE_NE: return new double[] { bounds.minX, bounds.maxY };
            case HANDLE_SE: return new double[] { bounds.minX, bounds.minY };
            case HANDLE_SW: return new double[] { bounds.maxX, bounds.minY };
            default: return new double[] { bounds.centerX(), bounds.centerY() };
        }
    }

    /** Devuelve la esquina original { cornerX, cornerY } del handle arrastrado [0..3]. */
    public static double[] getHandleCorner(Rect2D bounds, int handle) {
        switch (handle) {
            case HANDLE_NW: return new double[] { bounds.minX, bounds.minY };
            case HANDLE_NE: return new double[] { bounds.maxX, bounds.minY };
            case HANDLE_SE: return new double[] { bounds.maxX, bounds.maxY };
            case HANDLE_SW: return new double[] { bounds.minX, bounds.maxY };
            default: return new double[] { bounds.centerX(), bounds.centerY() };
        }
    }

    /**
     * Calcula el factor de escala uniforme s ∈ [0.15 .. 8.0] proyectando el cursor sobre
     * la diagonal original (C0 - Anchor). Nunca devuelve escala negativa ni NaN si se cruza el ancla.
     */
    public static double computeUniformScale(
            double anchorX, double anchorY,
            double corner0X, double corner0Y,
            double curX, double curY) {
        double diagX = corner0X - anchorX;
        double diagY = corner0Y - anchorY;
        double diagLenSq = diagX * diagX + diagY * diagY;
        if (diagLenSq <= 1e-6) {
            return 1.0;
        }
        double curVecX = curX - anchorX;
        double curVecY = curY - anchorY;
        double s = (curVecX * diagX + curVecY * diagY) / diagLenSq;
        if (!Double.isFinite(s)) return 1.0;
        return Math.max(MIN_SCALE, Math.min(MAX_SCALE, s));
    }

    /** Genera una copia inmutable de un Stroke escalada uniformemente desde (anchorX, anchorY) + (tx, ty). */
    public static Stroke transformStroke(Stroke src, double anchorX, double anchorY, double scale, double tx, double ty) {
        double newOx = anchorX + (src.originX - anchorX) * scale + tx;
        double newOy = anchorY + (src.originY - anchorY) * scale + ty;
        int n = src.pointCount();
        float[] ndx = new float[n];
        float[] ndy = new float[n];
        for (int i = 0; i < n; i++) {
            ndx[i] = (float) (src.dx[i] * scale);
            ndy[i] = (float) (src.dy[i] * scale);
        }
        float newWidth = (float) Math.max(0.5, Math.min(80.0, src.baseWidthPt * scale));
        // Generar nuevo UUID cuando cambia la escala para invalidar automáticamente pathCache.
        UUID newId = (Math.abs(scale - 1.0) > 1e-4) ? UUID.randomUUID() : src.id;
        return new Stroke(newId, src.tool, src.color, newWidth, src.opacity,
                newOx, newOy, ndx, ndy, src.pressure.clone(), src.dtMs.clone(), src.createdAtMs);
    }

    public static Stroke mirrorStrokeHorizontally(Stroke src, double axisX) {
        return new Stroke(UUID.randomUUID(), src.tool, src.color, src.baseWidthPt, src.opacity,
                axisX + (axisX - src.originX), src.originY, mirrorOffsets(src.dx), src.dy.clone(),
                src.pressure.clone(), src.dtMs.clone(), src.createdAtMs);
    }

    public static FillRegion mirrorFillHorizontally(FillRegion src, double axisX) {
        return new FillRegion(UUID.randomUUID(), src.color, src.opacity, src.createdAtMs,
                axisX + (axisX - src.originX), src.originY, mirrorOffsets(src.dx), src.dy.clone());
    }

    /** Rota un Stroke alrededor de (anchorX, anchorY) por angleRad radianes, generando nuevo UUID. */
    public static Stroke rotateStroke(Stroke src, double anchorX, double anchorY, double angleRad) {
        double cos = Math.cos(angleRad);
        double sin = Math.sin(angleRad);
        double oxRel = src.originX - anchorX;
        double oyRel = src.originY - anchorY;
        double newOx = anchorX + (oxRel * cos - oyRel * sin);
        double newOy = anchorY + (oxRel * sin + oyRel * cos);
        int n = src.pointCount();
        float[] ndx = new float[n];
        float[] ndy = new float[n];
        for (int i = 0; i < n; i++) {
            double rx = src.dx[i];
            double ry = src.dy[i];
            ndx[i] = (float) (rx * cos - ry * sin);
            ndy[i] = (float) (rx * sin + ry * cos);
        }
        return new Stroke(UUID.randomUUID(), src.tool, src.color, src.baseWidthPt, src.opacity,
                newOx, newOy, ndx, ndy, src.pressure.clone(), src.dtMs.clone(), src.createdAtMs);
    }

    /** Rota un FillRegion alrededor de (anchorX, anchorY) por angleRad radianes, generando nuevo UUID. */
    public static FillRegion rotateFill(FillRegion src, double anchorX, double anchorY, double angleRad) {
        double cos = Math.cos(angleRad);
        double sin = Math.sin(angleRad);
        double oxRel = src.originX - anchorX;
        double oyRel = src.originY - anchorY;
        double newOx = anchorX + (oxRel * cos - oyRel * sin);
        double newOy = anchorY + (oxRel * sin + oyRel * cos);
        int n = src.vertexCount();
        float[] ndx = new float[n];
        float[] ndy = new float[n];
        for (int i = 0; i < n; i++) {
            double rx = src.dx[i];
            double ry = src.dy[i];
            ndx[i] = (float) (rx * cos - ry * sin);
            ndy[i] = (float) (rx * sin + ry * cos);
        }
        return new FillRegion(UUID.randomUUID(), src.color, src.opacity, src.createdAtMs, newOx, newOy, ndx, ndy);
    }

    /** Encaja suavemente el ángulo a múltiplos de 90° cuando está dentro de la tolerancia tolRad. */
    public static double snapRightAngle(double angleRad, double tolRad) {
        double step = Math.PI * 0.5;
        double nearest = Math.round(angleRad / step) * step;
        return (Math.abs(angleRad - nearest) <= tolRad) ? nearest : angleRad;
    }

    private static float[] mirrorOffsets(float[] offsets) {
        float[] mirrored = new float[offsets.length];
        for (int i = 0; i < offsets.length; i++) {
            mirrored[i] = -offsets[i];
        }
        return mirrored;
    }
}
