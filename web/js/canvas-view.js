/**
 * Espacio de trabajo del Lienzo Infinito para iPad Air 11" (M4) + Apple Pencil (v1.2).
 *
 * - PointerEvents con getCoalescedEvents(), rechazo de palma, Solo lápiz (Finger-Lock),
 *   zoom/pan con 2 dedos y toque rápido con 2 dedos para alternar Borrador <-> Escritura.
 * - Punta quieta abre menú radial SAO sin dejar rayas (con anillo visual limpio en iPad).
 * - Píldora flotante de puro ícono vectorial anclable a 4 esquinas o barra superior (TOP_DOCKED).
 * - Borrador dinámico (velocidad + presión), Smart Shapes (0.5 s), Relleno (2.0 s / ColorDrop),
 *   Lazo con escalado uniforme por esquinas y Cajas de texto (con dictado nativo de iPadOS).
 */

import {
  CellSizePreset, ColorMode, TemplateType, ThemeId, ToolType, newUuid, resolveColorArgb
} from './codec-lnz1.js';
import {
  applyAffineTransformToSelection, computeDynamicEraserRadius, detectClosedFillAtPoint,
  drawStroke, hitTestStroke, recognizeSmartShape, renderPageToCanvas, selectByLassoPolygon, splitStrokeByCircle
} from './geometry.js';
import { t } from './i18n.js';
import { iconSvg } from './icons.js';
import { SaoRadialMenu } from './sao-menu.js';
import { PillAnchor, recordRecentColor, savePrefs } from './storage.js';

const MAX_UNDO = 80;
const BASE_PX_PER_PT = 1.3333; // 96 CSS px / 72 pt

export class CanvasWorkspace {
  constructor(container, prefs, host) {
    this.container = container;
    this.prefs = prefs;
    this.host = host;

    this.notebook = null;
    this.page = null;
    this.pageIndex = 0;

    // Cámara infinita (64-bit IEEE-754)
    this.camX = 0;
    this.camY = 0;
    this.zoom = 1.0;

    // Estado de herramientas
    this.activeTool = ToolType.PEN;
    this.lastWritingTool = ToolType.PEN;
    this.activeColor = prefs.recentColors[0] || { mode: ColorMode.ADAPTIVE_PRIMARY, literalArgb: 0 };

    // Historial Undo/Redo por instantáneas ligeras de página
    this.undoStack = [];
    this.redoStack = [];
    this.autosaveTimer = null;

    // Punteros activos (Apple Pencil + 2 dedos)
    this.activePenId = null;
    this.liveStroke = null;
    this.penDownInfo = null;
    this.penHoldTimer = null;
    this.shapeHoldTimer = null;
    this.fillHoldTimer = null;
    this.holdRingAnim = null;
    this.lastPenScreen = { x: 240, y: 240 };

    // Borrador dinámico
    this.eraserActive = false;
    this.eraserBeforeSnap = null;
    this.eraserModified = false;
    this.eraserCursor = null; // { x, y, rScreen }
    this.lastEraseSample = null;

    // Gestos táctiles 2 dedos (pan/zoom + 2-finger quick tap)
    this.touchPointers = new Map();
    this.pinchState = null;
    this.twoFingerTapStart = null;

    // Lazo
    this.lassoPath = null;
    this.selection = null; // { strokeIds, fillIds, textIds, bounds }
    this.selDrag = null;   // { mode: 'move'|'scale', anchorX, anchorY, startDist, startX, startY, tx, ty, scale, beforeSnap }

    // Arrastre de píldora
    this.pillDrag = null;

    this.buildDom();
    this.bindCanvasEvents();
    this.resizeCanvas();
    window.addEventListener('resize', () => {
      this.resizeCanvas();
      this.positionFloatingPill();
    });
  }

  buildDom() {
    this.container.innerHTML = '';

    this.canvas = document.createElement('canvas');
    this.canvas.className = 'infinite-canvas';
    this.container.appendChild(this.canvas);
    this.ctx = this.canvas.getContext('2d');

    // Zonas imantadas para arrastrar la píldora
    this.dropZonesEl = document.createElement('div');
    this.dropZonesEl.className = 'drop-zones-overlay hidden';
    this.container.appendChild(this.dropZonesEl);

    // Barra superior
    this.topBar = document.createElement('div');
    this.topBar.className = 'canvas-topbar';
    this.container.appendChild(this.topBar);

    this.leftGroup = document.createElement('div');
    this.leftGroup.className = 'hud-group';
    this.rightGroup = document.createElement('div');
    this.rightGroup.className = 'hud-group';

    this.btnBack = this.makeHudIconBtn('back', 'hud_back', () => this.host.onBackToLibrary());
    this.btnUndo = this.makeHudIconBtn('undo', 'hud_undo', () => this.undo());
    this.btnRedo = this.makeHudIconBtn('redo', 'hud_redo', () => this.redo());
    this.btnPages = document.createElement('button');
    this.btnPages.className = 'hud-btn';
    this.btnPages.textContent = '1 / 1';
    this.btnPages.onclick = () => this.togglePageRail();

    this.leftGroup.append(this.btnBack, this.btnUndo, this.btnRedo, this.btnPages);

    // Píldora incrustada en la barra superior (solo visible si anchor === TOP_DOCKED)
    this.dockedPill = document.createElement('button');
    this.dockedPill.className = 'hud-pill docked hidden';
    this.bindPillInteractions(this.dockedPill, true);

    this.btnPaper = this.makeHudIconBtn('paper', 'hud_template', () => this.host.onOpenPaperDialog(this.page), 'paper-accent');
    this.btnShapes = this.makeHudIconBtn('shapes', 'hud_shapes_off', () => this.toggleSmartShapes());
    this.btnVoice = this.makeHudIconBtn('mic', 'hud_voice_text', () => this.openTextComposer(null));
    this.btnLock = this.makeHudIconBtn('stylus_lock', 'hud_finger_lock_on', () => this.toggleFingerLock());
    this.btnZoom = document.createElement('button');
    this.btnZoom.className = 'hud-btn';
    this.btnZoom.textContent = '100%';
    this.btnZoom.onclick = () => this.resetZoom();
    this.btnMore = this.makeHudIconBtn('more', 'hud_more', (e) => this.openMoreMenu(e.currentTarget));

    this.rightGroup.append(this.btnPaper, this.btnShapes, this.btnVoice, this.btnLock, this.btnZoom, this.btnMore);
    this.topBar.append(this.leftGroup, this.dockedPill, this.rightGroup);

    // Píldora flotante (4 esquinas)
    this.floatingPill = document.createElement('button');
    this.floatingPill.className = 'hud-pill floating';
    this.bindPillInteractions(this.floatingPill, false);
    this.container.appendChild(this.floatingPill);

    // Barra lateral de páginas
    this.pageRail = document.createElement('aside');
    this.pageRail.className = 'page-rail hidden';
    this.container.appendChild(this.pageRail);

    // Barra flotante de acciones de Lazo
    this.lassoBar = document.createElement('div');
    this.lassoBar.className = 'lasso-bar hidden';
    this.container.appendChild(this.lassoBar);

    // Capa del menú radial SAO
    this.saoEl = document.createElement('div');
    this.saoEl.className = 'sao-overlay hidden';
    this.container.appendChild(this.saoEl);

    this.sao = new SaoRadialMenu(this.saoEl, {
      getState: () => this.getSaoState(),
      onSelectTool: (tool) => this.selectTool(tool, true),
      onSelectColor: (token) => this.selectColor(token),
      onWritingArcChanged: (frac) => this.applyWritingArc(frac),
      onEraserArcChanged: (frac) => this.applyEraserArc(frac),
      onColorDrop: (sx, sy, token) => this.applyColorFillAtScreen(sx, sy, token)
    });

    this.refreshHud();
  }

