/**
 * Tour visual inicial de 5 slides (v1.2 PWA — no interactivo, sin blur, ilustraciones vectoriales nítidas).
 * Explica los atajos clave de iPadOS + Apple Pencil con diagramas tipo captura y texto ultra breve en ES/EN.
 */

import { t } from './i18n.js';

const SLIDES = [
  { title: 'onboarding_slide1_title', body: 'onboarding_slide1_body' },
  { title: 'onboarding_slide2_title', body: 'onboarding_slide2_body' },
  { title: 'onboarding_slide3_title', body: 'onboarding_slide3_body' },
  { title: 'onboarding_slide4_title', body: 'onboarding_slide4_body' },
  { title: 'onboarding_slide5_title', body: 'onboarding_slide5_body' }
];

export class OnboardingView {
  constructor(container, onFinished) {
    this.container = container;
    this.onFinished = onFinished;
    this.index = 0;
    this.swipeX = null;
    this.buildDom();
    window.addEventListener('resize', () => {
      if (!this.container.classList.contains('hidden')) this.drawArt();
    });
  }

  buildDom() {
    this.container.innerHTML = '';
    const card = document.createElement('div');
    card.className = 'onboarding-card';

    const top = document.createElement('div');
    top.className = 'onboarding-top';
    this.counterEl = document.createElement('span');
    this.counterEl.className = 'onboarding-counter';
    this.skipBtn = document.createElement('button');
    this.skipBtn.className = 'onboarding-skip';
    this.skipBtn.onclick = () => this.finish();
    top.append(this.counterEl, this.skipBtn);

    const artWrap = document.createElement('div');
    artWrap.className = 'onboarding-art-wrap';
    this.canvas = document.createElement('canvas');
    this.canvas.className = 'onboarding-art-canvas';
    artWrap.appendChild(this.canvas);
    this.ctx = this.canvas.getContext('2d');

    // Deslizar izquierda/derecha entre slides en iPad
    artWrap.addEventListener('pointerdown', (e) => { this.swipeX = e.clientX; });
    artWrap.addEventListener('pointerup', (e) => {
      if (this.swipeX === null) return;
      const dx = e.clientX - this.swipeX;
      this.swipeX = null;
      if (dx < -45 && this.index < SLIDES.length - 1) this.setSlide(this.index + 1);
      else if (dx > 45 && this.index > 0) this.setSlide(this.index - 1);
    });

    this.titleEl = document.createElement('h2');
    this.titleEl.className = 'onboarding-title';
    this.bodyEl = document.createElement('p');
    this.bodyEl.className = 'onboarding-body';

    const footer = document.createElement('div');
    footer.className = 'onboarding-footer';
    this.prevBtn = document.createElement('button');
    this.prevBtn.className = 'btn-secondary';
    this.prevBtn.onclick = () => { if (this.index > 0) this.setSlide(this.index - 1); };

    this.dotsEl = document.createElement('div');
    this.dotsEl.className = 'onboarding-dots';

    this.nextBtn = document.createElement('button');
    this.nextBtn.className = 'btn-primary-chip';
    this.nextBtn.onclick = () => {
      if (this.index < SLIDES.length - 1) this.setSlide(this.index + 1);
      else this.finish();
    };
    footer.append(this.prevBtn, this.dotsEl, this.nextBtn);

    card.append(top, artWrap, this.titleEl, this.bodyEl, footer);
    this.container.appendChild(card);
  }

  open() {
    this.container.classList.remove('hidden');
    this.setSlide(0);
  }

  close() {
    this.container.classList.add('hidden');
  }

  finish() {
    this.close();
    if (this.onFinished) this.onFinished();
  }

