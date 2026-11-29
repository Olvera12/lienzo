package mx.lienzo.core.model;

import java.util.Objects;
import java.util.UUID;

/**
 * Trazo vectorial inmutable tras ser sellado.
 * Guarda el origen en doble precisión (pt de mundo) y las muestras relativas en float32
 * para evitar pérdida de precisión en coordenadas alejadas y permitir portabilidad directa a iOS.
 */
public final class Stroke {

    public final UUID id;
    public final Enums.ToolType tool;
    public final ColorToken color;
    /** Diámetro base del trazo en puntos PDF (pt). */
    public final float baseWidthPt;
    /** Opacidad normalizada [0.05..1.0], especialmente relevante para Resaltador. */
    public final float opacity;
    /** Origen del trazo en coordenadas de mundo (pt). */
    public final double originX;
    public final double originY;
    /** Desplazamientos relativos a (originX, originY) en pt. */
    public final float[] dx;
    public final float[] dy;
    /** Presión normalizada y acotada en [0.0..1.0]. */
    public final float[] pressure;
    /** Delta de tiempo en milisegundos respecto a la muestra anterior (acotado [0..65535]). */
    public final int[] dtMs;
    /** Marca de tiempo Unix (ms) de creación del trazo (preparada para audio sincronizado v2). */
    public final long createdAtMs;
    /** Caja delimitadora precalculada en mundo, inflada por el radio máximo del trazo. */
    public final Rect2D worldBounds;

    public Stroke(
            UUID id,
            Enums.ToolType tool,
            ColorToken color,
            float baseWidthPt,
            float opacity,
            double originX,
            double originY,
            float[] dx,
            float[] dy,
            float[] pressure,
            int[] dtMs,
            long createdAtMs) {
        this.id = Objects.requireNonNull(id, "id");
        this.tool = Objects.requireNonNull(tool, "tool");
        this.color = Objects.requireNonNull(color, "color");
        this.baseWidthPt = Math.max(0.5f, baseWidthPt);
        this.opacity = Math.max(0.05f, Math.min(1.0f, opacity));
        this.originX = originX;
        this.originY = originY;
        int n = dx.length;
        if (dy.length != n || pressure.length != n || dtMs.length != n || n == 0) {
            throw new IllegalArgumentException("Los arreglos de muestras deben tener igual longitud > 0.");
        }
        this.dx = dx;
        this.dy = dy;
        this.pressure = pressure;
        this.dtMs = dtMs;
        this.createdAtMs = createdAtMs;
        // Inflar por 0.95× baseWidthPt (margen holgado sobre el radio máximo M1b = 1.46× baseRadius = 0.73× width).
        this.worldBounds = computeBounds(originX, originY, dx, dy, this.baseWidthPt * 0.95);
    }

    public int pointCount() {
        return dx.length;
    }

    private static Rect2D computeBounds(double ox, double oy, float[] dx, float[] dy, double inflatePt) {
        Rect2D box = Rect2D.empty();
        for (int i = 0; i < dx.length; i++) {
            box.includePoint(ox + dx[i], oy + dy[i]);
        }
        return box.inflated(inflatePt);
    }
}
