/**
 * Repositorio 100 % offline en IndexedDB + preferencias locales + importación/exportación .lienzo.
 * Compatible con manifest.json, meta.json, elements.bin (LNZ1) y cover.jpg de Android/HarmonyOS v1.2.
 */

import {
  ACCENT_AMBER, ACCENT_MOSS, ACCENT_SLATE_INDIGO, ACCENT_TERRACOTTA,
  CellSizePreset, ColorMode, CoverMode, TemplateType, ThemeId,
  decodePageLnz1, encodePageLnz1, newUuid
} from './codec-lnz1.js';
import { buildZip, parseZip } from './zip-lite.js';

const DB_NAME = 'lienzo_pwa_db_v1';
const DB_VERSION = 1;
const PREFS_KEY = 'lienzo_pwa_prefs_v1';

export const PillAnchor = Object.freeze({
  TOP_DOCKED: 0,
  TOP_LEFT: 1,
  TOP_RIGHT: 2,
  BOTTOM_LEFT: 3,
  BOTTOM_RIGHT: 4
});

const DEFAULT_PREFS = {
  fingerLock: true,
  smartShapes: true,
  precisionEraser: true,
  pillAnchor: PillAnchor.TOP_RIGHT,
  penWidthPt: 2.5,
  pencilWidthPt: 3.2,
  highlighterWidthPt: 13.0,
  highlighterOpacity: 0.36,
  eraserRadiusPt: 11.0,
  textFontSizePt: 16.0,
  onboardingSeen: false,
  recentColors: [
    { mode: ColorMode.ADAPTIVE_PRIMARY, literalArgb: 0 },
    { mode: ColorMode.LITERAL_ARGB, literalArgb: ACCENT_TERRACOTTA },
    { mode: ColorMode.LITERAL_ARGB, literalArgb: ACCENT_MOSS },
    { mode: ColorMode.LITERAL_ARGB, literalArgb: ACCENT_AMBER },
    { mode: ColorMode.LITERAL_ARGB, literalArgb: ACCENT_SLATE_INDIGO }
  ]
};

export function loadPrefs() {
  try {
    const raw = localStorage.getItem(PREFS_KEY);
    if (!raw) return structuredClone(DEFAULT_PREFS);
    const parsed = JSON.parse(raw);
    return {
      ...structuredClone(DEFAULT_PREFS),
      ...parsed,
      recentColors: Array.isArray(parsed.recentColors) && parsed.recentColors.length >= 4
        ? parsed.recentColors.slice(0, 6)
        : structuredClone(DEFAULT_PREFS.recentColors)
    };
  } catch {
    return structuredClone(DEFAULT_PREFS);
  }
}

export function savePrefs(prefs) {
  try {
    localStorage.setItem(PREFS_KEY, JSON.stringify(prefs));
  } catch {
    // Ignorar cuota llena en modo privado.
  }
}

export function recordRecentColor(prefs, token) {
  const key = (c) => c.mode === ColorMode.ADAPTIVE_PRIMARY ? 'ADAPTIVE' : `LIT:${c.literalArgb | 0}`;
  const tk = key(token);
  const filtered = prefs.recentColors.filter((c) => key(c) !== tk);
  filtered.unshift({ mode: token.mode, literalArgb: token.literalArgb | 0 });
  prefs.recentColors = filtered.slice(0, 6);
  savePrefs(prefs);
}

// ---- Capa IndexedDB ----

let dbPromise = null;

function openDb() {
  if (dbPromise) return dbPromise;
  dbPromise = new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, DB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains('notebooks')) {
        db.createObjectStore('notebooks', { keyPath: 'notebookId' });
      }
      if (!db.objectStoreNames.contains('pages')) {
        db.createObjectStore('pages', { keyPath: 'key' });
      }
      if (!db.objectStoreNames.contains('covers')) {
        db.createObjectStore('covers', { keyPath: 'notebookId' });
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
  return dbPromise;
}

function idbTx(storeNames, mode, fn) {
  return openDb().then((db) => new Promise((resolve, reject) => {
    const tx = db.transaction(storeNames, mode);
    let result;
    try {
      result = fn(tx);
    } catch (e) {
      reject(e);
      return;
    }
    tx.oncomplete = () => resolve(result);
    tx.onerror = () => reject(tx.error);
    tx.onabort = () => reject(tx.error || new Error('Transacción IndexedDB abortada'));
  }));
}

