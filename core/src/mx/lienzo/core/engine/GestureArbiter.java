package mx.lienzo.core.engine;

import java.util.HashSet;
import java.util.Set;

/**
 * Máquina de estados determinista de entrada, rechazo multicapa de palma,
 * política Finger-Lock y arbitraje entre toque rápido de 2 dedos (menú SAO) vs. pan/zoom.
 * Opera en Java puro (sin android.*) para permitir verificación exhaustiva en CoreTestRunner.
 */
public final class GestureArbiter {

    public enum State {
        IDLE,
        ONE_FINGER_CANDIDATE,
        ONE_FINGER_DRAWING,
        STYLUS_DRAWING,
        TWO_FINGER_ARMED,
        PAN_ZOOM,
        SAO_OPEN
    }

    public enum PointerKind {
        FINGER,
        STYLUS,
        ERASER_TIP
    }

    public enum ActionKind {
        DOWN,
        POINTER_DOWN,
        MOVE,
        POINTER_UP,
        UP,
        CANCEL,
        HOVER_ENTER,
        HOVER_MOVE,
        HOVER_EXIT
    }

    /** Muestra normalizada de un puntero (coordenadas en píxeles de vista + métricas físicas). */
    public static final class PointerData {
        public final int id;
        public final float x;
        public final float y;
        public final float pressure;
        public final float touchMajorMm;
        public final PointerKind kind;

