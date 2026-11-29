/**
 * Motor geométrico y de renderizado vectorial compartido de LienzoApp PWA (v1.2).
 *
 * Orden de capas Z canónico idéntico a Android/HarmonyOS:
 * Z0 Fondo + tinte reversible -> Z1 Plantilla LOD -> Z2 FillRegion -> Z3 Resaltador -> Z4 Pluma/Lápiz -> Z5 TextBox.
 * Incluye: curva de presión calmada M1b, grano grafito determinista anclado al mundo, borrador
 * dinámico de precisión (corte de polilínea), Smart Shapes (5 figuras), Relleno vectorial y Lazo.
 */

import {
  CellSizePreset, ColorMode, TemplateType, ThemeId, THEME_BG_HEX, ToolType,
  argbToCss, newUuid, resolveColorArgb
} from './codec-lnz1.js';

// ---- Curva de presión calmada (M1b: 0.38x a 1.46x, sin exageración) ----
export function pressureMultiplier(p) {
  const clamped = Math.max(0.05, Math.min(1.0, p || 0.5));
  return 0.38 + Math.pow(clamped, 0.85) * 1.08;
}

// ---- Grano procedural determinista 128×128 para Lápiz grafito (anclado al mundo) ----
const GRAIN_SIZE = 128;
const GRAIN_CACHE = new Map();

function getPencilPattern(ctx, argb) {
  const key = argb | 0;
  let canvas = GRAIN_CACHE.get(key);
  if (!canvas) {
    canvas = document.createElement('canvas');
    canvas.width = GRAIN_SIZE;
    canvas.height = GRAIN_SIZE;
    const gctx = canvas.getContext('2d');
    const img = gctx.createImageData(GRAIN_SIZE, GRAIN_SIZE);
    const d = img.data;
    const r = (argb >>> 16) & 0xFF;
    const g = (argb >>> 8) & 0xFF;
    const b = argb & 0xFF;
    // PRNG determinista xorshift32 (mismo aspecto siempre).
    let seed = 0x51a7c3d1;
    for (let i = 0; i < GRAIN_SIZE * GRAIN_SIZE; i++) {
      seed ^= seed << 13;
      seed ^= seed >>> 17;
      seed ^= seed << 5;
      const v = (seed >>> 0) / 4294967295;
      const alpha = v > 0.28 ? Math.round((0.45 + 0.55 * v) * 235) : Math.round(v * 90);
      const o = i * 4;
      d[o] = r; d[o + 1] = g; d[o + 2] = b; d[o + 3] = alpha;
    }
    gctx.putImageData(img, 0, 0);
    if (GRAIN_CACHE.size > 24) GRAIN_CACHE.clear();
    GRAIN_CACHE.set(key, canvas);
  }
  return ctx.createPattern(canvas, 'repeat');
}

// ---- Límites espaciales ----

export function computeStrokeBounds(s) {
  let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
  const pad = Math.max(2, (s.baseWidthPt || 2.5) * 0.9);
  for (let i = 0; i < s.dx.length; i++) {
    const x = s.originX + s.dx[i];
    const y = s.originY + s.dy[i];
    if (x < minX) minX = x;
    if (y < minY) minY = y;
    if (x > maxX) maxX = x;
    if (y > maxY) maxY = y;
  }
  if (!Number.isFinite(minX)) return null;
  return { minX: minX - pad, minY: minY - pad, maxX: maxX + pad, maxY: maxY + pad };
}

export function computeFillBounds(f) {
  let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
  for (let i = 0; i < f.dx.length; i++) {
    const x = f.originX + f.dx[i];
    const y = f.originY + f.dy[i];
    if (x < minX) minX = x;
    if (y < minY) minY = y;
    if (x > maxX) maxX = x;
    if (y > maxY) maxY = y;
  }
  if (!Number.isFinite(minX)) return null;
  return { minX, minY, maxX, maxY };
}

export function computePageBounds(page) {
  let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
  const expand = (b) => {
    if (!b) return;
    if (b.minX < minX) minX = b.minX;
    if (b.minY < minY) minY = b.minY;
    if (b.maxX > maxX) maxX = b.maxX;
    if (b.maxY > maxY) maxY = b.maxY;
  };
  for (const s of page.strokes || []) expand(computeStrokeBounds(s));
  for (const f of page.fills || []) expand(computeFillBounds(f));
  for (const tb of page.textBoxes || []) {
    expand({
      minX: tb.x,
      minY: tb.y,
      maxX: tb.x + (tb.maxWidthPt || 240),
      maxY: tb.y + (tb.cachedHeightPt || 32)
    });
  }
  if (!Number.isFinite(minX)) return null;
  return { minX, minY, maxX, maxY };
}

export function isPageEmpty(page) {
  return (!page.strokes || page.strokes.length === 0)
    && (!page.fills || page.fills.length === 0)
    && (!page.textBoxes || page.textBoxes.length === 0);
}

// ---- Renderizado vectorial compartido (Pantalla 120 Hz, PNG, PDF y Portada dibujada) ----

