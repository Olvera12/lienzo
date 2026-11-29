package mx.lienzo.app.input;

import android.content.Context;
import android.content.SharedPreferences;

import mx.lienzo.core.model.ColorToken;
import mx.lienzo.core.model.Enums;

import java.util.ArrayList;
import java.util.List;

/**
 * Perfil local del dispositivo y preferencias de herramienta en SharedPreferences.
 * Vive separado del formato .lienzo para que la calibración del hardware Lenovo
 * y los colores recientes del usuario persistan entre todas las páginas y libretas.
 */
public final class HardwareProfile {

    private static final String PREFS_NAME = "lienzo_hardware_profile";
    private static final String KEY_HAS_CUSTOM_BINDING = "pen_has_custom";
    private static final String KEY_CHANNEL = "pen_channel";
    private static final String KEY_KEYCODE = "pen_keycode";
    private static final String KEY_SCANCODE = "pen_scancode";
    private static final String KEY_BUTTON_MASK = "pen_button_mask";
    private static final String KEY_FINGER_LOCK = "finger_lock_enabled";
    private static final String KEY_TWO_FINGER_SAO = "two_finger_sao_enabled";
    private static final String KEY_PEN_HOLD_SAO = "pen_hold_sao_enabled";
    private static final String KEY_PILL_ANCHOR = "hud_pill_anchor";
    private static final String KEY_PEN_WIDTH = "tool_pen_width_pt";
    private static final String KEY_PENCIL_WIDTH = "tool_pencil_width_pt";
    private static final String KEY_HL_WIDTH = "tool_hl_width_pt";
    private static final String KEY_HL_OPACITY = "tool_hl_opacity";
    private static final String KEY_ERASER_RADIUS = "tool_eraser_radius_pt";
    private static final String KEY_ERASER_PRECISION = "tool_eraser_precision_mode";
    private static final String KEY_SMART_SHAPES = "smart_shapes_enabled";
    private static final String KEY_TEXT_FONT_SIZE = "text_font_size_pt";
    private static final String KEY_ONBOARDING_SEEN = "onboarding_v12_seen";
    private static final String KEY_LANG_OVERRIDE = "lang_override_code";
    private static final String KEY_RECENT_COLORS = "recent_colors_csv";
    private static final String KEY_SAVED_COLORS = "saved_custom_colors_csv";

    public static final int MAX_RECENT_COLORS = 6;
    public static final int MAX_SAVED_COLORS = 12;

    // 5 posiciones permitidas para la píldora: incrustada arriba en el menú o en las 4 esquinas.
    public static final int PILL_TOP_DOCKED = 0;
    public static final int PILL_TOP_LEFT = 1;
    public static final int PILL_TOP_RIGHT = 2;
    public static final int PILL_BOTTOM_LEFT = 3;
    public static final int PILL_BOTTOM_RIGHT = 4;

    // Canales de captura posibles para el doble toque de la Lenovo Tab Pen Pro.
    public static final String CHANNEL_NONE = "NONE";
    public static final String CHANNEL_KEY = "KEY_EVENT";
    public static final String CHANNEL_MOTION_BUTTON = "MOTION_BUTTON";

    private final SharedPreferences prefs;
    private final ArrayList<ColorToken> recentColors = new ArrayList<>();

    public HardwareProfile(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        loadRecentColors();
    }

    // ---- Calibración de doble toque de la pluma ----

    public boolean hasCustomPenBinding() {
        return prefs.getBoolean(KEY_HAS_CUSTOM_BINDING, false);
    }

    public String getPenChannel() {
        return prefs.getString(KEY_CHANNEL, CHANNEL_NONE);
    }

    public int getPenKeyCode() {
        return prefs.getInt(KEY_KEYCODE, 0);
    }

    public int getPenScanCode() {
        return prefs.getInt(KEY_SCANCODE, 0);
    }

    public int getPenButtonMask() {
        return prefs.getInt(KEY_BUTTON_MASK, 0);
    }

    public void saveCustomPenBinding(String channel, int keyCode, int scanCode, int buttonMask) {
        prefs.edit()
                .putBoolean(KEY_HAS_CUSTOM_BINDING, true)
                .putString(KEY_CHANNEL, channel)
                .putInt(KEY_KEYCODE, keyCode)
                .putInt(KEY_SCANCODE, scanCode)
                .putInt(KEY_BUTTON_MASK, buttonMask)
                .apply();
    }