function idbReq(request) {
  return new Promise((resolve, reject) => {
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
}

export function createEmptyPage(pageId, theme = ThemeId.CHARCOAL_DARK, template = TemplateType.KANJI_GRID) {
  return {
    pageId,
    geometryMode: 0,
    template,
    cellSize: CellSizePreset.MEDIUM,
    theme,
    backgroundTintArgb: 0,
    camX: 0,
    camY: 0,
    zoom: 1.0,
    updatedAtMs: Date.now(),
    strokes: [],
    fills: [],
    textBoxes: [],
    preservedUnknownTlvs: []
  };
}

export async function listNotebooks() {
  const db = await openDb();
  const tx = db.transaction('notebooks', 'readonly');
  const all = await idbReq(tx.objectStore('notebooks').getAll());
  all.sort((a, b) => (b.updatedAtMs || 0) - (a.updatedAtMs || 0));
  return all;
}

export async function getNotebook(notebookId) {
  const db = await openDb();
  const tx = db.transaction('notebooks', 'readonly');
  return idbReq(tx.objectStore('notebooks').get(notebookId));
}

export async function createNotebook(title, theme, template, coverChoice) {
  const now = Date.now();
  const notebookId = newUuid();
  const withBlankCover = coverChoice === CoverMode.DRAWN;
  const page1Id = newUuid();
  const pageOrder = [page1Id];
  const pagesToSave = [
    createEmptyPage(page1Id, theme, withBlankCover ? TemplateType.BLANK : template)
  ];
  if (withBlankCover) {
    const page2Id = newUuid();
    pageOrder.push(page2Id);
    pagesToSave.push(createEmptyPage(page2Id, theme, template));
  }

  const meta = {
    notebookId,
    title: (title || '').trim(),
    createdAtMs: now,
    updatedAtMs: now,
    coverTheme: theme,
    coverTemplate: template,
    coverMode: CoverMode.NONE,
    dedicatedCoverPage: withBlankCover,
    pageOrder
  };

  await idbTx(['notebooks', 'pages'], 'readwrite', (tx) => {
    tx.objectStore('notebooks').put(meta);
    const pStore = tx.objectStore('pages');
    for (const p of pagesToSave) {
      pStore.put({ key: `${notebookId}:${p.pageId}`, notebookId, pageId: p.pageId, meta: pageMetaOnly(p), bin: encodePageLnz1(p) });
    }
  });
  return meta;
}

export async function renameNotebook(meta, newTitle) {
  meta.title = newTitle.trim();
  meta.updatedAtMs = Date.now();
  await idbTx(['notebooks'], 'readwrite', (tx) => {
    tx.objectStore('notebooks').put(meta);
  });
}

export async function deleteNotebook(notebookId) {
  const db = await openDb();
  const nb = await getNotebook(notebookId);
  await idbTx(['notebooks', 'pages', 'covers'], 'readwrite', (tx) => {
    tx.objectStore('notebooks').delete(notebookId);
    tx.objectStore('covers').delete(notebookId);
    const pStore = tx.objectStore('pages');
    if (nb && Array.isArray(nb.pageOrder)) {
      for (const pid of nb.pageOrder) pStore.delete(`${notebookId}:${pid}`);
    }
  });
}

export async function addPage(meta, inheritPage) {
  const newId = newUuid();
  const page = createEmptyPage(
    newId,
    inheritPage ? inheritPage.theme : meta.coverTheme,
    inheritPage ? inheritPage.template : meta.coverTemplate
  );
  if (inheritPage) page.cellSize = inheritPage.cellSize;
  meta.pageOrder.push(newId);
  meta.updatedAtMs = Date.now();
  await idbTx(['notebooks', 'pages'], 'readwrite', (tx) => {
    tx.objectStore('notebooks').put(meta);
    tx.objectStore('pages').put({ key: `${meta.notebookId}:${newId}`, notebookId: meta.notebookId, pageId: newId, meta: pageMetaOnly(page), bin: encodePageLnz1(page) });
  });
  return page;
}

export async function deletePage(meta, pageId) {
  if (meta.pageOrder.length <= 1) return false;
  meta.pageOrder = meta.pageOrder.filter((id) => id !== pageId);
  meta.updatedAtMs = Date.now();
  await idbTx(['notebooks', 'pages'], 'readwrite', (tx) => {
    tx.objectStore('notebooks').put(meta);
    tx.objectStore('pages').delete(`${meta.notebookId}:${pageId}`);
  });
  return true;
}

export async function loadPage(notebookId, pageId) {
  const db = await openDb();
  const tx = db.transaction('pages', 'readonly');
  const rec = await idbReq(tx.objectStore('pages').get(`${notebookId}:${pageId}`));
  if (!rec) return createEmptyPage(pageId);
  const p = { ...createEmptyPage(pageId), ...(rec.meta || {}), pageId };
  if (rec.bin) {
    try {
      const payload = decodePageLnz1(rec.bin);
      p.strokes = payload.strokes;
      p.fills = payload.fills;
      p.textBoxes = payload.textBoxes;
      p.preservedUnknownTlvs = payload.preservedUnknownTlvs;
    } catch (err) {
      console.error('Error al decodificar elements.bin:', err);
    }
  }
  return p;
}

export async function savePage(meta, page) {
  const now = Date.now();
  page.updatedAtMs = now;
  meta.updatedAtMs = now;
  if (meta.pageOrder[0] === page.pageId && !meta.dedicatedCoverPage) {
    meta.coverTheme = page.theme;
    meta.coverTemplate = page.template;
  }
  const bin = encodePageLnz1(page);
  await idbTx(['notebooks', 'pages'], 'readwrite', (tx) => {
    tx.objectStore('notebooks').put(meta);
    tx.objectStore('pages').put({
      key: `${meta.notebookId}:${page.pageId}`,
      notebookId: meta.notebookId,
      pageId: page.pageId,
      meta: pageMetaOnly(page),
      bin
    });
  });
}

function pageMetaOnly(p) {
  return {
    pageId: p.pageId,
    geometryMode: p.geometryMode || 0,
    template: p.template,
    cellSize: p.cellSize,
    theme: p.theme,
    backgroundTintArgb: p.backgroundTintArgb || 0,
    camX: p.camX || 0,
    camY: p.camY || 0,
    zoom: p.zoom || 1.0,
    updatedAtMs: p.updatedAtMs || Date.now()
  };
}

// ---- Portadas 3:4 (540×720 JPEG) ----

export async function getCoverDataUrl(notebookId) {
  const db = await openDb();
  const tx = db.transaction('covers', 'readonly');
  const rec = await idbReq(tx.objectStore('covers').get(notebookId));
  return rec ? rec.dataUrl : null;
}

export async function listAllCoversMap() {
  const db = await openDb();
  const tx = db.transaction('covers', 'readonly');
  const all = await idbReq(tx.objectStore('covers').getAll());
  const map = new Map();
  for (const r of all) map.set(r.notebookId, r.dataUrl);
  return map;
}

export async function saveCoverDataUrl(meta, dataUrl, mode) {
  meta.coverMode = mode;
  meta.updatedAtMs = Date.now();
  await idbTx(['notebooks', 'covers'], 'readwrite', (tx) => {
    tx.objectStore('notebooks').put(meta);
    tx.objectStore('covers').put({ notebookId: meta.notebookId, dataUrl, updatedAtMs: meta.updatedAtMs });
  });
}

export async function clearCover(meta) {
  meta.coverMode = CoverMode.NONE;
  meta.updatedAtMs = Date.now();
  await idbTx(['notebooks', 'covers'], 'readwrite', (tx) => {
    tx.objectStore('notebooks').put(meta);
    tx.objectStore('covers').delete(meta.notebookId);
  });
}

/** Recorta cualquier imagen del dispositivo a proporción vertical 3:4 (540×720 JPEG 86 %). */
export function cropImageFileToCoverDataUrl(file) {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      try {
        const W = 540, H = 720;
        const targetAspect = W / H;
        const srcAspect = img.naturalWidth / img.naturalHeight;
        let sx = 0, sy = 0, sw = img.naturalWidth, sh = img.naturalHeight;
        if (srcAspect > targetAspect) {
          sw = Math.round(img.naturalHeight * targetAspect);
          sx = Math.round((img.naturalWidth - sw) / 2);
        } else {
          sh = Math.round(img.naturalWidth / targetAspect);
          sy = Math.round((img.naturalHeight - sh) / 2);
        }
        const c = document.createElement('canvas');
        c.width = W; c.height = H;
        const ctx = c.getContext('2d');
        ctx.drawImage(img, sx, sy, sw, sh, 0, 0, W, H);
        resolve(c.toDataURL('image/jpeg', 0.86));
      } catch (e) {
        reject(e);
      } finally {
        URL.revokeObjectURL(url);
      }
    };
    img.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error('Imagen inválida'));
    };
    img.src = url;
  });
}