function blendHexWithArgb(hexBg, tintArgb, factor = 0.20) {
  const br = parseInt(hexBg.slice(1, 3), 16);
  const bg = parseInt(hexBg.slice(3, 5), 16);
  const bb = parseInt(hexBg.slice(5, 7), 16);
  const tr = (tintArgb >>> 16) & 0xFF;
  const tg = (tintArgb >>> 8) & 0xFF;
  const tb = tintArgb & 0xFF;
  const r = Math.round(br * (1 - factor) + tr * factor);
  const g = Math.round(bg * (1 - factor) + tg * factor);
  const b = Math.round(bb * (1 - factor) + tb * factor);
  return `rgb(${r},${g},${b})`;
}

export function drawTemplate(ctx, page, camX, camY, pxPerPt, viewW, viewH, forcePrintableLight = false) {
  const tmpl = page.template ?? TemplateType.BLANK;
  if (tmpl === TemplateType.BLANK) return;

  const isDark = !forcePrintableLight && page.theme === ThemeId.CHARCOAL_DARK;
  const majorColor = isDark ? 'rgba(236,234,228,0.20)' : 'rgba(26,26,26,0.17)';
  const minorColor = isDark ? 'rgba(236,234,228,0.12)' : 'rgba(26,26,26,0.10)';
  const dotColor = isDark ? 'rgba(236,234,228,0.30)' : 'rgba(26,26,26,0.26)';

  const minX = camX;
  const minY = camY;
  const maxX = camX + viewW / pxPerPt;
  const maxY = camY + viewH / pxPerPt;

  const lineW = Math.max(0.9, Math.min(2.0, 0.55 * pxPerPt));
  ctx.save();
  ctx.lineWidth = lineW;

  if (tmpl === TemplateType.RULED) {
    let step = 28;
    while (step * pxPerPt < 14) step *= 2;
    ctx.strokeStyle = majorColor;
    ctx.beginPath();
    const startY = Math.floor(minY / step) * step;
    for (let y = startY; y <= maxY; y += step) {
      const sy = (y - camY) * pxPerPt;
      ctx.moveTo(0, sy);
      ctx.lineTo(viewW, sy);
    }
    ctx.stroke();
  } else if (tmpl === TemplateType.GRID) {
    let step = 24;
    while (step * pxPerPt < 12) step *= 2;
    ctx.strokeStyle = majorColor;
    ctx.beginPath();
    for (let x = Math.floor(minX / step) * step; x <= maxX; x += step) {
      const sx = (x - camX) * pxPerPt;
      ctx.moveTo(sx, 0); ctx.lineTo(sx, viewH);
    }
    for (let y = Math.floor(minY / step) * step; y <= maxY; y += step) {
      const sy = (y - camY) * pxPerPt;
      ctx.moveTo(0, sy); ctx.lineTo(viewW, sy);
    }
    ctx.stroke();
  } else if (tmpl === TemplateType.DOTS) {
    let step = 24;
    while (step * pxPerPt < 14) step *= 2;
    const r = Math.max(1.0, Math.min(2.4, 0.85 * pxPerPt));
    ctx.fillStyle = dotColor;
    const startX = Math.floor(minX / step) * step;
    const startY = Math.floor(minY / step) * step;
    for (let y = startY; y <= maxY; y += step) {
      const sy = (y - camY) * pxPerPt;
      for (let x = startX; x <= maxX; x += step) {
        const sx = (x - camX) * pxPerPt;
        ctx.fillRect(sx - r, sy - r, r * 2, r * 2);
      }
    }
  } else if (tmpl === TemplateType.KANJI_GRID) {
    const cellPt = page.cellSize === CellSizePreset.SMALL ? 36 : (page.cellSize === CellSizePreset.LARGE ? 60 : 48);
    const gapPt = cellPt * 0.16;
    const pitchX = cellPt + gapPt;
    const pitchY = cellPt;
    const showCross = cellPt * pxPerPt >= 26;

    const startCol = Math.floor(minX / pitchX) - 1;
    const endCol = Math.ceil(maxX / pitchX) + 1;
    const startRow = Math.floor(minY / pitchY) - 1;
    const endRow = Math.ceil(maxY / pitchY) + 1;

    // Celdas exteriores
    ctx.strokeStyle = majorColor;
    ctx.beginPath();
    for (let col = startCol; col <= endCol; col++) {
      const x = (col * pitchX - camX) * pxPerPt;
      const cw = cellPt * pxPerPt;
      for (let row = startRow; row <= endRow; row++) {
        const y = (row * pitchY - camY) * pxPerPt;
        ctx.rect(x, y, cw, cw);
      }
    }
    ctx.stroke();

    // Cruces internas guía (LOD cuando la celda es legible).
    if (showCross) {
      ctx.strokeStyle = minorColor;
      ctx.setLineDash([Math.max(2, 2.2 * pxPerPt), Math.max(2, 2.2 * pxPerPt)]);
      ctx.beginPath();
      for (let col = startCol; col <= endCol; col++) {
        const x = (col * pitchX - camX) * pxPerPt;
        const cw = cellPt * pxPerPt;
        const midX = x + cw * 0.5;
        for (let row = startRow; row <= endRow; row++) {
          const y = (row * pitchY - camY) * pxPerPt;
          const midY = y + cw * 0.5;
          ctx.moveTo(midX, y + 2); ctx.lineTo(midX, y + cw - 2);
          ctx.moveTo(x + 2, midY); ctx.lineTo(x + cw - 2, midY);
        }
      }
      ctx.stroke();
      ctx.setLineDash([]);
    }
  }
  ctx.restore();
}

