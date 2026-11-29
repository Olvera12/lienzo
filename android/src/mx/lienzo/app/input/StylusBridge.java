package mx.lienzo.app.input;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Puente de hardware multi-canal para la Lenovo Tab Pen Pro (Android 14/15 / ZUI).
 *
 * Escucha simultáneamente:
 * 1) KeyEvent estándar Android 14+ (KEYCODE_STYLUS_BUTTON_PRIMARY/SECONDARY/TERTIARY/TAIL: 308..311)
 * 2) Keycodes propietarios de Lenovo BluetoothPenInputPolicy (600..604, algunos solo ACTION_UP)
 * 3) scanCode calibrado manualmente desde el Calibrador de 1 paso
 * 4) Flancos de MotionEvent.getButtonState() (BUTTON_STYLUS_PRIMARY / BUTTON_STYLUS_SECONDARY)
 *
 * Deduplica pares DOWN/UP por (keyCode, scanCode) para evitar dobles disparos cuando
 * un botón estándar se mantiene pulsado más allá de la ventana de debounce.
 */
public final class StylusBridge {

    public interface ToggleListener {
        void onToggleEraserIntent(String sourceTag);
    }

    public interface CalibrationListener {
        void onCapturedBinding(String summary);
        void onEventLogged(String line);
    }

    private static final int LENOVO_PEN_MIN_KEY = 600;
    private static final int LENOVO_PEN_MAX_KEY = 604;
    // Códigos OEM / Linux BTN_STYLUS utilizados por HUAWEI M-Pencil (3.ª gen NearLink) en HarmonyOS 4.x.
    private static final int HUAWEI_PEN_MIN_KEY = 700;
    private static final int HUAWEI_PEN_MAX_KEY = 715;
    private static final int LINUX_BTN_STYLUS = 331;
    private static final int LINUX_BTN_STYLUS2 = 332;
    // Ventana anti-rebote ampliada (Fase 2): absorbe ecos Bluetooth + MotionEvent de la Lenovo Tab Pen Pro.
    private static final long DEBOUNCE_MS = 420L;
    private static final long MID_STROKE_SUPPRESS_MS = 160L;
    private static final int MAX_LOG_LINES = 80;

    private final HardwareProfile profile;
    private final ToggleListener toggleListener;
    private final ArrayDeque<String> eventLog = new ArrayDeque<>(MAX_LOG_LINES);
    private final Set<Long> downHandledKeys = new HashSet<>();

    private CalibrationListener calibrationListener;
    private long lastToggleMs = 0L;
    private int lastMotionButtonState = 0;
    private boolean stylusActivelyDrawing = false;
    private long lastDrawingMoveMs = 0L;

    public StylusBridge(HardwareProfile profile, ToggleListener toggleListener) {
        this.profile = profile;
        this.toggleListener = toggleListener;
    }

    public void setCalibrationListener(CalibrationListener listener) {
        this.calibrationListener = listener;
    }

    public List<String> getRecentLogLines() {
        return new ArrayList<>(eventLog);
    }

    /**
     * Intercepta KeyEvent desde Activity.dispatchKeyEvent antes de que cualquier vista los consuma.
     */
    public boolean handleKeyEvent(KeyEvent event) {
        if (event == null) return false;
        int action = event.getAction();
        int keyCode = event.getKeyCode();
        int scanCode = event.getScanCode();
        if (event.getRepeatCount() > 0) return false;

        // Nunca capturar ni interferir con teclas físicas esenciales del sistema.
        if (isReservedSystemKey(keyCode)) {
            return false;
        }

        boolean looksLikeStylusKey = isStylusOrLenovoKey(keyCode, event);
        if (looksLikeStylusKey || calibrationListener != null) {
            logEvent("KEY " + (action == KeyEvent.ACTION_DOWN ? "DOWN" : "UP")
                    + " code=" + keyCode + " scan=" + scanCode
                    + " dev=" + safeDeviceName(event.getDevice()));
        }

        // Modo calibración activa: aprender automáticamente el primer evento no reservado.
        if (calibrationListener != null && (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP)) {
            profile.saveCustomPenBinding(HardwareProfile.CHANNEL_KEY, keyCode, scanCode, 0);
            String desc = profile.describeBinding("");
            CalibrationListener cb = calibrationListener;
            calibrationListener = null;
            cb.onCapturedBinding(desc);
            return true;
        }

        if (!matchesConfiguredKey(keyCode, scanCode, event)) {
            return false;
        }

        long pairId = (((long) keyCode) << 32) | (scanCode & 0xFFFFFFFFL);
        if (action == KeyEvent.ACTION_DOWN) {
            downHandledKeys.add(pairId);
            fireToggle("KeyDown:" + keyCode + "/" + scanCode);
            return true;
        } else if (action == KeyEvent.ACTION_UP) {
            // Si ya disparamos en ACTION_DOWN, ignorar este UP emparejado; si Lenovo solo emitió UP, disparar aquí.
            if (downHandledKeys.remove(pairId)) {
                return true;
            }
            fireToggle("KeyUpOnly:" + keyCode + "/" + scanCode);
            return true;
        }
        return false;
    }

    /** Informa si la punta del lápiz está trazando activamente en pantalla para filtrar roces accidentales. */
    public void setStylusActivelyDrawing(boolean drawing) {
        this.stylusActivelyDrawing = drawing;
        if (drawing) {
            this.lastDrawingMoveMs = SystemClock.uptimeMillis();
        }
    }