  makeHudIconBtn(iconName, titleKey, onClick, extraClass = '') {
    const btn = document.createElement('button');
    btn.className = `hud-btn icon-only ${extraClass}`.trim();
    btn.innerHTML = iconSvg(iconName, 20);
    btn.title = t(titleKey);
    btn.setAttribute('aria-label', t(titleKey));
    btn.onclick = onClick;
    return btn;
  }

  bindNotebookPage(notebook, page, pageIndex) {
    this.notebook = notebook;
    this.page = page;
    this.pageIndex = pageIndex;
    this.camX = page.camX || 0;
    this.camY = page.camY || 0;
    this.zoom = Math.max(0.25, Math.min(8.0, page.zoom || 1.0));
    this.undoStack = [];
    this.redoStack = [];
    this.selection = null;
    this.lassoPath = null;
    this.pageRail.classList.add('hidden');
    this.sao.close();
    this.resizeCanvas();
    this.refreshHud();
    this.render();
  }

  refreshTranslations() {
    this.refreshHud();
    if (!this.pageRail.classList.contains('hidden')) this.renderPageRail();
  }

  getPxPerPt() {
    return BASE_PX_PER_PT * this.zoom;
  }

  screenToWorld(sx, sy) {
    const s = this.getPxPerPt();
    return { x: this.camX + sx / s, y: this.camY + sy / s };
  }

  worldToScreen(wx, wy) {
    const s = this.getPxPerPt();
    return { x: (wx - this.camX) * s, y: (wy - this.camY) * s };
  }

  getCurrentViewWorldRect() {
    const w = this.canvas.clientWidth || window.innerWidth;
    const h = this.canvas.clientHeight || window.innerHeight;
    const s = this.getPxPerPt();
    return { minX: this.camX, minY: this.camY, maxX: this.camX + w / s, maxY: this.camY + h / s };
  }

  resizeCanvas() {
    const w = this.container.clientWidth || window.innerWidth;
    const h = this.container.clientHeight || window.innerHeight;
    const dpr = window.devicePixelRatio || 1;
    this.canvas.width = Math.max(1, Math.round(w * dpr));
    this.canvas.height = Math.max(1, Math.round(h * dpr));
    this.ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    this.positionFloatingPill();
    this.render();
  }

  // ---- Estado y barra HUD ----

  getEffectiveSmartShapes() {
    if (!this.page) return false;
    if (this.page.template === TemplateType.KANJI_GRID && !this._kanjiShapesOverride) return false;
    return !!this.prefs.smartShapes;
  }

  toggleSmartShapes() {
    if (this.page?.template === TemplateType.KANJI_GRID && !this.getEffectiveSmartShapes()) {
      this._kanjiShapesOverride = true;
      this.prefs.smartShapes = true;
    } else {
      this._kanjiShapesOverride = false;
      this.prefs.smartShapes = !this.prefs.smartShapes;
    }
    savePrefs(this.prefs);
    this.refreshHud();
    this.host.onToast(t(this.getEffectiveSmartShapes() ? 'hud_shapes_on' : 'hud_shapes_off'));
  }

  toggleFingerLock() {
    this.prefs.fingerLock = !this.prefs.fingerLock;
    savePrefs(this.prefs);
    this.refreshHud();
    this.host.onToast(t(this.prefs.fingerLock ? 'hud_finger_lock_on' : 'hud_finger_lock_off'));
  }

  resetZoom() {
    const w = this.canvas.clientWidth || window.innerWidth;
    const h = this.canvas.clientHeight || window.innerHeight;
    const mid = this.screenToWorld(w * 0.5, h * 0.5);
    this.zoom = 1.0;
    const s = this.getPxPerPt();
    this.camX = mid.x - (w * 0.5) / s;
    this.camY = mid.y - (h * 0.5) / s;
    this.syncCameraToPage();
    this.refreshHud();
    this.render();
  }

  selectTool(tool, showNotice = false) {
    this.activeTool = tool;
    if (tool === ToolType.PEN || tool === ToolType.PENCIL || tool === ToolType.HIGHLIGHTER) {
      this.lastWritingTool = tool;
    }
    if (tool === ToolType.PRECISION_ERASER) {
      this.prefs.precisionEraser = true;
      savePrefs(this.prefs);
    } else if (tool === ToolType.STROKE_ERASER) {
      this.prefs.precisionEraser = false;
      savePrefs(this.prefs);
    }
    if (tool !== ToolType.LASSO) {
      this.selection = null;
      this.lassoPath = null;
    }
    this.refreshHud();
    this.render();
    if (showNotice) {
      const keyMap = {
        [ToolType.PEN]: 'tool_pen',
        [ToolType.PENCIL]: 'tool_pencil',
        [ToolType.HIGHLIGHTER]: 'tool_highlighter',
        [ToolType.PRECISION_ERASER]: 'tool_precision_eraser',
        [ToolType.STROKE_ERASER]: 'tool_stroke_eraser',
        [ToolType.LASSO]: 'tool_lasso'
      };
      this.host.onToast(t('notice_switched_to', t(keyMap[tool] || 'tool_pen')));
    }
  }

  toggleEraserQuick() {
    const isEr = this.activeTool === ToolType.PRECISION_ERASER || this.activeTool === ToolType.STROKE_ERASER;
    if (isEr) {
      this.selectTool(this.lastWritingTool || ToolType.PEN, true);
    } else {
      this.selectTool(this.prefs.precisionEraser ? ToolType.PRECISION_ERASER : ToolType.STROKE_ERASER, true);
    }
  }

  selectColor(token) {
    this.activeColor = { mode: token.mode, literalArgb: token.literalArgb | 0 };
    recordRecentColor(this.prefs, this.activeColor);
    if (this.activeTool === ToolType.PRECISION_ERASER || this.activeTool === ToolType.STROKE_ERASER) {
      this.selectTool(this.lastWritingTool || ToolType.PEN, false);
    }
    this.refreshHud();
  }

  getActiveWritingWidth() {
    if (this.activeTool === ToolType.PENCIL) return this.prefs.pencilWidthPt;
    if (this.activeTool === ToolType.HIGHLIGHTER) return this.prefs.highlighterWidthPt;
    return this.prefs.penWidthPt;
  }

