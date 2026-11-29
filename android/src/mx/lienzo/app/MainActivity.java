package mx.lienzo.app;

import android.Manifest;
import android.app.Activity;
import android.app.LocaleManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.view.Display;
import android.view.KeyEvent;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import mx.lienzo.app.export.CanvasExporter;
import mx.lienzo.app.input.HardwareProfile;
import mx.lienzo.app.input.StylusBridge;
import mx.lienzo.app.storage.NotebookRepository;
import mx.lienzo.app.ui.CanvasWorkspaceView;
import mx.lienzo.app.ui.LibraryView;
import mx.lienzo.app.ui.OnboardingView;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.NotebookMeta;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Rect2D;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Activity única de LienzoApp v1.2 (Android 12–15 / HarmonyOS 4.x — API 31–35 puro sin AndroidX).
 *
 * - Compatible con Lenovo Yoga Tab (TB710FU, Android 15 @ 144 Hz, Lenovo Tab Pen Pro) y
 *   Huawei MatePad Pro 12.x (HarmonyOS 4.x / API 31 @ 144 Hz, HUAWEI M-Pencil 3.ª gen).
 * - Alterna entre Biblioteca estilo Panels (LibraryView), Espacio de Lienzo (CanvasWorkspaceView)
 *   y el Tour visual inicial (OnboardingView) sin duplicar ciclo de vida.
 * - Idioma ES/EN automático según el sistema, con cambio manual oculto en el menú ⋯
 *   (LocaleManager en API 33+ y Configuration/attachBaseContext en API 31–32).
 * - Gestiona portadas personalizables (foto vía SAF sin permisos, portada dibujada automática en
 *   hoja 1 o carpeta limpia Panels), exportación PNG/PDF y respaldos .lienzo.
 */
public final class MainActivity extends Activity {

    private static final int REQ_EXPORT_MEDIA = 101;
    private static final int REQ_EXPORT_BACKUP = 102;
    private static final int REQ_IMPORT_BACKUP = 103;
    private static final int REQ_RECORD_AUDIO = 104;
    private static final int REQ_PICK_COVER_PHOTO = 105;

    private static final String STATE_IN_CANVAS = "state_in_canvas";
    private static final String STATE_NOTEBOOK_ID = "state_notebook_id";
    private static final String STATE_PAGE_INDEX = "state_page_index";
    private static final String STATE_BACKUP_NB_ID = "state_backup_nb_id";
    private static final String STATE_COVER_NB_ID = "state_cover_nb_id";
    private static final String STATE_EXP_IS_PDF = "state_exp_pdf";
    private static final String STATE_EXP_VIEW_ONLY = "state_exp_view";
    private static final String STATE_EXP_TMPL = "state_exp_tmpl";
    private static final String STATE_EXP_LIGHT = "state_exp_light";

    private FrameLayout root;
    private HardwareProfile hardwareProfile;
    private NotebookRepository repository;
    private StylusBridge stylusBridge;
    private LibraryView libraryView;
    private CanvasWorkspaceView workspaceView;
    private OnboardingView onboardingView;

