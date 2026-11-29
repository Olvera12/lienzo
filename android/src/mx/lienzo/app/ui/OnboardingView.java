package mx.lienzo.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import mx.lienzo.app.R;
import mx.lienzo.core.model.ColorToken;

/**
 * Tour visual inicial de 5 slides (v1.2) — no interactivo, sin blur y optimizado para tablet.
 *
 * - Muestra ilustraciones vectoriales nítidas estilo captura/diagrama de cada atajo clave
 *   (doble toque Lenovo/Huawei, menú radial SAO + 2 arcos, píldora anclable, formas/relleno,
 *   lazo/voz/portadas Panels) con explicaciones ultra breves en ES/EN.
 * - Se presenta automáticamente al primer arranque y puede reabrirse desde el menú ⋯ (Ver guía).
 */
public final class OnboardingView extends FrameLayout {

    public interface OnboardingListener {
        void onFinished();
    }

    private static final int SLIDE_COUNT = 5;

    private static final int[] TITLE_RES = {
            R.string.onboarding_slide1_title,
            R.string.onboarding_slide2_title,
            R.string.onboarding_slide3_title,
            R.string.onboarding_slide4_title,
            R.string.onboarding_slide5_title
    };

    private static final int[] BODY_RES = {
            R.string.onboarding_slide1_body,
            R.string.onboarding_slide2_body,
            R.string.onboarding_slide3_body,
            R.string.onboarding_slide4_body,
            R.string.onboarding_slide5_body
    };

    private final OnboardingListener listener;
    private final float density;

    private final FrameLayout safeContainer;
    private final SlideArtworkView artworkView;
    private final TextView counterText;
    private final TextView titleText;
    private final TextView bodyText;
    private final TextView btnPrev;
    private final TextView btnNext;
    private final LinearLayout dotsRow;

    private int currentSlide = 0;
    private float swipeDownX = 0f;
    private boolean trackingSwipe = false;