  applyWritingArc(frac) {
    // Auto-cambio intuitivo: ajustar arco de escritura activa la última herramienta de escritura.
    if (this.activeTool === ToolType.PRECISION_ERASER || this.activeTool === ToolType.STROKE_ERASER || this.activeTool === ToolType.LASSO) {
      this.activeTool = this.lastWritingTool || ToolType.PEN;
    }
    if (this.activeTool === ToolType.HIGHLIGHTER) {
      this.prefs.highlighterWidthPt = 6 + frac * 28;
    } else if (this.activeTool === ToolType.PENCIL) {
      this.prefs.pencilWidthPt = 1.4 + frac * 14.6;
    } else {
      this.prefs.penWidthPt = 1.2 + frac * 14.8;
    }
    savePrefs(this.prefs);
    this.refreshHud();
  }

  applyEraserArc(frac) {
    // Auto-cambio intuitivo: ajustar arco de borrador activa el borrador automáticamente.
    if (this.activeTool !== ToolType.PRECISION_ERASER && this.activeTool !== ToolType.STROKE_ERASER) {
      this.activeTool = this.prefs.precisionEraser ? ToolType.PRECISION_ERASER : ToolType.STROKE_ERASER;
    }
    this.prefs.eraserRadiusPt = 6 + frac * 58;
    savePrefs(this.prefs);
    this.refreshHud();
  }

  getSaoState() {
    const w = this.getActiveWritingWidth();
    const wFrac = this.activeTool === ToolType.HIGHLIGHTER
      ? (w - 6) / 28
      : (w - 1.2) / 14.8;
    return {
      activeTool: this.activeTool,
      precisionEraser: this.prefs.precisionEraser,
      activeColor: this.activeColor,
      themeId: this.page ? this.page.theme : ThemeId.CHARCOAL_DARK,
      recentColors: this.prefs.recentColors,
      writingWidthPt: w,
      writingFrac: Math.max(0, Math.min(1, wFrac)),
      eraserRadiusPt: this.prefs.eraserRadiusPt,
      eraserFrac: Math.max(0, Math.min(1, (this.prefs.eraserRadiusPt - 6) / 58))
    };
  }

  refreshHud() {
    this.btnUndo.classList.toggle('dimmed', this.undoStack.length === 0);
    this.btnRedo.classList.toggle('dimmed', this.redoStack.length === 0);
    const total = this.notebook ? Math.max(1, this.notebook.pageOrder.length) : 1;
    this.btnPages.textContent = `${this.pageIndex + 1} / ${total}`;
    this.btnZoom.textContent = `${Math.round(this.zoom * 100)}%`;

    const shapesOn = this.getEffectiveSmartShapes();
    this.btnShapes.classList.toggle('active-accent', shapesOn);
    this.btnShapes.title = t(shapesOn ? 'hud_shapes_on' : 'hud_shapes_off');

    this.btnLock.innerHTML = iconSvg(this.prefs.fingerLock ? 'stylus_lock' : 'stylus_unlock', 20);
    this.btnLock.classList.toggle('active-accent', !!this.prefs.fingerLock);
    this.btnLock.title = t(this.prefs.fingerLock ? 'hud_finger_lock_on' : 'hud_finger_lock_off');

    // Ícono vectorial puro en la píldora (sin texto "SAO", con dibujo real de borrador).
    const pillIcon = this.getCurrentToolIconName();
    this.floatingPill.innerHTML = iconSvg(pillIcon, 22);
    this.dockedPill.innerHTML = iconSvg(pillIcon, 19);

    const docked = this.prefs.pillAnchor === PillAnchor.TOP_DOCKED;
    this.dockedPill.classList.toggle('hidden', !docked);
    this.floatingPill.classList.toggle('hidden', docked);
    if (!docked) this.positionFloatingPill();

    // Barra flotante de Lazo
    if (this.selection) {
      this.lassoBar.classList.remove('hidden');
      this.lassoBar.innerHTML = '';
      const delBtn = document.createElement('button');
      delBtn.className = 'danger';
      delBtn.textContent = t('lasso_delete');
      delBtn.onclick = () => this.deleteLassoSelection();
      this.lassoBar.appendChild(delBtn);

      if (this.selection.textIds.size === 1 && this.selection.strokeIds.size === 0 && this.selection.fillIds.size === 0) {
        const editBtn = document.createElement('button');
        editBtn.textContent = t('lasso_edit_text');
        editBtn.onclick = () => {
          const tid = [...this.selection.textIds][0];
          const tb = this.page.textBoxes.find((x) => x.id === tid);
          if (tb) this.openTextComposer(tb);
        };
        this.lassoBar.appendChild(editBtn);
      }

      const doneBtn = document.createElement('button');
      doneBtn.textContent = t('lasso_clear');
      doneBtn.onclick = () => { this.selection = null; this.refreshHud(); this.render(); };
      this.lassoBar.appendChild(doneBtn);
    } else {
      this.lassoBar.classList.add('hidden');
    }
  }

  getCurrentToolIconName() {
    switch (this.activeTool) {
      case ToolType.PENCIL: return 'pencil';
      case ToolType.HIGHLIGHTER: return 'highlighter';
      case ToolType.PRECISION_ERASER: return 'eraser_precision';
      case ToolType.STROKE_ERASER: return 'eraser_stroke';
      case ToolType.LASSO: return 'lasso';
      default: return 'pen';
    }
  }

  // ---- Píldora anclable (4 esquinas + barra superior) ----

  getDropSlotCoords() {
    const w = this.container.clientWidth || window.innerWidth;
    const h = this.container.clientHeight || window.innerHeight;
    return [
      { anchor: PillAnchor.TOP_DOCKED, x: w * 0.5, y: 34 },
      { anchor: PillAnchor.TOP_LEFT, x: 40, y: 88 },
      { anchor: PillAnchor.TOP_RIGHT, x: w - 40, y: 88 },
      { anchor: PillAnchor.BOTTOM_LEFT, x: 40, y: h - 44 },
      { anchor: PillAnchor.BOTTOM_RIGHT, x: w - 40, y: h - 44 }
    ];
  }

  positionFloatingPill() {
    if (this.prefs.pillAnchor === PillAnchor.TOP_DOCKED) return;
    const slot = this.getDropSlotCoords().find((s) => s.anchor === this.prefs.pillAnchor) || this.getDropSlotCoords()[2];
    this.floatingPill.style.left = `${Math.round(slot.x - 24)}px`;
    this.floatingPill.style.top = `${Math.round(slot.y - 24)}px`;
  }

