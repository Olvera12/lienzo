/**
 * Códec binario LNZ1 + CRC32 100 % compatible byte a byte con LienzoBinaryCodec.java (Android/HarmonyOS).
 * Permite abrir en iPad Air M4 (PWA) libretas .lienzo exportadas desde Lenovo Yoga Tab o Huawei MatePad,
 * y viceversa sin perder trazos, rellenos vectoriales (TLV 0x02), cajas de texto (TLV 0x03) ni bloques futuros.
 */

export const MAGIC = [0x4c, 0x4e, 0x5a, 0x31]; // "LNZ1"
export const SCHEMA_VERSION = 1;

export const TLV_STROKE = 0x01;
export const TLV_FILL_REGION = 0x02;
export const TLV_TEXT_BOX = 0x03;

export const MAX_STROKES_PER_PAGE = 40000;
export const MAX_POINTS_PER_STROKE = 50000;
export const MAX_FILLS_PER_PAGE = 2000;
export const MAX_FILL_VERTICES = 2048;
export const MAX_TEXTBOXES_PER_PAGE = 500;
export const MAX_TEXTBOX_UTF8_BYTES = 16384;
export const MAX_TLV_BLOCK_BYTES = 16 * 1024 * 1024;
export const MAX_FILE_BYTES = 32 * 1024 * 1024;

export const ToolType = Object.freeze({
  PEN: 0,
  HIGHLIGHTER: 1,
  STROKE_ERASER: 2,
  PENCIL: 3,
  PRECISION_ERASER: 4,
  LASSO: 5
});

export const ColorMode = Object.freeze({
  ADAPTIVE_PRIMARY: 0,
  LITERAL_ARGB: 1
});

export const ThemeId = Object.freeze({
  CHARCOAL_DARK: 0,
  WARM_PAPER: 1,
  LIGHT: 2
});

export const TemplateType = Object.freeze({
  BLANK: 0,
  RULED: 1,
  GRID: 2,
  DOTS: 3,
  KANJI_GRID: 4
});

export const CellSizePreset = Object.freeze({
  SMALL: 0,
  MEDIUM: 1,
  LARGE: 2
});

export const CoverMode = Object.freeze({
  NONE: 0,
  PHOTO: 1,
  DRAWN: 2
});

export const THEME_BG_HEX = {
  [ThemeId.CHARCOAL_DARK]: '#171717',
  [ThemeId.WARM_PAPER]: '#F5EFE3',
  [ThemeId.LIGHT]: '#FAFAF8'
};

export const INK_LIGHT_CHALK = 0xFFECEAE4 | 0;
export const INK_DARK_GRAPHITE = 0xFF1A1A1A | 0;
export const ACCENT_TERRACOTTA = 0xFFC84B35 | 0;
export const ACCENT_MOSS = 0xFF4F8A6B | 0;
export const ACCENT_AMBER = 0xFFD49A3A | 0;
export const ACCENT_SLATE_INDIGO = 0xFF566B8A | 0;

// Tabla CRC32 IEEE-802.3 idéntica a java.util.zip.CRC32.
const CRC_TABLE = new Uint32Array(256);
for (let i = 0; i < 256; i++) {
  let c = i;
  for (let k = 0; k < 8; k++) {
    c = (c & 1) ? (0xEDB88320 ^ (c >>> 1)) : (c >>> 1);
  }
  CRC_TABLE[i] = c >>> 0;
}

export function crc32(bytes, offset = 0, length = bytes.length - offset) {
  let c = 0xFFFFFFFF;
  const end = offset + length;
  for (let i = offset; i < end; i++) {
    c = CRC_TABLE[(c ^ bytes[i]) & 0xFF] ^ (c >>> 8);
  }
  return (c ^ 0xFFFFFFFF) >>> 0;
}

