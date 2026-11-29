package mx.lienzo.core.engine;

import mx.lienzo.core.model.Rect2D;

/**
 * Cámara de hoja infinita en doble precisión (unidades de mundo: pt, 1 pt = 1/72 pulgada).
 * Al restar (camX, camY) en double antes de emitir floats hacia Skia, elimina
 * errores de cuantización float32 al escribir lejos del origen.
 */
public final class WorldCamera {

    public static final double MIN_ZOOM = 0.20;
    public static final double MAX_ZOOM = 10.0;
    public static final double MAX_WORLD_COORD = 500_000.0;

    /** Instantánea inmutable de cámara para reversión rápida de micro-paneos accidentales. */
    public static final class Snapshot {
        public final double camX;
        public final double camY;
        public final double zoom;

        public Snapshot(double camX, double camY, double zoom) {
            this.camX = camX;
            this.camY = camY;
            this.zoom = zoom;
        }
    }

    /** Coordenada de mundo (pt) correspondiente a la esquina superior izquierda de la vista. */
    private double camX = 0.0;
    private double camY = 0.0;
    /** Factor de escala lógica (1.0 = 100%). */
    private double zoom = 1.0;
    /** Píxeles físicos por punto PDF a zoom 1.0 (dpi / 72.0). */
    private double basePxPerPt = 2.0;

    public void setDisplayDensityDpi(float xdpi) {
        float safeDpi = (Float.isFinite(xdpi) && xdpi >= 72f && xdpi <= 800f) ? xdpi : 320f;
        this.basePxPerPt = safeDpi / 72.0;
    }

    /**
     * Configura una escala exacta en px/pt para exportación PNG/PDF sin el clamp de pantalla [72..800] DPI.
     * Evita corrupción de escala cuando una hoja enorme se reduce por debajo de 1.0 px/pt.
     */
    public void setExactExportScale(double pxPerPt) {
        if (Double.isFinite(pxPerPt) && pxPerPt > 1e-4) {
            this.basePxPerPt = pxPerPt;
            this.zoom = 1.0;
        }
    }

    public double getCamX() {
        return camX;
    }

    public double getCamY() {
        return camY;
    }

    public double getZoom() {
        return zoom;
    }

    public double getPxPerPt() {
        return basePxPerPt * zoom;
    }

    public void setState(double x, double y, double z) {
        this.zoom = clampZoom(z);
        this.camX = clampWorld(x);
        this.camY = clampWorld(y);
    }

    public Snapshot snapshot() {
        return new Snapshot(camX, camY, zoom);
    }

    public void restore(Snapshot snap) {
        if (snap != null) {
            setState(snap.camX, snap.camY, snap.zoom);
        }
    }

    public double screenToWorldX(double screenX) {
        return camX + screenX / getPxPerPt();
    }

    public double screenToWorldY(double screenY) {
        return camY + screenY / getPxPerPt();
    }

    public float worldToScreenX(double worldX) {
        return (float) ((worldX - camX) * getPxPerPt());
    }

    public float worldToScreenY(double worldY) {
        return (float) ((worldY - camY) * getPxPerPt());
    }

    /** Desplaza la cámara en respuesta a un arrastre en píxeles de pantalla. */
    public void panByScreenDelta(double deltaScreenX, double deltaScreenY) {
        double scale = getPxPerPt();
        this.camX = clampWorld(camX - deltaScreenX / scale);
        this.camY = clampWorld(camY - deltaScreenY / scale);
    }

    /** Aplica zoom anclado exactamente al pivote en píxeles de pantalla (centroide de 2 dedos). */
    public void zoomAroundScreenPoint(double scaleFactor, double focusScreenX, double focusScreenY) {
        if (!Double.isFinite(scaleFactor) || scaleFactor <= 0.0) return;
        double worldFocusX = screenToWorldX(focusScreenX);
        double worldFocusY = screenToWorldY(focusScreenY);
        this.zoom = clampZoom(this.zoom * scaleFactor);
        double newScale = getPxPerPt();
        this.camX = clampWorld(worldFocusX - focusScreenX / newScale);
        this.camY = clampWorld(worldFocusY - focusScreenY / newScale);
    }

    /** Devuelve el rectángulo visible actual en coordenadas de mundo (pt). */
    public Rect2D getVisibleWorldRect(double viewWidthPx, double viewHeightPx) {
        double scale = getPxPerPt();
        double w = viewWidthPx / scale;
        double h = viewHeightPx / scale;
        return new Rect2D(camX, camY, camX + w, camY + h);
    }

    /** Restablece la cámara al origen (0, 0) y zoom 100%. */
    public void resetHome() {
        this.camX = 0.0;
        this.camY = 0.0;
        this.zoom = 1.0;
    }

    /** Encuadra todo el contenido existente en la pantalla con margen cómodo en pt. */
    public void fitBounds(Rect2D contentBounds, double viewWidthPx, double viewHeightPx, double marginPt) {
        if (contentBounds == null || contentBounds.isEmpty() || viewWidthPx <= 0 || viewHeightPx <= 0) {
            resetHome();
            return;
        }
        Rect2D padded = contentBounds.inflated(marginPt);
        double reqScaleX = viewWidthPx / Math.max(1.0, padded.width());
        double reqScaleY = viewHeightPx / Math.max(1.0, padded.height());
        double targetPxPerPt = Math.min(reqScaleX, reqScaleY);
        double targetZoom = clampZoom(targetPxPerPt / basePxPerPt);
        this.zoom = targetZoom;

        double actualScale = getPxPerPt();
        double visibleW = viewWidthPx / actualScale;
        double visibleH = viewHeightPx / actualScale;
        this.camX = clampWorld(padded.centerX() - visibleW * 0.5);
        this.camY = clampWorld(padded.centerY() - visibleH * 0.5);
    }

    private static double clampZoom(double z) {
        if (!Double.isFinite(z)) return 1.0;
        return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, z));
    }

    private static double clampWorld(double c) {
        if (!Double.isFinite(c)) return 0.0;
        return Math.max(-MAX_WORLD_COORD, Math.min(MAX_WORLD_COORD, c));
    }
}