  bindPillInteractions(el, isDocked) {
    el.addEventListener('pointerdown', (e) => {
      e.preventDefault();
      e.stopPropagation();
      try { el.setPointerCapture(e.pointerId); } catch {}
      this.pillDrag = {
        pointerId: e.pointerId,
        startX: e.clientX,
        startY: e.clientY,
        dragging: false,
        isDocked
      };
    });

    el.addEventListener('pointermove', (e) => {
      if (!this.pillDrag || e.pointerId !== this.pillDrag.pointerId) return;
      const dx = e.clientX - this.pillDrag.startX;
      const dy = e.clientY - this.pillDrag.startY;
      if (!this.pillDrag.dragging && Math.hypot(dx, dy) > 10) {
        this.pillDrag.dragging = true;
        this.showDropZones();
        this.floatingPill.classList.remove('hidden');
      }
      if (this.pillDrag.dragging) {
        const rect = this.container.getBoundingClientRect();
        const lx = e.clientX - rect.left;
        const ly = e.clientY - rect.top;
        this.floatingPill.style.left = `${Math.round(lx - 24)}px`;
        this.floatingPill.style.top = `${Math.round(ly - 24)}px`;
        this.highlightNearestDropZone(lx, ly);
      }
    });

    const endPill = (e) => {
      if (!this.pillDrag || e.pointerId !== this.pillDrag.pointerId) return;
      const wasDrag = this.pillDrag.dragging;
      this.pillDrag = null;
      if (wasDrag) {
        const rect = this.container.getBoundingClientRect();
        const nearest = this.findNearestDropSlot(e.clientX - rect.left, e.clientY - rect.top);
        this.prefs.pillAnchor = nearest.anchor;
        savePrefs(this.prefs);
        this.dropZonesEl.classList.add('hidden');
        this.refreshHud();
      } else {
        const rect = el.getBoundingClientRect();
        const crect = this.container.getBoundingClientRect();
        const ox = this.lastPenScreen ? this.lastPenScreen.x : (rect.left - crect.left + 24);
        const oy = this.lastPenScreen ? this.lastPenScreen.y : (rect.top - crect.top + 24);
        this.sao.open(ox, oy, this.getSaoState());
      }
    };
    el.addEventListener('pointerup', endPill);
    el.addEventListener('pointercancel', endPill);
  }

  showDropZones() {
    this.dropZonesEl.innerHTML = '';
    for (const s of this.getDropSlotCoords()) {
      const slot = document.createElement('div');
      slot.className = 'drop-zone-slot';
      slot.dataset.anchor = String(s.anchor);
      slot.style.left = `${s.x}px`;
      slot.style.top = `${s.y}px`;
      this.dropZonesEl.appendChild(slot);
    }
    this.dropZonesEl.classList.remove('hidden');
  }

  findNearestDropSlot(x, y) {
    let best = null, bestD = Infinity;
    for (const s of this.getDropSlotCoords()) {
      const d = Math.hypot(x - s.x, y - s.y);
      if (d < bestD) { bestD = d; best = s; }
    }
    return best;
  }

  highlightNearestDropZone(x, y) {
    const nearest = this.findNearestDropSlot(x, y);
    for (const el of this.dropZonesEl.children) {
      el.classList.toggle('highlight', Number(el.dataset.anchor) === nearest.anchor);
    }
  }

  // ---- Menús y carril de páginas ----

  togglePageRail() {
    const opening = this.pageRail.classList.contains('hidden');
    this.pageRail.classList.toggle('hidden', !opening);
    if (opening) this.renderPageRail();
  }

  renderPageRail() {
    if (!this.notebook) return;
    this.pageRail.innerHTML = '';
    const hdr = document.createElement('div');
    hdr.className = 'page-rail-header';
    const ttl = document.createElement('span');
    ttl.textContent = t('rail_title');
    const addBtn = document.createElement('button');
    addBtn.className = 'choice-chip selected';
    addBtn.textContent = t('rail_add_page');
    addBtn.onclick = () => this.host.onAddPage();
    hdr.append(ttl, addBtn);
    this.pageRail.appendChild(hdr);

    const list = document.createElement('div');
    list.className = 'page-rail-list';
    this.notebook.pageOrder.forEach((pid, idx) => {
      const row = document.createElement('div');
      row.className = `page-rail-item ${idx === this.pageIndex ? 'active' : ''}`;
      const lbl = document.createElement('span');
      lbl.textContent = t('rail_page_label', idx + 1);
      lbl.style.flex = '1';
      row.onclick = () => this.host.onSelectPage(idx);
      row.appendChild(lbl);

      if (this.notebook.pageOrder.length > 1) {
        const del = document.createElement('button');
        del.className = 'page-rail-del';
        del.textContent = '×';
        del.onclick = (e) => {
          e.stopPropagation();
          this.host.onDeletePage(idx);
        };
        row.appendChild(del);
      }
      list.appendChild(row);
    });
    this.pageRail.appendChild(list);
  }

  openMoreMenu(anchorEl) {
    const items = [
      { label: t('menu_export'), action: () => this.host.onOpenExportDialog() },
      { label: t('menu_backup'), action: () => this.host.onBackupNotebook() },
      { label: t('menu_use_page_as_cover'), action: () => this.host.onUsePageAsCover() }
    ];
    if (this.page?.backgroundTintArgb) {
      items.push({
        label: t('menu_clear_bg_tint'),
        action: () => {
          this.pushUndoSnapshot();
          this.page.backgroundTintArgb = 0;
          this.scheduleAutosave();
          this.render();
          this.host.onToast(t('notice_fill_cleared'));
        }
      });
    }
    items.push(
      { label: t('menu_language_switch'), action: () => this.host.onToggleLanguage() },
      { label: t('menu_show_guide'), action: () => this.host.onOpenGuide() }
    );
    this.host.onShowPopupMenu(anchorEl, items);
  }

  openTextComposer(existingBox) {
    this.host.onOpenTextDialog(existingBox, this.prefs.textFontSizePt, (result) => {
      if (result.deleteBox && existingBox) {
        this.pushUndoSnapshot();
        this.page.textBoxes = this.page.textBoxes.filter((x) => x.id !== existingBox.id);
        this.selection = null;
        this.scheduleAutosave();
        this.refreshHud();
        this.render();
        return;
      }
      if (!result.text) return;
      this.prefs.textFontSizePt = result.fontSizePt;
      savePrefs(this.prefs);
      this.pushUndoSnapshot();
      if (existingBox) {
        existingBox.text = result.text;
        existingBox.fontSizePt = result.fontSizePt;
      } else {
        const w = this.canvas.clientWidth || window.innerWidth;
        const h = this.canvas.clientHeight || window.innerHeight;
        const pos = this.screenToWorld(w * 0.35, h * 0.35);
        this.page.textBoxes.push({
          id: newUuid(),
          x: pos.x,
          y: pos.y,
          maxWidthPt: 280,
          cachedHeightPt: result.fontSizePt * 1.5,
          fontSizePt: result.fontSizePt,
          color: { ...this.activeColor },
          opacity: 1.0,
          flags: 0,
          text: result.text,
          createdAtMs: Date.now()
        });
      }
      this.scheduleAutosave();
      this.refreshHud();
      this.render();
    });
  }

  // ---- Historial Undo / Redo ----

