package mx.lienzo.core.storage;

import mx.lienzo.core.model.ColorToken;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.FillRegion;
import mx.lienzo.core.model.Stroke;
import mx.lienzo.core.model.TextBox;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.zip.CRC32;

/**
 * Codificador y decodificador binario portable para elements.bin (formato LNZ1 v1.1).
 *
 * Estructura exacta en bytes (little-endian IEEE-754, SCHEMA_VERSION = 1 retrocompatible con v1.0):
 * - Cabecera (10 B): "LNZ1" (4 B) + schemaVersion uint16=1 (2 B) + crc32 uint32 del cuerpo TLV (4 B).
 * - Cuerpo TLV: type (uint8) + length (uint32) + payload[length]:
 *     0x01 = Stroke      (58 B fijos + 12 B/muestra; soporta PEN=0, HIGHLIGHTER=1, PENCIL=3)
 *     0x02 = FillRegion  (53 B fijos + 8 B/vértice; capa Z2)
 *     0x03 = TextBox     (67 B fijos + utf8ByteLen; capa Z5)
 *     Otros tags futuros se preservan intactos en PagePayload.preservedUnknownTlvs para rollbacks seguros.
 */
public final class LienzoBinaryCodec {

    public static final byte[] MAGIC = new byte[] { 'L', 'N', 'Z', '1' };
    public static final int SCHEMA_VERSION = 1;

    public static final int TLV_STROKE = 0x01;
    public static final int TLV_FILL_REGION = 0x02;
    public static final int TLV_TEXT_BOX = 0x03;

    // Cuotas defensivas anti-OOM aplicadas simétricamente en encode y decode.
    public static final int MAX_STROKES_PER_PAGE = 40_000;
    public static final int MAX_POINTS_PER_STROKE = 50_000;
    public static final int MAX_FILLS_PER_PAGE = 2_000;
    public static final int MAX_FILL_VERTICES = 2_048;
    public static final int MAX_TEXTBOXES_PER_PAGE = 500;
    public static final int MAX_TEXTBOX_UTF8_BYTES = TextBox.MAX_UTF8_BYTES;
    public static final int MAX_TLV_BLOCK_BYTES = 16 * 1024 * 1024;
    public static final int MAX_FILE_BYTES = 32 * 1024 * 1024;

    private static final int STROKE_FIXED_HEADER_BYTES = 58;
    private static final int POINT_BYTES = 12;
    private static final int FILL_FIXED_HEADER_BYTES = 53;
    private static final int FILL_VERTEX_BYTES = 8;
    private static final int TEXTBOX_FIXED_HEADER_BYTES = 67;

    /** Bloque TLV desconocido preservado para compatibilidad hacia adelante y rollbacks sin pérdida. */
    public static final class RawTlv {
        public final int type;
        public final byte[] payload;

        public RawTlv(int type, byte[] payload) {
            this.type = type & 0xFF;
            this.payload = payload;
        }
    }

    /** Paquete completo de elementos persistibles de una página LNZ1. */
    public static final class PagePayload {
        public final List<Stroke> strokes;
        public final List<FillRegion> fills;
        public final List<TextBox> textBoxes;
        public final List<RawTlv> preservedUnknownTlvs;

        public PagePayload(
                List<Stroke> strokes,
                List<FillRegion> fills,
                List<TextBox> textBoxes,
                List<RawTlv> preservedUnknownTlvs) {
            this.strokes = strokes != null ? strokes : Collections.emptyList();
            this.fills = fills != null ? fills : Collections.emptyList();
            this.textBoxes = textBoxes != null ? textBoxes : Collections.emptyList();
            this.preservedUnknownTlvs = preservedUnknownTlvs != null ? preservedUnknownTlvs : Collections.emptyList();
        }
    }

    private LienzoBinaryCodec() {
    }

    /** Sobrecarga retrocompatible v1.0: codifica solo una lista de trazos. */
    public static byte[] encode(List<Stroke> strokes) throws IOException {
        return encodePage(new PagePayload(strokes, Collections.emptyList(), Collections.emptyList(), Collections.emptyList()));
    }