  setSlide(idx) {
    this.index = Math.max(0, Math.min(SLIDES.length - 1, idx));
    const s = SLIDES[this.index];
    this.counterEl.textContent = `${this.index + 1} / ${SLIDES.length}`;
    this.skipBtn.textContent = t('onboarding_skip');
    this.titleEl.textContent = t(s.title);
    this.bodyEl.textContent = t(s.body);
    this.prevBtn.textContent = t('onboarding_prev');
    this.prevBtn.style.visibility = this.index === 0 ? 'hidden' : 'visible';
    this.nextBtn.textContent = t(this.index === SLIDES.length - 1 ? 'onboarding_start' : 'onboarding_next');

    this.dotsEl.innerHTML = '';
    SLIDES.forEach((_, i) => {
      const dot = document.createElement('button');
      dot.className = `onboarding-dot ${i === this.index ? 'active' : ''}`;
      dot.onclick = () => this.setSlide(i);
      this.dotsEl.appendChild(dot);
    });

    requestAnimationFrame(() => this.drawArt());
  }

  drawArt() {
    const w = this.canvas.clientWidth || 640;
    const h = this.canvas.clientHeight || 260;
    const dpr = window.devicePixelRatio || 1;
    this.canvas.width = Math.round(w * dpr);
    this.canvas.height = Math.round(h * dpr);
    const ctx = this.ctx;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    // Fondo cuadrícula sutil
    ctx.fillStyle = '#151412';
    ctx.fillRect(0, 0, w, h);
    ctx.strokeStyle = 'rgba(236,234,228,0.08)';
    ctx.lineWidth = 1;
    for (let x = 28; x < w; x += 28) { ctx.beginPath(); ctx.moveTo(x, 0); ctx.lineTo(x, h); ctx.stroke(); }
    for (let y = 28; y < h; y += 28) { ctx.beginPath(); ctx.moveTo(0, y); ctx.lineTo(w, y); ctx.stroke(); }

    if (this.index === 0) this.drawSlide1(ctx, w, h);
    else if (this.index === 1) this.drawSlide2(ctx, w, h);
    else if (this.index === 2) this.drawSlide3(ctx, w, h);
    else if (this.index === 3) this.drawSlide4(ctx, w, h);
    else this.drawSlide5(ctx, w, h);
  }

  drawSlide1(ctx, w, h) {
    const cy = h * 0.54;
    ctx.strokeStyle = '#F3ECE0';
    ctx.lineWidth = 4.5;
    ctx.lineCap = 'round';
    ctx.beginPath();
    ctx.moveTo(w * 0.12, cy + h * 0.14);
    ctx.quadraticCurveTo(w * 0.28, cy - h * 0.16, w * 0.43, cy - h * 0.02);
    ctx.stroke();

    ctx.beginPath();
    ctx.moveTo(w * 0.62, cy + h * 0.05);
    ctx.quadraticCurveTo(w * 0.76, cy + h * 0.16, w * 0.88, cy - h * 0.10);
    ctx.stroke();

    const ex = w * 0.525, ey = cy;
    const rS = Math.min(w, h) * 0.09, rB = Math.min(w, h) * 0.18;
    ctx.fillStyle = 'rgba(200,75,53,0.16)';
    ctx.beginPath(); ctx.arc(ex, ey, rB, 0, Math.PI * 2); ctx.fill();
    ctx.strokeStyle = '#C84B35'; ctx.lineWidth = 2; ctx.setLineDash([5, 4]);
    ctx.beginPath(); ctx.arc(ex, ey, rB, 0, Math.PI * 2); ctx.stroke(); ctx.setLineDash([]);
    ctx.strokeStyle = '#F5EFE3'; ctx.beginPath(); ctx.arc(ex, ey, rS, 0, Math.PI * 2); ctx.stroke();

    // Apple Pencil estilizado + badge 2-finger tap
    ctx.save();
    ctx.translate(ex + rS * 0.7, ey - rS * 0.7);
    ctx.rotate(-0.65);
    const len = Math.min(w, h) * 0.52;
    ctx.fillStyle = '#E8E2D7';
    ctx.beginPath(); ctx.moveTo(0, 0); ctx.lineTo(16, -6.5); ctx.lineTo(16, 6.5); ctx.closePath(); ctx.fill();
    ctx.fillStyle = '#2F2B28'; ctx.strokeStyle = '#8C857A'; ctx.lineWidth = 1.5;
    ctx.beginPath(); ctx.roundRect(15, -6.5, len, 13, 4); ctx.fill(); ctx.stroke();
    ctx.restore();

    this.drawBadge(ctx, w * 0.78, h * 0.24, '2× Tap', '#C84B35');
  }

