package mx.lienzo.app.ui;

import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;

import mx.lienzo.core.engine.SaoArcController;
import mx.lienzo.core.model.ColorToken;
import mx.lienzo.core.model.Enums;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Menú radial interactivo estilo SAO v1.1 dibujado directamente sobre el Canvas acelerado (144 Hz).
 *
 * Anatomía concéntrica sin solapamientos (radio máx. 160 dp, auto-escalado en pantalla dividida):
 * - Núcleo central (r = 30 dp): Color activo; toque expande paleta, arrastre hacia el lienzo ejecuta
 *   relleno vectorial instantáneo (ColorDrop Fill); al arrastrar un arco muestra vista previa 1:1.
 * - Anillo interior izquierdo (r = 82 dp): últimos 6 colores guardados (toque selecciona, arrastre ColorDrop).
 * - Anillo interior derecho (r = 82 dp): 5 herramientas (Pluma, Lápiz, Resaltador, Borrador, Lazo).
 * - Arco deslizable continuo SUPERIOR (-145° a -35°): grosor continuo de escritura (auto-activa escritura).
 * - Arco deslizable continuo INFERIOR (+145° a +35°): tamaño base de borrador (auto-activa borrador).
 * - Bahía contextual derecha (-18°..+18°): chips 1-toque Precisión | Trazo para Borrador, o 3 opacidades
 *   para Resaltador.
 */
public final class SaoRadialOverlay {

    public interface Callback {
        void onSelectTool(Enums.ToolType tool);
        void onSelectColor(ColorToken token);
        void onPreviewWritingWidth(float widthPt);
        void onCommitWritingWidth(float widthPt);
        void onPreviewEraserRadius(float radiusPt);
        void onCommitEraserRadius(float radiusPt);
        void onSelectOpacity(float opacity);
        void onSetEraserPrecisionMode(boolean precisionMode);
        void onColorDropFill(ColorToken token, float dropScreenX, float dropScreenY);
        void onRequestClose();
    }

    public static final float[] HIGHLIGHTER_OPACITIES = new float[] { 0.24f, 0.36f, 0.50f };

    private static final float OUTER_RADIUS_DP = 160f;
    private static final float CORE_RADIUS_DP = 30f;
    private static final float INNER_RING_DP = 82f;
    private static final float CONTEXT_RING_DP = 136f;
    private static final long ANIM_DURATION_MS = 165L;

    private final Callback callback;
    private final float baseDensity;
    private float effDensity;
    private final SaoArcController arcController = new SaoArcController();

    private boolean visible = false;
    private boolean paletteExpanded = false;
    private long openStartMs = 0L;

    private float centerX;
    private float centerY;

    // Estado visual reflejado del lienzo.
    private Enums.ToolType activeTool = Enums.ToolType.PEN;
    private Enums.ToolType activeWritingTool = Enums.ToolType.PEN;
    private Enums.ThemeId activeTheme = Enums.ThemeId.CHARCOAL_DARK;
    private ColorToken activeColor = ColorToken.adaptivePrimary();
    private float writingWidthPt = 2.4f;
    private float eraserRadiusPt = 11.0f;
    private float activeOpacity = 0.36f;
    private boolean precisionEraserMode = true;
    private List<ColorToken> recentColors = new ArrayList<>();

    // Seguimiento de puntero para nodos, arcos continuos y ColorDrop Fill.
    private RadialNode pendingNode = null;
    private float downX, downY;
    private boolean colorDropActive = false;
    private ColorToken colorDropToken = null;
    private float colorDropX, colorDropY;

    // Etiquetas localizadas.
    private String lblColor = "Color";
    private String lblPen = "Pluma";
    private String lblPencil = "Lápiz";
    private String lblHighlighter = "Resaltador";
    private String lblEraser = "Borrador";
    private String lblLasso = "Lazo";
    private String lblPrecShort = "Prec.";
    private String lblStrokeShort = "Trazo";

    // Pinceles y geometrías pre-alojados (cero asignaciones en onDraw a 144 Hz).
    private final Paint backdropPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokeHairline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint accentStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint writingArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eraserArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint nodeFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint swatchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoGlyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path iconPath = new Path();
    private final RectF scratchRect = new RectF();
    private final RectF arcRect = new RectF();

    // Nodos discretos (0=core, 1=tool, 2=recentColor, 3=paletteColor, 5=opacity, 6=eraserModeToggle).
    private static final class RadialNode {
        float x, y, r;
        int kind;
        int index;
        ColorToken token;
        Enums.ToolType tool;
        float value;
        boolean boolFlag;
    }

    private final ArrayList<RadialNode> nodes = new ArrayList<>(36);

