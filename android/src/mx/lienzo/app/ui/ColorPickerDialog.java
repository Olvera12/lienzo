package mx.lienzo.app.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import mx.lienzo.app.R;
import mx.lienzo.app.input.HardwareProfile;
import mx.lienzo.core.model.ColorToken;

import java.util.List;
import java.util.Locale;

/**
 * Selector de color libre HSV + colores útiles + sección persistente de colores guardados (Fase 4).
 * Estética carbón mate sin blur, con acceso directo al Gotero sobre el lienzo.
 */
public final class ColorPickerDialog {

    public interface Listener {
        void onColorChosen(ColorToken token);
        void onRequestEyedropper();
        default void onDismissed() {}
    }

    // Paleta curada de 8 tintas útiles para apuntes, diagramas y estudio.
    private static final int[] USEFUL_COLORS = new int[] {
            0xFFECEAE4, 0xFF1A1A1A, 0xFFC84B35, 0xFFD49A3A,
            0xFF4F8A6B, 0xFF3E7CB1, 0xFF7B5EA7, 0xFFB85D7A
    };

    private ColorPickerDialog() {
    }

    public static void show(Context ctx, HardwareProfile profile, int initialArgb, Listener listener) {
        final float density = ctx.getResources().getDisplayMetrics().density;
        final float[] hsv = new float[3];
        Color.colorToHSV(initialArgb | 0xFF000000, hsv);
        if (hsv[1] < 0.01f && hsv[2] < 0.01f) {
            hsv[0] = 10f;
            hsv[1] = 0.72f;
            hsv[2] = 0.80f;
        }

        ScrollView scroll = new ScrollView(ctx);
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20, density), dp(14, density), dp(20, density), dp(8, density));

        // 1. Vista previa en vivo + código HEX + botones Guardar y Gotero.
        LinearLayout previewRow = new LinearLayout(ctx);
        previewRow.setOrientation(LinearLayout.HORIZONTAL);
        previewRow.setGravity(Gravity.CENTER_VERTICAL);

        View swatchView = new View(ctx);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(42, density), dp(42, density));
        previewRow.addView(swatchView, swLp);

        TextView hexLabel = new TextView(ctx);
        hexLabel.setTextColor(0xFFF5EFE3);
        hexLabel.setTextSize(15f);
        hexLabel.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        LinearLayout.LayoutParams hxLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        hxLp.leftMargin = dp(12, density);
        previewRow.addView(hexLabel, hxLp);

        TextView btnSaveSwatch = makeChip(ctx, ctx.getString(R.string.color_save_swatch), 0xFF2B2825, 0xFF4E473F, density);
        previewRow.addView(btnSaveSwatch);

        TextView btnDropper = makeChip(ctx, ctx.getString(R.string.color_eyedropper), 0xFF3A2520, ColorToken.ACCENT_TERRACOTTA, density);
        LinearLayout.LayoutParams drLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        drLp.leftMargin = dp(8, density);
        previewRow.addView(btnDropper, drLp);

        root.addView(previewRow);

        // 2. Cuadro 2D Saturación/Brillo + barra de Tono (Hue).
        final SvSquareView svView = new SvSquareView(ctx, hsv, density);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(168, density));
        svLp.topMargin = dp(14, density);
        root.addView(svView, svLp);

        final HueBarView hueView = new HueBarView(ctx, hsv, density);
        LinearLayout.LayoutParams hueLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(28, density));
        hueLp.topMargin = dp(12, density);
        root.addView(hueView, hueLp);

        Runnable syncPreview = () -> {
            int col = Color.HSVToColor(hsv);
            swatchView.setBackground(makeSwatchBg(col, 0xFF5A544D, 12, density));
            hexLabel.setText(String.format(Locale.ROOT, "#%06X", col & 0x00FFFFFF));
        };
        svView.setOnChanged(syncPreview);
        hueView.setOnChanged(() -> {
            svView.invalidate();
            syncPreview.run();
        });
        syncPreview.run();

        // 3. Colores útiles (acceso de 1 toque).
        root.addView(makeSectionTitle(ctx, R.string.color_section_useful, density));
        LinearLayout usefulRow = new LinearLayout(ctx);
        usefulRow.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < USEFUL_COLORS.length; i++) {
            final int c = USEFUL_COLORS[i];
            View dot = new View(ctx);
            dot.setBackground(makeSwatchBg(c, 0xFF554F48, 16, density));
            dot.setOnClickListener(v -> {
                Color.colorToHSV(c, hsv);
                svView.invalidate();
                hueView.invalidate();
                syncPreview.run();
            });
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(32, density), dp(32, density));
            if (i > 0) dlp.leftMargin = dp(8, density);
            usefulRow.addView(dot, dlp);
        }
        HorizontalScrollView usefulScroll = new HorizontalScrollView(ctx);
        usefulScroll.setHorizontalScrollBarEnabled(false);
        usefulScroll.addView(usefulRow);
        root.addView(usefulScroll);

        // 4. Colores guardados por el usuario (persistentes en HardwareProfile).
        root.addView(makeSectionTitle(ctx, R.string.color_section_saved, density));
        LinearLayout savedRow = new LinearLayout(ctx);
        savedRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView savedEmpty = new TextView(ctx);
        savedEmpty.setText(R.string.color_saved_empty);
        savedEmpty.setTextColor(0xFF8C867C);
        savedEmpty.setTextSize(12f);

        Runnable[] rebuildSavedRef = new Runnable[1];
        rebuildSavedRef[0] = () -> {
            savedRow.removeAllViews();
            List<Integer> saved = profile.getSavedColors();
            if (saved.isEmpty()) {
                savedRow.addView(savedEmpty);
                return;
            }
            for (int i = 0; i < saved.size(); i++) {
                final int c = saved.get(i);
                View dot = new View(ctx);
                dot.setBackground(makeSwatchBg(c, 0xFF6B645B, 16, density));
                dot.setOnClickListener(v -> {
                    Color.colorToHSV(c, hsv);
                    svView.invalidate();
                    hueView.invalidate();
                    syncPreview.run();
                });
                dot.setOnLongClickListener(v -> {
                    profile.removeSavedColor(c);
                    rebuildSavedRef[0].run();
                    return true;
                });
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(32, density), dp(32, density));
                if (i > 0) dlp.leftMargin = dp(8, density);
                savedRow.addView(dot, dlp);
            }
        };
        rebuildSavedRef[0].run();

        HorizontalScrollView savedScroll = new HorizontalScrollView(ctx);
        savedScroll.setHorizontalScrollBarEnabled(false);
        savedScroll.addView(savedRow);
        root.addView(savedScroll);

        btnSaveSwatch.setOnClickListener(v -> {
            profile.addSavedColor(Color.HSVToColor(hsv));
            rebuildSavedRef[0].run();
        });

        scroll.addView(root);

        AlertDialog dialog = new AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.color_picker_title)
                .setView(scroll)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.color_apply, (d, w) -> {
                    if (listener != null) {
                        listener.onColorChosen(ColorToken.literal(Color.HSVToColor(hsv)));
                    }
                })
                .create();

        btnDropper.setOnClickListener(v -> {
            dialog.dismiss();
            if (listener != null) {
                listener.onRequestEyedropper();
            }
        });

        dialog.setOnDismissListener(d -> {
            if (listener != null) {
                listener.onDismissed();
            }
        });
        dialog.show();
    }

    /** Cuadro 2D de Saturación (X) y Brillo (Y) para el tono activo. */
    private static final class SvSquareView extends View {
        private final float[] hsv;
        private final float density;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Runnable onChanged;

        SvSquareView(Context ctx, float[] hsv, float density) {
            super(ctx);
            this.hsv = hsv;
            this.density = density;
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(2.4f * density);
        }

        void setOnChanged(Runnable r) {
            this.onChanged = r;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 2f || h <= 2f) return;
            float r = 10f * density;

            int pureHue = Color.HSVToColor(new float[] { hsv[0], 1f, 1f });
            paint.setShader(new LinearGradient(0f, 0f, w, 0f, Color.WHITE, pureHue, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(0f, 0f, w, h, r, r, paint);

            paint.setShader(new LinearGradient(0f, 0f, 0f, h, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(0f, 0f, w, h, r, r, paint);
            paint.setShader(null);

            float cx = Math.max(0f, Math.min(w, hsv[1] * w));
            float cy = Math.max(0f, Math.min(h, (1f - hsv[2]) * h));
            ringPaint.setColor(hsv[2] > 0.55f ? 0xFF171717 : 0xFFFFFBF6);
            canvas.drawCircle(cx, cy, 9f * density, ringPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (getWidth() <= 0 || getHeight() <= 0) return false;
            getParent().requestDisallowInterceptTouchEvent(true);
            hsv[1] = Math.max(0f, Math.min(1f, event.getX() / getWidth()));
            hsv[2] = Math.max(0f, Math.min(1f, 1f - (event.getY() / getHeight())));
            invalidate();
            if (onChanged != null) onChanged.run();
            return true;
        }
    }

    /** Barra horizontal continua de Tono (0°..360°). */
    private static final class HueBarView extends View {
        private static final int[] SPECTRUM = new int[] {
                0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000
        };
        private final float[] hsv;
        private final float density;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Runnable onChanged;

        HueBarView(Context ctx, float[] hsv, float density) {
            super(ctx);
            this.hsv = hsv;
            this.density = density;
            thumbPaint.setStyle(Paint.Style.STROKE);
            thumbPaint.setStrokeWidth(2.6f * density);
            thumbPaint.setColor(0xFFFFFBF6);
        }

        void setOnChanged(Runnable r) {
            this.onChanged = r;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 2f || h <= 2f) return;
            float r = h * 0.5f;
            paint.setShader(new LinearGradient(0f, 0f, w, 0f, SPECTRUM, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(0f, 0f, w, h, r, r, paint);
            paint.setShader(null);

            float cx = Math.max(r, Math.min(w - r, (hsv[0] / 360f) * w));
            canvas.drawCircle(cx, h * 0.5f, h * 0.44f, thumbPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (getWidth() <= 0) return false;
            getParent().requestDisallowInterceptTouchEvent(true);
            hsv[0] = Math.max(0f, Math.min(359.9f, (event.getX() / getWidth()) * 360f));
            invalidate();
            if (onChanged != null) onChanged.run();
            return true;
        }
    }

    private static TextView makeSectionTitle(Context ctx, int resId, float density) {
        TextView tv = new TextView(ctx);
        tv.setText(resId);
        tv.setTextColor(0xFFB8B2A8);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(14, density), 0, dp(6, density));
        return tv;
    }

    private static TextView makeChip(Context ctx, String text, int fill, int border, float density) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xFFF5EFE3);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(10, density), dp(7, density), dp(10, density), dp(7, density));
        tv.setBackground(makeSwatchBg(fill, border, 10, density));
        return tv;
    }

    private static GradientDrawable makeSwatchBg(int fill, int stroke, int radiusDp, float density) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusDp * density);
        d.setStroke(Math.max(1, Math.round(1.3f * density)), stroke);
        return d;
    }

    private static int dp(int v, float d) {
        return Math.round(v * d);
    }
}