    /** Codifica una página completa (0x01 + 0x02 + 0x03 + TLV futuros preservados) con CRC32 y cuotas duras. */
    public static byte[] encodePage(PagePayload payload) throws IOException {
        if (payload == null) {
            payload = new PagePayload(Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList());
        }
        if (payload.strokes.size() > MAX_STROKES_PER_PAGE) {
            throw new IOException("Se superó MAX_STROKES_PER_PAGE al codificar (" + payload.strokes.size() + ").");
        }
        if (payload.fills.size() > MAX_FILLS_PER_PAGE) {
            throw new IOException("Se superó MAX_FILLS_PER_PAGE al codificar (" + payload.fills.size() + ").");
        }
        if (payload.textBoxes.size() > MAX_TEXTBOXES_PER_PAGE) {
            throw new IOException("Se superó MAX_TEXTBOXES_PER_PAGE al codificar (" + payload.textBoxes.size() + ").");
        }

        int est = Math.max(256, payload.strokes.size() * 128 + payload.fills.size() * 96 + payload.textBoxes.size() * 128);
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(est);

        for (int i = 0, n = payload.strokes.size(); i < n; i++) {
            writeStrokeTlv(bodyOut, payload.strokes.get(i));
            checkFileQuota(bodyOut);
        }
        for (int i = 0, n = payload.fills.size(); i < n; i++) {
            writeFillTlv(bodyOut, payload.fills.get(i));
            checkFileQuota(bodyOut);
        }
        for (int i = 0, n = payload.textBoxes.size(); i < n; i++) {
            writeTextBoxTlv(bodyOut, payload.textBoxes.get(i));
            checkFileQuota(bodyOut);
        }
        for (int i = 0, n = payload.preservedUnknownTlvs.size(); i < n; i++) {
            RawTlv raw = payload.preservedUnknownTlvs.get(i);
            if (raw != null && raw.payload != null && raw.payload.length <= MAX_TLV_BLOCK_BYTES) {
                ByteBuffer hdr = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN);
                hdr.put((byte) raw.type);
                hdr.putInt(raw.payload.length);
                bodyOut.write(hdr.array());
                bodyOut.write(raw.payload);
                checkFileQuota(bodyOut);
            }
        }

        byte[] body = bodyOut.toByteArray();
        CRC32 crc = new CRC32();
        crc.update(body);
        int crcVal = (int) crc.getValue();

