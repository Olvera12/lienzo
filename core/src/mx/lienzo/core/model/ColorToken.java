package mx.lienzo.core.model;

import java.util.Objects;

/**
 * Token cromático independiente del tema para garantizar legibilidad al alternar
 * entre fondo Oscuro Carbón, Papel Cálido y Claro (así como exportación imprimible).
 */
public final class ColorToken {

    // Paleta fija sobria (cero azul genérico de IA ni neones saturados).
    public static final int INK_DARK_GRAPHITE = 0xFF1A1A1A;
    public static final int INK_LIGHT_CHALK = 0xFFECEAE4;
    public static final int ACCENT_TERRACOTTA = 0xFFC8553D;
    public static final int ACCENT_MOSS = 0xFF2E6F4E;
    public static final int ACCENT_AMBER = 0xFFC98A2E;
    public static final int ACCENT_SLATE_INDIGO = 0xFF3B5B78;
    public static final int ACCENT_PLUM = 0xFF7A3E48;
    public static final int ACCENT_CLAY_ROSE = 0xFFB86B5E;
    public static final int ACCENT_OLIVE = 0xFF6B7B3A;
    public static final int ACCENT_ASH = 0xFF78736A;

    // Paleta cálida optimizada para resaltador legible sobre carbón oscuro y papel claro.
    public static final int HL_GOLD = 0xFFE6B84C;
    public static final int HL_TERRACOTTA = 0xFFD9725B;
    public static final int HL_SAGE = 0xFF5FA37D;
    public static final int HL_SLATE = 0xFF6A93B5;
    public static final int HL_LAVENDER = 0xFFA67FA8;

    /** Paleta curada de 8 tintas para el selector de Pluma del menú radial SAO. */
    public static final ColorToken[] PEN_PALETTE = new ColorToken[] {
        adaptivePrimary(),
        literal(ACCENT_TERRACOTTA),
        literal(ACCENT_MOSS),
        literal(ACCENT_AMBER),
        literal(ACCENT_SLATE_INDIGO),
        literal(ACCENT_PLUM),
        literal(ACCENT_OLIVE),
        literal(ACCENT_ASH)
    };

    /** Paleta curada de 5 tonos para el selector de Resaltador. */
    public static final ColorToken[] HIGHLIGHTER_PALETTE = new ColorToken[] {
        literal(HL_GOLD),
        literal(HL_TERRACOTTA),
        literal(HL_SAGE),
        literal(HL_SLATE),
        literal(HL_LAVENDER)
    };

    public final Enums.ColorMode mode;
    public final int literalArgb;

    public ColorToken(Enums.ColorMode mode, int literalArgb) {
        this.mode = Objects.requireNonNull(mode, "mode");
        this.literalArgb = literalArgb;
    }

    public static ColorToken adaptivePrimary() {
        return new ColorToken(Enums.ColorMode.ADAPTIVE_PRIMARY, INK_LIGHT_CHALK);
    }

    public static ColorToken literal(int argb) {
        return new ColorToken(Enums.ColorMode.LITERAL_ARGB, argb);
    }

    /**
     * Resuelve el color ARGB efectivo para renderizado en pantalla o exportación.
     * Si forcePrintableLight es verdadero, la tinta adaptativa siempre se proyecta
     * a grafito oscuro y los colores excesivamente claros se oscurecen para impresión.
     */
    public int resolveArgb(Enums.ThemeId theme, boolean forcePrintableLight) {
        if (mode == Enums.ColorMode.ADAPTIVE_PRIMARY) {
            if (forcePrintableLight) {
                return INK_DARK_GRAPHITE;
            }
            return (theme != null && theme.isDark()) ? INK_LIGHT_CHALK : INK_DARK_GRAPHITE;
        }
        if (forcePrintableLight) {
            int r = (literalArgb >>> 16) & 0xFF;
            int g = (literalArgb >>> 8) & 0xFF;
            int b = literalArgb & 0xFF;
            // Si un trazo literal casi blanco se imprime en papel claro, se ajusta para no perderse.
            int luma = (299 * r + 587 * g + 114 * b) / 1000;
            if (luma > 225) {
                return INK_DARK_GRAPHITE;
            }
        }
        return literalArgb;
    }

    /**
     * Aplica una opacidad normalizada [0..1] sobre el color ARGB resuelto.
     */
    public int resolveWithOpacity(Enums.ThemeId theme, boolean forcePrintableLight, float opacity) {
        int base = resolveArgb(theme, forcePrintableLight);
        float clamped = Math.max(0.05f, Math.min(1.0f, opacity));
        int baseAlpha = (base >>> 24) & 0xFF;
        int alpha = Math.round(baseAlpha * clamped);
        return (alpha << 24) | (base & 0x00FFFFFF);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ColorToken)) return false;
        ColorToken that = (ColorToken) o;
        if (mode != that.mode) return false;
        return mode == Enums.ColorMode.ADAPTIVE_PRIMARY || literalArgb == that.literalArgb;
    }

    @Override
    public int hashCode() {
        return mode == Enums.ColorMode.ADAPTIVE_PRIMARY ? 31 : Objects.hash(mode, literalArgb);
    }
}
