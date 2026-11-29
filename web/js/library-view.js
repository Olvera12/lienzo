/**
 * Pantalla de Biblioteca estilo Panels (v1.2 PWA).
 * - En iPad horizontal: panel lateral izquierdo (buscador, Todas/Recientes, acciones con íconos, idioma al pie)
 *   + estantería derecha de portadas verticales 3:4 apiladas.
 * - En vertical / iPhone: cabecera minimalista con íconos compactos y portadas 3:4.
 * - Soporta portadas por foto, portada dibujada en hoja 1 o carpeta minimalista limpia Panels (sin OCR).
 */

import { CoverMode, ThemeId } from './codec-lnz1.js';
import { getActiveLang, t } from './i18n.js';
import { iconSvg } from './icons.js';

export class LibraryView {
  constructor(container, callbacks) {
    this.container = container;
    this.cb = callbacks;
    this.notebooks = [];
    this.coversMap = new Map();
    this.filterRecentOnly = false;
    this.searchQuery = '';
    this.buildDom();
  }

  buildDom() {
    this.container.innerHTML = '';

    // 1. Panel lateral estilo Panels
    this.sidebar = document.createElement('aside');
    this.sidebar.className = 'panels-sidebar';
    this.container.appendChild(this.sidebar);

    // 2. Estantería principal derecha
    this.main = document.createElement('main');
    this.main.className = 'panels-main';
    this.container.appendChild(this.main);

    this.renderChrome();
  }

  setData(notebooks, coversMap) {
    this.notebooks = notebooks || [];
    this.coversMap = coversMap || new Map();
    this.renderGrid();
  }

  refreshTranslations() {
    this.renderChrome();
    this.renderGrid();
  }

  renderChrome() {
    const prevSearch = this.searchQuery;

    // ---- Barra lateral ----
    this.sidebar.innerHTML = '';
    const searchWrap = document.createElement('div');
    searchWrap.className = 'sidebar-search';
    searchWrap.innerHTML = iconSvg('search', 16);
    const searchInput = document.createElement('input');
    searchInput.type = 'search';
    searchInput.placeholder = t('library_search_hint');
    searchInput.value = prevSearch;
    searchInput.addEventListener('input', () => {
      this.searchQuery = searchInput.value.trim().toLowerCase();
      this.renderGrid();
    });
    searchWrap.appendChild(searchInput);
    this.sidebar.appendChild(searchWrap);

    this.sidebar.appendChild(this.makeSectionLabel('library_section_libraries'));

    this.btnAll = this.makeSidebarBtn('library', t('library_filter_all'), !this.filterRecentOnly, true, () => {
      this.filterRecentOnly = false;
      this.renderChrome();
      this.renderGrid();
    });
    this.btnRecent = this.makeSidebarBtn('clock', t('library_filter_recent'), this.filterRecentOnly, false, () => {
      this.filterRecentOnly = true;
      this.renderChrome();
      this.renderGrid();
    });
    this.sidebar.append(this.btnAll, this.btnRecent);

    this.sidebar.appendChild(this.makeSectionLabel('library_section_actions'));

    this.sidebar.append(
      this.makeSidebarBtn('plus', t('library_new_notebook'), false, true, () => this.cb.onOpenCreateDialog()),
      this.makeSidebarBtn('import', t('library_import_backup'), false, false, () => this.cb.onImportBackup()),
      this.makeSidebarBtn('guide', t('menu_show_guide'), false, false, () => this.cb.onOpenGuide())
    );

    const spacer = document.createElement('div');
    spacer.className = 'sidebar-spacer';
    this.sidebar.appendChild(spacer);

    const langBtn = document.createElement('button');
    langBtn.className = 'sidebar-lang';
    langBtn.textContent = t('menu_language_switch');
    langBtn.onclick = () => this.cb.onToggleLanguage();
    this.sidebar.appendChild(langBtn);

    // ---- Área principal ----
    this.main.innerHTML = '';
    const header = document.createElement('header');
    header.className = 'panels-header';

    const titleBox = document.createElement('div');
    titleBox.className = 'panels-title';
    titleBox.innerHTML = `<h1>${this.escapeHtml(t(this.filterRecentOnly ? 'library_filter_recent' : 'library_filter_all'))}</h1><p>${this.escapeHtml(t('library_subtitle'))}</p>`;

    const actions = document.createElement('div');
    actions.className = 'panels-header-actions';

    const btnNew = document.createElement('button');
    btnNew.className = 'btn-primary-chip';
    btnNew.innerHTML = `${iconSvg('plus', 18)}<span>${this.escapeHtml(t('library_new_notebook'))}</span>`;
    btnNew.onclick = () => this.cb.onOpenCreateDialog();
    actions.appendChild(btnNew);

    const btnImportCompact = document.createElement('button');
    btnImportCompact.className = 'btn-icon-sq compact-only';
    btnImportCompact.innerHTML = iconSvg('import', 19);
    btnImportCompact.title = t('library_import_backup');
    btnImportCompact.onclick = () => this.cb.onImportBackup();
    actions.appendChild(btnImportCompact);

    const btnMoreCompact = document.createElement('button');
    btnMoreCompact.className = 'btn-icon-sq compact-only';
    btnMoreCompact.innerHTML = iconSvg('more', 19);
    btnMoreCompact.title = t('hud_more');
    btnMoreCompact.onclick = (e) => {
      this.cb.onShowPopupMenu(e.currentTarget, [
        { label: t('menu_language_switch'), action: () => this.cb.onToggleLanguage() },
        { label: t('menu_show_guide'), action: () => this.cb.onOpenGuide() }
      ]);
    };
    actions.appendChild(btnMoreCompact);

    header.append(titleBox, actions);
    this.main.appendChild(header);

    this.scrollWrap = document.createElement('div');
    this.scrollWrap.className = 'panels-scroll';
    this.gridEl = document.createElement('div');
    this.gridEl.className = 'panels-grid';
    this.emptyEl = document.createElement('div');
    this.emptyEl.className = 'panels-empty hidden';
    this.emptyEl.textContent = t('library_empty_hint');
    this.scrollWrap.append(this.emptyEl, this.gridEl);
    this.main.appendChild(this.scrollWrap);
  }