        ByteArrayOutputStream fileOut = new ByteArrayOutputStream(10 + body.length);
        fileOut.write(MAGIC);
        ByteBuffer hdr = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putShort((short) SCHEMA_VERSION);
        hdr.putInt(crcVal);
        fileOut.write(hdr.array());
        fileOut.write(body);
        return fileOut.toByteArray();
    }

    public static void writeTo(List<Stroke> strokes, OutputStream out) throws IOException {
        out.write(encode(strokes));
    }

    /** Sobrecarga retrocompatible v1.0: decodifica devolviendo únicamente los trazos. */
    public static List<Stroke> decode(byte[] data) throws IOException {
        return decodePage(data).strokes;
    }

    /** Decodifica una página completa LNZ1 validando magia, versión, CRC32 y cuotas anti-OOM. */
    public static PagePayload decodePage(byte[] data) throws IOException {
        if (data == null || data.length < 10) {
            throw new IOException("Archivo elements.bin demasiado corto o nulo.");
        }
        if (data.length > MAX_FILE_BYTES) {
            throw new IOException("Archivo elements.bin supera el límite de seguridad de 32 MB.");
        }
        if (data[0] != MAGIC[0] || data[1] != MAGIC[1] || data[2] != MAGIC[2] || data[3] != MAGIC[3]) {
            throw new IOException("Cabecera mágica LNZ1 inválida.");
        }

        ByteBuffer hdr = ByteBuffer.wrap(data, 4, 6).order(ByteOrder.LITTLE_ENDIAN);
        int version = hdr.getShort() & 0xFFFF;
        int expectedCrc = hdr.getInt();
        if (version != SCHEMA_VERSION) {
            throw new IOException("Versión de esquema no soportada: " + version);
        }

        CRC32 crc = new CRC32();
        crc.update(data, 10, data.length - 10);
        int actualCrc = (int) crc.getValue();
        if (actualCrc != expectedCrc) {
            throw new IOException("Error de integridad CRC32 en elements.bin.");
        }

        List<Stroke> strokes = new ArrayList<>();
        List<FillRegion> fills = new ArrayList<>();
        List<TextBox> textBoxes = new ArrayList<>();
        List<RawTlv> unknownTlvs = new ArrayList<>();

        ByteBuffer buf = ByteBuffer.wrap(data, 10, data.length - 10).order(ByteOrder.LITTLE_ENDIAN);
        while (buf.hasRemaining()) {
            if (buf.remaining() < 5) {
                throw new EOFException("Cabecera TLV truncada.");
            }
            int type = buf.get() & 0xFF;
            long lenUnsigned = buf.getInt() & 0xFFFFFFFFL;
            if (lenUnsigned > MAX_TLV_BLOCK_BYTES || lenUnsigned > buf.remaining()) {
                throw new IOException("Bloque TLV corrupto o truncado: length=" + lenUnsigned);
            }
            int length = (int) lenUnsigned;
            int blockEnd = buf.position() + length;

            if (type == TLV_STROKE) {
                if (strokes.size() >= MAX_STROKES_PER_PAGE) {
                    throw new IOException("Se superó el límite de trazos por página.");
                }
                strokes.add(readStrokePayload(buf, length));
                buf.position(blockEnd);
            } else if (type == TLV_FILL_REGION) {
                if (fills.size() >= MAX_FILLS_PER_PAGE) {
                    throw new IOException("Se superó el límite de rellenos por página.");
                }
                fills.add(readFillPayload(buf, length));
                buf.position(blockEnd);
            } else if (type == TLV_TEXT_BOX) {
                if (textBoxes.size() >= MAX_TEXTBOXES_PER_PAGE) {
                    throw new IOException("Se superó el límite de cajas de texto por página.");
                }
                textBoxes.add(readTextBoxPayload(buf, length));
                buf.position(blockEnd);
            } else {
                // Preservar bloque futuro intacto para round-trip seguro.
                byte[] copy = new byte[length];
                buf.get(copy);
                unknownTlvs.add(new RawTlv(type, copy));
            }
        }
        return new PagePayload(strokes, fills, textBoxes, unknownTlvs);
    }

    public static List<Stroke> readFrom(InputStream in) throws IOException {
        return readPageFrom(in).strokes;
    }

    public static PagePayload readPageFrom(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(4096);
        byte[] chunk = new byte[8192];
        int total = 0;
        int r;
        while ((r = in.read(chunk)) != -1) {
            total += r;
            if (total > MAX_FILE_BYTES) {
                throw new IOException("Flujo elements.bin supera el límite de seguridad de 32 MB.");
            }
            baos.write(chunk, 0, r);
        }
        return decodePage(baos.toByteArray());
    }

    public static List<Stroke> decodeStream(byte[] bytes) throws IOException {
        return readFrom(new ByteArrayInputStream(bytes));
    }

    private static void checkFileQuota(ByteArrayOutputStream bodyOut) throws IOException {
        if (bodyOut.size() + 10 > MAX_FILE_BYTES) {
            throw new IOException("Archivo elements.bin supera el límite de seguridad de 32 MB.");
        }
    }

    // ---- TLV 0x01: Stroke ----

    private static void writeStrokeTlv(OutputStream out, Stroke s) throws IOException {
        int n = s.pointCount();
        int payloadLen = STROKE_FIXED_HEADER_BYTES + n * POINT_BYTES;
        ByteBuffer buf = ByteBuffer.allocate(5 + payloadLen).order(ByteOrder.LITTLE_ENDIAN);

        buf.put((byte) TLV_STROKE);
        buf.putInt(payloadLen);
        buf.putLong(s.id.getMostSignificantBits());
        buf.putLong(s.id.getLeastSignificantBits());
        buf.put((byte) s.tool.code);
        buf.put((byte) s.color.mode.code);
        buf.putInt(s.color.literalArgb);
        buf.putFloat(s.baseWidthPt);
        buf.putFloat(s.opacity);
        buf.putLong(s.createdAtMs);
        buf.putDouble(s.originX);
        buf.putDouble(s.originY);
        buf.putInt(n);

        for (int i = 0; i < n; i++) {
            buf.putFloat(s.dx[i]);
            buf.putFloat(s.dy[i]);
            int pQuant = Math.max(0, Math.min(65535, Math.round(s.pressure[i] * 65535.0f)));
            int dtClamped = Math.max(0, Math.min(65535, s.dtMs[i]));
            buf.putShort((short) pQuant);
            buf.putShort((short) dtClamped);
        }
        out.write(buf.array());
    }

    private static Stroke readStrokePayload(ByteBuffer buf, int length) throws IOException {
        if (length < STROKE_FIXED_HEADER_BYTES) {
            throw new IOException("Bloque Stroke demasiado corto.");
        }
        long msb = buf.getLong();
        long lsb = buf.getLong();
        int toolCode = buf.get() & 0xFF;
        int colorModeCode = buf.get() & 0xFF;
        int colorArgb = buf.getInt();
        float baseWidthPt = buf.getFloat();
        float opacity = buf.getFloat();
        long createdAtMs = buf.getLong();
        double originX = buf.getDouble();
        double originY = buf.getDouble();
        int pointCount = buf.getInt();

        if (pointCount <= 0 || pointCount > MAX_POINTS_PER_STROKE) {
            throw new IOException("pointCount fuera de rango: " + pointCount);
        }
        long expectedLen = (long) STROKE_FIXED_HEADER_BYTES + (long) pointCount * POINT_BYTES;
        if (length < expectedLen) {
            throw new IOException("Payload de Stroke truncado para pointCount=" + pointCount);
        }

        float[] dx = new float[pointCount];
        float[] dy = new float[pointCount];
        float[] pressure = new float[pointCount];
        int[] dtMs = new int[pointCount];

        for (int i = 0; i < pointCount; i++) {
            float rx = buf.getFloat();
            float ry = buf.getFloat();
            dx[i] = Float.isFinite(rx) ? rx : 0f;
            dy[i] = Float.isFinite(ry) ? ry : 0f;
            pressure[i] = (buf.getShort() & 0xFFFF) / 65535.0f;
            dtMs[i] = buf.getShort() & 0xFFFF;
        }

        ColorToken color = new ColorToken(Enums.ColorMode.fromCode(colorModeCode), colorArgb);
        return new Stroke(
                new UUID(msb, lsb),
                Enums.ToolType.fromCode(toolCode),
                color,
                Float.isFinite(baseWidthPt) ? baseWidthPt : 2.5f,
                Float.isFinite(opacity) ? opacity : 1.0f,
                Double.isFinite(originX) ? originX : 0.0,
                Double.isFinite(originY) ? originY : 0.0,
                dx,
                dy,
                pressure,
                dtMs,
                createdAtMs);
    }

    // ---- TLV 0x02: FillRegion ----

    private static void writeFillTlv(OutputStream out, FillRegion f) throws IOException {
        int n = Math.min(f.vertexCount(), MAX_FILL_VERTICES);
        int payloadLen = FILL_FIXED_HEADER_BYTES + n * FILL_VERTEX_BYTES;
        ByteBuffer buf = ByteBuffer.allocate(5 + payloadLen).order(ByteOrder.LITTLE_ENDIAN);

        buf.put((byte) TLV_FILL_REGION);
        buf.putInt(payloadLen);
        buf.putLong(f.id.getMostSignificantBits());
        buf.putLong(f.id.getLeastSignificantBits());
        buf.put((byte) f.color.mode.code);
        buf.putInt(f.color.literalArgb);
        buf.putFloat(f.opacity);
        buf.putLong(f.createdAtMs);
        buf.putDouble(f.originX);
        buf.putDouble(f.originY);
        buf.putInt(n);

        for (int i = 0; i < n; i++) {
            buf.putFloat(f.dx[i]);
            buf.putFloat(f.dy[i]);
        }
        out.write(buf.array());
    }

    private static FillRegion readFillPayload(ByteBuffer buf, int length) throws IOException {
        if (length < FILL_FIXED_HEADER_BYTES) {
            throw new IOException("Bloque FillRegion demasiado corto.");
        }
        long msb = buf.getLong();
        long lsb = buf.getLong();
        int colorModeCode = buf.get() & 0xFF;
        int colorArgb = buf.getInt();
        float opacity = buf.getFloat();
        long createdAtMs = buf.getLong();
        double originX = buf.getDouble();
        double originY = buf.getDouble();
        int count = buf.getInt();

        if (count < 3 || count > MAX_FILL_VERTICES) {
            throw new IOException("vertexCount de FillRegion fuera de rango: " + count);
        }
        long expectedLen = (long) FILL_FIXED_HEADER_BYTES + (long) count * FILL_VERTEX_BYTES;
        if (length < expectedLen) {
            throw new IOException("Payload de FillRegion truncado para count=" + count);
        }

        float[] dx = new float[count];
        float[] dy = new float[count];
        for (int i = 0; i < count; i++) {
            float rx = buf.getFloat();
            float ry = buf.getFloat();
            dx[i] = Float.isFinite(rx) ? rx : 0f;
            dy[i] = Float.isFinite(ry) ? ry : 0f;
        }
        ColorToken color = new ColorToken(Enums.ColorMode.fromCode(colorModeCode), colorArgb);
        return new FillRegion(new UUID(msb, lsb), color, opacity, createdAtMs, originX, originY, dx, dy);
    }

    // ---- TLV 0x03: TextBox ----

    private static void writeTextBoxTlv(OutputStream out, TextBox tb) throws IOException {
        byte[] utf8 = tb.text.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_TEXTBOX_UTF8_BYTES) {
            throw new IOException("TextBox supera MAX_TEXTBOX_UTF8_BYTES al codificar.");
        }
        int payloadLen = TEXTBOX_FIXED_HEADER_BYTES + utf8.length;
        ByteBuffer buf = ByteBuffer.allocate(5 + payloadLen).order(ByteOrder.LITTLE_ENDIAN);

        buf.put((byte) TLV_TEXT_BOX);
        buf.putInt(payloadLen);
        buf.putLong(tb.id.getMostSignificantBits());
        buf.putLong(tb.id.getLeastSignificantBits());
        buf.put((byte) tb.color.mode.code);
        buf.putInt(tb.color.literalArgb);
        buf.putFloat(tb.fontSizePt);
        buf.putFloat(tb.opacity);
        buf.putLong(tb.createdAtMs);
        buf.putDouble(tb.x);
        buf.putDouble(tb.y);
        buf.putFloat(tb.maxWidthPt);
        buf.putFloat(tb.cachedHeightPt);
        buf.putShort((short) (tb.flags & 0xFFFF));
        buf.putInt(utf8.length);
        buf.put(utf8);
        out.write(buf.array());
    }

    private static TextBox readTextBoxPayload(ByteBuffer buf, int length) throws IOException {
        if (length < TEXTBOX_FIXED_HEADER_BYTES) {
            throw new IOException("Bloque TextBox demasiado corto.");
        }
        long msb = buf.getLong();
        long lsb = buf.getLong();
        int colorModeCode = buf.get() & 0xFF;
        int colorArgb = buf.getInt();
        float fontSizePt = buf.getFloat();
        float opacity = buf.getFloat();
        long createdAtMs = buf.getLong();
        double x = buf.getDouble();
        double y = buf.getDouble();
        float maxWidthPt = buf.getFloat();
        float cachedHeightPt = buf.getFloat();
        int flags = buf.getShort() & 0xFFFF;
        long utf8LenUnsigned = buf.getInt() & 0xFFFFFFFFL;

        if (utf8LenUnsigned > MAX_TEXTBOX_UTF8_BYTES || length < TEXTBOX_FIXED_HEADER_BYTES + utf8LenUnsigned) {
            throw new IOException("Payload UTF-8 de TextBox inválido o truncado: " + utf8LenUnsigned);
        }
        byte[] utf8 = new byte[(int) utf8LenUnsigned];
        buf.get(utf8);
        String text = new String(utf8, StandardCharsets.UTF_8);

        ColorToken color = new ColorToken(Enums.ColorMode.fromCode(colorModeCode), colorArgb);
        return new TextBox(new UUID(msb, lsb), x, y, maxWidthPt, cachedHeightPt, fontSizePt,
                color, opacity, flags, text, createdAtMs);
    }
}