    public OnboardingView(Context context, OnboardingListener listener) {
        super(context);
        this.listener = listener;
        this.density = context.getResources().getDisplayMetrics().density;

        // Fondo carbón mate sólido (cero blur, respetando la regla de diseño del proyecto).
        setBackgroundColor(0xFF141312);
        setClickable(true);
        setFocusable(true);

        this.safeContainer = new FrameLayout(context);
        addView(safeContainer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Tarjeta editorial centrada con proporción cómoda tanto en horizontal como en vertical.
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(makeRounded(0xFF1E1C1A, 0xFF36322D, 22));
        card.setPadding(dp(26), dp(20), dp(26), dp(22));

        // Barra superior: contador 1/5 + botón Omitir.
        LinearLayout topRow = new LinearLayout(context);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        this.counterText = new TextView(context);
        counterText.setTextColor(0xFFDCD6CC);
        counterText.setTextSize(12.5f);
        counterText.setTypeface(Typeface.DEFAULT_BOLD);
        counterText.setPadding(dp(11), dp(5), dp(11), dp(5));
        counterText.setBackground(makeRounded(0xFF2A2724, 0xFF3E3A35, 12));
        topRow.addView(counterText);

        topRow.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView btnSkip = new TextView(context);
        btnSkip.setText(R.string.onboarding_skip);
        btnSkip.setTextColor(0xFFA8A298);
        btnSkip.setTextSize(13.5f);
        btnSkip.setPadding(dp(12), dp(6), dp(8), dp(6));
        btnSkip.setOnClickListener(v -> finishTour());
        topRow.addView(btnSkip);

        card.addView(topRow);

        // Marco visual tipo captura/diagrama (ilustración vectorial nítida para la diapositiva activa).
        this.artworkView = new SlideArtworkView(context);
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f);
        artLp.topMargin = dp(16);
        artLp.bottomMargin = dp(18);
        card.addView(artworkView, artLp);

        // Bloque de texto breve y directo (1 título + 1–2 líneas concisas).
        this.titleText = new TextView(context);
        titleText.setTextColor(0xFFF5EFE3);
        titleText.setTextSize(21f);
        titleText.setTypeface(Typeface.DEFAULT_BOLD);
        titleText.setGravity(Gravity.CENTER_HORIZONTAL);
        card.addView(titleText);

        this.bodyText = new TextView(context);
        bodyText.setTextColor(0xFFC4BDB2);
        bodyText.setTextSize(14.5f);
        bodyText.setGravity(Gravity.CENTER_HORIZONTAL);
        bodyText.setLineSpacing(dp(3), 1.0f);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = dp(8);
        bodyLp.leftMargin = dp(16);
        bodyLp.rightMargin = dp(16);
        card.addView(bodyText, bodyLp);

        // Barra inferior: Anterior | Indicadores | Siguiente / Empezar.
        LinearLayout bottomRow = new LinearLayout(context);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams botLp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        botLp.topMargin = dp(22);

        this.btnPrev = new TextView(context);
        btnPrev.setText(R.string.onboarding_prev);
        btnPrev.setTextColor(0xFFDCD6CC);
        btnPrev.setTextSize(14f);
        btnPrev.setPadding(dp(16), dp(10), dp(16), dp(10));
        btnPrev.setBackground(makeRounded(0xFF282522, 0xFF3E3A35, 13));
        btnPrev.setOnClickListener(v -> {
            if (currentSlide > 0) {
                setSlide(currentSlide - 1);
            }
        });
        bottomRow.addView(btnPrev);

        this.dotsRow = new LinearLayout(context);
        dotsRow.setOrientation(LinearLayout.HORIZONTAL);
        dotsRow.setGravity(Gravity.CENTER);
        bottomRow.addView(dotsRow, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        this.btnNext = new TextView(context);
        btnNext.setTextColor(0xFFFAF7F2);
        btnNext.setTextSize(14f);
        btnNext.setTypeface(Typeface.DEFAULT_BOLD);
        btnNext.setPadding(dp(20), dp(10), dp(20), dp(10));
        btnNext.setBackground(makeRounded(ColorToken.ACCENT_TERRACOTTA, ColorToken.ACCENT_TERRACOTTA, 13));
        btnNext.setOnClickListener(v -> {
            if (currentSlide < SLIDE_COUNT - 1) {
                setSlide(currentSlide + 1);
            } else {
                finishTour();
            }
        });
        bottomRow.addView(btnNext);

        card.addView(bottomRow, botLp);

        int maxW = Math.min(dp(760), Math.max(dp(340), Math.round(context.getResources().getDisplayMetrics().widthPixels * 0.86f)));
        int maxH = Math.min(dp(590), Math.max(dp(420), Math.round(context.getResources().getDisplayMetrics().heightPixels * 0.84f)));
        LayoutParams cardLp = new LayoutParams(maxW, maxH, Gravity.CENTER);
        safeContainer.addView(card, cardLp);

        setSlide(0);
    }

    public void applySafeInsets(int left, int top, int right, int bottom) {
        safeContainer.setPadding(left + dp(16), top + dp(16), right + dp(16), bottom + dp(16));
    }

    /** Reinicia el recorrido desde la primera diapositiva (al abrirlo desde ⋯ → Ver guía). */
    public void resetToFirstSlide() {
        setSlide(0);
    }

    private void setSlide(int index) {
        currentSlide = Math.max(0, Math.min(SLIDE_COUNT - 1, index));
        counterText.setText((currentSlide + 1) + " / " + SLIDE_COUNT);
        titleText.setText(TITLE_RES[currentSlide]);
        bodyText.setText(BODY_RES[currentSlide]);
        btnPrev.setVisibility(currentSlide == 0 ? INVISIBLE : VISIBLE);
        btnNext.setText(currentSlide == SLIDE_COUNT - 1 ? R.string.onboarding_start : R.string.onboarding_next);
        artworkView.setSlideIndex(currentSlide);
        rebuildDots();
    }

    private void rebuildDots() {
        dotsRow.removeAllViews();
        Context ctx = getContext();
        for (int i = 0; i < SLIDE_COUNT; i++) {
            final int target = i;
            boolean active = (i == currentSlide);
            View dot = new View(ctx);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(active ? ColorToken.ACCENT_TERRACOTTA : 0xFF4A453F);
            bg.setCornerRadius(dp(4));
            dot.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    active ? dp(24) : dp(8), dp(8));
            lp.leftMargin = dp(4);
            lp.rightMargin = dp(4);
            dot.setOnClickListener(v -> setSlide(target));
            dotsRow.addView(dot, lp);
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            swipeDownX = ev.getX();
            trackingSwipe = true;
        } else if (action == MotionEvent.ACTION_MOVE && trackingSwipe) {
            if (Math.abs(ev.getX() - swipeDownX) > dp(42)) {
                return true;
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            trackingSwipe = false;
        }
        return super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            swipeDownX = event.getX();
            trackingSwipe = true;
            return true;
        } else if (action == MotionEvent.ACTION_UP && trackingSwipe) {
            trackingSwipe = false;
            float dx = event.getX() - swipeDownX;
            if (dx < -dp(48) && currentSlide < SLIDE_COUNT - 1) {
                setSlide(currentSlide + 1);
            } else if (dx > dp(48) && currentSlide > 0) {
                setSlide(currentSlide - 1);
            }
            return true;
        }
        return super.onTouchEvent(event);
    }

