package mx.lienzo.app.render;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.LruCache;

import mx.lienzo.core.engine.WorldCamera;
import mx.lienzo.core.geometry.LiveStrokeBuffer;
import mx.lienzo.core.geometry.StrokeMesher;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.FillRegion;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;
import mx.lienzo.core.model.TextBox;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Set;
import java.util.UUID;

/**
 * Renderizador vectorial compartido de capas Z0 -> Z1 -> Z2 -> Z3 -> Z4 -> Z5 (v1.1).
 *
 * Orden Z canónico (idéntico en Pantalla 144 Hz, PNG y PdfDocument):
 * - Z0: Fondo de tema + tinte reversible de fondo (ignorado en impresión clara).
 * - Z1: Plantilla vectorial escalable con LOD.
 * - Z2: Regiones de relleno vectorial FillRegion (TLV 0x02, EVEN_ODD).
 * - Z3: Resaltador (seco + húmedo, siempre detrás de la tinta).
 * - Z4: Tinta de Pluma + Lápiz texturizado (grano procedural determinista anclado al mundo).
 * - Z5: Cajas de texto TextBox (TLV 0x03, StaticLayout vectorial cacheado).
 *
 * Además soporta previsualización GPU por matriz de Canvas (SelectionPreview) para mover y
 * escalar selecciones de Lazo a 144 Hz con cero reconstrucción de geometría hasta ACTION_UP.
 */
public final class StrokeCanvasRenderer {

    /** Transformación transitoria en vivo para elementos seleccionados con Lazo (cero re-mallado). */
    public static final class SelectionPreview {
        public final Set<UUID> strokeIds;
        public final Set<UUID> fillIds;
        public final Set<UUID> textBoxIds;
        public final double anchorX;
        public final double anchorY;
        public final double scale;
        public final double tx;
        public final double ty;
        public final float rotationDeg;

        public SelectionPreview(
                Set<UUID> strokeIds,
                Set<UUID> fillIds,
                Set<UUID> textBoxIds,
                double anchorX,
                double anchorY,
                double scale,
                double tx,
                double ty,
                float rotationDeg) {
            this.strokeIds = strokeIds;
            this.fillIds = fillIds;
            this.textBoxIds = textBoxIds;
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.scale = scale;
            this.tx = tx;
            this.ty = ty;
            this.rotationDeg = rotationDeg;
        }
    }

    // Patrón procedural determinista 128×128 (3 niveles de densidad de grafito, anclado a 51.2 pt de mundo).
    private static final int GRAIN_SIZE = 128;
    private static final float GRAIN_WORLD_PT = 51.2f;
    private static final byte[][] GRAIN_ALPHA_TIERS = buildDeterministicGrainTiers();

    private final StrokeMesher mesher = new StrokeMesher();
    private final StrokeMesher.RibbonMesh scratchMesh = new StrokeMesher.RibbonMesh();
    private final Path livePath = new Path();
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillWavePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillWaveRimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pencilPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix shaderMatrix = new Matrix();
    private final TextPaint textPaint = new TextPaint(
            Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);

    // Animaciones progresivas de coloreado (ColorDrop) activas en pantalla a 144 Hz.
    private final HashMap<UUID, FillRevealAnim> activeFillAnims = new HashMap<>();
    private final int[] waveColorsScratch = new int[4];
    private final float[] waveStopsScratch = new float[] { 0f, 0.76f, 0.90f, 1.0f };

    private static final class FillRevealAnim {
        final double originWorldX;
        final double originWorldY;
        final float maxRadiusWorld;
        final long startMs;
        final long durationMs;

        FillRevealAnim(double originWorldX, double originWorldY, float maxRadiusWorld, long startMs, long durationMs) {
            this.originWorldX = originWorldX;
            this.originWorldY = originWorldY;
            this.maxRadiusWorld = maxRadiusWorld;
            this.startMs = startMs;
            this.durationMs = durationMs;
        }
    }