  snapshotPageState() {
    return {
      backgroundTintArgb: this.page.backgroundTintArgb || 0,
      strokes: this.page.strokes.map((s) => ({
        ...s,
        color: { ...s.color },
        dx: new Float32Array(s.dx),
        dy: new Float32Array(s.dy),
        pressure: new Float32Array(s.pressure),
        dtMs: new Uint16Array(s.dtMs)
      })),
      fills: this.page.fills.map((f) => ({
        ...f,
        color: { ...f.color },
        dx: new Float32Array(f.dx),
        dy: new Float32Array(f.dy)
      })),
      textBoxes: this.page.textBoxes.map((tb) => ({ ...tb, color: { ...tb.color } }))
    };
  }

  restorePageSnapshot(snap) {
    this.page.backgroundTintArgb = snap.backgroundTintArgb || 0;
    this.page.strokes = snap.strokes;
    this.page.fills = snap.fills;
    this.page.textBoxes = snap.textBoxes;
  }

  pushUndoSnapshot(customSnap = null) {
    this.undoStack.push(customSnap || this.snapshotPageState());
    if (this.undoStack.length > MAX_UNDO) this.undoStack.shift();
    this.redoStack = [];
    this.refreshHud();
  }

  undo() {
    if (this.undoStack.length === 0) return;
    this.redoStack.push(this.snapshotPageState());
    this.restorePageSnapshot(this.undoStack.pop());
    this.selection = null;
    this.scheduleAutosave();
    this.refreshHud();
    this.render();
  }

  redo() {
    if (this.redoStack.length === 0) return;
    this.undoStack.push(this.snapshotPageState());
    this.restorePageSnapshot(this.redoStack.pop());
    this.selection = null;
    this.scheduleAutosave();
    this.refreshHud();
    this.render();
  }

  scheduleAutosave() {
    this.syncCameraToPage();
    clearTimeout(this.autosaveTimer);
    this.autosaveTimer = setTimeout(() => {
      this.host.onSavePageNow();
    }, 350);
  }

  flushAutosave() {
    clearTimeout(this.autosaveTimer);
    this.syncCameraToPage();
  }

  syncCameraToPage() {
    if (!this.page) return;
    this.page.camX = this.camX;
    this.page.camY = this.camY;
    this.page.zoom = this.zoom;
  }

  // ---- Eventos PointerEvents (Apple Pencil + 2 dedos + mouse) ----

  bindCanvasEvents() {
    // Evitar menú contextual o selección al dejar apoyado el Apple Pencil en Safari iPadOS.
    this.canvas.addEventListener('contextmenu', (e) => e.preventDefault());
    this.canvas.addEventListener('touchstart', (e) => e.preventDefault(), { passive: false });

    this.canvas.addEventListener('pointerdown', (e) => {
      if (!this.page) return;
      e.preventDefault();
      this.pageRail.classList.add('hidden');

      const rect = this.canvas.getBoundingClientRect();
      const sx = e.clientX - rect.left;
      const sy = e.clientY - rect.top;

      // Manejo de dedos táctiles (pan/zoom 2 dedos + 2-finger tap borrador + rechazo palma).
      if (e.pointerType === 'touch') {
        this.touchPointers.set(e.pointerId, { x: sx, y: sy, startX: sx, startY: sy, time: e.timeStamp });
        if (this.touchPointers.size === 2) {
          this.cancelActivePenStroke();
          const pts = [...this.touchPointers.values()];
          const dist = Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y);
          const midX = (pts[0].x + pts[1].x) * 0.5;
          const midY = (pts[0].y + pts[1].y) * 0.5;
          this.pinchState = {
            startDist: Math.max(12, dist),
            startZoom: this.zoom,
            worldMid: this.screenToWorld(midX, midY),
            moved: false
          };
          this.twoFingerTapStart = { time: performance.now(), moved: false };
          return;
        }
        if (this.prefs.fingerLock || this.activePenId !== null) {
          return; // Palma o dedo ignorado en modo Solo lápiz.
        }
      }

      // A partir de aquí: Apple Pencil (pen), ratón (mouse), o dedo si Finger-Lock está desactivado.
      if (this.activePenId !== null) return;
      this.activePenId = e.pointerId;
      this.lastPenScreen = { x: sx, y: sy };
      try { this.canvas.setPointerCapture(e.pointerId); } catch {}

      const world = this.screenToWorld(sx, sy);

      // Si hay selección de Lazo activa, comprobar si agarra esquina (escalar) o interior (mover).
      if (this.selection) {
        const hit = this.hitTestLassoHandles(sx, sy);
        if (hit) {
          const b = this.selection.bounds;
          const ax = (b.minX + b.maxX) * 0.5;
          const ay = (b.minY + b.maxY) * 0.5;
          this.selDrag = {
            mode: hit,
            anchorX: ax,
            anchorY: ay,
            startX: world.x,
            startY: world.y,
            startDist: Math.max(8, Math.hypot(world.x - ax, world.y - ay)),
            tx: 0,
            ty: 0,
            scale: 1,
            beforeSnap: this.snapshotPageState()
          };
          return;
        } else {
          this.selection = null;
          this.refreshHud();
          this.render();
        }
      }

      if (this.activeTool === ToolType.LASSO) {
        this.lassoPath = [world];
        this.render();
        return;
      }

      if (this.activeTool === ToolType.PRECISION_ERASER || this.activeTool === ToolType.STROKE_ERASER) {
        this.eraserActive = true;
        this.eraserBeforeSnap = this.snapshotPageState();
        this.eraserModified = false;
        this.lastEraseSample = { x: world.x, y: world.y, time: performance.now() };
        this.processEraseAt(sx, sy, world.x, world.y, e.pressure || 0.5, 0);
        return;
      }

      // Herramientas de escritura (Pluma, Lápiz, Resaltador)
      const baseW = this.getActiveWritingWidth();
      const opacity = this.activeTool === ToolType.HIGHLIGHTER ? this.prefs.highlighterOpacity : 1.0;
      this.liveStroke = {
        id: newUuid(),
        tool: this.activeTool,
        color: { ...this.activeColor },
        baseWidthPt: baseW,
        opacity,
        createdAtMs: Date.now(),
        originX: world.x,
        originY: world.y,
        dx: [0],
        dy: [0],
        pressure: [e.pointerType === 'pen' ? Math.max(0.08, e.pressure || 0.5) : 0.55],
        dtMs: [0],
        lastTime: performance.now()
      };
      this.penDownInfo = { sx, sy, startTime: performance.now(), maxMovePx: 0, snapped: false, rawStrokeBeforeSnap: null };
      this.startPenHoldSaoWatcher(sx, sy);
      this.render();
    });

