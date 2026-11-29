/**
 * Empaquetador y desempacador ZIP ligero en JS puro (sin dependencias externas) para respaldos .lienzo.
 * - Soporta lectura de archivos STORE (0) y DEFLATE (8) usando DecompressionStream nativo de Safari/Chrome.
 * - Escribe ZIP estándar (STORE + CRC32) 100 % compatible con java.util.zip.ZipInputStream en Android/HarmonyOS.
 * - Aplica defensas estrictas anti Zip-Slip, máximo 256 entradas y tope de 50 MB descomprimidos.
 */

import { crc32 } from './codec-lnz1.js';

const MAX_ENTRIES = 256;
const MAX_UNCOMPRESSED = 50 * 1024 * 1024;
const enc = new TextEncoder();
const dec = new TextDecoder('utf-8');

/** Empaqueta un mapa { "ruta/archivo": Uint8Array } en un archivo ZIP válido. */
export function buildZip(filesMap) {
  const entries = [];
  let offset = 0;

  for (const [name, rawData] of Object.entries(filesMap)) {
    const data = rawData instanceof Uint8Array ? rawData : new Uint8Array(rawData);
    const nameBytes = enc.encode(name);
    const crc = crc32(data);

    // Local File Header (30 B + filename)
    const lfh = new Uint8Array(30 + nameBytes.length);
    const ldv = new DataView(lfh.buffer);
    ldv.setUint32(0, 0x04034b50, true);
    ldv.setUint16(4, 20, true);      // versión 2.0
    ldv.setUint16(6, 0x0800, true);  // UTF-8 filename flag
    ldv.setUint16(8, 0, true);       // método STORE
    ldv.setUint16(10, 0, true);
    ldv.setUint16(12, 0, true);
    ldv.setUint32(14, crc, true);
    ldv.setUint32(18, data.length, true);
    ldv.setUint32(22, data.length, true);
    ldv.setUint16(26, nameBytes.length, true);
    ldv.setUint16(28, 0, true);
    lfh.set(nameBytes, 30);

    entries.push({ nameBytes, crc, size: data.length, offset, lfh, data });
    offset += lfh.length + data.length;
  }

  // Central Directory
  const cdParts = [];
  let cdSize = 0;
  for (const e of entries) {
    const cd = new Uint8Array(46 + e.nameBytes.length);
    const cdv = new DataView(cd.buffer);
    cdv.setUint32(0, 0x02014b50, true);
    cdv.setUint16(4, 20, true);
    cdv.setUint16(6, 20, true);
    cdv.setUint16(8, 0x0800, true);
    cdv.setUint16(10, 0, true);
    cdv.setUint16(12, 0, true);
    cdv.setUint16(14, 0, true);
    cdv.setUint32(16, e.crc, true);
    cdv.setUint32(20, e.size, true);
    cdv.setUint32(24, e.size, true);
    cdv.setUint16(28, e.nameBytes.length, true);
    cdv.setUint16(30, 0, true);
    cdv.setUint16(32, 0, true);
    cdv.setUint16(34, 0, true);
    cdv.setUint16(36, 0, true);
    cdv.setUint32(38, 0, true);
    cdv.setUint32(42, e.offset, true);
    cd.set(e.nameBytes, 46);
    cdParts.push(cd);
    cdSize += cd.length;
  }

  // End of Central Directory (22 B)
  const eocd = new Uint8Array(22);
  const edv = new DataView(eocd.buffer);
  edv.setUint32(0, 0x06054b50, true);
  edv.setUint16(4, 0, true);
  edv.setUint16(6, 0, true);
  edv.setUint16(8, entries.length, true);
  edv.setUint16(10, entries.length, true);
  edv.setUint32(12, cdSize, true);
  edv.setUint32(16, offset, true);
  edv.setUint16(20, 0, true);

  const out = new Uint8Array(offset + cdSize + 22);
  let pos = 0;
  for (const e of entries) {
    out.set(e.lfh, pos); pos += e.lfh.length;
    out.set(e.data, pos); pos += e.data.length;
  }
  for (const cd of cdParts) {
    out.set(cd, pos); pos += cd.length;
  }
  out.set(eocd, pos);
  return out;
}

