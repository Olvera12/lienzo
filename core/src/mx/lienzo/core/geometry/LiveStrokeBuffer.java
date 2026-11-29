package mx.lienzo.core.geometry;

import mx.lienzo.core.model.ColorToken;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.Stroke;

import java.util.Arrays;
import java.util.UUID;

/**
 * Búfer mutable pre-alojado para capturar muestras de tinta húmeda a 144–240 Hz
 * evitando asignaciones de objetos por cada evento táctil en estado estacionario.
 */
public final class LiveStrokeBuffer {

    private static final int INITIAL_CAPACITY = 2048;

    private boolean active = false;
    private Enums.ToolType tool = Enums.ToolType.PEN;
    private ColorToken color = ColorToken.adaptivePrimary();
    private float baseWidthPt = 2.6f;
    private float opacity = 1.0f;
    private double originX = 0.0;
    private double originY = 0.0;
    private long startWallTimeMs = 0L;
    private long lastEventTimeMs = 0L;

    private float[] dx = new float[INITIAL_CAPACITY];
    private float[] dy = new float[INITIAL_CAPACITY];
    private float[] pressure = new float[INITIAL_CAPACITY];
    private int[] dtMs = new int[INITIAL_CAPACITY];
    private int count = 0;

    public void begin(
            Enums.ToolType tool,
            ColorToken color,
            float baseWidthPt,
            float opacity,
            double worldX,
            double worldY,
            float firstPressure,
            long eventTimeMs) {
        this.active = true;
        this.tool = tool;
        this.color = color;
        this.baseWidthPt = baseWidthPt;
        this.opacity = opacity;
        this.originX = worldX;
        this.originY = worldY;
        this.startWallTimeMs = System.currentTimeMillis();
        this.lastEventTimeMs = eventTimeMs;
        this.count = 0;
        appendSample(worldX, worldY, firstPressure, eventTimeMs);
    }

    public void appendSample(double worldX, double worldY, float samplePressure, long eventTimeMs) {
        if (!active) return;
        float relX = (float) (worldX - originX);
        float relY = (float) (worldY - originY);
        if (!Float.isFinite(relX) || !Float.isFinite(relY)) return;

        // Evita duplicados idénticos consecutivos que no aportan dirección.
        if (count > 0) {
            float ex = relX - dx[count - 1];
            float ey = relY - dy[count - 1];
            if (ex * ex + ey * ey < 0.0025f) {
                return;
            }
        }

        if (count >= dx.length) {
            grow();
        }
        long delta = Math.max(0L, eventTimeMs - lastEventTimeMs);
        int clampedDt = (int) Math.min(65535L, delta);
        float clampedP = Float.isFinite(samplePressure) ? Math.max(0.0f, Math.min(1.0f, samplePressure)) : 0.55f;

        dx[count] = relX;
        dy[count] = relY;
        pressure[count] = clampedP;
        dtMs[count] = (count == 0) ? 0 : clampedDt;
        count++;
        lastEventTimeMs = eventTimeMs;
    }

    public void cancel() {
        active = false;
        count = 0;
    }

    public boolean isActive() {
        return active && count > 0;
    }

    public int getCount() {
        return count;
    }

    public Enums.ToolType getTool() {
        return tool;
    }

    public ColorToken getColor() {
        return color;
    }

    public float getBaseWidthPt() {
        return baseWidthPt;
    }

    public float getOpacity() {
        return opacity;
    }

    public double getOriginX() {
        return originX;
    }

    public double getOriginY() {
        return originY;
    }

    public float getDx(int index) {
        return dx[index];
    }

    public float getDy(int index) {
        return dy[index];
    }

    public float getPressure(int index) {
        return pressure[index];
    }

    /** Longitud acumulada en coordenadas de mundo (pt) del trazo húmedo actual. */
    public double computeArcLength() {
        double len = 0.0;
        for (int i = 1; i < count; i++) {
            len += Math.hypot(dx[i] - dx[i - 1], dy[i] - dy[i - 1]);
        }
        return len;
    }

    /** Construye una instantánea inmutable del trazo actual SIN limpiar el búfer (para Smart Shapes / Relleno). */
    public Stroke peekSnapshotStroke() {
        if (!isActive()) return null;
        return new Stroke(
                UUID.randomUUID(),
                tool,
                color,
                baseWidthPt,
                opacity,
                originX,
                originY,
                Arrays.copyOf(dx, count),
                Arrays.copyOf(dy, count),
                Arrays.copyOf(pressure, count),
                Arrays.copyOf(dtMs, count),
                startWallTimeMs);
    }

    /** Reemplaza la geometría en vivo por la de una figura reconocida (Smart Shape) manteniendo el trazo activo. */
    public void replaceWithStrokeGeometry(Stroke replacement) {
        if (replacement == null) return;
        int n = replacement.pointCount();
        while (dx.length < n) {
            grow();
        }
        this.originX = replacement.originX;
        this.originY = replacement.originY;
        System.arraycopy(replacement.dx, 0, this.dx, 0, n);
        System.arraycopy(replacement.dy, 0, this.dy, 0, n);
        System.arraycopy(replacement.pressure, 0, this.pressure, 0, n);
        System.arraycopy(replacement.dtMs, 0, this.dtMs, 0, n);
        this.count = n;
        this.active = true;
    }

    /**
     * Genera la malla en vivo reutilizando el RibbonMesh suministrado.
     */
    public void buildLiveMesh(StrokeMesher mesher, StrokeMesher.RibbonMesh outMesh) {
        if (!isActive()) {
            outMesh.reset();
            return;
        }
        mesher.buildMesh(dx, dy, pressure, dtMs, count, baseWidthPt, tool, outMesh);
    }

    /**
     * Sella el búfer activo en un Stroke inmutable listo para guardarse en PageModel.
     */
    public Stroke sealToStroke() {
        if (!isActive()) {
            return null;
        }
        Stroke stroke = new Stroke(
                UUID.randomUUID(),
                tool,
                color,
                baseWidthPt,
                opacity,
                originX,
                originY,
                Arrays.copyOf(dx, count),
                Arrays.copyOf(dy, count),
                Arrays.copyOf(pressure, count),
                Arrays.copyOf(dtMs, count),
                startWallTimeMs);
        active = false;
        count = 0;
        return stroke;
    }

    private void grow() {
        int newCap = dx.length * 2;
        dx = Arrays.copyOf(dx, newCap);
        dy = Arrays.copyOf(dy, newCap);
        pressure = Arrays.copyOf(pressure, newCap);
        dtMs = Arrays.copyOf(dtMs, newCap);
    }
}