    this.canvas.addEventListener('pointermove', (e) => {
      const rect = this.canvas.getBoundingClientRect();
      const sx = e.clientX - rect.left;
      const sy = e.clientY - rect.top;

      // Zoom / Pan con 2 dedos
      if (e.pointerType === 'touch' && this.touchPointers.has(e.pointerId)) {
        const ptr = this.touchPointers.get(e.pointerId);
        ptr.x = sx; ptr.y = sy;
        if (this.touchPointers.size === 2 && this.pinchState) {
          const pts = [...this.touchPointers.values()];
          const dist = Math.max(12, Math.hypot(pts[1].x - pts[0].x, pts[1].y - pts[0].y));
          const midX = (pts[0].x + pts[1].x) * 0.5;
          const midY = (pts[0].y + pts[1].y) * 0.5;
          if (Math.abs(dist - this.pinchState.startDist) > 10 || Math.hypot(pts[0].x - pts[0].startX, pts[0].y - pts[0].startY) > 12) {
            this.pinchState.moved = true;
            if (this.twoFingerTapStart) this.twoFingerTapStart.moved = true;
          }
          this.zoom = Math.max(0.25, Math.min(8.0, this.pinchState.startZoom * (dist / this.pinchState.startDist)));
          const s = this.getPxPerPt();
          this.camX = this.pinchState.worldMid.x - midX / s;
          this.camY = this.pinchState.worldMid.y - midY / s;
          this.btnZoom.textContent = `${Math.round(this.zoom * 100)}%`;
          this.render();
        }
        return;
      }

      if (e.pointerId !== this.activePenId) return;
      e.preventDefault();
      this.lastPenScreen = { x: sx, y: sy };

      if (this.selDrag) {
        const w = this.screenToWorld(sx, sy);
        if (this.selDrag.mode === 'move') {
          this.selDrag.tx = w.x - this.selDrag.startX;
          this.selDrag.ty = w.y - this.selDrag.startY;
        } else {
          const d = Math.max(8, Math.hypot(w.x - this.selDrag.anchorX, w.y - this.selDrag.anchorY));
          this.selDrag.scale = Math.max(0.2, Math.min(5.0, d / this.selDrag.startDist));
        }
        this.render();
        return;
      }

      if (this.lassoPath) {
        this.lassoPath.push(this.screenToWorld(sx, sy));
        this.render();
        return;
      }

      if (this.eraserActive) {
        const samples = e.getCoalescedEvents ? e.getCoalescedEvents() : [e];
        for (const ev of samples) {
          const ex = ev.clientX - rect.left;
          const ey = ev.clientY - rect.top;
          const ew = this.screenToWorld(ex, ey);
          const now = performance.now();
          const dt = Math.max(1, now - this.lastEraseSample.time) / 1000;
          const speed = Math.hypot(ew.x - this.lastEraseSample.x, ew.y - this.lastEraseSample.y) / dt;
          this.lastEraseSample = { x: ew.x, y: ew.y, time: now };
          this.processEraseAt(ex, ey, ew.x, ew.y, ev.pressure || 0.5, speed);
        }
        return;
      }

      if (!this.liveStroke) return;
      const samples = e.getCoalescedEvents ? e.getCoalescedEvents() : [e];
      for (const ev of samples) {
        const ex = ev.clientX - rect.left;
        const ey = ev.clientY - rect.top;
        const moveDist = Math.hypot(ex - this.penDownInfo.sx, ey - this.penDownInfo.sy);
        if (moveDist > this.penDownInfo.maxMovePx) this.penDownInfo.maxMovePx = moveDist;
        if (this.penDownInfo.maxMovePx > 7) {
          this.cancelPenHoldSao();
        }
        const ew = this.screenToWorld(ex, ey);
        const lastIdx = this.liveStroke.dx.length - 1;
        const lx = this.liveStroke.originX + this.liveStroke.dx[lastIdx];
        const ly = this.liveStroke.originY + this.liveStroke.dy[lastIdx];
        if (Math.hypot(ew.x - lx, ew.y - ly) >= 0.45) {
          const now = performance.now();
          this.liveStroke.dx.push(ew.x - this.liveStroke.originX);
          this.liveStroke.dy.push(ew.y - this.liveStroke.originY);
          this.liveStroke.pressure.push(ev.pointerType === 'pen' ? Math.max(0.08, ev.pressure || 0.5) : 0.55);
          this.liveStroke.dtMs.push(Math.min(65535, Math.round(now - this.liveStroke.lastTime)));
          this.liveStroke.lastTime = now;
          this.resetSmartShapeAndFillTimers(ex, ey);
        }
      }
      this.render();
    });

    const handleEnd = (e) => {
      if (e.pointerType === 'touch' && this.touchPointers.has(e.pointerId)) {
        this.touchPointers.delete(e.pointerId);
        if (this.touchPointers.size === 0) {
          if (this.twoFingerTapStart && !this.twoFingerTapStart.moved && (performance.now() - this.twoFingerTapStart.time) < 260) {
            this.toggleEraserQuick();
          }
          if (this.pinchState?.moved) this.scheduleAutosave();
          this.pinchState = null;
          this.twoFingerTapStart = null;
        }
        return;
      }

      if (e.pointerId !== this.activePenId) return;
      this.activePenId = null;
      this.cancelPenHoldSao();
      clearTimeout(this.shapeHoldTimer);
      clearTimeout(this.fillHoldTimer);

      if (this.selDrag) {
        const d = this.selDrag;
        this.selDrag = null;
        if (Math.abs(d.tx) > 0.5 || Math.abs(d.ty) > 0.5 || Math.abs(d.scale - 1) > 0.01) {
          this.pushUndoSnapshot(d.beforeSnap);
          applyAffineTransformToSelection(this.page, this.selection, d.anchorX, d.anchorY, d.scale, d.tx, d.ty);
          // Recalcular bounding box
          const b = this.selection.bounds;
          const mapX = (x) => d.anchorX + (x - d.anchorX) * d.scale + d.tx;
          const mapY = (y) => d.anchorY + (y - d.anchorY) * d.scale + d.ty;
          this.selection.bounds = {
            minX: mapX(b.minX), minY: mapY(b.minY), maxX: mapX(b.maxX), maxY: mapY(b.maxY)
          };
          this.scheduleAutosave();
        }
        this.render();
        return;
      }

      if (this.lassoPath) {
        const poly = this.lassoPath;
        this.lassoPath = null;
        if (poly.length >= 4) {
          this.selection = selectByLassoPolygon(this.page, poly);
        }
        this.refreshHud();
        this.render();
        return;
      }

      if (this.eraserActive) {
        this.eraserActive = false;
        this.eraserCursor = null;
        if (this.eraserModified && this.eraserBeforeSnap) {
          this.pushUndoSnapshot(this.eraserBeforeSnap);
          this.scheduleAutosave();
        }
        this.eraserBeforeSnap = null;
        this.render();
        return;
      }

      if (this.liveStroke) {
        const finalized = this.sealLiveStroke(this.liveStroke);
        const rawBeforeSnap = this.penDownInfo?.rawStrokeBeforeSnap;
        const wasSnapped = this.penDownInfo?.snapped;
        this.liveStroke = null;
        this.penDownInfo = null;

        if (wasSnapped && rawBeforeSnap) {
          // 1.º Undo recupera el trazo crudo antes del ajuste Smart Shape.
          this.pushUndoSnapshot();
          this.page.strokes.push(rawBeforeSnap);
          this.pushUndoSnapshot();
          this.page.strokes.pop();
          for (const st of finalized) this.page.strokes.push(st);
        } else {
          this.pushUndoSnapshot();
          for (const st of finalized) this.page.strokes.push(st);
        }
        this.scheduleAutosave();
        this.render();
      }
    };