export function drawStroke(ctx, s, themeId, forcePrintableLight = false) {
  const n = s.dx.length;
  if (n <= 0) return;
  const argb = resolveColorArgb(s.color, themeId, forcePrintableLight);
  const baseW = s.baseWidthPt || 2.5;
  const alpha = s.tool === ToolType.HIGHLIGHTER ? Math.min(0.65, s.opacity || 0.36) : (s.opacity || 1.0);

  ctx.save();
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';

  if (s.tool === ToolType.HIGHLIGHTER) {
    ctx.strokeStyle = argbToCss(argb, alpha);
    ctx.lineWidth = baseW;
    ctx.beginPath();
    ctx.moveTo(s.originX + s.dx[0], s.originY + s.dy[0]);
    if (n === 1) {
      ctx.lineTo(s.originX + s.dx[0] + 0.01, s.originY + s.dy[0]);
    } else {
      for (let i = 1; i < n; i++) {
        ctx.lineTo(s.originX + s.dx[i], s.originY + s.dy[i]);
      }
    }
    ctx.stroke();
    ctx.restore();
    return;
  }

  const isPencil = s.tool === ToolType.PENCIL;
  if (isPencil) {
    const pat = getPencilPattern(ctx, argb);
    if (pat && pat.setTransform) {
      const m = new DOMMatrix().scale(51.2 / GRAIN_SIZE, 51.2 / GRAIN_SIZE);
      pat.setTransform(m);
    }
    ctx.strokeStyle = pat || argbToCss(argb, alpha * 0.85);
    ctx.fillStyle = ctx.strokeStyle;
    ctx.globalAlpha = Math.max(0.55, alpha * 0.90);
  } else {
    ctx.strokeStyle = argbToCss(argb, alpha);
    ctx.fillStyle = ctx.strokeStyle;
  }

  if (n === 1) {
    const r = Math.max(0.5, baseW * pressureMultiplier(s.pressure[0]) * 0.5);
    ctx.beginPath();
    ctx.arc(s.originX + s.dx[0], s.originY + s.dy[0], r, 0, Math.PI * 2);
    ctx.fill();
    ctx.restore();
    return;
  }

  // Segmentos suavizados con punto medio y grosor sensible a presión (calmada M1b).
  let prevX = s.originX + s.dx[0];
  let prevY = s.originY + s.dy[0];
  for (let i = 1; i < n; i++) {
    const x = s.originX + s.dx[i];
    const y = s.originY + s.dy[i];
    const pAvg = 0.5 * ((s.pressure[i - 1] ?? 0.5) + (s.pressure[i] ?? 0.5));
    ctx.lineWidth = Math.max(0.6, baseW * pressureMultiplier(pAvg));
    ctx.beginPath();
    ctx.moveTo(prevX, prevY);
    if (i < n - 1) {
      const nx = s.originX + s.dx[i + 1];
      const ny = s.originY + s.dy[i + 1];
      ctx.quadraticCurveTo(x, y, (x + nx) * 0.5, (y + ny) * 0.5);
      prevX = (x + nx) * 0.5;
      prevY = (y + ny) * 0.5;
    } else {
      ctx.lineTo(x, y);
      prevX = x;
      prevY = y;
    }
    ctx.stroke();
  }
  ctx.restore();
}

export function drawFillRegion(ctx, f, themeId, forcePrintableLight = false) {
  if (!f.dx || f.dx.length < 3) return;
  const argb = resolveColorArgb(f.color, themeId, forcePrintableLight);
  ctx.save();
  ctx.fillStyle = argbToCss(argb, f.opacity ?? 0.34);
  ctx.beginPath();
  ctx.moveTo(f.originX + f.dx[0], f.originY + f.dy[0]);
  for (let i = 1; i < f.dx.length; i++) {
    ctx.lineTo(f.originX + f.dx[i], f.originY + f.dy[i]);
  }
  ctx.closePath();
  ctx.fill('evenodd');
  ctx.restore();
}

export function measureWrappedTextLines(ctx, text, maxWidthPt, fontSizePt) {
  ctx.save();
  ctx.font = `${fontSizePt}px -apple-system, BlinkMacSystemFont, "SF Pro Text", "Segoe UI", sans-serif`;
  const paragraphs = String(text || '').split('\n');
  const lines = [];
  for (const para of paragraphs) {
    if (!para) {
      lines.push('');
      continue;
    }
    const words = para.split(/\s+/);
    let line = '';
    for (const w of words) {
      const candidate = line ? `${line} ${w}` : w;
      if (ctx.measureText(candidate).width <= maxWidthPt || !line) {
        line = candidate;
      } else {
        lines.push(line);
        line = w;
      }
    }
    if (line) lines.push(line);
  }
  ctx.restore();
  return lines;
}