    private void finishTour() {
        if (listener != null) {
            listener.onFinished();
        }
    }

    /**
     * Ilustrador vectorial estilo "foto/captura explicativa" para cada una de las 5 diapositivas.
     * Todo se dibuja en Canvas con resolución nativa perfecta y paleta editorial carbón/papel/terracota.
     */
    private final class SlideArtworkView extends View {
        private int slideIndex = 0;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dashed = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        SlideArtworkView(Context context) {
            super(context);
            fill.setStyle(Paint.Style.FILL);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            dashed.setStyle(Paint.Style.STROKE);
            dashed.setStrokeCap(Paint.Cap.ROUND);
            dashed.setPathEffect(new DashPathEffect(new float[] { dp(5), dp(4) }, 0f));
            text.setTextAlign(Paint.Align.CENTER);
            text.setTypeface(Typeface.DEFAULT_BOLD);
        }

        void setSlideIndex(int idx) {
            this.slideIndex = idx;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 8f || h <= 8f) return;

            // Marco estilo captura de pantalla de tablet con superficie de lienzo oscura.
            float r = dp(16);
            fill.setColor(0xFF151412);
            canvas.drawRoundRect(0f, 0f, w, h, r, r, fill);

            // Cuadrícula sutil de fondo como el papel digital de LienzoApp.
            stroke.setColor(0x16ECEAE4);
            stroke.setStrokeWidth(1f * density);
            float step = dp(28);
            for (float x = step; x < w; x += step) canvas.drawLine(x, dp(6), x, h - dp(6), stroke);
            for (float y = step; y < h; y += step) canvas.drawLine(dp(6), y, w - dp(6), y, stroke);

            switch (slideIndex) {
                case 0:
                    drawSlide1DoubleTapAndEraser(canvas, w, h);
                    break;
                case 1:
                    drawSlide2SaoAndTwoArcs(canvas, w, h);
                    break;
                case 2:
                    drawSlide3DockablePillAndPalm(canvas, w, h);
                    break;
                case 3:
                    drawSlide4PencilShapesFill(canvas, w, h);
                    break;
                case 4:
                default:
                    drawSlide5LassoVoicePanels(canvas, w, h);
                    break;
            }

            // Borde limpio del marco de la ilustración.
            stroke.setColor(0xFF34302B);
            stroke.setStrokeWidth(1.3f * density);
            canvas.drawRoundRect(dp(1) * 0.5f, dp(1) * 0.5f, w - dp(1) * 0.5f, h - dp(1) * 0.5f, r, r, stroke);
        }

