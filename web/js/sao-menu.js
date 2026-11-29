/**
 * Menú Radial SAO de LienzoApp PWA (v1.2 — sin blur, 2 arcos continuos auto-cambiables + ColorDrop).
 *
 * - Arco superior: grosor continuo de escritura (auto-cambia a Pluma/Lápiz/Resaltador si tenías Borrador).
 * - Arco inferior: tamaño continuo de borrador (auto-cambia a Borrador si tenías herramienta de escritura).
 * - Columna izquierda: 5 herramientas vectoriales (tocar Borrador estando activo alterna Preciso <-> Trazo).
 * - Columna derecha: 6 colores recientes (tocar selecciona; arrastrar hacia afuera activa ColorDrop).
 */

import { ColorMode, ThemeId, ToolType, argbToCss, resolveColorArgb } from './codec-lnz1.js';
import { t } from './i18n.js';

const TOOL_LIST = [
  { tool: ToolType.PEN, key: 'tool_pen', short: 'P' },
  { tool: ToolType.PENCIL, key: 'tool_pencil', short: 'L' },
  { tool: ToolType.HIGHLIGHTER, key: 'tool_highlighter', short: 'H' },
  { tool: ToolType.PRECISION_ERASER, key: 'tool_precision_eraser', short: 'E' },
  { tool: ToolType.LASSO, key: 'tool_lasso', short: 'S' }
];

export class SaoRadialMenu {
  constructor(overlayEl, callbacks) {
    this.overlay = overlayEl;
    this.cb = callbacks;
    this.canvas = document.createElement('canvas');
    this.canvas.className = 'sao-canvas';
    this.overlay.appendChild(this.canvas);
    this.ctx = this.canvas.getContext('2d');

    this.visible = false;
    this.cx = 300;
    this.cy = 300;
    this.radius = 104;
    this.state = null;

    this.dragMode = null; // 'penArc' | 'eraserArc' | 'colorDrop'
    this.dragColor = null;
    this.dragPos = null;
    this.activePointerId = null;

    this.bindEvents();
  }

  open(screenX, screenY, state) {
    this.state = state;
    this.visible = true;
    this.overlay.classList.remove('hidden');

    const w = this.overlay.clientWidth || window.innerWidth;
    const h = this.overlay.clientHeight || window.innerHeight;
    const dpr = window.devicePixelRatio || 1;
    this.canvas.width = Math.round(w * dpr);
    this.canvas.height = Math.round(h * dpr);
    this.ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    const padX = Math.min(200, w * 0.34);
    const padY = Math.min(185, h * 0.34);
    this.cx = Math.max(padX, Math.min(w - padX, screenX));
    this.cy = Math.max(padY, Math.min(h - padY, screenY));
    this.radius = Math.min(106, Math.min(w, h) * 0.22);

    this.dragMode = null;
    this.dragColor = null;
    this.dragPos = null;
    this.render();
  }

  close() {
    this.visible = false;
    this.dragMode = null;
    this.dragColor = null;
    this.activePointerId = null;
    this.overlay.classList.add('hidden');
  }

  isOpen() {
    return this.visible;
  }

  getToolNodes() {
    const x = this.cx - this.radius - 52;
    const step = 46;
    const startY = this.cy - step * 2;
    return TOOL_LIST.map((item, idx) => ({
      ...item,
      x,
      y: startY + idx * step,
      r: 20
    }));
  }

  getColorNodes() {
    const colors = this.state?.recentColors || [];
    const x = this.cx + this.radius + 52;
    const step = 40;
    const startY = this.cy - ((colors.length - 1) * step) * 0.5;
    return colors.map((token, idx) => ({
      token,
      x,
      y: startY + idx * step,
      r: 16
    }));
  }

