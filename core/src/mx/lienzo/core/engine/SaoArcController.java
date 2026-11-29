package mx.lienzo.core.engine;

import mx.lienzo.core.model.Enums;

/**
 * Controlador geométrico puro (Java 11) para los 2 arcos deslizables continuos del menú SAO:
 * - Arco 1 (Superior, -145° a -35°): grosor continuo de la herramienta de escritura activa
 *   (Pluma o Resaltador).
 * - Arco 2 (Inferior, +145° a +35° de izquierda a derecha): tamaño base continuo del Borrador,
 *   siempre visible y ajustable sin cambiar primero al borrador.
 *
 * Resuelve proyección angular anti-salto (sin discontinuidad en ±180°), guardia de singularidad
 * central y curvas perceptuales no lineales para dar mayor resolución en grosores finos.
 */
public final class SaoArcController {

    public enum ArcId {
        NONE,
        WRITING_WIDTH,
        ERASER_SIZE
    }

    // Geometría en dp del anillo perimetral de sliders continuos.
    public static final float SLIDER_RING_DP = 136f;
    public static final float SLIDER_HIT_INNER_DP = 112f;
    public static final float SLIDER_HIT_OUTER_DP = 168f;
    public static final float CENTER_DEAD_RADIUS_DP = 24f;

    // Rangos angulares en coordenadas de Canvas Android (0° = derecha, sentido horario positivo, -90° = arriba).
    public static final float TOP_START_DEG = -145f;
    public static final float TOP_SWEEP_DEG = 110f; // -145° (izq, u=0) -> -35° (der, u=1)
    public static final float BOT_LEFT_DEG = 145f;  // +145° (izq, u=0) -> +35° (der, u=1)
    public static final float BOT_RIGHT_DEG = 35f;
    public static final float ARC_HALF_SPAN_DEG = 55f;
    public static final float HIT_ANGLE_PAD_DEG = 9f;

    // Rangos de grosor/radio en puntos PDF (pt).
    public static final float PEN_MIN_PT = 0.8f;
    public static final float PEN_MAX_PT = 11.0f;
    public static final double PEN_GAMMA = 1.70;

    public static final float PENCIL_MIN_PT = 1.0f;
    public static final float PENCIL_MAX_PT = 10.0f;
    public static final double PENCIL_GAMMA = 1.60;

    public static final float HL_MIN_PT = 6.0f;
    public static final float HL_MAX_PT = 34.0f;
    public static final double HL_GAMMA = 1.35;

    public static final float ERASER_MIN_PT = 4.0f;
    public static final float ERASER_MAX_PT = 40.0f;
    public static final double ERASER_GAMMA = 1.50;

    private ArcId capturedArc = ArcId.NONE;

    public ArcId getCapturedArc() {
        return capturedArc;
    }

    public boolean isCapturing() {
        return capturedArc != ArcId.NONE;
    }

    public void resetCapture() {
        capturedArc = ArcId.NONE;
    }

    /**
     * Evalúa si un toque inicial (x, y) cae dentro de la banda táctil de alguno de los 2 arcos.
     * Si acierta, captura el arco y devuelve su ArcId.
     */
    public ArcId tryBeginDrag(float x, float y, float cx, float cy, float density) {
        float dx = x - cx;
        float dy = y - cy;
        float rDp = (float) Math.hypot(dx, dy) / Math.max(0.5f, density);
        if (rDp < SLIDER_HIT_INNER_DP || rDp > SLIDER_HIT_OUTER_DP) {
            return ArcId.NONE;
        }

        double deg = Math.toDegrees(Math.atan2(dy, dx));
        double relTop = normalizeDeg180(deg - (-90.0));
        if (Math.abs(relTop) <= ARC_HALF_SPAN_DEG + HIT_ANGLE_PAD_DEG) {
            capturedArc = ArcId.WRITING_WIDTH;
            return capturedArc;
        }

        double relBot = normalizeDeg180(deg - 90.0);
        if (Math.abs(relBot) <= ARC_HALF_SPAN_DEG + HIT_ANGLE_PAD_DEG) {
            capturedArc = ArcId.ERASER_SIZE;
            return capturedArc;
        }
        return ArcId.NONE;
    }