        /** Slide 1: Doble toque en la pluma (Lenovo / Huawei) + Borrador de precisión dinámico. */
        private void drawSlide1DoubleTapAndEraser(Canvas canvas, float w, float h) {
            float cy = h * 0.54f;

            // Trazo cálido dividido por un corte preciso en el centro.
            stroke.setColor(0xFFF3ECE0);
            stroke.setStrokeWidth(4.5f * density);
            path.reset();
            path.moveTo(w * 0.12f, cy + h * 0.14f);
            path.quadTo(w * 0.28f, cy - h * 0.16f, w * 0.43f, cy - h * 0.02f);
            canvas.drawPath(path, stroke);

            path.reset();
            path.moveTo(w * 0.62f, cy + h * 0.05f);
            path.quadTo(w * 0.76f, cy + h * 0.16f, w * 0.88f, cy - h * 0.10f);
            canvas.drawPath(path, stroke);

            // Anillo exterior e interior del borrador de precisión que crece con velocidad y presión.
            float ex = w * 0.525f;
            float ey = cy + h * 0.01f;
            float rSmall = Math.min(w, h) * 0.085f;
            float rBig = Math.min(w, h) * 0.165f;

            fill.setColor(0x22C84B35);
            canvas.drawCircle(ex, ey, rBig, fill);
            dashed.setColor(ColorToken.ACCENT_TERRACOTTA);
            dashed.setStrokeWidth(1.8f * density);
            canvas.drawCircle(ex, ey, rBig, dashed);

            stroke.setColor(0xFFF5EFE3);
            stroke.setStrokeWidth(2.0f * density);
            canvas.drawCircle(ex, ey, rSmall, stroke);

            // Cuerpo estilizado de lápiz óptico apuntando al borrador con pulsos de doble toque (×2).
            canvas.save();
            canvas.translate(ex + rSmall * 0.7f, ey - rSmall * 0.7f);
            canvas.rotate(-38f);
            float penLen = Math.min(w, h) * 0.56f;
            float penR = dp(7);
            // Punta del lápiz
            path.reset();
            path.moveTo(0f, 0f);
            path.lineTo(dp(16), -penR);
            path.lineTo(dp(16), penR);
            path.close();
            fill.setColor(0xFFDCD6CC);
            canvas.drawPath(path, fill);
            // Barril del lápiz
            fill.setColor(0xFF2D2A26);
            canvas.drawRoundRect(dp(15), -penR, penLen, penR, dp(4), dp(4), fill);
            stroke.setColor(0xFF8C857A);
            stroke.setStrokeWidth(1.4f * density);
            canvas.drawRoundRect(dp(15), -penR, penLen, penR, dp(4), dp(4), stroke);
            // Ondas de doble toque en el cuerpo de la pluma
            float tapX = penLen * 0.44f;
            stroke.setColor(ColorToken.ACCENT_TERRACOTTA);
            stroke.setStrokeWidth(2.0f * density);
            canvas.drawCircle(tapX, -penR - dp(4), dp(9), stroke);
            stroke.setColor(0x88C84B35);
            canvas.drawCircle(tapX, -penR - dp(4), dp(16), stroke);
            canvas.restore();

            // Etiqueta discreta "×2" sobre la zona de doble toque.
            drawMiniBadge(canvas, ex + dp(56), ey - Math.min(w, h) * 0.30f, "×2", ColorToken.ACCENT_TERRACOTTA);
        }