export function drawTextBox(ctx, tb, themeId, forcePrintableLight = false) {
  const argb = resolveColorArgb(tb.color, themeId, forcePrintableLight);
  const fontSize = tb.fontSizePt || 16;
  const maxW = tb.maxWidthPt || 260;
  const lineH = fontSize * 1.24;
  const lines = measureWrappedTextLines(ctx, tb.text, maxW, fontSize);
  tb.cachedHeightPt = Math.max(lineH, lines.length * lineH + 4);

  ctx.save();
  ctx.fillStyle = argbToCss(argb, tb.opacity ?? 1.0);
  ctx.font = `${fontSize}px -apple-system, BlinkMacSystemFont, "SF Pro Text", "Segoe UI", sans-serif`;
  ctx.textBaseline = 'top';
  for (let i = 0; i < lines.length; i++) {
    ctx.fillText(lines[i], tb.x, tb.y + i * lineH);
  }
  ctx.restore();
}

/** Renderiza una página completa en el orden Z0..Z5 con transformación opcional de selección Lazo. */
export function renderPageToCanvas(
  ctx, page, camX, camY, pxPerPt, viewW, viewH,
  { includeTemplate = true, forcePrintableLight = false, liveStroke = null, selectionPreview = null } = {}
) {
  // Z0: Fondo + tinte reversible.
  const baseHex = forcePrintableLight
    ? THEME_BG_HEX[ThemeId.LIGHT]
    : (THEME_BG_HEX[page.theme] || THEME_BG_HEX[ThemeId.CHARCOAL_DARK]);
  ctx.fillStyle = (!forcePrintableLight && page.backgroundTintArgb)
    ? blendHexWithArgb(baseHex, page.backgroundTintArgb, 0.20)
    : baseHex;
  ctx.fillRect(0, 0, viewW, viewH);

  // Z1: Plantilla vectorial con LOD.
  if (includeTemplate) {
    drawTemplate(ctx, page, camX, camY, pxPerPt, viewW, viewH, forcePrintableLight);
  }

  const sel = selectionPreview;
  const isSelStroke = (id) => sel && sel.strokeIds.has(id);
  const isSelFill = (id) => sel && sel.fillIds.has(id);
  const isSelText = (id) => sel && sel.textIds.has(id);

  const applyWorld = () => {
    ctx.scale(pxPerPt, pxPerPt);
    ctx.translate(-camX, -camY);
  };

  // Pasada de elementos NO seleccionados
  ctx.save();
  applyWorld();

  // Z2: Rellenos
  for (const f of page.fills || []) {
    if (!isSelFill(f.id)) drawFillRegion(ctx, f, page.theme, forcePrintableLight);
  }
  // Z3: Resaltador
  for (const s of page.strokes || []) {
    if (s.tool === ToolType.HIGHLIGHTER && !isSelStroke(s.id)) drawStroke(ctx, s, page.theme, forcePrintableLight);
  }
  if (liveStroke && liveStroke.tool === ToolType.HIGHLIGHTER) {
    drawStroke(ctx, liveStroke, page.theme, forcePrintableLight);
  }
  // Z4: Pluma y Lápiz
  for (const s of page.strokes || []) {
    if ((s.tool === ToolType.PEN || s.tool === ToolType.PENCIL) && !isSelStroke(s.id)) {
      drawStroke(ctx, s, page.theme, forcePrintableLight);
    }
  }
  if (liveStroke && (liveStroke.tool === ToolType.PEN || liveStroke.tool === ToolType.PENCIL)) {
    drawStroke(ctx, liveStroke, page.theme, forcePrintableLight);
  }
  // Z5: Cajas de texto
  for (const tb of page.textBoxes || []) {
    if (!isSelText(tb.id)) drawTextBox(ctx, tb, page.theme, forcePrintableLight);
  }
  ctx.restore();

  // Elementos seleccionados con Lazo (previsualización fluida por matriz GPU).
  if (sel) {
    ctx.save();
    applyWorld();
    ctx.translate(sel.anchorX + sel.tx, sel.anchorY + sel.ty);
    ctx.scale(sel.scale, sel.scale);
    ctx.translate(-sel.anchorX, -sel.anchorY);
    for (const f of page.fills || []) {
      if (isSelFill(f.id)) drawFillRegion(ctx, f, page.theme, forcePrintableLight);
    }
    for (const s of page.strokes || []) {
      if (s.tool === ToolType.HIGHLIGHTER && isSelStroke(s.id)) drawStroke(ctx, s, page.theme, forcePrintableLight);
    }
    for (const s of page.strokes || []) {
      if ((s.tool === ToolType.PEN || s.tool === ToolType.PENCIL) && isSelStroke(s.id)) {
        drawStroke(ctx, s, page.theme, forcePrintableLight);
      }
    }
    for (const tb of page.textBoxes || []) {
      if (isSelText(tb.id)) drawTextBox(ctx, tb, page.theme, forcePrintableLight);
    }
    ctx.restore();
  }
}

