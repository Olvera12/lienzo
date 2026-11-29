package mx.lienzo.app.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import mx.lienzo.app.R;
import mx.lienzo.core.model.ColorToken;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.NotebookMeta;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Pantalla de Biblioteca estilo Panels (v1.2).
 *
 * - Cuadrícula visual limpia de portadas verticales 3:4 flotando sobre carbón mate (#171717),
 *   con estética editorial cálida y cero saturación de texto.
 * - Soporta 3 estados reales de portada por libreta:
 *   1) PHOTO: fotografía del dispositivo recortada a 3:4 (cover.jpg).
 *   2) DRAWN: portada dibujada a mano en el lienzo (cover.jpg).
 *   3) NONE: carpeta minimalista limpia estilo Panels (sin OCR ni texto encimado).
 * - Botonera superior basada en íconos vectoriales (VectorIcons): el selector de idioma ES/EN,
 *   el Calibrador de pluma y la Guía visual de atajos viven ocultos en el menú de tres puntos (⋯).
 */
public final class LibraryView extends FrameLayout {

    public interface LibraryListener {
        void onOpenNotebook(NotebookMeta meta);
        void onCreateNotebook(String title, Enums.ThemeId theme, Enums.TemplateType template, Enums.CoverMode coverChoice);
        void onRenameNotebook(NotebookMeta meta, String newTitle);
        void onDeleteNotebook(NotebookMeta meta);
        void onExportBackup(NotebookMeta meta);
        void onImportBackup();
        void onPickCoverPhoto(NotebookMeta meta);
        void onClearCover(NotebookMeta meta);
        void onOpenPenSetup();
        void onToggleLanguage();
        void onOpenGuide();
        File resolveCoverFile(UUID notebookId);
    }

    private final LibraryListener listener;
    private final float density;
    private final LinearLayout rootContainer;
    private final LinearLayout shelfContainer;
    private final TextView emptyHint;

    private List<NotebookMeta> currentNotebooks = new ArrayList<>();
    private final SimpleDateFormat dateFmt = new SimpleDateFormat("dd MMM", Locale.getDefault());

    // Caché ligera en memoria para portadas 3:4 decodificadas (con validación por timestamp de archivo).
    private final LruCache<UUID, Bitmap> coverCache = new LruCache<UUID, Bitmap>(32);
    private final Map<UUID, Long> coverTimestamps = new HashMap<>();