        /** Slide 2: Menú radial SAO (punta quieta + vibración) y 2 arcos continuos. */
        private void drawSlide2SaoAndTwoArcs(Canvas canvas, float w, float h) {
            float cx = w * 0.52f;
            float cy = h * 0.52f;
            float rad = Math.min(w, h) * 0.34f;

            // Pulso central de vibración al dejar apoyada la punta.
            fill.setColor(0x28C84B35);
            canvas.drawCircle(cx, cy, dp(22), fill);
            stroke.setColor(ColorToken.ACCENT_TERRACOTTA);
            stroke.setStrokeWidth(2f * density);
            canvas.drawCircle(cx, cy, dp(12), stroke);
            fill.setColor(0xFFF5EFE3);
            canvas.drawCircle(cx, cy, dp(4), fill);

            // Arco superior: grosor de Pluma / Lápiz (terracota continuo).
            rect.set(cx - rad, cy - rad, cx + rad, cy + rad);
            stroke.setColor(0xFF332F2B);
            stroke.setStrokeWidth(dp(8));
            canvas.drawArc(rect, -142f, 104f, false, stroke);
            stroke.setColor(ColorToken.ACCENT_TERRACOTTA);
            canvas.drawArc(rect, -142f, 64f, false, stroke);

            // Perilla sobre el arco superior.
            double topAng = Math.toRadians(-78.0);
            float tx = cx + (float) Math.cos(topAng) * rad;
            float ty = cy + (float) Math.sin(topAng) * rad;
            fill.setColor(0xFFF5EFE3);
            canvas.drawCircle(tx, ty, dp(7), fill);

            // Arco inferior: grosor de Borrador (crema continuo con auto-cambio).
            stroke.setColor(0xFF332F2B);
            stroke.setStrokeWidth(dp(8));
            canvas.drawArc(rect, 38f, 104f, false, stroke);
            stroke.setColor(0xFFE8DFD1);
            canvas.drawArc(rect, 38f, 70f, false, stroke);

            double botAng = Math.toRadians(108.0);
            float bx = cx + (float) Math.cos(botAng) * rad;
            float by = cy + (float) Math.sin(botAng) * rad;
            fill.setColor(ColorToken.ACCENT_TERRACOTTA);
            canvas.drawCircle(bx, by, dp(7), fill);

            // 3 nodos laterales de herramientas (Pluma, Borrador, Lazo) a la izquierda.
            VectorIcons.Icon[] sideIcons = { VectorIcons.Icon.PEN, VectorIcons.Icon.ERASER_PRECISION, VectorIcons.Icon.LASSO };
            float nodeX = cx - rad - dp(44);
            for (int i = 0; i < sideIcons.length; i++) {
                float ny = cy + (i - 1) * dp(38);
                fill.setColor(i == 0 ? 0xFF3A2520 : 0xFF262320);
                canvas.drawCircle(nodeX, ny, dp(15), fill);
                stroke.setColor(i == 0 ? ColorToken.ACCENT_TERRACOTTA : 0xFF4A453F);
                stroke.setStrokeWidth(1.5f * density);
                canvas.drawCircle(nodeX, ny, dp(15), stroke);

                stroke.setColor(0xFFF5EFE3);
                stroke.setStrokeWidth(1.6f * density);
                fill.setColor(0xFFF5EFE3);
                VectorIcons.drawIcon(canvas, sideIcons[i], nodeX, ny, dp(8), stroke, dashed, fill, path, new RectF());
            }

            // 3 nodos de color a la derecha.
            int[] swatches = { 0xFFF5EFE3, ColorToken.ACCENT_TERRACOTTA, 0xFF4F8A6B };
            float rightX = cx + rad + dp(44);
            for (int i = 0; i < swatches.length; i++) {
                float sy = cy + (i - 1) * dp(32);
                fill.setColor(swatches[i]);
                canvas.drawCircle(rightX, sy, dp(11), fill);
                stroke.setColor(0xFF4A453F);
                stroke.setStrokeWidth(1.4f * density);
                canvas.drawCircle(rightX, sy, dp(11), stroke);
            }
        }

