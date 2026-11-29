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
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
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
 * Pantalla principal de Biblioteca estilo Panels (v1.2.1).
 *
 * - En tablet horizontal (>= 680 dp): panel lateral izquierdo estilo Panels (buscador, filtros
 *   Todas / Recientes y acciones con íconos) + estantería derecha de portadas apiladas 3:4.
 * - En vertical / compacto (< 680 dp): cabecera minimalista con íconos compactos de tamaño fijo
 *   y cuadrícula limpia de portadas 3:4.
 * - Las libretas con múltiples hojas muestran el efecto icónico de hojas apiladas asomándose detrás
 *   de la portada principal, igual que en Panels (iOS).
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
        File resolveCoverFile(UUID notebookId, boolean usePagePreview);
    }

    private final LibraryListener listener;
    private final float density;

    private final LinearLayout splitRoot;
    private final LinearLayout sidebar;
    private final View sidebarDivider;
    private final LinearLayout mainPane;
    private final LinearLayout compactActions;
    private final TextView mainHeading;
    private final TextView mainSubheading;
    private final LinearLayout shelfContainer;
    private final TextView emptyHint;

    private final LinearLayout navAllRow;
    private final LinearLayout navRecentRow;

    private List<NotebookMeta> currentNotebooks = new ArrayList<>();
    private boolean filterRecentOnly = false;
    private String searchQuery = "";
    private int insetLeft, insetTop, insetRight, insetBottom;

    private final SimpleDateFormat dateFmt = new SimpleDateFormat("dd MMM", Locale.getDefault());
    private final LruCache<UUID, Bitmap> coverCache = new LruCache<>(32);
    private final Map<UUID, Long> coverTimestamps = new HashMap<>();

    public LibraryView(Context context, LibraryListener listener) {
        super(context);
        this.listener = listener;
        this.density = context.getResources().getDisplayMetrics().density;
        setBackgroundColor(0xFF141312);

        this.splitRoot = new LinearLayout(context);
        splitRoot.setOrientation(LinearLayout.HORIZONTAL);

        // ---- 1. Panel lateral izquierdo estilo Panels (visible en tablet horizontal) ----
        this.sidebar = new LinearLayout(context);
        sidebar.setOrientation(LinearLayout.VERTICAL);
        sidebar.setBackgroundColor(0xFF1C1A18);
        sidebar.setPadding(dp(16), dp(18), dp(16), dp(18));

        // Buscador superior estilo Panels.
        LinearLayout searchBox = new LinearLayout(context);
        searchBox.setOrientation(LinearLayout.HORIZONTAL);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setBackground(makeRounded(0xFF262320, 0xFF38342F, 11));
        searchBox.setPadding(dp(10), dp(7), dp(10), dp(7));

        VectorIcons.IconView searchIcon = new VectorIcons.IconView(context, VectorIcons.Icon.SEARCH, 0xFF9C968C);
        searchIcon.setPreferredSizePx(dp(16));
        searchBox.addView(searchIcon, new LinearLayout.LayoutParams(dp(16), dp(16)));

        EditText searchInput = new EditText(context);
        searchInput.setHint(R.string.library_search_hint);
        searchInput.setTextColor(0xFFF5EFE3);
        searchInput.setHintTextColor(0xFF8A847A);
        searchInput.setTextSize(13.5f);
        searchInput.setBackground(null);
        searchInput.setSingleLine(true);
        searchInput.setPadding(dp(8), 0, 0, 0);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                searchQuery = s != null ? s.toString().trim().toLowerCase(Locale.getDefault()) : "";
                rebuildGrid();
            }
        });
        searchBox.addView(searchInput, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        sidebar.addView(searchBox, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Sección: Libretas (Todas / Recientes).
        sidebar.addView(makeSidebarSectionHeader(context, R.string.library_section_libraries));

        this.navAllRow = makeSidebarItem(context, VectorIcons.Icon.LIBRARY,
                context.getString(R.string.library_filter_all), ColorToken.ACCENT_TERRACOTTA);
        navAllRow.setOnClickListener(v -> {
            filterRecentOnly = false;
            updateSidebarSelection();
            rebuildGrid();
        });
        sidebar.addView(navAllRow);

        this.navRecentRow = makeSidebarItem(context, VectorIcons.Icon.CLOCK,
                context.getString(R.string.library_filter_recent), 0xFFB8B2A8);
        navRecentRow.setOnClickListener(v -> {
            filterRecentOnly = true;
            updateSidebarSelection();
            rebuildGrid();
        });
        sidebar.addView(navRecentRow);

        // Sección: Acciones (Nueva libreta, Importar .lienzo, Calibrar pluma, Guía).
        sidebar.addView(makeSidebarSectionHeader(context, R.string.library_section_actions));

        LinearLayout actNew = makeSidebarItem(context, VectorIcons.Icon.PLUS,
                context.getString(R.string.library_new_notebook), ColorToken.ACCENT_TERRACOTTA);
        actNew.setOnClickListener(v -> showCreateDialog());
        sidebar.addView(actNew);

        LinearLayout actImport = makeSidebarItem(context, VectorIcons.Icon.IMPORT,
                context.getString(R.string.library_import_backup), 0xFFDCD6CC);
        actImport.setOnClickListener(v -> listener.onImportBackup());
        sidebar.addView(actImport);

        LinearLayout actPen = makeSidebarItem(context, VectorIcons.Icon.PEN,
                context.getString(R.string.library_pen_calibrator), 0xFFDCD6CC);
        actPen.setOnClickListener(v -> listener.onOpenPenSetup());
        sidebar.addView(actPen);

        LinearLayout actGuide = makeSidebarItem(context, VectorIcons.Icon.GUIDE,
                context.getString(R.string.menu_show_guide), 0xFFDCD6CC);
        actGuide.setOnClickListener(v -> listener.onOpenGuide());
        sidebar.addView(actGuide);

        // Espaciador flexible + botón discreto de Idioma al pie de la barra lateral.
        sidebar.addView(new View(context), new LinearLayout.LayoutParams(1, 0, 1f));

        TextView langFooter = new TextView(context);
        langFooter.setText(R.string.menu_language_switch);
        langFooter.setTextColor(0xFF9C968C);
        langFooter.setTextSize(12f);
        langFooter.setPadding(dp(10), dp(8), dp(10), dp(8));
        langFooter.setBackground(makeRounded(0xFF23201D, 0xFF332F2A, 10));
        langFooter.setOnClickListener(v -> listener.onToggleLanguage());
        sidebar.addView(langFooter, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        splitRoot.addView(sidebar, new LinearLayout.LayoutParams(dp(236), LayoutParams.MATCH_PARENT));

        this.sidebarDivider = new View(context);
        sidebarDivider.setBackgroundColor(0xFF2C2824);
        splitRoot.addView(sidebarDivider, new LinearLayout.LayoutParams(dp(1), LayoutParams.MATCH_PARENT));

        // ---- 2. Estantería principal derecha (o pantalla completa en vertical) ----
        this.mainPane = new LinearLayout(context);
        mainPane.setOrientation(LinearLayout.VERTICAL);
        mainPane.setPadding(dp(26), dp(20), dp(26), dp(16));

        // Cabecera limpia del área principal.
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleCol = new LinearLayout(context);
        titleCol.setOrientation(LinearLayout.VERTICAL);

        this.mainHeading = new TextView(context);
        mainHeading.setText(R.string.library_filter_all);
        mainHeading.setTextColor(0xFFF5EFE3);
        mainHeading.setTextSize(24f);
        mainHeading.setTypeface(Typeface.DEFAULT_BOLD);
        titleCol.addView(mainHeading);

        this.mainSubheading = new TextView(context);
        mainSubheading.setText(R.string.library_subtitle);
        mainSubheading.setTextColor(0xFF9C968C);
        mainSubheading.setTextSize(12.5f);
        titleCol.addView(mainSubheading);

        header.addView(titleCol, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        // Botón compacto "+ Nueva libreta" siempre a 1 toque.
        LinearLayout btnNewTop = VectorIcons.makeIconLabelChip(
                context, VectorIcons.Icon.PLUS, context.getString(R.string.library_new_notebook),
                ColorToken.ACCENT_TERRACOTTA, ColorToken.ACCENT_TERRACOTTA, 0xFFFAF7F2, density);
        btnNewTop.setOnClickListener(v -> showCreateDialog());
        header.addView(btnNewTop);

        // Botones compactos de tamaño fijo (40×40 dp) solo cuando el panel lateral está oculto (vertical).
        this.compactActions = new LinearLayout(context);
        compactActions.setOrientation(LinearLayout.HORIZONTAL);
        compactActions.setGravity(Gravity.CENTER_VERTICAL);

        VectorIcons.IconView btnImport = VectorIcons.makeIconButton(
                context, VectorIcons.Icon.IMPORT, 0xFF252320, 0xFF3E3A35, 0xFFEAE4DA, 40, 12, density);
        btnImport.setContentDescription(context.getString(R.string.library_import_backup));
        btnImport.setOnClickListener(v -> listener.onImportBackup());
        compactActions.addView(btnImport, fixedIconLp(40, 8));

        VectorIcons.IconView btnMore = VectorIcons.makeIconButton(
                context, VectorIcons.Icon.MORE, 0xFF252320, 0xFF3E3A35, 0xFFEAE4DA, 40, 12, density);
        btnMore.setContentDescription(context.getString(R.string.hud_more));
        btnMore.setOnClickListener(this::showHeaderMenu);
        compactActions.addView(btnMore, fixedIconLp(40, 8));

        header.addView(compactActions);
        mainPane.addView(header, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        View topDivider = new View(context);
        topDivider.setBackgroundColor(0xFF262320);
        LinearLayout.LayoutParams tdLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(1));
        tdLp.topMargin = dp(14);
        tdLp.bottomMargin = dp(18);
        mainPane.addView(topDivider, tdLp);

        this.emptyHint = new TextView(context);
        emptyHint.setText(R.string.library_empty_hint);
        emptyHint.setTextColor(0xFF9C968C);
        emptyHint.setTextSize(15f);
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setPadding(dp(24), dp(64), dp(24), dp(24));
        emptyHint.setVisibility(GONE);
        mainPane.addView(emptyHint);

        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        this.shelfContainer = new LinearLayout(context);
        shelfContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(shelfContainer);
        mainPane.addView(scroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f));

        splitRoot.addView(mainPane, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f));
        addView(splitRoot, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        updateSidebarSelection();
    }

    public void applySafeInsets(int left, int top, int right, int bottom) {
        this.insetLeft = left;
        this.insetTop = top;
        this.insetRight = right;
        this.insetBottom = bottom;
        applyResponsivePaddings();
    }

    private void applyResponsivePaddings() {
        boolean showSidebar = sidebar.getVisibility() == VISIBLE;
        sidebar.setPadding(insetLeft + dp(16), insetTop + dp(18), dp(16), insetBottom + dp(18));
        mainPane.setPadding(showSidebar ? dp(26) : (insetLeft + dp(22)),
                insetTop + dp(18), insetRight + dp(24), insetBottom + dp(16));
    }

    public void setNotebooks(List<NotebookMeta> notebooks) {
        this.currentNotebooks = new ArrayList<>(notebooks);
        rebuildGrid();
    }

    public void invalidateCover(UUID notebookId) {
        if (notebookId != null) {
            coverCache.remove(notebookId);
            coverTimestamps.remove(notebookId);
        }
    }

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

    private void updateSidebarSelection() {
        navAllRow.setBackground(filterRecentOnly ? null : makeRounded(0xFF2B2723, 0xFF3E3832, 10));
        navRecentRow.setBackground(filterRecentOnly ? makeRounded(0xFF2B2723, 0xFF3E3832, 10) : null);
        mainHeading.setText(filterRecentOnly ? R.string.library_filter_recent : R.string.library_filter_all);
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
        int totalW = getWidth() > 0 ? getWidth() : getResources().getDisplayMetrics().widthPixels;
        int totalDp = Math.round(totalW / density);
        boolean showSidebar = totalDp >= 680;
        sidebar.setVisibility(showSidebar ? VISIBLE : GONE);
        sidebarDivider.setVisibility(showSidebar ? VISIBLE : GONE);
        compactActions.setVisibility(showSidebar ? GONE : VISIBLE);
        applyResponsivePaddings();

        List<NotebookMeta> visible = new ArrayList<>();
        for (NotebookMeta m : currentNotebooks) {
            if (!searchQuery.isEmpty()) {
                String t = m.title != null ? m.title.toLowerCase(Locale.getDefault()) : "";
                if (!t.contains(searchQuery)) continue;
            }
            visible.add(m);
            if (filterRecentOnly && visible.size() >= 8) break;
        }

        shelfContainer.removeAllViews();
        if (visible.isEmpty()) {
            emptyHint.setVisibility(VISIBLE);
            return;
        }
        emptyHint.setVisibility(GONE);

        int shelfDp = showSidebar ? (totalDp - 240) : totalDp;
        int columns = shelfDp >= 920 ? 4 : (shelfDp >= 600 ? 3 : 2);

        Context ctx = getContext();
        int idx = 0;
        while (idx < visible.size()) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < columns; c++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
                if (c > 0) lp.leftMargin = dp(22);
                if (idx < visible.size()) {
                    row.addView(buildPanelsCard(visible.get(idx)), lp);
                    idx++;
                } else {
                    row.addView(new View(ctx), lp);
                }
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(26);
            shelfContainer.addView(row, rowLp);
        }
    }

    private View buildPanelsCard(NotebookMeta meta) {
        Context ctx = getContext();
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setOnClickListener(v -> listener.onOpenNotebook(meta));
        card.setOnLongClickListener(v -> {
            showCardMenu(v, meta);
            return true;
        });

        Bitmap coverBmp = resolveCoverBitmap(meta);
        int pageCount = Math.max(1, meta.pageOrder.size());

        // Portada vertical 3:4 estilo Panels con efecto de pila cuando hay > 1 hoja.
        PanelsCoverView coverView = new PanelsCoverView(ctx, meta, coverBmp, pageCount);
        card.addView(coverView, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Pie limpio debajo de la portada: título bold + subtítulo gris + botón ⋯ de tamaño fijo.
        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(4), dp(9), 0, 0);

        LinearLayout metaCol = new LinearLayout(ctx);
        metaCol.setOrientation(LinearLayout.VERTICAL);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(meta.title.isEmpty() ? ctx.getString(R.string.default_notebook_title) : meta.title);
        tvTitle.setTextColor(0xFFF5EFE3);
        tvTitle.setTextSize(15f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        metaCol.addView(tvTitle);

        String countText = pageCount == 1 ? ctx.getString(R.string.library_page_single)
                : ctx.getString(R.string.library_pages_count, pageCount);
        TextView tvInfo = new TextView(ctx);
        tvInfo.setText(countText + " · " + dateFmt.format(new Date(meta.updatedAtMs)));
        tvInfo.setTextColor(0xFF8E887E);
        tvInfo.setTextSize(12f);
        tvInfo.setSingleLine(true);
        tvInfo.setEllipsize(TextUtils.TruncateAt.END);
        metaCol.addView(tvInfo);

        footer.addView(metaCol, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        VectorIcons.IconView moreBtn = new VectorIcons.IconView(ctx, VectorIcons.Icon.MORE, 0xFFB8B2A8);
        moreBtn.setPreferredSizePx(dp(30));
        moreBtn.setContentDescription(ctx.getString(R.string.hud_more));
        moreBtn.setPadding(dp(4), dp(4), dp(4), dp(4));
        moreBtn.setOnClickListener(v -> showCardMenu(v, meta));
        footer.addView(moreBtn, new LinearLayout.LayoutParams(dp(30), dp(30)));

        card.addView(footer);
        return card;
    }

    private Bitmap resolveCoverBitmap(NotebookMeta meta) {
        if (meta == null) {
            return null;
        }
        boolean usePagePreview = meta.coverMode == null || meta.coverMode == Enums.CoverMode.NONE;
        File f = listener.resolveCoverFile(meta.notebookId, usePagePreview);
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

        box.addView(makeDialogSectionLabel(ctx, R.string.dialog_template_label));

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
            tmplRow.addView(ch, wrapMarginLeft(i == 0 ? 0 : 6));
        }
        tmplScroll.addView(tmplRow);
        box.addView(tmplScroll);

        box.addView(makeDialogSectionLabel(ctx, R.string.dialog_cover_label));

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
            coverRow.addView(ch, wrapMarginLeft(i == 0 ? 0 : 6));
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
     * Portada vertical 3:4 fiel a Panels (iOS):
     * - Si la libreta tiene > 1 página, dibuja 2 hojas traseras sutilmente desplazadas/apiladas
     *   asomándose detrás de la portada frontal (como las colecciones de cómics/manga en Panels).
     * - Soporta foto completa, dibujo de portada o carpeta minimalista limpia sin OCR.
     */
    private final class PanelsCoverView extends View {
        private final NotebookMeta meta;
        private final Bitmap coverBitmap;
        private final int pageCount;

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clipPath = new Path();
        private final Path folderPath = new Path();
        private final Rect srcRect = new Rect();
        private final RectF frontRect = new RectF();
        private final RectF backRect = new RectF();

        PanelsCoverView(Context context, NotebookMeta meta, Bitmap coverBitmap, int pageCount) {
            super(context);
            this.meta = meta;
            this.coverBitmap = coverBitmap;
            this.pageCount = pageCount;
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1.2f * density);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = Math.round(w * (4f / 3f));
            setMeasuredDimension(w, Math.max(dp(136), h));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 8f || h <= 8f) return;

            float r = dp(10);
            float stackPadX = pageCount > 1 ? dp(6) : dp(2);
            float stackPadTop = pageCount > 1 ? dp(6) : dp(2);

            // Efecto de colección apilada estilo Panels (2 hojas traseras sutiles cuando hay 2+ páginas).
            if (pageCount > 1) {
                // Hoja trasera 2 (más alejada, ligeramente inclinada a la izquierda).
                backRect.set(dp(2), dp(1), w - dp(10), h - dp(8));
                canvas.save();
                canvas.rotate(-2.0f, w * 0.5f, h * 0.5f);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFF282522);
                canvas.drawRoundRect(backRect, r, r, paint);
                strokePaint.setColor(0xFF423D37);
                canvas.drawRoundRect(backRect, r, r, strokePaint);
                canvas.restore();

                // Hoja trasera 1 (inclinada ligeramente a la derecha).
                backRect.set(dp(10), dp(1), w - dp(2), h - dp(8));
                canvas.save();
                canvas.rotate(1.9f, w * 0.5f, h * 0.5f);
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xFF332F2B);
                canvas.drawRoundRect(backRect, r, r, paint);
                strokePaint.setColor(0xFF4F4942);
                canvas.drawRoundRect(backRect, r, r, strokePaint);
                canvas.restore();
            }

            // Portada frontal principal 3:4.
            frontRect.set(stackPadX, stackPadTop, w - stackPadX, h - dp(2));
            clipPath.reset();
            clipPath.addRoundRect(frontRect, r, r, Path.Direction.CW);

            if (coverBitmap != null && !coverBitmap.isRecycled()) {
                canvas.save();
                canvas.clipPath(clipPath);
                srcRect.set(0, 0, coverBitmap.getWidth(), coverBitmap.getHeight());
                canvas.drawBitmap(coverBitmap, srcRect, frontRect, paint);

                // Sutil pliegue de lomo izquierdo para realismo de tomo físico.
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0x2E000000);
                canvas.drawRect(frontRect.left, frontRect.top, frontRect.left + dp(4), frontRect.bottom, paint);
                paint.setColor(0x20FFFFFF);
                canvas.drawRect(frontRect.left + dp(4), frontRect.top, frontRect.left + dp(5), frontRect.bottom, paint);
                canvas.restore();

                strokePaint.setColor(0x38FFFFFF);
                canvas.drawRoundRect(frontRect, r, r, strokePaint);
            } else {
                drawPanelsMinimalFolder(canvas, frontRect, r);
            }
        }

        private void drawPanelsMinimalFolder(Canvas canvas, RectF box, float r) {
            Enums.ThemeId theme = meta.coverTheme != null ? meta.coverTheme : Enums.ThemeId.CHARCOAL_DARK;
            boolean dark = theme.isDark();

            int backTone = dark ? 0xFF211F1C : 0xFFE6DFD2;
            int tabTone = dark ? 0xFF2E2A26 : 0xFFD9D0C1;
            int frontTone = dark ? 0xFF282521 : 0xFFF2ECE0;
            int borderTone = dark ? 0xFF423D37 : 0xFFC5BBAE;
            int glyphTone = dark ? 0x48E9E3D8 : 0x443B3732;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(backTone);
            canvas.drawRoundRect(box, r, r, paint);

            float fw = box.width();
            float fh = box.height();
            float fLeft = box.left + fw * 0.14f;
            float fRight = box.right - fw * 0.14f;
            float fTop = box.top + fh * 0.25f;
            float fBottom = box.bottom - fh * 0.23f;
            float tabW = (fRight - fLeft) * 0.42f;
            float tabH = (fBottom - fTop) * 0.14f;
            float fr = dp(9);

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

            float flapTop = fTop + tabH + dp(6);
            paint.setColor(frontTone);
            canvas.drawRoundRect(fLeft, flapTop, fRight, fBottom, fr, fr, paint);

            paint.setColor(ColorToken.ACCENT_TERRACOTTA);
            canvas.drawRoundRect(fLeft + dp(12), flapTop + dp(12),
                    fLeft + dp(12) + Math.min(dp(24), (fRight - fLeft) * 0.24f), flapTop + dp(16), dp(2), dp(2), paint);

            strokePaint.setColor(glyphTone);
            strokePaint.setStrokeWidth(1.3f * density);
            canvas.drawLine(fLeft + dp(12), fBottom - dp(22), fRight - dp(16), fBottom - dp(22), strokePaint);
            canvas.drawLine(fLeft + dp(12), fBottom - dp(14), fLeft + (fRight - fLeft) * 0.60f, fBottom - dp(14), strokePaint);

            strokePaint.setColor(borderTone);
            strokePaint.setStrokeWidth(1.2f * density);
            canvas.drawRoundRect(fLeft, flapTop, fRight, fBottom, fr, fr, strokePaint);
            canvas.drawRoundRect(box, r, r, strokePaint);
        }
    }

    private TextView makeSidebarSectionHeader(Context ctx, int resId) {
        TextView tv = new TextView(ctx);
        tv.setText(resId);
        tv.setTextColor(0xFF8A847A);
        tv.setTextSize(11.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(8), dp(18), dp(8), dp(6));
        return tv;
    }

    private LinearLayout makeSidebarItem(Context ctx, VectorIcons.Icon icon, String label, int iconColor) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(10), dp(10), dp(10));

        VectorIcons.IconView iv = new VectorIcons.IconView(ctx, icon, iconColor);
        iv.setPreferredSizePx(dp(18));
        row.addView(iv, new LinearLayout.LayoutParams(dp(18), dp(18)));

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(0xFFF2ECE2);
        tv.setTextSize(14f);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = dp(10);
        row.addView(tv, tlp);

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(2);
        row.setLayoutParams(rlp);
        return row;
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

    private void styleChoice(TextView tv, boolean sel) {
        tv.setTextColor(sel ? 0xFFF5EFE3 : 0xFFA8A298);
        tv.setBackground(makeRounded(sel ? 0xFF362521 : 0xFF262422,
                sel ? ColorToken.ACCENT_TERRACOTTA : 0xFF3D3934, 10));
    }

    private LinearLayout.LayoutParams fixedIconLp(int sizeDp, int marginLeftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp));
        lp.leftMargin = dp(marginLeftDp);
        return lp;
    }

    private LinearLayout.LayoutParams wrapMarginLeft(int leftDp) {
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