    /**
     * Proyecta la posición actual del puntero sobre el arco capturado en [0.0 .. 1.0].
     * Devuelve Float.NaN si el puntero está demasiado cerca del centro (guardia de singularidad)
     * o si no hay arco capturado.
     */
    public float evaluateCapturedNormalized(float x, float y, float cx, float cy, float density) {
        if (capturedArc == ArcId.NONE) {
            return Float.NaN;
        }
        float dx = x - cx;
        float dy = y - cy;
        float rDp = (float) Math.hypot(dx, dy) / Math.max(0.5f, density);
        if (rDp < CENTER_DEAD_RADIUS_DP) {
            return Float.NaN;
        }
        double deg = Math.toDegrees(Math.atan2(dy, dx));
        return angleToNormalized(capturedArc, deg);
    }

    /** Proyección angular sin discontinuidad en los extremos del arco. */
    public static float angleToNormalized(ArcId arc, double deg) {
        if (arc == ArcId.WRITING_WIDTH) {
            // Corte de rama en +90° (lado opuesto al arco superior).
            double relTop = normalizeDeg180(deg - (-90.0));
            double clamped = Math.max(-ARC_HALF_SPAN_DEG, Math.min(ARC_HALF_SPAN_DEG, relTop));
            return (float) ((clamped + ARC_HALF_SPAN_DEG) / (2.0 * ARC_HALF_SPAN_DEG));
        } else if (arc == ArcId.ERASER_SIZE) {
            // Corte de rama en -90° (lado opuesto al arco inferior); izquierda (+145°) = 0.0, derecha (+35°) = 1.0.
            double relBot = normalizeDeg180(deg - 90.0);
            double clamped = Math.max(-ARC_HALF_SPAN_DEG, Math.min(ARC_HALF_SPAN_DEG, relBot));
            return (float) ((ARC_HALF_SPAN_DEG - clamped) / (2.0 * ARC_HALF_SPAN_DEG));
        }
        return 0f;
    }

    /** Convierte un valor normalizado u ∈ [0..1] en el ángulo exacto (grados Canvas) para dibujar el pulgar. */
    public static float normalizedToAngleDeg(ArcId arc, float u) {
        float c = clamp01(u);
        if (arc == ArcId.WRITING_WIDTH) {
            return TOP_START_DEG + TOP_SWEEP_DEG * c;
        }
        return BOT_LEFT_DEG - (BOT_LEFT_DEG - BOT_RIGHT_DEG) * c;
    }

    /** Mapea u ∈ [0..1] a ancho/radio real en pt usando curva perceptual no lineal. */
    public static float normalizedToWidthPt(Enums.ToolType tool, float u) {
        float c = clamp01(u);
        if (tool == Enums.ToolType.HIGHLIGHTER) {
            return HL_MIN_PT + (HL_MAX_PT - HL_MIN_PT) * (float) Math.pow(c, HL_GAMMA);
        } else if (tool == Enums.ToolType.PENCIL) {
            return PENCIL_MIN_PT + (PENCIL_MAX_PT - PENCIL_MIN_PT) * (float) Math.pow(c, PENCIL_GAMMA);
        } else if (tool != null && tool.isEraserTool()) {
            return ERASER_MIN_PT + (ERASER_MAX_PT - ERASER_MIN_PT) * (float) Math.pow(c, ERASER_GAMMA);
        }
        return PEN_MIN_PT + (PEN_MAX_PT - PEN_MIN_PT) * (float) Math.pow(c, PEN_GAMMA);
    }

    /** Inversa exacta de normalizedToWidthPt para posicionar el indicador del arco al abrir SAO. */
    public static float widthPtToNormalized(Enums.ToolType tool, float widthPt) {
        float min, max;
        double gamma;
        if (tool == Enums.ToolType.HIGHLIGHTER) {
            min = HL_MIN_PT;
            max = HL_MAX_PT;
            gamma = HL_GAMMA;
        } else if (tool == Enums.ToolType.PENCIL) {
            min = PENCIL_MIN_PT;
            max = PENCIL_MAX_PT;
            gamma = PENCIL_GAMMA;
        } else if (tool != null && tool.isEraserTool()) {
            min = ERASER_MIN_PT;
            max = ERASER_MAX_PT;
            gamma = ERASER_GAMMA;
        } else {
            min = PEN_MIN_PT;
            max = PEN_MAX_PT;
            gamma = PEN_GAMMA;
        }
        float frac = clamp01((widthPt - min) / Math.max(1e-4f, max - min));
        return (float) Math.pow(frac, 1.0 / gamma);
    }

    /** Normaliza cualquier ángulo en grados al rango (-180, +180]. */
    public static double normalizeDeg180(double deg) {
        double a = deg % 360.0;
        if (a <= -180.0) a += 360.0;
        if (a > 180.0) a -= 360.0;
        return a;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) return 0f;
        return Math.max(0f, Math.min(1f, v));
    }
}
