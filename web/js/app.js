/**
 * Punto de entrada y orquestador principal de LienzoApp PWA (v1.2).
 * Conecta Biblioteca Panels, Lienzo Infinito, Onboarding visual, modales sin blur,
 * portadas 3:4, respaldo .lienzo (LNZ1 + ZIP) y Service Worker offline.
 */

import { CellSizePreset, CoverMode, TemplateType, ThemeId } from './codec-lnz1.js';
import { CanvasWorkspace } from './canvas-view.js';
import { downloadBlob, exportPageMedia, renderPageToCoverDataUrl } from './export.js';
import { isPageEmpty } from './geometry.js';
import { getActiveLang, t, toggleLang } from './i18n.js';
import { LibraryView } from './library-view.js';
import { OnboardingView } from './onboarding.js';
import {
  addPage, clearCover, createNotebook, cropImageFileToCoverDataUrl, deleteNotebook,
  deletePage, exportNotebookLienzoBytes, importNotebookLienzoBytes, listAllCoversMap,
  listNotebooks, loadPage, loadPrefs, renameNotebook, saveCoverDataUrl, savePage, savePrefs
} from './storage.js';

const libraryScreen = document.getElementById('library-screen');
const canvasScreen = document.getElementById('canvas-screen');
const onboardingScreen = document.getElementById('onboarding-screen');
const modalRoot = document.getElementById('modal-root');
const popupRoot = document.getElementById('popup-root');
const toastEl = document.getElementById('toast');
const fileImportInput = document.getElementById('file-import-lienzo');
const fileCoverInput = document.getElementById('file-pick-cover');

document.documentElement.lang = getActiveLang();

const prefs = loadPrefs();
let activeNotebook = null;
let activePage = null;
let activePageIndex = 0;
let pendingCoverTarget = null;
let toastTimer = null;

