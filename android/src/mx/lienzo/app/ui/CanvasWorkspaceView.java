package mx.lienzo.app.ui;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import mx.lienzo.app.R;
import mx.lienzo.app.export.CanvasExporter;
import mx.lienzo.app.input.HardwareProfile;
import mx.lienzo.app.input.StylusBridge;
import mx.lienzo.app.input.VoiceDictationController;
import mx.lienzo.app.render.InfiniteCanvasView;
import mx.lienzo.core.model.ColorToken;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.NotebookMeta;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.TextBox;

import java.util.List;

/**
 * Espacio de trabajo principal del lienzo (Contexto 2 — v1.0.1).
 *
 * Mejoras empíricas implementadas:
 * - M2: Botones de la barra superior en superficies opacas de alto contraste y acento rojo terracota
 *   para que Hoja, Solo lápiz y controles nunca se pierdan en modo oscuro.
 * - M3: Píldora flotante anclable únicamente en las 4 esquinas O incrustada directamente en la
 *   barra superior (TOP_DOCKED), con zonas guía visuales al arrastrar y apertura del menú SAO
 *   siguiendo la posición reciente de la pluma.
 */
public final class CanvasWorkspaceView extends FrameLayout {

    public interface HostActions {
        void onBackToLibrary();
        void onSelectPage(int pageIndex);
        void onAddPage();
        void onDeletePage(int pageIndex);
        void onSavePageNow();
        void onRequestExport(CanvasExporter.Options options);
        void onRequestBackupNotebook();
        void onThemeChanged(Enums.ThemeId theme);
        void onRequestMicrophonePermission();
        void onToggleLanguage();
        void onOpenGuide();
        void onSaveDrawnCoverNow();
    }

    // Colores opacos de alto contraste para la barra superior (M2).
    private static final int HUD_CHIP_BG = 0xFA2F2B28;
    private static final int HUD_CHIP_BORDER = 0xFF786E65;
    private static final int HUD_PAPER_BG = 0xFA7A2F22;
    private static final int HUD_PAPER_BORDER = 0xFFE06B50;
    private static final int HUD_LOCK_ON_BG = 0xFAC84B35;
    private static final int HUD_LOCK_ON_BORDER = 0xFFF28C74;
    private static final int HUD_LOCK_OFF_BG = 0xFA3D3833;
    private static final int HUD_LOCK_OFF_BORDER = 0xFF8D8277;