    private final ExecutorService exportExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lienzo-export");
        t.setDaemon(true);
        return t;
    });

    private boolean inCanvasMode = false;
    private NotebookMeta activeNotebook;
    private int activePageIndex = 0;
    private PageModel activePage;

    // Metadatos SAF pendientes (persistidos en onSaveInstanceState).
    private UUID pendingBackupNotebookId;
    private UUID pendingCoverNotebookId;
    private CanvasExporter.Options pendingExportOptions;
    private boolean mediaExportInProgress;
    private boolean resumed;
    private Intent pendingExportShare;

    @Override
    protected void attachBaseContext(Context newBase) {
        // En API 31–32 (HarmonyOS 4.x / Android 12) aplicamos override manual si el usuario cambió ES/EN en ⋯.
        // Si está vacío, Android usa automáticamente el idioma del dispositivo.
        if (Build.VERSION.SDK_INT < 33) {
            String lang = HardwareProfile.readLanguageOverrideSafe(newBase);
            if ("es".equals(lang) || "en".equals(lang)) {
                Locale locale = "es".equals(lang) ? Locale.forLanguageTag("es") : Locale.ENGLISH;
                Locale.setDefault(locale);
                Configuration cfg = new Configuration(newBase.getResources().getConfiguration());
                cfg.setLocale(locale);
                super.attachBaseContext(newBase.createConfigurationContext(cfg));
                return;
            }
        }
        super.attachBaseContext(newBase);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestHighestRefreshRateAtNativeResolution();

        this.hardwareProfile = new HardwareProfile(this);
        this.repository = new NotebookRepository(this);
        this.stylusBridge = new StylusBridge(hardwareProfile, sourceTag -> {
            if (inCanvasMode && workspaceView != null) {
                runOnUiThread(() -> workspaceView.getCanvasView().toggleEraserIntent());
            }
        });

        this.root = new FrameLayout(this);
        root.setBackgroundColor(Enums.ThemeId.CHARCOAL_DARK.backgroundArgb);
        setContentView(root);

        this.libraryView = new LibraryView(this, new LibraryView.LibraryListener() {
            @Override
            public void onOpenNotebook(NotebookMeta meta) {
                openNotebook(meta, 0);
            }

            @Override
            public void onCreateNotebook(
                    String title, Enums.ThemeId theme, Enums.TemplateType template, Enums.CoverMode coverChoice) {
                NotebookMeta created = repository.createNotebook(title, theme, template, coverChoice);
                if (coverChoice == Enums.CoverMode.PHOTO) {
                    reloadLibrary();
                    launchCoverPhotoPickerSaf(created);
                } else {
                    openNotebook(created, 0);
                    if (coverChoice == Enums.CoverMode.DRAWN) {
                        toast(getString(R.string.notice_cover_sheet_hint));
                    }
                }
            }

            @Override
            public void onRenameNotebook(NotebookMeta meta, String newTitle) {
                repository.renameNotebook(meta, newTitle);
                reloadLibrary();
            }

            @Override
            public void onDeleteNotebook(NotebookMeta meta) {
                libraryView.invalidateCover(meta.notebookId);
                repository.deleteNotebook(meta.notebookId);
                reloadLibrary();
            }

            @Override
            public void onExportBackup(NotebookMeta meta) {
                launchBackupExportSaf(meta);
            }

            @Override
            public void onImportBackup() {
                launchBackupImportSaf();
            }

            @Override
            public void onPickCoverPhoto(NotebookMeta meta) {
                launchCoverPhotoPickerSaf(meta);
            }

            @Override
            public void onClearCover(NotebookMeta meta) {
                repository.clearCover(meta);
                libraryView.invalidateCover(meta.notebookId);
                reloadLibrary();
                toast(getString(R.string.notice_cover_cleared));
            }

            @Override
            public void onOpenPenSetup() {
                workspaceView.showCalibratorDialog();
            }

            @Override
            public void onToggleLanguage() {
                toggleAppLanguage();
            }

            @Override
            public void onOpenGuide() {
                showOnboardingGuide();
            }

            @Override
            public File resolveCoverFile(UUID notebookId, boolean usePagePreview) {
                return usePagePreview ? repository.getPagePreviewFile(notebookId) : repository.getCoverFile(notebookId);
            }
        });

        this.workspaceView = new CanvasWorkspaceView(this, hardwareProfile, stylusBridge, new CanvasWorkspaceView.HostActions() {
            @Override
            public void onBackToLibrary() {
                saveActivePageIfNeeded();
                captureCoverIfEligible(false, false);
                showLibrary();
            }

            @Override
            public void onSelectPage(int pageIndex) {
                if (activeNotebook == null || pageIndex == activePageIndex) return;
                saveActivePageIfNeeded();
                captureCoverIfEligible(false, false);
                loadPageAtIndex(pageIndex);
            }

            @Override
            public void onAddPage() {
                if (activeNotebook == null) return;
                saveActivePageIfNeeded();
                captureCoverIfEligible(false, false);
                repository.addPage(activeNotebook, activePage);
                loadPageAtIndex(activeNotebook.pageOrder.size() - 1);
            }

            @Override
            public void onDeletePage(int pageIndex) {
                if (activeNotebook == null) return;
                if (activeNotebook.pageOrder.size() <= 1) {
                    toast(getString(R.string.notice_cannot_delete_last_page));
                    return;
                }
                UUID targetId = activeNotebook.pageOrder.get(pageIndex);
                if (repository.deletePage(activeNotebook, targetId)) {
                    int nextIdx = Math.min(pageIndex, activeNotebook.pageOrder.size() - 1);
                    loadPageAtIndex(nextIdx);
                }
            }

            @Override
            public void onSavePageNow() {
                saveActivePageIfNeeded();
            }

            @Override
            public void onRequestExport(CanvasExporter.Options options) {
                launchMediaExport(options);
            }

            @Override
            public void onRequestBackupNotebook() {
                if (activeNotebook != null) {
                    saveActivePageIfNeeded();
                    launchBackupExportSaf(activeNotebook);
                }
            }

            @Override
            public void onThemeChanged(Enums.ThemeId theme) {
                updateSystemBarsAppearance(theme != null && !theme.isDark());
            }

            @Override
            public void onRequestMicrophonePermission() {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                    workspaceView.onMicrophonePermissionResult(true);
                } else {
                    requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, REQ_RECORD_AUDIO);
                }
            }

            @Override
            public void onToggleLanguage() {
                toggleAppLanguage();
            }

            @Override
            public void onOpenGuide() {
                showOnboardingGuide();
            }

            @Override
            public void onSaveDrawnCoverNow() {
                saveActivePageIfNeeded();
                captureCoverIfEligible(true, true);
            }
        });

        this.onboardingView = new OnboardingView(this, () -> {
            hardwareProfile.setOnboardingSeen(true);
            onboardingView.setVisibility(FrameLayout.GONE);
        });

        root.addView(libraryView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(workspaceView, new FrameLayout.LayoutParams(-1, -1));
        root.addView(onboardingView, new FrameLayout.LayoutParams(-1, -1));
        workspaceView.setVisibility(FrameLayout.GONE);
        onboardingView.setVisibility(FrameLayout.GONE);

        // Manejo edge-to-edge + IME para no tapar el compositor de texto/voz ni el tour inicial.
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsets.Type.ime());
            libraryView.applySafeInsets(safe.left, safe.top, safe.right, safe.bottom);
            workspaceView.applySafeInsets(safe.left, safe.top, safe.right, Math.max(safe.bottom, ime.bottom));
            onboardingView.applySafeInsets(safe.left, safe.top, safe.right, safe.bottom);
            return WindowInsets.CONSUMED;
        });
        getWindow().setDecorFitsSystemWindows(false);
        updateSystemBarsAppearance(false);
        applyImmersiveNavigationBar();

        // Navegación Atrás predictiva nativa (API 33+) con respaldo onBackPressed() para API 31–32.
        if (Build.VERSION.SDK_INT >= 33) {
            Api33Back.register(this, this::handleBackNavigation);
        }

        // Garantizar que el usuario tenga una libreta de bienvenida en el primer arranque.
        List<NotebookMeta> existing = repository.listNotebooks();
        if (existing.isEmpty()) {
            repository.createNotebook(getString(R.string.default_notebook_title),
                    Enums.ThemeId.CHARCOAL_DARK, Enums.TemplateType.KANJI_GRID, Enums.CoverMode.NONE);
        }

        // Restaurar contexto activo (p. ej. tras cambiar idioma ES/EN o volver de SAF).
        if (savedInstanceState != null) {
            String backupIdStr = savedInstanceState.getString(STATE_BACKUP_NB_ID);
            if (backupIdStr != null) {
                try { pendingBackupNotebookId = UUID.fromString(backupIdStr); } catch (IllegalArgumentException ignored) {}
            }
            String coverIdStr = savedInstanceState.getString(STATE_COVER_NB_ID);
            if (coverIdStr != null) {
                try { pendingCoverNotebookId = UUID.fromString(coverIdStr); } catch (IllegalArgumentException ignored) {}
            }
            if (savedInstanceState.containsKey(STATE_EXP_IS_PDF)) {
                pendingExportOptions = new CanvasExporter.Options(
                        savedInstanceState.getBoolean(STATE_EXP_IS_PDF),
                        savedInstanceState.getBoolean(STATE_EXP_VIEW_ONLY),
                        savedInstanceState.getBoolean(STATE_EXP_TMPL),
                        savedInstanceState.getBoolean(STATE_EXP_LIGHT));
            }
            boolean restoreCanvas = savedInstanceState.getBoolean(STATE_IN_CANVAS, false);
            String nbIdStr = savedInstanceState.getString(STATE_NOTEBOOK_ID);
            int restoredPageIdx = savedInstanceState.getInt(STATE_PAGE_INDEX, 0);
            if (restoreCanvas && nbIdStr != null) {
                for (NotebookMeta m : repository.listNotebooks()) {
                    if (m.notebookId.toString().equals(nbIdStr)) {
                        openNotebook(m, restoredPageIdx);
                        return;
                    }
                }
            }
        }
        showLibrary();

        // Mostrar el tour visual de atajos automáticamente en el primer arranque.
        if (savedInstanceState == null && !hardwareProfile.isOnboardingSeen()) {
            showOnboardingGuide();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_IN_CANVAS, inCanvasMode);
        if (activeNotebook != null) {
            outState.putString(STATE_NOTEBOOK_ID, activeNotebook.notebookId.toString());
            outState.putInt(STATE_PAGE_INDEX, activePageIndex);
        }
        if (pendingBackupNotebookId != null) {
            outState.putString(STATE_BACKUP_NB_ID, pendingBackupNotebookId.toString());
        }
        if (pendingCoverNotebookId != null) {
            outState.putString(STATE_COVER_NB_ID, pendingCoverNotebookId.toString());
        }
        if (pendingExportOptions != null) {
            outState.putBoolean(STATE_EXP_IS_PDF, pendingExportOptions.isPdf);
            outState.putBoolean(STATE_EXP_VIEW_ONLY, pendingExportOptions.exportCurrentViewOnly);
            outState.putBoolean(STATE_EXP_TMPL, pendingExportOptions.includeTemplate);
            outState.putBoolean(STATE_EXP_LIGHT, pendingExportOptions.printableLightBackground);
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        // Respaldo obligatorio para API 31–32 (HarmonyOS 4.x / Huawei MatePad Pro 12.x).
        if (Build.VERSION.SDK_INT < 33) {
            handleBackNavigation();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (stylusBridge != null && stylusBridge.handleKeyEvent(event)) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        applyImmersiveNavigationBar();
        showPendingExportShare();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveNavigationBar();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (workspaceView != null) {
            workspaceView.stopVoiceDictation();
        }
        saveActivePageIfNeeded();
        captureCoverIfEligible(false, false);
        super.onPause();
    }

    @Override
    protected void onStop() {
        saveActivePageIfNeeded();
        repository.flushBlocking(1500L);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (workspaceView != null) {
            workspaceView.destroyVoiceDictation();
        }
        super.onDestroy();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO && workspaceView != null) {
            boolean granted = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            workspaceView.onMicrophonePermissionResult(granted);
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            if (workspaceView != null) {
                workspaceView.getCanvasView().clearRenderCache();
            }
            if (libraryView != null) {
                libraryView.clearCoverCache();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            pendingExportOptions = null;
            pendingBackupNotebookId = null;
            pendingCoverNotebookId = null;
            return;
        }
        Uri uri = data.getData();

        if (requestCode == REQ_EXPORT_MEDIA && pendingExportOptions != null && activePage != null) {
            final CanvasExporter.Options opts = pendingExportOptions;
            pendingExportOptions = null;
            saveMediaExport(opts, uri, null);
        } else if (requestCode == REQ_EXPORT_BACKUP && pendingBackupNotebookId != null) {
            final UUID nbId = pendingBackupNotebookId;
            pendingBackupNotebookId = null;
            exportExecutor.submit(() -> {
                try {
                    repository.exportNotebookBackup(nbId, uri);
                    runOnUiThread(() -> toast(getString(R.string.notice_backup_saved)));
                } catch (IOException e) {
                    runOnUiThread(() -> toast(getString(R.string.notice_backup_failed)));
                }
            });
        } else if (requestCode == REQ_IMPORT_BACKUP) {
            exportExecutor.submit(() -> {
                try {
                    repository.importNotebookBackup(uri);
                    runOnUiThread(() -> {
                        reloadLibrary();
                        toast(getString(R.string.notice_backup_imported));
                    });
                } catch (IOException e) {
                    runOnUiThread(() -> toast(getString(R.string.notice_backup_failed)));
                }
            });
        } else if (requestCode == REQ_PICK_COVER_PHOTO && pendingCoverNotebookId != null) {
            final UUID targetId = pendingCoverNotebookId;
            pendingCoverNotebookId = null;
            exportExecutor.submit(() -> {
                NotebookMeta target = findNotebookById(targetId);
                if (target == null) return;
                try {
                    repository.saveCoverPhotoFromUri(target, uri);
                    runOnUiThread(() -> {
                        libraryView.invalidateCover(targetId);
                        reloadLibrary();
                        toast(getString(R.string.notice_cover_saved));
                    });
                } catch (IOException | OutOfMemoryError e) {
                    android.util.Log.e("LienzoCover", "Fallo al aplicar foto de portada", e);
                    runOnUiThread(() -> toast(getString(R.string.notice_cover_failed)));
                }
            });
        }
    }

    // ---- Navegación interna y portadas ----

    private void showOnboardingGuide() {
        if (onboardingView != null) {
            onboardingView.resetToFirstSlide();
            onboardingView.setVisibility(FrameLayout.VISIBLE);
            onboardingView.bringToFront();
        }
    }

    private void showLibrary() {
        inCanvasMode = false;
        activeNotebook = null;
        activePage = null;
        workspaceView.setVisibility(FrameLayout.GONE);
        libraryView.setVisibility(FrameLayout.VISIBLE);
        updateSystemBarsAppearance(false);
        applyImmersiveNavigationBar();
        reloadLibrary();
    }

    private void reloadLibrary() {
        libraryView.setNotebooks(repository.listNotebooks());
    }

    private NotebookMeta findNotebookById(UUID id) {
        if (id == null) return null;
        for (NotebookMeta m : repository.listNotebooks()) {
            if (id.equals(m.notebookId)) return m;
        }
        return null;
    }

    private void openNotebook(NotebookMeta meta, int pageIndex) {
        this.activeNotebook = meta;
        this.inCanvasMode = true;
        libraryView.setVisibility(FrameLayout.GONE);
        workspaceView.setVisibility(FrameLayout.VISIBLE);
        applyImmersiveNavigationBar();
        loadPageAtIndex(pageIndex);
    }

    private void loadPageAtIndex(int index) {
        if (activeNotebook == null || activeNotebook.pageOrder.isEmpty()) return;
        int safeIdx = Math.max(0, Math.min(index, activeNotebook.pageOrder.size() - 1));
        this.activePageIndex = safeIdx;
        UUID pageId = activeNotebook.pageOrder.get(safeIdx);
        NotebookRepository.PageLoadResult res = repository.loadPage(activeNotebook.notebookId, pageId);
        this.activePage = res.page;
        workspaceView.bindNotebookPage(activeNotebook, activePage, safeIdx);
        if (res.recoveredCorrupted) {
            toast(getString(R.string.notice_page_recovered));
        }
    }

    private void saveActivePageIfNeeded() {
        if (activeNotebook != null && activePage != null) {
            workspaceView.getCanvasView().flushPendingAutosaveCallback();
            repository.savePageAsync(activeNotebook, activePage);
        }
    }

    /**
     * Captura la página actual como portada 3:4 dibujada (cover.jpg) en hilo de fondo.
     * - En modo automático (forceCurrentPage=false): solo actúa sobre la hoja 1 de libretas con
     *   hoja libre de portada (dedicatedCoverPage) si tiene contenido real y no tiene foto elegida.
     * - Si el usuario dejó la hoja 1 en blanco y se brincó a escribir, no crea portada y mantiene
     *   la carpeta minimalista limpia estilo Panels.
     */
    private void captureCoverIfEligible(boolean forceCurrentPage, boolean showToast) {
        if (activeNotebook == null || activePage == null) return;
        boolean usePagePreview = !forceCurrentPage && !activeNotebook.dedicatedCoverPage
                && (activeNotebook.coverMode == null || activeNotebook.coverMode == Enums.CoverMode.NONE);
        if (!forceCurrentPage) {
            if (activePageIndex != 0 || (!activeNotebook.dedicatedCoverPage && !usePagePreview)) return;
            if (activeNotebook.coverMode == Enums.CoverMode.PHOTO) return;
            if (!usePagePreview && activePage.isEmpty()) return;
        } else if (activePage.isEmpty()) {
            if (showToast) toast(getString(R.string.notice_cover_page_empty));
            return;
        }

        final NotebookMeta targetMeta = activeNotebook;
        final PageModel snap = CanvasExporter.snapshotPage(activePage);
        exportExecutor.submit(() -> {
            boolean saved = usePagePreview ? repository.updatePagePreview(targetMeta.notebookId, snap)
                    : repository.saveDrawnCoverFromPage(targetMeta, snap);
            if (saved) {
                runOnUiThread(() -> {
                    libraryView.invalidateCover(targetMeta.notebookId);
                    if (!inCanvasMode) {
                        reloadLibrary();
                    }
                    if (showToast) {
                        toast(getString(R.string.notice_cover_saved));
                    }
                });
            }
        });
    }

    private void handleBackNavigation() {
        if (onboardingView != null && onboardingView.getVisibility() == FrameLayout.VISIBLE) {
            hardwareProfile.setOnboardingSeen(true);
            onboardingView.setVisibility(FrameLayout.GONE);
            return;
        }
        if (inCanvasMode) {
            if (workspaceView.handleBackPress()) {
                return;
            }
            saveActivePageIfNeeded();
            captureCoverIfEligible(false, false);
            showLibrary();
        } else {
            finish();
        }
    }

    // ---- SAF, idioma ES/EN automático/manual y pantalla 144 Hz ----

    private void launchMediaExport(CanvasExporter.Options options) {
        if (activePage == null) return;
        if (mediaExportInProgress || pendingExportOptions != null) {
            toast(getString(R.string.notice_export_in_progress));
            return;
        }
        String baseName = sanitizeFileName(activeNotebook != null ? activeNotebook.title : "Lienzo")
                + "-p" + (activePageIndex + 1) + (options.isPdf ? ".pdf" : ".png");
        if (!options.isPdf) {
            saveMediaExport(options, null, baseName);
            return;
        }
        pendingExportOptions = options;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/pdf")
                .putExtra(Intent.EXTRA_TITLE, baseName);
        try {
            startActivityForResult(intent, REQ_EXPORT_MEDIA);
        } catch (ActivityNotFoundException ignored) {
            pendingExportOptions = null;
            toast(getString(R.string.notice_export_failed));
        }
    }

    private void saveMediaExport(CanvasExporter.Options options, Uri document, String galleryName) {
        final PageModel pageSnap = CanvasExporter.snapshotPage(activePage);
        final Rect2D viewRect = workspaceView.getCanvasView().getCurrentViewWorldRect();
        mediaExportInProgress = true;
        exportExecutor.submit(() -> {
            try {
                if (options.isPdf) {
                    CanvasExporter.ExportOutcome outcome = CanvasExporter.exportSnapshotToUri(
                            this, pageSnap, viewRect, options, document);
                    runOnUiThread(() -> onMediaExportSaved(document, "application/pdf", outcome));
                } else {
                    CanvasExporter.GalleryExport result = CanvasExporter.exportPngToGallery(
                            this, pageSnap, viewRect, options, galleryName);
                    runOnUiThread(() -> onMediaExportSaved(result.uri, "image/png", result.outcome));
                }
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                android.util.Log.e("LienzoExport", "Fallo al exportar página", e);
                runOnUiThread(() -> {
                    mediaExportInProgress = false;
                    if (!isFinishing() && !isDestroyed()) toast(getString(R.string.notice_export_failed));
                });
            }
        });
    }

    private void onMediaExportSaved(Uri uri, String mimeType, CanvasExporter.ExportOutcome outcome) {
        mediaExportInProgress = false;
        if (isFinishing() || isDestroyed()) return;
        toast(getString(outcome.scaledDown ? R.string.notice_export_scaled : R.string.notice_export_saved));
        pendingExportShare = new Intent(Intent.ACTION_SEND)
                .setType(mimeType)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        pendingExportShare.setClipData(ClipData.newRawUri(null, uri));
        showPendingExportShare();
    }

    private void showPendingExportShare() {
        if (!resumed || pendingExportShare == null || isFinishing() || isDestroyed()) return;
        Intent share = pendingExportShare;
        pendingExportShare = null;
        try {
            startActivity(Intent.createChooser(share, getString(R.string.export_share)));
        } catch (ActivityNotFoundException | SecurityException e) {
            toast(getString(R.string.notice_export_share_unavailable));
        }
    }

    private void launchBackupExportSaf(NotebookMeta meta) {
        this.pendingBackupNotebookId = meta.notebookId;
        String fileName = sanitizeFileName(meta.title) + ".lienzo";
        // Usar application/octet-stream evita que Android fuerce extensión .zip automáticamente.
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, fileName);
        try {
            startActivityForResult(intent, REQ_EXPORT_BACKUP);
        } catch (ActivityNotFoundException ignored) {
            pendingBackupNotebookId = null;
            toast(getString(R.string.notice_backup_failed));
        }
    }

    private void launchBackupImportSaf() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try {
            startActivityForResult(intent, REQ_IMPORT_BACKUP);
        } catch (ActivityNotFoundException ignored) {
            toast(getString(R.string.notice_backup_failed));
        }
    }

    private void launchCoverPhotoPickerSaf(NotebookMeta meta) {
        if (meta == null) return;
        this.pendingCoverNotebookId = meta.notebookId;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*");
        try {
            startActivityForResult(intent, REQ_PICK_COVER_PHOTO);
        } catch (ActivityNotFoundException ignored) {
            pendingCoverNotebookId = null;
            toast(getString(R.string.notice_cover_failed));
        }
    }

    private void toggleAppLanguage() {
        Locale current = getResources().getConfiguration().getLocales().get(0);
        boolean isSpanish = current != null && "es".equalsIgnoreCase(current.getLanguage());
        Locale target = isSpanish ? Locale.ENGLISH : Locale.forLanguageTag("es");
        String code = isSpanish ? "en" : "es";

        hardwareProfile.setLanguageOverride(code);
        if (Build.VERSION.SDK_INT >= 33) {
            Api33Locale.apply(this, target);
            toast(getString(R.string.notice_language_changed));
        } else {
            toast(getString(R.string.notice_language_changed));
            recreate();
        }
    }

    /**
     * Solicita el modo de pantalla con mayor frecuencia de refresco (144 Hz en Yoga Tab y MatePad Pro)
     * filtrando estrictamente por la resolución física actual.
     */
    private void requestHighestRefreshRateAtNativeResolution() {
        Display display = getDisplay();
        if (display == null) return;
        Display.Mode current = display.getMode();
        if (current == null) return;
        Display.Mode best = current;
        for (Display.Mode m : display.getSupportedModes()) {
            if (m.getPhysicalWidth() == current.getPhysicalWidth()
                    && m.getPhysicalHeight() == current.getPhysicalHeight()
                    && m.getRefreshRate() > best.getRefreshRate()) {
                best = m;
            }
        }
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.preferredDisplayModeId = best.getModeId();
        getWindow().setAttributes(lp);
    }

    private void updateSystemBarsAppearance(boolean lightBackground) {
        WindowInsetsController ctrl = getWindow().getInsetsController();
        if (ctrl == null) return;
        int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        ctrl.setSystemBarsAppearance(lightBackground ? flags : 0, flags);
    }

    /**
     * Oculta las barras del sistema en modo inmersivo transitorio:
     * - Dentro del lienzo (inCanvasMode=true) oculta systemBars() completas (barra inferior de tareas/apps
     *   + barra superior) para exigir un deslizamiento intencional y evitar que el antebrazo en modo vertical
     *   active accidentalmente la barra inferior.
     * - En Biblioteca oculta solo navigationBars().
     */
    private void applyImmersiveNavigationBar() {
        WindowInsetsController ctrl = getWindow().getInsetsController();
        if (ctrl == null) return;
        ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        if (inCanvasMode) {
            ctrl.hide(WindowInsets.Type.systemBars());
        } else {
            ctrl.show(WindowInsets.Type.statusBars());
            ctrl.hide(WindowInsets.Type.navigationBars());
        }
    }

    private static String sanitizeFileName(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "Lienzo";
        String cleaned = raw.trim().replaceAll("[^a-zA-Z0-9\\-_ ]", "_");
        return cleaned.length() > 40 ? cleaned.substring(0, 40) : cleaned;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /** Envoltorio seguro de LocaleManager (API 33+) para evitar NoClassDefFoundError en API 31–32. */
    private static final class Api33Locale {
        static void apply(Activity activity, Locale target) {
            LocaleManager lm = activity.getSystemService(LocaleManager.class);
            if (lm != null) {
                lm.setApplicationLocales(new LocaleList(target));
            }
        }
    }

    /** Envoltorio seguro de OnBackInvokedDispatcher (API 33+) para evitar NoClassDefFoundError en API 31–32. */
    private static final class Api33Back {
        static void register(Activity activity, Runnable onBack) {
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, onBack::run);
        }
    }
}