// ---- Respaldos portables .lienzo (100 % compatibles con Android/HarmonyOS) ----

function dataUrlToBytes(dataUrl) {
  const comma = dataUrl.indexOf(',');
  if (comma < 0) return null;
  const binStr = atob(dataUrl.slice(comma + 1));
  const out = new Uint8Array(binStr.length);
  for (let i = 0; i < binStr.length; i++) out[i] = binStr.charCodeAt(i);
  return out;
}

function bytesToJpegDataUrl(bytes) {
  let bin = '';
  const chunk = 8192;
  for (let i = 0; i < bytes.length; i += chunk) {
    bin += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return 'data:image/jpeg;base64,' + btoa(bin);
}

const encUtf8 = new TextEncoder();
const decUtf8 = new TextDecoder('utf-8');

export async function exportNotebookLienzoBytes(notebookId) {
  const meta = await getNotebook(notebookId);
  if (!meta) throw new Error('Libreta no encontrada.');

  const manifest = {
    formatMajor: 1,
    formatMinor: 1,
    minReaderVersion: 1,
    notebookId: meta.notebookId,
    title: meta.title,
    createdAtMs: meta.createdAtMs,
    updatedAtMs: meta.updatedAtMs,
    coverTheme: meta.coverTheme,
    coverTemplate: meta.coverTemplate,
    coverMode: meta.coverMode || CoverMode.NONE,
    dedicatedCoverPage: !!meta.dedicatedCoverPage,
    pageOrder: meta.pageOrder
  };

  const files = {};
  files['manifest.json'] = encUtf8.encode(JSON.stringify(manifest, null, 2));

  const coverUrl = await getCoverDataUrl(notebookId);
  if (coverUrl) {
    const coverBytes = dataUrlToBytes(coverUrl);
    if (coverBytes) files['cover.jpg'] = coverBytes;
  }

  for (const pid of meta.pageOrder) {
    const page = await loadPage(notebookId, pid);
    files[`pages/${pid}/meta.json`] = encUtf8.encode(JSON.stringify(pageMetaOnly(page)));
    files[`pages/${pid}/elements.bin`] = encodePageLnz1(page);
  }

  return buildZip(files);
}

export async function importNotebookLienzoBytes(zipBytes) {
  const files = await parseZip(zipBytes);
  const mfBytes = files['manifest.json'];
  if (!mfBytes) throw new Error('El archivo .lienzo no contiene manifest.json.');
  const parsed = JSON.parse(decUtf8.decode(mfBytes));
  if (!parsed || !Array.isArray(parsed.pageOrder) || parsed.pageOrder.length === 0) {
    throw new Error('manifest.json inválido.');
  }

  // Evitar colisiones con libretas existentes.
  let finalId = parsed.notebookId || newUuid();
  const exists = await getNotebook(finalId);
  if (exists) finalId = newUuid();

  const meta = {
    notebookId: finalId,
    title: parsed.title || 'Imported',
    createdAtMs: parsed.createdAtMs || Date.now(),
    updatedAtMs: Date.now(),
    coverTheme: parsed.coverTheme ?? ThemeId.CHARCOAL_DARK,
    coverTemplate: parsed.coverTemplate ?? TemplateType.KANJI_GRID,
    coverMode: parsed.coverMode ?? CoverMode.NONE,
    dedicatedCoverPage: !!parsed.dedicatedCoverPage,
    pageOrder: parsed.pageOrder
  };

  const pageRecords = [];
  for (const pid of meta.pageOrder) {
    const pMetaBytes = files[`pages/${pid}/meta.json`];
    const pBin = files[`pages/${pid}/elements.bin`];
    const pMeta = pMetaBytes ? JSON.parse(decUtf8.decode(pMetaBytes)) : pageMetaOnly(createEmptyPage(pid));
    // Validar CRC32 de elements.bin antes de aceptar.
    if (pBin) decodePageLnz1(pBin);
    pageRecords.push({
      key: `${finalId}:${pid}`,
      notebookId: finalId,
      pageId: pid,
      meta: pMeta,
      bin: pBin || encodePageLnz1(createEmptyPage(pid))
    });
  }

  const coverBytes = files['cover.jpg'];
  const coverUrl = coverBytes ? bytesToJpegDataUrl(coverBytes) : null;

  await idbTx(['notebooks', 'pages', 'covers'], 'readwrite', (tx) => {
    tx.objectStore('notebooks').put(meta);
    const pStore = tx.objectStore('pages');
    for (const r of pageRecords) pStore.put(r);
    if (coverUrl) {
      tx.objectStore('covers').put({ notebookId: finalId, dataUrl: coverUrl, updatedAtMs: meta.updatedAtMs });
    }
  });
  return meta;
}
