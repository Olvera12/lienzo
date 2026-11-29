package mx.lienzo.core.model;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * Caja de texto movible y escalable (dictado por voz o teclado) persistida en bloque TLV 0x03.
 * Renderizada en capa Z5 mediante StaticLayout en coordenadas de mundo (pt) para nitidez vectorial
 * y texto seleccionable en exportación PDF.
 */
public final class TextBox {

    public static final int FLAG_BOLD = 1;
    public static final int FLAG_ITALIC = 2;
    public static final int FLAG_FROM_VOICE = 16;

    public static final int MAX_TEXT_CHARS = 4096;
    public static final int MAX_UTF8_BYTES = 16_384;
    public static final float MIN_WIDTH_PT = 60.0f;
    public static final float MAX_WIDTH_PT = 2400.0f;
    public static final float MIN_FONT_PT = 8.0f;
    public static final float MAX_FONT_PT = 144.0f;

    public final UUID id;
    public final double x;
    public final double y;
    public final float maxWidthPt;
    public final float cachedHeightPt;
    public final float fontSizePt;
    public final ColorToken color;
    public final float opacity;
    public final int flags;
    public final String text;
    public final long createdAtMs;
    public final Rect2D worldBounds;

    public TextBox(
            UUID id,
            double x,
            double y,
            float maxWidthPt,
            float cachedHeightPt,
            float fontSizePt,
            ColorToken color,
            float opacity,
            int flags,
            String text,
            long createdAtMs) {
        this.id = Objects.requireNonNull(id, "id");
        this.x = Double.isFinite(x) ? x : 0.0;
        this.y = Double.isFinite(y) ? y : 0.0;
        this.maxWidthPt = clamp(maxWidthPt, MIN_WIDTH_PT, MAX_WIDTH_PT, 260f);
        this.fontSizePt = clamp(fontSizePt, MIN_FONT_PT, MAX_FONT_PT, 16f);
        this.color = Objects.requireNonNull(color, "color");
        this.opacity = clamp(opacity, 0.05f, 1.0f, 1.0f);
        this.flags = flags & 0xFFFF;
        this.text = sanitizeText(text);
        this.createdAtMs = createdAtMs;

        float estH = estimateHeightPt(this.text, this.maxWidthPt, this.fontSizePt);
        this.cachedHeightPt = (Float.isFinite(cachedHeightPt) && cachedHeightPt >= this.fontSizePt)
                ? Math.min(8000f, cachedHeightPt)
                : estH;
        this.worldBounds = new Rect2D(this.x, this.y, this.x + this.maxWidthPt, this.y + this.cachedHeightPt);
    }

    /** Estimación determinista de altura en JVM pura (sin android.text.StaticLayout). */
    public static float estimateHeightPt(String text, float maxWidthPt, float fontSizePt) {
        if (text == null || text.isEmpty()) {
            return fontSizePt * 1.4f;
        }
        int charsPerLine = Math.max(1, (int) Math.floor(maxWidthPt / Math.max(4f, fontSizePt * 0.58f)));
        String[] paragraphs = text.split("\n", -1);
        int totalLines = 0;
        for (String p : paragraphs) {
            totalLines += Math.max(1, (int) Math.ceil(Math.max(1, p.length()) / (double) charsPerLine));
        }
        return Math.max(fontSizePt * 1.4f, totalLines * fontSizePt * 1.35f + 8f);
    }

    /** Devuelve una nueva caja con contenido y altura medida actualizados (conservando o renovando UUID). */
    public TextBox withContent(String newText, float measuredHeightPt, float newFontSizePt, ColorToken newColor, int newFlags) {
        return new TextBox(UUID.randomUUID(), x, y, maxWidthPt, measuredHeightPt, newFontSizePt,
                newColor != null ? newColor : color, opacity, newFlags, newText, createdAtMs);
    }

    /** Devuelve una copia trasladada y escalada uniformemente desde (anchorX, anchorY). */
    public TextBox transformed(double anchorX, double anchorY, double scale, double tx, double ty) {
        double nx = anchorX + (x - anchorX) * scale + tx;
        double ny = anchorY + (y - anchorY) * scale + ty;
        float nW = clamp((float) (maxWidthPt * scale), MIN_WIDTH_PT, MAX_WIDTH_PT, maxWidthPt);
        float nF = clamp((float) (fontSizePt * scale), MIN_FONT_PT, MAX_FONT_PT, fontSizePt);
        float nH = Math.max(nF * 1.4f, (float) (cachedHeightPt * scale));
        return new TextBox(UUID.randomUUID(), nx, ny, nW, nH, nF, color, opacity, flags, text, createdAtMs);
    }

    private static String sanitizeText(String raw) {
        if (raw == null) return "";
        String norm = raw.replace("\r\n", "\n").replace('\r', '\n');
        if (norm.length() > MAX_TEXT_CHARS) {
            norm = norm.substring(0, MAX_TEXT_CHARS);
        }
        // Acotar también por longitud UTF-8 exacta (para Kanji/emoji de 3-4 bytes).
        byte[] utf8 = norm.getBytes(StandardCharsets.UTF_8);
        if (utf8.length <= MAX_UTF8_BYTES) {
            return norm;
        }
        int end = norm.length();
        while (end > 0 && norm.substring(0, end).getBytes(StandardCharsets.UTF_8).length > MAX_UTF8_BYTES) {
            end -= Math.max(1, end / 10);
        }
        return norm.substring(0, Math.max(0, end));
    }

    private static float clamp(float v, float lo, float hi, float def) {
        if (!Float.isFinite(v)) return def;
        return Math.max(lo, Math.min(hi, v));
    }
}
