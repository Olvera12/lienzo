/**
 * Sistema bilingüe automático ES/EN para LienzoApp PWA (v1.2).
 * - Detecta automáticamente el idioma del iPad/navegador (navigator.language).
 * - Permite cambio manual oculto en la barra lateral o menú ⋯ (guardado en localStorage).
 */

const LANG_KEY = 'lienzo_pwa_lang_override';

const STRINGS = {
  es: {
    app_name: 'LienzoApp',
    library_title: 'Libretas',
    library_subtitle: 'Lienzo infinito · Sin conexión',
    library_new_notebook: 'Nueva libreta',
    library_import_backup: 'Importar .lienzo',
    library_empty_hint: 'Crea tu primera libreta para empezar a escribir con Apple Pencil o stylus.',
    library_pages_count: '{0} págs',
    library_page_single: '1 pág',
    default_notebook_title: 'Japonés y Apuntes',
    library_search_hint: 'Buscar libretas…',
    library_section_libraries: 'Libretas',
    library_section_actions: 'Acciones',
    library_filter_all: 'Todas las libretas',
    library_filter_recent: 'Recientes',

    action_rename: 'Renombrar',
    action_backup: 'Exportar .lienzo',
    action_delete: 'Eliminar',
    action_cancel: 'Cancelar',
    action_create: 'Crear',
    action_save: 'Guardar',
    action_close: 'Cerrar',
    action_set_cover_photo: 'Elegir foto de portada',
    action_clear_cover: 'Quitar portada',

    dialog_new_notebook_title: 'Nueva libreta',
    dialog_rename_notebook_title: 'Renombrar libreta',
    dialog_notebook_name_hint: 'Nombre de la libreta',
    dialog_delete_notebook_title: '¿Eliminar libreta?',
    dialog_delete_notebook_msg: 'Se eliminará "{0}" y todas sus páginas de forma permanente.',
    dialog_delete_page_title: '¿Eliminar página?',
    dialog_delete_page_msg: '¿Eliminar la página {0}? Esta acción no se puede deshacer.',
    dialog_template_label: 'Plantilla de hojas',
    dialog_cover_label: 'Portada de libreta',
    dialog_cover_hint: 'Si saltas la hoja 1 sin dibujar, queda como carpeta limpia.',
    cover_option_drawn: 'Dibujar portada',
    cover_option_photo: 'Foto',
    cover_option_folder: 'Carpeta limpia',

    hud_back: 'Volver',
    hud_undo: 'Deshacer',
    hud_redo: 'Rehacer',
    hud_template: 'Hoja',
    hud_shapes_on: 'Formas ON',
    hud_shapes_off: 'Formas',
    hud_voice_text: 'Texto y dictado',
    hud_finger_lock_on: 'Solo lápiz',
    hud_finger_lock_off: 'Dedo dibuja',
    hud_more: 'Más',

    rail_title: 'Páginas',
    rail_add_page: '+ Página',
    rail_page_label: 'Página {0}',

    tool_pen: 'Pluma',
    tool_pencil: 'Lápiz',
    tool_highlighter: 'Resaltador',
    tool_precision_eraser: 'Borrador preciso',
    tool_stroke_eraser: 'Borrador trazo',
    tool_lasso: 'Lazo',

    sao_pen_arc: 'Escritura',
    sao_eraser_arc: 'Borrador',
    sao_mode_precision: 'Preciso',
    sao_mode_stroke: 'Trazo',
    sao_drop_hint: 'Arrastra un color al lienzo para rellenar',

    template_dialog_title: 'Hoja y Tema',
    template_section_pattern: 'Plantilla',
    template_section_kanji_size: 'Tamaño celda Kanji',
    template_section_theme: 'Tema',
    template_blank: 'Blanca',
    template_ruled: 'Renglones',
    template_grid: 'Cuadrícula',
    template_dots: 'Puntos',
    template_kanji: 'Kanji',
    size_small: 'Pequeña',
    size_medium: 'Mediana',
    size_large: 'Grande',
    theme_dark: 'Carbón oscuro',
    theme_warm: 'Papel cálido',
    theme_light: 'Claro',

    export_dialog_title: 'Exportar página',
    export_format: 'Formato',
    export_png: 'Imagen PNG (alta nitidez)',
    export_pdf: 'Documento PDF',
    export_scope: 'Área',
    export_scope_all: 'Todo el contenido',
    export_scope_view: 'Solo vista actual',
    export_include_template: 'Incluir plantilla de fondo',
    export_printable_light: 'Fondo claro para imprimir',
    export_run: 'Exportar',

    menu_export: 'Exportar PNG / PDF',
    menu_backup: 'Respaldo .lienzo',
    menu_use_page_as_cover: 'Usar esta hoja como portada',
    menu_clear_bg_tint: 'Quitar tinte de fondo',
    menu_language_switch: 'Idioma: Español / English',
    menu_show_guide: 'Guía de atajos',

    voice_dialog_title: 'Nota de Texto / Dictado',
    voice_hint: 'Escribe o usa el micrófono del teclado de iPadOS…',
    voice_insert: 'Colocar en hoja',
    voice_update: 'Actualizar texto',
    voice_delete_box: 'Borrar caja',
    voice_size_label: 'Tamaño',

    lasso_delete: 'Borrar',
    lasso_edit_text: 'Editar texto',
    lasso_clear: 'Listo',

    notice_language_changed: 'Idioma cambiado a Español.',
    notice_cover_saved: 'Portada actualizada.',
    notice_cover_failed: 'No se pudo cargar la foto de portada.',
    notice_cover_cleared: 'Portada eliminada.',
    notice_cover_page_empty: 'Dibuja algo primero para usar esta hoja como portada.',
    notice_cover_sheet_hint: 'Hoja 1 libre para portada · Pasa a la hoja 2 para escribir directo.',
    notice_cannot_delete_last_page: 'La libreta debe tener al menos una página.',
    notice_shape_snapped: 'Figura ajustada (Deshacer recupera el trazo)',
    notice_fill_applied: 'Área cerrada rellenada',
    notice_bg_tinted: 'Fondo tintado (Deshacer para revertir)',
    notice_fill_cleared: 'Tinte de fondo limpiado',
    notice_backup_saved: 'Respaldo .lienzo descargado.',
    notice_backup_imported: 'Libreta .lienzo importada.',
    notice_backup_failed: 'Archivo .lienzo inválido o dañado.',
    notice_export_saved: 'Exportación lista.',
    notice_switched_to: 'Herramienta: {0}',

    onboarding_skip: 'Omitir',
    onboarding_prev: 'Anterior',
    onboarding_next: 'Siguiente',
    onboarding_start: 'Empezar',
    onboarding_slide1_title: 'Apple Pencil y borrador dinámico',
    onboarding_slide1_body: 'Toca con 2 dedos para alternar el borrador de precisión. Borra rápido con presión para ampliarlo.',
    onboarding_slide2_title: 'Punta quieta para abrir menú SAO',
    onboarding_slide2_body: 'Mantén apoyada la punta hasta que cierre el anillo para abrir SAO sin rayas. Los 2 arcos cambian grosor y herramienta.',
    onboarding_slide3_title: 'Píldora anclable y rechazo de palma',
    onboarding_slide3_body: 'Arrastra la píldora a cualquier esquina o arriba al centro. Apoya tu palma sin miedo y haz zoom con dos dedos.',
    onboarding_slide4_title: 'Grafito, Formas y Relleno',
    onboarding_slide4_body: 'Pausa 0.5 s para ajustar figuras y flechas. Mantén 2.0 s o arrastra un color desde SAO para rellenar.',
    onboarding_slide5_title: 'Lazo, Portadas Panels y .lienzo',
    onboarding_slide5_body: 'Escala selecciones desde las esquinas, personaliza portadas 3:4 e intercambia archivos .lienzo con tu tablet Android/Huawei.'
  },
  en: {
    app_name: 'LienzoApp',
    library_title: 'Notebooks',
    library_subtitle: 'Infinite canvas · Offline',
    library_new_notebook: 'New notebook',
    library_import_backup: 'Import .lienzo',
    library_empty_hint: 'Create your first notebook to start writing with Apple Pencil or stylus.',
    library_pages_count: '{0} pages',
    library_page_single: '1 page',
    default_notebook_title: 'Japanese & Notes',
    library_search_hint: 'Search notebooks…',
    library_section_libraries: 'Libraries',
    library_section_actions: 'Actions',
    library_filter_all: 'All notebooks',
    library_filter_recent: 'Recent',

    action_rename: 'Rename',
    action_backup: 'Export .lienzo',
    action_delete: 'Delete',
    action_cancel: 'Cancel',
    action_create: 'Create',
    action_save: 'Save',
    action_close: 'Close',
    action_set_cover_photo: 'Choose cover photo',
    action_clear_cover: 'Remove cover',

    dialog_new_notebook_title: 'New notebook',
    dialog_rename_notebook_title: 'Rename notebook',
    dialog_notebook_name_hint: 'Notebook name',
    dialog_delete_notebook_title: 'Delete notebook?',
    dialog_delete_notebook_msg: 'This will permanently remove "{0}" and all its pages.',
    dialog_delete_page_title: 'Delete page?',
    dialog_delete_page_msg: 'Delete page {0}? This action cannot be undone.',
    dialog_template_label: 'Page template',
    dialog_cover_label: 'Notebook cover',
    dialog_cover_hint: 'Skip page 1 without drawing to keep a clean folder.',
    cover_option_drawn: 'Draw cover',
    cover_option_photo: 'Photo',
    cover_option_folder: 'Clean folder',

    hud_back: 'Back',
    hud_undo: 'Undo',
    hud_redo: 'Redo',
    hud_template: 'Paper',
    hud_shapes_on: 'Shapes ON',
    hud_shapes_off: 'Shapes',
    hud_voice_text: 'Text & dictation',
    hud_finger_lock_on: 'Pencil only',
    hud_finger_lock_off: 'Finger draws',
    hud_more: 'More',

    rail_title: 'Pages',
    rail_add_page: '+ Page',
    rail_page_label: 'Page {0}',

    tool_pen: 'Pen',
    tool_pencil: 'Pencil',
    tool_highlighter: 'Highlighter',
    tool_precision_eraser: 'Precision Eraser',
    tool_stroke_eraser: 'Stroke Eraser',
    tool_lasso: 'Lasso',

    sao_pen_arc: 'Writing',
    sao_eraser_arc: 'Eraser',
    sao_mode_precision: 'Precise',
    sao_mode_stroke: 'Stroke',
    sao_drop_hint: 'Drag a color onto the canvas to fill',

    template_dialog_title: 'Paper & Theme',
    template_section_pattern: 'Template',
    template_section_kanji_size: 'Kanji cell size',
    template_section_theme: 'Theme',
    template_blank: 'Blank',
    template_ruled: 'Ruled',
    template_grid: 'Grid',
    template_dots: 'Dots',
    template_kanji: 'Kanji',
    size_small: 'Small',
    size_medium: 'Medium',
    size_large: 'Large',
    theme_dark: 'Charcoal Dark',
    theme_warm: 'Warm Paper',
    theme_light: 'Light',

    export_dialog_title: 'Export page',
    export_format: 'Format',
    export_png: 'PNG image (sharp)',
    export_pdf: 'PDF document',
    export_scope: 'Area',
    export_scope_all: 'All content',
    export_scope_view: 'Current view only',
    export_include_template: 'Include paper template',
    export_printable_light: 'Printable light background',
    export_run: 'Export',

    menu_export: 'Export PNG / PDF',
    menu_backup: 'Backup .lienzo',
    menu_use_page_as_cover: 'Use this page as cover',
    menu_clear_bg_tint: 'Reset background tint',
    menu_language_switch: 'Language: English / Español',
    menu_show_guide: 'Shortcuts guide',

    voice_dialog_title: 'Text / Dictation Note',
    voice_hint: 'Type or tap the iPadOS keyboard dictation mic…',
    voice_insert: 'Place on page',
    voice_update: 'Update text',
    voice_delete_box: 'Delete box',
    voice_size_label: 'Size',

    lasso_delete: 'Delete',
    lasso_edit_text: 'Edit text',
    lasso_clear: 'Done',

    notice_language_changed: 'Language switched to English.',
    notice_cover_saved: 'Cover updated.',
    notice_cover_failed: 'Could not load cover photo.',
    notice_cover_cleared: 'Cover removed.',
    notice_cover_page_empty: 'Draw something first to use this page as cover.',
    notice_cover_sheet_hint: 'Page 1 is free for your cover · Open page 2 to write directly.',
    notice_cannot_delete_last_page: 'A notebook must keep at least one page.',
    notice_shape_snapped: 'Shape snapped (Undo restores raw stroke)',
    notice_fill_applied: 'Closed shape filled',
    notice_bg_tinted: 'Background tinted (Undo to revert)',
    notice_fill_cleared: 'Background tint cleared',
    notice_backup_saved: '.lienzo backup downloaded.',
    notice_backup_imported: '.lienzo notebook imported.',
    notice_backup_failed: 'Invalid or corrupted .lienzo file.',
    notice_export_saved: 'Export ready.',
    notice_switched_to: 'Tool: {0}',

    onboarding_skip: 'Skip',
    onboarding_prev: 'Back',
    onboarding_next: 'Next',
    onboarding_start: 'Start',
    onboarding_slide1_title: 'Apple Pencil & dynamic eraser',
    onboarding_slide1_body: 'Two-finger tap toggles Precision Eraser. Erase faster with pressure to widen its radius.',
    onboarding_slide2_title: 'Hold tip for SAO radial menu',
    onboarding_slide2_body: 'Hold the tip still until the ring completes to open SAO cleanly. Both arcs adjust size and auto-switch tool.',
    onboarding_slide3_title: 'Dockable pill & palm rejection',
    onboarding_slide3_body: 'Drag the tool pill to any corner or top center. Rest your palm naturally and zoom with two fingers.',
    onboarding_slide4_title: 'Graphite, Smart Shapes & Fill',
    onboarding_slide4_body: 'Pause 0.5 s to snap lines and shapes. Hold 2.0 s or drag a color from SAO to fill closed shapes.',
    onboarding_slide5_title: 'Lasso, Panels Covers & .lienzo',
    onboarding_slide5_body: 'Scale selections from corners, style 3:4 covers, and exchange .lienzo files with your Android/Huawei tablet.'
  }
};

export function getActiveLang() {
  const saved = localStorage.getItem(LANG_KEY);
  if (saved === 'es' || saved === 'en') return saved;
  const nav = (navigator.language || 'en').toLowerCase();
  return nav.startsWith('es') ? 'es' : 'en';
}

export function toggleLang() {
  const next = getActiveLang() === 'es' ? 'en' : 'es';
  localStorage.setItem(LANG_KEY, next);
  document.documentElement.lang = next;
  return next;
}

export function t(key, ...args) {
  const lang = getActiveLang();
  let str = (STRINGS[lang] && STRINGS[lang][key]) || STRINGS.en[key] || key;
  for (let i = 0; i < args.length; i++) {
    str = str.replace(`{${i}}`, String(args[i]));
  }
  return str;
}
