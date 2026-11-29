package mx.lienzo.core.geometry;

import mx.lienzo.core.model.ColorToken;
import mx.lienzo.core.model.FillRegion;
import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Detector vectorial puro (Java 11) de regiones cerradas para Relleno (v1.1-B).
 *
 * Opera 100% en espacio vectorial (cero flood-fill raster sobre lienzo infinito):
 * 1. Camino rápido: verifica si un único trazo cerrado (o auto-intersectado) contiene (qx, qy),
 *    eligiendo el contorno de menor área (maneja anillos/figuras concéntricas).
 * 2. Camino multi-trazo: construye un grafo planar acotado con los trazos cercanos (<= 128 trazos,
 *    snapping de brechas pequeñas <= 10 pt, corte en intersecciones, poda de colas grado-1) y camina
 *    la cara mínima CCW que encierra (qx, qy), rechazando la cara exterior no acotada.
 * 3. Fallback: si (qx, qy) no está encerrado por ninguna figura acotada, devuelve BACKGROUND_TINT
 *    para aplicar un tinte reversible al fondo de la página.
 */
public final class ContourFillDetector {

    public enum Kind {
        CLOSED_POLYGON,
        BACKGROUND_TINT
    }

    public static final class Result {
        public final Kind kind;
        public final FillRegion fillRegion;

        private Result(Kind kind, FillRegion fillRegion) {
            this.kind = kind;
            this.fillRegion = fillRegion;
        }

        public static Result polygon(FillRegion region) {
            return new Result(Kind.CLOSED_POLYGON, region);
        }

        public static Result backgroundTint() {
            return new Result(Kind.BACKGROUND_TINT, null);
        }
    }

    private static final double MIN_AREA_PT2 = 64.0;
    private static final double MAX_AREA_PT2 = 4_000_000.0;
    private static final int MAX_LOCAL_STROKES = 128;
    private static final int MAX_PLANAR_SEGMENTS = 1024;
    private static final int MAX_FACE_VERTICES = 512;

    private ContourFillDetector() {
    }

    /**
     * Evalúa si un único trazo recién terminado forma un contorno cerrado válido para rellenar
     * (usado en Draw-and-Hold 2.0 s). Devuelve null si el trazo es abierto o degenerado.
     */
    public static FillRegion buildFillFromClosedStroke(Stroke s, ColorToken color, float opacity) {
        double[][] poly = extractSingleStrokeLoop(s);
        if (poly == null) return null;
        return buildFillRegion(poly[0], poly[1], color, opacity);
    }

    /**
     * Detecta la cara cerrada mínima que contiene (qx, qy) entre los trazos de la página,
     * o devuelve BACKGROUND_TINT si el punto está en espacio abierto.
     */
    public static Result detectAtPoint(
            List<Stroke> strokes,
            double qx,
            double qy,
            double localSearchRadiusPt,
            ColorToken fillColor,
            float fillOpacity) {
        if (strokes == null || strokes.isEmpty()) {
            return Result.backgroundTint();
        }

        // 1. Camino rápido: bucles de 1 solo trazo conteniendo (qx, qy); elegir menor área.
        double bestArea = Double.POSITIVE_INFINITY;
        double[][] bestPoly = null;
        for (int i = 0, n = strokes.size(); i < n; i++) {
            Stroke s = strokes.get(i);
            if (!s.worldBounds.contains(qx, qy)) {
                continue;
            }
            double[][] loop = extractSingleStrokeLoop(s);
            if (loop != null && PolygonGeometry.pointInPolygonEvenOdd(qx, qy, loop[0], loop[1], loop[0].length)) {
                double area = Math.abs(PolygonGeometry.signedArea(loop[0], loop[1], loop[0].length));
                if (area >= MIN_AREA_PT2 && area <= MAX_AREA_PT2 && area < bestArea) {
                    bestArea = area;
                    bestPoly = loop;
                }
            }
        }
        if (bestPoly != null) {
            return Result.polygon(buildFillRegion(bestPoly[0], bestPoly[1], fillColor, fillOpacity));
        }

        // 2. Camino multi-trazo: grafo planar local acotado.
        double radius = Math.max(280.0, Math.min(2000.0, localSearchRadiusPt));
        Rect2D window = new Rect2D(qx - radius, qy - radius, qx + radius, qy + radius);
        List<Stroke> local = new ArrayList<>();
        double avgWidthSum = 0.0;
        for (int i = strokes.size() - 1; i >= 0 && local.size() < MAX_LOCAL_STROKES; i--) {
            Stroke s = strokes.get(i);
            if (s.worldBounds.intersects(window)) {
                local.add(s);
                avgWidthSum += s.baseWidthPt;
            }
        }
        if (local.size() < 2) {
            return Result.backgroundTint();
        }
        double avgWidth = avgWidthSum / local.size();
        double[][] multiFace = extractPlanarFace(local, qx, qy, Math.max(10.0, 2.2 * avgWidth));
        if (multiFace != null) {
            return Result.polygon(buildFillRegion(multiFace[0], multiFace[1], fillColor, fillOpacity));
        }

        return Result.backgroundTint();
    }