        /** Slide 3: Píldora anclable a 4 esquinas o barra superior + rechazo de palma. */
        private void drawSlide3DockablePillAndPalm(Canvas canvas, float w, float h) {
            float mX = w * 0.11f;
            float mY = h * 0.14f;
            float tw = w - mX * 2f;
            float th = h - mY * 2f;

            // Marco de tablet en miniatura.
            fill.setColor(0xFF1F1D1B);
            canvas.drawRoundRect(mX, mY, mX + tw, mY + th, dp(14), dp(14), fill);
            stroke.setColor(0xFF4A453F);
            stroke.setStrokeWidth(2f * density);
            canvas.drawRoundRect(mX, mY, mX + tw, mY + th, dp(14), dp(14), stroke);

            // 5 zonas imantadas (4 esquinas + centro superior).
            float pad = dp(20);
            float[][] slots = {
                    { mX + pad, mY + pad },
                    { mX + tw - pad, mY + pad },
                    { mX + pad, mY + th - pad },
                    { mX + tw - pad, mY + th - pad },
                    { mX + tw * 0.5f, mY + pad }
            };
            dashed.setColor(0x88C84B35);
            dashed.setStrokeWidth(1.5f * density);
            for (int i = 0; i < slots.length; i++) {
                float sx = slots[i][0];
                float sy = slots[i][1];
                if (i == 3) {
                    // Píldora activa anclada en esquina inferior derecha (sin texto, puro ícono).
                    fill.setColor(0xFF2C2926);
                    canvas.drawCircle(sx, sy, dp(16), fill);
                    stroke.setColor(ColorToken.ACCENT_TERRACOTTA);
                    stroke.setStrokeWidth(2.2f * density);
                    canvas.drawCircle(sx, sy, dp(16), stroke);
                    stroke.setColor(0xFFF5EFE3);
                    stroke.setStrokeWidth(1.7f * density);
                    fill.setColor(0xFFF5EFE3);
                    VectorIcons.drawIcon(canvas, VectorIcons.Icon.PEN, sx, sy, dp(8), stroke, dashed, fill, path, new RectF());
                } else {
                    canvas.drawCircle(sx, sy, dp(13), dashed);
                }
            }

            // Flechas curvas sutiles de arrastre hacia el anclaje superior y esquinas.
            stroke.setColor(0x70E06B50);
            stroke.setStrokeWidth(1.6f * density);
            path.reset();
            path.moveTo(slots[3][0] - dp(16), slots[3][1] - dp(16));
            path.quadTo(w * 0.62f, h * 0.44f, slots[4][0] + dp(14), slots[4][1] + dp(10));
            canvas.drawPath(path, stroke);

            // Ícono central de candado de pluma (Solo lápiz / Rechazo de palma).
            float cx = w * 0.46f;
            float cy = h * 0.55f;
            fill.setColor(0xFF282522);
            canvas.drawCircle(cx, cy, dp(24), fill);
            stroke.setColor(0xFF5B554D);
            stroke.setStrokeWidth(1.5f * density);
            canvas.drawCircle(cx, cy, dp(24), stroke);
            stroke.setColor(0xFFF5EFE3);
            stroke.setStrokeWidth(2f * density);
            fill.setColor(0xFFF5EFE3);
            VectorIcons.drawIcon(canvas, VectorIcons.Icon.STYLUS_LOCK, cx, cy, dp(12), stroke, dashed, fill, path, new RectF());
        }