async function inflateRawBytes(compressed) {
  if (typeof DecompressionStream === 'undefined') {
    throw new Error('Este navegador no soporta DecompressionStream (deflate-raw).');
  }
  const ds = new DecompressionStream('deflate-raw');
  const writer = ds.writable.getWriter();
  writer.write(compressed);
  writer.close();
  const reader = ds.readable.getReader();
  const chunks = [];
  let total = 0;
  while (true) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.length;
    if (total > MAX_UNCOMPRESSED) throw new Error('Archivo .lienzo supera 50 MB descomprimidos.');
    chunks.push(value);
  }
  const out = new Uint8Array(total);
  let p = 0;
  for (const c of chunks) {
    out.set(c, p);
    p += c.length;
  }
  return out;
}

/** Extrae un ZIP .lienzo leyendo el Central Directory (soporta Data Descriptors de Java ZipOutputStream). */
export async function parseZip(rawBytes) {
  const data = rawBytes instanceof Uint8Array ? rawBytes : new Uint8Array(rawBytes);
  const dv = new DataView(data.buffer, data.byteOffset, data.byteLength);

  // Buscar firma EOCD (0x06054b50) desde el final del archivo.
  let eocdPos = -1;
  const minScan = Math.max(0, data.length - 65558);
  for (let i = data.length - 22; i >= minScan; i--) {
    if (dv.getUint32(i, true) === 0x06054b50) {
      eocdPos = i;
      break;
    }
  }
  if (eocdPos < 0) throw new Error('Archivo ZIP .lienzo inválido (sin EOCD).');

  const totalEntries = dv.getUint16(eocdPos + 10, true);
  const cdOffset = dv.getUint32(eocdPos + 16, true);
  if (totalEntries > MAX_ENTRIES) throw new Error('Demasiadas entradas en .lienzo.');

  const files = {};
  let totalUncompressed = 0;
  let o = cdOffset;

  for (let i = 0; i < totalEntries; i++) {
    if (o + 46 > data.length || dv.getUint32(o, true) !== 0x02014b50) {
      throw new Error('Central Directory corrupto en .lienzo.');
    }
    const method = dv.getUint16(o + 10, true);
    const expectedCrc = dv.getUint32(o + 16, true);
    const compSize = dv.getUint32(o + 20, true);
    const uncompSize = dv.getUint32(o + 24, true);
    const nameLen = dv.getUint16(o + 28, true);
    const extraLen = dv.getUint16(o + 30, true);
    const commentLen = dv.getUint16(o + 32, true);
    const localOffset = dv.getUint32(o + 42, true);

    const name = dec.decode(data.subarray(o + 46, o + 46 + nameLen));
    o += 46 + nameLen + extraLen + commentLen;

    // Validación estricta anti Zip-Slip.
    if (!name || name.includes('\\') || name.includes('..') || name.startsWith('/')) {
      throw new Error('Ruta insegura bloqueada en .lienzo: ' + name);
    }
    if (name.endsWith('/')) continue;

    totalUncompressed += uncompSize;
    if (totalUncompressed > MAX_UNCOMPRESSED) {
      throw new Error('Archivo .lienzo supera 50 MB.');
    }

    if (localOffset + 30 > data.length || dv.getUint32(localOffset, true) !== 0x04034b50) {
      throw new Error('Local header corrupto en .lienzo.');
    }
    const lNameLen = dv.getUint16(localOffset + 26, true);
    const lExtraLen = dv.getUint16(localOffset + 28, true);
    const dataStart = localOffset + 30 + lNameLen + lExtraLen;
    const compSlice = data.subarray(dataStart, dataStart + compSize);

    let plain;
    if (method === 0) {
      plain = compSlice.slice();
    } else if (method === 8) {
      plain = await inflateRawBytes(compSlice);
    } else {
      throw new Error('Método ZIP no soportado: ' + method);
    }
    if (crc32(plain) !== expectedCrc) {
      throw new Error('CRC32 inválido en entrada ZIP: ' + name);
    }
    files[name] = plain;
  }

  return files;
}