    public SaoRadialOverlay(float density, Callback callback) {
        this.baseDensity = density;
        this.effDensity = density;
        this.callback = callback;

        backdropPaint.setStyle(Paint.Style.FILL);
        backdropPaint.setColor(0xEB1D1B1A);

        ringBgPaint.setStyle(Paint.Style.FILL);
        ringBgPaint.setColor(0xF5272523);

        strokeHairline.setStyle(Paint.Style.STROKE);
        strokeHairline.setColor(0xFF47423D);

        accentStroke.setStyle(Paint.Style.STROKE);
        accentStroke.setColor(ColorToken.ACCENT_TERRACOTTA);

        trackBgPaint.setStyle(Paint.Style.STROKE);
        trackBgPaint.setStrokeCap(Paint.Cap.ROUND);
        trackBgPaint.setColor(0xFF36322E);

        writingArcPaint.setStyle(Paint.Style.STROKE);
        writingArcPaint.setStrokeCap(Paint.Cap.ROUND);
        writingArcPaint.setColor(0xFFE8DED1);

        eraserArcPaint.setStyle(Paint.Style.STROKE);
        eraserArcPaint.setStrokeCap(Paint.Cap.ROUND);
        eraserArcPaint.setColor(0xFFD9644A);

        thumbFillPaint.setStyle(Paint.Style.FILL);
        nodeFillPaint.setStyle(Paint.Style.FILL);
        swatchPaint.setStyle(Paint.Style.FILL);

        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);

        lassoGlyphPaint.setStyle(Paint.Style.STROKE);
        lassoGlyphPaint.setStrokeCap(Paint.Cap.ROUND);

        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setColor(0xFFD8D3CA);

        valuePaint.setTextAlign(Paint.Align.CENTER);
        valuePaint.setFakeBoldText(true);
        valuePaint.setColor(0xFFFFFBF6);