    this.canvas.addEventListener('pointerup', handleEnd);
    this.canvas.addEventListener('pointercancel', handleEnd);

    // Zoom con rueda de ratón en escritorio/trackpad iPad
    this.canvas.addEventListener('wheel', (e) => {
      if (!this.page) return;
      e.preventDefault();
      const rect = this.canvas.getBoundingClientRect();
      const sx = e.clientX - rect.left, sy = e.clientY - rect.top;
      const before = this.screenToWorld(sx, sy);
      const factor = e.deltaY < 0 ? 1.1 : 0.91;
      this.zoom = Math.max(0.25, Math.min(8.0, this.zoom * factor));
      const s = this.getPxPerPt();
      this.camX = before.x - sx / s;
      this.camY = before.y - sy / s;
      this.btnZoom.textContent = `${Math.round(this.zoom * 100)}%`;
      this.scheduleAutosave();
      this.render();
    }, { passive: false });
  }

  sealLiveStroke(ls) {
    if (Array.isArray(ls.snappedStrokes)) return ls.snappedStrokes;
    return [{
      id: ls.id,
      tool: ls.tool,
      color: { ...ls.color },
      baseWidthPt: ls.baseWidthPt,
      opacity: ls.opacity,
      createdAtMs: ls.createdAtMs,
      originX: ls.originX,
      originY: ls.originY,
      dx: Float32Array.from(ls.dx),
      dy: Float32Array.from(ls.dy),
      pressure: Float32Array.from(ls.pressure),
      dtMs: Uint16Array.from(ls.dtMs)
    }];
  }

  // ---- Punta quieta SAO sin rayas + anillo visual ----

  startPenHoldSaoWatcher(sx, sy) {
    this.cancelPenHoldSao();
    const startT = performance.now();
    this.holdRingAnim = { x: sx, y: sy, startT, duration: 420 };
    const tick = () => {
      if (!this.holdRingAnim) return;
      this.render();
      if (performance.now() - startT < 430) {
        requestAnimationFrame(tick);
      }
    };
    requestAnimationFrame(tick);

    this.penHoldTimer = setTimeout(() => {
      if (!this.liveStroke || !this.penDownInfo || this.penDownInfo.maxMovePx > 7) return;
      // Borrar por completo el puntito/raya inicial antes de abrir el menú radial SAO.
      this.cancelActivePenStroke();
      this.sao.open(sx, sy, this.getSaoState());
    }, 420);
  }

  cancelPenHoldSao() {
    clearTimeout(this.penHoldTimer);
    this.penHoldTimer = null;
    if (this.holdRingAnim) {
      this.holdRingAnim = null;
      this.render();
    }
  }

  cancelActivePenStroke() {
    this.cancelPenHoldSao();
    clearTimeout(this.shapeHoldTimer);
    clearTimeout(this.fillHoldTimer);
    this.liveStroke = null;
    this.penDownInfo = null;
    this.activePenId = null;
    this.render();
  }

  // ---- Smart Shapes (0.52 s) y Relleno por pausa (2.0 s) ----

  resetSmartShapeAndFillTimers(sx, sy) {
    clearTimeout(this.shapeHoldTimer);
    clearTimeout(this.fillHoldTimer);
    if (!this.liveStroke || !this.penDownInfo) return;

    if (this.getEffectiveSmartShapes() && !this.penDownInfo.snapped && this.liveStroke.dx.length >= 6) {
      this.shapeHoldTimer = setTimeout(() => {
        if (!this.liveStroke || !this.penDownInfo || this.penDownInfo.snapped) return;
        const raw = this.sealLiveStroke(this.liveStroke)[0];
        const res = recognizeSmartShape(raw);
        if (res && res.strokes.length > 0) {
          this.penDownInfo.snapped = true;
          this.penDownInfo.rawStrokeBeforeSnap = raw;
          this.liveStroke.snappedStrokes = res.strokes;
          this.host.onToast(t('notice_shape_snapped'));
          this.render();
        }
      }, 520);
    }

    // Relleno automático si mantiene 2.0 s tras cerrar un contorno.
    this.fillHoldTimer = setTimeout(() => {
      if (!this.liveStroke) return;
      const committed = this.sealLiveStroke(this.liveStroke);
      const b = committed[0];
      const worldCenter = this.screenToWorld(sx, sy);
      // Guardar trazo y probar relleno en su interior.
      this.pushUndoSnapshot();
      for (const st of committed) this.page.strokes.push(st);
      this.liveStroke = null;
      this.penDownInfo = null;
      this.activePenId = null;
      const cx = b.originX + b.dx[Math.floor(b.dx.length * 0.5)] * 0.5;
      const cy = b.originY + b.dy[Math.floor(b.dy.length * 0.5)] * 0.5;
      const fill = detectClosedFillAtPoint(this.page, cx, cy, this.activeColor)
        || detectClosedFillAtPoint(this.page, worldCenter.x, worldCenter.y, this.activeColor);
      if (fill) {
        this.page.fills.push(fill);
        this.host.onToast(t('notice_fill_applied'));
      }
      this.scheduleAutosave();
      this.render();
    }, 2000);
  }

  applyColorFillAtScreen(sx, sy, colorToken) {
    if (!this.page) return;
    const w = this.screenToWorld(sx, sy);
    const fill = detectClosedFillAtPoint(this.page, w.x, w.y, colorToken);
    this.pushUndoSnapshot();
    if (fill) {
      this.page.fills.push(fill);
      this.host.onToast(t('notice_fill_applied'));
    } else {
      const argb = resolveColorArgb(colorToken, this.page.theme, false);
      this.page.backgroundTintArgb = argb;
      this.host.onToast(t('notice_bg_tinted'));
    }
    this.scheduleAutosave();
    this.render();
  }

  // ---- Borrador de precisión dinámico y borrador de trazo ----

  processEraseAt(sx, sy, wx, wy, pressure, speedPtPerSec) {
    const isPrecision = this.activeTool === ToolType.PRECISION_ERASER;
    const baseR = this.prefs.eraserRadiusPt;
    const dynR = isPrecision ? computeDynamicEraserRadius(baseR, speedPtPerSec, pressure) : baseR;
    this.eraserCursor = { x: sx, y: sy, rScreen: dynR * this.getPxPerPt() };

    const nextStrokes = [];
    let changed = false;
    for (const s of this.page.strokes) {
      if (isPrecision) {
        const res = splitStrokeByCircle(s, wx, wy, dynR);
        if (res.modified) {
          changed = true;
          for (const piece of res.pieces) nextStrokes.push(piece);
        } else {
          nextStrokes.push(s);
        }
      } else {
        if (hitTestStroke(s, wx, wy, dynR)) {
          changed = true;
        } else {
          nextStrokes.push(s);
        }
      }
    }
    if (changed) {
      this.page.strokes = nextStrokes;
      this.eraserModified = true;
    }

    // También borra FillRegions si el borrador pasa sobre su centro/interior.
    const nextFills = this.page.fills.filter((f) => {
      let inside = false;
      for (let i = 0; i < f.dx.length; i++) {
        if (Math.hypot((f.originX + f.dx[i]) - wx, (f.originY + f.dy[i]) - wy) <= dynR) {
          inside = true; break;
        }
      }
      if (inside) { this.eraserModified = true; return false; }
      return true;
    });
    this.page.fills = nextFills;

    this.render();
  }

  // ---- Lazo: manijas de esquina y borrado ----

  hitTestLassoHandles(sx, sy) {
    if (!this.selection) return null;
    const b = this.selection.bounds;
    const tl = this.worldToScreen(b.minX, b.minY);
    const br = this.worldToScreen(b.maxX, b.maxY);
    const corners = [
      { x: tl.x, y: tl.y }, { x: br.x, y: tl.y },
      { x: tl.x, y: br.y }, { x: br.x, y: br.y }
    ];
    for (const c of corners) {
      if (Math.hypot(sx - c.x, sy - c.y) <= 22) return 'scale';
    }
    if (sx >= tl.x - 10 && sx <= br.x + 10 && sy >= tl.y - 10 && sy <= br.y + 10) {
      return 'move';
    }
    return null;
  }

  deleteLassoSelection() {
    if (!this.selection) return;
    this.pushUndoSnapshot();
    this.page.strokes = this.page.strokes.filter((s) => !this.selection.strokeIds.has(s.id));
    this.page.fills = this.page.fills.filter((f) => !this.selection.fillIds.has(f.id));
    this.page.textBoxes = this.page.textBoxes.filter((tb) => !this.selection.textIds.has(tb.id));
    this.selection = null;
    this.scheduleAutosave();
    this.refreshHud();
    this.render();
  }

  // ---- Renderizado principal ----

  render() {
    if (!this.page) return;
    const w = this.canvas.clientWidth || window.innerWidth;
    const h = this.canvas.clientHeight || window.innerHeight;
    const ctx = this.ctx;
    const pxPerPt = this.getPxPerPt();

    let liveRenderObj = null;
    if (this.liveStroke) {
      if (Array.isArray(this.liveStroke.snappedStrokes)) {
        liveRenderObj = this.liveStroke.snappedStrokes[0];
      } else {
        liveRenderObj = this.liveStroke;
      }
    }

    const selPreview = this.selDrag ? {
      strokeIds: this.selection.strokeIds,
      fillIds: this.selection.fillIds,
      textIds: this.selection.textIds,
      anchorX: this.selDrag.anchorX,
      anchorY: this.selDrag.anchorY,
      scale: this.selDrag.scale,
      tx: this.selDrag.tx,
      ty: this.selDrag.ty
    } : null;

    renderPageToCanvas(ctx, this.page, this.camX, this.camY, pxPerPt, w, h, {
      includeTemplate: true,
      forcePrintableLight: false,
      liveStroke: liveRenderObj,
      selectionPreview: selPreview
    });

    // Si Smart Shapes generó una flecha (2 trazos), dibujar el segundo trazo en vivo también.
    if (this.liveStroke && Array.isArray(this.liveStroke.snappedStrokes) && this.liveStroke.snappedStrokes.length > 1) {
      ctx.save();
      ctx.scale(pxPerPt, pxPerPt);
      ctx.translate(-this.camX, -this.camY);
      for (let i = 1; i < this.liveStroke.snappedStrokes.length; i++) {
        drawStroke(ctx, this.liveStroke.snappedStrokes[i], this.page.theme, false);
      }
      ctx.restore();
    }

    // Anillo visual limpio de espera al sostener la punta para abrir SAO (reemplazo visual de vibración en iPad).
    if (this.holdRingAnim && this.penDownInfo && this.penDownInfo.maxMovePx <= 7) {
      const elapsed = performance.now() - this.holdRingAnim.startT;
      if (elapsed > 140) {
        const prog = Math.min(1, (elapsed - 140) / (this.holdRingAnim.duration - 140));
        ctx.save();
        ctx.strokeStyle = '#E06B50';
        ctx.lineWidth = 3;
        ctx.beginPath();
        ctx.arc(this.holdRingAnim.x, this.holdRingAnim.y, 18, -Math.PI * 0.5, -Math.PI * 0.5 + prog * Math.PI * 2);
        ctx.stroke();
        ctx.restore();
      }
    }

    // Cursor del borrador dinámico
    if (this.eraserCursor) {
      ctx.save();
      ctx.strokeStyle = '#E06B50';
      ctx.fillStyle = 'rgba(200, 75, 53, 0.14)';
      ctx.lineWidth = 1.8;
      ctx.setLineDash(this.activeTool === ToolType.STROKE_ERASER ? [5, 4] : []);
      ctx.beginPath();
      ctx.arc(this.eraserCursor.x, this.eraserCursor.y, Math.max(5, this.eraserCursor.rScreen), 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      ctx.restore();
    }

    // Trazo libre del Lazo
    if (this.lassoPath && this.lassoPath.length > 1) {
      ctx.save();
      ctx.strokeStyle = '#E06B50';
      ctx.lineWidth = 2;
      ctx.setLineDash([6, 4]);
      ctx.beginPath();
      const p0 = this.worldToScreen(this.lassoPath[0].x, this.lassoPath[0].y);
      ctx.moveTo(p0.x, p0.y);
      for (let i = 1; i < this.lassoPath.length; i++) {
        const pi = this.worldToScreen(this.lassoPath[i].x, this.lassoPath[i].y);
        ctx.lineTo(pi.x, pi.y);
      }
      ctx.stroke();
      ctx.restore();
    }

    // Marco y 4 manijas de esquina de la selección Lazo activa
    if (this.selection) {
      const b = this.selection.bounds;
      const mapX = (x) => this.selDrag ? (this.selDrag.anchorX + (x - this.selDrag.anchorX) * this.selDrag.scale + this.selDrag.tx) : x;
      const mapY = (y) => this.selDrag ? (this.selDrag.anchorY + (y - this.selDrag.anchorY) * this.selDrag.scale + this.selDrag.ty) : y;
      const tl = this.worldToScreen(mapX(b.minX), mapY(b.minY));
      const br = this.worldToScreen(mapX(b.maxX), mapY(b.maxY));

      ctx.save();
      ctx.strokeStyle = '#E06B50';
      ctx.lineWidth = 1.8;
      ctx.setLineDash([6, 4]);
      ctx.strokeRect(tl.x, tl.y, br.x - tl.x, br.y - tl.y);
      ctx.setLineDash([]);
      ctx.fillStyle = '#FAF7F2';
      for (const [cx, cy] of [[tl.x, tl.y], [br.x, tl.y], [tl.x, br.y], [br.x, br.y]]) {
        ctx.beginPath();
        ctx.arc(cx, cy, 6.5, 0, Math.PI * 2);
        ctx.fill();
        ctx.stroke();
      }
      ctx.restore();
    }
  }
}