  bindEvents() {
    this.canvas.addEventListener('pointerdown', (e) => {
      if (!this.visible) return;
      e.preventDefault();
      e.stopPropagation();
      this.activePointerId = e.pointerId;
      try { this.canvas.setPointerCapture(e.pointerId); } catch {}
      const rect = this.canvas.getBoundingClientRect();
      const x = e.clientX - rect.left;
      const y = e.clientY - rect.top;

      // 1. Verificar nodos de herramienta (izquierda)
      for (const n of this.getToolNodes()) {
        if (Math.hypot(x - n.x, y - n.y) <= n.r + 7) {
          if (n.tool === ToolType.PRECISION_ERASER) {
            const cur = this.state.activeTool;
            if (cur === ToolType.PRECISION_ERASER) {
              this.cb.onSelectTool(ToolType.STROKE_ERASER);
            } else if (cur === ToolType.STROKE_ERASER) {
              this.cb.onSelectTool(ToolType.PRECISION_ERASER);
            } else {
              this.cb.onSelectTool(this.state.precisionEraser ? ToolType.PRECISION_ERASER : ToolType.STROKE_ERASER);
            }
          } else {
            this.cb.onSelectTool(n.tool);
          }
          this.state = this.cb.getState();
          this.render();
          return;
        }
      }

      // 2. Verificar nodos de color (derecha: tap selecciona, arrastre activa ColorDrop)
      for (const c of this.getColorNodes()) {
        if (Math.hypot(x - c.x, y - c.y) <= c.r + 7) {
          this.dragMode = 'colorDrop';
          this.dragColor = c.token;
          this.dragPos = { x, y, startX: x, startY: y, dragged: false };
          return;
        }
      }

      // 3. Verificar arco superior (escritura) o arco inferior (borrador)
      const dx = x - this.cx;
      const dy = y - this.cy;
      const dist = Math.hypot(dx, dy);
      if (Math.abs(dist - this.radius) <= 30) {
        const deg = Math.atan2(dy, dx) * 180 / Math.PI;
        if (deg >= -155 && deg <= -25) {
          this.dragMode = 'penArc';
          this.updateArcFromPoint(x, y, true);
          return;
        }
        if (deg >= 25 && deg <= 155) {
          this.dragMode = 'eraserArc';
          this.updateArcFromPoint(x, y, false);
          return;
        }
      }

      // 4. Tocar fuera o en el centro vacío cierra SAO limpiamente.
      this.close();
    });

    this.canvas.addEventListener('pointermove', (e) => {
      if (!this.visible || e.pointerId !== this.activePointerId || !this.dragMode) return;
      e.preventDefault();
      const rect = this.canvas.getBoundingClientRect();
      const x = e.clientX - rect.left;
      const y = e.clientY - rect.top;

      if (this.dragMode === 'penArc') {
        this.updateArcFromPoint(x, y, true);
      } else if (this.dragMode === 'eraserArc') {
        this.updateArcFromPoint(x, y, false);
      } else if (this.dragMode === 'colorDrop') {
        this.dragPos.x = x;
        this.dragPos.y = y;
        if (Math.hypot(x - this.dragPos.startX, y - this.dragPos.startY) > 18) {
          this.dragPos.dragged = true;
        }
        this.render();
      }
    });

    const endDrag = (e) => {
      if (!this.visible || e.pointerId !== this.activePointerId) return;
      const rect = this.canvas.getBoundingClientRect();
      const x = e.clientX - rect.left;
      const y = e.clientY - rect.top;

      if (this.dragMode === 'colorDrop' && this.dragColor) {
        const color = this.dragColor;
        const wasDragged = this.dragPos?.dragged;
        this.dragMode = null;
        this.dragColor = null;
        this.activePointerId = null;
        if (wasDragged) {
          this.close();
          this.cb.onColorDrop(x, y, color);
        } else {
          this.cb.onSelectColor(color);
          this.state = this.cb.getState();
          this.render();
        }
        return;
      }
      this.dragMode = null;
      this.activePointerId = null;
    };

    this.canvas.addEventListener('pointerup', endDrag);
    this.canvas.addEventListener('pointercancel', endDrag);
  }

