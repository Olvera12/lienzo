/**
 * Exportador PNG, PDF y generador de portadas dibujadas 3:4 (540×720) 100 % offline en JS puro.
 * Cero dependencias externas: genera un documento PDF 1.7 válido con JPEG incrustado de alta nitidez
 * respetando límites seguros de RAM para Safari iPadOS.
 */

import { TemplateType } from './codec-lnz1.js';
import { computePageBounds, isPageEmpty, renderPageToCanvas } from './geometry.js';

const MAX_EXPORT_SIDE_PX = 4096;
const MAX_EXPORT_PIXELS = 12_000_000;

/** Renderiza una página dibujada a portada vertical 3:4 (540×720 JPEG 86 %). */
export function renderPageToCoverDataUrl(page) {
  if (!page || isPageEmpty(page)) return null;
  const b = computePageBounds(page);
  if (!b) return null;

  const W = 540, H = 720;
  const margin = 28;
  const contentW = Math.max(96, (b.maxX - b.minX) + margin * 2);
  const contentH = Math.max(96, (b.maxY - b.minY) + margin * 2);
  const targetAspect = W / H;
  let frameW = contentW, frameH = contentH;
  if (contentW / contentH > targetAspect) frameH = contentW / targetAspect;
  else frameW = contentH * targetAspect;

  const cx = (b.minX + b.maxX) * 0.5;
  const cy = (b.minY + b.maxY) * 0.5;
  const minX = cx - frameW * 0.5;
  const minY = cy - frameH * 0.5;
  const pxPerPt = W / frameW;

  const canvas = document.createElement('canvas');
  canvas.width = W;
  canvas.height = H;
  const ctx = canvas.getContext('2d');
  renderPageToCanvas(ctx, page, minX, minY, pxPerPt, W, H, {
    includeTemplate: page.template !== TemplateType.BLANK,
    forcePrintableLight: false
  });
  return canvas.toDataURL('image/jpeg', 0.86);
}

/** Exporta la página actual como PNG o PDF y dispara la descarga / hoja de compartir en iPadOS. */
export async function exportPageMedia(page, viewRect, options, baseFileName) {
  let bounds;
  if (options.exportCurrentViewOnly || isPageEmpty(page)) {
    bounds = viewRect || { minX: 0, minY: 0, maxX: 595, maxY: 842 };
  } else {
    const cb = computePageBounds(page);
    bounds = { minX: cb.minX - 36, minY: cb.minY - 36, maxX: cb.maxX + 36, maxY: cb.maxY + 36 };
  }

  const worldW = Math.max(72, bounds.maxX - bounds.minX);
  const worldH = Math.max(72, bounds.maxY - bounds.minY);
  let scale = 2.4;
  if (worldW * scale > MAX_EXPORT_SIDE_PX || worldH * scale > MAX_EXPORT_SIDE_PX) {
    scale *= Math.min(MAX_EXPORT_SIDE_PX / (worldW * scale), MAX_EXPORT_SIDE_PX / (worldH * scale));
  }
  if ((worldW * scale) * (worldH * scale) > MAX_EXPORT_PIXELS) {
    scale *= Math.sqrt(MAX_EXPORT_PIXELS / ((worldW * scale) * (worldH * scale)));
  }

  const bmpW = Math.max(64, Math.ceil(worldW * scale));
  const bmpH = Math.max(64, Math.ceil(worldH * scale));

  const canvas = document.createElement('canvas');
  canvas.width = bmpW;
  canvas.height = bmpH;
  const ctx = canvas.getContext('2d');
  renderPageToCanvas(ctx, page, bounds.minX, bounds.minY, scale, bmpW, bmpH, {
    includeTemplate: options.includeTemplate,
    forcePrintableLight: options.printableLightBackground
  });

  if (!options.isPdf) {
    const blob = await new Promise((res) => canvas.toBlob(res, 'image/png'));
    downloadBlob(blob, `${baseFileName}.png`);
    return;
  }

  // Empaquetar PDF 1.7 limpio (≤ 14400 pt) con imagen JPEG de alta calidad.
  const jpegUrl = canvas.toDataURL('image/jpeg', 0.92);
  const jpegBin = atob(jpegUrl.slice(jpegUrl.indexOf(',') + 1));
  const jpegBytes = new Uint8Array(jpegBin.length);
  for (let i = 0; i < jpegBin.length; i++) jpegBytes[i] = jpegBin.charCodeAt(i);

  let pdfW = worldW, pdfH = worldH;
  if (pdfW > 14400 || pdfH > 14400) {
    const f = Math.min(14400 / pdfW, 14400 / pdfH);
    pdfW *= f; pdfH *= f;
  }
  const pdfBytes = buildSinglePagePdf(jpegBytes, bmpW, bmpH, Math.round(pdfW), Math.round(pdfH));
  downloadBlob(new Blob([pdfBytes], { type: 'application/pdf' }), `${baseFileName}.pdf`);
}

function buildSinglePagePdf(jpegBytes, imgW, imgH, pageW, pageH) {
  const enc = new TextEncoder();
  const parts = [];
  const offsets = [0];
  let len = 0;
  const pushStr = (s) => { const b = enc.encode(s); parts.push(b); len += b.length; };
  const pushBytes = (b) => { parts.push(b); len += b.length; };

  pushStr('%PDF-1.7\n%\xFF\xFF\xFF\xFF\n');

  offsets.push(len);
  pushStr('1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n');

  offsets.push(len);
  pushStr('2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n');

  offsets.push(len);
  pushStr(`3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${pageW} ${pageH}] /Resources << /XObject << /Im0 4 0 R >> >> /Contents 5 0 R >>\nendobj\n`);

  offsets.push(len);
  pushStr(`4 0 obj\n<< /Type /XObject /Subtype /Image /Width ${imgW} /Height ${imgH} /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpegBytes.length} >>\nstream\n`);
  pushBytes(jpegBytes);
  pushStr('\nendstream\nendobj\n');

  const content = `q ${pageW} 0 0 ${pageH} 0 0 cm /Im0 Do Q\n`;
  offsets.push(len);
  pushStr(`5 0 obj\n<< /Length ${content.length} >>\nstream\n${content}endstream\nendobj\n`);

  const xrefPos = len;
  pushStr(`xref\n0 6\n0000000000 65535 f \n`);
  for (let i = 1; i <= 5; i++) {
    pushStr(`${String(offsets[i]).padStart(10, '0')} 00000 n \n`);
  }
  pushStr(`trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n${xrefPos}\n%%EOF`);

  const out = new Uint8Array(len);
  let pos = 0;
  for (const p of parts) { out.set(p, pos); pos += p.length; }
  return out;
}

export function downloadBlob(blob, filename) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 4000);
}
