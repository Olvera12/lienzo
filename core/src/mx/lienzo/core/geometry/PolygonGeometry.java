package mx.lienzo.core.geometry;

import java.util.Arrays;

/**
 * Utilidades poligonales puras en Java 11 compartidas por SmartShapeRecognizer,
 * ContourFillDetector y LassoSelector (cero duplicación geométrica).
 */
public final class PolygonGeometry {

    private PolygonGeometry() {
    }

    /** Área con signo por fórmula de Shoelace (positiva si CCW en coordenadas cartesianas estándar). */
    public static double signedArea(double[] x, double[] y, int n) {
        if (n < 3) return 0.0;
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            sum += x[i] * y[j] - x[j] * y[i];
        }
        return 0.5 * sum;
    }

    /** Prueba punto-en-polígono por ray-casting par-impar (even-odd). */
    public static boolean pointInPolygonEvenOdd(double qx, double qy, double[] px, double[] py, int n) {
        if (n < 3) return false;
        boolean inside = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = px[i], yi = py[i];
            double xj = px[j], yj = py[j];
            boolean intersects = ((yi > qy) != (yj > qy))
                    && (qx < (xj - xi) * (qy - yi) / (yj - yi) + xi);
            if (intersects) {
                inside = !inside;
            }
        }
        return inside;
    }

    /** Variante sin asignaciones para polígonos almacenados con origen double + deltas float (FillRegion). */
    public static boolean pointInRelativePolygon(
            double qx, double qy, double ox, double oy, float[] dx, float[] dy, int n) {
        if (n < 3) return false;
        boolean inside = false;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = ox + dx[i], yi = oy + dy[i];
            double xj = ox + dx[j], yj = oy + dy[j];
            boolean intersects = ((yi > qy) != (yj > qy))
                    && (qx < (xj - xi) * (qy - yi) / (yj - yi) + xi);
            if (intersects) {
                inside = !inside;
            }
        }
        return inside;
    }

    /** Longitud total de arco de una polilínea abierta. */
    public static double polylineLength(double[] x, double[] y, int n) {
        double len = 0.0;
        for (int i = 1; i < n; i++) {
            len += Math.hypot(x[i] - x[i - 1], y[i] - y[i - 1]);
        }
        return len;
    }

    /** Centroide promedio de vértices (rápido y robusto incluso en polígonos ligeramente auto-cruzados). */
    public static double[] vertexCentroid(double[] x, double[] y, int n) {
        if (n <= 0) return new double[] { 0.0, 0.0 };
        double sx = 0.0, sy = 0.0;
        for (int i = 0; i < n; i++) {
            sx += x[i];
            sy += y[i];
        }
        return new double[] { sx / n, sy / n };
    }

    /**
     * Simplificación Ramer-Douglas-Peucker sobre polilínea abierta.
     * Devuelve un par de arreglos { outX, outY } de igual longitud.
     */
    public static double[][] simplifyRdp(double[] x, double[] y, int n, double epsilon) {
        if (n <= 2) {
            return new double[][] { Arrays.copyOf(x, n), Arrays.copyOf(y, n) };
        }
        boolean[] keep = new boolean[n];
        keep[0] = true;
        keep[n - 1] = true;
        rdpRecurse(x, y, 0, n - 1, epsilon * epsilon, keep);

        int count = 0;
        for (int i = 0; i < n; i++) {
            if (keep[i]) count++;
        }
        double[] ox = new double[count];
        double[] oy = new double[count];
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (keep[i]) {
                ox[k] = x[i];
                oy[k] = y[i];
                k++;
            }
        }
        return new double[][] { ox, oy };
    }

    private static void rdpRecurse(double[] x, double[] y, int start, int end, double epsSq, boolean[] keep) {
        if (end <= start + 1) return;
        double maxDistSq = -1.0;
        int maxIdx = -1;
        double ax = x[start], ay = y[start];
        double bx = x[end], by = y[end];
        for (int i = start + 1; i < end; i++) {
            double dSq = StrokeHitTest.pointToSegmentDistSq(x[i], y[i], ax, ay, bx, by);
            if (dSq > maxDistSq) {
                maxDistSq = dSq;
                maxIdx = i;
            }
        }
        if (maxIdx > start && maxDistSq > epsSq) {
            keep[maxIdx] = true;
            rdpRecurse(x, y, start, maxIdx, epsSq, keep);
            rdpRecurse(x, y, maxIdx, end, epsSq, keep);
        }
    }

    /**
     * Envolvente convexa mediante algoritmo de cadena monótona de Andrew O(n log n).
     * Devuelve { hullX, hullY } en orden CCW sin repetir el primer vértice al final.
     */
    public static double[][] convexHull(double[] x, double[] y, int n) {
        if (n <= 2) {
            return new double[][] { Arrays.copyOf(x, n), Arrays.copyOf(y, n) };
        }
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Arrays.sort(idx, (a, b) -> {
            int cmp = Double.compare(x[a], x[b]);
            return (cmp != 0) ? cmp : Double.compare(y[a], y[b]);
        });

        double[] hx = new double[n * 2];
        double[] hy = new double[n * 2];
        int k = 0;

        // Cadena inferior.
        for (int i = 0; i < n; i++) {
            double px = x[idx[i]], py = y[idx[i]];
            while (k >= 2 && cross(hx[k - 2], hy[k - 2], hx[k - 1], hy[k - 1], px, py) <= 0.0) {
                k--;
            }
            hx[k] = px;
            hy[k] = py;
            k++;
        }

        // Cadena superior.
        int t = k + 1;
        for (int i = n - 2; i >= 0; i--) {
            double px = x[idx[i]], py = y[idx[i]];
            while (k >= t && cross(hx[k - 2], hy[k - 2], hx[k - 1], hy[k - 1], px, py) <= 0.0) {
                k--;
            }
            hx[k] = px;
            hy[k] = py;
            k++;
        }

        int hullCount = Math.max(1, k - 1);
        return new double[][] { Arrays.copyOf(hx, hullCount), Arrays.copyOf(hy, hullCount) };
    }

    private static double cross(double ox, double oy, double ax, double ay, double bx, double by) {
        return (ax - ox) * (by - oy) - (ay - oy) * (bx - ox);
    }
}