  drawSlide2(ctx, w, h) {
    const cx = w * 0.52, cy = h * 0.52, rad = Math.min(w, h) * 0.34;
    ctx.fillStyle = 'rgba(200,75,53,0.18)';
    ctx.beginPath(); ctx.arc(cx, cy, 22, 0, Math.PI * 2); ctx.fill();
    ctx.strokeStyle = '#C84B35'; ctx.lineWidth = 2.5;
    ctx.beginPath(); ctx.arc(cx, cy, 13, 0, Math.PI * 2); ctx.stroke();

    // Arco superior (escritura) e inferior (borrador)
    ctx.lineCap = 'round';
    ctx.lineWidth = 8;
    ctx.strokeStyle = '#332F2B';
    ctx.beginPath(); ctx.arc(cx, cy, rad, -142 * Math.PI / 180, -38 * Math.PI / 180); ctx.stroke();
    ctx.strokeStyle = '#C84B35';
    ctx.beginPath(); ctx.arc(cx, cy, rad, -142 * Math.PI / 180, -76 * Math.PI / 180); ctx.stroke();

    ctx.strokeStyle = '#332F2B';
    ctx.beginPath(); ctx.arc(cx, cy, rad, 38 * Math.PI / 180, 142 * Math.PI / 180); ctx.stroke();
    ctx.strokeStyle = '#E8DFD1';
    ctx.beginPath(); ctx.arc(cx, cy, rad, 72 * Math.PI / 180, 142 * Math.PI / 180); ctx.stroke();

    // Nodos izquierda y colores derecha
    for (let i = -1; i <= 1; i++) {
      ctx.fillStyle = i === -1 ? '#3A2520' : '#262320';
      ctx.strokeStyle = i === -1 ? '#C84B35' : '#4A453F';
      ctx.lineWidth = 1.6;
      ctx.beginPath(); ctx.arc(cx - rad - 44, cy + i * 36, 14, 0, Math.PI * 2); ctx.fill(); ctx.stroke();
    }
    ['#F5EFE3', '#C84B35', '#4F8A6B'].forEach((c, i) => {
      ctx.fillStyle = c;
      ctx.beginPath(); ctx.arc(cx + rad + 44, cy + (i - 1) * 32, 11, 0, Math.PI * 2); ctx.fill();
    });
  }

  drawSlide3(ctx, w, h) {
    const mx = w * 0.14, my = h * 0.14, tw = w - mx * 2, th = h - my * 2;
    ctx.fillStyle = '#1F1D1B'; ctx.strokeStyle = '#4A453F'; ctx.lineWidth = 2;
    ctx.beginPath(); ctx.roundRect(mx, my, tw, th, 14); ctx.fill(); ctx.stroke();

    const slots = [
      [mx + 22, my + 22], [mx + tw - 22, my + 22],
      [mx + 22, my + th - 22], [mx + tw - 22, my + th - 22],
      [mx + tw * 0.5, my + 22]
    ];
    slots.forEach(([sx, sy], i) => {
      if (i === 3) {
        ctx.fillStyle = '#2C2926'; ctx.strokeStyle = '#C84B35'; ctx.lineWidth = 2.4;
        ctx.beginPath(); ctx.arc(sx, sy, 16, 0, Math.PI * 2); ctx.fill(); ctx.stroke();
      } else {
        ctx.strokeStyle = 'rgba(200,75,53,0.6)'; ctx.lineWidth = 1.6; ctx.setLineDash([4, 3]);
        ctx.beginPath(); ctx.arc(sx, sy, 13, 0, Math.PI * 2); ctx.stroke(); ctx.setLineDash([]);
      }
    });
    this.drawBadge(ctx, w * 0.5, h * 0.56, 'Pencil Only · 2-Finger Zoom', '#2C2926');
  }

