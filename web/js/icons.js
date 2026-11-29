/**
 * Íconos vectoriales SVG puros compartidos entre Biblioteca Panels, barra de lienzo y píldora SAO.
 * Cero fuentes externas ni librerías de íconos; nitidez Retina en iPad Air 11" M4.
 */

const PATHS = {
  back: '<path d="M19 12H5M11 6l-6 6 6 6"/>',
  undo: '<path d="M9 14L4 9l5-5"/><path d="M4 9h10.5a5.5 5.5 0 0 1 0 11H11"/>',
  redo: '<path d="M15 14l5-5-5-5"/><path d="M20 9H9.5a5.5 5.5 0 0 0 0 11H13"/>',
  paper: '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="M9 8h6M9 12h6M9 16h4"/>',
  shapes: '<circle cx="8.5" cy="8.5" r="4"/><polygon points="15.5,11 20.5,19.5 10.5,19.5"/>',
  mic: '<rect x="9" y="3" width="6" height="10" rx="3"/><path d="M5 10a7 7 0 0 0 14 0M12 17v4M9 21h6"/>',
  stylus_lock: '<path d="M14.5 4.5l5 5-8.5 8.5H6v-5z"/><rect x="14" y="14" width="7" height="6" rx="1.5"/><path d="M15.8 14v-1.8a1.7 1.7 0 0 1 3.4 0V14"/>',
  stylus_unlock: '<path d="M14.5 4.5l5 5-8.5 8.5H6v-5z"/><path d="M15 17h6"/>',
  more: '<circle cx="6" cy="12" r="1.5" fill="currentColor" stroke="none"/><circle cx="12" cy="12" r="1.5" fill="currentColor" stroke="none"/><circle cx="18" cy="12" r="1.5" fill="currentColor" stroke="none"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  import: '<path d="M12 3v12M7.5 10.5L12 15l4.5-4.5"/><path d="M4 17v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2"/>',
  pen: '<path d="M17 3a2.8 2.8 0 0 1 4 4L8.5 19.5 3 21l1.5-5.5Z"/>',
  pencil: '<path d="M17 3a2.8 2.8 0 0 1 4 4L8.5 19.5 3 21l1.5-5.5Z"/><path d="M14.5 5.5l4 4M5 15.5l3.5 3.5"/>',
  highlighter: '<path d="M15 4l5 5-9.5 9.5H5.5v-5Z"/><path d="M4 21h16" stroke-width="2.4" opacity="0.65"/>',
  eraser_precision: '<path d="M16 4l4.5 4.5-9.5 9.5H6.5L3.5 15 16 4Z"/><path d="M11 9l4.5 4.5"/><circle cx="18.5" cy="19" r="2" fill="currentColor" stroke="none"/>',
  eraser_stroke: '<path d="M16 4l4.5 4.5-9.5 9.5H6.5L3.5 15 16 4Z"/><path d="M11 9l4.5 4.5"/><path d="M4 20h16" stroke-dasharray="3 2.5"/>',
  lasso: '<ellipse cx="12" cy="10.5" rx="7.5" ry="5.5" stroke-dasharray="3.2 2.4"/><path d="M10.5 16l4 5"/>',
  photo: '<rect x="3" y="5" width="18" height="14" rx="2"/><circle cx="8.5" cy="10" r="1.5" fill="currentColor" stroke="none"/><path d="M5 17l4.5-4.5 3 3 2.5-2.5L19 17"/>',
  guide: '<circle cx="12" cy="12" r="9"/><circle cx="12" cy="8.2" r="1.1" fill="currentColor" stroke="none"/><path d="M12 11v5.5"/>',
  search: '<circle cx="10.5" cy="10.5" r="6.5"/><path d="M15.5 15.5L20.5 20.5"/>',
  library: '<polygon points="12,3 21,8 12,13 3,8"/><path d="M3 12.5l9 5 9-5"/><path d="M3 16.8l9 5 9-5"/>',
  clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3.5 2"/>'
};

export function iconSvg(name, size = 20) {
  const body = PATHS[name] || PATHS.more;
  return `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${body}</svg>`;
}