    /**
     * Observa cambios en MotionEvent.getButtonState() tanto en hover como en contacto táctil.
     * Nota: TOOL_TYPE_ERASER NO pasa por aquí; se gestiona como modo temporal en GestureArbiter.
     */
    public void observeMotionButtons(MotionEvent event) {
        if (event == null) return;
        int action = event.getActionMasked();
        int curState = event.getButtonState();
        int pressedEdge = curState & ~lastMotionButtonState;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                || action == MotionEvent.ACTION_HOVER_EXIT) {
            lastMotionButtonState = 0;
        } else {
            lastMotionButtonState = curState;
        }
        if (pressedEdge == 0) return;

        int stylusMask = MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_STYLUS_SECONDARY;
        int relevant = pressedEdge & stylusMask;
        if (relevant == 0) return;

        logEvent("MOTION_BTN mask=0x" + Integer.toHexString(relevant)
                + " action=" + MotionEvent.actionToString(action)
                + " drawing=" + stylusActivelyDrawing);

        if (calibrationListener != null) {
            profile.saveCustomPenBinding(HardwareProfile.CHANNEL_MOTION_BUTTON, 0, 0, relevant);
            String desc = profile.describeBinding("");
            CalibrationListener cb = calibrationListener;
            calibrationListener = null;
            cb.onCapturedBinding(desc);
            return;
        }

        // Suprimir flancos ruidosos de MotionEvent mientras la punta se desplaza escribiendo un trazo.
        long now = SystemClock.uptimeMillis();
        if (stylusActivelyDrawing || (now - lastDrawingMoveMs) < MID_STROKE_SUPPRESS_MS) {
            logEvent("MOTION_BTN_SUPPRESSED mid-stroke mask=0x" + Integer.toHexString(relevant));
            return;
        }

        if (profile.hasCustomPenBinding()) {
            if (HardwareProfile.CHANNEL_MOTION_BUTTON.equals(profile.getPenChannel())
                    && (relevant & profile.getPenButtonMask()) != 0) {
                fireToggle("MotionBtn:0x" + Integer.toHexString(relevant));
            }
        } else {
            fireToggle("MotionBtnAuto:0x" + Integer.toHexString(relevant));
        }
    }

    public void logPalmDiagnostic(String reason) {
        logEvent("PALM_REJECT " + reason);
    }

    private boolean matchesConfiguredKey(int keyCode, int scanCode, KeyEvent event) {
        if (profile.hasCustomPenBinding()) {
            if (!HardwareProfile.CHANNEL_KEY.equals(profile.getPenChannel())) {
                return false;
            }
            int expectedKey = profile.getPenKeyCode();
            int expectedScan = profile.getPenScanCode();
            if (expectedKey != KeyEvent.KEYCODE_UNKNOWN && keyCode == expectedKey) {
                return true;
            }
            return expectedScan != 0 && scanCode == expectedScan;
        }
        return isStylusOrLenovoKey(keyCode, event);
    }

    private static boolean isStylusOrLenovoKey(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_PRIMARY
                || keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_SECONDARY
                || keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_TERTIARY
                || keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_TAIL) {
            return true;
        }
        if (keyCode >= LENOVO_PEN_MIN_KEY && keyCode <= LENOVO_PEN_MAX_KEY) {
            return true;
        }
        if (keyCode >= HUAWEI_PEN_MIN_KEY && keyCode <= HUAWEI_PEN_MAX_KEY) {
            return true;
        }
        int scan = event.getScanCode();
        if (scan == LINUX_BTN_STYLUS || scan == LINUX_BTN_STYLUS2) {
            return true;
        }
        InputDevice dev = event.getDevice();
        if (dev != null && scan != 0) {
            int sources = dev.getSources();
            String devName = dev.getName() != null ? dev.getName().toLowerCase(java.util.Locale.ROOT) : "";
            boolean isStylusDev = (sources & InputDevice.SOURCE_STYLUS) == InputDevice.SOURCE_STYLUS
                    || (sources & InputDevice.SOURCE_BLUETOOTH_STYLUS) == InputDevice.SOURCE_BLUETOOTH_STYLUS
                    || devName.contains("pencil") || devName.contains("stylus") || devName.contains("nearlink");
            if (isStylusDev && (keyCode == KeyEvent.KEYCODE_UNKNOWN
                    || (keyCode >= KeyEvent.KEYCODE_F1 && keyCode <= KeyEvent.KEYCODE_F12))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReservedSystemKey(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_BACK
                || keyCode == KeyEvent.KEYCODE_HOME
                || keyCode == KeyEvent.KEYCODE_APP_SWITCH
                || keyCode == KeyEvent.KEYCODE_VOLUME_UP
                || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
                || keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
                || keyCode == KeyEvent.KEYCODE_POWER
                || keyCode == KeyEvent.KEYCODE_MENU;
    }

    private void fireToggle(String tag) {
        long now = SystemClock.uptimeMillis();
        long dt = now - lastToggleMs;
        if (dt < DEBOUNCE_MS) {
            logEvent("TOGGLE_SUPPRESSED debounce dt=" + dt + "ms src=" + tag);
            return;
        }
        lastToggleMs = now;
        logEvent("TOGGLE_ACCEPTED src=" + tag);
        if (toggleListener != null) {
            toggleListener.onToggleEraserIntent(tag);
        }
    }

    private void logEvent(String entry) {
        if (eventLog.size() >= MAX_LOG_LINES) {
            eventLog.removeFirst();
        }
        eventLog.addLast(entry);
        if (calibrationListener != null) {
            calibrationListener.onEventLogged(entry);
        }
    }

    private static String safeDeviceName(InputDevice dev) {
        return dev != null ? dev.getName() : "unknown";
    }
}