        applyScaledPaintMetrics();
    }

    public void setLabels(
            String color,
            String pen,
            String pencil,
            String highlighter,
            String eraser,
            String lasso,
            String precShort,
            String strokeShort) {
        this.lblColor = color;
        this.lblPen = pen;
        this.lblPencil = pencil;
        this.lblHighlighter = highlighter;
        this.lblEraser = eraser;
        this.lblLasso = lasso;
        this.lblPrecShort = precShort;
        this.lblStrokeShort = strokeShort;
    }

    public void syncState(
            Enums.ToolType tool,
            Enums.ToolType lastWriting,
            Enums.ThemeId theme,
            ColorToken color,
            float writingWidthPt,
            float eraserRadiusPt,
            float opacity,
            boolean precisionMode,
            List<ColorToken> recents) {
        this.activeTool = tool;
        this.activeWritingTool = (lastWriting != null && lastWriting.isWritingTool()) ? lastWriting : Enums.ToolType.PEN;
        this.activeTheme = theme;
        this.activeColor = color;
        this.writingWidthPt = writingWidthPt;
        this.eraserRadiusPt = eraserRadiusPt;
        this.activeOpacity = opacity;
        this.precisionEraserMode = precisionMode;
        this.recentColors = new ArrayList<>(recents);
        if (visible && !arcController.isCapturing() && !colorDropActive) {
            rebuildNodes();
        }
    }

    /** Actualiza el resaltado de herramienta activa en vivo durante el arrastre de un arco sin reconstruir nodos. */
    public void setActiveToolLive(Enums.ToolType tool) {
        if (tool != null) {
            this.activeTool = tool;
            if (tool.isWritingTool()) {
                this.activeWritingTool = tool;
            }
        }
    }

    public boolean isVisible() {
        return visible;
    }

    public boolean isCapturingDrag() {
        return visible && (arcController.isCapturing() || colorDropActive);
    }

    public boolean isAnimating() {
        return visible && (SystemClock.uptimeMillis() - openStartMs) < ANIM_DURATION_MS;
    }

    public void open(float requestedX, float requestedY, int viewW, int viewH,
                     int insetLeft, int insetTop, int insetRight, int insetBottom) {
        float availW = Math.max(120f, viewW - insetLeft - insetRight);
        float availH = Math.max(120f, viewH - insetTop - insetBottom - 48f * baseDensity);
        float minSide = Math.min(availW, availH);
        float neededDiam = (OUTER_RADIUS_DP + 16f) * 2f * baseDensity;
        float uiScale = Math.max(0.68f, Math.min(1.0f, (minSide * 0.90f) / neededDiam));
        this.effDensity = baseDensity * uiScale;
        applyScaledPaintMetrics();

        float outerR = (OUTER_RADIUS_DP + 14f) * effDensity;
        float minX = insetLeft + outerR;
        float maxX = Math.max(minX, viewW - insetRight - outerR);
        float minY = insetTop + outerR + 48f * baseDensity;
        float maxY = Math.max(minY, viewH - insetBottom - outerR);

        this.centerX = Math.max(minX, Math.min(maxX, requestedX));
        this.centerY = Math.max(minY, Math.min(maxY, requestedY));
        this.paletteExpanded = false;
        this.pendingNode = null;
        this.colorDropActive = false;
        this.colorDropToken = null;
        this.arcController.resetCapture();
        this.visible = true;
        this.openStartMs = SystemClock.uptimeMillis();
        rebuildNodes();
    }

    public void close() {
        this.visible = false;
        this.paletteExpanded = false;
        this.pendingNode = null;
        this.colorDropActive = false;
        this.colorDropToken = null;
        this.arcController.resetCapture();
    }

    public boolean isPointInside(float x, float y) {
        if (!visible) return false;
        float outerR = (OUTER_RADIUS_DP + 14f) * effDensity;
        float dx = x - centerX;
        float dy = y - centerY;
        return dx * dx + dy * dy <= outerR * outerR;
    }

    public boolean onTouchEvent(int actionMasked, float x, float y) {
        if (!visible) return false;

        switch (actionMasked) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                downX = x;
                downY = y;
                pendingNode = null;
                colorDropActive = false;
                colorDropToken = null;

                // 1. Probar los 2 arcos deslizables continuos (solo en vista principal).
                if (!paletteExpanded) {
                    SaoArcController.ArcId hitArc = arcController.tryBeginDrag(x, y, centerX, centerY, effDensity);
                    if (hitArc != SaoArcController.ArcId.NONE) {
                        updateCapturedArcValue(x, y, false);
                        return true;
                    }
                }

                // 2. Probar nodos discretos.
                pendingNode = findNodeAt(x, y);
                return pendingNode != null || isPointInside(x, y);
            }

            case MotionEvent.ACTION_MOVE: {
                if (arcController.isCapturing()) {
                    updateCapturedArcValue(x, y, false);
                    return true;
                }
                if (colorDropActive) {
                    colorDropX = x;
                    colorDropY = y;
                    return true;
                }
                if (pendingNode != null) {
                    double moved = Math.hypot(x - downX, y - downY);
                    // Arrastrar el núcleo de Color o un color reciente inicia ColorDrop Fill instantáneo.
                    if ((pendingNode.kind == 0 || pendingNode.kind == 2) && moved > 20f * effDensity) {
                        colorDropActive = true;
                        colorDropToken = (pendingNode.kind == 0) ? activeColor : pendingNode.token;
                        colorDropX = x;
                        colorDropY = y;
                        pendingNode = null;
                        return true;
                    }
                    if (moved > 16f * effDensity) {
                        pendingNode = null;
                    }
                    return true;
                }
                return isPointInside(x, y);
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                if (arcController.isCapturing()) {
                    updateCapturedArcValue(x, y, true);
                    arcController.resetCapture();
                    return true;
                }
                if (colorDropActive) {
                    ColorToken dropTok = colorDropToken;
                    colorDropActive = false;
                    colorDropToken = null;
                    float distFromCenter = (float) Math.hypot(x - centerX, y - centerY);
                    if (dropTok != null && distFromCenter > OUTER_RADIUS_DP * 0.65f * effDensity) {
                        callback.onColorDropFill(dropTok, x, y);
                        callback.onRequestClose();
                    }
                    return true;
                }
                if (pendingNode != null) {
                    RadialNode n = pendingNode;
                    pendingNode = null;
                    float dx = x - n.x;
                    float dy = y - n.y;
                    float releaseR = n.r + 12f * effDensity;
                    if (dx * dx + dy * dy <= releaseR * releaseR) {
                        executeNodeAction(n);
                    }
                    return true;
                }
                return isPointInside(x, y);
            }

            case MotionEvent.ACTION_CANCEL: {
                if (arcController.isCapturing()) {
                    commitCurrentArcValue();
                    arcController.resetCapture();
                }
                colorDropActive = false;
                colorDropToken = null;
                pendingNode = null;
                return true;
            }

            default:
                return isPointInside(x, y);
        }
    }

    private void updateCapturedArcValue(float x, float y, boolean commit) {
        float u = arcController.evaluateCapturedNormalized(x, y, centerX, centerY, effDensity);
        if (Float.isFinite(u)) {
            if (arcController.getCapturedArc() == SaoArcController.ArcId.WRITING_WIDTH) {
                float w = SaoArcController.normalizedToWidthPt(activeWritingTool, u);
                this.writingWidthPt = w;
                if (commit) {
                    callback.onCommitWritingWidth(w);
                } else {
                    callback.onPreviewWritingWidth(w);
                }
            } else if (arcController.getCapturedArc() == SaoArcController.ArcId.ERASER_SIZE) {
                float r = SaoArcController.normalizedToWidthPt(Enums.ToolType.PRECISION_ERASER, u);
                this.eraserRadiusPt = r;
                if (commit) {
                    callback.onCommitEraserRadius(r);
                } else {
                    callback.onPreviewEraserRadius(r);
                }
            }
        } else if (commit) {
            commitCurrentArcValue();
        }
    }

    private void commitCurrentArcValue() {
        if (arcController.getCapturedArc() == SaoArcController.ArcId.WRITING_WIDTH) {
            callback.onCommitWritingWidth(writingWidthPt);
        } else if (arcController.getCapturedArc() == SaoArcController.ArcId.ERASER_SIZE) {
            callback.onCommitEraserRadius(eraserRadiusPt);
        }
    }

    private RadialNode findNodeAt(float x, float y) {
        for (int i = nodes.size() - 1; i >= 0; i--) {
            RadialNode n = nodes.get(i);
            float dx = x - n.x;
            float dy = y - n.y;
            float hitR = n.r + 5f * effDensity;
            if (dx * dx + dy * dy <= hitR * hitR) {
                return n;
            }
        }
        return null;
    }

    private void executeNodeAction(RadialNode n) {
        if (n.kind == 0) {
            paletteExpanded = !paletteExpanded;
            rebuildNodes();
        } else if (n.kind == 1) {
            paletteExpanded = false;
            if (n.tool.isEraserTool()) {
                Enums.ToolType target = precisionEraserMode
                        ? Enums.ToolType.PRECISION_ERASER
                        : Enums.ToolType.STROKE_ERASER;
                callback.onSelectTool(target);
            } else {
                callback.onSelectTool(n.tool);
            }
        } else if (n.kind == 2 || n.kind == 3) {
            paletteExpanded = false;
            callback.onSelectColor(n.token);
            callback.onRequestClose();
        } else if (n.kind == 5) {
            callback.onSelectOpacity(n.value);
        } else if (n.kind == 6) {
            precisionEraserMode = n.boolFlag;
            callback.onSetEraserPrecisionMode(n.boolFlag);
        }
    }

    public void draw(Canvas canvas) {
        if (!visible) return;

        float tRaw = Math.min(1f, (SystemClock.uptimeMillis() - openStartMs) / (float) ANIM_DURATION_MS);
        float t = 1f - (1f - tRaw) * (1f - tRaw) * (1f - tRaw);
        // Atenuar SAO durante ColorDrop para que el usuario vea claramente dónde suelta el color.
        float dim = colorDropActive ? 0.22f : 1.0f;
        float effAlpha = t * dim;

        float outerR = OUTER_RADIUS_DP * effDensity;
        float innerTrackR = INNER_RING_DP * effDensity;

        canvas.save();
        canvas.translate(centerX, centerY);
        float scale = 0.84f + 0.16f * t;
        canvas.scale(scale, scale);
        canvas.translate(-centerX, -centerY);

        backdropPaint.setAlpha((int) (235 * effAlpha));
        canvas.drawCircle(centerX, centerY, outerR, backdropPaint);

        strokeHairline.setAlpha((int) (220 * effAlpha));
        canvas.drawCircle(centerX, centerY, outerR, strokeHairline);
        canvas.drawCircle(centerX, centerY, innerTrackR, strokeHairline);

        if (!paletteExpanded) {
            drawContinuousSliderArcs(canvas, effAlpha);
        }
        for (int i = 0; i < nodes.size(); i++) {
            drawNode(canvas, nodes.get(i), effAlpha);
        }
        canvas.restore();

        // Gota flotante de ColorDrop bajo la punta mientras el usuario arrastra el color sobre el lienzo.
        if (colorDropActive && colorDropToken != null) {
            int col = colorDropToken.resolveArgb(activeTheme, false);
            float dr = 18f * baseDensity;
            swatchPaint.setColor(col);
            canvas.drawCircle(colorDropX, colorDropY, dr, swatchPaint);
            accentStroke.setAlpha(255);
            canvas.drawCircle(colorDropX, colorDropY, dr + 2f * baseDensity, accentStroke);
        }
    }

    private void drawContinuousSliderArcs(Canvas canvas, float t) {
        int a255 = (int) (255 * t);
        float sliderR = SaoArcController.SLIDER_RING_DP * effDensity;
        arcRect.set(centerX - sliderR, centerY - sliderR, centerX + sliderR, centerY + sliderR);

        // 1. Arco SUPERIOR: Grosor de escritura (Pluma / Lápiz / Resaltador).
        float uWrite = SaoArcController.widthPtToNormalized(activeWritingTool, writingWidthPt);
        boolean draggingWrite = (arcController.getCapturedArc() == SaoArcController.ArcId.WRITING_WIDTH);

        trackBgPaint.setAlpha((int) (225 * t));
        canvas.drawArc(arcRect, SaoArcController.TOP_START_DEG, SaoArcController.TOP_SWEEP_DEG, false, trackBgPaint);

        writingArcPaint.setColor(draggingWrite ? 0xFFFFFBF6 : 0xFFE5DCD0);
        writingArcPaint.setAlpha(a255);
        float writeSweep = Math.max(2f, SaoArcController.TOP_SWEEP_DEG * uWrite);
        canvas.drawArc(arcRect, SaoArcController.TOP_START_DEG, writeSweep, false, writingArcPaint);

        float writeAngleRad = (float) Math.toRadians(
                SaoArcController.normalizedToAngleDeg(SaoArcController.ArcId.WRITING_WIDTH, uWrite));
        drawSliderThumb(canvas,
                centerX + (float) Math.cos(writeAngleRad) * sliderR,
                centerY + (float) Math.sin(writeAngleRad) * sliderR,
                draggingWrite ? 11.5f * effDensity : 9.0f * effDensity,
                0xFFF5EFE3, draggingWrite ? ColorToken.ACCENT_TERRACOTTA : 0xFF5A544D, a255);

        double topIconRad = Math.toRadians(-157.0);
        iconPaint.setColor(activeTool.isWritingTool() ? 0xFFF5EFE3 : 0xFFA59E94);
        iconPaint.setAlpha(a255);
        drawToolGlyph(canvas, activeWritingTool,
                centerX + (float) Math.cos(topIconRad) * sliderR,
                centerY + (float) Math.sin(topIconRad) * sliderR,
                7.5f * effDensity);

        // 2. Arco INFERIOR: Tamaño base de Borrador (+145° a +35°, izq->der).
        float uErase = SaoArcController.widthPtToNormalized(Enums.ToolType.PRECISION_ERASER, eraserRadiusPt);
        boolean draggingErase = (arcController.getCapturedArc() == SaoArcController.ArcId.ERASER_SIZE);

        trackBgPaint.setAlpha((int) (225 * t));
        canvas.drawArc(arcRect, SaoArcController.BOT_RIGHT_DEG, SaoArcController.TOP_SWEEP_DEG, false, trackBgPaint);

        eraserArcPaint.setColor(draggingErase ? 0xFFF28C74 : 0xFFD9644A);
        eraserArcPaint.setAlpha(a255);
        float eraseSweep = -Math.max(2f, SaoArcController.TOP_SWEEP_DEG * uErase);
        canvas.drawArc(arcRect, SaoArcController.BOT_LEFT_DEG, eraseSweep, false, eraserArcPaint);

        float eraseAngleRad = (float) Math.toRadians(
                SaoArcController.normalizedToAngleDeg(SaoArcController.ArcId.ERASER_SIZE, uErase));
        drawSliderThumb(canvas,
                centerX + (float) Math.cos(eraseAngleRad) * sliderR,
                centerY + (float) Math.sin(eraseAngleRad) * sliderR,
                draggingErase ? 11.5f * effDensity : 9.0f * effDensity,
                0xFFF28C74, 0xFF5E261B, a255);

        double botIconRad = Math.toRadians(157.0);
        iconPaint.setColor(activeTool.isEraserTool() ? 0xFFF28C74 : 0xFFB08479);
        iconPaint.setAlpha(a255);
        drawToolGlyph(canvas, Enums.ToolType.PRECISION_ERASER,
                centerX + (float) Math.cos(botIconRad) * sliderR,
                centerY + (float) Math.sin(botIconRad) * sliderR,
                7.5f * effDensity);
    }

    private void drawSliderThumb(Canvas canvas, float x, float y, float r, int fillColor, int ringColor, int alpha) {
        thumbFillPaint.setColor((alpha << 24) | (fillColor & 0x00FFFFFF));
        canvas.drawCircle(x, y, r, thumbFillPaint);
        accentStroke.setColor((alpha << 24) | (ringColor & 0x00FFFFFF));
        canvas.drawCircle(x, y, r, accentStroke);
        accentStroke.setColor(ColorToken.ACCENT_TERRACOTTA);
    }

    private void drawNode(Canvas canvas, RadialNode n, float alphaScale) {
        int a255 = (int) (255 * alphaScale);
        if (n.kind == 0) {
            ringBgPaint.setAlpha(a255);
            canvas.drawCircle(n.x, n.y, n.r, ringBgPaint);

            SaoArcController.ArcId activeDrag = arcController.getCapturedArc();
            if (activeDrag == SaoArcController.ArcId.WRITING_WIDTH) {
                int resolved = activeColor.resolveArgb(activeTheme, false);
                swatchPaint.setColor((a255 << 24) | (resolved & 0x00FFFFFF));
                float previewR = Math.max(2f * effDensity, Math.min(n.r - 5f * effDensity, writingWidthPt * 1.15f * effDensity));
                canvas.drawCircle(n.x, n.y, previewR, swatchPaint);
                accentStroke.setAlpha(a255);
                canvas.drawCircle(n.x, n.y, n.r, accentStroke);

                valuePaint.setAlpha(a255);
                String name = activeWritingTool == Enums.ToolType.HIGHLIGHTER ? lblHighlighter
                        : (activeWritingTool == Enums.ToolType.PENCIL ? lblPencil : lblPen);
                canvas.drawText(String.format(Locale.US, "%s · %.1f pt", name, writingWidthPt),
                        n.x, n.y + n.r + 13f * effDensity, valuePaint);
            } else if (activeDrag == SaoArcController.ArcId.ERASER_SIZE) {
                float previewR = Math.max(4f * effDensity, Math.min(n.r - 4f * effDensity, eraserRadiusPt * 0.72f * effDensity));
                eraserArcPaint.setAlpha(a255);
                float savedW = eraserArcPaint.getStrokeWidth();
                eraserArcPaint.setStrokeWidth(2.2f * effDensity);
                canvas.drawCircle(n.x, n.y, previewR, eraserArcPaint);
                eraserArcPaint.setStrokeWidth(savedW);

                accentStroke.setAlpha(a255);
                canvas.drawCircle(n.x, n.y, n.r, accentStroke);

                valuePaint.setAlpha(a255);
                canvas.drawText(String.format(Locale.US, "%s · %.0f pt", lblEraser, eraserRadiusPt),
                        n.x, n.y + n.r + 13f * effDensity, valuePaint);
            } else {
                int resolved = activeColor.resolveArgb(activeTheme, false);
                swatchPaint.setColor((a255 << 24) | (resolved & 0x00FFFFFF));
                canvas.drawCircle(n.x, n.y, n.r - 5.5f * effDensity, swatchPaint);

                accentStroke.setAlpha(a255);
                canvas.drawCircle(n.x, n.y, n.r, paletteExpanded ? accentStroke : strokeHairline);

                labelPaint.setAlpha(a255);
                labelPaint.setColor(0xFFECEAE4);
                canvas.drawText(lblColor, n.x, n.y + n.r + 12f * effDensity, labelPaint);
            }
        } else if (n.kind == 1) {
            boolean selected = n.tool.isEraserTool() ? activeTool.isEraserTool() : (n.tool == activeTool);
            nodeFillPaint.setColor(selected ? 0xFF3A2721 : 0xFF282624);
            nodeFillPaint.setAlpha(a255);
            canvas.drawCircle(n.x, n.y, n.r, nodeFillPaint);
            canvas.drawCircle(n.x, n.y, n.r, selected ? accentStroke : strokeHairline);

            iconPaint.setColor(selected ? 0xFFF5EFE3 : 0xFFC7C1B8);
            iconPaint.setAlpha(a255);
            drawToolGlyph(canvas, n.tool, n.x, n.y, n.r * 0.48f);

            // Mostrar etiqueta breve del modo seleccionado para mantener el anillo limpio y legible en ES/EN.
            if (selected) {
                labelPaint.setAlpha(a255);
                labelPaint.setColor(0xFFF5EFE3);
                canvas.drawText(labelForTool(n.tool), n.x, n.y + n.r + 10.5f * effDensity, labelPaint);
            }
        } else if (n.kind == 2 || n.kind == 3) {
            boolean selected = activeColor.equals(n.token);
            int resolved = n.token.resolveArgb(activeTheme, false);
            swatchPaint.setColor((a255 << 24) | (resolved & 0x00FFFFFF));
            canvas.drawCircle(n.x, n.y, n.r - 2.8f * effDensity, swatchPaint);
            canvas.drawCircle(n.x, n.y, n.r, selected ? accentStroke : strokeHairline);

            if (n.token.mode == Enums.ColorMode.ADAPTIVE_PRIMARY) {
                swatchPaint.setColor((a255 << 24) | 0x001A1A1A);
                float inner = n.r - 3.2f * effDensity;
                scratchRect.set(n.x - inner, n.y - inner, n.x + inner, n.y + inner);
                canvas.drawArc(scratchRect, -45f, 180f, true, swatchPaint);
            }
        } else if (n.kind == 5) {
            boolean selected = Math.abs(n.value - activeOpacity) < 0.04f;
            nodeFillPaint.setColor(selected ? 0xFF3A2721 : 0xFF252321);
            nodeFillPaint.setAlpha(a255);
            canvas.drawCircle(n.x, n.y, n.r, nodeFillPaint);
            canvas.drawCircle(n.x, n.y, n.r, selected ? accentStroke : strokeHairline);

            int resolved = activeColor.resolveWithOpacity(activeTheme, false, n.value);
            swatchPaint.setColor(resolved);
            canvas.drawCircle(n.x, n.y, n.r * 0.58f, swatchPaint);
        } else if (n.kind == 6) {
            boolean selected = (n.boolFlag == precisionEraserMode);
            float pillW = 24f * effDensity;
            float pillH = 13.5f * effDensity;
            scratchRect.set(n.x - pillW, n.y - pillH, n.x + pillW, n.y + pillH);
            nodeFillPaint.setColor(selected ? 0xFFC84B35 : 0xFF2B2825);
            nodeFillPaint.setAlpha(a255);
            canvas.drawRoundRect(scratchRect, pillH, pillH, nodeFillPaint);
            canvas.drawRoundRect(scratchRect, pillH, pillH, selected ? accentStroke : strokeHairline);
            labelPaint.setAlpha(a255);
            labelPaint.setColor(selected ? 0xFFFFFBF6 : 0xFFC8C2B8);
            canvas.drawText(n.boolFlag ? lblPrecShort : lblStrokeShort,
                    n.x, n.y + 3.5f * effDensity, labelPaint);
        }
    }

    private String labelForTool(Enums.ToolType t) {
        if (t == Enums.ToolType.PEN) return lblPen;
        if (t == Enums.ToolType.PENCIL) return lblPencil;
        if (t == Enums.ToolType.HIGHLIGHTER) return lblHighlighter;
        if (t == Enums.ToolType.LASSO) return lblLasso;
        return lblEraser;
    }

    private void drawToolGlyph(Canvas canvas, Enums.ToolType tool, float cx, float cy, float s) {
        iconPath.reset();
        if (tool == Enums.ToolType.PEN) {
            iconPath.moveTo(cx - s * 0.7f, cy + s * 0.7f);
            iconPath.lineTo(cx + s * 0.65f, cy - s * 0.65f);
            iconPath.moveTo(cx - s * 0.7f, cy + s * 0.7f);
            iconPath.lineTo(cx - s * 0.2f, cy + s * 0.55f);
            iconPath.lineTo(cx + s * 0.75f, cy - s * 0.4f);
            iconPath.lineTo(cx + s * 0.4f, cy - s * 0.75f);
            iconPath.lineTo(cx - s * 0.55f, cy + s * 0.2f);
            iconPath.close();
            canvas.drawPath(iconPath, iconPaint);
        } else if (tool == Enums.ToolType.PENCIL) {
            // Lápiz de grafito hexagonal con punta afilada y banda de madera.
            iconPath.moveTo(cx - s * 0.72f, cy + s * 0.72f);
            iconPath.lineTo(cx - s * 0.18f, cy + s * 0.56f);
            iconPath.lineTo(cx + s * 0.72f, cy - s * 0.34f);
            iconPath.lineTo(cx + s * 0.34f, cy - s * 0.72f);
            iconPath.lineTo(cx - s * 0.56f, cy + s * 0.18f);
            iconPath.close();
            iconPath.moveTo(cx - s * 0.52f, cy + s * 0.16f);
            iconPath.lineTo(cx - s * 0.16f, cy + s * 0.52f);
            iconPath.moveTo(cx + s * 0.16f, cy - s * 0.52f);
            iconPath.lineTo(cx + s * 0.52f, cy - s * 0.16f);
            canvas.drawPath(iconPath, iconPaint);
        } else if (tool == Enums.ToolType.HIGHLIGHTER) {
            iconPath.moveTo(cx - s * 0.7f, cy + s * 0.65f);
            iconPath.lineTo(cx - s * 0.1f, cy + s * 0.65f);
            iconPath.lineTo(cx + s * 0.7f, cy - s * 0.15f);
            iconPath.lineTo(cx + s * 0.15f, cy - s * 0.7f);
            iconPath.lineTo(cx - s * 0.65f, cy + s * 0.1f);
            iconPath.close();
            canvas.drawPath(iconPath, iconPaint);
        } else if (tool == Enums.ToolType.LASSO) {
            // Bucle punteado estilo lazo con nudo inferior.
            lassoGlyphPaint.setColor(iconPaint.getColor());
            lassoGlyphPaint.setAlpha(iconPaint.getAlpha());
            scratchRect.set(cx - s * 0.72f, cy - s * 0.58f, cx + s * 0.72f, cy + s * 0.36f);
            canvas.drawOval(scratchRect, lassoGlyphPaint);
            canvas.drawLine(cx - s * 0.1f, cy + s * 0.36f, cx + s * 0.35f, cy + s * 0.78f, iconPaint);
        } else {
            iconPath.moveTo(cx - s * 0.65f, cy + s * 0.25f);
            iconPath.lineTo(cx + s * 0.15f, cy - s * 0.55f);
            iconPath.lineTo(cx + s * 0.7f, cy);
            iconPath.lineTo(cx - s * 0.05f, cy + s * 0.65f);
            iconPath.lineTo(cx - s * 0.45f, cy + s * 0.65f);
            iconPath.close();
            iconPath.moveTo(cx - s * 0.65f, cy + s * 0.68f);
            iconPath.lineTo(cx + s * 0.7f, cy + s * 0.68f);
            canvas.drawPath(iconPath, iconPaint);
        }
    }

    private void rebuildNodes() {
        nodes.clear();

        // 0. Núcleo central de Color (toque = paleta; arrastre = ColorDrop Fill).
        RadialNode core = new RadialNode();
        core.kind = 0;
        core.x = centerX;
        core.y = centerY;
        core.r = CORE_RADIUS_DP * effDensity;
        nodes.add(core);

        if (paletteExpanded) {
            ColorToken[] palette = (activeTool == Enums.ToolType.HIGHLIGHTER)
                    ? ColorToken.HIGHLIGHTER_PALETTE
                    : ColorToken.PEN_PALETTE;
            float ringR = 92f * effDensity;
            float nodeR = 20f * effDensity;
            for (int i = 0; i < palette.length; i++) {
                double angle = Math.toRadians(-90.0 + (360.0 * i / palette.length));
                RadialNode cn = new RadialNode();
                cn.kind = 3;
                cn.index = i;
                cn.token = palette[i];
                cn.x = centerX + (float) Math.cos(angle) * ringR;
                cn.y = centerY + (float) Math.sin(angle) * ringR;
                cn.r = nodeR;
                nodes.add(cn);
            }
            return;
        }

        // 1. Anillo interior derecho: 5 herramientas principales con holgura >= 7 dp entre sí.
        float modeR = INNER_RING_DP * effDensity;
        float modeNodeR = 17.5f * effDensity;
        Enums.ToolType[] tools = new Enums.ToolType[] {
            Enums.ToolType.PEN,
            Enums.ToolType.PENCIL,
            Enums.ToolType.HIGHLIGHTER,
            Enums.ToolType.PRECISION_ERASER,
            Enums.ToolType.LASSO
        };
        double[] toolAngles = new double[] { -60.0, -30.0, 0.0, 30.0, 60.0 };
        for (int i = 0; i < tools.length; i++) {
            double rad = Math.toRadians(toolAngles[i]);
            RadialNode tn = new RadialNode();
            tn.kind = 1;
            tn.index = i;
            tn.tool = tools[i];
            tn.x = centerX + (float) Math.cos(rad) * modeR;
            tn.y = centerY + (float) Math.sin(rad) * modeR;
            tn.r = modeNodeR;
            nodes.add(tn);
        }

        // 2. Anillo interior izquierdo: últimos 6 colores guardados (toque selecciona, arrastre ColorDrop).
        int recentCount = Math.min(6, recentColors.size());
        float recentR = INNER_RING_DP * effDensity;
        float recentNodeR = 14.0f * effDensity;
        double startDeg = 122.0;
        double endDeg = 238.0;
        for (int i = 0; i < recentCount; i++) {
            double frac = (recentCount <= 1) ? 0.5 : (i / (double) (recentCount - 1));
            double rad = Math.toRadians(startDeg + (endDeg - startDeg) * frac);
            RadialNode rn = new RadialNode();
            rn.kind = 2;
            rn.index = i;
            rn.token = recentColors.get(i);
            rn.x = centerX + (float) Math.cos(rad) * recentR;
            rn.y = centerY + (float) Math.sin(rad) * recentR;
            rn.r = recentNodeR;
            nodes.add(rn);
        }

        // 3. Bahía contextual derecha (-18°..+18°).
        float ctxR = CONTEXT_RING_DP * effDensity;
        if (activeTool == Enums.ToolType.HIGHLIGHTER) {
            for (int i = 0; i < HIGHLIGHTER_OPACITIES.length; i++) {
                double deg = -16.0 + 16.0 * i;
                double rad = Math.toRadians(deg);
                RadialNode on = new RadialNode();
                on.kind = 5;
                on.index = i;
                on.value = HIGHLIGHTER_OPACITIES[i];
                on.x = centerX + (float) Math.cos(rad) * ctxR;
                on.y = centerY + (float) Math.sin(rad) * ctxR;
                on.r = 13.5f * effDensity;
                nodes.add(on);
            }
        } else if (activeTool.isEraserTool()) {
            RadialNode precNode = new RadialNode();
            precNode.kind = 6;
            precNode.boolFlag = true;
            precNode.x = centerX + (float) Math.cos(Math.toRadians(-13.0)) * ctxR;
            precNode.y = centerY + (float) Math.sin(Math.toRadians(-13.0)) * ctxR;
            precNode.r = 18f * effDensity;
            nodes.add(precNode);

            RadialNode strokeNode = new RadialNode();
            strokeNode.kind = 6;
            strokeNode.boolFlag = false;
            strokeNode.x = centerX + (float) Math.cos(Math.toRadians(13.0)) * ctxR;
            strokeNode.y = centerY + (float) Math.sin(Math.toRadians(13.0)) * ctxR;
            strokeNode.r = 18f * effDensity;
            nodes.add(strokeNode);
        }
    }

    private void applyScaledPaintMetrics() {
        strokeHairline.setStrokeWidth(1.2f * effDensity);
        accentStroke.setStrokeWidth(2.3f * effDensity);
        trackBgPaint.setStrokeWidth(9.5f * effDensity);
        writingArcPaint.setStrokeWidth(9.5f * effDensity);
        eraserArcPaint.setStrokeWidth(9.5f * effDensity);
        iconPaint.setStrokeWidth(1.9f * effDensity);
        lassoGlyphPaint.setStrokeWidth(1.8f * effDensity);
        lassoGlyphPaint.setPathEffect(new DashPathEffect(new float[] { 3.5f * effDensity, 2.5f * effDensity }, 0f));
        labelPaint.setTextSize(9.5f * effDensity);
        valuePaint.setTextSize(10.5f * effDensity);
    }
}