export function newUuid() {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  const b = new Uint8Array(16);
  if (typeof crypto !== 'undefined' && crypto.getRandomValues) {
    crypto.getRandomValues(b);
  } else {
    for (let i = 0; i < 16; i++) b[i] = Math.floor(Math.random() * 256);
  }
  b[6] = (b[6] & 0x0f) | 0x40;
  b[8] = (b[8] & 0x3f) | 0x80;
  const hex = Array.from(b, (v) => v.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function uuidToBigInts(uuidStr) {
  const clean = String(uuidStr || newUuid()).replace(/-/g, '').padEnd(32, '0').slice(0, 32);
  const msb = BigInt('0x' + clean.slice(0, 16));
  const lsb = BigInt('0x' + clean.slice(16, 32));
  return [msb, lsb];
}

function bigIntsToUuid(msb, lsb) {
  const h1 = (msb & 0xFFFFFFFFFFFFFFFFn).toString(16).padStart(16, '0');
  const h2 = (lsb & 0xFFFFFFFFFFFFFFFFn).toString(16).padStart(16, '0');
  const full = h1 + h2;
  return `${full.slice(0, 8)}-${full.slice(8, 12)}-${full.slice(12, 16)}-${full.slice(16, 20)}-${full.slice(20)}`;
}

export function argbToCss(argb, alphaOverride = null) {
  const a = alphaOverride !== null ? Math.max(0, Math.min(1, alphaOverride)) : (((argb >>> 24) & 0xFF) / 255);
  const r = (argb >>> 16) & 0xFF;
  const g = (argb >>> 8) & 0xFF;
  const b = argb & 0xFF;
  return `rgba(${r},${g},${b},${a.toFixed(3)})`;
}

export function resolveColorArgb(colorToken, themeId, forcePrintableLight = false) {
  const isDark = !forcePrintableLight && themeId === ThemeId.CHARCOAL_DARK;
  if (!colorToken || colorToken.mode === ColorMode.ADAPTIVE_PRIMARY) {
    return isDark ? INK_LIGHT_CHALK : INK_DARK_GRAPHITE;
  }
  const argb = colorToken.literalArgb | 0;
  if (forcePrintableLight) {
    const r = (argb >>> 16) & 0xFF;
    const g = (argb >>> 8) & 0xFF;
    const b = argb & 0xFF;
    const luma = 0.299 * r + 0.587 * g + 0.114 * b;
    if (luma > 215) return INK_DARK_GRAPHITE;
  }
  return argb;
}

const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder('utf-8');

/** Codifica una página completa (trazos, rellenos, textos y TLVs desconocidos) al formato LNZ1. */
export function encodePageLnz1(payload) {
  const strokes = payload?.strokes || [];
  const fills = payload?.fills || [];
  const textBoxes = payload?.textBoxes || [];
  const unknownTlvs = payload?.preservedUnknownTlvs || [];

  if (strokes.length > MAX_STROKES_PER_PAGE) throw new Error('MAX_STROKES_PER_PAGE superado');
  if (fills.length > MAX_FILLS_PER_PAGE) throw new Error('MAX_FILLS_PER_PAGE superado');
  if (textBoxes.length > MAX_TEXTBOXES_PER_PAGE) throw new Error('MAX_TEXTBOXES_PER_PAGE superado');

  const chunks = [];
  let bodyLen = 0;

  // TLV 0x01: Stroke (58 B fijos + 12 B por muestra)
  for (const s of strokes) {
    const n = s.dx.length;
    if (n <= 0 || n > MAX_POINTS_PER_STROKE) continue;
    const payloadLen = 58 + n * 12;
    const block = new Uint8Array(5 + payloadLen);
    const dv = new DataView(block.buffer);
    let o = 0;
    dv.setUint8(o, TLV_STROKE); o += 1;
    dv.setUint32(o, payloadLen, true); o += 4;
    const [msb, lsb] = uuidToBigInts(s.id);
    dv.setBigUint64(o, msb, true); o += 8;
    dv.setBigUint64(o, lsb, true); o += 8;
    dv.setUint8(o, s.tool & 0xFF); o += 1;
    dv.setUint8(o, (s.color?.mode ?? ColorMode.ADAPTIVE_PRIMARY) & 0xFF); o += 1;
    dv.setInt32(o, (s.color?.literalArgb ?? 0) | 0, true); o += 4;
    dv.setFloat32(o, s.baseWidthPt ?? 2.5, true); o += 4;
    dv.setFloat32(o, s.opacity ?? 1.0, true); o += 4;
    dv.setBigInt64(o, BigInt(Math.round(s.createdAtMs || Date.now())), true); o += 8;
    dv.setFloat64(o, s.originX || 0, true); o += 8;
    dv.setFloat64(o, s.originY || 0, true); o += 8;
    dv.setInt32(o, n, true); o += 4;
    for (let i = 0; i < n; i++) {
      dv.setFloat32(o, s.dx[i], true); o += 4;
      dv.setFloat32(o, s.dy[i], true); o += 4;
      const pq = Math.max(0, Math.min(65535, Math.round((s.pressure[i] ?? 0.5) * 65535)));
      const dt = Math.max(0, Math.min(65535, Math.round(s.dtMs?.[i] ?? 8)));
      dv.setUint16(o, pq, true); o += 2;
      dv.setUint16(o, dt, true); o += 2;
    }
    chunks.push(block);
    bodyLen += block.length;
  }

  // TLV 0x02: FillRegion (53 B fijos + 8 B por vértice)
  for (const f of fills) {
    const n = Math.min(f.dx.length, MAX_FILL_VERTICES);
    if (n < 3) continue;
    const payloadLen = 53 + n * 8;
    const block = new Uint8Array(5 + payloadLen);
    const dv = new DataView(block.buffer);
    let o = 0;
    dv.setUint8(o, TLV_FILL_REGION); o += 1;
    dv.setUint32(o, payloadLen, true); o += 4;
    const [msb, lsb] = uuidToBigInts(f.id);
    dv.setBigUint64(o, msb, true); o += 8;
    dv.setBigUint64(o, lsb, true); o += 8;
    dv.setUint8(o, (f.color?.mode ?? ColorMode.LITERAL_ARGB) & 0xFF); o += 1;
    dv.setInt32(o, (f.color?.literalArgb ?? ACCENT_TERRACOTTA) | 0, true); o += 4;
    dv.setFloat32(o, f.opacity ?? 0.34, true); o += 4;
    dv.setBigInt64(o, BigInt(Math.round(f.createdAtMs || Date.now())), true); o += 8;
    dv.setFloat64(o, f.originX || 0, true); o += 8;
    dv.setFloat64(o, f.originY || 0, true); o += 8;
    dv.setInt32(o, n, true); o += 4;
    for (let i = 0; i < n; i++) {
      dv.setFloat32(o, f.dx[i], true); o += 4;
      dv.setFloat32(o, f.dy[i], true); o += 4;
    }
    chunks.push(block);
    bodyLen += block.length;
  }

  // TLV 0x03: TextBox (67 B fijos + utf8)
  for (const tb of textBoxes) {
    const utf8 = textEncoder.encode(tb.text || '');
    if (utf8.length > MAX_TEXTBOX_UTF8_BYTES) throw new Error('TextBox supera MAX_TEXTBOX_UTF8_BYTES');
    const payloadLen = 67 + utf8.length;
    const block = new Uint8Array(5 + payloadLen);
    const dv = new DataView(block.buffer);
    let o = 0;
    dv.setUint8(o, TLV_TEXT_BOX); o += 1;
    dv.setUint32(o, payloadLen, true); o += 4;
    const [msb, lsb] = uuidToBigInts(tb.id);
    dv.setBigUint64(o, msb, true); o += 8;
    dv.setBigUint64(o, lsb, true); o += 8;
    dv.setUint8(o, (tb.color?.mode ?? ColorMode.ADAPTIVE_PRIMARY) & 0xFF); o += 1;
    dv.setInt32(o, (tb.color?.literalArgb ?? 0) | 0, true); o += 4;
    dv.setFloat32(o, tb.fontSizePt ?? 16, true); o += 4;
    dv.setFloat32(o, tb.opacity ?? 1.0, true); o += 4;
    dv.setBigInt64(o, BigInt(Math.round(tb.createdAtMs || Date.now())), true); o += 8;
    dv.setFloat64(o, tb.x || 0, true); o += 8;
    dv.setFloat64(o, tb.y || 0, true); o += 8;
    dv.setFloat32(o, tb.maxWidthPt ?? 260, true); o += 4;
    dv.setFloat32(o, tb.cachedHeightPt ?? 28, true); o += 4;
    dv.setUint16(o, (tb.flags ?? 0) & 0xFFFF, true); o += 2;
    dv.setInt32(o, utf8.length, true); o += 4;
    block.set(utf8, o);
    chunks.push(block);
    bodyLen += block.length;
  }

  // Preservar bloques TLV futuros intactos.
  for (const raw of unknownTlvs) {
    if (!raw?.payload || raw.payload.length > MAX_TLV_BLOCK_BYTES) continue;
    const block = new Uint8Array(5 + raw.payload.length);
    const dv = new DataView(block.buffer);
    dv.setUint8(0, raw.type & 0xFF);
    dv.setUint32(1, raw.payload.length, true);
    block.set(raw.payload, 5);
    chunks.push(block);
    bodyLen += block.length;
  }

  if (10 + bodyLen > MAX_FILE_BYTES) throw new Error('Archivo LNZ1 supera límite de 32 MB');

  const out = new Uint8Array(10 + bodyLen);
  out[0] = MAGIC[0]; out[1] = MAGIC[1]; out[2] = MAGIC[2]; out[3] = MAGIC[3];
  const hdr = new DataView(out.buffer);
  hdr.setUint16(4, SCHEMA_VERSION, true);

  let pos = 10;
  for (const c of chunks) {
    out.set(c, pos);
    pos += c.length;
  }
  const checksum = crc32(out, 10, bodyLen);
  hdr.setUint32(6, checksum, true);
  return out;
}

/** Decodifica un archivo elements.bin en formato LNZ1 validando cabecera, versión y CRC32. */
export function decodePageLnz1(bytes) {
  const data = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  if (data.length < 10 || data.length > MAX_FILE_BYTES) {
    throw new Error('Tamaño de archivo LNZ1 inválido.');
  }
  for (let i = 0; i < 4; i++) {
    if (data[i] !== MAGIC[i]) throw new Error('Cabecera mágica LNZ1 inválida.');
  }
  const dv = new DataView(data.buffer, data.byteOffset, data.byteLength);
  const version = dv.getUint16(4, true);
  if (version !== SCHEMA_VERSION) throw new Error('Versión LNZ1 no soportada: ' + version);
  const expectedCrc = dv.getUint32(6, true);
  const actualCrc = crc32(data, 10, data.length - 10);
  if (actualCrc !== expectedCrc) throw new Error('CRC32 inválido en elements.bin.');

  const strokes = [];
  const fills = [];
  const textBoxes = [];
  const preservedUnknownTlvs = [];

  let o = 10;
  while (o < data.length) {
    if (data.length - o < 5) throw new Error('Cabecera TLV truncada.');
    const type = dv.getUint8(o); o += 1;
    const length = dv.getUint32(o, true); o += 4;
    if (length > MAX_TLV_BLOCK_BYTES || o + length > data.length) {
      throw new Error('Bloque TLV corrupto o truncado.');
    }
    const blockEnd = o + length;

    if (type === TLV_STROKE) {
      if (length < 58) throw new Error('Bloque Stroke demasiado corto.');
      const msb = dv.getBigUint64(o, true); o += 8;
      const lsb = dv.getBigUint64(o, true); o += 8;
      const tool = dv.getUint8(o); o += 1;
      const colorMode = dv.getUint8(o); o += 1;
      const literalArgb = dv.getInt32(o, true); o += 4;
      const baseWidthPt = dv.getFloat32(o, true); o += 4;
      const opacity = dv.getFloat32(o, true); o += 4;
      const createdAtMs = Number(dv.getBigInt64(o, true)); o += 8;
      const originX = dv.getFloat64(o, true); o += 8;
      const originY = dv.getFloat64(o, true); o += 8;
      const count = dv.getInt32(o, true); o += 4;
      if (count <= 0 || count > MAX_POINTS_PER_STROKE || length < 58 + count * 12) {
        throw new Error('Stroke corrupto.');
      }
      const dx = new Float32Array(count);
      const dy = new Float32Array(count);
      const pressure = new Float32Array(count);
      const dtMs = new Uint16Array(count);
      for (let i = 0; i < count; i++) {
        dx[i] = dv.getFloat32(o, true); o += 4;
        dy[i] = dv.getFloat32(o, true); o += 4;
        pressure[i] = dv.getUint16(o, true) / 65535; o += 2;
        dtMs[i] = dv.getUint16(o, true); o += 2;
      }
      strokes.push({
        id: bigIntsToUuid(msb, lsb),
        tool,
        color: { mode: colorMode, literalArgb },
        baseWidthPt: Number.isFinite(baseWidthPt) ? baseWidthPt : 2.5,
        opacity: Number.isFinite(opacity) ? opacity : 1.0,
        createdAtMs,
        originX: Number.isFinite(originX) ? originX : 0,
        originY: Number.isFinite(originY) ? originY : 0,
        dx, dy, pressure, dtMs
      });
    } else if (type === TLV_FILL_REGION) {
      if (length < 53) throw new Error('Bloque FillRegion demasiado corto.');
      const msb = dv.getBigUint64(o, true); o += 8;
      const lsb = dv.getBigUint64(o, true); o += 8;
      const colorMode = dv.getUint8(o); o += 1;
      const literalArgb = dv.getInt32(o, true); o += 4;
      const opacity = dv.getFloat32(o, true); o += 4;
      const createdAtMs = Number(dv.getBigInt64(o, true)); o += 8;
      const originX = dv.getFloat64(o, true); o += 8;
      const originY = dv.getFloat64(o, true); o += 8;
      const count = dv.getInt32(o, true); o += 4;
      if (count < 3 || count > MAX_FILL_VERTICES || length < 53 + count * 8) {
        throw new Error('FillRegion corrupto.');
      }
      const dx = new Float32Array(count);
      const dy = new Float32Array(count);
      for (let i = 0; i < count; i++) {
        dx[i] = dv.getFloat32(o, true); o += 4;
        dy[i] = dv.getFloat32(o, true); o += 4;
      }
      fills.push({
        id: bigIntsToUuid(msb, lsb),
        color: { mode: colorMode, literalArgb },
        opacity: Number.isFinite(opacity) ? opacity : 0.34,
        createdAtMs,
        originX, originY, dx, dy
      });
    } else if (type === TLV_TEXT_BOX) {
      if (length < 67) throw new Error('Bloque TextBox demasiado corto.');
      const msb = dv.getBigUint64(o, true); o += 8;
      const lsb = dv.getBigUint64(o, true); o += 8;
      const colorMode = dv.getUint8(o); o += 1;
      const literalArgb = dv.getInt32(o, true); o += 4;
      const fontSizePt = dv.getFloat32(o, true); o += 4;
      const opacity = dv.getFloat32(o, true); o += 4;
      const createdAtMs = Number(dv.getBigInt64(o, true)); o += 8;
      const x = dv.getFloat64(o, true); o += 8;
      const y = dv.getFloat64(o, true); o += 8;
      const maxWidthPt = dv.getFloat32(o, true); o += 4;
      const cachedHeightPt = dv.getFloat32(o, true); o += 4;
      const flags = dv.getUint16(o, true); o += 2;
      const utf8Len = dv.getUint32(o, true); o += 4;
      if (utf8Len > MAX_TEXTBOX_UTF8_BYTES || length < 67 + utf8Len) {
        throw new Error('TextBox UTF-8 truncado.');
      }
      const text = textDecoder.decode(data.subarray(o, o + utf8Len));
      textBoxes.push({
        id: bigIntsToUuid(msb, lsb),
        color: { mode: colorMode, literalArgb },
        fontSizePt: Number.isFinite(fontSizePt) ? fontSizePt : 16,
        opacity: Number.isFinite(opacity) ? opacity : 1.0,
        createdAtMs,
        x, y, maxWidthPt, cachedHeightPt, flags, text
      });
    } else {
      preservedUnknownTlvs.push({ type, payload: data.slice(o, blockEnd) });
    }
    o = blockEnd;
  }

  return { strokes, fills, textBoxes, preservedUnknownTlvs };
}