    /** Extrae un polígono simplificado si el trazo cierra por proximidad de extremos o auto-intersección. */
    private static double[][] extractSingleStrokeLoop(Stroke s) {
        if (s == null || s.pointCount() < 4) return null;
        int n = s.pointCount();
        double[] wx = new double[n];
        double[] wy = new double[n];
        for (int i = 0; i < n; i++) {
            wx[i] = s.originX + s.dx[i];
            wy[i] = s.originY + s.dy[i];
        }
        double len = PolygonGeometry.polylineLength(wx, wy, n);
        if (len < 24.0) return null;

        double endGap = Math.hypot(wx[n - 1] - wx[0], wy[n - 1] - wy[0]);
        // Límite conservador: sella contactos reales a mano (~18..28 pt) sin cerrar falsamente figuras abiertas grandes.
        double maxGap = Math.max(18.0, Math.min(28.0, 2.5 * s.baseWidthPt + 12.0));

        double[] loopX = null;
        double[] loopY = null;

        // 1. Si los extremos no coinciden exactamente, buscar auto-intersección (cola sobrante / overshoot)
        //    para recortar el bucle justo en el cruce sin dejar puntas salientes en el relleno.
        if (endGap > 2.5 && n >= 7) {
            double[] pt = new double[2];
            int bestSpan = -1;
            int bestI = -1, bestJ = -1;
            double bestPx = 0.0, bestPy = 0.0;
            for (int i = 0; i < n - 5; i++) {
                for (int j = i + 4; j < n - 1; j++) {
                    if (segmentIntersection(wx[i], wy[i], wx[i + 1], wy[i + 1],
                            wx[j], wy[j], wx[j + 1], wy[j + 1], pt)) {
                        int span = j - i;
                        if (span > bestSpan) {
                            bestSpan = span;
                            bestI = i;
                            bestJ = j;
                            bestPx = pt[0];
                            bestPy = pt[1];
                        }
                    }
                }
            }
            if (bestSpan >= 4 && bestSpan >= (int) (n * 0.40)) {
                int m = bestSpan + 1;
                loopX = new double[m];
                loopY = new double[m];
                loopX[0] = bestPx;
                loopY[0] = bestPy;
                for (int k = 1; k < m; k++) {
                    loopX[k] = wx[bestI + k];
                    loopY[k] = wy[bestI + k];
                }
            }
        }

        // 2. Si no hubo cruce con cola o el trazo cierra limpio (Smart Shape / contorno exacto), usar el trazo entero.
        if (loopX == null && endGap <= maxGap) {
            loopX = wx;
            loopY = wy;
        }

        if (loopX == null || loopX.length < 4) return null;
        double[][] simp = PolygonGeometry.simplifyRdp(loopX, loopY, loopX.length, 0.9);
        double[] sx = simp[0];
        double[] sy = simp[1];
        int sn = sx.length;
        if (sn >= 2 && Math.hypot(sx[0] - sx[sn - 1], sy[0] - sy[sn - 1]) < 2.0) {
            sn--;
            sx = Arrays.copyOf(sx, sn);
            sy = Arrays.copyOf(sy, sn);
        }
        if (sn < 3) return null;

        double area = Math.abs(PolygonGeometry.signedArea(sx, sy, sn));
        double perim = PolygonGeometry.polylineLength(sx, sy, sn)
                + Math.hypot(sx[0] - sx[sn - 1], sy[0] - sy[sn - 1]);
        double compactness = (4.0 * Math.PI * area) / Math.max(1e-6, perim * perim);
        if (area < MIN_AREA_PT2 || area > MAX_AREA_PT2 || compactness < 0.06) {
            return null;
        }
        return new double[][] { sx, sy };
    }

