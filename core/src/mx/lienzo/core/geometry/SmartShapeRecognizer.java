package mx.lienzo.core.geometry;

import mx.lienzo.core.model.Stroke;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Reconocedor geométrico puro en Java 11 para Figuras Automáticas (Smart Shapes — v1.1-B).
 *
 * Se ejecuta únicamente cuando el usuario mantiene quieta la punta al final de un trazo
 * (Draw-and-Hold >= 500 ms, arcLength >= 24 pt) con el toggle de Smart Shapes encendido
 * (apagado por defecto en la plantilla Kanji).
 *
 * Soporta 5 familias invariantes a rotación:
 * 1. Línea recta (LINE) con encaje ortogonal ±6°.
 * 2. Flecha (ARROW) emitida como 2 trazos limpios [asta, chevron] sin solapamiento 180°.
 * 3. Triángulo (TRIANGLE) con encaje horizontal de base ±5°.
 * 4. Rectángulo / Cuadrado (RECTANGLE) mediante OBB de área mínima invariante a rotación.
 * 5. Elipse / Círculo (ELLIPSE) mediante ejes principales PCA y error radial normalizado.
 */
public final class SmartShapeRecognizer {

    public enum ShapeKind {
        NONE,
        LINE,
        ARROW,
        POLYLINE,
        TRIANGLE,
        RECTANGLE,
        ELLIPSE
    }

    public static final class Result {
        public static final Result NONE = new Result(ShapeKind.NONE, Collections.emptyList(), false);

        public final ShapeKind kind;
        public final List<Stroke> strokes;
        public final boolean isClosed;

        public Result(ShapeKind kind, List<Stroke> strokes, boolean isClosed) {
            this.kind = kind;
            this.strokes = strokes;
            this.isClosed = isClosed;
        }

        public boolean recognized() {
            return kind != ShapeKind.NONE && !strokes.isEmpty();
        }
    }

    private static final int RESAMPLE_N = 64;

    private SmartShapeRecognizer() {
    }

    /**
     * Evalúa un trazo manuscrito y devuelve la figura limpia equivalente (o Result.NONE si es escritura libre/Kanji).
     */
    public static Result recognize(Stroke raw) {
        if (raw == null || raw.pointCount() < 6) {
            return Result.NONE;
        }

        int nRaw = raw.pointCount();
        double[] rx = new double[nRaw];
        double[] ry = new double[nRaw];
        for (int i = 0; i < nRaw; i++) {
            rx[i] = raw.originX + raw.dx[i];
            ry[i] = raw.originY + raw.dy[i];
        }

        double totalLen = PolygonGeometry.polylineLength(rx, ry, nRaw);
        if (totalLen < 24.0) {
            return Result.NONE;
        }

        // 0. Recortar pequeños sobrantes (overshoot) al cerrar un cuadrado/triángulo/círculo a mano.
        double[] trimX = rx;
        double[] trimY = ry;
        int nTrim = nRaw;
        if (nRaw >= 12) {
            int trimmedEnd = trimOvershootTail(rx, ry, nRaw, totalLen);
            if (trimmedEnd >= 8 && trimmedEnd < nRaw) {
                trimX = Arrays.copyOf(rx, trimmedEnd);
                trimY = Arrays.copyOf(ry, trimmedEnd);
                nTrim = trimmedEnd;
                totalLen = PolygonGeometry.polylineLength(trimX, trimY, nTrim);
            }
        }

        // 1. Remuestreo uniforme por longitud de arco a 64 puntos.
        double[][] resampled = resampleUniform(trimX, trimY, nTrim, RESAMPLE_N);
        double[] qx = resampled[0];
        double[] qy = resampled[1];

        double minX = qx[0], maxX = qx[0], minY = qy[0], maxY = qy[0];
        for (int i = 1; i < RESAMPLE_N; i++) {
            if (qx[i] < minX) minX = qx[i];
            if (qx[i] > maxX) maxX = qx[i];
            if (qy[i] < minY) minY = qy[i];
            if (qy[i] > maxY) maxY = qy[i];
        }
        double wBox = maxX - minX;
        double hBox = maxY - minY;
        double diag = Math.hypot(wBox, hBox);
        if (diag < 14.0) {
            return Result.NONE;
        }

        double dEnd = Math.hypot(qx[RESAMPLE_N - 1] - qx[0], qy[RESAMPLE_N - 1] - qy[0]);
        double rClose = dEnd / totalLen;
        float medP = computeMedianPressure(raw);

        // 2. Rama Abierta: Línea recta, Flecha o Polilínea con esquinas (┐, ┘, L, U, Z, escalones).
        // Permitir hasta rClose <= 0.30 para figuras cerradas a mano que se quedaron un poco abiertas o pasadas.
        if (rClose > 0.30 && dEnd > Math.max(20.0, 0.25 * diag)) {
            Result line = tryRecognizeLine(raw, qx, qy, totalLen, dEnd, medP);
            if (line.recognized()) {
                return line;
            }
            Result arrow = tryRecognizeArrow(raw, qx, qy, medP);
            if (arrow.recognized()) {
                return arrow;
            }
            Result poly = tryRecognizeOpenPolyline(raw, qx, qy, totalLen, diag, medP);
            if (poly.recognized()) {
                return poly;
            }
            return Result.NONE;
        }
        if (rClose > 0.22) {
            // Zona intermedia (0.22..0.30): probar primero línea/flecha y, si no encaja, intentar figura cerrada.
            Result line = tryRecognizeLine(raw, qx, qy, totalLen, dEnd, medP);
            if (line.recognized()) return line;
            Result arrow = tryRecognizeArrow(raw, qx, qy, medP);
            if (arrow.recognized()) return arrow;
        }

        // 3. Rama Cerrada: Triángulo, Rectángulo/Cuadrado o Elipse/Círculo.
        if (wBox < 12.0 || hBox < 12.0) {
            return Result.NONE;
        }
        Result closed = tryRecognizeClosed(raw, qx, qy, diag, medP);
        if (closed.recognized()) {
            return closed;
        }
        // Si no encajó como figura cerrada pero es un trazo abierto en U/marco casi tocándose, probar polilínea.
        if (rClose > 0.14) {
            return tryRecognizeOpenPolyline(raw, qx, qy, totalLen, diag, medP);
        }
        return Result.NONE;
    }

