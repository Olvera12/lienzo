package mx.lienzo.core.model;

import java.util.Objects;
import java.util.UUID;

/**
 * Región poligonal cerrada vectorial producida por Relleno (v1.1-B, bloque TLV 0x02).
 * Se renderiza en la capa Z2 (encima de la plantilla Z1, siempre detrás de Resaltador Z3 y Tinta Z4)
 * conservando nitidez infinita al hacer zoom, soporte de temas adaptativos y exportación vectorial PDF.
 */
public final class FillRegion {

    public final UUID id;
    public final ColorToken color;
    /** Opacidad normalizada [0.05 .. 1.0]. */
    public final float opacity;
    public final long createdAtMs;
    /** Origen del polígono en coordenadas de mundo en doble precisión (pt). */
    public final double originX;
    public final double originY;
    /** Vértices relativos a (originX, originY) en pt (mínimo 3 vértices). */
    public final float[] dx;
    public final float[] dy;
    /** Caja delimitadora precalculada en mundo (pt). */
    public final Rect2D worldBounds;

    public FillRegion(
            UUID id,
            ColorToken color,
            float opacity,
            long createdAtMs,
            double originX,
            double originY,
            float[] dx,
            float[] dy) {
        this.id = Objects.requireNonNull(id, "id");
        this.color = Objects.requireNonNull(color, "color");
        this.opacity = Math.max(0.05f, Math.min(1.0f, Float.isFinite(opacity) ? opacity : 0.28f));
        this.createdAtMs = createdAtMs;
        this.originX = Double.isFinite(originX) ? originX : 0.0;
        this.originY = Double.isFinite(originY) ? originY : 0.0;
        if (dx == null || dy == null || dx.length != dy.length || dx.length < 3) {
            throw new IllegalArgumentException("FillRegion requiere al menos 3 vértices válidos.");
        }
        this.dx = dx;
        this.dy = dy;
        this.worldBounds = computeBounds(this.originX, this.originY, dx, dy);
    }

    public int vertexCount() {
        return dx.length;
    }

    /** Devuelve una copia transformada por escala uniforme desde (anchorX, anchorY) + traslación (tx, ty). */
    public FillRegion transformed(double anchorX, double anchorY, double scale, double tx, double ty) {
        double newOx = anchorX + (originX - anchorX) * scale + tx;
        double newOy = anchorY + (originY - anchorY) * scale + ty;
        int n = dx.length;
        float[] ndx = new float[n];
        float[] ndy = new float[n];
        for (int i = 0; i < n; i++) {
            ndx[i] = (float) (dx[i] * scale);
            ndy[i] = (float) (dy[i] * scale);
        }
        return new FillRegion(UUID.randomUUID(), color, opacity, createdAtMs, newOx, newOy, ndx, ndy);
    }

    private static Rect2D computeBounds(double ox, double oy, float[] dx, float[] dy) {
        Rect2D box = Rect2D.empty();
        for (int i = 0; i < dx.length; i++) {
            box.includePoint(ox + dx[i], oy + dy[i]);
        }
        return box;
    }
}