    public void resetPenBinding() {
        prefs.edit()
                .putBoolean(KEY_HAS_CUSTOM_BINDING, false)
                .putString(KEY_CHANNEL, CHANNEL_NONE)
                .putInt(KEY_KEYCODE, 0)
                .putInt(KEY_SCANCODE, 0)
                .putInt(KEY_BUTTON_MASK, 0)
                .apply();
    }

    public String describeBinding(String defaultLabel) {
        if (!hasCustomPenBinding()) {
            return defaultLabel;
        }
        String ch = getPenChannel();
        if (CHANNEL_KEY.equals(ch)) {
            return "KeyEvent (key=" + getPenKeyCode() + ", scan=" + getPenScanCode() + ")";
        }
        return "MotionButton (mask=0x" + Integer.toHexString(getPenButtonMask()) + ")";
    }

    // ---- Preferencias de ergonomía y herramientas ----

    public boolean isFingerLockEnabled() {
        return prefs.getBoolean(KEY_FINGER_LOCK, true);
    }

    public void setFingerLockEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_FINGER_LOCK, enabled).apply();
    }

    public boolean isTwoFingerSaoEnabled() {
        return prefs.getBoolean(KEY_TWO_FINGER_SAO, false);
    }

    public void setTwoFingerSaoEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_TWO_FINGER_SAO, enabled).apply();
    }

    public boolean isPenHoldSaoEnabled() {
        return prefs.getBoolean(KEY_PEN_HOLD_SAO, true);
    }

    public void setPenHoldSaoEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_PEN_HOLD_SAO, enabled).apply();
    }

    public int getPillAnchor() {
        int val = prefs.getInt(KEY_PILL_ANCHOR, PILL_TOP_RIGHT);
        return (val >= PILL_TOP_DOCKED && val <= PILL_BOTTOM_RIGHT) ? val : PILL_TOP_RIGHT;
    }

    public void setPillAnchor(int anchor) {
        int clamped = (anchor >= PILL_TOP_DOCKED && anchor <= PILL_BOTTOM_RIGHT) ? anchor : PILL_TOP_RIGHT;
        prefs.edit().putInt(KEY_PILL_ANCHOR, clamped).apply();
    }

    public float getPenWidthPt() {
        return prefs.getFloat(KEY_PEN_WIDTH, 2.4f);
    }

    public void setPenWidthPt(float widthPt) {
        prefs.edit().putFloat(KEY_PEN_WIDTH, widthPt).apply();
    }

    public float getPencilWidthPt() {
        return prefs.getFloat(KEY_PENCIL_WIDTH, 3.2f);
    }

    public void setPencilWidthPt(float widthPt) {
        prefs.edit().putFloat(KEY_PENCIL_WIDTH, widthPt).apply();
    }

    public boolean isSmartShapesPreferred() {
        return prefs.getBoolean(KEY_SMART_SHAPES, true);
    }

    public void setSmartShapesPreferred(boolean enabled) {
        prefs.edit().putBoolean(KEY_SMART_SHAPES, enabled).apply();
    }

    public float getTextFontSizePt() {
        return prefs.getFloat(KEY_TEXT_FONT_SIZE, 16.0f);
    }

    public void setTextFontSizePt(float sizePt) {
        prefs.edit().putFloat(KEY_TEXT_FONT_SIZE, Math.max(8f, Math.min(144f, sizePt))).apply();
    }

    public boolean isOnboardingSeen() {
        return prefs.getBoolean(KEY_ONBOARDING_SEEN, false);
    }

    public void setOnboardingSeen(boolean seen) {
        prefs.edit().putBoolean(KEY_ONBOARDING_SEEN, seen).apply();
    }

    /** Idioma manual ("es", "en") o "" para seguir automáticamente el idioma del sistema. */
    public String getLanguageOverride() {
        return prefs.getString(KEY_LANG_OVERRIDE, "");
    }

    public void setLanguageOverride(String code) {
        prefs.edit().putString(KEY_LANG_OVERRIDE, code == null ? "" : code).apply();
    }

    /** Lectura segura desde attachBaseContext (antes de que getApplicationContext() esté listo). */
    public static String readLanguageOverrideSafe(Context baseContext) {
        if (baseContext == null) return "";
        return baseContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LANG_OVERRIDE, "");
    }

    public float getHighlighterWidthPt() {
        return prefs.getFloat(KEY_HL_WIDTH, 13.0f);
    }

    public void setHighlighterWidthPt(float widthPt) {
        prefs.edit().putFloat(KEY_HL_WIDTH, widthPt).apply();
    }

    public float getHighlighterOpacity() {
        return prefs.getFloat(KEY_HL_OPACITY, 0.36f);
    }

    public void setHighlighterOpacity(float opacity) {
        prefs.edit().putFloat(KEY_HL_OPACITY, Math.max(0.15f, Math.min(0.65f, opacity))).apply();
    }

    public float getEraserRadiusPt() {
        return prefs.getFloat(KEY_ERASER_RADIUS, 11.0f);
    }

    public void setEraserRadiusPt(float radiusPt) {
        prefs.edit().putFloat(KEY_ERASER_RADIUS, radiusPt).apply();
    }

    /** Borrador de precisión (corte por donde pasa) activo por defecto en v1.1-A. */
    public boolean isPrecisionEraserMode() {
        return prefs.getBoolean(KEY_ERASER_PRECISION, true);
    }

    public void setPrecisionEraserMode(boolean precision) {
        prefs.edit().putBoolean(KEY_ERASER_PRECISION, precision).apply();
    }

    // ---- Últimos 4–6 colores guardados (globales entre páginas y sesiones) ----

    public List<ColorToken> getRecentColors() {
        return new ArrayList<>(recentColors);
    }

    /**
     * Inserta un color elegido al principio del historial manteniendo al menos 4 y hasta 6 ranuras únicas.
     */
    public void recordRecentColor(ColorToken token) {
        if (token == null) return;
        recentColors.remove(token);
        recentColors.add(0, token);
        while (recentColors.size() > MAX_RECENT_COLORS) {
            recentColors.remove(recentColors.size() - 1);
        }
        saveRecentColors();
    }

    private void loadRecentColors() {
        recentColors.clear();
        String raw = prefs.getString(KEY_RECENT_COLORS, null);
        if (raw != null && !raw.isEmpty()) {
            String[] parts = raw.split(",");
            for (String part : parts) {
                if ("ADAPTIVE".equals(part)) {
                    addUnique(ColorToken.adaptivePrimary());
                } else if (part.startsWith("LIT:")) {
                    try {
                        int argb = (int) Long.parseLong(part.substring(4), 16);
                        addUnique(ColorToken.literal(argb));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        // Garantizar siempre al menos 4 colores iniciales útiles listos desde el primer arranque.
        ColorToken[] defaults = new ColorToken[] {
            ColorToken.adaptivePrimary(),
            ColorToken.literal(ColorToken.ACCENT_TERRACOTTA),
            ColorToken.literal(ColorToken.ACCENT_MOSS),
            ColorToken.literal(ColorToken.ACCENT_AMBER),
            ColorToken.literal(ColorToken.ACCENT_SLATE_INDIGO)
        };
        for (ColorToken def : defaults) {
            if (recentColors.size() >= 5) break;
            addUnique(def);
        }
    }

    private void addUnique(ColorToken token) {
        if (!recentColors.contains(token) && recentColors.size() < MAX_RECENT_COLORS) {
            recentColors.add(token);
        }
    }

    private void saveRecentColors() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < recentColors.size(); i++) {
            if (i > 0) sb.append(',');
            ColorToken t = recentColors.get(i);
            if (t.mode == Enums.ColorMode.ADAPTIVE_PRIMARY) {
                sb.append("ADAPTIVE");
            } else {
                sb.append("LIT:").append(Integer.toHexString(t.literalArgb));
            }
        }
        prefs.edit().putString(KEY_RECENT_COLORS, sb.toString()).apply();
    }

    // ---- Colores personalizados guardados por el usuario (Fase 4) ----

    public List<Integer> getSavedColors() {
        List<Integer> out = new ArrayList<>();
        String raw = prefs.getString(KEY_SAVED_COLORS, null);
        if (raw == null || raw.isEmpty()) return out;
        for (String part : raw.split(",")) {
            if (part.isEmpty()) continue;
            try {
                int argb = (int) Long.parseLong(part.trim(), 16);
                out.add(argb | 0xFF000000);
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public void addSavedColor(int argb) {
        int opaque = argb | 0xFF000000;
        List<Integer> list = getSavedColors();
        list.remove(Integer.valueOf(opaque));
        list.add(0, opaque);
        while (list.size() > MAX_SAVED_COLORS) {
            list.remove(list.size() - 1);
        }
        saveCustomColors(list);
    }

    public void removeSavedColor(int argb) {
        int opaque = argb | 0xFF000000;
        List<Integer> list = getSavedColors();
        if (list.remove(Integer.valueOf(opaque))) {
            saveCustomColors(list);
        }
    }

    private void saveCustomColors(List<Integer> colors) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < colors.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(Integer.toHexString(colors.get(i)));
        }
        prefs.edit().putString(KEY_SAVED_COLORS, sb.toString()).apply();
    }
}