    /**
     * Si el final del trazo pasó cerca del punto inicial y luego se siguió de largo (overshoot típico
     * al dibujar un cuadrado rápido), recorta esa cola sobrante para evaluar el lazo limpio.
     */
    private static int trimOvershootTail(double[] x, double[] y, int n, double totalLen) {
        double sx = x[0], sy = y[0];
        double endDist = Math.hypot(x[n - 1] - sx, y[n - 1] - sy);
        int scanStart = Math.max(6, (int) (n * 0.65));
        int bestIdx = -1;
        double bestDist = Double.POSITIVE_INFINITY;
        for (int i = scanStart; i < n - 1; i++) {
            double d = Math.hypot(x[i] - sx, y[i] - sy);
            if (d < bestDist) {
                bestDist = d;
                bestIdx = i;
            }
        }
        double closeTol = Math.max(14.0, totalLen * 0.08);
        if (bestIdx > 0 && bestDist < closeTol && endDist > bestDist + 6.0) {
            return bestIdx + 1;
        }
        return n;
    }

    /**
     * Reconoce y endereza trazos abiertos compuestos por 2 a 5 segmentos rectos con esquinas
     * (por ejemplo: ┐, ┘, L, U, Z, escalones o marcos parciales) dibujados sin despegar la pluma.
     * Rechaza curvas continuas suaves y garabatos/escritura en zigzag.
     */
    private static Result tryRecognizeOpenPolyline(Stroke raw, double[] qx, double[] qy,
                                                   double totalLen, double diag, float medP) {
        double eps = Math.max(6.0, 0.052 * diag);
        double[][] simp = PolygonGeometry.simplifyRdp(qx, qy, RESAMPLE_N, eps);
        double[] vx = simp[0];
        double[] vy = simp[1];
        int vn = vx.length;
        if (vn < 3 || vn > 7) {
            return Result.NONE;
        }

        // Fusionar vértices intermedios casi colineales (giro menor a 22°).
        List<Double> fx = new ArrayList<>(vn);
        List<Double> fy = new ArrayList<>(vn);
        fx.add(vx[0]);
        fy.add(vy[0]);
        for (int i = 1; i < vn - 1; i++) {
            double ax = fx.get(fx.size() - 1), ay = fy.get(fy.size() - 1);
            double bx = vx[i], by = vy[i];
            double cx = vx[i + 1], cy = vy[i + 1];
            double l1 = Math.hypot(bx - ax, by - ay);
            double l2 = Math.hypot(cx - bx, cy - by);
            if (l1 < 8.0 || l2 < 8.0) continue;
            double dot = ((bx - ax) * (cx - bx) + (by - ay) * (cy - by)) / (l1 * l2);
            // Mantener el vértice solo si existe un quiebre claro (>= 22° -> cos <= 0.927).
            if (dot <= 0.927) {
                fx.add(bx);
                fy.add(by);
            }
        }
        fx.add(vx[vn - 1]);
        fy.add(vy[vn - 1]);

        int m = fx.size();
        // Exigir entre 2 y 5 segmentos rectos claros (3..6 vértices).
        if (m < 3 || m > 6) {
            return Result.NONE;
        }

        double[] px = new double[m];
        double[] py = new double[m];
        for (int i = 0; i < m; i++) {
            px[i] = fx.get(i);
            py[i] = fy.get(i);
        }

        // Validar longitud mínima de cada segmento y evitar giros de retroceso extremo (> 158°).
        double minSeg = Math.max(14.0, 0.11 * totalLen);
        double polyLen = 0.0;
        for (int i = 0; i < m - 1; i++) {
            double segLen = Math.hypot(px[i + 1] - px[i], py[i + 1] - py[i]);
            if (segLen < minSeg) {
                return Result.NONE;
            }
            polyLen += segLen;
        }
        if (polyLen < totalLen * 0.84) {
            return Result.NONE;
        }
        for (int i = 1; i < m - 1; i++) {
            double v1x = px[i] - px[i - 1], v1y = py[i] - py[i - 1];
            double v2x = px[i + 1] - px[i], v2y = py[i + 1] - py[i];
            double l1 = Math.hypot(v1x, v1y), l2 = Math.hypot(v2x, v2y);
            double dot = (v1x * v2x + v1y * v2y) / Math.max(1e-6, l1 * l2);
            // Rechazar retrocesos agudos casi 180° (zigzags de escritura) y curvas muy planas.
            if (dot < -0.92 || dot > 0.90) {
                return Result.NONE;
            }
        }

        // Verificar que los puntos originales sigan de cerca a los segmentos rectos propuestos.
        double maxErr = 0.0;
        double sumSq = 0.0;
        for (int i = 0; i < RESAMPLE_N; i++) {
            double bestSq = Double.POSITIVE_INFINITY;
            for (int e = 0; e < m - 1; e++) {
                double dSq = StrokeHitTest.pointToSegmentDistSq(qx[i], qy[i], px[e], py[e], px[e + 1], py[e + 1]);
                if (dSq < bestSq) bestSq = dSq;
            }
            double d = Math.sqrt(bestSq);
            if (d > maxErr) maxErr = d;
            sumSq += bestSq;
        }
        double rms = Math.sqrt(sumSq / RESAMPLE_N);
        if (maxErr > Math.max(9.5, 0.075 * diag) || rms > Math.max(4.6, 0.038 * diag)) {
            return Result.NONE;
        }

        // Encajar cada segmento cercano a horizontal o vertical (±8.5°) preservando conectividad de esquinas.
        double[] sx = new double[m];
        double[] sy = new double[m];
        sx[0] = px[0];
        sy[0] = py[0];
        double orthoTol = Math.toRadians(8.5);
        for (int e = 0; e < m - 1; e++) {
            double dx = px[e + 1] - px[e];
            double dy = py[e + 1] - py[e];
            double len = Math.hypot(dx, dy);
            double ang = Math.atan2(dy, dx);
            double snapped = snapAngleToRightAngles(ang, orthoTol);
            sx[e + 1] = sx[e] + Math.cos(snapped) * len;
            sy[e + 1] = sy[e] + Math.sin(snapped) * len;
        }

        Stroke polyStroke = buildSharpPolygonStroke(raw, sx, sy, false, medP);
        return new Result(ShapeKind.POLYLINE, Collections.singletonList(polyStroke), false);
    }

