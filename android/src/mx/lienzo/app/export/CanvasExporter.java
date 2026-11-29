package mx.lienzo.app.export;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import mx.lienzo.app.render.StrokeCanvasRenderer;
import mx.lienzo.app.render.TemplateRenderer;
import mx.lienzo.core.engine.WorldCamera;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/**
 * Exportador de páginas a PNG en Galería y a PDF en un documento elegido por el usuario.
 * Impone cuotas duras: PNG <= 20 MP (lado máximo 8192 px) y PDF <= 14,400 × 14,400 pt
 * (límite PDF 1.7 / Apple PDFKit) para impedir OutOfMemoryError y archivos corruptos.
 */
public final class CanvasExporter {

    public static final int MAX_PNG_SIDE_PX = 8192;
    public static final long MAX_PNG_PIXELS = 20_000_000L;
    public static final double MAX_PDF_PT = 14_400.0;
    private static final double CONTENT_MARGIN_PT = 36.0;
    private static final double DEFAULT_PNG_PX_PER_PT = 2.5; // ~180 DPI nítido por defecto

    public static final class Options {
        public final boolean isPdf;
        public final boolean exportCurrentViewOnly;
        public final boolean includeTemplate;
        public final boolean printableLightBackground;

        public Options(boolean isPdf, boolean exportCurrentViewOnly,
                       boolean includeTemplate, boolean printableLightBackground) {
            this.isPdf = isPdf;
            this.exportCurrentViewOnly = exportCurrentViewOnly;
            this.includeTemplate = includeTemplate;
            this.printableLightBackground = printableLightBackground;
        }
    }

    public static final class ExportOutcome {
        public final boolean scaledDown;

        public ExportOutcome(boolean scaledDown) {
            this.scaledDown = scaledDown;
        }
    }

    public static final class GalleryExport {
        public final Uri uri;
        public final ExportOutcome outcome;

        private GalleryExport(Uri uri, ExportOutcome outcome) {
            this.uri = uri;
            this.outcome = outcome;
        }
    }

    private CanvasExporter() {
    }

    /**
     * Toma una instantánea inmutable de la página (debe llamarse en el hilo UI antes de exportar en fondo)
     * para evitar ConcurrentModificationException si el usuario sigue trazando durante la exportación.
     */
    public static PageModel snapshotPage(PageModel page) {
        PageModel snap = new PageModel(page.pageId);
        snap.template = page.template;
        snap.cellSize = page.cellSize;
        snap.theme = page.theme;
        snap.backgroundTintArgb = page.backgroundTintArgb;
        snap.loadInitialPayload(page.snapshotPayload());
        return snap;
    }

    /**
     * Ejecuta la exportación en hilo de fondo sobre una instantánea segura de la página.
     */
    public static ExportOutcome exportToUri(
            Context context,
            PageModel page,
            Rect2D currentViewWorldRect,
            Options options,
            Uri targetUri) throws IOException {
        return exportSnapshotToUri(context, snapshotPage(page), currentViewWorldRect, options, targetUri);
    }