        public PointerData(int id, float x, float y, float pressure, float touchMajorMm, PointerKind kind) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.pressure = pressure;
            this.touchMajorMm = touchMajorMm;
            this.kind = kind;
        }
    }

    /** Evento agnóstico despachado por la capa Android hacia el árbitro. */
    public static final class InputSample {
        public final ActionKind action;
        public final int actionPointerId;
        public final long timeMs;
        public final boolean canceledFlag;
        public final PointerData[] pointers;

        public InputSample(ActionKind action, int actionPointerId, long timeMs,
                           boolean canceledFlag, PointerData[] pointers) {
            this.action = action;
            this.actionPointerId = actionPointerId;
            this.timeMs = timeMs;
            this.canceledFlag = canceledFlag;
            this.pointers = pointers;
        }
    }

    /** Acciones semánticas emitidas por el árbitro hacia el lienzo. */
    public interface Listener {
        boolean isPointInsideSao(float x, float y);
        void onOpenSao(float centerX, float centerY);
        void onCloseSao();
        void onStrokeBegin(float x, float y, float pressure, long timeMs, boolean forceEraserTip);
        void onStrokeMove(float x, float y, float pressure, long timeMs);
        void onStrokeEnd();
        void onStrokeCancel();
        void onPanZoomBegin();
        void onPanZoomDelta(float dx, float dy, float scaleFactor, float focusX, float focusY);
        void onPanZoomRollback();
        void onPalmRejected(String reason);
    }

    // Constantes físicas calibradas para tablet 11.1" ~340 PPI.
    public static final long PALM_COOLDOWN_MS = 350L;
    public static final long ROLLBACK_WINDOW_MS = 120L;
    public static final long TWO_FINGER_TAP_MAX_MS = 220L;
    public static final float TWO_FINGER_MOVE_SLOP_DP = 14.0f;
    public static final float PALM_TOUCH_MAJOR_MM = 20.0f;
    public static final long ONE_FINGER_DRAW_DELAY_MS = 65L;

    private final Listener listener;
    private float density = 2.0f;
    private boolean fingerLockEnabled = true;
    private boolean twoFingerSaoEnabled = true;

    private State state = State.IDLE;
    private boolean stylusHovering = false;
    private long lastStylusActiveMs = -10_000L;
    private int activeStylusPointerId = -1;
    private final Set<Integer> suppressedPointerIds = new HashSet<>();

    // Seguimiento pasivo del dedo 1 para permitir pan/zoom inmediato con 2 dedos incluso en Finger-Lock.
    private int finger1Id = -1;
    private float finger1StartX, finger1StartY;
    private float finger1LastX, finger1LastY;
    private long finger1DownMs = 0L;

    // Estado de gesto de 2 dedos (SAO vs. Pan/Zoom).
    private int finger2Id = -1;
    private float twoStartFocusX, twoStartFocusY, twoStartSpan;
    private float twoPrevFocusX, twoPrevFocusY, twoPrevSpan;
    private long twoArmedMs = 0L;
    private long panZoomStartMs = 0L;
    private boolean twoTapTainted = false;

    public GestureArbiter(Listener listener) {
        this.listener = listener;
    }

    public void setDensity(float density) {
        this.density = (density > 0.5f && density < 6.0f) ? density : 2.0f;
    }

    public void setFingerLockEnabled(boolean enabled) {
        this.fingerLockEnabled = enabled;
    }

    public boolean isFingerLockEnabled() {
        return fingerLockEnabled;
    }

    public void setTwoFingerSaoEnabled(boolean enabled) {
        this.twoFingerSaoEnabled = enabled;
    }

    public boolean isTwoFingerSaoEnabled() {
        return twoFingerSaoEnabled;
    }

    public State getState() {
        return state;
    }

    /** Fuerza apertura externa del menú SAO (por ejemplo al tocar la píldora flotante). */
    public void openSaoExternally(float x, float y) {
        if (state == State.STYLUS_DRAWING || state == State.ONE_FINGER_DRAWING) {
            listener.onStrokeEnd();
        }
        activeStylusPointerId = -1;
        state = State.SAO_OPEN;
        listener.onOpenSao(x, y);
    }

    /**
     * Cancela el trazo o borrado provisional sin sellarlo y abre el menú SAO (M3b Cero-Raya).
     * Garantiza que mantener la punta quieta nunca deje rayas ni contamine el historial Undo.
     */
    public void cancelAndOpenSaoExternally(float x, float y) {
        if (state == State.STYLUS_DRAWING || state == State.ONE_FINGER_DRAWING) {
            listener.onStrokeCancel();
        }
        activeStylusPointerId = -1;
        state = State.SAO_OPEN;
        listener.onOpenSao(x, y);
    }

    /** Cierra el menú SAO desde botón Atrás o selección interna. */
    public void closeSaoExternally() {
        if (state == State.SAO_OPEN) {
            state = State.IDLE;
            listener.onCloseSao();
        }
    }

    /** Procesa eventos de proximidad (hover) del lápiz. */
    public void onHover(ActionKind hoverAction, long timeMs) {
        if (hoverAction == ActionKind.HOVER_ENTER || hoverAction == ActionKind.HOVER_MOVE) {
            stylusHovering = true;
            lastStylusActiveMs = timeMs;
        } else if (hoverAction == ActionKind.HOVER_EXIT) {
            stylusHovering = false;
            lastStylusActiveMs = timeMs;
        }
    }

    /** Procesa un evento táctil/lápiz normalizado a través de la FSM determinista. */
    public void onInput(InputSample sample) {
        if (sample == null) return;
        long now = sample.timeMs;

        // 1. Si llega CANCEL global del sistema, limpiar estado y suprimir trazos incompletos.
        if (sample.action == ActionKind.CANCEL) {
            abortActiveGesture();
            suppressedPointerIds.clear();
            finger1Id = -1;
            finger2Id = -1;
            return;
        }

        // 2. Prioridad absoluta del lápiz (STYLUS o ERASER_TIP).
        PointerData stylus = findStylusPointer(sample);
        if (stylus != null) {
            handleStylusEvent(sample, stylus, now);
            return;
        }

        // 3. Limpiar punteros de palma ya levantados; rechazar punteros suprimidos o con área de palma.
        PointerData actionPtr = findPointerById(sample, sample.actionPointerId);
        if (actionPtr != null && (sample.action == ActionKind.DOWN || sample.action == ActionKind.POINTER_DOWN)) {
            if (actionPtr.touchMajorMm > PALM_TOUCH_MAJOR_MM) {
                suppressedPointerIds.add(actionPtr.id);
                listener.onPalmRejected("touchMajorMm=" + actionPtr.touchMajorMm);
                return;
            }
        }

        if (sample.canceledFlag && (sample.action == ActionKind.POINTER_UP || sample.action == ActionKind.UP)) {
            twoTapTainted = true;
            if (actionPtr != null) {
                suppressedPointerIds.remove(actionPtr.id);
            }
            listener.onPalmRejected("FLAG_CANCELED");
            if (state == State.ONE_FINGER_DRAWING) {
                listener.onStrokeCancel();
                state = State.IDLE;
            } else if (state == State.TWO_FINGER_ARMED) {
                state = State.IDLE;
            }
            if (sample.action == ActionKind.UP) {
                finger1Id = -1;
                finger2Id = -1;
                suppressedPointerIds.clear();
            }
            return;
        }

        // Si el lápiz está activamente dibujando, ignorar dedos residuales.
        if (state == State.STYLUS_DRAWING) {
            if (actionPtr != null && (sample.action == ActionKind.DOWN || sample.action == ActionKind.POINTER_DOWN)) {
                suppressedPointerIds.add(actionPtr.id);
            }
            return;
        }

        handleFingerEvent(sample, now);
    }

    private void handleStylusEvent(InputSample sample, PointerData stylus, long now) {
        lastStylusActiveMs = now;
        switch (sample.action) {
            case DOWN:
            case POINTER_DOWN:
                // Suprimir cualquier dedo/palma que acompañe al lápiz para impedir marcas o arrastres.
                for (PointerData p : sample.pointers) {
                    if (p.kind == PointerKind.FINGER) {
                        suppressedPointerIds.add(p.id);
                    }
                }
                // Si el lápiz ya está dibujando y entra otro puntero (palma apoyándose), NO reiniciar el trazo.
                if (state == State.STYLUS_DRAWING && sample.actionPointerId != activeStylusPointerId) {
                    suppressedPointerIds.add(sample.actionPointerId);
                    return;
                }
                if (state == State.PAN_ZOOM && (now - panZoomStartMs) <= ROLLBACK_WINDOW_MS) {
                    listener.onPanZoomRollback();
                } else if (state == State.ONE_FINGER_DRAWING) {
                    listener.onStrokeCancel();
                }

                // Descarte productivo del menú SAO: si el lápiz toca fuera del anillo, cierra y dibuja al instante.
                if (state == State.SAO_OPEN) {
                    if (listener.isPointInsideSao(stylus.x, stylus.y)) {
                        return; // La propia superposición SAO maneja el toque interior.
                    }
                    listener.onCloseSao();
                }

                activeStylusPointerId = stylus.id;
                state = State.STYLUS_DRAWING;
                listener.onStrokeBegin(stylus.x, stylus.y, stylus.pressure, now,
                        stylus.kind == PointerKind.ERASER_TIP);
                break;

            case MOVE:
                if (state == State.STYLUS_DRAWING && stylus.id == activeStylusPointerId) {
                    listener.onStrokeMove(stylus.x, stylus.y, stylus.pressure, now);
                }
                break;

            case POINTER_UP:
            case UP:
                if (sample.action == ActionKind.POINTER_UP && sample.actionPointerId != activeStylusPointerId) {
                    // Se levantó una palma/dedo auxiliar mientras el lápiz sigue dibujando: limpiar su supresión.
                    suppressedPointerIds.remove(sample.actionPointerId);
                    return;
                }
                if (state == State.STYLUS_DRAWING && sample.actionPointerId == activeStylusPointerId) {
                    listener.onStrokeEnd();
                    activeStylusPointerId = -1;
                    state = State.IDLE;
                }
                if (sample.action == ActionKind.UP) {
                    suppressedPointerIds.clear();
                    finger1Id = -1;
                    finger2Id = -1;
                }
                break;

            default:
                break;
        }
    }

    private void handleFingerEvent(InputSample sample, long now) {
        // Recolectar dedos válidos (no marcados como palma suprimida).
        PointerData f1 = null;
        PointerData f2 = null;
        int validCount = 0;
        for (PointerData p : sample.pointers) {
            if (p.kind == PointerKind.FINGER && !suppressedPointerIds.contains(p.id)) {
                if (validCount == 0) f1 = p;
                else if (validCount == 1) f2 = p;
                validCount++;
            }
        }

        if (sample.action == ActionKind.POINTER_UP || sample.action == ActionKind.UP) {
            suppressedPointerIds.remove(sample.actionPointerId);
        }

        // Si el menú SAO está abierto y llega toque de dedo fuera del anillo, cerrarlo sin dibujar.
        if (state == State.SAO_OPEN) {
            if (sample.action == ActionKind.DOWN && f1 != null && !listener.isPointInsideSao(f1.x, f1.y)) {
                state = State.IDLE;
                listener.onCloseSao();
            }
            return;
        }

        // Durante hover activo del lápiz, ignorar inicios táctiles de 1 dedo (palma apoyándose antes de escribir).
        boolean withinPalmGuard = stylusHovering || (now - lastStylusActiveMs) < PALM_COOLDOWN_MS;
        float slopPx = TWO_FINGER_MOVE_SLOP_DP * density;

        switch (sample.action) {
            case DOWN:
                if (f1 == null) return;
                finger1Id = f1.id;
                finger1StartX = f1.x;
                finger1StartY = f1.y;
                finger1LastX = f1.x;
                finger1LastY = f1.y;
                finger1DownMs = now;
                finger2Id = -1;
                twoTapTainted = false;
                // Siempre rastreamos pasivamente el dedo 1 para que un 2.º dedo promueva a pan/zoom inmediato.
                state = State.ONE_FINGER_CANDIDATE;
                break;

            case POINTER_DOWN:
                if (validCount == 2 && f1 != null && f2 != null) {
                    // Si había dibujo tentativo con 1 dedo, abortarlo limpiamente sin manchar.
                    if (state == State.ONE_FINGER_DRAWING) {
                        listener.onStrokeCancel();
                    }
                    // Si el lápiz está en hover muy cerca, rechazar posible palma de 2 puntos.
                    if (stylusHovering) {
                        suppressedPointerIds.add(f1.id);
                        suppressedPointerIds.add(f2.id);
                        listener.onPalmRejected("stylusHovering");
                        state = State.IDLE;
                        return;
                    }
                    finger1Id = f1.id;
                    finger2Id = f2.id;
                    twoStartFocusX = (f1.x + f2.x) * 0.5f;
                    twoStartFocusY = (f1.y + f2.y) * 0.5f;
                    twoStartSpan = (float) Math.hypot(f2.x - f1.x, f2.y - f1.y);
                    twoPrevFocusX = twoStartFocusX;
                    twoPrevFocusY = twoStartFocusY;
                    twoPrevSpan = Math.max(1.0f, twoStartSpan);
                    twoArmedMs = now;
                    twoTapTainted = false;
                    state = State.TWO_FINGER_ARMED;
                } else if (validCount >= 3) {
                    twoTapTainted = true;
                }
                break;

            case MOVE:
                if (state == State.ONE_FINGER_CANDIDATE && f1 != null && f1.id == finger1Id) {
                    finger1LastX = f1.x;
                    finger1LastY = f1.y;
                    // Solo permite dibujar con 1 dedo si Finger-Lock está desactivado y fuera de guarda de palma.
                    if (!fingerLockEnabled && !withinPalmGuard) {
                        float moved = (float) Math.hypot(f1.x - finger1StartX, f1.y - finger1StartY);
                        if ((now - finger1DownMs) >= ONE_FINGER_DRAW_DELAY_MS || moved >= slopPx * 0.75f) {
                            state = State.ONE_FINGER_DRAWING;
                            listener.onStrokeBegin(finger1StartX, finger1StartY, 0.55f, finger1DownMs, false);
                            listener.onStrokeMove(f1.x, f1.y, 0.55f, now);
                        }
                    }
                } else if (state == State.ONE_FINGER_DRAWING && f1 != null && f1.id == finger1Id) {
                    listener.onStrokeMove(f1.x, f1.y, 0.55f, now);
                } else if ((state == State.TWO_FINGER_ARMED || state == State.PAN_ZOOM) && f1 != null && f2 != null) {
                    float curFocusX = (f1.x + f2.x) * 0.5f;
                    float curFocusY = (f1.y + f2.y) * 0.5f;
                    float curSpan = Math.max(1.0f, (float) Math.hypot(f2.x - f1.x, f2.y - f1.y));

                    if (state == State.TWO_FINGER_ARMED) {
                        float focusMove = (float) Math.hypot(curFocusX - twoStartFocusX, curFocusY - twoStartFocusY);
                        float spanDelta = Math.abs(curSpan - twoStartSpan);
                        if (focusMove >= slopPx || spanDelta >= slopPx || !twoFingerSaoEnabled) {
                            state = State.PAN_ZOOM;
                            panZoomStartMs = now;
                            twoTapTainted = true;
                            listener.onPanZoomBegin();
                            // Aplicamos el delta acumulado para arranque inmediato sin salto.
                            float scale = curSpan / Math.max(1.0f, twoPrevSpan);
                            listener.onPanZoomDelta(curFocusX - twoPrevFocusX, curFocusY - twoPrevFocusY,
                                    scale, curFocusX, curFocusY);
                        }
                    } else {
                        float scale = curSpan / Math.max(1.0f, twoPrevSpan);
                        listener.onPanZoomDelta(curFocusX - twoPrevFocusX, curFocusY - twoPrevFocusY,
                                scale, curFocusX, curFocusY);
                    }
                    twoPrevFocusX = curFocusX;
                    twoPrevFocusY = curFocusY;
                    twoPrevSpan = curSpan;
                }
                break;

            case POINTER_UP:
                if (state == State.TWO_FINGER_ARMED) {
                    long elapsed = now - twoArmedMs;
                    if (twoFingerSaoEnabled && !twoTapTainted && elapsed <= TWO_FINGER_TAP_MAX_MS) {
                        state = State.SAO_OPEN;
                        listener.onOpenSao(twoStartFocusX, twoStartFocusY);
                    } else {
                        state = State.IDLE;
                    }
                } else if (state == State.PAN_ZOOM && validCount <= 2) {
                    // Al levantar uno de los 2 dedos, concluye el pan/zoom de forma limpia.
                    state = State.IDLE;
                }
                break;

            case UP:
                if (state == State.ONE_FINGER_DRAWING) {
                    listener.onStrokeEnd();
                    state = State.IDLE;
                } else if (state == State.ONE_FINGER_CANDIDATE) {
                    // Punto rápido con 1 dedo solo si Finger-Lock está desactivado y fuera de guarda de palma.
                    if (!fingerLockEnabled && !withinPalmGuard) {
                        listener.onStrokeBegin(finger1StartX, finger1StartY, 0.55f, finger1DownMs, false);
                        listener.onStrokeEnd();
                    }
                    state = State.IDLE;
                } else if (state != State.SAO_OPEN) {
                    state = State.IDLE;
                }
                finger1Id = -1;
                finger2Id = -1;
                suppressedPointerIds.clear();
                break;

            default:
                break;
        }
    }

    private void abortActiveGesture() {
        if (state == State.STYLUS_DRAWING || state == State.ONE_FINGER_DRAWING) {
            listener.onStrokeCancel();
        }
        if (state != State.SAO_OPEN) {
            state = State.IDLE;
        }
        activeStylusPointerId = -1;
    }

    private static PointerData findStylusPointer(InputSample sample) {
        // Primero verificar el puntero protagonista del evento; luego cualquier lápiz activo.
        for (PointerData p : sample.pointers) {
            if (p.id == sample.actionPointerId && (p.kind == PointerKind.STYLUS || p.kind == PointerKind.ERASER_TIP)) {
                return p;
            }
        }
        for (PointerData p : sample.pointers) {
            if (p.kind == PointerKind.STYLUS || p.kind == PointerKind.ERASER_TIP) {
                return p;
            }
        }
        return null;
    }

    private static PointerData findPointerById(InputSample sample, int id) {
        for (PointerData p : sample.pointers) {
            if (p.id == id) return p;
        }
        return null;
    }
}