// ---- Borrador dinámico (velocidad + presión) y corte preciso de polilíneas ----

export function computeDynamicEraserRadius(baseRadiusPt, speedPtPerSec, pressure) {
  const deadSpeed = 140;
  const maxSpeed = 1200;
  const normV = Math.max(0, Math.min(1, (speedPtPerSec - deadSpeed) / (maxSpeed - deadSpeed)));
  const normP = Math.max(0, Math.min(1, ((pressure || 0.5) - 0.35) / 0.65));
  const boost = 1.0 + normV * 1.65 + normV * normP * 0.95; // hasta 3.6×
  return Math.min(baseRadiusPt * 3.6, baseRadiusPt * boost);
}

function distSqPointToSegment(px, py, ax, ay, bx, by) {
  const dx = bx - ax, dy = by - ay;
  const lenSq = dx * dx + dy * dy;
  if (lenSq < 1e-9) return (px - ax) ** 2 + (py - ay) ** 2;
  const t = Math.max(0, Math.min(1, ((px - ax) * dx + (py - ay) * dy) / lenSq));
  const cx = ax + t * dx, cy = ay + t * dy;
  return (px - cx) ** 2 + (py - cy) ** 2;
}

export function hitTestStroke(s, wx, wy, radiusPt) {
  const r = radiusPt + (s.baseWidthPt || 2.5) * 0.5;
  const rSq = r * r;
  const n = s.dx.length;
  if (n === 1) {
    return (wx - (s.originX + s.dx[0])) ** 2 + (wy - (s.originY + s.dy[0])) ** 2 <= rSq;
  }
  for (let i = 1; i < n; i++) {
    const ax = s.originX + s.dx[i - 1], ay = s.originY + s.dy[i - 1];
    const bx = s.originX + s.dx[i], by = s.originY + s.dy[i];
    if (distSqPointToSegment(wx, wy, ax, ay, bx, by) <= rSq) return true;
  }
  return false;
}

/**
 * Corta un trazo por donde pasa el borrador de precisión (retorna { modified, pieces }).
 * Solo borra la parte tocada por el círculo del borrador y conserva los fragmentos intactos.
 */
export function splitStrokeByCircle(s, cx, cy, radiusPt) {
  const r = radiusPt + (s.baseWidthPt || 2.5) * 0.35;
  const rSq = r * r;
  const n = s.dx.length;
  if (!hitTestStroke(s, cx, cy, radiusPt)) {
    return { modified: false, pieces: [s] };
  }
  if (n === 1) {
    return { modified: true, pieces: [] };
  }

  // Muestreo fino si hay segmentos largos para que el corte quede exacto.
  const pts = [];
  for (let i = 0; i < n; i++) {
    const wx = s.originX + s.dx[i];
    const wy = s.originY + s.dy[i];
    const p = s.pressure[i] ?? 0.5;
    if (i > 0) {
      const prev = pts[pts.length - 1];
      const dist = Math.hypot(wx - prev.x, wy - prev.y);
      if (dist > r * 0.45) {
        const steps = Math.min(24, Math.ceil(dist / (r * 0.4)));
        for (let k = 1; k < steps; k++) {
          const t = k / steps;
          pts.push({ x: prev.x + (wx - prev.x) * t, y: prev.y + (wy - prev.y) * t, p: prev.p + (p - prev.p) * t });
        }
      }
    }
    pts.push({ x: wx, y: wy, p });
  }

  const pieces = [];
  let current = [];
  for (const pt of pts) {
    const inside = (pt.x - cx) ** 2 + (pt.y - cy) ** 2 <= rSq;
    if (!inside) {
      current.push(pt);
    } else if (current.length > 0) {
      if (current.length >= 2 || (current.length === 1 && n === 1)) {
        pieces.push(makeStrokeFromPoints(s, current));
      }
      current = [];
    }
  }
  if (current.length >= 2) {
    pieces.push(makeStrokeFromPoints(s, current));
  }
  return { modified: true, pieces };
}

function makeStrokeFromPoints(templateStroke, pts) {
  const ox = pts[0].x;
  const oy = pts[0].y;
  const dx = new Float32Array(pts.length);
  const dy = new Float32Array(pts.length);
  const pressure = new Float32Array(pts.length);
  const dtMs = new Uint16Array(pts.length);
  for (let i = 0; i < pts.length; i++) {
    dx[i] = pts[i].x - ox;
    dy[i] = pts[i].y - oy;
    pressure[i] = pts[i].p;
    dtMs[i] = i === 0 ? 0 : 8;
  }
  return {
    id: newUuid(),
    tool: templateStroke.tool,
    color: { ...templateStroke.color },
    baseWidthPt: templateStroke.baseWidthPt,
    opacity: templateStroke.opacity,
    createdAtMs: templateStroke.createdAtMs,
    originX: ox,
    originY: oy,
    dx, dy, pressure, dtMs
  };
}