    public static GalleryExport exportPngToGallery(Context context, PageModel snap,
                                                   Rect2D viewRect, Options options, String fileName)
            throws IOException {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, fileName);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Lienzo");
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
        if (uri == null) {
            throw new IOException("No se pudo crear la imagen en Galería.");
        }
        try {
            ExportOutcome outcome = exportSnapshotToUri(context, snap, viewRect, options, uri);
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            if (resolver.update(uri, values, null, null) != 1) {
                throw new IOException("No se pudo publicar la imagen en Galería.");
            }
            return new GalleryExport(uri, outcome);
        } catch (IOException | RuntimeException | OutOfMemoryError failure) {
            try {
                resolver.delete(uri, null, null);
            } catch (RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    /**
     * Ejecuta la exportación usando una instantánea previamente capturada en hilo UI.
     */
    public static ExportOutcome exportSnapshotToUri(
            Context context,
            PageModel snap,
            Rect2D currentViewWorldRect,
            Options options,
            Uri targetUri) throws IOException {
        Rect2D bounds;
        if (options.exportCurrentViewOnly || snap.isEmpty()) {
            bounds = (currentViewWorldRect != null && !currentViewWorldRect.isEmpty())
                    ? currentViewWorldRect.copy()
                    : new Rect2D(0, 0, 595, 842); // A4 por defecto si la página está vacía
        } else {
            bounds = snap.computeContentBounds().inflated(CONTENT_MARGIN_PT);
        }

        double worldW = Math.max(72.0, bounds.width());
        double worldH = Math.max(72.0, bounds.height());

        StrokeCanvasRenderer renderer = new StrokeCanvasRenderer();
        TemplateRenderer templateRenderer = new TemplateRenderer();

        if (options.isPdf) {
            return exportPdf(context, snap, bounds, worldW, worldH, options, renderer, templateRenderer, targetUri);
        } else {
            return exportPng(context, snap, bounds, worldW, worldH, options, renderer, templateRenderer, targetUri);
        }
    }

    private static ExportOutcome exportPng(
            Context context,
            PageModel snap,
            Rect2D bounds,
            double worldW,
            double worldH,
            Options options,
            StrokeCanvasRenderer renderer,
            TemplateRenderer templateRenderer,
            Uri targetUri) throws IOException {
        double scale = DEFAULT_PNG_PX_PER_PT;
        boolean scaledDown = false;

        double rawW = worldW * scale;
        double rawH = worldH * scale;
        if (rawW > MAX_PNG_SIDE_PX || rawH > MAX_PNG_SIDE_PX) {
            double f = Math.min(MAX_PNG_SIDE_PX / rawW, MAX_PNG_SIDE_PX / rawH);
            scale *= f;
            scaledDown = true;
        }
        double pixels = (worldW * scale) * (worldH * scale);
        if (pixels > MAX_PNG_PIXELS) {
            double f = Math.sqrt(MAX_PNG_PIXELS / pixels);
            scale *= f;
            scaledDown = true;
        }

        int bmpW = Math.max(64, (int) Math.ceil(worldW * scale));
        int bmpH = Math.max(64, (int) Math.ceil(worldH * scale));

        WorldCamera exportCam = new WorldCamera();
        exportCam.setExactExportScale(scale);
        exportCam.setState(bounds.minX, bounds.minY, 1.0);

        Bitmap bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            renderer.renderPage(canvas, snap, exportCam, templateRenderer, bmpW, bmpH,
                    options.includeTemplate, options.printableLightBackground, null, 0f, 0f, false);
            try (OutputStream out = context.getContentResolver().openOutputStream(targetUri)) {
                if (out == null) throw new IOException("No se pudo abrir flujo de salida PNG.");
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    throw new IOException("Falló la compresión PNG.");
                }
            }
        } finally {
            bitmap.recycle();
            renderer.clearCache();
        }
        return new ExportOutcome(scaledDown);
    }

    private static ExportOutcome exportPdf(
            Context context,
            PageModel snap,
            Rect2D bounds,
            double worldW,
            double worldH,
            Options options,
            StrokeCanvasRenderer renderer,
            TemplateRenderer templateRenderer,
            Uri targetUri) throws IOException {
        double scale = 1.0; // 1 unidad de lienzo PdfDocument = 1 pt exacto
        boolean scaledDown = false;
        if (worldW > MAX_PDF_PT || worldH > MAX_PDF_PT) {
            scale = Math.min(MAX_PDF_PT / worldW, MAX_PDF_PT / worldH);
            scaledDown = true;
        }

        int pageW = Math.max(72, (int) Math.ceil(worldW * scale));
        int pageH = Math.max(72, (int) Math.ceil(worldH * scale));

        WorldCamera exportCam = new WorldCamera();
        exportCam.setExactExportScale(scale);
        exportCam.setState(bounds.minX, bounds.minY, 1.0);

        PdfDocument pdf = new PdfDocument();
        try {
            PdfDocument.PageInfo info = new PdfDocument.PageInfo.Builder(pageW, pageH, 1).create();
            PdfDocument.Page pdfPage = pdf.startPage(info);
            renderer.renderPage(pdfPage.getCanvas(), snap, exportCam, templateRenderer, pageW, pageH,
                    options.includeTemplate, options.printableLightBackground, null, 0f, 0f, false);
            pdf.finishPage(pdfPage);

            try (OutputStream out = context.getContentResolver().openOutputStream(targetUri)) {
                if (out == null) throw new IOException("No se pudo abrir flujo de salida PDF.");
                pdf.writeTo(out);
            }
        } finally {
            pdf.close();
            renderer.clearCache();
        }
        return new ExportOutcome(scaledDown);
    }
}