    public LibraryView(Context context, LibraryListener listener) {
        super(context);
        this.listener = listener;
        this.density = context.getResources().getDisplayMetrics().density;
        setBackgroundColor(0xFF171717);

        this.rootContainer = new LinearLayout(context);
        rootContainer.setOrientation(LinearLayout.VERTICAL);
        rootContainer.setPadding(dp(24), dp(20), dp(24), dp(20));

        // Cabecera editorial limpia con acciones vectoriales (sin botón suelto ES/EN).
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleBox = new LinearLayout(context);
        titleBox.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(context);
        title.setText(R.string.library_title);
        title.setTextColor(0xFFF5EFE3);
        title.setTextSize(28f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleBox.addView(title);

        TextView subtitle = new TextView(context);
        subtitle.setText(R.string.library_subtitle);
        subtitle.setTextColor(0xFF9C968C);
        subtitle.setTextSize(13f);
        titleBox.addView(subtitle);

        header.addView(titleBox, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        // Botón primario: + Nueva libreta (ícono vectorial + etiqueta concisa).
        LinearLayout btnNew = VectorIcons.makeIconLabelChip(
                context, VectorIcons.Icon.PLUS, context.getString(R.string.library_new_notebook),
                ColorToken.ACCENT_TERRACOTTA, ColorToken.ACCENT_TERRACOTTA, 0xFFFAF7F2, density);
        btnNew.setOnClickListener(v -> showCreateDialog());
        actions.addView(btnNew);

        // Botón de ícono puro: Importar respaldo .lienzo.
        VectorIcons.IconView btnImport = VectorIcons.makeIconButton(
                context, VectorIcons.Icon.IMPORT, 0xFF252320, 0xFF3E3A35, 0xFFEAE4DA, 42, 13, density);
        btnImport.setContentDescription(context.getString(R.string.library_import_backup));
        btnImport.setOnClickListener(v -> listener.onImportBackup());
        actions.addView(btnImport, marginLeft(10));

        // Botón de tres puntos (⋯): Idioma ES/EN, Calibrador de pluma y Tour de atajos.
        VectorIcons.IconView btnMore = VectorIcons.makeIconButton(
                context, VectorIcons.Icon.MORE, 0xFF252320, 0xFF3E3A35, 0xFFEAE4DA, 42, 13, density);
        btnMore.setContentDescription(context.getString(R.string.hud_more));
        btnMore.setOnClickListener(this::showHeaderMenu);
        actions.addView(btnMore, marginLeft(8));

        header.addView(actions);
        rootContainer.addView(header);

        // Separador sutil entre cabecera y cuadrícula Panels.
        View divider = new View(context);
        divider.setBackgroundColor(0xFF2B2926);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1));
        divLp.topMargin = dp(16);
        divLp.bottomMargin = dp(20);
        rootContainer.addView(divider, divLp);

        this.emptyHint = new TextView(context);
        emptyHint.setText(R.string.library_empty_hint);
        emptyHint.setTextColor(0xFF9C968C);
        emptyHint.setTextSize(15f);
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setPadding(dp(24), dp(64), dp(24), dp(24));
        emptyHint.setVisibility(GONE);
        rootContainer.addView(emptyHint);

        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        this.shelfContainer = new LinearLayout(context);
        shelfContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(shelfContainer);
        rootContainer.addView(scroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        addView(rootContainer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    public void applySafeInsets(int left, int top, int right, int bottom) {
        rootContainer.setPadding(left + dp(24), top + dp(18), right + dp(24), bottom + dp(18));
    }

    public void setNotebooks(List<NotebookMeta> notebooks) {
        this.currentNotebooks = new ArrayList<>(notebooks);
        rebuildGrid();
    }

    /** Invalida la portada en caché de una libreta puntual (tras cambiar foto o portada dibujada). */
    public void invalidateCover(UUID notebookId) {
        if (notebookId != null) {
            coverCache.remove(notebookId);
            coverTimestamps.remove(notebookId);
        }
    }

    /** Libera la caché de miniaturas de portadas cuando el sistema pide memoria. */
    public void clearCoverCache() {
        coverCache.evictAll();
        coverTimestamps.clear();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw) {
            post(this::rebuildGrid);
        }
    }

    private void showHeaderMenu(View anchor) {
        PopupMenu pm = new PopupMenu(getContext(), anchor);
        pm.getMenu().add(0, 1, 0, R.string.library_pen_calibrator);
        pm.getMenu().add(0, 2, 1, R.string.menu_language_switch);
        pm.getMenu().add(0, 3, 2, R.string.menu_show_guide);
        pm.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == 1) {
                listener.onOpenPenSetup();
                return true;
            } else if (id == 2) {
                listener.onToggleLanguage();
                return true;
            } else if (id == 3) {
                listener.onOpenGuide();
                return true;
            }
            return false;
        });
        pm.show();
    }

    private void rebuildGrid() {
        shelfContainer.removeAllViews();
        if (currentNotebooks.isEmpty()) {
            emptyHint.setVisibility(VISIBLE);
            return;
        }
        emptyHint.setVisibility(GONE);

        int availDp = Math.round(Math.max(360, getWidth()) / density);
        int columns = availDp >= 1040 ? 5 : (availDp >= 760 ? 4 : (availDp >= 520 ? 3 : 2));

        Context ctx = getContext();
        int idx = 0;
        while (idx < currentNotebooks.size()) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < columns; c++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) lp.leftMargin = dp(18);
                if (idx < currentNotebooks.size()) {
                    row.addView(buildPanelsCard(currentNotebooks.get(idx)), lp);
                    idx++;
                } else {
                    row.addView(new View(ctx), lp);
                }
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(24);
            shelfContainer.addView(row, rowLp);
        }
    }

    private View buildPanelsCard(NotebookMeta meta) {
        Context ctx = getContext();
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setOnClickListener(v -> listener.onOpenNotebook(meta));
        card.setOnLongClickListener(v -> {
            showCardMenu(v, meta);
            return true;
        });

        Bitmap coverBmp = resolveCoverBitmap(meta);
        int pageCount = Math.max(1, meta.pageOrder.size());

        // Portada vertical pura 3:4 estilo Panels (sin caja pesada alrededor).
        PanelsCoverView coverView = new PanelsCoverView(ctx, meta, coverBmp, pageCount);
        card.addView(coverView, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Pie limpio debajo de la portada: título nítido + conteo/fecha discretos + botón ⋯.
        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(2), dp(9), 0, 0);

        LinearLayout metaCol = new LinearLayout(ctx);
        metaCol.setOrientation(LinearLayout.VERTICAL);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(meta.title.isEmpty() ? ctx.getString(R.string.default_notebook_title) : meta.title);
        tvTitle.setTextColor(0xFFF5EFE3);
        tvTitle.setTextSize(14.5f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        metaCol.addView(tvTitle);

        String countText = pageCount == 1 ? ctx.getString(R.string.library_page_single)
                : ctx.getString(R.string.library_pages_count, pageCount);
        TextView tvInfo = new TextView(ctx);
        tvInfo.setText(countText + " · " + dateFmt.format(new Date(meta.updatedAtMs)));
        tvInfo.setTextColor(0xFF8E887E);
        tvInfo.setTextSize(11.5f);
        tvInfo.setSingleLine(true);
        tvInfo.setEllipsize(TextUtils.TruncateAt.END);
        metaCol.addView(tvInfo);

        footer.addView(metaCol, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        VectorIcons.IconView moreBtn = new VectorIcons.IconView(ctx, VectorIcons.Icon.MORE, 0xFFB8B2A8);
        moreBtn.setContentDescription(ctx.getString(R.string.hud_more));
        int morePx = dp(32);
        moreBtn.setPadding(dp(4), dp(4), dp(4), dp(4));
        moreBtn.setOnClickListener(v -> showCardMenu(v, meta));
        footer.addView(moreBtn, new LinearLayout.LayoutParams(morePx, morePx));

        card.addView(footer);
        return card;
    }

    private Bitmap resolveCoverBitmap(NotebookMeta meta) {
        if (meta == null || meta.coverMode == null || meta.coverMode == Enums.CoverMode.NONE) {
            return null;
        }
        File f = listener.resolveCoverFile(meta.notebookId);
        if (f == null || !f.isFile()) {
            return null;
        }
        long lm = f.lastModified();
        Long cachedLm = coverTimestamps.get(meta.notebookId);
        Bitmap cached = coverCache.get(meta.notebookId);
        if (cached != null && !cached.isRecycled() && cachedLm != null && cachedLm == lm) {
            return cached;
        }
        Bitmap decoded = BitmapFactory.decodeFile(f.getAbsolutePath());
        if (decoded != null) {
            coverCache.put(meta.notebookId, decoded);
            coverTimestamps.put(meta.notebookId, lm);
        }
        return decoded;
    }

    private void showCardMenu(View anchor, NotebookMeta meta) {
        Context ctx = getContext();
        PopupMenu pm = new PopupMenu(ctx, anchor);
        pm.getMenu().add(0, 1, 0, R.string.action_set_cover_photo);
        if (meta.coverMode != null && meta.coverMode != Enums.CoverMode.NONE) {
            pm.getMenu().add(0, 2, 1, R.string.action_clear_cover);
        }
        pm.getMenu().add(0, 3, 2, R.string.action_rename);
        pm.getMenu().add(0, 4, 3, R.string.action_backup);
        pm.getMenu().add(0, 5, 4, R.string.action_delete);
        pm.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == 1) {
                listener.onPickCoverPhoto(meta);
                return true;
            } else if (id == 2) {
                invalidateCover(meta.notebookId);
                listener.onClearCover(meta);
                return true;
            } else if (id == 3) {
                showRenameDialog(meta);
                return true;
            } else if (id == 4) {
                listener.onExportBackup(meta);
                return true;
            } else if (id == 5) {
                showDeleteConfirm(meta);
                return true;
            }
            return false;
        });
        pm.show();
    }

    private void showCreateDialog() {
        Context ctx = getContext();
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(8));

        EditText input = new EditText(ctx);
        input.setHint(R.string.dialog_notebook_name_hint);
        input.setTextColor(0xFFF5EFE3);
        input.setHintTextColor(0xFF888278);
        input.setSingleLine(true);
        box.addView(input);

        // Selector de plantilla de hojas interiores.
        TextView lblTmpl = makeDialogSectionLabel(ctx, R.string.dialog_template_label);
        box.addView(lblTmpl);

        final Enums.TemplateType[] selTmpl = { Enums.TemplateType.KANJI_GRID };
        HorizontalScrollView tmplScroll = new HorizontalScrollView(ctx);
        tmplScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tmplRow = new LinearLayout(ctx);
        tmplRow.setOrientation(LinearLayout.HORIZONTAL);
        Enums.TemplateType[] tmpls = { Enums.TemplateType.KANJI_GRID, Enums.TemplateType.GRID,
                Enums.TemplateType.RULED, Enums.TemplateType.DOTS, Enums.TemplateType.BLANK };
        int[] labels = { R.string.template_kanji, R.string.template_grid, R.string.template_ruled,
                R.string.template_dots, R.string.template_blank };
        TextView[] chips = new TextView[tmpls.length];
        for (int i = 0; i < tmpls.length; i++) {
            final int idx = i;
            TextView ch = new TextView(ctx);
            ch.setText(labels[i]);
            ch.setTextSize(12.5f);
            ch.setPadding(dp(11), dp(7), dp(11), dp(7));
            styleChoice(ch, i == 0);
            chips[i] = ch;
            ch.setOnClickListener(v -> {
                selTmpl[0] = tmpls[idx];
                for (int k = 0; k < chips.length; k++) styleChoice(chips[k], k == idx);
            });
            tmplRow.addView(ch, marginLeft(i == 0 ? 0 : 6));
        }
        tmplScroll.addView(tmplRow);
        box.addView(tmplScroll);

        // Selector de estilo de portada (Hoja libre para dibujar / Foto / Carpeta limpia Panels).
        TextView lblCover = makeDialogSectionLabel(ctx, R.string.dialog_cover_label);
        box.addView(lblCover);

        final Enums.CoverMode[] selCover = { Enums.CoverMode.DRAWN };
        HorizontalScrollView coverScroll = new HorizontalScrollView(ctx);
        coverScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout coverRow = new LinearLayout(ctx);
        coverRow.setOrientation(LinearLayout.HORIZONTAL);
        Enums.CoverMode[] coverModes = { Enums.CoverMode.DRAWN, Enums.CoverMode.PHOTO, Enums.CoverMode.NONE };
        int[] coverLabels = { R.string.cover_option_drawn, R.string.cover_option_photo, R.string.cover_option_folder };
        TextView[] coverChips = new TextView[coverModes.length];
        for (int i = 0; i < coverModes.length; i++) {
            final int idx = i;
            TextView ch = new TextView(ctx);
            ch.setText(coverLabels[i]);
            ch.setTextSize(12.5f);
            ch.setPadding(dp(11), dp(7), dp(11), dp(7));
            styleChoice(ch, i == 0);
            coverChips[i] = ch;
            ch.setOnClickListener(v -> {
                selCover[0] = coverModes[idx];
                for (int k = 0; k < coverChips.length; k++) styleChoice(coverChips[k], k == idx);
            });
            coverRow.addView(ch, marginLeft(i == 0 ? 0 : 6));
        }
        coverScroll.addView(coverRow);
        box.addView(coverScroll);

        TextView hint = new TextView(ctx);
        hint.setText(R.string.dialog_cover_hint);
        hint.setTextColor(0xFF9C968C);
        hint.setTextSize(11.5f);
        hint.setPadding(0, dp(8), 0, 0);
        box.addView(hint);

        new AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.dialog_new_notebook_title)
                .setView(box)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_create, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = ctx.getString(R.string.default_notebook_title);
                    listener.onCreateNotebook(name, Enums.ThemeId.CHARCOAL_DARK, selTmpl[0], selCover[0]);
                })
                .show();
    }

    private TextView makeDialogSectionLabel(Context ctx, int resId) {
        TextView tv = new TextView(ctx);
        tv.setText(resId);
        tv.setTextColor(0xFFB8B2A8);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(14), 0, dp(6));
        return tv;
    }

    private void showRenameDialog(NotebookMeta meta) {
        Context ctx = getContext();
        EditText input = new EditText(ctx);
        input.setText(meta.title);
        input.setTextColor(0xFFF5EFE3);
        input.setSingleLine(true);
        FrameLayout wrap = new FrameLayout(ctx);
        wrap.setPadding(dp(20), dp(12), dp(20), dp(4));
        wrap.addView(input);

        new AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.dialog_rename_notebook_title)
                .setView(wrap)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (!name.isEmpty()) listener.onRenameNotebook(meta, name);
                })
                .show();
    }

    private void showDeleteConfirm(NotebookMeta meta) {
        Context ctx = getContext();
        new AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.dialog_delete_notebook_title)
                .setMessage(ctx.getString(R.string.dialog_delete_notebook_msg, meta.title))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete, (d, w) -> listener.onDeleteNotebook(meta))
                .show();
    }

    /**
     * Portada vertical 3:4 inspirada en Panels (iOS).
     * - Si existe foto o dibujo de portada (coverBitmap != null), lo presenta a sangre completa con
     *   esquinas redondeadas, leve brillo de lomo editorial y placa discreta de páginas.
     * - Si coverMode == NONE, dibuja una carpeta minimalista cálida limpia (sin OCR ni ruido visual).
     */
    private final class PanelsCoverView extends View {
        private final NotebookMeta meta;
        private final Bitmap coverBitmap;
        private final int pageCount;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint badgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clipPath = new Path();
        private final Path folderPath = new Path();
        private final Rect srcRect = new Rect();
        private final RectF dstRect = new RectF();
        private final RectF badgeRect = new RectF();

        PanelsCoverView(Context context, NotebookMeta meta, Bitmap coverBitmap, int pageCount) {
            super(context);
            this.meta = meta;
            this.coverBitmap = coverBitmap;
            this.pageCount = pageCount;

            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1.2f * density);

            badgeBgPaint.setStyle(Paint.Style.FILL);
            badgeBgPaint.setColor(0xCC161513);

            badgeTextPaint.setColor(0xFFF5EFE3);
            badgeTextPaint.setTextSize(11f * density);
            badgeTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
            badgeTextPaint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            // Proporción exacta vertical 3:4 estilo manga/portada Panels.
            int h = Math.round(w * (4f / 3f));
            setMeasuredDimension(w, Math.max(dp(120), h));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 2f || h <= 2f) return;
            float r = dp(14);

            dstRect.set(0f, 0f, w, h);
            clipPath.reset();
            clipPath.addRoundRect(dstRect, r, r, Path.Direction.CW);

            if (coverBitmap != null && !coverBitmap.isRecycled()) {
                canvas.save();
                canvas.clipPath(clipPath);
                srcRect.set(0, 0, coverBitmap.getWidth(), coverBitmap.getHeight());
                canvas.drawBitmap(coverBitmap, srcRect, dstRect, paint);

                // Sutil sombra editorial en el lomo izquierdo para sensación de volumen físico.
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x30000000);
                canvas.drawRect(0f, 0f, dp(5), h, paint);
                paint.setColor(0x22FFFFFF);
                canvas.drawRect(dp(5), 0f, dp(6), h, paint);
                canvas.restore();

                // Marco fino nítido de 1 dp alrededor de la portada.
                strokePaint.setColor(0x40FFFFFF);
                canvas.drawRoundRect(dp(1) * 0.5f, dp(1) * 0.5f, w - dp(1) * 0.5f, h - dp(1) * 0.5f, r, r, strokePaint);
            } else {
                drawPanelsMinimalFolder(canvas, w, h, r);
            }

            // Placa discreta con conteo de hojas en esquina superior derecha (estética Panels).
            drawPageBadge(canvas, w);
        }

        /** Dibuja una carpeta minimalista limpia estilo Panels (sin portada ni OCR). */
        private void drawPanelsMinimalFolder(Canvas canvas, float w, float h, float r) {
            Enums.ThemeId theme = meta.coverTheme != null ? meta.coverTheme : Enums.ThemeId.CHARCOAL_DARK;
            boolean dark = theme.isDark();

            int backTone = dark ? 0xFF211F1C : 0xFFE6DFD2;
            int tabTone = dark ? 0xFF2C2925 : 0xFFD9D0C1;
            int frontTone = dark ? 0xFF282521 : 0xFFF2ECE0;
            int borderTone = dark ? 0xFF3E3A34 : 0xFFC5BBAE;
            int glyphTone = dark ? 0x55E9E3D8 : 0x443B3732;

            // Fondo base de la tarjeta.
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(backTone);
            canvas.drawRoundRect(0f, 0f, w, h, r, r, paint);

            // Silueta elegante de carpeta limpia centrada (pestaña superior + solapa frontal).
            float padX = w * 0.14f;
            float fLeft = padX;
            float fRight = w - padX;
            float fTop = h * 0.25f;
            float fBottom = h * 0.77f;
            float fW = fRight - fLeft;
            float tabW = fW * 0.42f;
            float tabH = (fBottom - fTop) * 0.14f;
            float fr = dp(10);

            // Cuerpo trasero con pestaña de carpeta.
            folderPath.reset();
            folderPath.moveTo(fLeft, fTop + fr);
            folderPath.quadTo(fLeft, fTop, fLeft + fr, fTop);
            folderPath.lineTo(fLeft + tabW - fr * 0.4f, fTop);
            folderPath.lineTo(fLeft + tabW + fr * 0.6f, fTop + tabH);
            folderPath.lineTo(fRight - fr, fTop + tabH);
            folderPath.quadTo(fRight, fTop + tabH, fRight, fTop + tabH + fr);
            folderPath.lineTo(fRight, fBottom - fr);
            folderPath.quadTo(fRight, fBottom, fRight - fr, fBottom);
            folderPath.lineTo(fLeft + fr, fBottom);
            folderPath.quadTo(fLeft, fBottom, fLeft, fBottom - fr);
            folderPath.close();

            paint.setColor(tabTone);
            canvas.drawPath(folderPath, paint);

            // Solapa frontal elevada de la carpeta.
            float flapTop = fTop + tabH + dp(7);
            paint.setColor(frontTone);
            canvas.drawRoundRect(fLeft, flapTop, fRight, fBottom, fr, fr, paint);

            // Detalle sutil de acento terracota (marcador editorial) en la esquina de la solapa.
            paint.setColor(ColorToken.ACCENT_TERRACOTTA);
            canvas.drawRoundRect(fLeft + dp(14), flapTop + dp(14),
                    fLeft + dp(14) + Math.min(dp(26), fW * 0.22f), flapTop + dp(18), dp(2), dp(2), paint);

            // Dos líneas minimalistas silenciosas simulando pliegues de folio (sin texto ni OCR).
            strokePaint.setColor(glyphTone);
            strokePaint.setStrokeWidth(1.4f * density);
            float lineY1 = fBottom - dp(24);
            float lineY2 = fBottom - dp(15);
            canvas.drawLine(fLeft + dp(14), lineY1, fRight - dp(18), lineY1, strokePaint);
            canvas.drawLine(fLeft + dp(14), lineY2, fLeft + fW * 0.62f, lineY2, strokePaint);

            // Contorno nítido de la solapa y del borde exterior de la portada.
            strokePaint.setColor(borderTone);
            strokePaint.setStrokeWidth(1.2f * density);
            canvas.drawRoundRect(fLeft, flapTop, fRight, fBottom, fr, fr, strokePaint);
            canvas.drawRoundRect(dp(1) * 0.5f, dp(1) * 0.5f, w - dp(1) * 0.5f, h - dp(1) * 0.5f, r, r, strokePaint);
        }

        private void drawPageBadge(Canvas canvas, float w) {
            String txt = String.valueOf(pageCount);
            float bw = Math.max(dp(24), badgeTextPaint.measureText(txt) + dp(12));
            float bh = dp(20);
            float right = w - dp(9);
            float top = dp(9);
            badgeRect.set(right - bw, top, right, top + bh);
            canvas.drawRoundRect(badgeRect, bh * 0.5f, bh * 0.5f, badgeBgPaint);
            Paint.FontMetrics fm = badgeTextPaint.getFontMetrics();
            float baseY = badgeRect.centerY() - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(txt, badgeRect.centerX(), baseY, badgeTextPaint);
        }
    }

    private void styleChoice(TextView tv, boolean sel) {
        tv.setTextColor(sel ? 0xFFF5EFE3 : 0xFFA8A298);
        tv.setBackground(makeRounded(sel ? 0xFF362521 : 0xFF262422,
                sel ? ColorToken.ACCENT_TERRACOTTA : 0xFF3D3934, 10));
    }

    private LinearLayout.LayoutParams marginLeft(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftDp);
        return lp;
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
