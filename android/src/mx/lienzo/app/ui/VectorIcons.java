package mx.lienzo.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Biblioteca ligera de íconos vectoriales puros dibujados directamente en Canvas (v1.2).
 * Cero dependencias externas, nitidez perfecta en 3200×2000 (Yoga Tab) y 2800×1840 (MatePad Pro 12.x).
 */
public final class VectorIcons {

    public enum Icon {
        BACK,
        UNDO,
        REDO,
        PAGES,
        PAPER,
        SHAPES,
        MIC,
        STYLUS_LOCK,
        STYLUS_UNLOCK,
        MORE,
        PLUS,
        IMPORT,
        PEN,
        PENCIL,
        HIGHLIGHTER,
        ERASER_PRECISION,
        ERASER_STROKE,
        LASSO,
        PHOTO,
        GUIDE,
        SEARCH,
        LIBRARY,
        CLOCK
    }

    private VectorIcons() {
    }

    /** Vista compacta de ícono vectorial puro (reutilizable en botones de barra, píldora y biblioteca). */
    public static final class IconView extends View {
        private Icon icon;
        private final float density;
        private int preferredSizePx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dashedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF rect = new RectF();

        public IconView(Context context, Icon icon, int tintColor) {
            super(context);
            this.icon = icon;
            this.density = context.getResources().getDisplayMetrics().density;
            this.preferredSizePx = Math.round(24f * density);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(1.9f * density);
            paint.setColor(tintColor);

            dashedPaint.setStyle(Paint.Style.STROKE);
            dashedPaint.setStrokeCap(Paint.Cap.ROUND);
            dashedPaint.setStrokeWidth(1.8f * density);
            dashedPaint.setColor(tintColor);
            dashedPaint.setPathEffect(new DashPathEffect(new float[] { 3.0f * density, 2.5f * density }, 0f));

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(tintColor);
        }

        public void setIcon(Icon icon) {
            this.icon = icon;
            invalidate();
        }

        public void setTintColor(int color) {
            paint.setColor(color);
            dashedPaint.setColor(color);
            fillPaint.setColor(color);
            invalidate();
        }

        public void setPreferredSizePx(int px) {
            this.preferredSizePx = Math.max(1, px);
            requestLayout();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            // Evita que View con WRAP_CONTENT se expanda a toda la pantalla dentro de un LinearLayout.
            int w = resolveSize(preferredSizePx, widthMeasureSpec);
            int h = resolveSize(preferredSizePx, heightMeasureSpec);
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float s = Math.min(cx, cy) * 0.68f;
            drawIcon(canvas, icon, cx, cy, s, paint, dashedPaint, fillPaint, path, rect);
        }
    }