// ---- Smart Shapes (Línea, Flecha, Triángulo, Rectángulo/Cuadrado, Elipse/Círculo) ----

export function recognizeSmartShape(s) {
  const n = s.dx.length;
  if (n < 6) return null;
  const pts = [];
  let totalLen = 0;
  let meanP = 0;
  for (let i = 0; i < n; i++) {
    const x = s.originX + s.dx[i], y = s.originY + s.dy[i];
    if (i > 0) totalLen += Math.hypot(x - pts[i - 1].x, y - pts[i - 1].y);
    meanP += (s.pressure[i] ?? 0.55);
    pts.push({ x, y });
  }
  meanP /= n;
  if (totalLen < 24) return null;

  const start = pts[0];
  const end = pts[pts.length - 1];
  const chord = Math.hypot(end.x - start.x, end.y - start.y);
  const closeGap = chord / totalLen;

  // 1. Línea recta (abierta con baja desviación).
  if (closeGap > 0.86) {
    let maxDev = 0;
    for (const p of pts) {
      const d = Math.sqrt(distSqPointToSegment(p.x, p.y, start.x, start.y, end.x, end.y));
      if (d > maxDev) maxDev = d;
    }
    if (maxDev <= Math.max(8, chord * 0.08)) {
      let ex = end.x, ey = end.y;
      const angleDeg = Math.atan2(ey - start.y, ex - start.x) * 180 / Math.PI;
      if (Math.abs(angleDeg) < 6 || Math.abs(Math.abs(angleDeg) - 180) < 6) ey = start.y;
      else if (Math.abs(Math.abs(angleDeg) - 90) < 6) ex = start.x;
      return { kind: 'LINE', strokes: [buildCleanPolylineStroke(s, [start, { x: ex, y: ey }], meanP)] };
    }
  }

  // 2. Flecha de un solo trazo (asta recta + regreso corto en ángulo agudo al final).
  if (closeGap > 0.55 && n >= 12) {
    let apexIdx = -1;
    let bestDist = 0;
    for (let i = Math.floor(n * 0.55); i < n - 2; i++) {
      const d = Math.hypot(pts[i].x - start.x, pts[i].y - start.y);
      if (d > bestDist) { bestDist = d; apexIdx = i; }
    }
    if (apexIdx > 4) {
      const apex = pts[apexIdx];
      const barbLen = Math.hypot(end.x - apex.x, end.y - apex.y);
      if (barbLen >= 8 && barbLen <= bestDist * 0.42) {
        let shaftDev = 0;
        for (let i = 0; i <= apexIdx; i++) {
          const d = Math.sqrt(distSqPointToSegment(pts[i].x, pts[i].y, start.x, start.y, apex.x, apex.y));
          if (d > shaftDev) shaftDev = d;
        }
        if (shaftDev <= Math.max(9, bestDist * 0.09)) {
          const ux = (apex.x - start.x) / bestDist;
          const uy = (apex.y - start.y) / bestDist;
          const headLen = Math.max(12, Math.min(28, bestDist * 0.18));
          const spread = 0.46;
          const b1 = {
            x: apex.x - headLen * (ux * Math.cos(spread) - uy * Math.sin(spread)),
            y: apex.y - headLen * (uy * Math.cos(spread) + ux * Math.sin(spread))
          };
          const b2 = {
            x: apex.x - headLen * (ux * Math.cos(-spread) - uy * Math.sin(-spread)),
            y: apex.y - headLen * (uy * Math.cos(-spread) + ux * Math.sin(-spread))
          };
          return {
            kind: 'ARROW',
            strokes: [
              buildCleanPolylineStroke(s, [start, apex], meanP),
              buildCleanPolylineStroke(s, [b1, apex, b2], meanP)
            ]
          };
        }
      }
    }
  }

  // Figuras cerradas: requieren cierre razonable.
  if (closeGap > 0.28) return null;

  // Centro y semiejes aproximados.
  let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
  let cx = 0, cy = 0;
  for (const p of pts) {
    if (p.x < minX) minX = p.x;
    if (p.y < minY) minY = p.y;
    if (p.x > maxX) maxX = p.x;
    if (p.y > maxY) maxY = p.y;
    cx += p.x; cy += p.y;
  }
  cx /= pts.length; cy /= pts.length;
  const bw = maxX - minX, bh = maxY - minY;
  if (bw < 14 || bh < 14) return null;

  // 3. Elipse / Círculo: verificar qué tan cerca caen los puntos de la elipse circunscrita.
  const rx = bw * 0.5, ry = bh * 0.5;
  const ex0 = (minX + maxX) * 0.5, ey0 = (minY + maxY) * 0.5;
  let ellipseErr = 0;
  for (const p of pts) {
    const nx = (p.x - ex0) / rx;
    const ny = (p.y - ey0) / ry;
    ellipseErr += Math.abs(Math.hypot(nx, ny) - 1);
  }
  ellipseErr /= pts.length;

  // 4. Polígonos simplificados (Douglas-Peucker) para Triángulo y Rectángulo.
  const simp = rdpSimplify(pts, Math.max(6, Math.hypot(bw, bh) * 0.085));
  if (simp.length >= 2 && Math.hypot(simp[0].x - simp[simp.length - 1].x, simp[0].y - simp[simp.length - 1].y) < Math.hypot(bw, bh) * 0.25) {
    simp.pop();
  }

  if (simp.length === 3 && ellipseErr > 0.14) {
    return { kind: 'TRIANGLE', strokes: [buildCleanPolylineStroke(s, [...simp, simp[0]], meanP)] };
  }
  if (simp.length === 4 && ellipseErr > 0.12) {
    const aspect = bw / bh;
    let x0 = minX, x1 = maxX, y0 = minY, y1 = maxY;
    if (aspect > 0.86 && aspect < 1.16) {
      const side = (bw + bh) * 0.5;
      x0 = ex0 - side * 0.5; x1 = ex0 + side * 0.5;
      y0 = ey0 - side * 0.5; y1 = ey0 + side * 0.5;
    }
    const rectPts = [{ x: x0, y: y0 }, { x: x1, y: y0 }, { x: x1, y: y1 }, { x: x0, y: y1 }, { x: x0, y: y0 }];
    return { kind: 'RECTANGLE', strokes: [buildCleanPolylineStroke(s, rectPts, meanP)] };
  }
  if (ellipseErr < 0.20) {
    const aspect = rx / ry;
    const rFinalX = (aspect > 0.85 && aspect < 1.18) ? (rx + ry) * 0.5 : rx;
    const rFinalY = (aspect > 0.85 && aspect < 1.18) ? (rx + ry) * 0.5 : ry;
    const ellPts = [];
    const segs = 48;
    for (let i = 0; i <= segs; i++) {
      const a = (i / segs) * Math.PI * 2;
      ellPts.push({ x: ex0 + Math.cos(a) * rFinalX, y: ey0 + Math.sin(a) * rFinalY });
    }
    return { kind: 'ELLIPSE', strokes: [buildCleanPolylineStroke(s, ellPts, meanP)] };
  }
  return null;
}