function showToast(msg) {
  toastEl.textContent = msg;
  toastEl.classList.remove('hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toastEl.classList.add('hidden'), 2400);
}

// ---- Popup contextual sin blur ----

function closePopup() {
  popupRoot.classList.add('hidden');
  popupRoot.innerHTML = '';
}

popupRoot.addEventListener('click', (e) => {
  if (e.target === popupRoot) closePopup();
});

function showPopupMenu(anchorEl, items) {
  closePopup();
  const rect = anchorEl.getBoundingClientRect();
  const menu = document.createElement('div');
  menu.className = 'popup-menu';
  for (const item of items) {
    const btn = document.createElement('button');
    btn.className = `popup-item ${item.danger ? 'danger' : ''}`.trim();
    btn.textContent = item.label;
    btn.onclick = () => {
      closePopup();
      item.action();
    };
    menu.appendChild(btn);
  }
  popupRoot.appendChild(menu);
  popupRoot.classList.remove('hidden');

  const mw = menu.offsetWidth || 220;
  const mh = menu.offsetHeight || 160;
  let left = Math.min(window.innerWidth - mw - 12, Math.max(12, rect.right - mw));
  let top = rect.bottom + 6;
  if (top + mh > window.innerHeight - 12) top = Math.max(12, rect.top - mh - 6);
  menu.style.left = `${Math.round(left)}px`;
  menu.style.top = `${Math.round(top)}px`;
}

// ---- Modales editoriales sin blur ----

function closeModal() {
  modalRoot.classList.add('hidden');
  modalRoot.innerHTML = '';
}

modalRoot.addEventListener('click', (e) => {
  if (e.target === modalRoot) closeModal();
});

function openModal(buildCardFn) {
  closeModal();
  const card = document.createElement('div');
  card.className = 'modal-card';
  buildCardFn(card);
  modalRoot.appendChild(card);
  modalRoot.classList.remove('hidden');
}

// ---- Vistas principales ----

const onboarding = new OnboardingView(onboardingScreen, () => {
  prefs.onboardingSeen = true;
  savePrefs(prefs);
});

const library = new LibraryView(libraryScreen, {
  onOpenNotebook: (meta) => openNotebook(meta, 0),
  onOpenCreateDialog: () => openCreateNotebookModal(),
  onRenameNotebook: (meta) => openRenameModal(meta),
  onDeleteNotebook: (meta) => openDeleteNotebookModal(meta),
  onExportBackup: (meta) => handleExportBackup(meta),
  onImportBackup: () => { fileImportInput.value = ''; fileImportInput.click(); },
  onPickCoverPhoto: (meta) => { pendingCoverTarget = meta; fileCoverInput.value = ''; fileCoverInput.click(); },
  onClearCover: async (meta) => {
    await clearCover(meta);
    await reloadLibrary();
    showToast(t('notice_cover_cleared'));
  },
  onToggleLanguage: () => handleToggleLanguage(),
  onOpenGuide: () => onboarding.open(),
  onShowPopupMenu: showPopupMenu
});

const workspace = new CanvasWorkspace(canvasScreen, prefs, {
  onBackToLibrary: async () => {
    await saveActiveAndCaptureCover(false, false);
    showLibrary();
  },
  onSelectPage: async (idx) => {
    if (!activeNotebook || idx === activePageIndex) return;
    await saveActiveAndCaptureCover(false, false);
    await loadNotebookPage(idx);
  },
  onAddPage: async () => {
    if (!activeNotebook) return;
    await saveActiveAndCaptureCover(false, false);
    await addPage(activeNotebook, activePage);
    await loadNotebookPage(activeNotebook.pageOrder.length - 1);
  },
  onDeletePage: async (idx) => {
    if (!activeNotebook) return;
    if (activeNotebook.pageOrder.length <= 1) {
      showToast(t('notice_cannot_delete_last_page'));
      return;
    }
    openModal((card) => {
      card.innerHTML = `<h2>${t('dialog_delete_page_title')}</h2><p class="modal-hint" style="font-size:14px;color:#d6cfc4;">${t('dialog_delete_page_msg', idx + 1)}</p>`;
      const acts = document.createElement('div');
      acts.className = 'modal-actions';
      const cancel = makeBtn('btn-secondary', t('action_cancel'), closeModal);
      const del = makeBtn('btn-primary-chip', t('action_delete'), async () => {
        closeModal();
        const pid = activeNotebook.pageOrder[idx];
        await deletePage(activeNotebook, pid);
        await loadNotebookPage(Math.min(idx, activeNotebook.pageOrder.length - 1));
      });
      acts.append(cancel, del);
      card.appendChild(acts);
    });
  },
  onSavePageNow: async () => {
    if (activeNotebook && activePage) {
      await savePage(activeNotebook, activePage);
    }
  },
  onOpenPaperDialog: (page) => openPaperThemeModal(page),
  onOpenExportDialog: () => openExportModal(),
  onBackupNotebook: async () => {
    if (!activeNotebook) return;
    await saveActiveAndCaptureCover(false, false);
    await handleExportBackup(activeNotebook);
  },
  onUsePageAsCover: async () => {
    await saveActiveAndCaptureCover(true, true);
  },
  onToggleLanguage: () => handleToggleLanguage(),
  onOpenGuide: () => onboarding.open(),
  onShowPopupMenu: showPopupMenu,
  onOpenTextDialog: (existingBox, defaultSize, onConfirm) => openTextModal(existingBox, defaultSize, onConfirm),
  onToast: showToast
});

// ---- Flujo de navegación y persistencia ----

async function reloadLibrary() {
  const [nbs, covers] = await Promise.all([listNotebooks(), listAllCoversMap()]);
  library.setData(nbs, covers);
}

async function showLibrary() {
  activeNotebook = null;
  activePage = null;
  canvasScreen.classList.add('hidden');
  libraryScreen.classList.remove('hidden');
  await reloadLibrary();
}

async function openNotebook(meta, pageIndex) {
  activeNotebook = meta;
  libraryScreen.classList.add('hidden');
  canvasScreen.classList.remove('hidden');
  await loadNotebookPage(pageIndex);
}

async function loadNotebookPage(idx) {
  if (!activeNotebook || !activeNotebook.pageOrder.length) return;
  const safe = Math.max(0, Math.min(idx, activeNotebook.pageOrder.length - 1));
  activePageIndex = safe;
  activePage = await loadPage(activeNotebook.notebookId, activeNotebook.pageOrder[safe]);
  workspace.bindNotebookPage(activeNotebook, activePage, safe);
}

async function saveActiveAndCaptureCover(forceCurrentPage, showFeedback) {
  if (!activeNotebook || !activePage) return;
  workspace.flushAutosave();
  await savePage(activeNotebook, activePage);

  if (!forceCurrentPage) {
    if (!activeNotebook.dedicatedCoverPage || activePageIndex !== 0) return;
    if (activeNotebook.coverMode === CoverMode.PHOTO) return;
    if (isPageEmpty(activePage)) return;
  } else if (isPageEmpty(activePage)) {
    if (showFeedback) showToast(t('notice_cover_page_empty'));
    return;
  }

  const dataUrl = renderPageToCoverDataUrl(activePage);
  if (dataUrl) {
    await saveCoverDataUrl(activeNotebook, dataUrl, CoverMode.DRAWN);
    if (showFeedback) showToast(t('notice_cover_saved'));
  }
}

function handleToggleLanguage() {
  toggleLang();
  library.refreshTranslations();
  workspace.refreshTranslations();
  showToast(t('notice_language_changed'));
}

// ---- Respaldos .lienzo y selector de foto de portada ----

async function handleExportBackup(meta) {
  try {
    const bytes = await exportNotebookLienzoBytes(meta.notebookId);
    const safeName = (meta.title || 'Lienzo').replace(/[^a-zA-Z0-9\-_ ]/g, '_').slice(0, 40);
    downloadBlob(new Blob([bytes], { type: 'application/octet-stream' }), `${safeName}.lienzo`);
    showToast(t('notice_backup_saved'));
  } catch (err) {
    console.error(err);
    showToast(t('notice_backup_failed'));
  }
}

fileImportInput.addEventListener('change', async () => {
  const file = fileImportInput.files?.[0];
  if (!file) return;
  try {
    const buf = new Uint8Array(await file.arrayBuffer());
    await importNotebookLienzoBytes(buf);
    await reloadLibrary();
    showToast(t('notice_backup_imported'));
  } catch (err) {
    console.error(err);
    showToast(t('notice_backup_failed'));
  }
});

fileCoverInput.addEventListener('change', async () => {
  const file = fileCoverInput.files?.[0];
  const target = pendingCoverTarget;
  pendingCoverTarget = null;
  if (!file || !target) return;
  try {
    const dataUrl = await cropImageFileToCoverDataUrl(file);
    await saveCoverDataUrl(target, dataUrl, CoverMode.PHOTO);
    await reloadLibrary();
    showToast(t('notice_cover_saved'));
  } catch (err) {
    console.error(err);
    showToast(t('notice_cover_failed'));
  }
});

// ---- Modales concretos ----

function makeBtn(cls, text, onClick) {
  const b = document.createElement('button');
  b.className = cls;
  b.textContent = text;
  b.onclick = onClick;
  return b;
}

function makeChipRow(options, initialValue, onChange) {
  const row = document.createElement('div');
  row.className = 'choice-row';
  let current = initialValue;
  const btns = [];
  for (const opt of options) {
    const b = document.createElement('button');
    b.className = `choice-chip ${opt.value === current ? 'selected' : ''}`;
    b.textContent = opt.label;
    b.onclick = () => {
      current = opt.value;
      btns.forEach((x) => x.classList.toggle('selected', x === b));
      onChange(current);
    };
    btns.push(b);
    row.appendChild(b);
  }
  return row;
}

function openCreateNotebookModal() {
  let selTmpl = TemplateType.KANJI_GRID;
  let selCover = CoverMode.DRAWN;

  openModal((card) => {
    const h2 = document.createElement('h2');
    h2.textContent = t('dialog_new_notebook_title');

    const input = document.createElement('input');
    input.className = 'modal-input';
    input.placeholder = t('dialog_notebook_name_hint');

    const lTmpl = document.createElement('span');
    lTmpl.className = 'modal-label';
    lTmpl.textContent = t('dialog_template_label');
    const tmplRow = makeChipRow([
      { value: TemplateType.KANJI_GRID, label: t('template_kanji') },
      { value: TemplateType.GRID, label: t('template_grid') },
      { value: TemplateType.RULED, label: t('template_ruled') },
      { value: TemplateType.DOTS, label: t('template_dots') },
      { value: TemplateType.BLANK, label: t('template_blank') }
    ], selTmpl, (v) => { selTmpl = v; });

    const lCover = document.createElement('span');
    lCover.className = 'modal-label';
    lCover.textContent = t('dialog_cover_label');
    const coverRow = makeChipRow([
      { value: CoverMode.DRAWN, label: t('cover_option_drawn') },
      { value: CoverMode.PHOTO, label: t('cover_option_photo') },
      { value: CoverMode.NONE, label: t('cover_option_folder') }
    ], selCover, (v) => { selCover = v; });

    const hint = document.createElement('p');
    hint.className = 'modal-hint';
    hint.textContent = t('dialog_cover_hint');

    const acts = document.createElement('div');
    acts.className = 'modal-actions';
    acts.append(
      makeBtn('btn-secondary', t('action_cancel'), closeModal),
      makeBtn('btn-primary-chip', t('action_create'), async () => {
        const name = input.value.trim() || t('default_notebook_title');
        closeModal();
        const created = await createNotebook(name, ThemeId.CHARCOAL_DARK, selTmpl, selCover);
        if (selCover === CoverMode.PHOTO) {
          await reloadLibrary();
          pendingCoverTarget = created;
          fileCoverInput.value = '';
          fileCoverInput.click();
        } else {
          await openNotebook(created, 0);
          if (selCover === CoverMode.DRAWN) showToast(t('notice_cover_sheet_hint'));
        }
      })
    );

    card.append(h2, input, lTmpl, tmplRow, lCover, coverRow, hint, acts);
    setTimeout(() => input.focus(), 60);
  });
}

function openRenameModal(meta) {
  openModal((card) => {
    const h2 = document.createElement('h2');
    h2.textContent = t('dialog_rename_notebook_title');
    const input = document.createElement('input');
    input.className = 'modal-input';
    input.value = meta.title || '';
    const acts = document.createElement('div');
    acts.className = 'modal-actions';
    acts.append(
      makeBtn('btn-secondary', t('action_cancel'), closeModal),
      makeBtn('btn-primary-chip', t('action_save'), async () => {
        const name = input.value.trim();
        closeModal();
        if (name) {
          await renameNotebook(meta, name);
          await reloadLibrary();
        }
      })
    );
    card.append(h2, input, acts);
    setTimeout(() => input.focus(), 60);
  });
}

function openDeleteNotebookModal(meta) {
  openModal((card) => {
    const h2 = document.createElement('h2');
    h2.textContent = t('dialog_delete_notebook_title');
    const p = document.createElement('p');
    p.className = 'modal-hint';
    p.style.fontSize = '14px';
    p.style.color = '#d6cfc4';
    p.textContent = t('dialog_delete_notebook_msg', meta.title);
    const acts = document.createElement('div');
    acts.className = 'modal-actions';
    acts.append(
      makeBtn('btn-secondary', t('action_cancel'), closeModal),
      makeBtn('btn-primary-chip', t('action_delete'), async () => {
        closeModal();
        await deleteNotebook(meta.notebookId);
        await reloadLibrary();
      })
    );
    card.append(h2, p, acts);
  });
}

function openPaperThemeModal(page) {
  if (!page) return;
  openModal((card) => {
    const h2 = document.createElement('h2');
    h2.textContent = t('template_dialog_title');

    const l1 = document.createElement('span');
    l1.className = 'modal-label'; l1.textContent = t('template_section_pattern');
    const r1 = makeChipRow([
      { value: TemplateType.BLANK, label: t('template_blank') },
      { value: TemplateType.RULED, label: t('template_ruled') },
      { value: TemplateType.GRID, label: t('template_grid') },
      { value: TemplateType.DOTS, label: t('template_dots') },
      { value: TemplateType.KANJI_GRID, label: t('template_kanji') }
    ], page.template, (v) => { page.template = v; workspace.scheduleAutosave(); workspace.refreshHud(); workspace.render(); });

    const l2 = document.createElement('span');
    l2.className = 'modal-label'; l2.textContent = t('template_section_kanji_size');
    const r2 = makeChipRow([
      { value: CellSizePreset.SMALL, label: t('size_small') },
      { value: CellSizePreset.MEDIUM, label: t('size_medium') },
      { value: CellSizePreset.LARGE, label: t('size_large') }
    ], page.cellSize, (v) => { page.cellSize = v; workspace.scheduleAutosave(); workspace.render(); });

    const l3 = document.createElement('span');
    l3.className = 'modal-label'; l3.textContent = t('template_section_theme');
    const r3 = makeChipRow([
      { value: ThemeId.CHARCOAL_DARK, label: t('theme_dark') },
      { value: ThemeId.WARM_PAPER, label: t('theme_warm') },
      { value: ThemeId.LIGHT, label: t('theme_light') }
    ], page.theme, (v) => { page.theme = v; workspace.scheduleAutosave(); workspace.render(); });

    const acts = document.createElement('div');
    acts.className = 'modal-actions';
    acts.append(makeBtn('btn-primary-chip', t('action_close'), closeModal));
    card.append(h2, l1, r1, l2, r2, l3, r3, acts);
  });
}

function openExportModal() {
  let isPdf = false;
  let viewOnly = false;
  let includeTemplate = true;
  let printableLight = false;

  openModal((card) => {
    const h2 = document.createElement('h2');
    h2.textContent = t('export_dialog_title');

    const l1 = document.createElement('span'); l1.className = 'modal-label'; l1.textContent = t('export_format');
    const r1 = makeChipRow([
      { value: false, label: t('export_png') },
      { value: true, label: t('export_pdf') }
    ], isPdf, (v) => { isPdf = v; });

    const l2 = document.createElement('span'); l2.className = 'modal-label'; l2.textContent = t('export_scope');
    const r2 = makeChipRow([
      { value: false, label: t('export_scope_all') },
      { value: true, label: t('export_scope_view') }
    ], viewOnly, (v) => { viewOnly = v; });

    const makeCheck = (label, checked, onChange) => {
      const wrap = document.createElement('label');
      wrap.className = 'modal-check';
      const cb = document.createElement('input');
      cb.type = 'checkbox'; cb.checked = checked;
      cb.onchange = () => onChange(cb.checked);
      wrap.append(cb, document.createTextNode(label));
      return wrap;
    };

    const acts = document.createElement('div');
    acts.className = 'modal-actions';
    acts.append(
      makeBtn('btn-secondary', t('action_cancel'), closeModal),
      makeBtn('btn-primary-chip', t('export_run'), async () => {
        closeModal();
        const safeName = `${(activeNotebook?.title || 'Lienzo').replace(/[^a-zA-Z0-9\-_ ]/g, '_').slice(0, 36)}-p${activePageIndex + 1}`;
        await exportPageMedia(activePage, workspace.getCurrentViewWorldRect(), {
          isPdf, exportCurrentViewOnly: viewOnly, includeTemplate, printableLightBackground: printableLight
        }, safeName);
        showToast(t('notice_export_saved'));
      })
    );

    card.append(
      h2, l1, r1, l2, r2,
      makeCheck(t('export_include_template'), includeTemplate, (v) => { includeTemplate = v; }),
      makeCheck(t('export_printable_light'), printableLight, (v) => { printableLight = v; }),
      acts
    );
  });
}

function openTextModal(existingBox, defaultSize, onConfirm) {
  let fontSizePt = existingBox ? existingBox.fontSizePt : defaultSize;
  openModal((card) => {
    const h2 = document.createElement('h2');
    h2.textContent = t('voice_dialog_title');

    const area = document.createElement('textarea');
    area.className = 'modal-textarea';
    area.placeholder = t('voice_hint');
    area.value = existingBox ? existingBox.text : '';

    const lSize = document.createElement('span');
    lSize.className = 'modal-label';
    lSize.textContent = t('voice_size_label');
    const sizeRow = makeChipRow([
      { value: 14, label: '14 pt' },
      { value: 18, label: '18 pt' },
      { value: 24, label: '24 pt' },
      { value: 32, label: '32 pt' }
    ], fontSizePt, (v) => { fontSizePt = v; });

    const acts = document.createElement('div');
    acts.className = 'modal-actions';
    if (existingBox) {
      acts.append(makeBtn('btn-secondary', t('voice_delete_box'), () => {
        closeModal();
        onConfirm({ deleteBox: true });
      }));
    }
    acts.append(
      makeBtn('btn-secondary', t('action_cancel'), closeModal),
      makeBtn('btn-primary-chip', t(existingBox ? 'voice_update' : 'voice_insert'), () => {
        const text = area.value.trim();
        closeModal();
        onConfirm({ text, fontSizePt, deleteBox: false });
      })
    );

    card.append(h2, area, lSize, sizeRow, acts);
    setTimeout(() => area.focus(), 60);
  });
}

// ---- Arranque de la app + registro Service Worker offline ----

async function boot() {
  const existing = await listNotebooks();
  if (existing.length === 0) {
    await createNotebook(t('default_notebook_title'), ThemeId.CHARCOAL_DARK, TemplateType.KANJI_GRID, CoverMode.NONE);
  }
  await showLibrary();

  if (!prefs.onboardingSeen) {
    onboarding.open();
  }

  // Guardar automáticamente si el usuario cambia de pestaña o bloquea el iPad.
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden' && activeNotebook && activePage) {
      saveActiveAndCaptureCover(false, false);
    }
  });

  if ('serviceWorker' in navigator) {
    navigator.serviceWorker.register('./sw.js').catch((err) => {
      console.warn('Service Worker no registrado:', err);
    });
  }
}

boot();
