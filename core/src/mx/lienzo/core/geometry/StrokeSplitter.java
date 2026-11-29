package mx.lienzo.core.geometry;

import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Divisor geométrico exacto de trazos vectoriales para el Borrador de Precisión (Java 11 puro).
 *
 * Calcula la intersección analítica entre cada segmento de un Stroke y la cápsula barrida
 * del borrador (segmento A->B con radio R_cut), recortando únicamente la porción tocada e
 * interpolando vértices exactos de entrada/salida con su presión y dt proporcionales.
 *
 * Garantías:
 * - Cero asignaciones si la caja AABB del trazo no intersecta la cápsula.
 * - Poda de astillas microscópicas (< max(1.5 pt, 0.5 * baseWidthPt)) para evitar explosión de objetos.
 * - Re-anclaje en double (originX/Y) y nuevos UUID por fragmento para invalidar cachés de Path.
 */
public final class StrokeSplitter {

    /** Resultado determinista del intento de corte sobre un Stroke. */
    public static final class SplitOutcome {
        public static final SplitOutcome UNCHANGED = new SplitOutcome(false, Collections.emptyList());
        public static final SplitOutcome ERASED_ALL = new SplitOutcome(true, Collections.emptyList());

        public final boolean modified;
        public final List<Stroke> fragments;

        public SplitOutcome(boolean modified, List<Stroke> fragments) {
            this.modified = modified;
            this.fragments = fragments;
        }
    }

    private static final double EPS = 1e-4;

    private StrokeSplitter() {
    }

    /**
     * Recorta un trazo contra la cápsula barrida (ax, ay) -> (bx, by) de radio worldRadiusPt.
     * Devuelve UNCHANGED si no hubo corte, ERASED_ALL si desapareció completo, o la lista de fragmentos.
     */
    public static SplitOutcome splitByCapsule(
            Stroke stroke,
            double ax,
            double ay,
            double bx,
            double by,
            double worldRadiusPt) {
        if (stroke == null || stroke.pointCount() == 0) {
            return SplitOutcome.UNCHANGED;
        }

        // Radio efectivo que incorpora un cuarto del grosor del trazo para sensación natural en el borde.
        double rCut = Math.max(1.0, worldRadiusPt + stroke.baseWidthPt * 0.25);

        // Descarte rápido por AABB (cero asignaciones para trazos alejados).
        Rect2D capBox = new Rect2D(
                Math.min(ax, bx) - rCut,
                Math.min(ay, by) - rCut,
                Math.max(ax, bx) + rCut,
                Math.max(ay, by) + rCut);
        if (!stroke.worldBounds.intersects(capBox)) {
            return SplitOutcome.UNCHANGED;
        }

        int n = stroke.pointCount();
        double ox = stroke.originX;
        double oy = stroke.originY;

        // Caso especial: trazo de 1 solo punto.
        if (n == 1) {
            double px = ox + stroke.dx[0];
            double py = oy + stroke.dy[0];
            if (StrokeHitTest.pointToSegmentDistSq(px, py, ax, ay, bx, by) <= rCut * rCut) {
                return SplitOutcome.ERASED_ALL;
            }
            return SplitOutcome.UNCHANGED;
        }

        // Acumulador de fragmentos sobrevivientes (solo se construyen si realmente hay modificación).
        boolean anyCut = false;
        List<Stroke> results = null;
        FragmentBuilder cur = new FragmentBuilder();

        double p0x = ox + stroke.dx[0];
        double p0y = oy + stroke.dy[0];
        boolean p0Inside = StrokeHitTest.pointToSegmentDistSq(p0x, p0y, ax, ay, bx, by) <= rCut * rCut;
        if (!p0Inside) {
            cur.add(p0x, p0y, stroke.pressure[0], 0);
        }

        double[] interval = new double[2];
        for (int i = 0; i < n - 1; i++) {
            double x0 = ox + stroke.dx[i];
            double y0 = oy + stroke.dy[i];
            float pr0 = stroke.pressure[i];

            double x1 = ox + stroke.dx[i + 1];
            double y1 = oy + stroke.dy[i + 1];
            float pr1 = stroke.pressure[i + 1];
            int segDt = stroke.dtMs[i + 1];

            boolean hit = segmentCapsuleInterval(x0, y0, x1, y1, ax, ay, bx, by, rCut, interval);
            if (!hit) {
                if (cur.size == 0) {
                    cur.add(x0, y0, pr0, 0);
                }
                cur.add(x1, y1, pr1, segDt);
                continue;
            }

            anyCut = true;
            double t0 = interval[0];
            double t1 = interval[1];

            boolean startsInside = (t0 <= EPS);
            boolean endsInside = (t1 >= 1.0 - EPS);

            if (startsInside && endsInside) {
                // Segmento completo dentro de la goma: cerrar cualquier fragmento previo.
                results = flushFragment(cur, stroke, results);
            } else if (!startsInside && endsInside) {
                // Entra a la goma en t0: agregar punto exacto de corte Q(t0) y cerrar fragmento.
                if (cur.size == 0) {
                    cur.add(x0, y0, pr0, 0);
                }
                double qx = x0 + t0 * (x1 - x0);
                double qy = y0 + t0 * (y1 - y0);
                float qpr = (float) (pr0 + t0 * (pr1 - pr0));
                int qdt = Math.max(1, (int) Math.round(segDt * t0));
                cur.add(qx, qy, qpr, qdt);
                results = flushFragment(cur, stroke, results);
            } else if (startsInside && !endsInside) {
                // Sale de la goma en t1: cerrar si quedaba algo y abrir nuevo fragmento en Q(t1) -> P1.
                results = flushFragment(cur, stroke, results);
                double qx = x0 + t1 * (x1 - x0);
                double qy = y0 + t1 * (y1 - y0);
                float qpr = (float) (pr0 + t1 * (pr1 - pr0));
                int remDt = Math.max(1, (int) Math.round(segDt * (1.0 - t1)));
                cur.add(qx, qy, qpr, 0);
                cur.add(x1, y1, pr1, remDt);
            } else {
                // Perforación en medio del segmento (0 < t0 < t1 < 1): divide en dos fragmentos exactos.
                if (cur.size == 0) {
                    cur.add(x0, y0, pr0, 0);
                }
                double q0x = x0 + t0 * (x1 - x0);
                double q0y = y0 + t0 * (y1 - y0);
                float q0pr = (float) (pr0 + t0 * (pr1 - pr0));
                int q0dt = Math.max(1, (int) Math.round(segDt * t0));
                cur.add(q0x, q0y, q0pr, q0dt);
                results = flushFragment(cur, stroke, results);

                double q1x = x0 + t1 * (x1 - x0);
                double q1y = y0 + t1 * (y1 - y0);
                float q1pr = (float) (pr0 + t1 * (pr1 - pr0));
                int remDt = Math.max(1, (int) Math.round(segDt * (1.0 - t1)));
                cur.add(q1x, q1y, q1pr, 0);
                cur.add(x1, y1, q1pr == q1pr ? pr1 : pr1, remDt);
            }
        }

        if (!anyCut) {
            return SplitOutcome.UNCHANGED;
        }

        results = flushFragment(cur, stroke, results);
        if (results == null || results.isEmpty()) {
            return SplitOutcome.ERASED_ALL;
        }
        return new SplitOutcome(true, results);
    }

