package mx.lienzo.core.geometry;

/**
 * Controlador cinemático puro (Java 11) del radio dinámico del Borrador estilo Lenovo Notepad.
 *
 * Comportamiento calibrado:
 * - En borrado normal (lento o presión moderada), el radio permanece en 1.0× del tamaño base
 *   elegido en el arco del borrador, permitiendo correcciones quirúrgicas en letras y Kanji.
 * - Solo cuando el usuario frota muy rápido y con presión firme, el radio se expande suavemente
 *   hasta 3.6× del tamaño base (con límite superior amplio en coordenadas de mundo) para limpiar
 *   párrafos completos en un solo gesto, contrayéndose orgánicamente al frenar.
 */
public final class EraserDynamics {

    private static final double SPEED_DEADZONE_DP_S = 520.0;
    private static final double SPEED_FULL_DP_S = 1950.0;
    private static final double PRESS_DEADZONE = 0.42;
    private static final double PRESS_FULL = 0.90;

    private static final double MAX_MULTIPLIER = 3.6;
    private static final double WORLD_MIN_RADIUS_PT = 2.0;
    private static final double WORLD_MAX_RADIUS_PT = 128.0;

    private static final double ALPHA_SPEED = 0.24;
    private static final double ALPHA_PRESSURE = 0.28;
    private static final double ALPHA_ATTACK = 0.30;
    private static final double ALPHA_RELEASE = 0.14;

    private double smoothSpeedDpPerSec = 0.0;
    private double smoothPressure = 0.5;
    private double currentMultiplier = 1.0;
    private boolean initialized = false;

    /** Reinicia el estado cinemático al iniciar o terminar un trazo de borrado. */
    public void reset() {
        smoothSpeedDpPerSec = 0.0;
        smoothPressure = 0.5;
        currentMultiplier = 1.0;
        initialized = false;
    }

    /**
     * Actualiza la velocidad y presión suavizadas con una nueva muestra de pantalla (dp y ms)
     * y devuelve el multiplicador dinámico actual en [1.0 .. 3.6].
     */
    public double update(double distDp, long dtMs, double pressure) {
        double safeP = Double.isFinite(pressure) ? clamp01(pressure) : 0.5;
        if (!initialized) {
            initialized = true;
            smoothSpeedDpPerSec = 0.0;
            smoothPressure = safeP;
            currentMultiplier = 1.0;
            return currentMultiplier;
        }

        // Acotar dt a [2..80 ms] para impedir picos artificiales de velocidad en ráfagas 240 Hz.
        double dtSec = Math.max(0.002, Math.min(0.080, dtMs / 1000.0));
        double instSpeed = Math.max(0.0, distDp) / dtSec;
        smoothSpeedDpPerSec += ALPHA_SPEED * (instSpeed - smoothSpeedDpPerSec);
        smoothPressure += ALPHA_PRESSURE * (safeP - smoothPressure);

        double eVel = smoothstep(SPEED_DEADZONE_DP_S, SPEED_FULL_DP_S, smoothSpeedDpPerSec);
        double ePress = smoothstep(PRESS_DEADZONE, PRESS_FULL, smoothPressure);

        // Compuerta multiplicativa moderada: frotar rápido+ligero crece poco; rápido+firme llega a 3.6×.
        double boost = 0.20 * eVel + 0.80 * eVel * ePress;
        double targetMult = 1.0 + (MAX_MULTIPLIER - 1.0) * boost;

        double alpha = (targetMult >= currentMultiplier) ? ALPHA_ATTACK : ALPHA_RELEASE;
        currentMultiplier += alpha * (targetMult - currentMultiplier);
        if (currentMultiplier < 1.0) currentMultiplier = 1.0;
        if (currentMultiplier > MAX_MULTIPLIER) currentMultiplier = MAX_MULTIPLIER;
        return currentMultiplier;
    }

    /** Devuelve el multiplicador dinámico vigente [1.0 .. 3.6]. */
    public double getCurrentMultiplier() {
        return currentMultiplier;
    }

    /** Radio efectivo del borrador en unidades de pantalla (pt) para dibujar el anillo guía en vivo. */
    public double computeDisplayRadiusPt(double baseRadiusPt) {
        return Math.max(2.0, baseRadiusPt * currentMultiplier);
    }

    /** Radio efectivo del borrador en coordenadas de mundo (pt) invariante al zoom con tope amplio. */
    public double computeWorldRadiusPt(double baseRadiusPt, double zoom) {
        double safeZoom = Math.max(0.05, zoom);
        double worldR = (baseRadiusPt * currentMultiplier) / safeZoom;
        return Math.max(WORLD_MIN_RADIUS_PT, Math.min(WORLD_MAX_RADIUS_PT, worldR));
    }

    private static double smoothstep(double edge0, double edge1, double x) {
        double t = clamp01((x - edge0) / Math.max(1e-6, edge1 - edge0));
        return t * t * (3.0 - 2.0 * t);
    }

    private static double clamp01(double v) {
        if (!Double.isFinite(v)) return 0.0;
        return Math.max(0.0, Math.min(1.0, v));
    }
}