    private final ArrayList<Stroke> visibleStrokes = new ArrayList<>(256);
    private final ArrayList<FillRegion> visibleFills = new ArrayList<>(64);
    private final ArrayList<TextBox> visibleTexts = new ArrayList<>(32);

    // Cachés LRU acotadas (purgadas en onTrimMemory).
    private final LruCache<UUID, CachedGeometry> pathCache = new LruCache<>(4000);
    private final LruCache<UUID, Path> fillPathCache = new LruCache<>(2000);
    private final LruCache<Long, BitmapShader> pencilShaderCache = new LruCache<>(24);
    private final LruCache<UUID, CachedTextLayout> textLayoutCache = new LruCache<>(500);

    private static final class CachedGeometry {
        final Path path;
        final boolean isDot;
        final float dotX, dotY, dotRadius;
        final float meanPressure;

        CachedGeometry(Path path, float meanPressure) {
            this.path = path;
            this.isDot = false;
            this.dotX = 0f;
            this.dotY = 0f;
            this.dotRadius = 0f;
            this.meanPressure = meanPressure;
        }

        CachedGeometry(float x, float y, float r, float meanPressure) {
            this.path = null;
            this.isDot = true;
            this.dotX = x;
            this.dotY = y;
            this.dotRadius = r;
            this.meanPressure = meanPressure;
        }
    }

    private static final class CachedTextLayout {
        final StaticLayout layout;
        final int colorArgb;

        CachedTextLayout(StaticLayout layout, int colorArgb) {
            this.layout = layout;
            this.colorArgb = colorArgb;
        }
    }

    public StrokeCanvasRenderer() {
        fillPaint.setStyle(Paint.Style.FILL);
        fillWavePaint.setStyle(Paint.Style.FILL);
        fillWaveRimPaint.setStyle(Paint.Style.STROKE);
        pencilPaint.setStyle(Paint.Style.FILL);
        pencilPaint.setFilterBitmap(true);
    }

    public void clearCache() {
        pathCache.evictAll();
        fillPathCache.evictAll();
        pencilShaderCache.evictAll();
        textLayoutCache.evictAll();
        activeFillAnims.clear();
    }

    /** Inicia una animación progresiva radial de coloreado desde el punto donde se soltó la gota. */
    public void startFillRevealAnimation(FillRegion fill, double originWorldX, double originWorldY) {
        if (fill == null || fill.vertexCount() < 3) return;
        double maxDist = 12.0;
        for (int i = 0, n = fill.vertexCount(); i < n; i++) {
            double vx = fill.originX + fill.dx[i];
            double vy = fill.originY + fill.dy[i];
            double d = Math.hypot(vx - originWorldX, vy - originWorldY);
            if (d > maxDist) maxDist = d;
        }
        float maxRadius = (float) (maxDist * 1.12);
        long durMs = Math.max(360L, Math.min(580L, 320L + (long) (maxRadius * 0.48f)));
        activeFillAnims.put(fill.id, new FillRevealAnim(
                originWorldX, originWorldY, maxRadius, SystemClock.uptimeMillis(), durMs));
    }

    /** Indica si queda alguna animación de coloreado en curso (para pedir siguiente frame a 144 Hz). */
    public boolean hasActiveFillAnimations() {
        return !activeFillAnims.isEmpty();
    }

