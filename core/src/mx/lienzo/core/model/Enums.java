package mx.lienzo.core.model;

/**
 * Enumeraciones centrales del dominio de LienzoApp.
 * Se agrupan como enumeraciones anidadas públicas dentro de una clase final
 * para mantener el paquete limpio y portable sin dependencias de Android.
 */
public final class Enums {

    private Enums() {
        // Evita instanciación; esta clase solo actúa como contenedor de tipos.
    }

    /**
     * Modo de geometría espacial de una página.
     * En v1.0 todas las páginas usan lienzo infinito; FIXED_PAGE se reserva
     * en el formato binario/JSON para la importación de PDF en v2.
     */
    public enum PageGeometryMode {
        INFINITE_UNBOUNDED(0),
        FIXED_PAGE(1);

        public final int code;

        PageGeometryMode(int code) {
            this.code = code;
        }

        public static PageGeometryMode fromCode(int code) {
            for (PageGeometryMode mode : values()) {
                if (mode.code == code) {
                    return mode;
                }
            }
            return INFINITE_UNBOUNDED;
        }
    }

    /**
     * Patrones vectoriales escalables de fondo de página.
     */
    public enum TemplateType {
        BLANK(0),
        RULED(1),
        GRID(2),
        DOTS(3),
        KANJI_GRID(4);

        public final int code;

        TemplateType(int code) {
            this.code = code;
        }

        public static TemplateType fromCode(int code) {
            for (TemplateType type : values()) {
                if (type.code == code) {
                    return type;
                }
            }
            return BLANK;
        }
    }

    /**
     * Tamaños predefinidos de espaciado/celda por página para todas las plantillas
     * (renglones, cuadrícula, puntos y cuadrícula Kanji).
     */
    public enum CellSizePreset {
        SMALL(0, 36.0f, 18.0f, 14.0f),
        MEDIUM(1, 48.0f, 24.0f, 18.0f),
        LARGE(2, 60.0f, 34.0f, 28.0f);

        public final int code;
        /** Tamaño de celda canónico en puntos PDF (1 pt = 1/72 pulgada). */
        public final float kanjiCellPt;
        /** Interlineado para plantilla de renglones (pt). */
        public final float ruledSpacingPt;
        /** Tamaño de celda para cuadrícula y puntos (pt). */
        public final float gridSpacingPt;

        CellSizePreset(int code, float kanjiCellPt, float ruledSpacingPt, float gridSpacingPt) {
            this.code = code;
            this.kanjiCellPt = kanjiCellPt;
            this.ruledSpacingPt = ruledSpacingPt;
            this.gridSpacingPt = gridSpacingPt;
        }

        public static CellSizePreset fromCode(int code) {
            for (CellSizePreset preset : values()) {
                if (preset.code == code) {
                    return preset;
                }
            }
            return MEDIUM;
        }
    }

    /**
     * Temas visuales sobrios de superficie de página.
     */
    public enum ThemeId {
        CHARCOAL_DARK(0, 0xFF171717),
        WARM_PAPER(1, 0xFFF5EFE3),
        LIGHT(2, 0xFFFAFAF8);

        public final int code;
        public final int backgroundArgb;

        ThemeId(int code, int backgroundArgb) {
            this.code = code;
            this.backgroundArgb = backgroundArgb;
        }

        public boolean isDark() {
            return this == CHARCOAL_DARK;
        }

        public static ThemeId fromCode(int code) {
            for (ThemeId theme : values()) {
                if (theme.code == code) {
                    return theme;
                }
            }
            return CHARCOAL_DARK;
        }
    }

    /**
     * Define si un trazo adapta su color al tema activo o conserva un ARGB literal.
     */
    public enum ColorMode {
        ADAPTIVE_PRIMARY(0),
        LITERAL_ARGB(1);

        public final int code;

        ColorMode(int code) {
            this.code = code;
        }

        public static ColorMode fromCode(int code) {
            for (ColorMode mode : values()) {
                if (mode.code == code) {
                    return mode;
                }
            }
            return LITERAL_ARGB;
        }
    }

    /**
     * Herramientas disponibles en LienzoApp v1.1.
     * Los códigos existentes (0, 1, 2) nunca se renumeran para preservar compatibilidad LNZ1.
     * PENCIL(3) se guarda en TLV 0x01 y degrada limpiamente a PEN en lectores v1.0.
     */
    public enum ToolType {
        PEN(0),
        HIGHLIGHTER(1),
        STROKE_ERASER(2),
        PENCIL(3),
        PRECISION_ERASER(4),
        LASSO(5);

        public final int code;

        ToolType(int code) {
            this.code = code;
        }

        /** Indica si la herramienta produce trazos de escritura (elegible para restaurar tras doble toque). */
        public boolean isWritingTool() {
            return this == PEN || this == PENCIL || this == HIGHLIGHTER;
        }

        /** Indica si la herramienta corresponde a cualquiera de los dos modos de borrador. */
        public boolean isEraserTool() {
            return this == STROKE_ERASER || this == PRECISION_ERASER;
        }

        public static ToolType fromCode(int code) {
            for (ToolType tool : values()) {
                if (tool.code == code) {
                    return tool;
                }
            }
            return PEN;
        }
    }

    /**
     * Modo de portada de libreta para la Biblioteca estilo Panels (v1.2).
     * NONE = carpeta minimalista limpia sin OCR; PHOTO = foto del dispositivo; DRAWN = hoja dibujada.
     */
    public enum CoverMode {
        NONE(0),
        PHOTO(1),
        DRAWN(2);

        public final int code;

        CoverMode(int code) {
            this.code = code;
        }

        public static CoverMode fromCode(int code) {
            for (CoverMode m : values()) {
                if (m.code == code) {
                    return m;
                }
            }
            return NONE;
        }
    }
}
