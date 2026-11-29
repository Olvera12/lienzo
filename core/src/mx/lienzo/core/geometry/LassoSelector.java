package mx.lienzo.core.geometry;

import mx.lienzo.core.model.FillRegion;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;
import mx.lienzo.core.model.TextBox;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Selector libre poligonal para la herramienta de Lazo (Java 11 puro — v1.1-C).
 *
 * Simplifica el polígono del lazo con RDP (ε = 1.5 pt), descarta lazos degenerados
 * (< 3 vértices o área < 36 pt²) y selecciona de forma determinista:
 * - Stroke: >= 50% de sus muestras dentro del lazo (o punto único dentro).
 * - FillRegion: centroide dentro O >= 50% de sus vértices dentro.
 * - TextBox: centroide dentro O >= 2 de sus 4 esquinas dentro.
 */
public final class LassoSelector {

    public static final class Selection {
        public final Set<UUID> strokeIds;
        public final Set<UUID> fillIds;
        public final Set<UUID> textBoxIds;
        public final Rect2D bounds;

        public Selection(Set<UUID> strokeIds, Set<UUID> fillIds, Set<UUID> textBoxIds, Rect2D bounds) {
            this.strokeIds = Collections.unmodifiableSet(strokeIds);
            this.fillIds = Collections.unmodifiableSet(fillIds);
            this.textBoxIds = Collections.unmodifiableSet(textBoxIds);
            this.bounds = bounds;
        }

        public boolean isEmpty() {
            return strokeIds.isEmpty() && fillIds.isEmpty() && textBoxIds.isEmpty();
        }

        public int totalCount() {
            return strokeIds.size() + fillIds.size() + textBoxIds.size();
        }
    }

    private LassoSelector() {
    }

    /** Ejecuta la selección poligonal sobre todos los elementos de la página (0x01, 0x02, 0x03). */
    public static Selection select(PageModel page, double[] rawX, double[] rawY, int count) {
        if (page == null || rawX == null || rawY == null || count < 3) {
            return emptySelection();
        }

        double[][] simp = PolygonGeometry.simplifyRdp(rawX, rawY, count, 1.5);
        double[] px = simp[0];
        double[] py = simp[1];
        int pn = px.length;
        if (pn < 3) {
            return emptySelection();
        }
        double area = Math.abs(PolygonGeometry.signedArea(px, py, pn));
        if (area < 36.0) {
            return emptySelection();
        }

        Rect2D lassoBox = Rect2D.empty();
        for (int i = 0; i < pn; i++) {
            lassoBox.includePoint(px[i], py[i]);
        }

        Set<UUID> selStrokes = new HashSet<>();
        Set<UUID> selFills = new HashSet<>();
        Set<UUID> selTexts = new HashSet<>();
        Rect2D combined = Rect2D.empty();

        // 1. Trazos (0x01).
        for (int i = 0, n = page.strokeCount(); i < n; i++) {
            Stroke s = page.getStrokeAt(i);
            if (!s.worldBounds.intersects(lassoBox)) continue;
            if (isStrokeSelected(s, px, py, pn)) {
                selStrokes.add(s.id);
                combined.unionInPlace(s.worldBounds);
            }
        }

        // 2. Regiones de relleno (0x02).
        for (int i = 0, n = page.fillCount(); i < n; i++) {
            FillRegion f = page.getFillAt(i);
            if (!f.worldBounds.intersects(lassoBox)) continue;
            if (isFillSelected(f, px, py, pn)) {
                selFills.add(f.id);
                combined.unionInPlace(f.worldBounds);
            }
        }

        // 3. Cajas de texto (0x03).
        for (int i = 0, n = page.textBoxCount(); i < n; i++) {
            TextBox tb = page.getTextBoxAt(i);
            if (!tb.worldBounds.intersects(lassoBox)) continue;
            if (isTextBoxSelected(tb, px, py, pn)) {
                selTexts.add(tb.id);
                combined.unionInPlace(tb.worldBounds);
            }
        }

        return new Selection(selStrokes, selFills, selTexts, combined);
    }

    private static boolean isStrokeSelected(Stroke s, double[] px, double[] py, int pn) {
        int m = s.pointCount();
        if (m == 1) {
            return PolygonGeometry.pointInPolygonEvenOdd(s.originX + s.dx[0], s.originY + s.dy[0], px, py, pn);
        }
        // Muestreo ligero (hasta 48 puntos) para mantener respuesta instantánea en trazos largos.
        int step = Math.max(1, m / 48);
        int tested = 0;
        int inside = 0;
        for (int i = 0; i < m; i += step) {
            tested++;
            if (PolygonGeometry.pointInPolygonEvenOdd(s.originX + s.dx[i], s.originY + s.dy[i], px, py, pn)) {
                inside++;
            }
        }
        return tested > 0 && (inside * 2 >= tested);
    }

    private static boolean isFillSelected(FillRegion f, double[] px, double[] py, int pn) {
        if (PolygonGeometry.pointInPolygonEvenOdd(f.worldBounds.centerX(), f.worldBounds.centerY(), px, py, pn)) {
            return true;
        }
        int m = f.vertexCount();
        int step = Math.max(1, m / 32);
        int tested = 0, inside = 0;
        for (int i = 0; i < m; i += step) {
            tested++;
            if (PolygonGeometry.pointInPolygonEvenOdd(f.originX + f.dx[i], f.originY + f.dy[i], px, py, pn)) {
                inside++;
            }
        }
        return tested > 0 && (inside * 2 >= tested);
    }

    private static boolean isTextBoxSelected(TextBox tb, double[] px, double[] py, int pn) {
        Rect2D b = tb.worldBounds;
        if (PolygonGeometry.pointInPolygonEvenOdd(b.centerX(), b.centerY(), px, py, pn)) {
            return true;
        }
        int cornersInside = 0;
        if (PolygonGeometry.pointInPolygonEvenOdd(b.minX, b.minY, px, py, pn)) cornersInside++;
        if (PolygonGeometry.pointInPolygonEvenOdd(b.maxX, b.minY, px, py, pn)) cornersInside++;
        if (PolygonGeometry.pointInPolygonEvenOdd(b.maxX, b.maxY, px, py, pn)) cornersInside++;
        if (PolygonGeometry.pointInPolygonEvenOdd(b.minX, b.maxY, px, py, pn)) cornersInside++;
        return cornersInside >= 2;
    }

    private static Selection emptySelection() {
        return new Selection(Collections.emptySet(), Collections.emptySet(), Collections.emptySet(), Rect2D.empty());
    }
}