    /** Mide con StaticLayout la altura real en pt de una caja de texto (usado al crear/editar). */
    public static float measureTextBoxHeightPt(String text, float maxWidthPt, float fontSizePt, int flags) {
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
        tp.setTextSize(fontSizePt);
        tp.setTypeface(resolveTypeface(flags));
        int w = Math.max(60, Math.round(maxWidthPt));
        StaticLayout sl = StaticLayout.Builder.obtain(text != null ? text : "", 0,
                        text != null ? text.length() : 0, tp, w)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.20f)
                .setIncludePad(false)
                .build();
        return Math.max(fontSizePt * 1.4f, sl.getHeight() + 6f);
    }

    /** Sobrecarga sin SelectionPreview (usada en exportación PNG/PDF). */
    public void renderPage(
            Canvas canvas,
            PageModel page,
            WorldCamera camera,
            TemplateRenderer templateRenderer,
            int viewW,
            int viewH,
            boolean includeTemplate,
            boolean forcePrintableLight,
            LiveStrokeBuffer liveBuffer,
            double predictedTipWorldX,
            double predictedTipWorldY,
            boolean hasPredictedTip) {
        renderPage(canvas, page, camera, templateRenderer, viewW, viewH, includeTemplate,
                forcePrintableLight, liveBuffer, predictedTipWorldX, predictedTipWorldY, hasPredictedTip, null);
    }

    /**
     * Renderiza la página completa respetando el orden Z canónico Z0 -> Z1 -> Z2 -> Z3 -> Z4 -> Z5.
     */
    public void renderPage(
            Canvas canvas,
            PageModel page,
            WorldCamera camera,
            TemplateRenderer templateRenderer,
            int viewW,
            int viewH,
            boolean includeTemplate,
            boolean forcePrintableLight,
            LiveStrokeBuffer liveBuffer,
            double predictedTipWorldX,
            double predictedTipWorldY,
            boolean hasPredictedTip,
            SelectionPreview selectionPreview) {
        Enums.ThemeId theme = page.theme;

        // Z0: Fondo de página + tinte opcional reversible.
        int bgColor = forcePrintableLight ? Enums.ThemeId.LIGHT.backgroundArgb : theme.backgroundArgb;
        if (!forcePrintableLight && page.backgroundTintArgb != 0) {
            bgColor = blendTintOverBackground(bgColor, page.backgroundTintArgb, 0.20f);
        }
        canvas.drawColor(bgColor);

        // Z1: Plantilla vectorial escalable con LOD.
        if (includeTemplate) {
            templateRenderer.drawTemplate(canvas, camera, viewW, viewH,
                    page.template, page.cellSize, theme, forcePrintableLight);
        }

        Rect2D visRect = camera.getVisibleWorldRect(viewW, viewH);
        page.queryVisibleFills(visRect, visibleFills);
        page.queryVisibleStrokes(visRect, visibleStrokes);
        page.queryVisibleTextBoxes(visRect, visibleTexts);

        float scale = (float) camera.getPxPerPt();
        double camX = camera.getCamX();
        double camY = camera.getCamY();

        // Z2: Regiones de relleno vectorial (FillRegion, detrás de Resaltador y Tinta).
        boolean allowRevealAnims = (liveBuffer != null && !forcePrintableLight);
        for (int i = 0, n = visibleFills.size(); i < n; i++) {
            FillRegion f = visibleFills.get(i);
            if (selectionPreview != null && selectionPreview.fillIds.contains(f.id)) continue;
            drawFillRegion(canvas, f, camX, camY, scale, theme, forcePrintableLight, allowRevealAnims);
        }

        // Z3: Pasada de Resaltador (seco + húmedo).
        for (int i = 0, n = visibleStrokes.size(); i < n; i++) {
            Stroke s = visibleStrokes.get(i);
            if (s.tool != Enums.ToolType.HIGHLIGHTER) continue;
            if (selectionPreview != null && selectionPreview.strokeIds.contains(s.id)) continue;
            drawCachedStroke(canvas, s, camX, camY, scale, theme, forcePrintableLight);
        }
        if (liveBuffer != null && liveBuffer.isActive() && liveBuffer.getTool() == Enums.ToolType.HIGHLIGHTER) {
            drawLiveBuffer(canvas, liveBuffer, camX, camY, scale, theme, forcePrintableLight,
                    predictedTipWorldX, predictedTipWorldY, hasPredictedTip);
        }

        // Z4: Pasada de Pluma y Lápiz texturizado (en orden Z relativo exacto).
        for (int i = 0, n = visibleStrokes.size(); i < n; i++) {
            Stroke s = visibleStrokes.get(i);
            if (s.tool != Enums.ToolType.PEN && s.tool != Enums.ToolType.PENCIL) continue;
            if (selectionPreview != null && selectionPreview.strokeIds.contains(s.id)) continue;
            drawCachedStroke(canvas, s, camX, camY, scale, theme, forcePrintableLight);
        }
        if (liveBuffer != null && liveBuffer.isActive()
                && (liveBuffer.getTool() == Enums.ToolType.PEN || liveBuffer.getTool() == Enums.ToolType.PENCIL)) {
            drawLiveBuffer(canvas, liveBuffer, camX, camY, scale, theme, forcePrintableLight,
                    predictedTipWorldX, predictedTipWorldY, hasPredictedTip);
        }

        // Z5: Cajas de texto (StaticLayout vectorial).
        for (int i = 0, n = visibleTexts.size(); i < n; i++) {
            TextBox tb = visibleTexts.get(i);
            if (selectionPreview != null && selectionPreview.textBoxIds.contains(tb.id)) continue;
            drawTextBox(canvas, tb, camX, camY, scale, theme, forcePrintableLight);
        }

        // Pasada GPU en vivo para elementos seleccionados con Lazo (0 reconstrucción de geometría a 144 Hz).
        if (selectionPreview != null) {
            float pivScreenX = (float) ((selectionPreview.anchorX - camX) * scale);
            float pivScreenY = (float) ((selectionPreview.anchorY - camY) * scale);
            float txScreen = (float) (selectionPreview.tx * scale);
            float tyScreen = (float) (selectionPreview.ty * scale);
            float sc = (float) selectionPreview.scale;

            canvas.save();
            canvas.translate(txScreen + pivScreenX, tyScreen + pivScreenY);
            if (Math.abs(selectionPreview.rotationDeg) > 0.01f) {
                canvas.rotate(selectionPreview.rotationDeg);
            }
            canvas.scale(sc, sc);
            canvas.translate(-pivScreenX, -pivScreenY);

            for (int i = 0, n = page.fillCount(); i < n; i++) {
                FillRegion f = page.getFillAt(i);
                if (selectionPreview.fillIds.contains(f.id)) {
                    drawFillRegion(canvas, f, camX, camY, scale, theme, forcePrintableLight, false);
                }
            }
            for (int i = 0, n = page.strokeCount(); i < n; i++) {
                Stroke s = page.getStrokeAt(i);
                if (selectionPreview.strokeIds.contains(s.id)) {
                    drawCachedStroke(canvas, s, camX, camY, scale, theme, forcePrintableLight);
                }
            }
            for (int i = 0, n = page.textBoxCount(); i < n; i++) {
                TextBox tb = page.getTextBoxAt(i);
                if (selectionPreview.textBoxIds.contains(tb.id)) {
                    drawTextBox(canvas, tb, camX, camY, scale, theme, forcePrintableLight);
                }
            }
            canvas.restore();
        }
    }

    private void drawFillRegion(
            Canvas canvas, FillRegion fill, double camX, double camY,
            float scale, Enums.ThemeId theme, boolean forcePrintableLight, boolean allowRevealAnims) {
        Path p = fillPathCache.get(fill.id);
        if (p == null) {
            p = new Path();
            p.setFillType(Path.FillType.EVEN_ODD);
            p.moveTo(fill.dx[0], fill.dy[0]);
            for (int i = 1, n = fill.vertexCount(); i < n; i++) {
                p.lineTo(fill.dx[i], fill.dy[i]);
            }
            p.close();
            fillPathCache.put(fill.id, p);
        }

        int resolvedColor = fill.color.resolveWithOpacity(theme, forcePrintableLight, fill.opacity);
        float tx = (float) ((fill.originX - camX) * scale);
        float ty = (float) ((fill.originY - camY) * scale);

        FillRevealAnim anim = allowRevealAnims ? activeFillAnims.get(fill.id) : null;
        if (anim != null) {
            long elapsed = SystemClock.uptimeMillis() - anim.startMs;
            if (elapsed >= anim.durationMs) {
                activeFillAnims.remove(fill.id);
                anim = null;
            } else {
                float t = Math.max(0f, Math.min(1f, elapsed / (float) anim.durationMs));
                // Curva orgánica ease-out cúbica con frente suave húmedo expandiéndose desde la gota.
                float inv = 1f - t;
                float eased = 1f - inv * inv * inv;
                float curR = Math.max(2.5f, anim.maxRadiusWorld * (0.05f + 0.95f * eased));

                float localCx = (float) (anim.originWorldX - fill.originX);
                float localCy = (float) (anim.originWorldY - fill.originY);
                int baseAlpha = Color.alpha(resolvedColor);
                int rgb = resolvedColor & 0x00FFFFFF;

                waveColorsScratch[0] = resolvedColor;
                waveColorsScratch[1] = resolvedColor;
                waveColorsScratch[2] = (Math.round(baseAlpha * 0.84f) << 24) | rgb;
                waveColorsScratch[3] = rgb; // alfa = 0 en el borde exterior del frente

                fillWavePaint.setShader(new RadialGradient(
                        localCx, localCy, curR, waveColorsScratch, waveStopsScratch, Shader.TileMode.CLAMP));

                canvas.save();
                canvas.translate(tx, ty);
                canvas.scale(scale, scale);
                canvas.clipPath(p);
                canvas.drawCircle(localCx, localCy, curR, fillWavePaint);

                // Sutil brillo de frente líquido que desaparece suavemente al llegar a los bordes.
                int rimAlpha = Math.round(92f * inv * (baseAlpha / 255f));
                if (rimAlpha > 2) {
                    fillWaveRimPaint.setColor((rimAlpha << 24) | 0x00FFFBF6);
                    fillWaveRimPaint.setStrokeWidth(Math.max(1.2f, Math.min(6.0f, curR * 0.045f)));
                    canvas.drawCircle(localCx, localCy, curR * 0.86f, fillWaveRimPaint);
                }
                canvas.restore();
                return;
            }
        }

        fillPaint.setColor(resolvedColor);
        canvas.save();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        canvas.drawPath(p, fillPaint);
        canvas.restore();
    }

    private void drawCachedStroke(
            Canvas canvas,
            Stroke stroke,
            double camX,
            double camY,
            float scale,
            Enums.ThemeId theme,
            boolean forcePrintableLight) {
        CachedGeometry geom = pathCache.get(stroke.id);
        if (geom == null) {
            mesher.buildMesh(stroke, scratchMesh);
            float meanP = (stroke.tool == Enums.ToolType.PENCIL) ? StrokeMesher.computeMeanPressure(stroke) : 0.55f;
            if (scratchMesh.isSingleDot) {
                geom = new CachedGeometry(scratchMesh.dotX, scratchMesh.dotY, scratchMesh.dotRadius, meanP);
            } else {
                Path p = buildPathFromMesh(scratchMesh, new Path());
                geom = new CachedGeometry(p, meanP);
            }
            pathCache.put(stroke.id, geom);
        }

        float tx = (float) ((stroke.originX - camX) * scale);
        float ty = (float) ((stroke.originY - camY) * scale);

        canvas.save();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);

        if (stroke.tool == Enums.ToolType.PENCIL) {
            Paint pp = preparePencilPaint(stroke.color.resolveArgb(theme, forcePrintableLight),
                    stroke.opacity, geom.meanPressure, stroke.originX, stroke.originY);
            if (geom.isDot) {
                canvas.drawCircle(geom.dotX, geom.dotY, geom.dotRadius, pp);
            } else if (geom.path != null) {
                canvas.drawPath(geom.path, pp);
            }
        } else {
            float opacity = effectiveOpacity(stroke.tool, stroke.opacity, theme, forcePrintableLight);
            fillPaint.setColor(stroke.color.resolveWithOpacity(theme, forcePrintableLight, opacity));
            if (geom.isDot) {
                canvas.drawCircle(geom.dotX, geom.dotY, geom.dotRadius, fillPaint);
            } else if (geom.path != null) {
                canvas.drawPath(geom.path, fillPaint);
            }
        }
        canvas.restore();
    }

    private void drawLiveBuffer(
            Canvas canvas,
            LiveStrokeBuffer live,
            double camX,
            double camY,
            float scale,
            Enums.ThemeId theme,
            boolean forcePrintableLight,
            double predX,
            double predY,
            boolean hasPred) {
        live.buildLiveMesh(mesher, scratchMesh);
        float tx = (float) ((live.getOriginX() - camX) * scale);
        float ty = (float) ((live.getOriginY() - camY) * scale);

        canvas.save();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);

        Paint activePaint;
        if (live.getTool() == Enums.ToolType.PENCIL) {
            float lastP = live.getCount() > 0 ? live.getPressure(live.getCount() - 1) : 0.55f;
            activePaint = preparePencilPaint(live.getColor().resolveArgb(theme, forcePrintableLight),
                    live.getOpacity(), lastP, live.getOriginX(), live.getOriginY());
        } else {
            float opacity = effectiveOpacity(live.getTool(), live.getOpacity(), theme, forcePrintableLight);
            fillPaint.setColor(live.getColor().resolveWithOpacity(theme, forcePrintableLight, opacity));
            activePaint = fillPaint;
        }

        if (scratchMesh.isSingleDot) {
            canvas.drawCircle(scratchMesh.dotX, scratchMesh.dotY, scratchMesh.dotRadius, activePaint);
        } else if (scratchMesh.count >= 3) {
            buildPathFromMesh(scratchMesh, livePath);
            canvas.drawPath(livePath, activePaint);
        }

        // Punta predictiva efímera (API 34 MotionPredictor): solo dibujar si está pegada a la punta real
        // (evita gotas sueltas flotando delante de trazos gruesos rápidos).
        if (hasPred && live.getCount() > 0
                && (live.getTool() == Enums.ToolType.PEN || live.getTool() == Enums.ToolType.PENCIL)
                && Double.isFinite(predX) && Double.isFinite(predY)) {
            float relPredX = (float) (predX - live.getOriginX());
            float relPredY = (float) (predY - live.getOriginY());
            int lastIdx = live.getCount() - 1;
            float gap = (float) Math.hypot(relPredX - live.getDx(lastIdx), relPredY - live.getDy(lastIdx));
            if (gap <= Math.max(4.0f, live.getBaseWidthPt() * 0.70f)) {
                canvas.drawCircle(relPredX, relPredY, live.getBaseWidthPt() * 0.35f, activePaint);
            }
        }
        canvas.restore();
    }

    private void drawTextBox(
            Canvas canvas, TextBox tb, double camX, double camY,
            float scale, Enums.ThemeId theme, boolean forcePrintableLight) {
        int resolvedColor = tb.color.resolveWithOpacity(theme, forcePrintableLight, tb.opacity);
        CachedTextLayout cached = textLayoutCache.get(tb.id);
        if (cached == null || cached.colorArgb != resolvedColor) {
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG | Paint.LINEAR_TEXT_FLAG);
            tp.setTextSize(tb.fontSizePt);
            tp.setTypeface(resolveTypeface(tb.flags));
            tp.setColor(resolvedColor);
            int w = Math.max(60, Math.round(tb.maxWidthPt));
            StaticLayout sl = StaticLayout.Builder.obtain(tb.text, 0, tb.text.length(), tp, w)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(0f, 1.20f)
                    .setIncludePad(false)
                    .build();
            cached = new CachedTextLayout(sl, resolvedColor);
            textLayoutCache.put(tb.id, cached);
        }

        float tx = (float) ((tb.x - camX) * scale);
        float ty = (float) ((tb.y - camY) * scale);

        canvas.save();
        canvas.translate(tx, ty);
        canvas.scale(scale, scale);
        cached.layout.draw(canvas);
        canvas.restore();
    }

    /**
     * Prepara el Paint del Lápiz con BitmapShader pre-tintado (sin ColorFilter) y fase anclada
     * al espacio de mundo (51.2 pt/tile), garantizando paridad en Pantalla 144 Hz, PNG y PDF.
     */
    private Paint preparePencilPaint(int resolvedArgb, float storedOpacity, float meanPressure,
                                     double originX, double originY) {
        int tier = (meanPressure < 0.38f) ? 0 : (meanPressure <= 0.72f ? 1 : 2);
        int rgb = resolvedArgb & 0x00FFFFFF;
        long key = (((long) tier) << 32) | (rgb & 0xFFFFFFFFL);
        BitmapShader shader = pencilShaderCache.get(key);
        if (shader == null) {
            Bitmap tile = createTintedGrainBitmap(tier, rgb);
            shader = new BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
            pencilShaderCache.put(key, shader);
        }

        // Anclaje exacto al espacio de mundo: el grano jamás "nada" al hacer pan/zoom.
        float phaseX = (float) (-(((originX % GRAIN_WORLD_PT) + GRAIN_WORLD_PT) % GRAIN_WORLD_PT));
        float phaseY = (float) (-(((originY % GRAIN_WORLD_PT) + GRAIN_WORLD_PT) % GRAIN_WORLD_PT));
        shaderMatrix.setScale(GRAIN_WORLD_PT / GRAIN_SIZE, GRAIN_WORLD_PT / GRAIN_SIZE);
        shaderMatrix.postTranslate(phaseX, phaseY);
        shader.setLocalMatrix(shaderMatrix);

        pencilPaint.setShader(shader);
        float effAlpha = Math.max(0.22f, Math.min(0.96f, storedOpacity * (0.58f + 0.42f * meanPressure)));
        pencilPaint.setAlpha(Math.round(effAlpha * 255f));
        return pencilPaint;
    }

    private static Bitmap createTintedGrainBitmap(int tier, int rgb) {
        byte[] alphaMap = GRAIN_ALPHA_TIERS[tier];
        int[] pixels = new int[GRAIN_SIZE * GRAIN_SIZE];
        for (int i = 0; i < pixels.length; i++) {
            int a = alphaMap[i] & 0xFF;
            pixels[i] = (a << 24) | rgb;
        }
        Bitmap bmp = Bitmap.createBitmap(pixels, GRAIN_SIZE, GRAIN_SIZE, Bitmap.Config.ARGB_8888);
        bmp.setHasMipMap(true);
        return bmp;
    }

    /**
     * Genera 3 máscaras de grano de papel/grafito sin costuras (128×128) mediante SplitMix64 determinista.
     * Replicable 1:1 en Swift/iOS para fidelidad idéntica del formato .lienzo.
     */
    private static byte[][] buildDeterministicGrainTiers() {
        byte[][] tiers = new byte[3][GRAIN_SIZE * GRAIN_SIZE];
        float[] coarse = new float[32 * 32];
        long state = 0x4C4E5A504752414EL; // Semilla fija "LNZPGRAN"
        for (int i = 0; i < coarse.length; i++) {
            state = splitMix64(state);
            coarse[i] = ((state >>> 40) & 0xFFFFFF) / (float) 0x1000000;
        }

        for (int y = 0; y < GRAIN_SIZE; y++) {
            float fy = (y / (float) GRAIN_SIZE) * 32f;
            int y0 = ((int) fy) & 31;
            int y1 = (y0 + 1) & 31;
            float ty = fy - (int) fy;

            for (int x = 0; x < GRAIN_SIZE; x++) {
                float fx = (x / (float) GRAIN_SIZE) * 32f;
                int x0 = ((int) fx) & 31;
                int x1 = (x0 + 1) & 31;
                float tx = fx - (int) fx;

                float top = coarse[y0 * 32 + x0] * (1f - tx) + coarse[y0 * 32 + x1] * tx;
                float bot = coarse[y1 * 32 + x0] * (1f - tx) + coarse[y1 * 32 + x1] * tx;
                float lowFreq = top * (1f - ty) + bot * ty;

                state = splitMix64(state);
                float highFreq = ((state >>> 40) & 0xFFFFFF) / (float) 0x1000000;

                // Combina poros de fibra de papel (baja frecuencia) con grano fino de grafito.
                float height = 0.45f * lowFreq + 0.55f * highFreq;
                int idx = y * GRAIN_SIZE + x;

                // Nivel 0 (suave): poros muy abiertos (~45% cobertura).
                tiers[0][idx] = (byte) Math.round(smoothRamp(0.46f, 0.86f, height) * 210f);
                // Nivel 1 (medio HB): textura rica equilibrada (~74% cobertura).
                tiers[1][idx] = (byte) Math.round(smoothRamp(0.24f, 0.68f, height) * 238f);
                // Nivel 2 (firme 4B): grafito denso con micro-poros (~92% cobertura).
                tiers[2][idx] = (byte) Math.round(smoothRamp(0.08f, 0.44f, height) * 252f);
            }
        }
        return tiers;
    }

    private static float smoothRamp(float e0, float e1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - e0) / Math.max(1e-4f, e1 - e0)));
        return t * t * (3f - 2f * t);
    }

    private static long splitMix64(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static Typeface resolveTypeface(int flags) {
        boolean bold = (flags & TextBox.FLAG_BOLD) != 0;
        boolean italic = (flags & TextBox.FLAG_ITALIC) != 0;
        int style = (bold ? Typeface.BOLD : 0) | (italic ? Typeface.ITALIC : 0);
        return Typeface.create(Typeface.SANS_SERIF, style);
    }

    private static int blendTintOverBackground(int baseArgb, int tintArgb, float weight) {
        float inv = 1f - weight;
        int r = Math.round(Color.red(baseArgb) * inv + Color.red(tintArgb) * weight);
        int g = Math.round(Color.green(baseArgb) * inv + Color.green(tintArgb) * weight);
        int b = Math.round(Color.blue(baseArgb) * inv + Color.blue(tintArgb) * weight);
        return Color.argb(255, Math.min(255, r), Math.min(255, g), Math.min(255, b));
    }

    private static Path buildPathFromMesh(StrokeMesher.RibbonMesh mesh, Path target) {
        target.reset();
        target.setFillType(Path.FillType.WINDING);
        if (mesh.count < 3) return target;
        target.moveTo(mesh.x[0], mesh.y[0]);
        for (int i = 1; i < mesh.count; i++) {
            target.lineTo(mesh.x[i], mesh.y[i]);
        }
        target.close();
        return target;
    }

    private static float effectiveOpacity(
            Enums.ToolType tool,
            float storedOpacity,
            Enums.ThemeId theme,
            boolean forcePrintableLight) {
        if (tool != Enums.ToolType.HIGHLIGHTER) {
            return storedOpacity;
        }
        boolean dark = !forcePrintableLight && theme != null && theme.isDark();
        return dark ? Math.max(0.22f, Math.min(0.55f, storedOpacity)) : Math.max(0.18f, Math.min(0.50f, storedOpacity));
    }
}
