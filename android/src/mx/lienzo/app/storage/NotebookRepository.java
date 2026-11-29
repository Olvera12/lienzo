package mx.lienzo.app.storage;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.AtomicFile;
import android.util.JsonReader;
import android.util.JsonWriter;
import android.util.Log;

import mx.lienzo.app.render.StrokeCanvasRenderer;
import mx.lienzo.app.render.TemplateRenderer;
import mx.lienzo.core.engine.WorldCamera;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.NotebookMeta;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;
import mx.lienzo.core.storage.LienzoBinaryCodec;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Repositorio local crash-safe y gestor de respaldos portables .lienzo (vía SAF).
 *
 * - Usa android.util.AtomicFile (nativo de android.jar) para manifest.json, meta.json y elements.bin,
 *   eliminando ventanas de corrupción o pérdida de datos ante cierres inesperados.
 * - Usa android.util.JsonReader/JsonWriter para metadatos JSON y LienzoBinaryCodec (LNZ1 + CRC32)
 *   para geometría de trazos sin doble compresión (compresión solo en el ZIP .lienzo).
 * - Valida estrictamente Zip-Slip (canonicalPath + File.separator), máximo de entradas (<= 256),
 *   límite de descompresión en streaming (<= 50 MB) y UUIDv4 en importaciones externas.
 */
public final class NotebookRepository {

    public static final int FORMAT_MAJOR = 1;
    public static final int FORMAT_MINOR = 1;
    public static final int MIN_READER_VERSION = 1;

    private static final int MAX_ZIP_ENTRIES = 256;
    private static final long MAX_ZIP_UNCOMPRESSED_BYTES = 50L * 1024L * 1024L;
    private static final String PUBLIC_NOTES_RELATIVE_PATH = Environment.DIRECTORY_DOCUMENTS + "/Lienzo/";

    public static final class PageLoadResult {
        public final PageModel page;
        public final boolean recoveredCorrupted;

        public PageLoadResult(PageModel page, boolean recoveredCorrupted) {
            this.page = page;
            this.recoveredCorrupted = recoveredCorrupted;
        }
    }