  drawSlide4(ctx, w, h) {
    const mid = w * 0.5, cy = h * 0.48, rr = Math.min(w * 0.12, h * 0.24);
    ctx.strokeStyle = 'rgba(236,234,228,0.18)'; ctx.lineWidth = 1.2;
    ctx.beginPath(); ctx.moveTo(mid, h * 0.16); ctx.lineTo(mid, h * 0.84); ctx.stroke();

    // Izquierda: Smart Shape
    const lx = w * 0.26;
    ctx.strokeStyle = 'rgba(168,162,152,0.45)'; ctx.setLineDash([4, 3]); ctx.lineWidth = 1.6;
    ctx.beginPath(); ctx.ellipse(lx, cy, rr * 1.08, rr * 0.9, 0.15, 0, Math.PI * 2); ctx.stroke(); ctx.setLineDash([]);
    ctx.strokeStyle = '#F5EFE3'; ctx.lineWidth = 2.6;
    ctx.beginPath(); ctx.arc(lx, cy, rr, 0, Math.PI * 2); ctx.stroke();
    this.drawBadge(ctx, lx, cy + rr + 22, '0.5 s', '#3A3530');

    // Derecha: FillRegion + halo 2.0 s
    const rx = w * 0.74;
    ctx.fillStyle = 'rgba(200,75,53,0.42)'; ctx.strokeStyle = '#F5EFE3'; ctx.lineWidth = 2.4;
    ctx.beginPath();
    ctx.moveTo(rx, cy - rr); ctx.lineTo(rx + rr, cy + rr * 0.85); ctx.lineTo(rx - rr, cy + rr * 0.85);
    ctx.closePath(); ctx.fill(); ctx.stroke();
    ctx.strokeStyle = '#C84B35'; ctx.lineWidth = 3;
    ctx.beginPath(); ctx.arc(rx, cy + 8, 15, -Math.PI * 0.5, Math.PI); ctx.stroke();
    this.drawBadge(ctx, rx, cy + rr + 22, '2.0 s', '#C84B35');
  }

  drawSlide5(ctx, w, h) {
    const cy = h * 0.5, col = w / 3;
    // 1. Lazo
    const x1 = col * 0.5, b = Math.min(col * 0.5, h * 0.42);
    ctx.strokeStyle = '#C84B35'; ctx.lineWidth = 2; ctx.setLineDash([5, 3]);
    ctx.strokeRect(x1 - b * 0.5, cy - b * 0.5, b, b); ctx.setLineDash([]);
    ctx.fillStyle = '#F5EFE3';
    for (const [cx, cy2] of [[x1 - b * 0.5, cy - b * 0.5], [x1 + b * 0.5, cy - b * 0.5], [x1 - b * 0.5, cy + b * 0.5], [x1 + b * 0.5, cy + b * 0.5]]) {
      ctx.beginPath(); ctx.arc(cx, cy2, 4.5, 0, Math.PI * 2); ctx.fill();
    }

    // 2. Portadas Panels apiladas
    const x2 = col * 1.5, cw = 54, ch = 72;
    ctx.save(); ctx.translate(x2, cy); ctx.rotate(-0.06);
    ctx.fillStyle = '#2B2723'; ctx.beginPath(); ctx.roundRect(-cw * 0.5, -ch * 0.5, cw, ch, 8); ctx.fill();
    ctx.restore();
    ctx.fillStyle = '#3A2823'; ctx.strokeStyle = '#EAE4DA'; ctx.lineWidth = 1.4;
    ctx.beginPath(); ctx.roundRect(x2 - cw * 0.5, cy - ch * 0.5, cw, ch, 8); ctx.fill(); ctx.stroke();
    ctx.fillStyle = '#C84B35'; ctx.beginPath(); ctx.arc(x2 + 12, cy - 14, 6, 0, Math.PI * 2); ctx.fill();

    // 3. Intercambio .lienzo
    const x3 = col * 2.5;
    this.drawBadge(ctx, x3, cy, '.lienzo ⇄', '#C84B35');
  }

  drawBadge(ctx, cx, cy, label, bg) {
    ctx.save();
    ctx.font = '700 12px -apple-system, BlinkMacSystemFont, sans-serif';
    const tw = Math.max(44, ctx.measureText(label).width + 18);
    ctx.fillStyle = bg;
    ctx.beginPath(); ctx.roundRect(cx - tw * 0.5, cy - 12, tw, 24, 12); ctx.fill();
    ctx.fillStyle = '#FAF7F2'; ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
    ctx.fillText(label, cx, cy);
    ctx.restore();
  }
}