function rdpSimplify(pts, eps) {
  if (pts.length <= 2) return pts.slice();
  let maxD = 0, idx = 0;
  const a = pts[0], b = pts[pts.length - 1];
  for (let i = 1; i < pts.length - 1; i++) {
    const d = Math.sqrt(distSqPointToSegment(pts[i].x, pts[i].y, a.x, a.y, b.x, b.y));
    if (d > maxD) { maxD = d; idx = i; }
  }
  if (maxD > eps) {
    const left = rdpSimplify(pts.slice(0, idx + 1), eps);
    const right = rdpSimplify(pts.slice(idx), eps);
    return left.slice(0, -1).concat(right);
  }
  return [a, b];
}

function buildCleanPolylineStroke(templateStroke, vertices, meanP) {
  const sampled = [];
  for (let i = 0; i < vertices.length - 1; i++) {
    const a = vertices[i], b = vertices[i + 1];
    const len = Math.hypot(b.x - a.x, b.y - a.y);
    const steps = Math.max(2, Math.min(24, Math.ceil(len / 8)));
    for (let k = (i === 0 ? 0 : 1); k <= steps; k++) {
      const t = k / steps;
      sampled.push({ x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t, p: meanP });
    }
  }
  return makeStrokeFromPoints(templateStroke, sampled);
}

// ---- Relleno vectorial por contorno cerrado (Z2) ----

export function pointInPolygon(px, py, poly) {
  let inside = false;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    const xi = poly[i].x, yi = poly[i].y;
    const xj = poly[j].x, yj = poly[j].y;
    const intersect = ((yi > py) !== (yj > py)) && (px < (xj - xi) * (py - yi) / ((yj - yi) || 1e-9) + xi);
    if (intersect) inside = !inside;
  }
  return inside;
}

function polygonArea(poly) {
  let a = 0;
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    a += (poly[j].x + poly[i].x) * (poly[j].y - poly[i].y);
  }
  return Math.abs(a * 0.5);
}