    /**
     * Calcula el intervalo exacto [t0, t1] ⊆ [0, 1] del segmento P0->P1 cubierto por la cápsula
     * convexa (A->B, radio R) = C(A, R) ∪ C(B, R) ∪ Rectángulo(A->B, ±R).
     */
    private static boolean segmentCapsuleInterval(
            double x0, double y0, double x1, double y1,
            double ax, double ay, double bx, double by,
            double r,
            double[] outInterval) {
        double minT = 2.0;
        double maxT = -1.0;

        double[] tmp = new double[2];

        // 1. Círculo en A.
        if (segmentCircleInterval(x0, y0, x1, y1, ax, ay, r, tmp)) {
            if (tmp[0] < minT) minT = tmp[0];
            if (tmp[1] > maxT) maxT = tmp[1];
        }

        // 2. Círculo en B (solo si A != B).
        double ex = bx - ax;
        double ey = by - ay;
        double lenE = Math.hypot(ex, ey);
        if (lenE > 1e-6) {
            if (segmentCircleInterval(x0, y0, x1, y1, bx, by, r, tmp)) {
                if (tmp[0] < minT) minT = tmp[0];
                if (tmp[1] > maxT) maxT = tmp[1];
            }

            // 3. Banda rectangular orientada (slab) entre A y B de semiancho r.
            double ux = ex / lenE;
            double uy = ey / lenE;
            double nx = -uy;
            double ny = ux;

            double rx0 = x0 - ax;
            double ry0 = y0 - ay;
            double dx = x1 - x0;
            double dy = y1 - y0;

            double u0 = rx0 * ux + ry0 * uy;
            double du = dx * ux + dy * uy;
            double v0 = rx0 * nx + ry0 * ny;
            double dv = dx * nx + dy * ny;

            double sMin = 0.0;
            double sMax = 1.0;
            double[] clipped = clipLinearInequality(sMin, sMax, u0, du, 0.0, lenE);
            if (clipped != null) {
                clipped = clipLinearInequality(clipped[0], clipped[1], v0, dv, -r, r);
                if (clipped != null && clipped[0] <= clipped[1]) {
                    if (clipped[0] < minT) minT = clipped[0];
                    if (clipped[1] > maxT) maxT = clipped[1];
                }
            }
        }

        if (maxT < minT) {
            return false;
        }
        outInterval[0] = Math.max(0.0, minT);
        outInterval[1] = Math.min(1.0, maxT);
        return outInterval[1] >= outInterval[0];
    }

