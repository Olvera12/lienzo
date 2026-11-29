package mx.lienzo.core.geometry;

import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;

/**
 * Pruebas geométricas de colisión para el Borrador de Trazos (STROKE_ERASER).
 * Opera íntegramente en coordenadas de mundo (pt) y cubre tanto polilíneas como trazos de 1 punto.
 */
public final class StrokeHitTest {

    private StrokeHitTest() {
    }

    /**
     * Calcula el radio efectivo del borrador en unidades de mundo manteniendo
     * una sensación consistente en pantalla independientemente del zoom.
     */
    public static double computeWorldRadius(double screenRadiusPt, double zoom) {
        double safeZoom = Math.max(0.05, zoom);
        double worldR = screenRadiusPt / safeZoom;
        return Math.max(2.0, Math.min(48.0, worldR));
    }

    /**
     * Evalúa si el segmento de borrador (ax, ay) -> (bx, by) con radio worldRadiusPt
     * intersecta el trazo candidato (incluyendo su propio semiancho).
     */
    public static boolean intersectsStroke(
            Stroke stroke,
            double ax,
            double ay,
            double bx,
            double by,
            double worldRadiusPt) {
        if (stroke == null || stroke.pointCount() == 0) {
            return false;
        }

        double hitRadius = worldRadiusPt + stroke.baseWidthPt * 0.5;
        Rect2D segBox = new Rect2D(
                Math.min(ax, bx) - worldRadiusPt,
                Math.min(ay, by) - worldRadiusPt,
                Math.max(ax, bx) + worldRadiusPt,
                Math.max(ay, by) + worldRadiusPt);
        if (!stroke.worldBounds.intersects(segBox)) {
            return false;
        }

        double hitRadiusSq = hitRadius * hitRadius;
        int n = stroke.pointCount();
        double ox = stroke.originX;
        double oy = stroke.originY;

        if (n == 1) {
            double px = ox + stroke.dx[0];
            double py = oy + stroke.dy[0];
            return pointToSegmentDistSq(px, py, ax, ay, bx, by) <= hitRadiusSq;
        }

        double prevX = ox + stroke.dx[0];
        double prevY = oy + stroke.dy[0];
        for (int i = 1; i < n; i++) {
            double curX = ox + stroke.dx[i];
            double curY = oy + stroke.dy[i];
            if (segmentToSegmentDistSq(ax, ay, bx, by, prevX, prevY, curX, curY) <= hitRadiusSq) {
                return true;
            }
            prevX = curX;
            prevY = curY;
        }
        return false;
    }

    /** Distancia al cuadrado entre un punto P y un segmento AB. */
    public static double pointToSegmentDistSq(double px, double py, double ax, double ay, double bx, double by) {
        double abx = bx - ax;
        double aby = by - ay;
        double lenSq = abx * abx + aby * aby;
        if (lenSq <= 1e-12) {
            double dx = px - ax;
            double dy = py - ay;
            return dx * dx + dy * dy;
        }
        double t = ((px - ax) * abx + (py - ay) * aby) / lenSq;
        t = Math.max(0.0, Math.min(1.0, t));
        double projX = ax + t * abx;
        double projY = ay + t * aby;
        double dx = px - projX;
        double dy = py - projY;
        return dx * dx + dy * dy;
    }

    /** Distancia mínima al cuadrado entre los segmentos AB y CD en 2D. */
    private static double segmentToSegmentDistSq(
            double ax, double ay, double bx, double by,
            double cx, double cy, double dx, double dy) {
        if (segmentsCross(ax, ay, bx, by, cx, cy, dx, dy)) {
            return 0.0;
        }
        double d1 = pointToSegmentDistSq(ax, ay, cx, cy, dx, dy);
        double d2 = pointToSegmentDistSq(bx, by, cx, cy, dx, dy);
        double d3 = pointToSegmentDistSq(cx, cy, ax, ay, bx, by);
        double d4 = pointToSegmentDistSq(dx, dy, ax, ay, bx, by);
        return Math.min(Math.min(d1, d2), Math.min(d3, d4));
    }

    private static boolean segmentsCross(
            double ax, double ay, double bx, double by,
            double cx, double cy, double dx, double dy) {
        double o1 = orient(ax, ay, bx, by, cx, cy);
        double o2 = orient(ax, ay, bx, by, dx, dy);
        double o3 = orient(cx, cy, dx, dy, ax, ay);
        double o4 = orient(cx, cy, dx, dy, bx, by);
        return ((o1 > 0 && o2 < 0) || (o1 < 0 && o2 > 0))
                && ((o3 > 0 && o4 < 0) || (o3 < 0 && o4 > 0));
    }

    private static double orient(double ax, double ay, double bx, double by, double cx, double cy) {
        return (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
    }
}