    // ---- Grafo planar local multi-trazo ----

    private static final class Seg {
        double x0, y0, x1, y1;
        int strokeIdx;
        Seg(double x0, double y0, double x1, double y1, int strokeIdx) {
            this.x0 = x0; this.y0 = y0; this.x1 = x1; this.y1 = y1;
            this.strokeIdx = strokeIdx;
        }
    }

    private static double[][] extractPlanarFace(List<Stroke> strokes, double qx, double qy, double gapSnapPt) {
        List<Seg> rawSegs = new ArrayList<>();
        // Cada extremo guarda {x, y, strokeIdx} para permitir uniones extremo-extremo y extremo-segmento (en T).
        List<double[]> endpoints = new ArrayList<>();

        for (int si = 0; si < strokes.size(); si++) {
            Stroke s = strokes.get(si);
            int n = s.pointCount();
            if (n < 2) continue;
            double[] wx = new double[n];
            double[] wy = new double[n];
            for (int i = 0; i < n; i++) {
                wx[i] = s.originX + s.dx[i];
                wy[i] = s.originY + s.dy[i];
            }
            double[][] simp = PolygonGeometry.simplifyRdp(wx, wy, n, 1.1);
            double[] sx = simp[0];
            double[] sy = simp[1];
            for (int i = 0; i < sx.length - 1 && rawSegs.size() < MAX_PLANAR_SEGMENTS; i++) {
                if (Math.hypot(sx[i + 1] - sx[i], sy[i + 1] - sy[i]) > 0.5) {
                    rawSegs.add(new Seg(sx[i], sy[i], sx[i + 1], sy[i + 1], si));
                }
            }
            if (sx.length >= 2) {
                endpoints.add(new double[] { sx[0], sy[0], si });
                endpoints.add(new double[] { sx[sx.length - 1], sy[sy.length - 1], si });
            }
        }
        if (rawSegs.size() < 3) return null;

        int originalSegCount = rawSegs.size();

        // Puenteo conservador de brechas pequeñas entre extremos cercanos (punta con punta).
        double snapSq = gapSnapPt * gapSnapPt;
        for (int i = 0; i < endpoints.size(); i++) {
            double[] a = endpoints.get(i);
            for (int j = i + 1; j < endpoints.size(); j++) {
                double[] b = endpoints.get(j);
                double dSq = (a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]);
                if (dSq > 0.25 && dSq <= snapSq && rawSegs.size() < MAX_PLANAR_SEGMENTS) {
                    rawSegs.add(new Seg(a[0], a[1], b[0], b[1], -1));
                }
            }
        }

        // Puenteo de uniones en "T" (extremo de un trazo casi tocando el cuerpo de otro trazo).
        double tSnapSq = Math.min(snapSq, Math.max(64.0, gapSnapPt * gapSnapPt * 0.85));
        for (int i = 0; i < endpoints.size() && rawSegs.size() < MAX_PLANAR_SEGMENTS; i++) {
            double[] ep = endpoints.get(i);
            int epStroke = (int) ep[2];
            double bestDSq = tSnapSq;
            double bestPx = 0.0, bestPy = 0.0;
            boolean found = false;
            for (int j = 0; j < originalSegCount; j++) {
                Seg seg = rawSegs.get(j);
                if (seg.strokeIdx == epStroke) continue;
                double vx = seg.x1 - seg.x0;
                double vy = seg.y1 - seg.y0;
                double lenSq = vx * vx + vy * vy;
                if (lenSq < 1e-6) continue;
                double t = ((ep[0] - seg.x0) * vx + (ep[1] - seg.y0) * vy) / lenSq;
                if (t <= 0.02 || t >= 0.98) continue;
                double px = seg.x0 + t * vx;
                double py = seg.y0 + t * vy;
                double dSq = (ep[0] - px) * (ep[0] - px) + (ep[1] - py) * (ep[1] - py);
                if (dSq > 0.25 && dSq <= bestDSq) {
                    bestDSq = dSq;
                    bestPx = px;
                    bestPy = py;
                    found = true;
                }
            }
            if (found) {
                rawSegs.add(new Seg(ep[0], ep[1], bestPx, bestPy, -1));
            }
        }