    private final Context appContext;
    private final File notebooksRoot;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "lienzo-storage-io");
        t.setDaemon(true);
        return t;
    });

    public NotebookRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.notebooksRoot = new File(appContext.getFilesDir(), "notebooks");
        if (!notebooksRoot.exists()) {
            notebooksRoot.mkdirs();
        }
        // Sincronizar en segundo plano la carpeta local visible Documentos/Lienzo/ al iniciar la app.
        ioExecutor.submit(this::syncAllNotebooksToPublicFolderSafe);
    }

    /** Lista todas las libretas válidas ordenadas de más reciente a más antigua. */
    public List<NotebookMeta> listNotebooks() {
        List<NotebookMeta> list = new ArrayList<>();
        File[] dirs = notebooksRoot.listFiles();
        if (dirs == null) return list;
        for (File dir : dirs) {
            if (!dir.isDirectory()) continue;
            UUID parsedId = tryParseUuid(dir.getName());
            if (parsedId == null) continue;
            NotebookMeta meta = readManifestOrRecover(dir, parsedId);
            if (meta != null) {
                list.add(meta);
            }
        }
        list.sort(Comparator.comparingLong((NotebookMeta m) -> m.updatedAtMs).reversed());
        return list;
    }

    private static final int COVER_WIDTH_PX = 540;
    private static final int COVER_HEIGHT_PX = 720;

    /** Crea una nueva libreta estándar sin hoja de portada dedicada. */
    public NotebookMeta createNotebook(String title, Enums.ThemeId initialTheme, Enums.TemplateType initialTemplate) {
        return createNotebook(title, initialTheme, initialTemplate, Enums.CoverMode.NONE);
    }

    /**
     * Crea una nueva libreta con soporte opcional de hoja libre para portada dibujada (v1.2).
     * - Si coverChoice == DRAWN: crea página 1 en blanco dedicada a portada + página 2 con la plantilla
     *   elegida. Mientras la página 1 esté vacía, coverMode permanece NONE (carpeta limpia estilo Panels);
     *   en cuanto el usuario dibuje en ella, se captura automáticamente como portada.
     * - Si coverChoice == PHOTO o NONE: crea una sola página con la plantilla elegida y coverMode = NONE
     *   (si el usuario elige foto a continuación, saveCoverPhotoFromUri lo cambia a PHOTO).
     */
    public NotebookMeta createNotebook(
            String title,
            Enums.ThemeId initialTheme,
            Enums.TemplateType initialTemplate,
            Enums.CoverMode coverChoice) {
        long now = System.currentTimeMillis();
        UUID nbId = UUID.randomUUID();
        boolean withBlankCover = (coverChoice == Enums.CoverMode.DRAWN);

        List<UUID> pageIds = new ArrayList<>();
        UUID firstPageId = UUID.randomUUID();
        pageIds.add(firstPageId);
        UUID secondPageId = null;
        if (withBlankCover) {
            secondPageId = UUID.randomUUID();
            pageIds.add(secondPageId);
        }

        NotebookMeta meta = new NotebookMeta(nbId, title, now, now, pageIds);
        meta.coverTheme = initialTheme;
        meta.coverTemplate = initialTemplate;
        meta.coverMode = Enums.CoverMode.NONE;
        meta.dedicatedCoverPage = withBlankCover;

        PageModel firstPage = new PageModel(firstPageId);
        firstPage.theme = initialTheme;
        firstPage.template = withBlankCover ? Enums.TemplateType.BLANK : initialTemplate;
        firstPage.metaDirty = true;
        firstPage.elementsDirty = true;

        writeManifestAtomic(nbId, meta);
        writePageMetaAtomic(nbId, firstPage);
        writePageElementsAtomic(nbId, firstPage.pageId, List.of());

        if (secondPageId != null) {
            PageModel secondPage = new PageModel(secondPageId);
            secondPage.theme = initialTheme;
            secondPage.template = initialTemplate;
            secondPage.metaDirty = true;
            secondPage.elementsDirty = true;
            writePageMetaAtomic(nbId, secondPage);
            writePageElementsAtomic(nbId, secondPage.pageId, List.of());
        }
        final UUID createdId = meta.notebookId;
        final String createdTitle = meta.title;
        ioExecutor.submit(() -> syncNotebookToPublicFolderSafe(createdId, createdTitle));
        return meta;
    }

    /** Devuelve el archivo local cover.jpg de una libreta (puede no existir si no tiene portada). */
    public File getCoverFile(UUID notebookId) {
        return new File(notebookDir(notebookId), "cover.jpg");
    }

    /**
     * Importa una fotografía del dispositivo vía SAF (cero permisos de almacenamiento),
     * la decodifica con submuestreo seguro, la recorta a proporción vertical 3:4 (540×720 px)
     * y la guarda atómicamente como cover.jpg.
     */
    public boolean saveCoverPhotoFromUri(NotebookMeta meta, Uri photoUri) throws IOException {
        if (meta == null || photoUri == null) return false;

        // 1. Leer solo dimensiones para evitar OutOfMemoryError con fotos de alta resolución.
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream probe = appContext.getContentResolver().openInputStream(photoUri)) {
            if (probe == null) throw new IOException("No se pudo abrir la imagen SAF.");
            BitmapFactory.decodeStream(probe, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new IOException("Imagen no válida o corrupta.");
        }

        int sample = 1;
        while ((bounds.outWidth / (sample * 2)) >= COVER_WIDTH_PX
                && (bounds.outHeight / (sample * 2)) >= COVER_HEIGHT_PX) {
            sample *= 2;
        }

        BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
        decodeOpts.inSampleSize = sample;
        decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded;
        try (InputStream in = appContext.getContentResolver().openInputStream(photoUri)) {
            if (in == null) throw new IOException("No se pudo leer la imagen SAF.");
            decoded = BitmapFactory.decodeStream(in, null, decodeOpts);
        }
        if (decoded == null) {
            throw new IOException("No se pudo decodificar la imagen seleccionada.");
        }

        Bitmap cropped = cropToCoverAspect(decoded);
        if (cropped != decoded) {
            decoded.recycle();
        }
        try {
            writeCoverBitmapAtomic(meta.notebookId, cropped);
        } finally {
            cropped.recycle();
        }

        meta.coverMode = Enums.CoverMode.PHOTO;
        meta.updatedAtMs = System.currentTimeMillis();
        writeManifestAtomic(meta.notebookId, meta);
        return true;
    }

    /**
     * Renderiza una instantánea de página dibujada (PageModel) en una portada vertical 3:4
     * (540×720 px) y la guarda atómicamente como cover.jpg.
     * Si la página está vacía, no genera portada (mantiene estética de carpeta limpia Panels).
     */
    public boolean saveDrawnCoverFromPage(NotebookMeta meta, PageModel pageSnap) {
        if (meta == null || !renderCoverFromPage(getCoverFile(meta.notebookId), pageSnap)) {
            return false;
        }
        meta.coverMode = Enums.CoverMode.DRAWN;
        meta.updatedAtMs = System.currentTimeMillis();
        writeManifestAtomic(meta.notebookId, meta);
        return true;
    }

    public File getPagePreviewFile(UUID notebookId) {
        return new File(notebookDir(notebookId), "page-preview.jpg");
    }

    public boolean updatePagePreview(UUID notebookId, PageModel pageSnap) {
        File file = getPagePreviewFile(notebookId);
        if (pageSnap.isEmpty()) {
            boolean existed = file.isFile();
            new AtomicFile(file).delete();
            return existed;
        }
        return renderCoverFromPage(file, pageSnap);
    }

    private boolean renderCoverFromPage(File destination, PageModel pageSnap) {
        if (pageSnap == null || pageSnap.isEmpty()) {
            return false;
        }
        Rect2D bounds = pageSnap.computeContentBounds().inflated(28.0);
        double contentW = Math.max(96.0, bounds.width());
        double contentH = Math.max(96.0, bounds.height());

        // Ajustar el área de contenido centrada dentro de la relación 3:4 (540×720 px).
        double targetAspect = (double) COVER_WIDTH_PX / (double) COVER_HEIGHT_PX;
        double currentAspect = contentW / contentH;
        double frameW = contentW;
        double frameH = contentH;
        if (currentAspect > targetAspect) {
            frameH = contentW / targetAspect;
        } else {
            frameW = contentH * targetAspect;
        }
        double cx = (bounds.minX + bounds.maxX) * 0.5;
        double cy = (bounds.minY + bounds.maxY) * 0.5;
        double minX = cx - frameW * 0.5;
        double minY = cy - frameH * 0.5;

        double pxPerPt = COVER_WIDTH_PX / frameW;
        WorldCamera cam = new WorldCamera();
        cam.setExactExportScale(pxPerPt);
        cam.setState(minX, minY, 1.0);

        Bitmap bmp = Bitmap.createBitmap(COVER_WIDTH_PX, COVER_HEIGHT_PX, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bmp);
            StrokeCanvasRenderer renderer = new StrokeCanvasRenderer();
            TemplateRenderer templateRenderer = new TemplateRenderer();
            boolean showTmpl = pageSnap.template != Enums.TemplateType.BLANK;
            renderer.renderPage(canvas, pageSnap, cam, templateRenderer,
                    COVER_WIDTH_PX, COVER_HEIGHT_PX, showTmpl, false, null, 0f, 0f, false);
            writeCoverBitmapAtomic(destination, bmp);
        } catch (IOException e) {
            Log.e("LienzoStorage", "Error al renderizar portada en " + destination, e);
            return false;
        } finally {
            bmp.recycle();
        }

        return true;
    }

    /** Elimina la portada personalizada de una libreta y la devuelve al estilo carpeta limpia Panels. */
    public void clearCover(NotebookMeta meta) {
        if (meta == null) return;
        File cover = getCoverFile(meta.notebookId);
        if (cover.exists()) {
            cover.delete();
        }
        meta.coverMode = Enums.CoverMode.NONE;
        meta.updatedAtMs = System.currentTimeMillis();
        ioExecutor.submit(() -> writeManifestAtomic(meta.notebookId, meta));
    }

    /** Recorta al centro y escala un Bitmap a 540×720 px (relación vertical 3:4 tipo Panels). */
    private static Bitmap cropToCoverAspect(Bitmap src) {
        int sw = src.getWidth();
        int sh = src.getHeight();
        float targetAspect = (float) COVER_WIDTH_PX / (float) COVER_HEIGHT_PX;
        float srcAspect = (float) sw / (float) sh;

        int cropW = sw;
        int cropH = sh;
        int left = 0;
        int top = 0;
        if (srcAspect > targetAspect) {
            cropW = Math.max(1, Math.round(sh * targetAspect));
            left = (sw - cropW) / 2;
        } else {
            cropH = Math.max(1, Math.round(sw / targetAspect));
            top = (sh - cropH) / 2;
        }

        Bitmap out = Bitmap.createBitmap(COVER_WIDTH_PX, COVER_HEIGHT_PX, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        Rect srcRect = new Rect(left, top, left + cropW, top + cropH);
        Rect dstRect = new Rect(0, 0, COVER_WIDTH_PX, COVER_HEIGHT_PX);
        c.drawBitmap(src, srcRect, dstRect, p);
        return out;
    }

    /** Escribe cover.jpg usando AtomicFile para evitar portadas a medio escribir. */
    private void writeCoverBitmapAtomic(UUID nbId, Bitmap bitmap) throws IOException {
        writeCoverBitmapAtomic(getCoverFile(nbId), bitmap);
    }

    private void writeCoverBitmapAtomic(File destination, Bitmap bitmap) throws IOException {
        File dir = destination.getParentFile();
        if (!dir.exists()) dir.mkdirs();
        AtomicFile af = new AtomicFile(destination);
        FileOutputStream fos = null;
        try {
            fos = af.startWrite();
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 86, fos)) {
                throw new IOException("No se pudo comprimir cover.jpg.");
            }
            fos.flush();
            af.finishWrite(fos);
        } catch (IOException e) {
            if (fos != null) af.failWrite(fos);
            throw e;
        }
    }

    public void renameNotebook(NotebookMeta meta, String newTitle) {
        meta.title = newTitle.trim();
        meta.updatedAtMs = System.currentTimeMillis();
        final UUID id = meta.notebookId;
        final String title = meta.title;
        ioExecutor.submit(() -> {
            writeManifestAtomic(id, meta);
            syncNotebookToPublicFolderSafe(id, title);
        });
    }

    public void deleteNotebook(UUID notebookId) {
        flushBlocking(1000L);
        deleteRecursive(notebookDir(notebookId));
        ioExecutor.submit(() -> deleteNotebookFromPublicFolderSafe(notebookId));
    }

    public PageModel addPage(NotebookMeta notebook, PageModel inheritFrom) {
        // Drenar escrituras pendientes en ioExecutor antes de actualizar manifest.json para evitar carreras.
        flushBlocking(1000L);
        UUID pageId = UUID.randomUUID();
        PageModel page = new PageModel(pageId);
        if (inheritFrom != null) {
            page.theme = inheritFrom.theme;
            page.template = inheritFrom.template;
            page.cellSize = inheritFrom.cellSize;
        }
        notebook.pageOrder.add(pageId);
        notebook.updatedAtMs = System.currentTimeMillis();
        writePageMetaAtomic(notebook.notebookId, page);
        writePageElementsAtomic(notebook.notebookId, pageId, List.of());
        writeManifestAtomic(notebook.notebookId, notebook);
        return page;
    }

    public boolean deletePage(NotebookMeta notebook, UUID pageId) {
        if (notebook.pageOrder.size() <= 1) {
            return false;
        }
        flushBlocking(1000L);
        notebook.pageOrder.remove(pageId);
        notebook.updatedAtMs = System.currentTimeMillis();
        deleteRecursive(pageDir(notebook.notebookId, pageId));
        writeManifestAtomic(notebook.notebookId, notebook);
        return true;
    }

    public PageLoadResult loadPage(UUID notebookId, UUID pageId) {
        File pDir = pageDir(notebookId, pageId);
        PageModel page = new PageModel(pageId);
        boolean recovered = false;

        File metaFile = new File(pDir, "meta.json");
        if (metaFile.exists() || new File(pDir, "meta.json.bak").exists()) {
            try {
                readPageMetaAtomic(metaFile, page);
            } catch (IOException ignored) {
                recovered = true;
            }
        }

        File elemFile = new File(pDir, "elements.bin");
        if (elemFile.exists() || new File(pDir, "elements.bin.bak").exists()) {
            try {
                AtomicFile af = new AtomicFile(elemFile);
                try (InputStream in = af.openRead()) {
                    page.loadInitialPayload(LienzoBinaryCodec.readPageFrom(in));
                }
            } catch (IOException e) {
                Log.e("LienzoStorage", "Error al leer elements.bin de página " + pageId, e);
                // Preservar copia .corrupt para nunca perder datos silenciosamente si falla lectura/cuota.
                File corruptBackup = new File(pDir, "elements.bin.corrupt");
                if (elemFile.isFile() && !corruptBackup.exists()) {
                    try {
                        copyFile(elemFile, corruptBackup);
                    } catch (IOException ignoredCopy) {
                    }
                }
                recovered = true;
                page.loadInitialStrokes(List.of());
            }
        }
        page.metaDirty = false;
        page.elementsDirty = false;
        return new PageLoadResult(page, recovered);
    }

    /**
     * Encola el guardado atómico asíncrono separando meta.json (ligero) de elements.bin (trazos).
     */
    public Future<?> savePageAsync(NotebookMeta notebook, PageModel page) {
        final boolean saveMeta = page.metaDirty;
        final boolean saveElems = page.elementsDirty;
        if (!saveMeta && !saveElems) {
            return ioExecutor.submit(() -> {});
        }
        page.metaDirty = false;
        page.elementsDirty = false;

        // Instantánea inmutable de metadatos y trazos antes de cruzar al hilo de E/S.
        final UUID nbId = notebook.notebookId;
        final UUID pId = page.pageId;
        final Enums.PageGeometryMode geom = page.geometryMode;
        final Enums.TemplateType tmpl = page.template;
        final Enums.CellSizePreset cell = page.cellSize;
        final Enums.ThemeId theme = page.theme;
        final int bgTint = page.backgroundTintArgb;
        final double camX = page.camX;
        final double camY = page.camY;
        final double zoom = page.zoom;
        final long updated = System.currentTimeMillis();
        final LienzoBinaryCodec.PagePayload payloadSnapshot = saveElems ? page.snapshotPayload() : null;

        // Si es la primera página, actualizar la portada de la libreta para Biblioteca.
        final boolean updateCover = !notebook.pageOrder.isEmpty() && notebook.pageOrder.get(0).equals(pId);
        if (updateCover) {
            notebook.coverTheme = theme;
            notebook.coverTemplate = tmpl;
        }
        notebook.updatedAtMs = updated;
        final NotebookMeta nbCopy = new NotebookMeta(nbId, notebook.title, notebook.createdAtMs,
                notebook.updatedAtMs, notebook.pageOrder);
        nbCopy.coverTheme = notebook.coverTheme;
        nbCopy.coverTemplate = notebook.coverTemplate;
        nbCopy.coverMode = notebook.coverMode;
        nbCopy.dedicatedCoverPage = notebook.dedicatedCoverPage;

        return ioExecutor.submit(() -> {
            if (saveMeta) {
                PageModel snapMeta = new PageModel(pId);
                snapMeta.geometryMode = geom;
                snapMeta.template = tmpl;
                snapMeta.cellSize = cell;
                snapMeta.theme = theme;
                snapMeta.backgroundTintArgb = bgTint;
                snapMeta.camX = camX;
                snapMeta.camY = camY;
                snapMeta.zoom = zoom;
                snapMeta.updatedAtMs = updated;
                writePageMetaAtomic(nbId, snapMeta);
            }
            if (saveElems && payloadSnapshot != null) {
                writePagePayloadAtomic(nbId, pId, payloadSnapshot);
            }
            writeManifestAtomic(nbId, nbCopy);
            syncNotebookToPublicFolderSafe(nbId, nbCopy.title);
        });
    }

    /** Espera acotada en onStop() para drenar escrituras pendientes sin provocar ANR. */
    public void flushBlocking(long timeoutMs) {
        try {
            ioExecutor.submit(() -> {}).get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
        }
    }

    /**
     * Exporta una libreta completa como paquete ZIP portable .lienzo hacia un Uri SAF.
     * La compresión ocurre una sola vez aquí; dentro del ZIP manifest.json vive en la raíz.
     */
    public void exportNotebookBackup(UUID notebookId, Uri targetUri) throws IOException {
        flushBlocking(1500L);
        File nbDir = notebookDir(notebookId);
        if (!nbDir.isDirectory()) {
            throw new IOException("Libreta inexistente.");
        }
        try (OutputStream rawOut = appContext.getContentResolver().openOutputStream(targetUri)) {
            if (rawOut == null) throw new IOException("No se pudo abrir destino SAF.");
            try (ZipOutputStream zos = new ZipOutputStream(rawOut)) {
                addFileIfExists(zos, new File(nbDir, "manifest.json"), "manifest.json");
                addFileIfExists(zos, new File(nbDir, "cover.jpg"), "cover.jpg");
                File pagesDir = new File(nbDir, "pages");
                File[] pageFolders = pagesDir.listFiles();
                if (pageFolders != null) {
                    for (File pFolder : pageFolders) {
                        if (!pFolder.isDirectory() || tryParseUuid(pFolder.getName()) == null) continue;
                        String prefix = "pages/" + pFolder.getName() + "/";
                        addFileIfExists(zos, new File(pFolder, "meta.json"), prefix + "meta.json");
                        addFileIfExists(zos, new File(pFolder, "elements.bin"), prefix + "elements.bin");
                    }
                }
            }
        }
    }

    /**
     * Importa una libreta desde un paquete ZIP .lienzo vía SAF usando carpeta de staging atómica,
     * validación Zip-Slip estricta, tope de 256 entradas y límite de 50 MB leídos en streaming.
     * Si el notebookId ya existe localmente, asigna un nuevo UUIDv4 para nunca sobrescribir apuntes.
     */
    public NotebookMeta importNotebookBackup(Uri sourceUri) throws IOException {
        File staging = new File(appContext.getCacheDir(), "lienzo-import-" + UUID.randomUUID());
        if (!staging.mkdirs()) {
            throw new IOException("No se pudo crear directorio temporal de importación.");
        }
        try {
            String canonicalRoot = staging.getCanonicalPath() + File.separator;
            long totalRead = 0L;
            int entryCount = 0;
            byte[] buffer = new byte[8192];

            try (InputStream rawIn = appContext.getContentResolver().openInputStream(sourceUri)) {
                if (rawIn == null) throw new IOException("No se pudo leer archivo SAF.");
                try (ZipInputStream zis = new ZipInputStream(rawIn)) {
                    ZipEntry entry;
                    while ((entry = zis.getNextEntry()) != null) {
                        entryCount++;
                        if (entryCount > MAX_ZIP_ENTRIES) {
                            throw new IOException("Demasiadas entradas en el archivo .lienzo.");
                        }
                        String name = entry.getName();
                        if (name == null || name.contains("\\") || name.contains("..") || name.startsWith("/")) {
                            throw new IOException("Ruta insegura detectada en .lienzo: " + name);
                        }
                        if (entry.isDirectory()) {
                            zis.closeEntry();
                            continue;
                        }
                        File outFile = new File(staging, name);
                        String canonicalTarget = outFile.getCanonicalPath();
                        if (!canonicalTarget.startsWith(canonicalRoot)) {
                            throw new IOException("Intento de Zip-Slip bloqueado: " + name);
                        }
                        File parent = outFile.getParentFile();
                        if (parent != null && !parent.exists()) {
                            parent.mkdirs();
                        }
                        try (FileOutputStream fos = new FileOutputStream(outFile)) {
                            int r;
                            while ((r = zis.read(buffer)) != -1) {
                                totalRead += r;
                                if (totalRead > MAX_ZIP_UNCOMPRESSED_BYTES) {
                                    throw new IOException("Archivo .lienzo supera el límite de 50 MB.");
                                }
                                fos.write(buffer, 0, r);
                            }
                        }
                        zis.closeEntry();
                    }
                }
            }

            File stagedManifest = new File(staging, "manifest.json");
            if (!stagedManifest.isFile()) {
                throw new IOException("El archivo .lienzo no contiene manifest.json.");
            }
            NotebookMeta parsed = readManifestStrict(stagedManifest);

            // Validar integridad CRC32 de todos los elements.bin antes de aceptar la libreta.
            for (UUID pageId : parsed.pageOrder) {
                File elem = new File(new File(new File(staging, "pages"), pageId.toString()), "elements.bin");
                if (elem.isFile()) {
                    try (FileInputStream fis = new FileInputStream(elem)) {
                        LienzoBinaryCodec.readFrom(fis);
                    }
                }
            }

            // Evitar colisión con libretas ya existentes generando un nuevo UUID local.
            UUID finalId = parsed.notebookId;
            if (notebookDir(finalId).exists()) {
                finalId = UUID.randomUUID();
            }
            NotebookMeta installed = new NotebookMeta(finalId, parsed.title, parsed.createdAtMs,
                    System.currentTimeMillis(), parsed.pageOrder);
            installed.coverTheme = parsed.coverTheme;
            installed.coverTemplate = parsed.coverTemplate;
            installed.coverMode = parsed.coverMode;
            installed.dedicatedCoverPage = parsed.dedicatedCoverPage;

            File destDir = notebookDir(finalId);
            if (!staging.renameTo(destDir)) {
                copyDirectory(staging, destDir);
            }
            writeManifestAtomic(finalId, installed);
            final UUID importedId = finalId;
            final String importedTitle = installed.title;
            ioExecutor.submit(() -> syncNotebookToPublicFolderSafe(importedId, importedTitle));
            return installed;
        } finally {
            deleteRecursive(staging);
        }
    }

    // ---- Lectura y escritura atómica de JSON y binario ----

    private void writeManifestAtomic(UUID nbId, NotebookMeta meta) {
        File dir = notebookDir(nbId);
        if (!dir.exists()) dir.mkdirs();
        AtomicFile af = new AtomicFile(new File(dir, "manifest.json"));
        FileOutputStream fos = null;
        try {
            fos = af.startWrite();
            // No cerrar fos antes de af.finishWrite(fos) para conservar fsync real en AtomicFile.
            JsonWriter w = new JsonWriter(new OutputStreamWriter(fos, StandardCharsets.UTF_8));
            w.setIndent("  ");
            w.beginObject();
            w.name("formatMajor").value(FORMAT_MAJOR);
            w.name("formatMinor").value(FORMAT_MINOR);
            w.name("minReaderVersion").value(MIN_READER_VERSION);
            w.name("notebookId").value(meta.notebookId.toString());
            w.name("title").value(meta.title);
            w.name("createdAtMs").value(meta.createdAtMs);
            w.name("updatedAtMs").value(meta.updatedAtMs);
            w.name("coverTheme").value(meta.coverTheme.code);
            w.name("coverTemplate").value(meta.coverTemplate.code);
            w.name("coverMode").value(meta.coverMode != null ? meta.coverMode.code : 0);
            w.name("dedicatedCoverPage").value(meta.dedicatedCoverPage);
            w.name("pageOrder").beginArray();
            for (UUID pid : meta.pageOrder) {
                w.value(pid.toString());
            }
            w.endArray();
            w.endObject();
            w.flush();
            af.finishWrite(fos);
        } catch (IOException e) {
            Log.e("LienzoStorage", "Error al escribir manifest.json para libreta " + nbId, e);
            if (fos != null) af.failWrite(fos);
        }
    }

    private NotebookMeta readManifestOrRecover(File nbDir, UUID fallbackId) {
        File mf = new File(nbDir, "manifest.json");
        try {
            AtomicFile af = new AtomicFile(mf);
            try (InputStream in = af.openRead()) {
                return parseManifestStream(in, fallbackId);
            }
        } catch (IOException ignored) {
            // Auto-recuperación: si manifest.json falló, reconstruir lista escaneando pages/.
            List<UUID> recoveredPages = new ArrayList<>();
            File pagesDir = new File(nbDir, "pages");
            File[] children = pagesDir.listFiles();
            if (children != null) {
                for (File f : children) {
                    UUID pid = tryParseUuid(f.getName());
                    if (f.isDirectory() && pid != null) recoveredPages.add(pid);
                }
            }
            if (recoveredPages.isEmpty()) return null;
            long now = System.currentTimeMillis();
            return new NotebookMeta(fallbackId, "Recovered", now, now, recoveredPages);
        }
    }

    private NotebookMeta readManifestStrict(File manifestFile) throws IOException {
        try (FileInputStream fis = new FileInputStream(manifestFile)) {
            return parseManifestStream(fis, null);
        }
    }

    private NotebookMeta parseManifestStream(InputStream in, UUID fallbackId) throws IOException {
        UUID nbId = fallbackId;
        String title = "";
        long created = System.currentTimeMillis();
        long updated = created;
        Enums.ThemeId coverTheme = Enums.ThemeId.CHARCOAL_DARK;
        Enums.TemplateType coverTemplate = Enums.TemplateType.KANJI_GRID;
        Enums.CoverMode coverMode = Enums.CoverMode.NONE;
        boolean dedicatedCoverPage = false;
        List<UUID> pages = new ArrayList<>();

        try (JsonReader r = new JsonReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            r.beginObject();
            while (r.hasNext()) {
                String name = r.nextName();
                switch (name) {
                    case "notebookId":
                        UUID parsed = tryParseUuid(r.nextString());
                        if (parsed != null) nbId = parsed;
                        break;
                    case "title":
                        title = r.nextString();
                        break;
                    case "createdAtMs":
                        created = r.nextLong();
                        break;
                    case "updatedAtMs":
                        updated = r.nextLong();
                        break;
                    case "coverTheme":
                        coverTheme = Enums.ThemeId.fromCode(r.nextInt());
                        break;
                    case "coverTemplate":
                        coverTemplate = Enums.TemplateType.fromCode(r.nextInt());
                        break;
                    case "coverMode":
                        coverMode = Enums.CoverMode.fromCode(r.nextInt());
                        break;
                    case "dedicatedCoverPage":
                        dedicatedCoverPage = r.nextBoolean();
                        break;
                    case "pageOrder":
                        r.beginArray();
                        while (r.hasNext()) {
                            UUID pid = tryParseUuid(r.nextString());
                            if (pid != null) pages.add(pid);
                        }
                        r.endArray();
                        break;
                    default:
                        r.skipValue(); // Compatibilidad hacia adelante con claves futuras.
                        break;
                }
            }
            r.endObject();
        }
        if (nbId == null) {
            throw new IOException("manifest.json sin notebookId UUIDv4 válido.");
        }
        if (pages.isEmpty()) {
            pages.add(UUID.randomUUID());
        }
        NotebookMeta meta = new NotebookMeta(nbId, title, created, updated, pages);
        meta.coverTheme = coverTheme;
        meta.coverTemplate = coverTemplate;
        meta.coverMode = coverMode;
        meta.dedicatedCoverPage = dedicatedCoverPage;
        return meta;
    }

    private void writePageMetaAtomic(UUID nbId, PageModel page) {
        File dir = pageDir(nbId, page.pageId);
        if (!dir.exists()) dir.mkdirs();
        AtomicFile af = new AtomicFile(new File(dir, "meta.json"));
        FileOutputStream fos = null;
        try {
            fos = af.startWrite();
            // No cerrar fos antes de af.finishWrite(fos) para conservar fsync real en AtomicFile.
            JsonWriter w = new JsonWriter(new OutputStreamWriter(fos, StandardCharsets.UTF_8));
            w.beginObject();
            w.name("pageId").value(page.pageId.toString());
            w.name("geometryMode").value(page.geometryMode.code);
            w.name("template").value(page.template.code);
            w.name("cellSize").value(page.cellSize.code);
            w.name("theme").value(page.theme.code);
            if (page.backgroundTintArgb != 0) {
                w.name("backgroundTintArgb").value(page.backgroundTintArgb);
            }
            w.name("camX").value(page.camX);
            w.name("camY").value(page.camY);
            w.name("zoom").value(page.zoom);
            w.name("updatedAtMs").value(page.updatedAtMs);
            w.endObject();
            w.flush();
            af.finishWrite(fos);
        } catch (IOException e) {
            Log.e("LienzoStorage", "Error al escribir meta.json para página " + page.pageId, e);
            if (fos != null) af.failWrite(fos);
        }
    }

    private void readPageMetaAtomic(File metaFile, PageModel page) throws IOException {
        AtomicFile af = new AtomicFile(metaFile);
        try (InputStream in = af.openRead();
             JsonReader r = new JsonReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            r.beginObject();
            while (r.hasNext()) {
                String name = r.nextName();
                switch (name) {
                    case "geometryMode":
                        page.geometryMode = Enums.PageGeometryMode.fromCode(r.nextInt());
                        break;
                    case "template":
                        page.template = Enums.TemplateType.fromCode(r.nextInt());
                        break;
                    case "cellSize":
                        page.cellSize = Enums.CellSizePreset.fromCode(r.nextInt());
                        break;
                    case "theme":
                        page.theme = Enums.ThemeId.fromCode(r.nextInt());
                        break;
                    case "backgroundTintArgb":
                        page.backgroundTintArgb = r.nextInt();
                        break;
                    case "camX":
                        page.camX = r.nextDouble();
                        break;
                    case "camY":
                        page.camY = r.nextDouble();
                        break;
                    case "zoom":
                        page.zoom = r.nextDouble();
                        break;
                    case "updatedAtMs":
                        page.updatedAtMs = r.nextLong();
                        break;
                    default:
                        r.skipValue();
                        break;
                }
            }
            r.endObject();
        }
    }

    private void writePageElementsAtomic(UUID nbId, UUID pageId, List<Stroke> strokes) {
        writePagePayloadAtomic(nbId, pageId, new LienzoBinaryCodec.PagePayload(strokes, List.of(), List.of(), List.of()));
    }

    private void writePagePayloadAtomic(UUID nbId, UUID pageId, LienzoBinaryCodec.PagePayload payload) {
        File dir = pageDir(nbId, pageId);
        if (!dir.exists()) dir.mkdirs();
        AtomicFile af = new AtomicFile(new File(dir, "elements.bin"));
        FileOutputStream fos = null;
        try {
            byte[] encoded = LienzoBinaryCodec.encodePage(payload);
            fos = af.startWrite();
            fos.write(encoded);
            fos.flush();
            af.finishWrite(fos);
        } catch (IOException e) {
            Log.e("LienzoStorage", "Error al escribir elements.bin para página " + pageId, e);
            if (fos != null) af.failWrite(fos);
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) != -1) {
                out.write(buf, 0, r);
            }
            out.flush();
        }
    }

    // ---- Utilidades de sistema de archivos ----

    private File notebookDir(UUID nbId) {
        return new File(notebooksRoot, nbId.toString());
    }

    private File pageDir(UUID nbId, UUID pageId) {
        return new File(new File(notebookDir(nbId), "pages"), pageId.toString());
    }

    private static void addFileIfExists(ZipOutputStream zos, File file, String entryName) throws IOException {
        if (!file.isFile()) return;
        zos.putNextEntry(new ZipEntry(entryName));
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = fis.read(buf)) != -1) {
                zos.write(buf, 0, r);
            }
        }
        zos.closeEntry();
    }

    private static void copyDirectory(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            if (!dst.exists()) dst.mkdirs();
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children) {
                    copyDirectory(child, new File(dst, child.getName()));
                }
            }
        } else {
            try (FileInputStream in = new FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) != -1) {
                    out.write(buf, 0, r);
                }
            }
        }
    }

    private static void deleteRecursive(File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        target.delete();
    }

    /** Sincroniza todas las libretas existentes hacia la carpeta local pública Documentos/Lienzo/. */
    private void syncAllNotebooksToPublicFolderSafe() {
        try {
            List<NotebookMeta> all = listNotebooks();
            for (NotebookMeta nb : all) {
                syncNotebookToPublicFolderSafe(nb.notebookId, nb.title);
            }
        } catch (Exception e) {
            Log.w("LienzoStorage", "No se pudo sincronizar carpeta Documentos/Lienzo: " + e.getMessage());
        }
    }

    /**
     * Guarda o actualiza la copia local portable (.lienzo) en Documentos/Lienzo/ vía MediaStore
     * (sin permisos extra en Android 11–15), identificando la libreta de forma única por su sufijo UUID.
     */
    private void syncNotebookToPublicFolderSafe(UUID notebookId, String title) {
        if (notebookId == null) return;
        File nbDir = notebookDir(notebookId);
        if (!nbDir.isDirectory()) return;

        try {
            ContentResolver resolver = appContext.getContentResolver();
            Uri collection = MediaStore.Files.getContentUri("external");
            String shortId = notebookId.toString().substring(0, 8);
            String desiredName = sanitizePublicFileName(title) + "_" + shortId + ".lienzo";

            Uri existingUri = null;
            String existingName = null;
            String[] projection = new String[] { MediaStore.Files.FileColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME };
            String selection = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                    + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
            String[] selArgs = new String[] { PUBLIC_NOTES_RELATIVE_PATH, "%_" + shortId + ".lienzo" };
            try (Cursor cursor = resolver.query(collection, projection, selection, selArgs, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    long rowId = cursor.getLong(0);
                    existingName = cursor.getString(1);
                    existingUri = ContentUris.withAppendedId(collection, rowId);
                }
            }

            // Si cambió el título de la libreta, eliminar el archivo anterior para no dejar duplicados.
            if (existingUri != null && existingName != null && !existingName.equals(desiredName)) {
                resolver.delete(existingUri, null, null);
                existingUri = null;
            }

            if (existingUri != null) {
                try (OutputStream out = resolver.openOutputStream(existingUri, "wt")) {
                    if (out != null) {
                        writeNotebookZipToStream(nbDir, out);
                    }
                }
                return;
            }

            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, desiredName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, PUBLIC_NOTES_RELATIVE_PATH);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri createdUri = resolver.insert(collection, values);
            if (createdUri == null) return;
            try {
                try (OutputStream out = resolver.openOutputStream(createdUri, "w")) {
                    if (out != null) {
                        writeNotebookZipToStream(nbDir, out);
                    }
                }
                ContentValues publish = new ContentValues();
                publish.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(createdUri, publish, null, null);
            } catch (IOException e) {
                resolver.delete(createdUri, null, null);
                throw e;
            }
        } catch (Exception e) {
            Log.w("LienzoStorage", "Sincronización local Documentos/Lienzo omitida: " + e.getMessage());
        }
    }

    /** Elimina la copia local en Documentos/Lienzo/ cuando el usuario borra una libreta. */
    private void deleteNotebookFromPublicFolderSafe(UUID notebookId) {
        if (notebookId == null) return;
        try {
            ContentResolver resolver = appContext.getContentResolver();
            Uri collection = MediaStore.Files.getContentUri("external");
            String shortId = notebookId.toString().substring(0, 8);
            String selection = MediaStore.MediaColumns.RELATIVE_PATH + "=? AND "
                    + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE ?";
            String[] selArgs = new String[] { PUBLIC_NOTES_RELATIVE_PATH, "%_" + shortId + ".lienzo" };
            resolver.delete(collection, selection, selArgs);
        } catch (Exception ignored) {
        }
    }

    /** Empaqueta manifest, portada y páginas de una libreta en formato ZIP .lienzo sobre cualquier flujo. */
    private void writeNotebookZipToStream(File nbDir, OutputStream rawOut) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(rawOut)) {
            addFileIfExists(zos, new File(nbDir, "manifest.json"), "manifest.json");
            addFileIfExists(zos, new File(nbDir, "cover.jpg"), "cover.jpg");
            File pagesDir = new File(nbDir, "pages");
            File[] pageFolders = pagesDir.listFiles();
            if (pageFolders != null) {
                for (File pFolder : pageFolders) {
                    if (!pFolder.isDirectory() || tryParseUuid(pFolder.getName()) == null) continue;
                    String prefix = "pages/" + pFolder.getName() + "/";
                    addFileIfExists(zos, new File(pFolder, "meta.json"), prefix + "meta.json");
                    addFileIfExists(zos, new File(pFolder, "elements.bin"), prefix + "elements.bin");
                }
            }
        }
    }

    private static String sanitizePublicFileName(String rawTitle) {
        String base = (rawTitle == null || rawTitle.trim().isEmpty()) ? "Libreta" : rawTitle.trim();
        // Evitar caracteres inválidos y puntos iniciales (en Android un nombre que inicia con '.' queda oculto).
        String cleaned = base.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", "_").replaceAll("^\\.+", "").trim();
        if (cleaned.isEmpty()) cleaned = "Libreta";
        return cleaned.length() > 42 ? cleaned.substring(0, 42) : cleaned;
    }

    private static UUID tryParseUuid(String s) {
        if (s == null || s.length() != 36) return null;
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