    private static Result tryRecognizeLine(Stroke raw, double[] qx, double[] qy,
                                           double totalLen, double dEnd, float medP) {
        double straightness = dEnd / totalLen;
        if (straightness < 0.89) {
            return Result.NONE;
        }

        // Eje principal PCA (mínimos cuadrados ortogonales) para eliminar temblores al inicio/final del trazo.
        double mx = 0.0, my = 0.0;
        for (int i = 0; i < RESAMPLE_N; i++) {
            mx += qx[i];
            my += qy[i];
        }
        mx /= RESAMPLE_N;
        my /= RESAMPLE_N;

        double sxx = 0.0, syy = 0.0, sxy = 0.0;
        for (int i = 0; i < RESAMPLE_N; i++) {
            double dx = qx[i] - mx;
            double dy = qy[i] - my;
            sxx += dx * dx;
            syy += dy * dy;
            sxy += dx * dy;
        }
        double pcaAngle = 0.5 * Math.atan2(2.0 * sxy, sxx - syy);
        double ux = Math.cos(pcaAngle);
        double uy = Math.sin(pcaAngle);
        // Orientar el vector unitario desde el primer punto hacia el último.
        if (ux * (qx[RESAMPLE_N - 1] - qx[0]) + uy * (qy[RESAMPLE_N - 1] - qy[0]) < 0.0) {
            ux = -ux;
            uy = -uy;
        }

        double minProj = Double.POSITIVE_INFINITY;
        double maxProj = Double.NEGATIVE_INFINITY;
        double maxErr = 0.0;
        double sumSq = 0.0;
        for (int i = 0; i < RESAMPLE_N; i++) {
            double dx = qx[i] - mx;
            double dy = qy[i] - my;
            double proj = dx * ux + dy * uy;
            if (proj < minProj) minProj = proj;
            if (proj > maxProj) maxProj = proj;
            double perp = Math.abs(-dx * uy + dy * ux);
            if (perp > maxErr) maxErr = perp;
            sumSq += perp * perp;
        }
        double rms = Math.sqrt(sumSq / RESAMPLE_N);
        double span = maxProj - minProj;
        if (span < 18.0 || maxErr > Math.max(7.5, 0.068 * span) || rms > Math.max(3.8, 0.034 * span)) {
            return Result.NONE;
        }

        double ax = mx + minProj * ux;
        double ay = my + minProj * uy;

        // Encaje suave a horizontal/vertical si está dentro de ±6.5°.
        double angle = Math.atan2(uy, ux);
        double snapped = snapAngleToRightAngles(angle, Math.toRadians(6.5));
        double ex = ax + Math.cos(snapped) * span;
        double ey = ay + Math.sin(snapped) * span;

        Stroke lineStroke = buildSubdividedPolylineStroke(raw, new double[] { ax, ex }, new double[] { ay, ey }, 12, medP);
        return new Result(ShapeKind.LINE, Collections.singletonList(lineStroke), false);
    }