  updateArcFromPoint(x, y, isWritingArc) {
    const deg = Math.atan2(y - this.cy, x - this.cx) * 180 / Math.PI;
    if (isWritingArc) {
      // -142° (izq = fino) .. -38° (der = grueso)
      const clamped = Math.max(-142, Math.min(-38, deg));
      const frac = (clamped - (-142)) / 104;
      this.cb.onWritingArcChanged(frac);
    } else {
      // 142° (izq = fino) .. 38° (der = grueso)
      const clamped = Math.max(38, Math.min(142, deg));
      const frac = (142 - clamped) / 104;
      this.cb.onEraserArcChanged(frac);
    }
    this.state = this.cb.getState();
    this.render();
  }

  render() {
    if (!this.visible || !this.state) return;
    const ctx = this.ctx;
    const w = this.overlay.clientWidth || window.innerWidth;
    const h = this.overlay.clientHeight || window.innerHeight;
    ctx.clearRect(0, 0, w, h);

    // Si estamos arrastrando un color (ColorDrop), mostramos solo la gota flotante limpia sobre el lienzo.
    if (this.dragMode === 'colorDrop' && this.dragPos?.dragged) {
      const argb = resolveColorArgb(this.dragColor, this.state.themeId, false);
      ctx.save();
      ctx.fillStyle = argbToCss(argb, 0.92);
      ctx.strokeStyle = '#F5EFE3';
      ctx.lineWidth = 3;
      ctx.beginPath();
      ctx.arc(this.dragPos.x, this.dragPos.y, 18, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      ctx.restore();
      return;
    }

    // Velo mate oscuro ligero (sin blur).
    ctx.fillStyle = 'rgba(12, 11, 10, 0.42)';
    ctx.fillRect(0, 0, w, h);

    // Placa circular central sutil.
    ctx.save();
    ctx.fillStyle = 'rgba(28, 26, 24, 0.95)';
    ctx.strokeStyle = '#49423B';
    ctx.lineWidth = 1.4;
    ctx.beginPath();
    ctx.arc(this.cx, this.cy, this.radius + 22, 0, Math.PI * 2);
    ctx.fill();
    ctx.stroke();

    // Arco superior: grosor de Escritura (terracota).
    const writeFrac = this.state.writingFrac;
    const writeActive = this.state.activeTool === ToolType.PEN
      || this.state.activeTool === ToolType.PENCIL
      || this.state.activeTool === ToolType.HIGHLIGHTER;
    this.drawArcSlider(ctx, -142, -38, writeFrac, '#C84B35', writeActive, `${this.state.writingWidthPt.toFixed(1)} pt`, -1);

    // Arco inferior: grosor de Borrador (crema cálido).
    const erFrac = this.state.eraserFrac;
    const erActive = this.state.activeTool === ToolType.PRECISION_ERASER || this.state.activeTool === ToolType.STROKE_ERASER;
    this.drawArcSlider(ctx, 142, 38, erFrac, '#EAE1D2', erActive, `${Math.round(this.state.eraserRadiusPt)} pt`, 1);

    // Indicador central de grosor actual en vista real.
    const activePreviewR = erActive
      ? Math.max(4, Math.min(34, this.state.eraserRadiusPt * 0.55))
      : Math.max(2, Math.min(22, this.state.writingWidthPt * 0.9));
    ctx.beginPath();
    ctx.arc(this.cx, this.cy - 4, activePreviewR, 0, Math.PI * 2);
    if (erActive) {
      ctx.strokeStyle = '#F5EFE3';
      ctx.lineWidth = 2;
      ctx.setLineDash(this.state.activeTool === ToolType.STROKE_ERASER ? [4, 3] : []);
      ctx.stroke();
      ctx.setLineDash([]);
    } else {
      const argb = resolveColorArgb(this.state.activeColor, this.state.themeId, false);
      ctx.fillStyle = argbToCss(argb, this.state.activeTool === ToolType.HIGHLIGHTER ? 0.45 : 1.0);
      ctx.fill();
    }

    // Etiqueta concisa de herramienta activa en el centro.
    ctx.fillStyle = '#D6CFC4';
    ctx.font = '600 12px -apple-system, BlinkMacSystemFont, sans-serif';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    const toolLabel = this.getActiveToolLabel();
    ctx.fillText(toolLabel, this.cx, this.cy + 30);

    // Nodos de herramientas (columna izquierda).
    for (const n of this.getToolNodes()) {
      const isEraserNode = n.tool === ToolType.PRECISION_ERASER;
      const selected = isEraserNode
        ? (this.state.activeTool === ToolType.PRECISION_ERASER || this.state.activeTool === ToolType.STROKE_ERASER)
        : (this.state.activeTool === n.tool);
      ctx.fillStyle = selected ? '#3E251F' : '#25221F';
      ctx.strokeStyle = selected ? '#E06B50' : '#4A443D';
      ctx.lineWidth = selected ? 2.2 : 1.4;
      ctx.beginPath();
      ctx.arc(n.x, n.y, n.r, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();

      this.drawMiniToolGlyph(ctx, n.tool, n.x, n.y, selected ? '#FFFBF6' : '#C6BFB4',
        this.state.activeTool === ToolType.STROKE_ERASER);
    }

    // Nodos de colores recientes (columna derecha).
    for (const c of this.getColorNodes()) {
      const argb = resolveColorArgb(c.token, this.state.themeId, false);
      const isSel = c.token.mode === this.state.activeColor.mode
        && (c.token.mode === ColorMode.ADAPTIVE_PRIMARY || (c.token.literalArgb | 0) === (this.state.activeColor.literalArgb | 0));
      ctx.fillStyle = argbToCss(argb, 1.0);
      ctx.strokeStyle = isSel ? '#E06B50' : '#4A443D';
      ctx.lineWidth = isSel ? 3 : 1.5;
      ctx.beginPath();
      ctx.arc(c.x, c.y, c.r, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
    }

    // Pista discreta de ColorDrop debajo del anillo.
    ctx.fillStyle = 'rgba(214, 207, 196, 0.78)';
    ctx.font = '500 11px -apple-system, BlinkMacSystemFont, sans-serif';
    ctx.fillText(t('sao_drop_hint'), this.cx, this.cy + this.radius + 42);
    ctx.restore();
  }

  drawArcSlider(ctx, startDeg, endDeg, frac, activeColor, isActive, label, dirSign) {
    const sRad = startDeg * Math.PI / 180;
    const eRad = endDeg * Math.PI / 180;
    const ccw = endDeg < startDeg;
    const curDeg = startDeg + (endDeg - startDeg) * Math.max(0, Math.min(1, frac));
    const curRad = curDeg * Math.PI / 180;

    // Pista base
    ctx.strokeStyle = '#38332E';
    ctx.lineWidth = 10;
    ctx.lineCap = 'round';
    ctx.beginPath();
    ctx.arc(this.cx, this.cy, this.radius, sRad, eRad, ccw);
    ctx.stroke();

    // Tramo activo
    ctx.strokeStyle = activeColor;
    ctx.globalAlpha = isActive ? 1.0 : 0.48;
    ctx.beginPath();
    ctx.arc(this.cx, this.cy, this.radius, sRad, curRad, ccw);
    ctx.stroke();
    ctx.globalAlpha = 1.0;

    // Perilla
    const kx = this.cx + Math.cos(curRad) * this.radius;
    const ky = this.cy + Math.sin(curRad) * this.radius;
    ctx.fillStyle = '#FAF7F2';
    ctx.strokeStyle = '#171717';
    ctx.lineWidth = 2;
    ctx.beginPath();
    ctx.arc(kx, ky, 8.5, 0, Math.PI * 2);
    ctx.fill();
    ctx.stroke();

    // Valor numérico discreto
    ctx.fillStyle = isActive ? '#FAF7F2' : '#9B9489';
    ctx.font = '700 11px -apple-system, BlinkMacSystemFont, sans-serif';
    ctx.textAlign = 'center';
    ctx.fillText(label, this.cx, this.cy + dirSign * (this.radius - 22));
  }

  drawMiniToolGlyph(ctx, tool, cx, cy, color, isStrokeEraser) {
    ctx.save();
    ctx.strokeStyle = color;
    ctx.fillStyle = color;
    ctx.lineWidth = 1.8;
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';
    if (tool === ToolType.PEN || tool === ToolType.PENCIL) {
      ctx.beginPath();
      ctx.moveTo(cx - 7, cy + 7);
      ctx.lineTo(cx - 4, cy + 1);
      ctx.lineTo(cx + 5, cy - 8);
      ctx.lineTo(cx + 8, cy - 5);
      ctx.lineTo(cx - 1, cy + 4);
      ctx.closePath();
      ctx.stroke();
      if (tool === ToolType.PENCIL) {
        ctx.beginPath();
        ctx.moveTo(cx + 2, cy - 5);
        ctx.lineTo(cx + 5, cy - 2);
        ctx.stroke();
      }
    } else if (tool === ToolType.HIGHLIGHTER) {
      ctx.beginPath();
      ctx.moveTo(cx - 6, cy + 5);
      ctx.lineTo(cx + 3, cy - 6);
      ctx.lineTo(cx + 7, cy - 2);
      ctx.lineTo(cx - 2, cy + 7);
      ctx.closePath();
      ctx.stroke();
      ctx.beginPath();
      ctx.moveTo(cx - 7, cy + 9);
      ctx.lineTo(cx + 7, cy + 9);
      ctx.stroke();
    } else if (tool === ToolType.PRECISION_ERASER) {
      // Dibujo real de borrador (punto preciso vs línea punteada de trazo completo).
      ctx.beginPath();
      ctx.moveTo(cx - 7, cy + 2);
      ctx.lineTo(cx + 1, cy - 6);
      ctx.lineTo(cx + 7, cy);
      ctx.lineTo(cx + 1, cy + 6);
      ctx.lineTo(cx - 4, cy + 6);
      ctx.closePath();
      ctx.stroke();
      ctx.beginPath();
      ctx.moveTo(cx - 2, cy - 3);
      ctx.lineTo(cx + 3, cy + 2);
      ctx.stroke();
      if (isStrokeEraser) {
        ctx.setLineDash([2.5, 2]);
        ctx.beginPath();
        ctx.moveTo(cx - 7, cy + 9);
        ctx.lineTo(cx + 7, cy + 9);
        ctx.stroke();
        ctx.setLineDash([]);
      } else {
        ctx.beginPath();
        ctx.arc(cx + 6.5, cy + 6.5, 2.2, 0, Math.PI * 2);
        ctx.fill();
      }
    } else if (tool === ToolType.LASSO) {
      ctx.setLineDash([3, 2.5]);
      ctx.beginPath();
      ctx.ellipse(cx, cy - 1, 7, 5, 0, 0, Math.PI * 2);
      ctx.stroke();
      ctx.setLineDash([]);
      ctx.beginPath();
      ctx.moveTo(cx - 1, cy + 4);
      ctx.lineTo(cx + 3, cy + 8.5);
      ctx.stroke();
    }
    ctx.restore();
  }

  getActiveToolLabel() {
    switch (this.state.activeTool) {
      case ToolType.PEN: return t('tool_pen');
      case ToolType.PENCIL: return t('tool_pencil');
      case ToolType.HIGHLIGHTER: return t('tool_highlighter');
      case ToolType.PRECISION_ERASER: return `${t('tool_precision_eraser')}`;
      case ToolType.STROKE_ERASER: return `${t('tool_stroke_eraser')}`;
      case ToolType.LASSO: return t('tool_lasso');
      default: return t('tool_pen');
    }
  }
}