  renderGrid() {
    if (!this.gridEl) return;
    let visible = this.notebooks.filter((m) => {
      if (!this.searchQuery) return true;
      return (m.title || '').toLowerCase().includes(this.searchQuery);
    });
    if (this.filterRecentOnly) visible = visible.slice(0, 8);

    this.gridEl.innerHTML = '';
    if (visible.length === 0) {
      this.emptyEl.classList.remove('hidden');
      return;
    }
    this.emptyEl.classList.add('hidden');

    const locale = getActiveLang() === 'es' ? 'es-MX' : 'en-US';
    const dateFmt = new Intl.DateTimeFormat(locale, { day: '2-digit', month: 'short' });

    for (const meta of visible) {
      const card = document.createElement('article');
      card.className = 'panels-card';
      card.onclick = () => this.cb.onOpenNotebook(meta);

      // Pulsación larga en iPad abre el menú de tarjeta.
      let lpTimer = null;
      card.addEventListener('pointerdown', (e) => {
        if (e.target.closest('.card-more-btn')) return;
        lpTimer = setTimeout(() => {
          this.openCardMenu(card, meta);
          lpTimer = null;
        }, 520);
      });
      const cancelLp = () => { if (lpTimer) { clearTimeout(lpTimer); lpTimer = null; } };
      card.addEventListener('pointerup', cancelLp);
      card.addEventListener('pointermove', cancelLp);
      card.addEventListener('pointercancel', cancelLp);

      const pageCount = Math.max(1, (meta.pageOrder || []).length);
      const coverUrl = meta.coverMode !== CoverMode.NONE ? this.coversMap.get(meta.notebookId) : null;

      // Contenedor apilado 3:4 estilo Panels
      const stack = document.createElement('div');
      stack.className = 'cover-stack';
      if (pageCount > 1) {
        const b2 = document.createElement('div');
        b2.className = 'cover-stack-back layer-2';
        const b1 = document.createElement('div');
        b1.className = 'cover-stack-back layer-1';
        stack.append(b2, b1);
      }

      const front = document.createElement('div');
      front.className = 'cover-front';
      if (coverUrl) {
        const img = document.createElement('img');
        img.src = coverUrl;
        img.alt = meta.title || '';
        img.loading = 'lazy';
        front.appendChild(img);
      } else {
        front.innerHTML = this.buildMinimalFolderSvg(meta.coverTheme);
      }
      stack.appendChild(front);

      // Pie limpio: título bold + subtítulo gris + botón ⋯
      const footer = document.createElement('div');
      footer.className = 'card-footer';
      const metaCol = document.createElement('div');
      metaCol.className = 'card-meta';
      const titleEl = document.createElement('div');
      titleEl.className = 'card-title';
      titleEl.textContent = meta.title || t('default_notebook_title');
      const subEl = document.createElement('div');
      subEl.className = 'card-sub';
      const countTxt = pageCount === 1 ? t('library_page_single') : t('library_pages_count', pageCount);
      subEl.textContent = `${countTxt} · ${dateFmt.format(new Date(meta.updatedAtMs || Date.now()))}`;
      metaCol.append(titleEl, subEl);

      const moreBtn = document.createElement('button');
      moreBtn.className = 'card-more-btn';
      moreBtn.innerHTML = iconSvg('more', 18);
      moreBtn.title = t('hud_more');
      moreBtn.onclick = (e) => {
        e.stopPropagation();
        this.openCardMenu(moreBtn, meta);
      };
      footer.append(metaCol, moreBtn);

      card.append(stack, footer);
      this.gridEl.appendChild(card);
    }
  }