        // Partir segmentos en intersecciones exactas y construir lista de adyacencia planar.
        int segN = rawSegs.size();
        @SuppressWarnings("unchecked")
        List<Double>[] splits = new List[segN];
        for (int i = 0; i < segN; i++) {
            splits[i] = new ArrayList<>(4);
            splits[i].add(0.0);
            splits[i].add(1.0);
        }
        double[] tOut = new double[2];
        for (int i = 0; i < segN; i++) {
            Seg a = rawSegs.get(i);
            double aMinX = Math.min(a.x0, a.x1), aMaxX = Math.max(a.x0, a.x1);
            double aMinY = Math.min(a.y0, a.y1), aMaxY = Math.max(a.y0, a.y1);
            for (int j = i + 1; j < segN; j++) {
                Seg b = rawSegs.get(j);
                if (Math.max(b.x0, b.x1) < aMinX - 0.5 || Math.min(b.x0, b.x1) > aMaxX + 0.5
                        || Math.max(b.y0, b.y1) < aMinY - 0.5 || Math.min(b.y0, b.y1) > aMaxY + 0.5) {
                    continue;
                }
                if (segmentIntersectionParams(a.x0, a.y0, a.x1, a.y1, b.x0, b.y0, b.x1, b.y1, tOut)) {
                    if (tOut[0] > 1e-4 && tOut[0] < 1.0 - 1e-4) splits[i].add(tOut[0]);
                    if (tOut[1] > 1e-4 && tOut[1] < 1.0 - 1e-4) splits[j].add(tOut[1]);
                }
            }
        }

        // Cuantizar vértices a rejilla fina de 0.5 pt para fusionar encuentros exactos.
        List<double[]> verts = new ArrayList<>();
        Map<Long, Integer> vertMap = new HashMap<>();
        List<List<Integer>> adj = new ArrayList<>();

        for (int i = 0; i < segN; i++) {
            List<Double> ts = splits[i];
            Collections.sort(ts);
            Seg s = rawSegs.get(i);
            int prevV = -1;
            for (int k = 0; k < ts.size(); k++) {
                double t = ts.get(k);
                double px = s.x0 + t * (s.x1 - s.x0);
                double py = s.y0 + t * (s.y1 - s.y0);
                int v = getOrCreateVertex(px, py, verts, vertMap, adj);
                if (prevV >= 0 && prevV != v) {
                    addUndirectedEdge(adj, prevV, v);
                }
                prevV = v;
            }
        }

        // Poda iterativa de vértices de grado 1 (elimina colas colgantes abiertas).
        boolean pruned = true;
        while (pruned) {
            pruned = false;
            for (int u = 0; u < adj.size(); u++) {
                if (adj.get(u).size() == 1) {
                    int w = adj.get(u).get(0);
                    adj.get(u).clear();
                    adj.get(w).remove(Integer.valueOf(u));
                    pruned = true;
                }
            }
        }

        // Lanzar rayo horizontal +X desde (qx, qy) para hallar la arista más cercana a la derecha.
        double bestHitX = Double.POSITIVE_INFINITY;
        int hitU = -1, hitV = -1;
        for (int u = 0; u < adj.size(); u++) {
            double[] pu = verts.get(u);
            for (int v : adj.get(u)) {
                if (v <= u) continue;
                double[] pv = verts.get(v);
                if ((pu[1] > qy) != (pv[1] > qy)) {
                    double hitX = pu[0] + (qy - pu[1]) * (pv[0] - pu[0]) / (pv[1] - pu[1]);
                    if (hitX > qx && hitX < bestHitX) {
                        bestHitX = hitX;
                        // Orientar semiarista para que (qx, qy) quede estrictamente a su izquierda (área CCW > 0).
                        double cross = (pv[0] - pu[0]) * (qy - pu[1]) - (pv[1] - pu[1]) * (qx - pu[0]);
                        if (cross > 0.0) {
                            hitU = u;
                            hitV = v;
                        } else {
                            hitU = v;
                            hitV = u;
                        }
                    }
                }
            }
        }
        if (hitU < 0) return null;

        // Ordenar vecinos salientes de cada vértice por ángulo CCW (atan2 ascendente).
        for (int u = 0; u < adj.size(); u++) {
            final double ux = verts.get(u)[0];
            final double uy = verts.get(u)[1];
            adj.get(u).sort(Comparator.comparingDouble(w -> Math.atan2(verts.get(w)[1] - uy, verts.get(w)[0] - ux)));
        }