    /** Intersección analítica de segmento P(t) = P0 + t*D (t ∈ [0,1]) con el disco (cx, cy, r). */
    private static boolean segmentCircleInterval(
            double x0, double y0, double x1, double y1,
            double cx, double cy, double r,
            double[] out) {
        double dx = x1 - x0;
        double dy = y1 - y0;
        double fx = x0 - cx;
        double fy = y0 - cy;

        double a = dx * dx + dy * dy;
        double c = fx * fx + fy * fy - r * r;

        if (a <= 1e-12) {
            if (c <= 0.0) {
                out[0] = 0.0;
                out[1] = 1.0;
                return true;
            }
            return false;
        }

        double b = 2.0 * (fx * dx + fy * dy);
        double disc = b * b - 4.0 * a * c;
        if (disc < 0.0) {
            return false;
        }
        double sqrtDisc = Math.sqrt(disc);
        double t0 = (-b - sqrtDisc) / (2.0 * a);
        double t1 = (-b + sqrtDisc) / (2.0 * a);
        if (t1 < 0.0 || t0 > 1.0) {
            return false;
        }
        out[0] = Math.max(0.0, t0);
        out[1] = Math.min(1.0, t1);
        return out[0] <= out[1];
    }

    /** Recorta [tMin, tMax] al subintervalo donde lo <= val0 + t * dVal <= hi. */
    private static double[] clipLinearInequality(
            double tMin, double tMax, double val0, double dVal, double lo, double hi) {
        if (Math.abs(dVal) <= 1e-12) {
            return (val0 >= lo && val0 <= hi) ? new double[] { tMin, tMax } : null;
        }
        double a = (lo - val0) / dVal;
        double b = (hi - val0) / dVal;
        double lowT = Math.min(a, b);
        double highT = Math.max(a, b);
        double nMin = Math.max(tMin, lowT);
        double nMax = Math.min(tMax, highT);
        return (nMin <= nMax) ? new double[] { nMin, nMax } : null;
    }

    private static List<Stroke> flushFragment(FragmentBuilder cur, Stroke src, List<Stroke> list) {
        Stroke built = cur.buildAndReset(src);
        if (built != null) {
            if (list == null) {
                list = new ArrayList<>(2);
            }
            list.add(built);
        }
        return list;
    }

    /** Acumulador temporal de vértices en mundo para construir un sub-trazo re-anclado en double. */
    private static final class FragmentBuilder {
        private double[] wx = new double[32];
        private double[] wy = new double[32];
        private float[] pr = new float[32];
        private int[] dt = new int[32];
        int size = 0;

        void add(double x, double y, float pressure, int deltaMs) {
            if (size > 0) {
                double ex = x - wx[size - 1];
                double ey = y - wy[size - 1];
                if (ex * ex + ey * ey < 1e-6) {
                    return;
                }
            }
            if (size >= wx.length) {
                int cap = wx.length * 2;
                double[] nwx = new double[cap];
                double[] nwy = new double[cap];
                float[] npr = new float[cap];
                int[] ndt = new int[cap];
                System.arraycopy(wx, 0, nwx, 0, size);
                System.arraycopy(wy, 0, nwy, 0, size);
                System.arraycopy(pr, 0, npr, 0, size);
                System.arraycopy(dt, 0, ndt, 0, size);
                wx = nwx;
                wy = nwy;
                pr = npr;
                dt = ndt;
            }
            wx[size] = x;
            wy[size] = y;
            pr[size] = pressure;
            dt[size] = (size == 0) ? 0 : Math.max(0, Math.min(65535, deltaMs));
            size++;
        }

        Stroke buildAndReset(Stroke src) {
            int n = size;
            size = 0;
            if (n < 2) {
                return null;
            }
            // Poda de polvo geométrico: descartar astillas diminutas producidas al rozar un borde.
            double arcLen = 0.0;
            for (int i = 1; i < n; i++) {
                arcLen += Math.hypot(wx[i] - wx[i - 1], wy[i] - wy[i - 1]);
            }
            double minLen = Math.max(1.5, src.baseWidthPt * 0.5);
            if (arcLen < minLen) {
                return null;
            }

            double newOriginX = wx[0];
            double newOriginY = wy[0];
            float[] dx = new float[n];
            float[] dy = new float[n];
            float[] pArr = new float[n];
            int[] dtArr = new int[n];
            for (int i = 0; i < n; i++) {
                dx[i] = (float) (wx[i] - newOriginX);
                dy[i] = (float) (wy[i] - newOriginY);
                pArr[i] = pr[i];
                dtArr[i] = (i == 0) ? 0 : dt[i];
            }

            return new Stroke(
                    UUID.randomUUID(),
                    src.tool,
                    src.color,
                    src.baseWidthPt,
                    src.opacity,
                    newOriginX,
                    newOriginY,
                    dx,
                    dy,
                    pArr,
                    dtArr,
                    src.createdAtMs);
        }
    }
}