    private static Result tryRecognizeArrow(Stroke raw, double[] qx, double[] qy, float medP) {
        // Buscar el quiebre más agudo en el tercio final del trazo (inicio de la cabeza de flecha).
        int bestK = -1;
        double bestDot = 1.0;
        for (int k = 32; k <= 56; k++) {
            double v1x = qx[k] - qx[Math.max(0, k - 4)];
            double v1y = qy[k] - qy[Math.max(0, k - 4)];
            double v2x = qx[Math.min(RESAMPLE_N - 1, k + 4)] - qx[k];
            double v2y = qy[Math.min(RESAMPLE_N - 1, k + 4)] - qy[k];
            double l1 = Math.hypot(v1x, v1y);
            double l2 = Math.hypot(v2x, v2y);
            if (l1 > 1e-3 && l2 > 1e-3) {
                double dot = (v1x * v2x + v1y * v2y) / (l1 * l2);
                if (dot < bestDot) {
                    bestDot = dot;
                    bestK = k;
                }
            }
        }
        // Exigir ángulo de giro >= 105° (cos(105°) = -0.2588).
        if (bestK < 0 || bestDot > -0.25) {
            return Result.NONE;
        }

        // Validar asta [0..bestK].
        double sx0 = qx[0], sy0 = qy[0];
        double sx1 = qx[bestK], sy1 = qy[bestK];
        double shaftDist = Math.hypot(sx1 - sx0, sy1 - sy0);
        double shaftArc = PolygonGeometry.polylineLength(qx, qy, bestK + 1);
        if (shaftDist < 24.0 || (shaftDist / Math.max(1e-3, shaftArc)) < 0.91) {
            return Result.NONE;
        }
        double maxShaftErr = 0.0;
        for (int i = 0; i <= bestK; i++) {
            double d = Math.sqrt(StrokeHitTest.pointToSegmentDistSq(qx[i], qy[i], sx0, sy0, sx1, sy1));
            if (d > maxShaftErr) maxShaftErr = d;
        }
        if (maxShaftErr > Math.max(5.5, 0.055 * shaftDist)) {
            return Result.NONE;
        }

        // Validar barba [bestK..63] contra el vector inverso del asta.
        double bx = qx[RESAMPLE_N - 1] - sx1;
        double by = qy[RESAMPLE_N - 1] - sy1;
        double barbDist = Math.hypot(bx, by);
        if (barbDist < Math.max(6.0, 0.09 * shaftDist) || barbDist > 0.48 * shaftDist) {
            return Result.NONE;
        }
        double invUx = (sx0 - sx1) / shaftDist;
        double invUy = (sy0 - sy1) / shaftDist;
        double barbAngleDeg = Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0,
                (bx * invUx + by * invUy) / barbDist))));
        if (barbAngleDeg < 14.0 || barbAngleDeg > 66.0) {
            return Result.NONE;
        }

        // Encaje suave del asta y generación de 2 trazos limpios: [asta, chevron simétrico ±30°].
        double angle = snapAngleToRightAngles(Math.atan2(sy1 - sy0, sx1 - sx0), Math.toRadians(6.0));
        double tipX = sx0 + Math.cos(angle) * shaftDist;
        double tipY = sy0 + Math.sin(angle) * shaftDist;

        double headLen = Math.max(10.0, Math.min(32.0, 0.19 * shaftDist));
        double leftAng = angle + Math.PI - Math.toRadians(30.0);
        double rightAng = angle + Math.PI + Math.toRadians(30.0);
        double lx = tipX + Math.cos(leftAng) * headLen;
        double ly = tipY + Math.sin(leftAng) * headLen;
        double rx2 = tipX + Math.cos(rightAng) * headLen;
        double ry2 = tipY + Math.sin(rightAng) * headLen;

        Stroke shaftStroke = buildSubdividedPolylineStroke(raw, new double[] { sx0, tipX }, new double[] { sy0, tipY }, 10, medP);
        Stroke chevronStroke = buildSharpPolygonStroke(raw, new double[] { lx, tipX, rx2 }, new double[] { ly, tipY, ry2 }, false, medP);
        return new Result(ShapeKind.ARROW, Arrays.asList(shaftStroke, chevronStroke), false);
    }

    private static Result tryRecognizeClosed(Stroke raw, double[] qx, double[] qy, double diag, float medP) {
        double absArea = Math.abs(PolygonGeometry.signedArea(qx, qy, RESAMPLE_N));
        if (absArea < 100.0) {
            return Result.NONE;
        }

        // Envolvente convexa y área de envolvente.
        double[][] hull = PolygonGeometry.convexHull(qx, qy, RESAMPLE_N);
        double[] hx = hull[0];
        double[] hy = hull[1];
        int hn = hx.length;
        if (hn < 3) return Result.NONE;
        double hullArea = Math.abs(PolygonGeometry.signedArea(hx, hy, hn));
        if (hullArea < 100.0) return Result.NONE;
        double solidity = absArea / hullArea;
        if (solidity < 0.74) {
            // Figura cóncava o garabato complejo (p. ej. Kanji): rechazar.
            return Result.NONE;
        }

        // 1. OBB de área mínima invariante a rotación probando los ejes de la envolvente convexa.
        Obb obb = computeMinimumAreaObb(hx, hy, hn);
        double obbFill = absArea / Math.max(1.0, obb.area);

        // 2. Simplificación RDP cerrada para contar esquinas dominantes.
        double eps = Math.max(4.0, Math.min(18.0, 0.055 * diag));
        double[][] simplified = simplifyClosedPolygon(qx, qy, RESAMPLE_N, eps);
        double[] vx = simplified[0];
        double[] vy = simplified[1];
        int vn = vx.length;

        // 3. Evaluar Triángulo (exactamente 3 esquinas limpias).
        if (vn == 3 && solidity >= 0.78 && minInteriorAngleDeg(vx, vy, 3) >= 18.0) {
            double[] triErr = polygonEdgeErrors(qx, qy, RESAMPLE_N, vx, vy, 3);
            if (triErr[0] <= Math.max(8.5, 0.10 * diag) && triErr[1] <= Math.max(4.8, 0.055 * diag)) {
                snapTriangleHorizontalBase(vx, vy);
                Stroke triStroke = buildSharpPolygonStroke(raw, vx, vy, true, medP);
                return new Result(ShapeKind.TRIANGLE, Collections.singletonList(triStroke), true);
            }
        }

        // 4. Evaluar Rectángulo / Cuadrado y Elipse / Círculo (con desempate limpio en zona límite).
        double[] obbCornersX = new double[4];
        double[] obbCornersY = new double[4];
        obb.writeCorners(obbCornersX, obbCornersY);
        double[] rectErr = polygonEdgeErrors(qx, qy, RESAMPLE_N, obbCornersX, obbCornersY, 4);
        boolean rectValid = (vn == 4 || vn == 5 || obbFill >= 0.79)
                && rectErr[0] <= Math.max(11.0, 0.125 * diag)
                && rectErr[1] <= Math.max(6.2, 0.068 * diag);

        EllipseFit ell = fitPcaEllipse(qx, qy, RESAMPLE_N);
        boolean ellValid = ell != null
                && ell.rmsErr <= 0.155
                && ell.maxErr <= 0.29
                && obbFill >= 0.62 && obbFill <= 0.88
                && solidity >= 0.82;

        if (rectValid && ellValid) {
            // Desempate por menor residuo normalizado.
            if ((rectErr[1] / diag) <= (0.5 * ell.rmsErr)) {
                ellValid = false;
            } else {
                rectValid = false;
            }
        }

        if (rectValid) {
            double snappedPhi = snapAngleToRightAngles(obb.angle, Math.toRadians(7.0));
            double rw = obb.width;
            double rh = obb.height;
            // Encajar a cuadrado perfecto si la relación de lados >= 0.88.
            if (Math.min(rw, rh) / Math.max(1e-3, Math.max(rw, rh)) >= 0.88) {
                double side = 0.5 * (rw + rh);
                rw = side;
                rh = side;
            }
            Obb cleanObb = new Obb(obb.cx, obb.cy, rw, rh, snappedPhi);
            cleanObb.writeCorners(obbCornersX, obbCornersY);
            Stroke rectStroke = buildSharpPolygonStroke(raw, obbCornersX, obbCornersY, true, medP);
            return new Result(ShapeKind.RECTANGLE, Collections.singletonList(rectStroke), true);
        }

        if (ellValid) {
            double a = ell.a;
            double b = ell.b;
            // Encajar a círculo perfecto si la relación de semiejes >= 0.86.
            if (Math.min(a, b) / Math.max(1e-3, Math.max(a, b)) >= 0.86) {
                double r = 0.5 * (a + b);
                a = r;
                b = r;
            }
            Stroke ellStroke = buildEllipseStroke(raw, ell.cx, ell.cy, a, b, ell.angle, medP);
            return new Result(ShapeKind.ELLIPSE, Collections.singletonList(ellStroke), true);
        }

        return Result.NONE;
    }

    // ---- Helpers geométricos ----

    private static final class Obb {
        final double cx, cy, width, height, angle, area;

        Obb(double cx, double cy, double width, double height, double angle) {
            this.cx = cx;
            this.cy = cy;
            this.width = width;
            this.height = height;
            this.angle = angle;
            this.area = width * height;
        }

        void writeCorners(double[] outX, double[] outY) {
            double c = Math.cos(angle), s = Math.sin(angle);
            double hw = width * 0.5, hh = height * 0.5;
            double[] lx = { -hw, hw, hw, -hw };
            double[] ly = { -hh, -hh, hh, hh };
            for (int i = 0; i < 4; i++) {
                outX[i] = cx + lx[i] * c - ly[i] * s;
                outY[i] = cy + lx[i] * s + ly[i] * c;
            }
        }
    }

    private static Obb computeMinimumAreaObb(double[] hx, double[] hy, int hn) {
        Obb best = null;
        for (int i = 0; i < hn; i++) {
            int j = (i + 1) % hn;
            double ang = Math.atan2(hy[j] - hy[i], hx[j] - hx[i]);
            double c = Math.cos(-ang), s = Math.sin(-ang);
            double minU = Double.POSITIVE_INFINITY, maxU = Double.NEGATIVE_INFINITY;
            double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
            for (int k = 0; k < hn; k++) {
                double u = hx[k] * c - hy[k] * s;
                double v = hx[k] * s + hy[k] * c;
                if (u < minU) minU = u;
                if (u > maxU) maxU = u;
                if (v < minV) minV = v;
                if (v > maxV) maxV = v;
            }
            double w = maxU - minU;
            double h = maxV - minV;
            double area = w * h;
            if (best == null || area < best.area) {
                double midU = 0.5 * (minU + maxU);
                double midV = 0.5 * (minV + maxV);
                double cf = Math.cos(ang), sf = Math.sin(ang);
                double cx = midU * cf - midV * sf;
                double cy = midU * sf + midV * cf;
                best = new Obb(cx, cy, w, h, ang);
            }
        }
        return best;
    }

    private static final class EllipseFit {
        final double cx, cy, a, b, angle, rmsErr, maxErr;

        EllipseFit(double cx, double cy, double a, double b, double angle, double rmsErr, double maxErr) {
            this.cx = cx;
            this.cy = cy;
            this.a = a;
            this.b = b;
            this.angle = angle;
            this.rmsErr = rmsErr;
            this.maxErr = maxErr;
        }
    }

    private static EllipseFit fitPcaEllipse(double[] x, double[] y, int n) {
        double cx = 0, cy = 0;
        for (int i = 0; i < n; i++) {
            cx += x[i];
            cy += y[i];
        }
        cx /= n;
        cy /= n;

        double cxx = 0, cyy = 0, cxy = 0;
        for (int i = 0; i < n; i++) {
            double dx = x[i] - cx;
            double dy = y[i] - cy;
            cxx += dx * dx;
            cyy += dy * dy;
            cxy += dx * dy;
        }
        cxx /= n;
        cyy /= n;
        cxy /= n;

        double angle = 0.5 * Math.atan2(2.0 * cxy, cxx - cyy);
        double cos = Math.cos(-angle), sin = Math.sin(-angle);
        double minU = Double.POSITIVE_INFINITY, maxU = Double.NEGATIVE_INFINITY;
        double minV = Double.POSITIVE_INFINITY, maxV = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            double dx = x[i] - cx;
            double dy = y[i] - cy;
            double u = dx * cos - dy * sin;
            double v = dx * sin + dy * cos;
            if (u < minU) minU = u;
            if (u > maxU) maxU = u;
            if (v < minV) minV = v;
            if (v > maxV) maxV = v;
        }
        double a = 0.5 * (maxU - minU);
        double b = 0.5 * (maxV - minV);
        if (a < 6.0 || b < 6.0) return null;

        // Re-centrar al punto medio real de la proyección para corregir sesgo de densidad de muestras.
        double midU = 0.5 * (minU + maxU);
        double midV = 0.5 * (minV + maxV);
        double cf = Math.cos(angle), sf = Math.sin(angle);
        cx += midU * cf - midV * sf;
        cy += midU * sf + midV * cf;

        double sumSq = 0.0;
        double maxErr = 0.0;
        for (int i = 0; i < n; i++) {
            double dx = x[i] - cx;
            double dy = y[i] - cy;
            double u = (dx * cos - dy * sin) / a;
            double v = (dx * sin + dy * cos) / b;
            double err = Math.abs(Math.hypot(u, v) - 1.0);
            sumSq += err * err;
            if (err > maxErr) maxErr = err;
        }
        return new EllipseFit(cx, cy, a, b, angle, Math.sqrt(sumSq / n), maxErr);
    }

    private static double[][] simplifyClosedPolygon(double[] x, double[] y, int n, double eps) {
        // Anclar en el punto más alejado del centroide para que la costura caiga en una esquina real.
        double[] c = PolygonGeometry.vertexCentroid(x, y, n);
        int startIdx = 0;
        double bestDistSq = -1.0;
        for (int i = 0; i < n; i++) {
            double dSq = (x[i] - c[0]) * (x[i] - c[0]) + (y[i] - c[1]) * (y[i] - c[1]);
            if (dSq > bestDistSq) {
                bestDistSq = dSq;
                startIdx = i;
            }
        }
        double[] rx = new double[n + 1];
        double[] ry = new double[n + 1];
        for (int i = 0; i <= n; i++) {
            int idx = (startIdx + i) % n;
            rx[i] = x[idx];
            ry[i] = y[idx];
        }
        double[][] rdp = PolygonGeometry.simplifyRdp(rx, ry, n + 1, eps);
        int m = rdp[0].length;
        if (m >= 2 && Math.hypot(rdp[0][0] - rdp[0][m - 1], rdp[1][0] - rdp[1][m - 1]) < eps) {
            m--;
        }
        // Fusionar vértices casi colineales (ángulo > 156°).
        List<Double> fx = new ArrayList<>(m);
        List<Double> fy = new ArrayList<>(m);
        for (int i = 0; i < m; i++) {
            fx.add(rdp[0][i]);
            fy.add(rdp[1][i]);
        }
        boolean merged = true;
        while (merged && fx.size() > 3) {
            merged = false;
            int sz = fx.size();
            for (int i = 0; i < sz; i++) {
                int prev = (i - 1 + sz) % sz;
                int next = (i + 1) % sz;
                double u1x = fx.get(i) - fx.get(prev);
                double u1y = fy.get(i) - fy.get(prev);
                double u2x = fx.get(next) - fx.get(i);
                double u2y = fy.get(next) - fy.get(i);
                double l1 = Math.hypot(u1x, u1y);
                double l2 = Math.hypot(u2x, u2y);
                if (l1 < 1e-3 || l2 < 1e-3) {
                    fx.remove(i);
                    fy.remove(i);
                    merged = true;
                    break;
                }
                double cos = (u1x * u2x + u1y * u2y) / (l1 * l2);
                if (cos > 0.913) { // Desviación < 24° (ángulo interior > 156°)
                    fx.remove(i);
                    fy.remove(i);
                    merged = true;
                    break;
                }
            }
        }
        double[] ox = new double[fx.size()];
        double[] oy = new double[fy.size()];
        for (int i = 0; i < fx.size(); i++) {
            ox[i] = fx.get(i);
            oy[i] = fy.get(i);
        }
        return new double[][] { ox, oy };
    }

    private static double minInteriorAngleDeg(double[] vx, double[] vy, int n) {
        double minDeg = 180.0;
        for (int i = 0; i < n; i++) {
            int prev = (i - 1 + n) % n;
            int next = (i + 1) % n;
            double ax = vx[prev] - vx[i], ay = vy[prev] - vy[i];
            double bx = vx[next] - vx[i], by = vy[next] - vy[i];
            double la = Math.hypot(ax, ay), lb = Math.hypot(bx, by);
            if (la < 1e-3 || lb < 1e-3) return 0.0;
            double cos = Math.max(-1.0, Math.min(1.0, (ax * bx + ay * by) / (la * lb)));
            double deg = Math.toDegrees(Math.acos(cos));
            if (deg < minDeg) minDeg = deg;
        }
        return minDeg;
    }

    private static double[] polygonEdgeErrors(double[] qx, double[] qy, int qn, double[] vx, double[] vy, int vn) {
        double maxErr = 0.0;
        double sumSq = 0.0;
        for (int i = 0; i < qn; i++) {
            double bestSq = Double.POSITIVE_INFINITY;
            for (int e = 0; e < vn; e++) {
                int e2 = (e + 1) % vn;
                double dSq = StrokeHitTest.pointToSegmentDistSq(qx[i], qy[i], vx[e], vy[e], vx[e2], vy[e2]);
                if (dSq < bestSq) bestSq = dSq;
            }
            double d = Math.sqrt(bestSq);
            if (d > maxErr) maxErr = d;
            sumSq += bestSq;
        }
        return new double[] { maxErr, Math.sqrt(sumSq / qn) };
    }

    private static void snapTriangleHorizontalBase(double[] vx, double[] vy) {
        double tolRad = Math.toRadians(5.0);
        for (int i = 0; i < 3; i++) {
            int j = (i + 1) % 3;
            double ang = Math.atan2(vy[j] - vy[i], vx[j] - vx[i]);
            double snapped = snapAngleToRightAngles(ang, tolRad);
            if (Math.abs(snapped - ang) > 1e-5 && (Math.abs(Math.sin(snapped)) < 1e-3)) {
                double avgY = 0.5 * (vy[i] + vy[j]);
                vy[i] = avgY;
                vy[j] = avgY;
                return;
            }
        }
    }

    private static double snapAngleToRightAngles(double rad, double tolRad) {
        double step = Math.PI * 0.5;
        double nearest = Math.round(rad / step) * step;
        return (Math.abs(rad - nearest) <= tolRad) ? nearest : rad;
    }

    private static double[][] resampleUniform(double[] x, double[] y, int n, int targetCount) {
        double[] cum = new double[n];
        cum[0] = 0.0;
        for (int i = 1; i < n; i++) {
            cum[i] = cum[i - 1] + Math.hypot(x[i] - x[i - 1], y[i] - y[i - 1]);
        }
        double total = Math.max(1e-6, cum[n - 1]);
        double[] ox = new double[targetCount];
        double[] oy = new double[targetCount];
        int seg = 0;
        for (int k = 0; k < targetCount; k++) {
            double dist = (k / (double) (targetCount - 1)) * total;
            while (seg < n - 2 && cum[seg + 1] < dist) {
                seg++;
            }
            double segLen = Math.max(1e-6, cum[seg + 1] - cum[seg]);
            double t = Math.max(0.0, Math.min(1.0, (dist - cum[seg]) / segLen));
            ox[k] = x[seg] + t * (x[seg + 1] - x[seg]);
            oy[k] = y[seg] + t * (y[seg + 1] - y[seg]);
        }
        return new double[][] { ox, oy };
    }

    private static Stroke buildSubdividedPolylineStroke(Stroke src, double[] wx, double[] wy, int steps, float pressure) {
        int m = steps + 1;
        double ox = wx[0], oy = wy[0];
        float[] dx = new float[m];
        float[] dy = new float[m];
        float[] pr = new float[m];
        int[] dt = new int[m];
        for (int i = 0; i < m; i++) {
            double t = i / (double) steps;
            dx[i] = (float) ((wx[0] + t * (wx[1] - wx[0])) - ox);
            dy[i] = (float) ((wy[0] + t * (wy[1] - wy[0])) - oy);
            pr[i] = pressure;
            dt[i] = (i == 0) ? 0 : 12;
        }
        return new Stroke(UUID.randomUUID(), src.tool, src.color, src.baseWidthPt, src.opacity,
                ox, oy, dx, dy, pr, dt, src.createdAtMs);
    }

    private static Stroke buildSharpPolygonStroke(Stroke src, double[] vx, double[] vy, boolean close, float pressure) {
        int edges = close ? vx.length : (vx.length - 1);
        int sub = 6;
        int total = edges * sub + 1;
        double ox = vx[0], oy = vy[0];
        float[] dx = new float[total];
        float[] dy = new float[total];
        float[] pr = new float[total];
        int[] dt = new int[total];
        int k = 0;
        for (int e = 0; e < edges; e++) {
            int e2 = (e + 1) % vx.length;
            for (int s = 0; s < sub; s++) {
                double t = s / (double) sub;
                dx[k] = (float) ((vx[e] + t * (vx[e2] - vx[e])) - ox);
                dy[k] = (float) ((vy[e] + t * (vy[e2] - vy[e])) - oy);
                pr[k] = pressure;
                dt[k] = (k == 0) ? 0 : 10;
                k++;
            }
        }
        int lastIdx = close ? 0 : (vx.length - 1);
        dx[k] = (float) (vx[lastIdx] - ox);
        dy[k] = (float) (vy[lastIdx] - oy);
        pr[k] = pressure;
        dt[k] = 10;
        return new Stroke(UUID.randomUUID(), src.tool, src.color, src.baseWidthPt, src.opacity,
                ox, oy, dx, dy, pr, dt, src.createdAtMs);
    }

    private static Stroke buildEllipseStroke(Stroke src, double cx, double cy, double a, double b,
                                             double angle, float pressure) {
        int segs = 64;
        int m = segs + 1;
        double cos = Math.cos(angle), sin = Math.sin(angle);
        double ox = cx + a * cos;
        double oy = cy + a * sin;
        float[] dx = new float[m];
        float[] dy = new float[m];
        float[] pr = new float[m];
        int[] dt = new int[m];
        for (int i = 0; i < m; i++) {
            double theta = (2.0 * Math.PI * i) / segs;
            double ux = a * Math.cos(theta);
            double uy = b * Math.sin(theta);
            double px = cx + ux * cos - uy * sin;
            double py = cy + ux * sin + uy * cos;
            dx[i] = (float) (px - ox);
            dy[i] = (float) (py - oy);
            pr[i] = pressure;
            dt[i] = (i == 0) ? 0 : 10;
        }
        return new Stroke(UUID.randomUUID(), src.tool, src.color, src.baseWidthPt, src.opacity,
                ox, oy, dx, dy, pr, dt, src.createdAtMs);
    }

    private static float computeMedianPressure(Stroke s) {
        int n = s.pointCount();
        float[] copy = Arrays.copyOf(s.pressure, n);
        Arrays.sort(copy);
        float p = copy[n / 2];
        return (Float.isFinite(p) && p > 0.05f) ? p : 0.55f;
    }
}