  openCardMenu(anchor, meta) {
    const items = [
      { label: t('action_set_cover_photo'), action: () => this.cb.onPickCoverPhoto(meta) }
    ];
    if (meta.coverMode && meta.coverMode !== CoverMode.NONE) {
      items.push({ label: t('action_clear_cover'), action: () => this.cb.onClearCover(meta) });
    }
    items.push(
      { label: t('action_rename'), action: () => this.cb.onRenameNotebook(meta) },
      { label: t('action_backup'), action: () => this.cb.onExportBackup(meta) },
      { label: t('action_delete'), danger: true, action: () => this.cb.onDeleteNotebook(meta) }
    );
    this.cb.onShowPopupMenu(anchor, items);
  }

  /** Silueta limpia de carpeta minimalista estilo Panels (sin texto ni OCR). */
  buildMinimalFolderSvg(themeId) {
    const dark = themeId !== ThemeId.WARM_PAPER && themeId !== ThemeId.LIGHT;
    const bg = dark ? '#211F1C' : '#E6DFD2';
    const tab = dark ? '#2E2A26' : '#D9D0C1';
    const front = dark ? '#282521' : '#F2ECE0';
    const border = dark ? '#423D37' : '#C5BBAE';
    const line = dark ? 'rgba(233,227,216,0.28)' : 'rgba(59,55,50,0.26)';
    return `<svg class="cover-folder-svg" viewBox="0 0 180 240" preserveAspectRatio="none" aria-hidden="true">
      <rect width="180" height="240" fill="${bg}"/>
      <path d="M26 70 Q26 60 36 60 L78 60 L90 76 L144 76 Q154 76 154 86 L154 176 Q154 186 144 186 L36 186 Q26 186 26 176 Z" fill="${tab}"/>
      <rect x="26" y="84" width="128" height="102" rx="10" fill="${front}" stroke="${border}" stroke-width="1.5"/>
      <rect x="40" y="98" width="28" height="4.5" rx="2.2" fill="#C84B35"/>
      <line x1="40" y1="158" x2="136" y2="158" stroke="${line}" stroke-width="1.6" stroke-linecap="round"/>
      <line x1="40" y1="168" x2="104" y2="168" stroke="${line}" stroke-width="1.6" stroke-linecap="round"/>
    </svg>`;
  }

  makeSectionLabel(key) {
    const el = document.createElement('div');
    el.className = 'sidebar-section';
    el.textContent = t(key);
    return el;
  }

  makeSidebarBtn(icon, label, active, accentIcon, onClick) {
    const btn = document.createElement('button');
    btn.className = `sidebar-item ${active ? 'active' : ''}`.trim();
    btn.innerHTML = `<span class="${accentIcon ? 'icon-accent' : ''}">${iconSvg(icon, 18)}</span><span>${this.escapeHtml(label)}</span>`;
    btn.onclick = onClick;
    return btn;
  }

  escapeHtml(s) {
    return String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  }
}