        /** Slide 4: Lápiz grafito, Formas inteligentes (0.5 s) y Relleno vectorial (2.0 s). */
        private void drawSlide4PencilShapesFill(Canvas canvas, float w, float h) {
            float midX = w * 0.50f;
            float cy = h * 0.52f;

            // Divisor central sutil.
            stroke.setColor(0x28ECEAE4);
            stroke.setStrokeWidth(1.2f * density);
            canvas.drawLine(midX, h * 0.16f, midX, h * 0.84f, stroke);

            // Mitad izquierda: trazo a mano convirtiéndose en figura geométrica perfecta + flecha.
            float lx = w * 0.26f;
            float rr = Math.min(w * 0.13f, h * 0.24f);
            dashed.setColor(0x70A8A298);
            dashed.setStrokeWidth(1.6f * density);
            canvas.drawOval(lx - rr * 1.08f, cy - rr * 0.90f, lx + rr * 1.04f, cy + rr * 1.05f, dashed);

            stroke.setColor(0xFFF5EFE3);
            stroke.setStrokeWidth(2.6f * density);
            canvas.drawCircle(lx, cy, rr, stroke);

            // Pequeña flecha geométrica limpia arriba a la derecha del círculo.
            stroke.setColor(ColorToken.ACCENT_TERRACOTTA);
            stroke.setStrokeWidth(2.2f * density);
            canvas.drawLine(lx + rr * 0.65f, cy - rr * 0.95f, lx + rr * 1.25f, cy - rr * 1.25f, stroke);
            drawMiniBadge(canvas, lx, cy + rr + dp(18), "0.5 s", 0xFF3A3530);

            // Mitad derecha: polígono cerrado rellenándose con halo radial de 2.0 s.
            float rx = w * 0.74f;
            path.reset();
            path.moveTo(rx, cy - rr * 1.05f);
            path.lineTo(rx + rr * 1.05f, cy + rr * 0.85f);
            path.lineTo(rx - rr * 1.05f, cy + rr * 0.85f);
            path.close();
            fill.setColor(0x66C84B35);
            canvas.drawPath(path, fill);
            stroke.setColor(0xFFF5EFE3);
            stroke.setStrokeWidth(2.4f * density);
            canvas.drawPath(path, stroke);

            // Anillo de progreso ColorDrop en el centro.
            rect.set(rx - dp(16), cy - dp(4), rx + dp(16), cy + dp(28));
            stroke.setColor(ColorToken.ACCENT_TERRACOTTA);
            stroke.setStrokeWidth(3f * density);
            canvas.drawArc(rect, -90f, 270f, false, stroke);
            drawMiniBadge(canvas, rx, cy + rr + dp(18), "2.0 s", ColorToken.ACCENT_TERRACOTTA);
        }