    /** Construye un chip/botón de ícono puro con superficie opaca de alto contraste. */
    public static IconView makeIconButton(
            Context ctx, Icon icon, int bgArgb, int borderArgb, int iconColor, int sizeDp, int radiusDp, float density) {
        IconView iv = new IconView(ctx, icon, iconColor);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgArgb);
        bg.setCornerRadius(radiusDp * density);
        bg.setStroke(Math.max(1, Math.round(1.3f * density)), borderArgb);
        iv.setBackground(bg);
        int px = Math.round(sizeDp * density);
        iv.setPreferredSizePx(px);
        iv.setLayoutParams(new LinearLayout.LayoutParams(px, px));
        return iv;
    }

    /** Construye un chip horizontal compacto combinando ícono vectorial + texto breve opcional. */
    public static LinearLayout makeIconLabelChip(
            Context ctx, Icon icon, String label, int bgArgb, int borderArgb, int fgColor, float density) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        int padH = Math.round(11f * density);
        int padV = Math.round(7f * density);
        box.setPadding(padH, padV, padH, padV);

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgArgb);
        bg.setCornerRadius(14f * density);
        bg.setStroke(Math.max(1, Math.round(1.3f * density)), borderArgb);
        box.setBackground(bg);

        IconView iv = new IconView(ctx, icon, fgColor);
        int iconPx = Math.round(18f * density);
        box.addView(iv, new LinearLayout.LayoutParams(iconPx, iconPx));

        if (label != null && !label.isEmpty()) {
            TextView tv = new TextView(ctx);
            tv.setText(label);
            tv.setTextColor(fgColor);
            tv.setTextSize(13f);
            tv.setSingleLine(true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = Math.round(6f * density);
            box.addView(tv, lp);
        }
        return box;
    }

    /** Dibuja cualquier ícono vectorial centrado en (cx, cy) con semirradio s (cero asignaciones). */
    public static void drawIcon(
            Canvas canvas, Icon icon, float cx, float cy, float s,
            Paint stroke, Paint dashed, Paint fill, Path path, RectF rect) {
        if (icon == null) return;
        path.reset();
        switch (icon) {
            case BACK:
                canvas.drawLine(cx + s * 0.65f, cy, cx - s * 0.65f, cy, stroke);
                path.moveTo(cx - s * 0.15f, cy - s * 0.55f);
                path.lineTo(cx - s * 0.7f, cy);
                path.lineTo(cx - s * 0.15f, cy + s * 0.55f);
                canvas.drawPath(path, stroke);
                break;

            case UNDO:
                rect.set(cx - s * 0.45f, cy - s * 0.25f, cx + s * 0.72f, cy + s * 0.85f);
                canvas.drawArc(rect, -110f, 165f, false, stroke);
                path.moveTo(cx - s * 0.18f, cy - s * 0.62f);
                path.lineTo(cx - s * 0.65f, cy - s * 0.22f);
                path.lineTo(cx - s * 0.18f, cy + s * 0.18f);
                canvas.drawPath(path, stroke);
                break;

            case REDO:
                rect.set(cx - s * 0.72f, cy - s * 0.25f, cx + s * 0.45f, cy + s * 0.85f);
                canvas.drawArc(rect, -70f, -165f, false, stroke);
                path.moveTo(cx + s * 0.18f, cy - s * 0.62f);
                path.lineTo(cx + s * 0.65f, cy - s * 0.22f);
                path.lineTo(cx + s * 0.18f, cy + s * 0.18f);
                canvas.drawPath(path, stroke);
                break;

            case PAGES:
                rect.set(cx - s * 0.65f, cy - s * 0.5f, cx + s * 0.35f, cy + s * 0.75f);
                canvas.drawRoundRect(rect, s * 0.16f, s * 0.16f, stroke);
                path.moveTo(cx - s * 0.25f, cy - s * 0.5f);
                path.lineTo(cx - s * 0.25f, cy - s * 0.75f);
                path.lineTo(cx + s * 0.68f, cy - s * 0.75f);
                path.lineTo(cx + s * 0.68f, cy + s * 0.42f);
                path.lineTo(cx + s * 0.35f, cy + s * 0.42f);
                canvas.drawPath(path, stroke);
                break;

            case PAPER:
                rect.set(cx - s * 0.65f, cy - s * 0.72f, cx + s * 0.65f, cy + s * 0.72f);
                canvas.drawRoundRect(rect, s * 0.16f, s * 0.16f, stroke);
                canvas.drawLine(cx - s * 0.38f, cy - s * 0.25f, cx + s * 0.38f, cy - s * 0.25f, stroke);
                canvas.drawLine(cx - s * 0.38f, cy + s * 0.15f, cx + s * 0.38f, cy + s * 0.15f, stroke);
                canvas.drawLine(cx, cy - s * 0.52f, cx, cy + s * 0.48f, stroke);
                break;

            case SHAPES:
                // Triángulo arriba-izq + círculo abajo-der: reconoce Smart Shapes de inmediato.
                path.moveTo(cx - s * 0.22f, cy - s * 0.75f);
                path.lineTo(cx - s * 0.78f, cy + s * 0.22f);
                path.lineTo(cx + s * 0.25f, cy + s * 0.22f);
                path.close();
                canvas.drawPath(path, stroke);
                canvas.drawCircle(cx + s * 0.36f, cy + s * 0.32f, s * 0.42f, stroke);
                break;

            case MIC:
                rect.set(cx - s * 0.28f, cy - s * 0.78f, cx + s * 0.28f, cy + s * 0.15f);
                canvas.drawRoundRect(rect, s * 0.28f, s * 0.28f, stroke);
                rect.set(cx - s * 0.55f, cy - s * 0.35f, cx + s * 0.55f, cy + s * 0.46f);
                canvas.drawArc(rect, 0f, 180f, false, stroke);
                canvas.drawLine(cx, cy + s * 0.46f, cx, cy + s * 0.80f, stroke);
                canvas.drawLine(cx - s * 0.35f, cy + s * 0.80f, cx + s * 0.35f, cy + s * 0.80f, stroke);
                break;

            case STYLUS_LOCK:
                // Pluma inclinada + candado mini (Solo lápiz ON).
                path.moveTo(cx - s * 0.72f, cy + s * 0.65f);
                path.lineTo(cx + s * 0.25f, cy - s * 0.65f);
                path.lineTo(cx + s * 0.55f, cy - s * 0.38f);
                path.lineTo(cx - s * 0.42f, cy + s * 0.68f);
                path.close();
                canvas.drawPath(path, stroke);
                rect.set(cx + s * 0.18f, cy + s * 0.18f, cx + s * 0.78f, cy + s * 0.72f);
                canvas.drawRoundRect(rect, s * 0.12f, s * 0.12f, fill);
                rect.set(cx + s * 0.30f, cy - s * 0.08f, cx + s * 0.66f, cy + s * 0.28f);
                canvas.drawArc(rect, 180f, 180f, false, stroke);
                break;

            case STYLUS_UNLOCK:
                // Pluma + toque abierto (Dedo libre).
                path.moveTo(cx - s * 0.72f, cy + s * 0.65f);
                path.lineTo(cx + s * 0.40f, cy - s * 0.68f);
                path.lineTo(cx + s * 0.72f, cy - s * 0.38f);
                path.lineTo(cx - s * 0.40f, cy + s * 0.70f);
                path.close();
                canvas.drawPath(path, stroke);
                canvas.drawCircle(cx + s * 0.46f, cy + s * 0.46f, s * 0.22f, stroke);
                break;

            case MORE:
                canvas.drawCircle(cx - s * 0.52f, cy, s * 0.14f, fill);
                canvas.drawCircle(cx, cy, s * 0.14f, fill);
                canvas.drawCircle(cx + s * 0.52f, cy, s * 0.14f, fill);
                break;

            case PLUS:
                canvas.drawLine(cx - s * 0.62f, cy, cx + s * 0.62f, cy, stroke);
                canvas.drawLine(cx, cy - s * 0.62f, cx, cy + s * 0.62f, stroke);
                break;

            case IMPORT:
                canvas.drawLine(cx, cy - s * 0.70f, cx, cy + s * 0.25f, stroke);
                path.moveTo(cx - s * 0.36f, cy - s * 0.10f);
                path.lineTo(cx, cy + s * 0.28f);
                path.lineTo(cx + s * 0.36f, cy - s * 0.10f);
                canvas.drawPath(path, stroke);
                path.reset();
                path.moveTo(cx - s * 0.70f, cy + s * 0.25f);
                path.lineTo(cx - s * 0.70f, cy + s * 0.70f);
                path.lineTo(cx + s * 0.70f, cy + s * 0.70f);
                path.lineTo(cx + s * 0.70f, cy + s * 0.25f);
                canvas.drawPath(path, stroke);
                break;

            case PEN:
                path.moveTo(cx - s * 0.70f, cy + s * 0.70f);
                path.lineTo(cx - s * 0.20f, cy + s * 0.55f);
                path.lineTo(cx + s * 0.72f, cy - s * 0.37f);
                path.lineTo(cx + s * 0.37f, cy - s * 0.72f);
                path.lineTo(cx - s * 0.55f, cy + s * 0.20f);
                path.close();
                canvas.drawPath(path, stroke);
                canvas.drawLine(cx - s * 0.70f, cy + s * 0.70f, cx + s * 0.15f, cy - s * 0.15f, stroke);
                break;

            case PENCIL:
                path.moveTo(cx - s * 0.72f, cy + s * 0.72f);
                path.lineTo(cx - s * 0.18f, cy + s * 0.56f);
                path.lineTo(cx + s * 0.72f, cy - s * 0.34f);
                path.lineTo(cx + s * 0.34f, cy - s * 0.72f);
                path.lineTo(cx - s * 0.56f, cy + s * 0.18f);
                path.close();
                path.moveTo(cx - s * 0.52f, cy + s * 0.16f);
                path.lineTo(cx - s * 0.16f, cy + s * 0.52f);
                path.moveTo(cx + s * 0.16f, cy - s * 0.52f);
                path.lineTo(cx + s * 0.52f, cy - s * 0.16f);
                canvas.drawPath(path, stroke);
                break;

            case HIGHLIGHTER:
                path.moveTo(cx - s * 0.70f, cy + s * 0.65f);
                path.lineTo(cx - s * 0.10f, cy + s * 0.65f);
                path.lineTo(cx + s * 0.70f, cy - s * 0.15f);
                path.lineTo(cx + s * 0.15f, cy - s * 0.70f);
                path.lineTo(cx - s * 0.65f, cy + s * 0.10f);
                path.close();
                canvas.drawPath(path, stroke);
                break;

            case ERASER_PRECISION:
                // Dibujo vectorial claro de goma de borrar con línea sólida + punto de precisión.
                path.moveTo(cx - s * 0.70f, cy + s * 0.20f);
                path.lineTo(cx + s * 0.12f, cy - s * 0.62f);
                path.lineTo(cx + s * 0.72f, cy - s * 0.02f);
                path.lineTo(cx - s * 0.04f, cy + s * 0.65f);
                path.lineTo(cx - s * 0.45f, cy + s * 0.65f);
                path.close();
                canvas.drawPath(path, stroke);
                canvas.drawLine(cx - s * 0.25f, cy - s * 0.24f, cx + s * 0.34f, cy + s * 0.35f, stroke);
                canvas.drawLine(cx - s * 0.65f, cy + s * 0.68f, cx + s * 0.68f, cy + s * 0.68f, stroke);
                canvas.drawCircle(cx + s * 0.62f, cy - s * 0.52f, s * 0.16f, fill);
                break;

            case ERASER_STROKE:
                // Dibujo vectorial de goma de borrar con línea punteada (borra trazo completo).
                path.moveTo(cx - s * 0.70f, cy + s * 0.20f);
                path.lineTo(cx + s * 0.12f, cy - s * 0.62f);
                path.lineTo(cx + s * 0.72f, cy - s * 0.02f);
                path.lineTo(cx - s * 0.04f, cy + s * 0.65f);
                path.lineTo(cx - s * 0.45f, cy + s * 0.65f);
                path.close();
                canvas.drawPath(path, stroke);
                canvas.drawLine(cx - s * 0.65f, cy + s * 0.68f, cx + s * 0.68f, cy + s * 0.68f, dashed);
                break;

            case LASSO:
                rect.set(cx - s * 0.72f, cy - s * 0.58f, cx + s * 0.72f, cy + s * 0.36f);
                canvas.drawOval(rect, dashed);
                canvas.drawLine(cx - s * 0.10f, cy + s * 0.36f, cx + s * 0.36f, cy + s * 0.78f, stroke);
                break;

            case PHOTO:
                rect.set(cx - s * 0.72f, cy - s * 0.60f, cx + s * 0.72f, cy + s * 0.60f);
                canvas.drawRoundRect(rect, s * 0.16f, s * 0.16f, stroke);
                canvas.drawCircle(cx - s * 0.30f, cy - s * 0.22f, s * 0.14f, fill);
                path.moveTo(cx - s * 0.55f, cy + s * 0.45f);
                path.lineTo(cx - s * 0.08f, cy - s * 0.04f);
                path.lineTo(cx + s * 0.20f, cy + s * 0.22f);
                path.lineTo(cx + s * 0.40f, cy + s * 0.02f);
                path.lineTo(cx + s * 0.60f, cy + s * 0.45f);
                canvas.drawPath(path, stroke);
                break;

            case GUIDE:
                canvas.drawCircle(cx, cy, s * 0.72f, stroke);
                canvas.drawCircle(cx, cy - s * 0.32f, s * 0.10f, fill);
                canvas.drawLine(cx, cy - s * 0.08f, cx, cy + s * 0.42f, stroke);
                break;

            case SEARCH:
                canvas.drawCircle(cx - s * 0.16f, cy - s * 0.16f, s * 0.48f, stroke);
                canvas.drawLine(cx + s * 0.20f, cy + s * 0.20f, cx + s * 0.68f, cy + s * 0.68f, stroke);
                break;

            case LIBRARY:
                // Tres lomos/capas apiladas estilo Panels Library.
                path.moveTo(cx, cy - s * 0.62f);
                path.lineTo(cx + s * 0.68f, cy - s * 0.24f);
                path.lineTo(cx, cy + s * 0.14f);
                path.lineTo(cx - s * 0.68f, cy - s * 0.24f);
                path.close();
                canvas.drawPath(path, stroke);
                path.reset();
                path.moveTo(cx - s * 0.68f, cy + s * 0.12f);
                path.lineTo(cx, cy + s * 0.50f);
                path.lineTo(cx + s * 0.68f, cy + s * 0.12f);
                canvas.drawPath(path, stroke);
                path.reset();
                path.moveTo(cx - s * 0.68f, cy + s * 0.40f);
                path.lineTo(cx, cy + s * 0.76f);
                path.lineTo(cx + s * 0.68f, cy + s * 0.40f);
                canvas.drawPath(path, stroke);
                break;

            case CLOCK:
                canvas.drawCircle(cx, cy, s * 0.70f, stroke);
                canvas.drawLine(cx, cy, cx, cy - s * 0.38f, stroke);
                canvas.drawLine(cx, cy, cx + s * 0.32f, cy + s * 0.18f, stroke);
                break;
        }
    }
}