    private final HardwareProfile profile;
    private final StylusBridge stylusBridge;
    private final HostActions host;
    private final float density;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());

    private final InfiniteCanvasView canvasView;
    private final LinearLayout topBar;
    private final VectorIcons.IconView btnUndo;
    private final VectorIcons.IconView btnRedo;
    private final TextView btnPages;
    private final VectorIcons.IconView btnPaper;
    private final VectorIcons.IconView btnEyedropper;
    private final VectorIcons.IconView btnSmartShapes;
    private final VectorIcons.IconView btnVoice;
    private final VectorIcons.IconView btnFingerLock;
    private final TextView btnZoom;
    private final TextView toastPill;
    private final LinearLayout pageRailContainer;
    private final LinearLayout pageRailList;
    private final HorizontalScrollView lassoBar;
    private final LinearLayout eyedropperBar;
    private final TextView btnLassoMirror;
    private boolean dismissingSaoTouch;
    private boolean dismissingOverlayTouch;
    private final TextView btnLassoEditText;
    private final LinearLayout voicePanel;
    private final EditText voiceEditText;
    private final TextView voiceStatusLabel;
    private final TextView btnVoiceMicToggle;
    private final TextView btnVoiceFontSize;
    private final TextView btnVoiceConfirm;
    private final TextView btnVoiceDeleteBox;
    private final VoiceDictationController voiceController;
    private final HudPillView floatingPill;
    private final HudPillView dockedPill;
    private final DropZonesOverlay dropZonesOverlay;

    private TextBox editingTextBox = null;
    private float composerFontSizePt = 16.0f;
    private String voiceBasePrefix = "";
    private boolean voiceUsedInSession = false;

    private NotebookMeta notebook;
    private int currentPageIndex = 0;
    private boolean pageRailVisible = false;
    private int insetLeft, insetTop, insetRight, insetBottom;

    private final Runnable hideToastRunnable;

    public CanvasWorkspaceView(Context context, HardwareProfile profile,
                               StylusBridge stylusBridge, HostActions host) {
        super(context);
        this.profile = profile;
        this.stylusBridge = stylusBridge;
        this.host = host;
        this.density = context.getResources().getDisplayMetrics().density;

        // 1. Lienzo infinito ocupando toda la ventana edge-to-edge.
        this.canvasView = new InfiniteCanvasView(context, profile, stylusBridge, new InfiniteCanvasView.CanvasListener() {
            @Override
            public void onHudStateChanged() {
                refreshHud();
            }

            @Override
            public void onRequestAutosave() {
                host.onSavePageNow();
            }

            @Override
            public void onToolSwitchedFeedback(Enums.ToolType newTool) {
                int resId;
                if (newTool == Enums.ToolType.PEN) {
                    resId = R.string.tool_pen;
                } else if (newTool == Enums.ToolType.PENCIL) {
                    resId = R.string.tool_pencil;
                } else if (newTool == Enums.ToolType.HIGHLIGHTER) {
                    resId = R.string.tool_highlighter;
                } else if (newTool == Enums.ToolType.LASSO) {
                    resId = R.string.tool_lasso;
                } else if (newTool == Enums.ToolType.PRECISION_ERASER) {
                    resId = R.string.tool_precision_eraser;
                } else {
                    resId = R.string.tool_stroke_eraser;
                }
                showSubtleToast(getContext().getString(R.string.sao_switched_to, getContext().getString(resId)));
            }

            @Override
            public void onThemeSyncNeeded(Enums.ThemeId theme) {
                host.onThemeChanged(theme);
            }

            @Override
            public void onFeedbackMessage(int stringResId) {
                showSubtleToast(getContext().getString(stringResId));
            }

            @Override
            public void onLassoSelectionChanged(boolean hasSelection, boolean singleTextBoxSelected) {
                lassoBar.setVisibility(hasSelection ? VISIBLE : GONE);
                btnLassoMirror.setVisibility(hasSelection && canvasView.hasSelectedDrawing() ? VISIBLE : GONE);
                btnLassoEditText.setVisibility(singleTextBoxSelected ? VISIBLE : GONE);
            }

            @Override
            public void onRequestCustomColorPicker() {
                openCustomColorPicker();
            }

            @Override
            public void onEyedropperStateChanged(boolean active) {
                eyedropperBar.setVisibility(active ? VISIBLE : GONE);
                refreshHud();
            }
        });
        addView(canvasView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // 2. Superposición guía de anclaje (solo visible mientras el usuario arrastra la píldora).
        this.dropZonesOverlay = new DropZonesOverlay(context);
        dropZonesOverlay.setVisibility(GONE);
        addView(dropZonesOverlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // 3. Barra superior compacta de alto contraste opaco (M2).
        this.topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(12), dp(8), dp(12), dp(8));

        LinearLayout leftGroup = new LinearLayout(context);
        leftGroup.setOrientation(LinearLayout.HORIZONTAL);
        leftGroup.setGravity(Gravity.CENTER_VERTICAL);

        VectorIcons.IconView btnBack = VectorIcons.makeIconButton(context, VectorIcons.Icon.BACK,
                HUD_CHIP_BG, HUD_CHIP_BORDER, 0xFFFFFBF6, 40, 14, density);
        btnBack.setContentDescription(context.getString(R.string.hud_back));
        btnBack.setOnClickListener(v -> host.onBackToLibrary());
        leftGroup.addView(btnBack);

        this.btnUndo = VectorIcons.makeIconButton(context, VectorIcons.Icon.UNDO,
                HUD_CHIP_BG, HUD_CHIP_BORDER, 0xFFFFFBF6, 40, 14, density);
        btnUndo.setContentDescription(context.getString(R.string.hud_undo));
        btnUndo.setOnClickListener(v -> canvasView.undo());
        leftGroup.addView(btnUndo, iconChipMargins(8));

        this.btnRedo = VectorIcons.makeIconButton(context, VectorIcons.Icon.REDO,
                HUD_CHIP_BG, HUD_CHIP_BORDER, 0xFFFFFBF6, 40, 14, density);
        btnRedo.setContentDescription(context.getString(R.string.hud_redo));
        btnRedo.setOnClickListener(v -> canvasView.redo());
        leftGroup.addView(btnRedo, iconChipMargins(6));

        this.btnPages = makeHudChip("1 / 1");
        btnPages.setOnClickListener(v -> togglePageRail());
        leftGroup.addView(btnPages, chipMargins(10));

        // Píldora incrustable en la barra superior (visible solo cuando anchor == PILL_TOP_DOCKED).
        this.dockedPill = new HudPillView(context, true);
        LinearLayout.LayoutParams dockedLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        dockedLp.leftMargin = dp(8);
        dockedLp.rightMargin = dp(8);

        LinearLayout rightGroup = new LinearLayout(context);
        rightGroup.setOrientation(LinearLayout.HORIZONTAL);
        rightGroup.setGravity(Gravity.CENTER_VERTICAL);

        this.btnPaper = VectorIcons.makeIconButton(context, VectorIcons.Icon.PAPER,
                HUD_PAPER_BG, HUD_PAPER_BORDER, 0xFFFFFBF6, 40, 14, density);
        btnPaper.setContentDescription(context.getString(R.string.hud_template));
        btnPaper.setOnClickListener(v -> showPaperThemeDialog());
        rightGroup.addView(btnPaper);

        // Gotero en la barra superior justo al lado de opciones de hojas.
        this.btnEyedropper = VectorIcons.makeIconButton(context, VectorIcons.Icon.EYEDROPPER,
                HUD_CHIP_BG, HUD_CHIP_BORDER, 0xFFFFFBF6, 40, 14, density);
        btnEyedropper.setContentDescription(context.getString(R.string.color_eyedropper));
        btnEyedropper.setOnClickListener(v -> {
            if (canvasView.isEyedropperActive()) {
                canvasView.cancelEyedropperMode();
            } else {
                canvasView.startEyedropperMode();
            }
        });
        rightGroup.addView(btnEyedropper, iconChipMargins(6));

        this.btnSmartShapes = VectorIcons.makeIconButton(context, VectorIcons.Icon.SHAPES,
                HUD_CHIP_BG, HUD_CHIP_BORDER, 0xFFD5CFC6, 40, 14, density);
        btnSmartShapes.setContentDescription(context.getString(R.string.hud_shapes_off));
        btnSmartShapes.setOnClickListener(v -> {
            boolean next = !canvasView.isSmartShapesEnabled();
            canvasView.setSmartShapesEnabled(next);
            showSubtleToast(getContext().getString(next ? R.string.hud_shapes_on : R.string.hud_shapes_off));
        });
        rightGroup.addView(btnSmartShapes, iconChipMargins(6));

        this.btnVoice = VectorIcons.makeIconButton(context, VectorIcons.Icon.MIC,
                HUD_CHIP_BG, HUD_CHIP_BORDER, 0xFFFFFBF6, 40, 14, density);
        btnVoice.setContentDescription(context.getString(R.string.hud_voice_text));
        btnVoice.setOnClickListener(v -> openVoiceComposer(null));
        rightGroup.addView(btnVoice, iconChipMargins(6));

        this.btnFingerLock = VectorIcons.makeIconButton(context, VectorIcons.Icon.STYLUS_LOCK,
                HUD_LOCK_ON_BG, HUD_LOCK_ON_BORDER, 0xFFFFFBF6, 40, 14, density);
        btnFingerLock.setContentDescription(context.getString(R.string.hud_finger_lock_on));
        btnFingerLock.setOnClickListener(v -> {
            boolean next = !canvasView.isFingerLockEnabled();
            canvasView.setFingerLockEnabled(next);
            showSubtleToast(getContext().getString(next ? R.string.hud_finger_lock_on : R.string.hud_finger_lock_off));
        });
        rightGroup.addView(btnFingerLock, iconChipMargins(6));

        this.btnZoom = makeHudChip("100%");
        btnZoom.setOnClickListener(v -> {
            double z = canvasView.getCamera().getZoom();
            if (Math.abs(z - 1.0) > 0.08) {
                canvasView.resetViewHome();
            } else {
                canvasView.fitAllNotesOrReset();
            }
        });
        rightGroup.addView(btnZoom, chipMargins(8));

        VectorIcons.IconView btnMore = VectorIcons.makeIconButton(context, VectorIcons.Icon.MORE,
                HUD_CHIP_BG, HUD_CHIP_BORDER, 0xFFFFFBF6, 40, 14, density);
        btnMore.setContentDescription(context.getString(R.string.hud_more));
        btnMore.setOnClickListener(this::showOverflowMenu);
        rightGroup.addView(btnMore, iconChipMargins(8));

        topBar.addView(leftGroup, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(dockedPill, dockedLp);
        topBar.addView(rightGroup, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        addView(topBar, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // 4. Rail lateral colapsable de páginas.
        this.pageRailContainer = new LinearLayout(context);
        pageRailContainer.setOrientation(LinearLayout.VERTICAL);
        pageRailContainer.setBackground(makeRoundedSurface(0xF5221F1D, HUD_CHIP_BORDER, 14));
        pageRailContainer.setPadding(dp(12), dp(12), dp(12), dp(12));
        pageRailContainer.setVisibility(GONE);

        LinearLayout railHeader = new LinearLayout(context);
        railHeader.setOrientation(LinearLayout.HORIZONTAL);
        railHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView railTitle = new TextView(context);
        railTitle.setText(context.getString(R.string.rail_title));
        railTitle.setTextColor(0xFFF5EFE3);
        railTitle.setTextSize(14f);
        railTitle.setTypeface(Typeface.DEFAULT_BOLD);
        railHeader.addView(railTitle, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView btnAddPage = makeAccentChip(context.getString(R.string.rail_add_page));
        btnAddPage.setOnClickListener(v -> host.onAddPage());
        railHeader.addView(btnAddPage);
        pageRailContainer.addView(railHeader);

        ScrollView railScroll = new ScrollView(context);
        this.pageRailList = new LinearLayout(context);
        pageRailList.setOrientation(LinearLayout.VERTICAL);
        pageRailList.setPadding(0, dp(10), 0, dp(4));
        railScroll.addView(pageRailList);
        pageRailContainer.addView(railScroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(320)));

        LayoutParams railLp = new LayoutParams(dp(220), LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        railLp.setMargins(dp(12), dp(64), dp(12), dp(12));
        addView(pageRailContainer, railLp);

        // 5. Píldora flotante (solo 4 esquinas cuando no está incrustada en la barra superior).
        this.floatingPill = new HudPillView(context, false);
        addView(floatingPill, new LayoutParams(dp(56), dp(56), Gravity.TOP | Gravity.END));

        // 6. Barra flotante contextual de Lazo (solo visible cuando hay elementos seleccionados).
        this.lassoBar = new HorizontalScrollView(context);
        lassoBar.setBackground(makeRoundedSurface(0xFA24211F, HUD_PAPER_BORDER, 20));
        lassoBar.setVisibility(GONE);
        LinearLayout lassoActions = new LinearLayout(context);
        lassoActions.setGravity(Gravity.CENTER_VERTICAL);
        lassoActions.setPadding(dp(10), dp(8), dp(10), dp(8));
        lassoBar.addView(lassoActions, new HorizontalScrollView.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        TextView btnLassoDuplicate = makeHudChip(context.getString(R.string.lasso_duplicate));
        btnLassoDuplicate.setOnClickListener(v -> canvasView.duplicateActiveSelection());
        lassoActions.addView(btnLassoDuplicate);

        TextView btnLassoCopy = makeHudChip(context.getString(R.string.lasso_copy));
        btnLassoCopy.setOnClickListener(v -> {
            if (canvasView.copyActiveSelection()) {
                showSubtleToast(context.getString(R.string.lasso_copied));
            }
        });
        lassoActions.addView(btnLassoCopy, chipMargins(8));

        this.btnLassoMirror = makeHudChip(context.getString(R.string.lasso_mirror));
        btnLassoMirror.setVisibility(GONE);
        btnLassoMirror.setOnClickListener(v -> canvasView.mirrorActiveDrawing());
        lassoActions.addView(btnLassoMirror, chipMargins(8));

        TextView btnLassoDel = makeStyledChip(context.getString(R.string.lasso_delete),
                HUD_LOCK_ON_BG, HUD_LOCK_ON_BORDER);
        btnLassoDel.setOnClickListener(v -> canvasView.deleteActiveSelection());
        lassoActions.addView(btnLassoDel, chipMargins(8));

        this.btnLassoEditText = makeStyledChip(context.getString(R.string.lasso_edit_text),
                HUD_PAPER_BG, HUD_PAPER_BORDER);
        btnLassoEditText.setVisibility(GONE);
        btnLassoEditText.setOnClickListener(v -> {
            TextBox selBox = canvasView.getSingleSelectedTextBox();
            if (selBox != null) openVoiceComposer(selBox);
        });
        lassoActions.addView(btnLassoEditText, chipMargins(8));

        TextView btnLassoDone = makeHudChip(context.getString(R.string.lasso_clear));
        btnLassoDone.setOnClickListener(v -> canvasView.clearSelection());
        lassoActions.addView(btnLassoDone, chipMargins(8));

        LayoutParams lassoLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lassoLp.bottomMargin = dp(24);
        addView(lassoBar, lassoLp);

        // 6b. Barra contextual del Gotero en lienzo con botón Cancelar (Fase 4).
        this.eyedropperBar = new LinearLayout(context);
        eyedropperBar.setOrientation(LinearLayout.HORIZONTAL);
        eyedropperBar.setGravity(Gravity.CENTER_VERTICAL);
        eyedropperBar.setPadding(dp(14), dp(8), dp(10), dp(8));
        eyedropperBar.setBackground(makeRoundedSurface(0xF5211F1C, HUD_PAPER_BORDER, 22));
        eyedropperBar.setVisibility(GONE);

        TextView eyeHint = new TextView(context);
        eyeHint.setText(context.getString(R.string.eyedropper_hint));
        eyeHint.setTextColor(0xFFFFFBF6);
        eyeHint.setTextSize(13f);
        eyeHint.setTypeface(Typeface.DEFAULT_BOLD);
        eyedropperBar.addView(eyeHint);

        TextView btnEyeCancel = makeStyledChip(context.getString(R.string.action_cancel),
                HUD_LOCK_ON_BG, HUD_LOCK_ON_BORDER);
        btnEyeCancel.setOnClickListener(v -> canvasView.cancelEyedropperMode());
        eyedropperBar.addView(btnEyeCancel, chipMargins(12));

        LayoutParams eyeLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        eyeLp.topMargin = dp(64);
        addView(eyedropperBar, eyeLp);

        // 7. Panel flotante sin blur para Dictado por Voz y Notas de Texto (v1.1-C).
        this.composerFontSizePt = profile.getTextFontSizePt();
        this.voicePanel = new LinearLayout(context);
        voicePanel.setOrientation(LinearLayout.VERTICAL);
        voicePanel.setPadding(dp(16), dp(14), dp(16), dp(14));
        voicePanel.setBackground(makeRoundedSurface(0xFA211F1D, HUD_PAPER_BORDER, 16));
        voicePanel.setVisibility(GONE);

        LinearLayout vpHeader = new LinearLayout(context);
        vpHeader.setOrientation(LinearLayout.HORIZONTAL);
        vpHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView vpTitle = new TextView(context);
        vpTitle.setText(context.getString(R.string.voice_dialog_title));
        vpTitle.setTextColor(0xFFFFFBF6);
        vpTitle.setTextSize(14f);
        vpTitle.setTypeface(Typeface.DEFAULT_BOLD);
        vpHeader.addView(vpTitle, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        TextView btnFontDown = makeHudChip("A-");
        btnFontDown.setOnClickListener(v -> adjustComposerFontSize(-2f));
        vpHeader.addView(btnFontDown);

        this.btnVoiceFontSize = new TextView(context);
        btnVoiceFontSize.setText(Math.round(composerFontSizePt) + " pt");
        btnVoiceFontSize.setTextColor(0xFFD5CFC6);
        btnVoiceFontSize.setTextSize(12.5f);
        btnVoiceFontSize.setPadding(dp(8), 0, dp(8), 0);
        vpHeader.addView(btnVoiceFontSize);

        TextView btnFontUp = makeHudChip("A+");
        btnFontUp.setOnClickListener(v -> adjustComposerFontSize(2f));
        vpHeader.addView(btnFontUp);

        TextView btnVpClose = makeHudChip("×");
        btnVpClose.setOnClickListener(v -> closeVoiceComposer());
        vpHeader.addView(btnVpClose, chipMargins(8));
        voicePanel.addView(vpHeader);

        this.voiceEditText = new EditText(context);
        voiceEditText.setHint(context.getString(R.string.voice_hint));
        voiceEditText.setHintTextColor(0xFF8C857D);
        voiceEditText.setTextColor(0xFFFFFBF6);
        voiceEditText.setTextSize(15f);
        voiceEditText.setMinLines(2);
        voiceEditText.setMaxLines(5);
        voiceEditText.setGravity(Gravity.TOP | Gravity.START);
        voiceEditText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        voiceEditText.setPadding(dp(12), dp(10), dp(12), dp(10));
        voiceEditText.setBackground(makeRoundedSurface(0xFF161514, 0xFF47423D, 10));
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        editLp.topMargin = dp(10);
        editLp.bottomMargin = dp(10);
        voicePanel.addView(voiceEditText, editLp);

        LinearLayout vpActions = new LinearLayout(context);
        vpActions.setOrientation(LinearLayout.HORIZONTAL);
        vpActions.setGravity(Gravity.CENTER_VERTICAL);

        this.btnVoiceMicToggle = makeStyledChip(context.getString(R.string.voice_start_mic),
                HUD_LOCK_ON_BG, HUD_LOCK_ON_BORDER);
        btnVoiceMicToggle.setOnClickListener(v -> toggleVoiceListening());
        vpActions.addView(btnVoiceMicToggle);

        this.voiceStatusLabel = new TextView(context);
        voiceStatusLabel.setTextColor(0xFFE8A44A);
        voiceStatusLabel.setTextSize(12f);
        voiceStatusLabel.setPadding(dp(10), 0, dp(10), 0);
        vpActions.addView(voiceStatusLabel, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        this.btnVoiceDeleteBox = makeStyledChip(context.getString(R.string.voice_delete_box),
                HUD_CHIP_BG, HUD_LOCK_ON_BORDER);
        btnVoiceDeleteBox.setVisibility(GONE);
        btnVoiceDeleteBox.setOnClickListener(v -> {
            if (editingTextBox != null) {
                canvasView.deleteExistingTextBox(editingTextBox);
            }
            closeVoiceComposer();
        });
        vpActions.addView(btnVoiceDeleteBox);

        this.btnVoiceConfirm = makeStyledChip(context.getString(R.string.voice_insert),
                HUD_PAPER_BG, HUD_PAPER_BORDER);
        btnVoiceConfirm.setOnClickListener(v -> commitVoiceComposer());
        vpActions.addView(btnVoiceConfirm, chipMargins(8));
        voicePanel.addView(vpActions);

        LayoutParams voiceLp = new LayoutParams(dp(460), LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        voiceLp.bottomMargin = dp(20);
        addView(voicePanel, voiceLp);

        this.voiceController = new VoiceDictationController(context, new VoiceDictationController.Listener() {
            @Override
            public void onListeningStateChanged(boolean listening, String languageTag) {
                uiHandler.post(() -> {
                    btnVoiceMicToggle.setText(getContext().getString(
                            listening ? R.string.voice_stop_mic : R.string.voice_start_mic));
                    voiceStatusLabel.setText(listening
                            ? getContext().getString(R.string.voice_listening, languageTag) : "");
                });
            }

            @Override
            public void onPartialTranscript(String partial) {
                uiHandler.post(() -> {
                    voiceUsedInSession = true;
                    String combined = voiceBasePrefix.isEmpty() ? partial : (voiceBasePrefix + " " + partial);
                    voiceEditText.setText(combined);
                    voiceEditText.setSelection(combined.length());
                });
            }

            @Override
            public void onFinalTranscript(String finalText) {
                uiHandler.post(() -> {
                    voiceUsedInSession = true;
                    String combined = voiceBasePrefix.isEmpty() ? finalText : (voiceBasePrefix + " " + finalText);
                    voiceBasePrefix = combined;
                    voiceEditText.setText(combined);
                    voiceEditText.setSelection(combined.length());
                });
            }

            @Override
            public void onUnavailableOrError(int errorCode, boolean noService) {
                uiHandler.post(() -> {
                    if (noService || errorCode == 12 || errorCode == 13 || errorCode == 9) {
                        showSubtleToast(getContext().getString(R.string.notice_voice_fallback_keyboard));
                        focusComposerKeyboard();
                    }
                });
            }
        });

        // 8. Aviso discreto de cambio de modo.
        this.toastPill = new TextView(context);
        toastPill.setTextColor(0xFFFFFBF6);
        toastPill.setTextSize(13f);
        toastPill.setTypeface(Typeface.DEFAULT_BOLD);
        toastPill.setPadding(dp(16), dp(8), dp(16), dp(8));
        toastPill.setBackground(makeRoundedSurface(0xF52A2623, HUD_LOCK_ON_BORDER, 20));
        toastPill.setVisibility(GONE);
        LayoutParams toastLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        toastLp.topMargin = dp(64);
        addView(toastPill, toastLp);

        this.hideToastRunnable = () -> toastPill.animate().alpha(0f).setDuration(220L)
                .withEndAction(() -> {
                    toastPill.setVisibility(GONE);
                    toastPill.setAlpha(1f);
                }).start();

        applyPillAnchor(profile.getPillAnchor());
        refreshHud();
    }

    public InfiniteCanvasView getCanvasView() {
        return canvasView;
    }

    public void bindNotebookPage(NotebookMeta nb, PageModel page, int pageIndex) {
        this.notebook = nb;
        this.currentPageIndex = pageIndex;
        canvasView.bindPage(page);
        if (page != null) {
            host.onThemeChanged(page.theme);
        }
        rebuildPageRail();
        refreshHud();
    }

    public void applySafeInsets(int left, int top, int right, int bottom) {
        this.insetLeft = left;
        this.insetTop = top;
        this.insetRight = right;
        this.insetBottom = bottom;
        canvasView.setSafeInsets(left, top, right, bottom);
        topBar.setPadding(left + dp(12), top + dp(8), right + dp(12), dp(8));

        LayoutParams railLp = (LayoutParams) pageRailContainer.getLayoutParams();
        railLp.leftMargin = left + dp(12);
        railLp.topMargin = top + dp(58);
        pageRailContainer.setLayoutParams(railLp);

        LayoutParams toastLp = (LayoutParams) toastPill.getLayoutParams();
        toastLp.topMargin = top + dp(60);
        toastPill.setLayoutParams(toastLp);

        LayoutParams eyeLp = (LayoutParams) eyedropperBar.getLayoutParams();
        eyeLp.topMargin = top + dp(60);
        eyedropperBar.setLayoutParams(eyeLp);

        LayoutParams lassoLp = (LayoutParams) lassoBar.getLayoutParams();
        lassoLp.bottomMargin = bottom + dp(20);
        lassoLp.leftMargin = left + dp(12);
        lassoLp.rightMargin = right + dp(12);
        lassoBar.setLayoutParams(lassoLp);

        LayoutParams vpLp = (LayoutParams) voicePanel.getLayoutParams();
        vpLp.bottomMargin = bottom + dp(14);
        vpLp.width = Math.min(dp(500), Math.max(dp(300), getWidth() > 0 ? getWidth() - left - right - dp(32) : dp(460)));
        voicePanel.setLayoutParams(vpLp);

        applyPillAnchor(profile.getPillAnchor());
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            float ex = event.getX();
            float ey = event.getY();
            dismissingSaoTouch = canvasView.dismissSaoAtOutsidePoint(
                    ex - canvasView.getLeft(), ey - canvasView.getTop());
            dismissingOverlayTouch = false;
            if (!dismissingSaoTouch) {
                // Si el panel de páginas está abierto y el usuario toca fuera de él, cerrarlo sin pintar la hoja.
                if (pageRailVisible && !isPointInsideChild(pageRailContainer, ex, ey)
                        && !isPointInsideChild(btnPages, ex, ey)) {
                    setPageRailVisible(false);
                    dismissingOverlayTouch = true;
                } else if (voicePanel.getVisibility() == VISIBLE && !isPointInsideChild(voicePanel, ex, ey)) {
                    closeVoiceComposer();
                    dismissingOverlayTouch = true;
                }
            }
        }
        if (dismissingSaoTouch || dismissingOverlayTouch) {
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                dismissingSaoTouch = false;
                dismissingOverlayTouch = false;
            }
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    /** Verifica si una coordenada del workspace cae dentro de los límites visibles de una vista hija. */
    private boolean isPointInsideChild(View child, float wsX, float wsY) {
        if (child == null || child.getVisibility() != VISIBLE) return false;
        int[] wsLoc = new int[2];
        int[] chLoc = new int[2];
        getLocationOnScreen(wsLoc);
        child.getLocationOnScreen(chLoc);
        float relX = (wsLoc[0] + wsX) - chLoc[0];
        float relY = (wsLoc[1] + wsY) - chLoc[1];
        return relX >= 0f && relX <= child.getWidth() && relY >= 0f && relY <= child.getHeight();
    }

    public boolean handleBackPress() {
        if (canvasView.isEyedropperActive()) {
            canvasView.cancelEyedropperMode();
            return true;
        }
        if (voicePanel.getVisibility() == VISIBLE) {
            closeVoiceComposer();
            return true;
        }
        if (canvasView.closeSaoIfOpen()) {
            return true;
        }
        if (canvasView.hasActiveSelection()) {
            canvasView.clearSelection();
            return true;
        }
        if (pageRailVisible) {
            setPageRailVisible(false);
            return true;
        }
        return false;
    }

    public void onMicrophonePermissionResult(boolean granted) {
        if (granted) {
            voiceBasePrefix = voiceEditText.getText() != null ? voiceEditText.getText().toString().trim() : "";
            if (!voiceController.startListening(getContext())) {
                showSubtleToast(getContext().getString(R.string.notice_voice_fallback_keyboard));
                focusComposerKeyboard();
            }
        } else {
            showSubtleToast(getContext().getString(R.string.notice_voice_permission_denied));
            focusComposerKeyboard();
        }
    }

    public void stopVoiceDictation() {
        if (voiceController != null) {
            voiceController.stopListening();
        }
    }

    public void destroyVoiceDictation() {
        if (voiceController != null) {
            voiceController.destroy();
        }
    }

    private void openVoiceComposer(TextBox existing) {
        canvasView.closeSaoIfOpen();
        this.editingTextBox = existing;
        this.voiceUsedInSession = false;
        if (existing != null) {
            this.composerFontSizePt = existing.fontSizePt;
            this.voiceBasePrefix = existing.text;
            voiceEditText.setText(existing.text);
            voiceEditText.setSelection(existing.text.length());
            btnVoiceConfirm.setText(getContext().getString(R.string.voice_update));
            btnVoiceDeleteBox.setVisibility(VISIBLE);
        } else {
            this.composerFontSizePt = profile.getTextFontSizePt();
            this.voiceBasePrefix = "";
            voiceEditText.setText("");
            btnVoiceConfirm.setText(getContext().getString(R.string.voice_insert));
            btnVoiceDeleteBox.setVisibility(GONE);
        }
        btnVoiceFontSize.setText(Math.round(composerFontSizePt) + " pt");
        voiceStatusLabel.setText("");
        voicePanel.setVisibility(VISIBLE);
        focusComposerKeyboard();
    }

    private void closeVoiceComposer() {
        voiceController.stopListening();
        voicePanel.setVisibility(GONE);
        editingTextBox = null;
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(voiceEditText.getWindowToken(), 0);
        }
    }

    private void toggleVoiceListening() {
        if (voiceController.isListening()) {
            voiceController.stopListening();
        } else {
            host.onRequestMicrophonePermission();
        }
    }

    private void adjustComposerFontSize(float delta) {
        composerFontSizePt = Math.max(10f, Math.min(64f, composerFontSizePt + delta));
        profile.setTextFontSizePt(composerFontSizePt);
        btnVoiceFontSize.setText(Math.round(composerFontSizePt) + " pt");
    }

    private void commitVoiceComposer() {
        voiceController.stopListening();
        String text = voiceEditText.getText() != null ? voiceEditText.getText().toString().trim() : "";
        if (editingTextBox != null) {
            canvasView.updateExistingTextBox(editingTextBox, text, composerFontSizePt);
        } else if (!text.isEmpty()) {
            canvasView.placeNewTextBox(text, composerFontSizePt, voiceUsedInSession);
        }
        closeVoiceComposer();
    }

    private void focusComposerKeyboard() {
        voiceEditText.requestFocus();
        voiceEditText.post(() -> {
            InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(voiceEditText, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    public void showSubtleToast(String message) {
        uiHandler.removeCallbacks(hideToastRunnable);
        toastPill.animate().cancel();
        toastPill.setAlpha(1f);
        toastPill.setText(message);
        toastPill.setVisibility(VISIBLE);
        uiHandler.postDelayed(hideToastRunnable, 1100L);
    }

    public void showCalibratorDialog() {
        Context ctx = getContext();
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(8));

        TextView intro = new TextView(ctx);
        intro.setText(ctx.getString(R.string.calibrator_instructions));
        intro.setTextColor(0xFFECEAE4);
        intro.setTextSize(14f);
        box.addView(intro);

        TextView bindingTv = new TextView(ctx);
        bindingTv.setText(ctx.getString(R.string.calibrator_current_binding,
                profile.describeBinding(ctx.getString(R.string.calibrator_default_binding))));
        bindingTv.setTextColor(0xFFB5AFA6);
        bindingTv.setTextSize(12.5f);
        bindingTv.setPadding(0, dp(10), 0, dp(6));
        box.addView(bindingTv);

        TextView statusTv = new TextView(ctx);
        statusTv.setText(ctx.getString(R.string.calibrator_waiting));
        statusTv.setTextColor(ColorToken.ACCENT_TERRACOTTA);
        statusTv.setTextSize(13.5f);
        statusTv.setTypeface(Typeface.DEFAULT_BOLD);
        statusTv.setPadding(dp(12), dp(10), dp(12), dp(10));
        statusTv.setBackground(makeRoundedSurface(0xFF242220, 0xFF45413C, 10));
        box.addView(statusTv);

        TextView logHeader = new TextView(ctx);
        logHeader.setText(ctx.getString(R.string.calibrator_recent_events));
        logHeader.setTextColor(0xFFB5AFA6);
        logHeader.setTextSize(12f);
        logHeader.setPadding(0, dp(12), 0, dp(4));
        box.addView(logHeader);

        TextView logBody = new TextView(ctx);
        logBody.setTypeface(Typeface.MONOSPACE);
        logBody.setTextSize(11f);
        logBody.setTextColor(0xFFD5D0C7);
        logBody.setBackground(makeRoundedSurface(0xFF141312, 0xFF33302C, 8));
        logBody.setPadding(dp(10), dp(8), dp(10), dp(8));
        updateLogText(logBody);

        ScrollView logScroll = new ScrollView(ctx);
        logScroll.addView(logBody);
        box.addView(logScroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(120)));

        final Runnable zuiTimeout = () -> statusTv.setText(ctx.getString(R.string.calibrator_zui_hint));
        uiHandler.postDelayed(zuiTimeout, 5000L);

        stylusBridge.setCalibrationListener(new StylusBridge.CalibrationListener() {
            @Override
            public void onCapturedBinding(String summary) {
                uiHandler.post(() -> {
                    uiHandler.removeCallbacks(zuiTimeout);
                    statusTv.setTextColor(ColorToken.ACCENT_MOSS);
                    statusTv.setText(ctx.getString(R.string.calibrator_captured, summary));
                    bindingTv.setText(ctx.getString(R.string.calibrator_current_binding, summary));
                    updateLogText(logBody);
                });
            }

            @Override
            public void onEventLogged(String line) {
                uiHandler.post(() -> updateLogText(logBody));
            }
        });

        AlertDialog dialog = new AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(ctx.getString(R.string.calibrator_title))
                .setView(box)
                .setNeutralButton(R.string.action_reset, (d, w) -> {
                    profile.resetPenBinding();
                    showSubtleToast(ctx.getString(R.string.calibrator_default_binding));
                })
                .setPositiveButton(R.string.action_close, null)
                .create();
        dialog.setOnDismissListener(d -> {
            uiHandler.removeCallbacks(zuiTimeout);
            stylusBridge.setCalibrationListener(null);
            canvasView.suppressTouchBriefly(220L);
        });
        dialog.show();
    }

    private void updateLogText(TextView logBody) {
        List<String> lines = stylusBridge.getRecentLogLines();
        if (lines.isEmpty()) {
            logBody.setText(getContext().getString(R.string.calibrator_no_events));
            return;
        }
        StringBuilder sb = new StringBuilder();
        int start = Math.max(0, lines.size() - 12);
        for (int i = start; i < lines.size(); i++) {
            if (i > start) sb.append('\n');
            sb.append(lines.get(i));
        }
        logBody.setText(sb.toString());
    }

    private void refreshHud() {
        PageModel p = canvasView.getPage();
        boolean canUndo = p != null && p.history.canUndo();
        boolean canRedo = p != null && p.history.canRedo();
        btnUndo.setAlpha(canUndo ? 1.0f : 0.42f);
        btnUndo.setEnabled(canUndo);
        btnRedo.setAlpha(canRedo ? 1.0f : 0.42f);
        btnRedo.setEnabled(canRedo);

        int totalPages = (notebook != null) ? Math.max(1, notebook.pageOrder.size()) : 1;
        btnPages.setText(getContext().getString(R.string.hud_pages_fmt, currentPageIndex + 1, totalPages));

        boolean eyeOn = canvasView.isEyedropperActive();
        btnEyedropper.setTintColor(eyeOn ? 0xFFFFFBF6 : 0xFFE5DDD2);
        btnEyedropper.setBackground(makeRoundedSurface(
                eyeOn ? HUD_LOCK_ON_BG : HUD_CHIP_BG,
                eyeOn ? HUD_LOCK_ON_BORDER : HUD_CHIP_BORDER,
                14));

        boolean shapes = canvasView.isSmartShapesEnabled();
        btnSmartShapes.setContentDescription(getContext().getString(shapes ? R.string.hud_shapes_on : R.string.hud_shapes_off));
        btnSmartShapes.setTintColor(shapes ? 0xFFFFFBF6 : 0xFFBFB8AE);
        btnSmartShapes.setBackground(makeRoundedSurface(
                shapes ? HUD_PAPER_BG : HUD_CHIP_BG,
                shapes ? HUD_PAPER_BORDER : HUD_CHIP_BORDER,
                14));

        boolean lock = canvasView.isFingerLockEnabled();
        btnFingerLock.setIcon(lock ? VectorIcons.Icon.STYLUS_LOCK : VectorIcons.Icon.STYLUS_UNLOCK);
        btnFingerLock.setContentDescription(getContext().getString(lock ? R.string.hud_finger_lock_on : R.string.hud_finger_lock_off));
        btnFingerLock.setTintColor(lock ? 0xFFFFFBF6 : 0xFFBFB8AE);
        btnFingerLock.setBackground(makeRoundedSurface(
                lock ? HUD_LOCK_ON_BG : HUD_LOCK_OFF_BG,
                lock ? HUD_LOCK_ON_BORDER : HUD_LOCK_OFF_BORDER,
                14));

        int zoomPct = (int) Math.round(canvasView.getCamera().getZoom() * 100.0);
        btnZoom.setText(getContext().getString(R.string.hud_zoom_fmt, zoomPct));
        floatingPill.invalidate();
        dockedPill.invalidate();
    }

    /** Coloca la píldora en una de las 4 esquinas o incrustada arriba en la barra del menú. */
    private void applyPillAnchor(int anchor) {
        profile.setPillAnchor(anchor);
        if (anchor == HardwareProfile.PILL_TOP_DOCKED) {
            dockedPill.setVisibility(VISIBLE);
            floatingPill.setVisibility(GONE);
        } else {
            dockedPill.setVisibility(GONE);
            floatingPill.setVisibility(VISIBLE);
            LayoutParams lp = (LayoutParams) floatingPill.getLayoutParams();
            int topCornerOffset = insetTop + dp(62);
            int sideMargin = dp(16);
            int bottomMargin = insetBottom + dp(18);

            if (anchor == HardwareProfile.PILL_TOP_LEFT) {
                lp.gravity = Gravity.TOP | Gravity.START;
                lp.setMargins(insetLeft + sideMargin, topCornerOffset, 0, 0);
            } else if (anchor == HardwareProfile.PILL_TOP_RIGHT) {
                lp.gravity = Gravity.TOP | Gravity.END;
                lp.setMargins(0, topCornerOffset, insetRight + sideMargin, 0);
            } else if (anchor == HardwareProfile.PILL_BOTTOM_LEFT) {
                lp.gravity = Gravity.BOTTOM | Gravity.START;
                lp.setMargins(insetLeft + sideMargin, 0, 0, bottomMargin);
            } else {
                lp.gravity = Gravity.BOTTOM | Gravity.END;
                lp.setMargins(0, 0, insetRight + sideMargin, bottomMargin);
            }
            floatingPill.setLayoutParams(lp);
            floatingPill.setTranslationX(0f);
            floatingPill.setTranslationY(0f);
        }
        floatingPill.invalidate();
        dockedPill.invalidate();
    }

    /** Determina la zona de anclaje más cercana (barra superior o una de las 4 esquinas). */
    private int resolveDropAnchor(float xInWorkspace, float yInWorkspace) {
        float w = Math.max(1f, getWidth());
        float h = Math.max(1f, getHeight());
        float topDockZoneBottom = insetTop + dp(72);

        // Franja superior central/amplia -> incrustar arriba en la barra del menú.
        if (yInWorkspace <= topDockZoneBottom && xInWorkspace >= w * 0.16f && xInWorkspace <= w * 0.84f) {
            return HardwareProfile.PILL_TOP_DOCKED;
        }
        boolean left = xInWorkspace < (w * 0.5f);
        boolean top = yInWorkspace < (h * 0.5f);
        if (top && left) return HardwareProfile.PILL_TOP_LEFT;
        if (top) return HardwareProfile.PILL_TOP_RIGHT;
        if (left) return HardwareProfile.PILL_BOTTOM_LEFT;
        return HardwareProfile.PILL_BOTTOM_RIGHT;
    }

    private void togglePageRail() {
        setPageRailVisible(!pageRailVisible);
    }

    private void setPageRailVisible(boolean show) {
        pageRailVisible = show;
        pageRailContainer.setVisibility(show ? VISIBLE : GONE);
        if (show) {
            rebuildPageRail();
        }
    }

    private void rebuildPageRail() {
        pageRailList.removeAllViews();
        if (notebook == null) return;
        Context ctx = getContext();
        for (int i = 0; i < notebook.pageOrder.size(); i++) {
            final int idx = i;
            boolean active = (i == currentPageIndex);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(10), dp(8), dp(10));
            row.setBackground(makeRoundedSurface(
                    active ? HUD_PAPER_BG : 0xFF2B2826,
                    active ? HUD_PAPER_BORDER : 0xFF4B4540,
                    10));

            TextView label = new TextView(ctx);
            label.setText(ctx.getString(R.string.rail_page_label, i + 1));
            label.setTextColor(active ? 0xFFFFFBF6 : 0xFFD5CFC6);
            label.setTextSize(13.5f);
            if (active) label.setTypeface(Typeface.DEFAULT_BOLD);
            row.addView(label, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
            row.setOnClickListener(v -> {
                setPageRailVisible(false);
                host.onSelectPage(idx);
            });

            if (notebook.pageOrder.size() > 1) {
                TextView del = new TextView(ctx);
                del.setText("×");
                del.setTextColor(0xFFB8B0A6);
                del.setTextSize(16f);
                del.setPadding(dp(8), dp(2), dp(6), dp(2));
                del.setOnClickListener(v -> confirmDeletePage(idx));
                row.addView(del);
            }

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            pageRailList.addView(row, lp);
        }
    }

    private void confirmDeletePage(int pageIndex) {
        Context ctx = getContext();
        AlertDialog dlg = new AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.dialog_delete_page_title)
                .setMessage(ctx.getString(R.string.dialog_delete_page_msg, pageIndex + 1))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.action_delete, (d, w) -> host.onDeletePage(pageIndex))
                .create();
        dlg.setOnDismissListener(d -> canvasView.suppressTouchBriefly(220L));
        dlg.show();
    }

    private void showPaperThemeDialog() {
        PageModel p = canvasView.getPage();
        if (p == null) return;
        Context ctx = getContext();

        final Enums.TemplateType[] selTmpl = { p.template };
        final Enums.CellSizePreset[] selCell = { p.cellSize };
        final Enums.ThemeId[] selTheme = { p.theme };

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(14), dp(20), dp(10));

        root.addView(makeSectionLabel(ctx.getString(R.string.template_section_pattern)));
        LinearLayout tmplRow = new LinearLayout(ctx);
        tmplRow.setOrientation(LinearLayout.HORIZONTAL);
        Enums.TemplateType[] allTmpls = Enums.TemplateType.values();
        int[] tmplLabels = { R.string.template_blank, R.string.template_ruled, R.string.template_grid,
                R.string.template_dots, R.string.template_kanji };
        TextView[] tmplChips = new TextView[allTmpls.length];

        LinearLayout kanjiSection = new LinearLayout(ctx);
        kanjiSection.setOrientation(LinearLayout.VERTICAL);

        for (int i = 0; i < allTmpls.length; i++) {
            final int idx = i;
            TextView chip = makeChoiceChip(ctx.getString(tmplLabels[i]), allTmpls[i] == selTmpl[0]);
            tmplChips[i] = chip;
            chip.setOnClickListener(v -> {
                selTmpl[0] = allTmpls[idx];
                for (int k = 0; k < tmplChips.length; k++) {
                    styleChoiceChip(tmplChips[k], k == idx);
                }
                kanjiSection.setVisibility(selTmpl[0] != Enums.TemplateType.BLANK ? VISIBLE : GONE);
                canvasView.applyPageStyle(selTmpl[0], selCell[0], selTheme[0]);
            });
            tmplRow.addView(chip, chipMargins(i == 0 ? 0 : 6));
        }
        HorizontalScrollView tmplScroll = new HorizontalScrollView(ctx);
        tmplScroll.setHorizontalScrollBarEnabled(false);
        tmplScroll.addView(tmplRow);
        root.addView(tmplScroll);

        kanjiSection.addView(makeSectionLabel(ctx.getString(R.string.template_section_spacing)));
        LinearLayout cellRow = new LinearLayout(ctx);
        cellRow.setOrientation(LinearLayout.HORIZONTAL);
        Enums.CellSizePreset[] allCells = Enums.CellSizePreset.values();
        int[] cellLabels = { R.string.size_small, R.string.size_medium, R.string.size_large };
        TextView[] cellChips = new TextView[allCells.length];
        for (int i = 0; i < allCells.length; i++) {
            final int idx = i;
            TextView chip = makeChoiceChip(ctx.getString(cellLabels[i]), allCells[i] == selCell[0]);
            cellChips[i] = chip;
            chip.setOnClickListener(v -> {
                selCell[0] = allCells[idx];
                for (int k = 0; k < cellChips.length; k++) {
                    styleChoiceChip(cellChips[k], k == idx);
                }
                canvasView.applyPageStyle(selTmpl[0], selCell[0], selTheme[0]);
            });
            cellRow.addView(chip, chipMargins(i == 0 ? 0 : 8));
        }
        kanjiSection.addView(cellRow);
        kanjiSection.setVisibility(selTmpl[0] != Enums.TemplateType.BLANK ? VISIBLE : GONE);
        root.addView(kanjiSection);

        root.addView(makeSectionLabel(ctx.getString(R.string.template_section_theme)));
        LinearLayout themeRow = new LinearLayout(ctx);
        themeRow.setOrientation(LinearLayout.HORIZONTAL);
        Enums.ThemeId[] allThemes = Enums.ThemeId.values();
        int[] themeLabels = { R.string.theme_charcoal, R.string.theme_warm, R.string.theme_light };
        TextView[] themeChips = new TextView[allThemes.length];
        for (int i = 0; i < allThemes.length; i++) {
            final int idx = i;
            TextView chip = makeChoiceChip(ctx.getString(themeLabels[i]), allThemes[i] == selTheme[0]);
            themeChips[i] = chip;
            chip.setOnClickListener(v -> {
                selTheme[0] = allThemes[idx];
                for (int k = 0; k < themeChips.length; k++) {
                    styleChoiceChip(themeChips[k], k == idx);
                }
                canvasView.applyPageStyle(selTmpl[0], selCell[0], selTheme[0]);
                host.onThemeChanged(selTheme[0]);
            });
            themeRow.addView(chip, chipMargins(i == 0 ? 0 : 8));
        }
        root.addView(themeRow);

        AlertDialog dlg = new AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(R.string.template_dialog_title)
                .setView(root)
                .setPositiveButton(R.string.action_close, null)
                .create();
        dlg.setOnDismissListener(d -> canvasView.suppressTouchBriefly(220L));
        dlg.show();
    }

    /** Abre el selector de color libre HSV + colores guardados (Fase 4). */
    private void openCustomColorPicker() {
        ColorPickerDialog.show(getContext(), profile, canvasView.getActiveColorResolvedArgb(),
                new ColorPickerDialog.Listener() {
                    @Override
                    public void onColorChosen(ColorToken token) {
                        canvasView.selectColorFromExternal(token);
                    }

                    @Override
                    public void onRequestEyedropper() {
                        canvasView.startEyedropperMode();
                    }

                    @Override
                    public void onDismissed() {
                        canvasView.suppressTouchBriefly(220L);
                    }
                });
    }

    private void showOverflowMenu(View anchor) {
        Context ctx = getContext();
        PopupMenu menu = new PopupMenu(ctx, anchor);
        if (canvasView.canPasteSelection()) {
            menu.getMenu().add(0, 13, 0, R.string.lasso_paste);
        }
        menu.getMenu().add(0, 1, 1, R.string.menu_export_png);
        menu.getMenu().add(0, 2, 2, R.string.menu_export_pdf);
        menu.getMenu().add(0, 3, 3, R.string.menu_backup_notebook);
        menu.getMenu().add(0, 4, 4, R.string.menu_fit_content);
        menu.getMenu().add(0, 5, 5, R.string.menu_reset_home);
        menu.getMenu().add(0, 8, 6, canvasView.isPenHoldSaoEnabled()
                ? R.string.menu_pen_hold_sao_on : R.string.menu_pen_hold_sao_off);
        menu.getMenu().add(0, 6, 7, canvasView.isTwoFingerSaoEnabled()
                ? R.string.menu_two_finger_sao_on : R.string.menu_two_finger_sao_off);
        menu.getMenu().add(0, 7, 8, R.string.menu_pen_calibrator);
        menu.getMenu().add(0, 10, 9, R.string.menu_use_page_as_cover);
        menu.getMenu().add(0, 12, 10, R.string.menu_show_guide);
        PageModel p = canvasView.getPage();
        if (p != null && p.backgroundTintArgb != 0) {
            menu.getMenu().add(0, 9, 11, R.string.menu_clear_bg_tint);
        }

        menu.setOnDismissListener(m -> canvasView.suppressTouchBriefly(220L));
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1: showExportDialog(false); return true;
                case 2: showExportDialog(true); return true;
                case 3: host.onRequestBackupNotebook(); return true;
                case 4: canvasView.fitAllNotesOrReset(); return true;
                case 5: canvasView.resetViewHome(); return true;
                case 6:
                    canvasView.setTwoFingerSaoEnabled(!canvasView.isTwoFingerSaoEnabled());
                    return true;
                case 7: showCalibratorDialog(); return true;
                case 8:
                    canvasView.setPenHoldSaoEnabled(!canvasView.isPenHoldSaoEnabled());
                    return true;
                case 9:
                    canvasView.clearBackgroundTint();
                    return true;
                case 10:
                    host.onSaveDrawnCoverNow();
                    return true;
                case 12:
                    host.onOpenGuide();
                    return true;
                case 13:
                    canvasView.pasteSelection();
                    return true;
                default: return false;
            }
        });
        menu.show();
    }

    private void showExportDialog(boolean isPdf) {
        Context ctx = getContext();
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        RadioGroup scopeGroup = new RadioGroup(ctx);
        RadioButton rbAll = new RadioButton(ctx);
        rbAll.setId(View.generateViewId());
        rbAll.setText(R.string.export_scope_all);
        rbAll.setTextColor(0xFFECEAE4);
        RadioButton rbView = new RadioButton(ctx);
        rbView.setId(View.generateViewId());
        rbView.setText(R.string.export_scope_view);
        rbView.setTextColor(0xFFECEAE4);
        scopeGroup.addView(rbAll);
        scopeGroup.addView(rbView);
        scopeGroup.check(rbAll.getId());
        box.addView(scopeGroup);

        CheckBox cbTemplate = new CheckBox(ctx);
        cbTemplate.setText(R.string.export_include_template);
        cbTemplate.setTextColor(0xFFECEAE4);
        cbTemplate.setChecked(true);
        cbTemplate.setPadding(0, dp(10), 0, dp(4));
        box.addView(cbTemplate);

        CheckBox cbLight = new CheckBox(ctx);
        cbLight.setText(R.string.export_printable_light);
        cbLight.setTextColor(0xFFECEAE4);
        cbLight.setChecked(isPdf);
        box.addView(cbLight);

        AlertDialog dlg = new AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(ctx.getString(R.string.export_dialog_title, isPdf ? "PDF" : "PNG"))
                .setView(box)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(isPdf ? R.string.export_confirm : R.string.export_save_gallery,
                        (d, w) -> host.onRequestExport(
                        new CanvasExporter.Options(isPdf, scopeGroup.getCheckedRadioButtonId() == rbView.getId(),
                                cbTemplate.isChecked(), cbLight.isChecked())))
                .create();
        dlg.setOnDismissListener(d -> canvasView.suppressTouchBriefly(220L));
        dlg.show();
    }

    // ---- Píldora flotante / incrustada arriba (1 toque = SAO siguiendo pluma, flick = Borrador, arrastrar = 4 esquinas o barra) ----

    private final class HudPillView extends View {
        private final boolean dockedInBar;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphDashed = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glyphFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path glyphPath = new android.graphics.Path();
        private final RectF glyphRect = new RectF();

        private float downRawX, downRawY;
        private long downTimeMs;
        private boolean draggingAnchor = false;
        private int highlightedAnchor = -1;
        private final int[] wsLoc = new int[2];

        HudPillView(Context context, boolean dockedInBar) {
            super(context);
            this.dockedInBar = dockedInBar;
            bgPaint.setStyle(Paint.Style.FILL);
            bgPaint.setColor(0xFA2F2B28);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth((dockedInBar ? 1.5f : 1.8f) * density);
            borderPaint.setColor(HUD_PAPER_BORDER);
            dotPaint.setStyle(Paint.Style.FILL);
            glyphStroke.setStyle(Paint.Style.STROKE);
            glyphStroke.setStrokeCap(Paint.Cap.ROUND);
            glyphStroke.setStrokeJoin(Paint.Join.ROUND);
            glyphStroke.setStrokeWidth((dockedInBar ? 1.7f : 2.1f) * density);
            glyphDashed.setStyle(Paint.Style.STROKE);
            glyphDashed.setStrokeCap(Paint.Cap.ROUND);
            glyphDashed.setStrokeWidth((dockedInBar ? 1.6f : 2.0f) * density);
            glyphDashed.setPathEffect(new DashPathEffect(new float[] { 3.2f * density, 2.5f * density }, 0f));
            glyphFill.setStyle(Paint.Style.FILL);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            CanvasWorkspaceView.this.getLocationOnScreen(wsLoc);
            float localX = event.getRawX() - wsLoc[0];
            float localY = event.getRawY() - wsLoc[1];

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = event.getRawX();
                    downRawY = event.getRawY();
                    downTimeMs = SystemClock.uptimeMillis();
                    draggingAnchor = false;
                    highlightedAnchor = profile.getPillAnchor();
                    setScaleX(0.92f);
                    setScaleY(0.92f);
                    return true;

                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - downRawX;
                    float dy = event.getRawY() - downRawY;
                    float dist = (float) Math.hypot(dx, dy);
                    long elapsed = SystemClock.uptimeMillis() - downTimeMs;

                    if (dist > dp(22) && (dockedInBar || elapsed > 160L || dist > dp(52))) {
                        draggingAnchor = true;
                        setTranslationX(dx);
                        setTranslationY(dy);
                        highlightedAnchor = resolveDropAnchor(localX, localY);
                        dropZonesOverlay.showTarget(highlightedAnchor);
                    } else if (!dockedInBar && dist > dp(10)) {
                        setTranslationX(dx * 0.45f);
                        setTranslationY(dy * 0.45f);
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    setScaleX(1f);
                    setScaleY(1f);
                    dropZonesOverlay.hide();
                    float totalDx = event.getRawX() - downRawX;
                    float totalDy = event.getRawY() - downRawY;
                    float totalDist = (float) Math.hypot(totalDx, totalDy);
                    long totalElapsed = SystemClock.uptimeMillis() - downTimeMs;

                    if (draggingAnchor) {
                        setTranslationX(0f);
                        setTranslationY(0f);
                        int target = resolveDropAnchor(localX, localY);
                        applyPillAnchor(target);
                        draggingAnchor = false;
                        return true;
                    }

                    animate().translationX(0f).translationY(0f).setDuration(130L).start();

                    if (totalDist < dp(14)) {
                        // 1 toque: abrir SAO siguiendo la posición reciente de la pluma (o junto a la píldora).
                        float fallbackX = dockedInBar ? (CanvasWorkspaceView.this.getWidth() * 0.5f) : localX;
                        float fallbackY = dockedInBar ? (insetTop + dp(190)) : localY;
                        canvasView.openSaoFollowingStylusOrAt(fallbackX, fallbackY);
                    } else if (!dockedInBar && totalElapsed < 260L && totalDist < dp(110)) {
                        // Flick rápido: atajo táctil inmediato para alternar Borrador <-> última pluma.
                        canvasView.toggleEraserIntent();
                    }
                    return true;
                default:
                    return false;
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float r = Math.min(cx, cy) - 2f * density;
            canvas.drawCircle(cx, cy, r, bgPaint);

            Enums.ToolType tool = canvasView.getActiveTool();
            boolean isEraser = tool.isEraserTool();
            borderPaint.setColor(isEraser ? HUD_LOCK_ON_BORDER : HUD_PAPER_BORDER);
            canvas.drawCircle(cx, cy, r, borderPaint);

            // Sin texto "SAO" ni "Prec.": dibujar siempre el ícono vectorial de la herramienta activa.
            float iconSize = r * (dockedInBar ? 0.54f : 0.50f);
            if (isEraser) {
                int tint = (tool == Enums.ToolType.PRECISION_ERASER) ? HUD_LOCK_ON_BORDER : 0xFFF2A65A;
                glyphStroke.setColor(tint);
                glyphDashed.setColor(tint);
                glyphFill.setColor(tint);
                VectorIcons.drawIcon(canvas,
                        tool == Enums.ToolType.PRECISION_ERASER
                                ? VectorIcons.Icon.ERASER_PRECISION : VectorIcons.Icon.ERASER_STROKE,
                        cx, cy, iconSize, glyphStroke, glyphDashed, glyphFill, glyphPath, glyphRect);
            } else if (tool == Enums.ToolType.LASSO) {
                glyphStroke.setColor(0xFFE06B50);
                glyphDashed.setColor(0xFFE06B50);
                glyphFill.setColor(0xFFE06B50);
                VectorIcons.drawIcon(canvas, VectorIcons.Icon.LASSO,
                        cx, cy, iconSize, glyphStroke, glyphDashed, glyphFill, glyphPath, glyphRect);
            } else {
                Enums.ThemeId theme = canvasView.getPage() != null ? canvasView.getPage().theme : Enums.ThemeId.CHARCOAL_DARK;
                int inkColor = canvasView.getActiveColor().resolveArgb(theme, false);
                glyphStroke.setColor(0xFFF5EFE3);
                glyphDashed.setColor(0xFFF5EFE3);
                glyphFill.setColor(0xFFF5EFE3);
                VectorIcons.Icon glyph = (tool == Enums.ToolType.HIGHLIGHTER) ? VectorIcons.Icon.HIGHLIGHTER
                        : (tool == Enums.ToolType.PENCIL ? VectorIcons.Icon.PENCIL : VectorIcons.Icon.PEN);
                VectorIcons.drawIcon(canvas, glyph, cx, cy - r * 0.08f, iconSize * 0.88f,
                        glyphStroke, glyphDashed, glyphFill, glyphPath, glyphRect);
                // Punto discreto del color activo en la parte inferior del botón.
                dotPaint.setColor(inkColor);
                float dotR = Math.max(3.2f * density, Math.min(5.5f * density, r * 0.22f));
                canvas.drawCircle(cx + r * 0.42f, cy + r * 0.40f, dotR, dotPaint);
            }
        }
    }

    /**
     * Superposición limpia que muestra las 4 esquinas y la ranura de barra superior al arrastrar la píldora.
     */
    private final class DropZonesOverlay extends View {
        private int activeTarget = -1;
        private final Paint zoneFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint zoneStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint hintText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final String dockHint;

        DropZonesOverlay(Context context) {
            super(context);
            this.dockHint = context.getString(R.string.hud_dock_top_hint);
            zoneFill.setStyle(Paint.Style.FILL);
            zoneStroke.setStyle(Paint.Style.STROKE);
            zoneStroke.setStrokeWidth(2f * density);
            zoneStroke.setPathEffect(new DashPathEffect(new float[] { 6f * density, 5f * density }, 0f));
            hintText.setTextAlign(Paint.Align.CENTER);
            hintText.setTextSize(12f * density);
            hintText.setTypeface(Typeface.DEFAULT_BOLD);
        }

        void showTarget(int anchor) {
            this.activeTarget = anchor;
            if (getVisibility() != VISIBLE) setVisibility(VISIBLE);
            invalidate();
        }

        void hide() {
            this.activeTarget = -1;
            setVisibility(GONE);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            // Zona superior: incrustar en la barra del menú.
            float dockW = dp(170);
            float dockH = dp(40);
            float dockLeft = (w - dockW) * 0.5f;
            float dockTop = insetTop + dp(8);
            boolean topActive = (activeTarget == HardwareProfile.PILL_TOP_DOCKED);
            zoneFill.setColor(topActive ? 0xCC7A2F22 : 0x8824211E);
            zoneStroke.setColor(topActive ? HUD_LOCK_ON_BORDER : 0xAA8E857B);
            rect.set(dockLeft, dockTop, dockLeft + dockW, dockTop + dockH);
            canvas.drawRoundRect(rect, dp(18), dp(18), zoneFill);
            canvas.drawRoundRect(rect, dp(18), dp(18), zoneStroke);
            hintText.setColor(topActive ? 0xFFFFFBF6 : 0xFFD5CFC6);
            canvas.drawText(dockHint, w * 0.5f, dockTop + dockH * 0.64f, hintText);

            // 4 esquinas válidas.
            float r = dp(28);
            float lx = insetLeft + dp(16) + r;
            float rx = w - insetRight - dp(16) - r;
            float ty = insetTop + dp(62) + r;
            float by = h - insetBottom - dp(18) - r;

            drawCornerSlot(canvas, lx, ty, r, activeTarget == HardwareProfile.PILL_TOP_LEFT);
            drawCornerSlot(canvas, rx, ty, r, activeTarget == HardwareProfile.PILL_TOP_RIGHT);
            drawCornerSlot(canvas, lx, by, r, activeTarget == HardwareProfile.PILL_BOTTOM_LEFT);
            drawCornerSlot(canvas, rx, by, r, activeTarget == HardwareProfile.PILL_BOTTOM_RIGHT);
        }

        private void drawCornerSlot(Canvas canvas, float cx, float cy, float r, boolean active) {
            zoneFill.setColor(active ? 0xCC7A2F22 : 0x7724211E);
            zoneStroke.setColor(active ? HUD_LOCK_ON_BORDER : 0x998E857B);
            canvas.drawCircle(cx, cy, r, zoneFill);
            canvas.drawCircle(cx, cy, r, zoneStroke);
        }
    }

    // ---- Auxiliares de estilo opaco de alto contraste (M2) ----

    private LinearLayout.LayoutParams iconChipMargins(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(40), dp(40));
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private TextView makeHudChip(String text) {
        return makeStyledChip(text, HUD_CHIP_BG, HUD_CHIP_BORDER);
    }

    private TextView makeStyledChip(String text, int bgColor, int borderColor) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextColor(0xFFFFFBF6);
        tv.setTextSize(13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(36));
        tv.setMinWidth(dp(38));
        tv.setPadding(dp(12), dp(6), dp(12), dp(6));
        tv.setBackground(makeRoundedSurface(bgColor, borderColor, 16));
        return tv;
    }

    private TextView makeAccentChip(String text) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextColor(0xFFFFFBF6);
        tv.setTextSize(12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        tv.setBackground(makeRoundedSurface(HUD_LOCK_ON_BG, HUD_LOCK_ON_BORDER, 12));
        return tv;
    }

    private TextView makeChoiceChip(String text, boolean selected) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(13f);
        tv.setPadding(dp(12), dp(8), dp(12), dp(8));
        styleChoiceChip(tv, selected);
        return tv;
    }

    private void styleChoiceChip(TextView tv, boolean selected) {
        tv.setTextColor(selected ? 0xFFFFFBF6 : 0xFFC4BDB3);
        tv.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        tv.setBackground(makeRoundedSurface(
                selected ? HUD_PAPER_BG : 0xFF282523,
                selected ? HUD_PAPER_BORDER : 0xFF524B44,
                12));
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextColor(0xFFB5AEA4);
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(12), 0, dp(6));
        return tv;
    }

    private LinearLayout.LayoutParams chipMargins(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private GradientDrawable makeRoundedSurface(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(radiusDp));
        d.setStroke(Math.max(2, Math.round(1.3f * density)), strokeColor);
        return d;
    }

    private int dp(int v) {
        return Math.round(v * density);
    }
}