        // Caminar la cara minimal manteniendo la región interior a la izquierda (siguiente arista CW en el nodo).
        List<double[]> face = new ArrayList<>();
        int curU = hitU;
        int curV = hitV;
        for (int step = 0; step < MAX_FACE_VERTICES; step++) {
            face.add(verts.get(curU));
            List<Integer> nbrs = adj.get(curV);
            if (nbrs.size() < 2) return null;
            int idxBack = nbrs.indexOf(curU);
            if (idxBack < 0) return null;
            // En orden CCW, girar lo más apretado hacia la izquierda equivale a retroceder 1 paso en la lista CCW.
            int nextW = nbrs.get((idxBack - 1 + nbrs.size()) % nbrs.size());
            curU = curV;
            curV = nextW;
            if (curU == hitU && curV == hitV) {
                break;
            }
        }
        if (curU != hitU || curV != hitV || face.size() < 3) {
            return null;
        }

        int fn = face.size();
        double[] fx = new double[fn];
        double[] fy = new double[fn];
        for (int i = 0; i < fn; i++) {
            fx[i] = face.get(i)[0];
            fy[i] = face.get(i)[1];
        }

        // Aceptar solo cara interior acotada (área firmada CCW > 0) conteniendo (qx, qy).
        double signedArea = PolygonGeometry.signedArea(fx, fy, fn);
        if (signedArea < MIN_AREA_PT2 || signedArea > MAX_AREA_PT2) {
            return null;
        }
        if (!PolygonGeometry.pointInPolygonEvenOdd(qx, qy, fx, fy, fn)) {
            return null;
        }
        return new double[][] { fx, fy };
    }

    private static int getOrCreateVertex(double x, double y, List<double[]> verts,
                                         Map<Long, Integer> map, List<List<Integer>> adj) {
        long gx = Math.round(x * 2.0);
        long gy = Math.round(y * 2.0);
        long key = (gx << 32) ^ (gy & 0xFFFFFFFFL);
        Integer existing = map.get(key);
        if (existing != null) return existing;
        int id = verts.size();
        verts.add(new double[] { x, y });
        adj.add(new ArrayList<>(4));
        map.put(key, id);
        return id;
    }

    private static void addUndirectedEdge(List<List<Integer>> adj, int u, int v) {
        if (!adj.get(u).contains(v)) adj.get(u).add(v);
        if (!adj.get(v).contains(u)) adj.get(v).add(u);
    }

    private static boolean segmentIntersection(
            double ax, double ay, double bx, double by,
            double cx, double cy, double dx, double dy,
            double[] outPt) {
        double[] t = new double[2];
        if (!segmentIntersectionParams(ax, ay, bx, by, cx, cy, dx, dy, t)) return false;
        outPt[0] = ax + t[0] * (bx - ax);
        outPt[1] = ay + t[0] * (by - ay);
        return true;
    }

    private static boolean segmentIntersectionParams(
            double ax, double ay, double bx, double by,
            double cx, double cy, double dx, double dy,
            double[] outParams) {
        double rX = bx - ax, rY = by - ay;
        double sX = dx - cx, sY = dy - cy;
        double denom = rX * sY - rY * sX;
        if (Math.abs(denom) < 1e-9) return false;
        double qpX = cx - ax, qpY = cy - ay;
        double t = (qpX * sY - qpY * sX) / denom;
        double u = (qpX * rY - qpY * rX) / denom;
        if (t >= 0.0 && t <= 1.0 && u >= 0.0 && u <= 1.0) {
            outParams[0] = t;
            outParams[1] = u;
            return true;
        }
        return false;
    }

    private static FillRegion buildFillRegion(double[] x, double[] y, ColorToken color, float opacity) {
        int n = Math.min(x.length, 2048);
        double ox = x[0], oy = y[0];
        float[] dx = new float[n];
        float[] dy = new float[n];
        for (int i = 0; i < n; i++) {
            dx[i] = (float) (x[i] - ox);
            dy[i] = (float) (y[i] - oy);
        }
        return new FillRegion(UUID.randomUUID(), color, opacity, System.currentTimeMillis(), ox, oy, dx, dy);
    }
}