export function detectClosedFillAtPoint(page, wx, wy, colorToken) {
  let bestPoly = null;
  let bestArea = Infinity;
  for (const s of page.strokes || []) {
    if (s.tool === ToolType.HIGHLIGHTER || s.dx.length < 6) continue;
    const b = computeStrokeBounds(s);
    if (!b || wx < b.minX || wx > b.maxX || wy < b.minY || wy > b.maxY) continue;
    const n = s.dx.length;
    const x0 = s.originX + s.dx[0], y0 = s.originY + s.dy[0];
    const x1 = s.originX + s.dx[n - 1], y1 = s.originY + s.dy[n - 1];
    const diag = Math.hypot(b.maxX - b.minX, b.maxY - b.minY);
    if (Math.hypot(x1 - x0, y1 - y0) > Math.max(22, diag * 0.24)) continue;

    const poly = [];
    const stride = Math.max(1, Math.floor(n / 180));
    for (let i = 0; i < n; i += stride) {
      poly.push({ x: s.originX + s.dx[i], y: s.originY + s.dy[i] });
    }
    if (poly.length >= 3 && pointInPolygon(wx, wy, poly)) {
      const area = polygonArea(poly);
      if (area > 60 && area < bestArea) {
        bestArea = area;
        bestPoly = poly;
      }
    }
  }
  if (!bestPoly) return null;

  const ox = bestPoly[0].x, oy = bestPoly[0].y;
  const dx = new Float32Array(bestPoly.length);
  const dy = new Float32Array(bestPoly.length);
  for (let i = 0; i < bestPoly.length; i++) {
    dx[i] = bestPoly[i].x - ox;
    dy[i] = bestPoly[i].y - oy;
  }
  return {
    id: newUuid(),
    color: { ...colorToken },
    opacity: 0.34,
    createdAtMs: Date.now(),
    originX: ox,
    originY: oy,
    dx, dy
  };
}

// ---- Selección con Lazo y transformación afín ----

export function selectByLassoPolygon(page, lassoPoly) {
  const strokeIds = new Set();
  const fillIds = new Set();
  const textIds = new Set();
  let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;
  const grow = (b) => {
    if (!b) return;
    minX = Math.min(minX, b.minX); minY = Math.min(minY, b.minY);
    maxX = Math.max(maxX, b.maxX); maxY = Math.max(maxY, b.maxY);
  };

  for (const s of page.strokes || []) {
    let insideCount = 0;
    const stride = Math.max(1, Math.floor(s.dx.length / 24));
    let totalChecked = 0;
    for (let i = 0; i < s.dx.length; i += stride) {
      totalChecked++;
      if (pointInPolygon(s.originX + s.dx[i], s.originY + s.dy[i], lassoPoly)) insideCount++;
    }
    if (totalChecked > 0 && insideCount / totalChecked >= 0.45) {
      strokeIds.add(s.id);
      grow(computeStrokeBounds(s));
    }
  }
  for (const f of page.fills || []) {
    const b = computeFillBounds(f);
    if (b && pointInPolygon((b.minX + b.maxX) * 0.5, (b.minY + b.maxY) * 0.5, lassoPoly)) {
      fillIds.add(f.id);
      grow(b);
    }
  }
  for (const tb of page.textBoxes || []) {
    const cx = tb.x + (tb.maxWidthPt || 200) * 0.5;
    const cy = tb.y + (tb.cachedHeightPt || 30) * 0.5;
    if (pointInPolygon(cx, cy, lassoPoly)) {
      textIds.add(tb.id);
      grow({ minX: tb.x, minY: tb.y, maxX: tb.x + (tb.maxWidthPt || 200), maxY: tb.y + (tb.cachedHeightPt || 30) });
    }
  }
  if (strokeIds.size + fillIds.size + textIds.size === 0) return null;
  return { strokeIds, fillIds, textIds, bounds: { minX, minY, maxX, maxY } };
}

export function applyAffineTransformToSelection(page, sel, anchorX, anchorY, scale, tx, ty) {
  const mapX = (x) => anchorX + (x - anchorX) * scale + tx;
  const mapY = (y) => anchorY + (y - anchorY) * scale + ty;

  for (const s of page.strokes || []) {
    if (!sel.strokeIds.has(s.id)) continue;
    const newOx = mapX(s.originX + s.dx[0]);
    const newOy = mapY(s.originY + s.dy[0]);
    for (let i = 0; i < s.dx.length; i++) {
      const wx = mapX(s.originX + s.dx[i]);
      const wy = mapY(s.originY + s.dy[i]);
      s.dx[i] = wx - newOx;
      s.dy[i] = wy - newOy;
    }
    s.originX = newOx;
    s.originY = newOy;
    s.baseWidthPt = Math.max(0.8, Math.min(80, s.baseWidthPt * scale));
  }
  for (const f of page.fills || []) {
    if (!sel.fillIds.has(f.id)) continue;
    const newOx = mapX(f.originX + f.dx[0]);
    const newOy = mapY(f.originY + f.dy[0]);
    for (let i = 0; i < f.dx.length; i++) {
      const wx = mapX(f.originX + f.dx[i]);
      const wy = mapY(f.originY + f.dy[i]);
      f.dx[i] = wx - newOx;
      f.dy[i] = wy - newOy;
    }
    f.originX = newOx;
    f.originY = newOy;
  }
  for (const tb of page.textBoxes || []) {
    if (!sel.textIds.has(tb.id)) continue;
    tb.x = mapX(tb.x);
    tb.y = mapY(tb.y);
    tb.fontSizePt = Math.max(8, Math.min(144, (tb.fontSizePt || 16) * scale));
    tb.maxWidthPt = Math.max(60, (tb.maxWidthPt || 240) * scale);
    tb.cachedHeightPt = Math.max(18, (tb.cachedHeightPt || 30) * scale);
  }
}