        /** Slide 5: Lazo con escalado, Dictado por voz y Biblioteca Panels con portadas 3:4. */
        private void drawSlide5LassoVoicePanels(Canvas canvas, float w, float h) {
            float cy = h * 0.52f;
            float colW = w / 3f;

            // Columna 1: Lazo punteado con 4 nodos de esquina.
            float x1 = colW * 0.5f;
            float box = Math.min(colW * 0.54f, h * 0.42f);
            dashed.setColor(ColorToken.ACCENT_TERRACOTTA);
            dashed.setStrokeWidth(1.9f * density);
            canvas.drawRoundRect(x1 - box * 0.55f, cy - box * 0.5f, x1 + box * 0.55f, cy + box * 0.5f, dp(6), dp(6), dashed);
            float[][] corners = {
                    { x1 - box * 0.55f, cy - box * 0.5f },
                    { x1 + box * 0.55f, cy - box * 0.5f },
                    { x1 - box * 0.55f, cy + box * 0.5f },
                    { x1 + box * 0.55f, cy + box * 0.5f }
            };
            fill.setColor(0xFFF5EFE3);
            for (float[] c : corners) canvas.drawCircle(c[0], c[1], 4.5f * density, fill);
            // Trazo dentro de la selección
            stroke.setColor(0xFFF5EFE3);
            stroke.setStrokeWidth(2.4f * density);
            path.reset();
            path.moveTo(x1 - box * 0.30f, cy + box * 0.12f);
            path.quadTo(x1, cy - box * 0.25f, x1 + box * 0.30f, cy + box * 0.08f);
            canvas.drawPath(path, stroke);

            // Columna 2: Micrófono -> tarjeta de texto limpio.
            float x2 = colW * 1.5f;
            fill.setColor(0xFF282522);
            canvas.drawCircle(x2, cy - dp(22), dp(19), fill);
            stroke.setColor(ColorToken.ACCENT_TERRACOTTA);
            stroke.setStrokeWidth(1.8f * density);
            canvas.drawCircle(x2, cy - dp(22), dp(19), stroke);
            stroke.setColor(0xFFF5EFE3);
            fill.setColor(0xFFF5EFE3);
            VectorIcons.drawIcon(canvas, VectorIcons.Icon.MIC, x2, cy - dp(22), 9.5f * density, stroke, dashed, fill, path, new RectF());

            fill.setColor(0xFF252320);
            canvas.drawRoundRect(x2 - dp(42), cy + dp(8), x2 + dp(42), cy + dp(40), dp(8), dp(8), fill);
            stroke.setColor(0xFF47423C);
            stroke.setStrokeWidth(1.2f * density);
            canvas.drawRoundRect(x2 - dp(42), cy + dp(8), x2 + dp(42), cy + dp(40), dp(8), dp(8), stroke);
            stroke.setColor(0xFFDCD6CC);
            stroke.setStrokeWidth(2f * density);
            canvas.drawLine(x2 - dp(30), cy + dp(20), x2 + dp(28), cy + dp(20), stroke);
            canvas.drawLine(x2 - dp(30), cy + dp(29), x2 + dp(10), cy + dp(29), stroke);

            // Columna 3: Portadas verticales 3:4 estilo Panels (foto + carpeta limpia).
            float x3 = colW * 2.5f;
            float cw = Math.min(colW * 0.34f, dp(48));
            float ch = cw * (4f / 3f);

            // Tarjeta trasera: carpeta limpia.
            float bL = x3 - cw * 0.15f;
            float bT = cy - ch * 0.56f;
            fill.setColor(0xFF2C2925);
            canvas.drawRoundRect(bL, bT, bL + cw, bT + ch, dp(8), dp(8), fill);
            stroke.setColor(0xFF504B44);
            stroke.setStrokeWidth(1.3f * density);
            canvas.drawRoundRect(bL, bT, bL + cw, bT + ch, dp(8), dp(8), stroke);

            // Tarjeta frontal: portada con montaña ilustrada en tonos cálidos.
            float fL = x3 - cw * 0.78f;
            float fT = cy - ch * 0.38f;
            fill.setColor(0xFF3A2823);
            canvas.drawRoundRect(fL, fT, fL + cw, fT + ch, dp(8), dp(8), fill);
            fill.setColor(ColorToken.ACCENT_TERRACOTTA);
            canvas.drawCircle(fL + cw * 0.72f, fT + ch * 0.28f, dp(6), fill);
            path.reset();
            path.moveTo(fL + dp(4), fT + ch - dp(6));
            path.lineTo(fL + cw * 0.42f, fT + ch * 0.48f);
            path.lineTo(fL + cw * 0.72f, fT + ch * 0.72f);
            path.lineTo(fL + cw - dp(4), fT + ch * 0.56f);
            path.lineTo(fL + cw - dp(4), fT + ch - dp(6));
            path.close();
            fill.setColor(0xFFF2ECE0);
            canvas.drawPath(path, fill);
            stroke.setColor(0x88FFFFFF);
            stroke.setStrokeWidth(1.2f * density);
            canvas.drawRoundRect(fL, fT, fL + cw, fT + ch, dp(8), dp(8), stroke);
        }

        private void drawMiniBadge(Canvas canvas, float cx, float cy, String label, int bgColor) {
            text.setTextSize(11.5f * density);
            float bw = Math.max(dp(34), text.measureText(label) + dp(14));
            float bh = dp(20);
            fill.setColor(bgColor);
            canvas.drawRoundRect(cx - bw * 0.5f, cy - bh * 0.5f, cx + bw * 0.5f, cy + bh * 0.5f, bh * 0.5f, bh * 0.5f, fill);
            text.setColor(0xFFFAF7F2);
            Paint.FontMetrics fm = text.getFontMetrics();
            float baseY = cy - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(label, cx, baseY, text);
        }
    }

    private GradientDrawable makeRounded(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(dp(1), stroke);
        return d;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
