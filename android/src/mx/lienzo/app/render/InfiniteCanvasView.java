package mx.lienzo.app.render;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.MotionPredictor;
import android.view.View;

import mx.lienzo.app.R;
import mx.lienzo.app.input.HardwareProfile;
import mx.lienzo.app.input.StylusBridge;
import mx.lienzo.app.ui.SaoRadialOverlay;
import mx.lienzo.core.engine.CommandHistory;
import mx.lienzo.core.engine.GestureArbiter;
import mx.lienzo.core.engine.PrecisionEraseSession;
import mx.lienzo.core.engine.SelectionClipboard;
import mx.lienzo.core.engine.SelectionTransform;
import mx.lienzo.core.engine.WorldCamera;
import mx.lienzo.core.geometry.ContourFillDetector;
import mx.lienzo.core.geometry.EraserDynamics;
import mx.lienzo.core.geometry.LassoSelector;
import mx.lienzo.core.geometry.LiveStrokeBuffer;
import mx.lienzo.core.geometry.PolygonGeometry;
import mx.lienzo.core.geometry.SmartShapeRecognizer;
import mx.lienzo.core.model.ColorToken;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.FillRegion;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;
import mx.lienzo.core.model.TextBox;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Vista nativa acelerada por hardware a 144 Hz para el lienzo infinito de LienzoApp (v1.1 completa).
 *
 * Capacidades integradas:
 * - v1.0 / v1.1-A: Pluma M1b, Resaltador Z3, M3b Cero-Raya (con palma apoyada primero),
 *   2 arcos deslizables continuos en SAO con auto-cambio de herramienta, Borrador de Precisión
 *   por defecto + toggle Trazo completo + EraserDynamics por velocidad/presión.
 * - v1.1-B: Lápiz texturizado Z4 (grano procedural anclado al mundo), Figuras automáticas
 *   Smart Shapes (Draw-and-Hold 520 ms, OFF por defecto en Kanji, 1.er Undo recupera el trazo crudo),
 *   y Relleno vectorial Z2 / tinte de fondo (Draw-and-Hold 2.0 s, ColorDrop desde SAO, o 2.0 s si Pen-Hold SAO está OFF).
 * - v1.1-C: Herramienta Lazo con preview GPU 144 Hz (mover, escalar proporcional uniforme desde 4 esquinas,
 *   eliminar atómico) y Cajas de texto Z5 (colocación, edición y anotación libre encima sin arrastrarlas).
 */
public final class InfiniteCanvasView extends View {

    public interface CanvasListener {
        void onHudStateChanged();
        void onRequestAutosave();
        void onToolSwitchedFeedback(Enums.ToolType newTool);
        void onThemeSyncNeeded(Enums.ThemeId theme);
        void onFeedbackMessage(int stringResId);
        void onLassoSelectionChanged(boolean hasSelection, boolean singleTextBoxSelected);
        void onRequestCustomColorPicker();
        void onEyedropperStateChanged(boolean active);
    }

    private static final long AUTOSAVE_DEBOUNCE_MS = 1500L;
    private static final int AUTOSAVE_COMMAND_BATCH = 15;

    // Tiempos calibrados de gestos sin colisión (ver Matriz de Arbitraje en lienzoapp-v1.1.md).
    private static final long PEN_HOLD_BUZZ_MS = 450L;
    private static final long PEN_HOLD_OPEN_MS = 720L;
    private static final float PEN_HOLD_SLOP_DP = 12.0f;
    private static final long SHAPE_HOLD_MS = 520L;
    private static final long FILL_WARN_MS = 1200L;
    private static final long FILL_COMMIT_MS = 2000L;
    private static final float PAUSE_SLOP_DP = 6.5f;
    private static final long STYLUS_FOLLOW_MEMORY_MS = 5000L;
    private static final long BOUNCE_CLEANUP_WINDOW_MS = 280L;

    private final HardwareProfile profile;
    private final StylusBridge stylusBridge;
    private final CanvasListener canvasListener;
    private final WorldCamera camera = new WorldCamera();
    private final TemplateRenderer templateRenderer = new TemplateRenderer();
    private final StrokeCanvasRenderer strokeRenderer = new StrokeCanvasRenderer();
    private final LiveStrokeBuffer liveBuffer = new LiveStrokeBuffer();
    private final PrecisionEraseSession eraseSession = new PrecisionEraseSession();
    private final EraserDynamics eraserDynamics = new EraserDynamics();
    private final SaoRadialOverlay saoOverlay;
    private final GestureArbiter arbiter;
    /** Encapsulado en Api34Predictor para evitar NoClassDefFoundError en API 31–33 (Huawei HarmonyOS 4.x). */
    private final Api34Predictor motionPredictor;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final Runnable autosaveRunnable;

    // Estado de página y herramientas.
    private PageModel page;
    private Enums.ToolType activeTool = Enums.ToolType.PEN;
    private Enums.ToolType lastWritingTool = Enums.ToolType.PEN;
    private boolean precisionEraserMode = true;
    private boolean smartShapesEnabled = false;
    private ColorToken penColor = ColorToken.adaptivePrimary();
    private ColorToken highlighterColor = ColorToken.literal(ColorToken.HL_GOLD);
    private float penWidthPt;
    private float pencilWidthPt;
    private float highlighterWidthPt;
    private float highlighterOpacity;
    private float eraserRadiusPt;

    // Estado de borrador (trazos + regiones de relleno tocadas en el mismo arrastre).
    private boolean erasingNow = false;
    private boolean erasingPrecisionNow = true;
    private double lastEraseWorldX, lastEraseWorldY;
    private float lastEraseScreenX, lastEraseScreenY;
    private long lastEraseTimeMs = 0L;
    private float eraserCursorScreenX, eraserCursorScreenY;
    private final ArrayList<CommandHistory.IndexedFill> pendingErasedFills = new ArrayList<>();
    private final Paint eraserPrecisionCursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eraserStrokeCursorPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // Cámara y predicción API 34 en doble precisión.
    private WorldCamera.Snapshot prePanSnapshot;
    private double predictedWorldX, predictedWorldY;
    private boolean hasPredictedTip = false;
    private int commandsSinceSave = 0;

    // Márgenes seguros y métricas de pantalla.
    private int safeLeft, safeTop, safeRight, safeBottom;
    private float xdpi = 320f;
    private final float density;

    // Seguimiento de posición reciente de la pluma.
    private float lastStylusScreenX = -1f;
    private float lastStylusScreenY = -1f;
    private long lastStylusSeenMs = 0L;

    // Gesto SAO a una mano M3b Cero-Raya.
    private boolean penHoldSaoEnabled = true;
    private boolean penHoldArmed = false;
    private boolean penHoldBuzzed = false;
    private boolean consumeRestOfStylusPress = false;
    private int penHoldPointerId = -1;
    private float penHoldX, penHoldY;
    private float penHoldFilteredX, penHoldFilteredY;
    private float penHoldFilteredPathDp = 0f;
    private float penHoldMinX, penHoldMaxX, penHoldMinY, penHoldMaxY;
    private long penHoldDownMs = 0L;
    private long penHoldBuzzStartMs = 0L;
    private final Runnable penHoldBuzzRunnable;
    private final Runnable penHoldOpenRunnable;

    // Smart Shapes (Draw-and-Hold 520 ms) + Relleno 2.0 s (Draw-and-Hold cerrado o estacionario si Pen-Hold SAO=OFF).
    private boolean shapeSnappedThisStroke = false;
    private Stroke rawPreSnapStroke = null;
    private final ArrayList<Stroke> snappedExtraStrokes = new ArrayList<>();
    private float pauseAnchorScreenX, pauseAnchorScreenY;
    private boolean fillRingVisible = false;
    private boolean fillRingForStationary = false;
    private float fillRingX, fillRingY;
    private long fillRingStartMs = 0L;
    private final Runnable shapeHoldRunnable;
    private final Runnable drawFillWarnRunnable;
    private final Runnable drawFillCommitRunnable;
    private final Runnable stationaryFillWarnRunnable;
    private final Runnable stationaryFillCommitRunnable;

    // Supresión breve de toques residuales al cerrar menús/diálogos para nunca manchar la hoja.
    private long suppressCanvasTouchUntilMs = 0L;
    private boolean suppressingResidualGesture = false;

    // Registro de último micro-trazo para limpieza de rebotes al abrir SAO.
    private UUID lastCommittedStrokeId = null;
    private long lastCommittedStrokeMs = 0L;
    private Rect2D lastCommittedStrokeBounds = null;

    // Gotero contextual en vivo sobre el lienzo (Fase 4).
    private boolean eyedropperActive = false;
    private boolean eyedropperTouching = false;
    private Bitmap eyedropperSnapshot = null;
    private float eyedropperScale = 1.0f;
    private float eyedropperX, eyedropperY;
    private int eyedropperSampledArgb = 0xFFECEAE4;
    private ColorToken eyedropperPreviousColor = null;
    private final Paint eyedropperFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eyedropperRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // Previsualización en vivo de figura cerrada durante arrastre ColorDrop desde SAO.
    private FillRegion colorDropHoverRegion = null;
    private ColorToken colorDropHoverToken = null;
    private long lastColorDropProbeMs = 0L;
    private float lastColorDropProbeX = -9999f;
    private float lastColorDropProbeY = -9999f;
    private final Path colorDropHoverPath = new Path();
    private final Paint colorDropHoverFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint colorDropHoverStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // Estado de la herramienta Lazo (v1.1-C — preview GPU 144 Hz sin reconstrucción).
    private static final int LASSO_IDLE = 0;
    private static final int LASSO_DRAWING = 1;
    private static final int LASSO_MOVING = 2;
    private static final int LASSO_SCALING = 3;
    private static final int LASSO_ROTATING = 4;

    private int lassoInteraction = LASSO_IDLE;
    private LassoSelector.Selection activeSelection = null;
    private SelectionClipboard selectionClipboard;
    private double[] lassoPtsX = new double[256];
    private double[] lassoPtsY = new double[256];
    private int lassoPtsCount = 0;
    private final Path lassoLoopPath = new Path();
    private double lassoDragStartWorldX, lassoDragStartWorldY;
    private double lassoPreviewAnchorX, lassoPreviewAnchorY;
    private double lassoPreviewCorner0X, lassoPreviewCorner0Y;
    private double lassoPreviewScale = 1.0;
    private double lassoPreviewTx = 0.0, lassoPreviewTy = 0.0;
    private double lassoPreviewRotationRad = 0.0;
    private double lassoRotateStartAngleRad = 0.0;
    private boolean lassoRotateSnappedPrev = false;
    private float rotateHandleScreenX = -9999f;
    private float rotateHandleScreenY = -9999f;
    private final float[] cornerHandleScreenX = new float[] { -9999f, -9999f, -9999f, -9999f };
    private final float[] cornerHandleScreenY = new float[] { -9999f, -9999f, -9999f, -9999f };
    private float lassoDownScreenX = 0f, lassoDownScreenY = 0f;
    private boolean lassoDownInsideBox = false;
    private boolean lassoMoveExceededSlop = false;
    private final Paint rotateHandleIconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rotateBadgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rotateBadgeTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rotateArcScratch = new RectF();

    // Pinceles de superposiciones Z6 (anillos de carga y Lazo).
    private final Paint holdRingBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint holdRingArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillRingArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoBoxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lassoHandleFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF holdRingRect = new RectF();
    private final RectF selectionScreenRect = new RectF();

    public InfiniteCanvasView(Context context, HardwareProfile profile,
                              StylusBridge stylusBridge, CanvasListener listener) {
        super(context);
        this.profile = profile;
        this.stylusBridge = stylusBridge;
        this.canvasListener = listener;

        DisplayMetrics dm = context.getResources().getDisplayMetrics();
        this.density = dm.density;
        this.xdpi = dm.xdpi > 72f ? dm.xdpi : (dm.density * 160f);
        camera.setDisplayDensityDpi(xdpi);

        this.penWidthPt = profile.getPenWidthPt();
        this.pencilWidthPt = profile.getPencilWidthPt();
        this.highlighterWidthPt = profile.getHighlighterWidthPt();
        this.highlighterOpacity = profile.getHighlighterOpacity();
        this.eraserRadiusPt = profile.getEraserRadiusPt();
        this.precisionEraserMode = profile.isPrecisionEraserMode();
        this.penHoldSaoEnabled = profile.isPenHoldSaoEnabled();

        if (Build.VERSION.SDK_INT >= 34) {
            setAutoHandwritingEnabled(false);
        }
        if (Build.VERSION.SDK_INT >= 35) {
            setRequestedFrameRate(REQUESTED_FRAME_RATE_CATEGORY_HIGH);
        }

        this.motionPredictor = (Build.VERSION.SDK_INT >= 34) ? new Api34Predictor(context) : null;

        eraserPrecisionCursorPaint.setStyle(Paint.Style.STROKE);
        eraserPrecisionCursorPaint.setStrokeWidth(1.8f * density);
        eraserPrecisionCursorPaint.setColor(0xE0E06B50);

        eraserStrokeCursorPaint.setStyle(Paint.Style.STROKE);
        eraserStrokeCursorPaint.setStrokeWidth(1.8f * density);
        eraserStrokeCursorPaint.setColor(0xE0F2A65A);
        eraserStrokeCursorPaint.setPathEffect(new DashPathEffect(new float[] { 6f * density, 4f * density }, 0f));

        holdRingBgPaint.setStyle(Paint.Style.STROKE);
        holdRingBgPaint.setStrokeWidth(2.4f * density);
        holdRingBgPaint.setColor(0x66ECEAE4);

        holdRingArcPaint.setStyle(Paint.Style.STROKE);
        holdRingArcPaint.setStrokeCap(Paint.Cap.ROUND);
        holdRingArcPaint.setStrokeWidth(3.2f * density);
        holdRingArcPaint.setColor(ColorToken.ACCENT_TERRACOTTA);

        fillRingArcPaint.setStyle(Paint.Style.STROKE);
        fillRingArcPaint.setStrokeCap(Paint.Cap.ROUND);
        fillRingArcPaint.setStrokeWidth(3.6f * density);
        fillRingArcPaint.setColor(0xFFE8A44A);

        lassoLinePaint.setStyle(Paint.Style.STROKE);
        lassoLinePaint.setStrokeWidth(2.0f * density);
        lassoLinePaint.setColor(0xFFE06B50);
        lassoLinePaint.setPathEffect(new DashPathEffect(new float[] { 7f * density, 5f * density }, 0f));

        lassoBoxPaint.setStyle(Paint.Style.STROKE);
        lassoBoxPaint.setStrokeWidth(1.6f * density);
        lassoBoxPaint.setColor(0xFFE06B50);
        lassoBoxPaint.setPathEffect(new DashPathEffect(new float[] { 6f * density, 4f * density }, 0f));

        lassoHandleFillPaint.setStyle(Paint.Style.FILL);
        lassoHandleFillPaint.setColor(0xFFF5EFE3);

        rotateHandleIconPaint.setStyle(Paint.Style.STROKE);
        rotateHandleIconPaint.setStrokeCap(Paint.Cap.ROUND);
        rotateHandleIconPaint.setStrokeWidth(1.8f * density);
        rotateHandleIconPaint.setColor(0xFFC84B35);

        rotateBadgeBgPaint.setStyle(Paint.Style.FILL);
        rotateBadgeBgPaint.setColor(0xF0211F1C);

        rotateBadgeTextPaint.setTextAlign(Paint.Align.CENTER);
        rotateBadgeTextPaint.setColor(0xFFFFFBF6);
        rotateBadgeTextPaint.setTextSize(11.5f * density);

        colorDropHoverFillPaint.setStyle(Paint.Style.FILL);
        colorDropHoverStrokePaint.setStyle(Paint.Style.STROKE);
        colorDropHoverStrokePaint.setStrokeWidth(2.4f * density);
        colorDropHoverStrokePaint.setPathEffect(new DashPathEffect(new float[] { 8f * density, 5f * density }, 0f));

        this.saoOverlay = new SaoRadialOverlay(density, new SaoRadialOverlay.Callback() {
            @Override
            public void onSelectTool(Enums.ToolType tool) {
                setActiveTool(tool, false);
                syncSaoOverlay();
                invalidate();
            }

            @Override
            public void onSelectColor(ColorToken token) {
                if (activeTool == Enums.ToolType.HIGHLIGHTER) {
                    highlighterColor = token;
                } else {
                    penColor = token;
                    if (!activeTool.isWritingTool()) {
                        activeTool = (lastWritingTool != null && lastWritingTool.isWritingTool())
                                ? lastWritingTool : Enums.ToolType.PEN;
                    }
                }
                profile.recordRecentColor(token);
                syncSaoOverlay();
                notifyHud();
                invalidate();
            }

            @Override
            public void onPreviewWritingWidth(float widthPt) {
                if (!activeTool.isWritingTool()) {
                    clearSelection();
                    activeTool = (lastWritingTool != null && lastWritingTool.isWritingTool())
                            ? lastWritingTool : Enums.ToolType.PEN;
                    saoOverlay.setActiveToolLive(activeTool);
                }
                if (activeTool == Enums.ToolType.HIGHLIGHTER) {
                    highlighterWidthPt = widthPt;
                } else if (activeTool == Enums.ToolType.PENCIL) {
                    pencilWidthPt = widthPt;
                } else {
                    penWidthPt = widthPt;
                }
                invalidate();
            }

            @Override
            public void onCommitWritingWidth(float widthPt) {
                if (!activeTool.isWritingTool()) {
                    clearSelection();
                    activeTool = (lastWritingTool != null && lastWritingTool.isWritingTool())
                            ? lastWritingTool : Enums.ToolType.PEN;
                }
                if (activeTool == Enums.ToolType.HIGHLIGHTER) {
                    highlighterWidthPt = widthPt;
                    profile.setHighlighterWidthPt(widthPt);
                } else if (activeTool == Enums.ToolType.PENCIL) {
                    pencilWidthPt = widthPt;
                    profile.setPencilWidthPt(widthPt);
                } else {
                    penWidthPt = widthPt;
                    profile.setPenWidthPt(widthPt);
                }
                syncSaoOverlay();
                notifyHud();
                invalidate();
            }

            @Override
            public void onPreviewEraserRadius(float radiusPt) {
                if (!activeTool.isEraserTool()) {
                    clearSelection();
                    if (activeTool.isWritingTool()) {
                        lastWritingTool = activeTool;
                    }
                    activeTool = precisionEraserMode ? Enums.ToolType.PRECISION_ERASER : Enums.ToolType.STROKE_ERASER;
                    saoOverlay.setActiveToolLive(activeTool);
                }
                eraserRadiusPt = radiusPt;
                invalidate();
            }

            @Override
            public void onCommitEraserRadius(float radiusPt) {
                if (!activeTool.isEraserTool()) {
                    clearSelection();
                    if (activeTool.isWritingTool()) {
                        lastWritingTool = activeTool;
                    }
                    activeTool = precisionEraserMode ? Enums.ToolType.PRECISION_ERASER : Enums.ToolType.STROKE_ERASER;
                }
                eraserRadiusPt = radiusPt;
                profile.setEraserRadiusPt(radiusPt);
                syncSaoOverlay();
                notifyHud();
                invalidate();
            }

            @Override
            public void onSelectOpacity(float opacity) {
                highlighterOpacity = opacity;
                profile.setHighlighterOpacity(opacity);
                syncSaoOverlay();
                invalidate();
            }

            @Override
            public void onSetEraserPrecisionMode(boolean precisionMode) {
                setPrecisionEraserMode(precisionMode, true);
            }

            @Override
            public void onColorDropHover(ColorToken token, float screenX, float screenY) {
                updateColorDropHover(token, screenX, screenY);
            }

            @Override
            public void onColorDropFill(ColorToken token, float dropScreenX, float dropScreenY) {
                executeColorDropFillAtScreenPoint(token, dropScreenX, dropScreenY);
            }

            @Override
            public void onColorDropCancelled() {
                clearColorDropHover();
                invalidate();
            }

            @Override
            public void onRequestCustomColorPicker() {
                if (canvasListener != null) {
                    canvasListener.onRequestCustomColorPicker();
                }
            }

            @Override
            public void onRequestEyedropper() {
                startEyedropperMode();
            }

            @Override
            public void onRequestClose() {
                arbiter.closeSaoExternally();
                invalidate();
            }
        });
        saoOverlay.setLabels(
                context.getString(R.string.sao_color),
                context.getString(R.string.tool_pen),
                context.getString(R.string.tool_pencil),
                context.getString(R.string.tool_highlighter),
                context.getString(R.string.tool_eraser),
                context.getString(R.string.tool_lasso),
                context.getString(R.string.sao_eraser_precision_short),
                context.getString(R.string.sao_eraser_stroke_short));
        saoOverlay.setColorActionLabels(
                context.getString(R.string.sao_custom_color),
                context.getString(R.string.color_eyedropper));

        this.arbiter = new GestureArbiter(new GestureArbiter.Listener() {
            @Override
            public boolean isPointInsideSao(float x, float y) {
                return saoOverlay.isPointInside(x, y);
            }

            @Override
            public void onOpenSao(float cx, float cy) {
                syncSaoOverlay();
                saoOverlay.open(cx, cy, getWidth(), getHeight(), safeLeft, safeTop, safeRight, safeBottom);
                invalidate();
            }

            @Override
            public void onCloseSao() {
                saoOverlay.close();
                invalidate();
            }

            @Override
            public void onStrokeBegin(float x, float y, float pressure, long timeMs, boolean forceEraserTip) {
                if (page == null) return;
                cancelShapeAndFillTimers();
                shapeSnappedThisStroke = false;
                rawPreSnapStroke = null;
                snappedExtraStrokes.clear();

                double wx = camera.screenToWorldX(x);
                double wy = camera.screenToWorldY(y);
                if (forceEraserTip || activeTool.isEraserTool()) {
                    erasingNow = true;
                    erasingPrecisionNow = forceEraserTip
                            ? precisionEraserMode
                            : (activeTool == Enums.ToolType.PRECISION_ERASER);
                    eraserDynamics.reset();
                    eraseSession.begin(page);
                    pendingErasedFills.clear();
                    lastEraseWorldX = wx;
                    lastEraseWorldY = wy;
                    lastEraseScreenX = x;
                    lastEraseScreenY = y;
                    lastEraseTimeMs = timeMs;
                    eraserCursorScreenX = x;
                    eraserCursorScreenY = y;
                    applyEraseSegment(wx, wy, wx, wy, x, y, pressure, timeMs);
                } else if (activeTool.isWritingTool()) {
                    erasingNow = false;
                    ColorToken col = (activeTool == Enums.ToolType.HIGHLIGHTER) ? highlighterColor : penColor;
                    float width = getWritingWidthForTool(activeTool);
                    float op = (activeTool == Enums.ToolType.HIGHLIGHTER) ? highlighterOpacity
                            : (activeTool == Enums.ToolType.PENCIL ? 0.90f : 1.0f);
                    liveBuffer.begin(activeTool, col, width, op, wx, wy, pressure, timeMs);
                    pauseAnchorScreenX = x;
                    pauseAnchorScreenY = y;
                }
                hasPredictedTip = false;
                invalidate();
            }

            @Override
            public void onStrokeMove(float x, float y, float pressure, long timeMs) {
                if (page == null) return;
                double wx = camera.screenToWorldX(x);
                double wy = camera.screenToWorldY(y);
                if (erasingNow) {
                    eraserCursorScreenX = x;
                    eraserCursorScreenY = y;
                    applyEraseSegment(lastEraseWorldX, lastEraseWorldY, wx, wy, x, y, pressure, timeMs);
                } else if (liveBuffer.isActive()) {
                    if (!shapeSnappedThisStroke) {
                        liveBuffer.appendSample(wx, wy, pressure, timeMs);
                        // Marcar escritura activa según desplazamiento real en pantalla (independiente del zoom).
                        float spanDp = Math.max(penHoldMaxX - penHoldMinX, penHoldMaxY - penHoldMinY) / Math.max(0.5f, density);
                        if (spanDp > 5.5f || penHoldFilteredPathDp > 9.0f) {
                            stylusBridge.setStylusActivelyDrawing(true);
                            if (penHoldArmed) {
                                cancelPenHoldTimers();
                            }
                        }
                    }
                    // Reiniciar temporizador de pausa (Smart Shapes 520 ms / Relleno cerrado 2.0 s) si la punta se mueve.
                    if (Math.hypot(x - pauseAnchorScreenX, y - pauseAnchorScreenY) > PAUSE_SLOP_DP * density) {
                        pauseAnchorScreenX = x;
                        pauseAnchorScreenY = y;
                        if (shapeSnappedThisStroke) {
                            // Si el usuario vuelve a arrastrar tras un snap, solo cancelar el anillo de relleno.
                            cancelFillOnlyTimers();
                        } else {
                            scheduleDrawPauseTimers(x, y);
                        }
                    }
                }
                invalidate();
            }

            @Override
            public void onStrokeEnd() {
                hasPredictedTip = false;
                cancelShapeAndFillTimers();
                if (page == null) return;

                if (erasingNow) {
                    erasingNow = false;
                    eraserDynamics.reset();
                    CommandHistory.ReplaceStrokesBatchCommand cmd = eraseSession.finishAndBuildCommand(page);
                    if (cmd != null) {
                        page.history.pushApplied(cmd);
                        scheduleAutosave(true);
                        notifyHud();
                    }
                    if (!pendingErasedFills.isEmpty()) {
                        page.history.pushApplied(new CommandHistory.DeleteSelectionCommand(
                                Collections.emptyList(), pendingErasedFills, Collections.emptyList()));
                        pendingErasedFills.clear();
                        scheduleAutosave(true);
                        notifyHud();
                    }
                } else if (liveBuffer.isActive()) {
                    Stroke finished = liveBuffer.sealToStroke();
                    if (finished != null) {
                        if (shapeSnappedThisStroke && rawPreSnapStroke != null) {
                            // Paso 1: añadir trazo crudo; Paso 2: reemplazar por figura -> 1.er Undo recupera el trazo crudo.
                            int rawIdx = page.strokeCount();
                            page.history.execute(page, new CommandHistory.AddStrokeCommand(rawPreSnapStroke));
                            List<CommandHistory.IndexedStroke> replacements = new ArrayList<>();
                            replacements.add(new CommandHistory.IndexedStroke(rawIdx, finished));
                            for (int i = 0; i < snappedExtraStrokes.size(); i++) {
                                replacements.add(new CommandHistory.IndexedStroke(rawIdx + 1 + i, snappedExtraStrokes.get(i)));
                            }
                            page.history.execute(page, new CommandHistory.ReplaceStrokesBatchCommand(
                                    Collections.singletonList(new CommandHistory.IndexedStroke(rawIdx, rawPreSnapStroke)),
                                    replacements));
                        } else {
                            page.history.execute(page, new CommandHistory.AddStrokeCommand(finished));
                            lastCommittedStrokeId = finished.id;
                            lastCommittedStrokeMs = SystemClock.uptimeMillis();
                            lastCommittedStrokeBounds = finished.worldBounds;
                        }
                        scheduleAutosave(true);
                        notifyHud();
                    }
                }
                shapeSnappedThisStroke = false;
                rawPreSnapStroke = null;
                snappedExtraStrokes.clear();
                invalidate();
            }

            @Override
            public void onStrokeCancel() {
                cancelShapeAndFillTimers();
                abortProvisionalInk();
                invalidate();
            }

            @Override
            public void onPanZoomBegin() {
                prePanSnapshot = camera.snapshot();
            }

            @Override
            public void onPanZoomDelta(float dx, float dy, float scaleFactor, float focusX, float focusY) {
                camera.panByScreenDelta(dx, dy);
                if (Math.abs(scaleFactor - 1.0f) > 0.0005f) {
                    camera.zoomAroundScreenPoint(scaleFactor, focusX, focusY);
                }
                syncCameraToPage();
                notifyHud();
                invalidate();
            }

            @Override
            public void onPanZoomRollback() {
                if (prePanSnapshot != null) {
                    camera.restore(prePanSnapshot);
                    syncCameraToPage();
                    notifyHud();
                    invalidate();
                }
            }

            @Override
            public void onPalmRejected(String reason) {
                stylusBridge.logPalmDiagnostic(reason);
            }
        });

        arbiter.setDensity(density);
        arbiter.setFingerLockEnabled(profile.isFingerLockEnabled());
        arbiter.setTwoFingerSaoEnabled(profile.isTwoFingerSaoEnabled());

        this.autosaveRunnable = () -> {
            commandsSinceSave = 0;
            if (canvasListener != null) {
                canvasListener.onRequestAutosave();
            }
        };

        this.penHoldOpenRunnable = () -> {
            if (!penHoldArmed) return;
            penHoldArmed = false;
            penHoldBuzzed = false;
            consumeRestOfStylusPress = true;
            cancelShapeAndFillTimers();
            abortLiveLassoInteraction();
            arbiter.cancelAndOpenSaoExternally(penHoldX, penHoldY);
            removeImmediateBounceStrokeIfPresent();
            performHapticFeedback(HapticFeedbackConstants.CONFIRM,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
            invalidate();
        };

        this.penHoldBuzzRunnable = () -> {
            if (!penHoldArmed) return;
            penHoldBuzzed = true;
            penHoldBuzzStartMs = SystemClock.uptimeMillis();
            cancelShapeAndFillTimers();
            abortProvisionalInk();
            abortLiveLassoInteraction();
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
            uiHandler.postDelayed(penHoldOpenRunnable, PEN_HOLD_OPEN_MS - PEN_HOLD_BUZZ_MS);
            postInvalidateOnAnimation();
        };

        // Smart Shapes (Draw-and-Hold 520 ms al final de un trazo >= 24 pt).
        this.shapeHoldRunnable = () -> {
            if (!smartShapesEnabled || shapeSnappedThisStroke || !liveBuffer.isActive()) return;
            if (liveBuffer.computeArcLength() < 24.0) return;
            Stroke rawSnap = liveBuffer.peekSnapshotStroke();
            SmartShapeRecognizer.Result rec = SmartShapeRecognizer.recognize(rawSnap);
            if (rec.recognized()) {
                rawPreSnapStroke = rawSnap;
                snappedExtraStrokes.clear();
                liveBuffer.replaceWithStrokeGeometry(rec.strokes.get(0));
                for (int i = 1; i < rec.strokes.size(); i++) {
                    snappedExtraStrokes.add(rec.strokes.get(i));
                }
                shapeSnappedThisStroke = true;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK,
                        HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
                notifyMessage(R.string.notice_shape_snapped);
                invalidate();
            }
        };

        // Relleno 2.0 s tras cerrar una figura en Draw-and-Hold (anillo aviso 1200 ms -> commit 2000 ms).
        this.drawFillCommitRunnable = () -> {
            fillRingVisible = false;
            if (page == null || !liveBuffer.isActive()) return;
            Stroke peek = liveBuffer.peekSnapshotStroke();
            ColorToken fillCol = (activeTool == Enums.ToolType.HIGHLIGHTER) ? highlighterColor : penColor;
            float opacity = (activeTool == Enums.ToolType.HIGHLIGHTER) ? Math.max(0.42f, highlighterOpacity) : 0.92f;
            FillRegion fill = ContourFillDetector.buildFillFromClosedStroke(peek, fillCol, opacity);
            if (fill != null) {
                page.history.execute(page, new CommandHistory.AddFillCommand(fill));
                strokeRenderer.startFillRevealAnimation(fill, fill.worldBounds.centerX(), fill.worldBounds.centerY());
                performHapticFeedback(HapticFeedbackConstants.CONFIRM,
                        HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
                notifyMessage(R.string.notice_fill_applied);
                scheduleAutosave(true);
                notifyHud();
                postInvalidateOnAnimation();
            }
        };

        this.drawFillWarnRunnable = () -> {
            if (!liveBuffer.isActive() || liveBuffer.computeArcLength() < 24.0) return;
            Stroke peek = liveBuffer.peekSnapshotStroke();
            ColorToken fillCol = (activeTool == Enums.ToolType.HIGHLIGHTER) ? highlighterColor : penColor;
            if (ContourFillDetector.buildFillFromClosedStroke(peek, fillCol, 0.28f) == null) {
                return;
            }
            fillRingVisible = true;
            fillRingForStationary = false;
            fillRingX = pauseAnchorScreenX;
            fillRingY = pauseAnchorScreenY;
            fillRingStartMs = SystemClock.uptimeMillis();
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
            uiHandler.postDelayed(drawFillCommitRunnable, FILL_COMMIT_MS - FILL_WARN_MS);
            postInvalidateOnAnimation();
        };

        // Relleno estacionario 2.0 s (solo cuando Pen-Hold SAO está desactivado en ⋯ -> cero colisión).
        this.stationaryFillCommitRunnable = () -> {
            fillRingVisible = false;
            if (!penHoldArmed || penHoldSaoEnabled) return;
            penHoldArmed = false;
            consumeRestOfStylusPress = true;
            ColorToken fillCol = (activeTool == Enums.ToolType.HIGHLIGHTER) ? highlighterColor : penColor;
            executeFillAtScreenPoint(fillCol, penHoldX, penHoldY);
        };

        this.stationaryFillWarnRunnable = () -> {
            if (!penHoldArmed || penHoldSaoEnabled) return;
            abortProvisionalInk();
            fillRingVisible = true;
            fillRingForStationary = true;
            fillRingX = penHoldX;
            fillRingY = penHoldY;
            fillRingStartMs = SystemClock.uptimeMillis();
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
            uiHandler.postDelayed(stationaryFillCommitRunnable, FILL_COMMIT_MS - FILL_WARN_MS);
            postInvalidateOnAnimation();
        };
    }

    public void bindPage(PageModel newPage) {
        uiHandler.removeCallbacks(autosaveRunnable);
        cancelPenHoldTimers();
        cancelShapeAndFillTimers();
        clearSelection();
        consumeRestOfStylusPress = false;
        penHoldPointerId = -1;
        liveBuffer.cancel();
        eraseSession.clear();
        eraserDynamics.reset();
        pendingErasedFills.clear();
        erasingNow = false;
        lastCommittedStrokeId = null;
        lastCommittedStrokeBounds = null;
        saoOverlay.close();
        clearColorDropHover();
        arbiter.closeSaoExternally();

        this.page = newPage;
        if (newPage != null) {
            camera.setState(newPage.camX, newPage.camY, newPage.zoom);
            // Smart Shapes apagado por defecto en cuadrícula de Kanji; preferido en otras plantillas.
            this.smartShapesEnabled = (newPage.template != Enums.TemplateType.KANJI_GRID)
                    && profile.isSmartShapesPreferred();
        } else {
            camera.resetHome();
            this.smartShapesEnabled = false;
        }
        syncSaoOverlay();
        notifyHud();
        invalidate();
    }

    public PageModel getPage() {
        return page;
    }

    public WorldCamera getCamera() {
        return camera;
    }

    public Rect2D getCurrentViewWorldRect() {
        return camera.getVisibleWorldRect(Math.max(1, getWidth()), Math.max(1, getHeight()));
    }

    public void setSafeInsets(int left, int top, int right, int bottom) {
        this.safeLeft = left;
        this.safeTop = top;
        this.safeRight = right;
        this.safeBottom = bottom;
    }

    public Enums.ToolType getActiveTool() {
        return activeTool;
    }

    public boolean isSmartShapesEnabled() {
        return smartShapesEnabled;
    }

    public void setSmartShapesEnabled(boolean enabled) {
        this.smartShapesEnabled = enabled;
        if (page != null && page.template != Enums.TemplateType.KANJI_GRID) {
            profile.setSmartShapesPreferred(enabled);
        }
        notifyHud();
    }

    public boolean isPrecisionEraserMode() {
        return precisionEraserMode;
    }

    public void setPrecisionEraserMode(boolean precisionMode, boolean announce) {
        this.precisionEraserMode = precisionMode;
        profile.setPrecisionEraserMode(precisionMode);
        if (activeTool.isEraserTool()) {
            activeTool = precisionMode ? Enums.ToolType.PRECISION_ERASER : Enums.ToolType.STROKE_ERASER;
            if (announce && canvasListener != null) {
                canvasListener.onToolSwitchedFeedback(activeTool);
            }
        }
        syncSaoOverlay();
        notifyHud();
        invalidate();
    }

    public ColorToken getActiveColor() {
        return activeTool == Enums.ToolType.HIGHLIGHTER ? highlighterColor : penColor;
    }

    public float getActiveSizePt() {
        if (activeTool.isWritingTool()) return getWritingWidthForTool(activeTool);
        return eraserRadiusPt;
    }

    private float getWritingWidthForTool(Enums.ToolType t) {
        if (t == Enums.ToolType.HIGHLIGHTER) return highlighterWidthPt;
        if (t == Enums.ToolType.PENCIL) return pencilWidthPt;
        return penWidthPt;
    }

    public void setActiveTool(Enums.ToolType tool, boolean announce) {
        if (tool == null) return;
        if (tool != Enums.ToolType.LASSO) {
            clearSelection();
        }
        if (tool.isWritingTool()) {
            lastWritingTool = tool;
        } else if (tool == Enums.ToolType.PRECISION_ERASER) {
            precisionEraserMode = true;
            profile.setPrecisionEraserMode(true);
        } else if (tool == Enums.ToolType.STROKE_ERASER) {
            precisionEraserMode = false;
            profile.setPrecisionEraserMode(false);
        }
        activeTool = tool;
        syncSaoOverlay();
        notifyHud();
        if (announce && canvasListener != null) {
            canvasListener.onToolSwitchedFeedback(tool);
        }
        invalidate();
    }

    public void toggleEraserIntent() {
        clearSelection();
        if (liveBuffer.isActive() && page != null) {
            Stroke finished = liveBuffer.sealToStroke();
            if (finished != null) {
                page.history.execute(page, new CommandHistory.AddStrokeCommand(finished));
                scheduleAutosave(true);
            }
        }
        if (activeTool.isEraserTool()) {
            setActiveTool(lastWritingTool != null ? lastWritingTool : Enums.ToolType.PEN, true);
        } else {
            if (activeTool.isWritingTool()) {
                lastWritingTool = activeTool;
            }
            setActiveTool(precisionEraserMode ? Enums.ToolType.PRECISION_ERASER : Enums.ToolType.STROKE_ERASER, true);
        }
    }

    public void openSaoFollowingStylusOrAt(float fallbackX, float fallbackY) {
        if (saoOverlay.isVisible()) {
            arbiter.closeSaoExternally();
            invalidate();
            return;
        }
        long ageMs = SystemClock.uptimeMillis() - lastStylusSeenMs;
        if (lastStylusScreenX >= 0f && ageMs <= STYLUS_FOLLOW_MEMORY_MS) {
            arbiter.openSaoExternally(lastStylusScreenX, lastStylusScreenY);
        } else {
            arbiter.openSaoExternally(fallbackX, fallbackY);
        }
        invalidate();
    }

    public boolean isPenHoldSaoEnabled() {
        return penHoldSaoEnabled;
    }

    public void setPenHoldSaoEnabled(boolean enabled) {
        this.penHoldSaoEnabled = enabled;
        profile.setPenHoldSaoEnabled(enabled);
        if (!enabled) {
            cancelPenHoldTimers();
        }
    }

    public boolean closeSaoIfOpen() {
        if (saoOverlay.isVisible()) {
            clearColorDropHover();
            cancelPenHoldTimers();
            consumeRestOfStylusPress = false;
            penHoldPointerId = -1;
            arbiter.closeSaoExternally();
            invalidate();
            return true;
        }
        return false;
    }

    public boolean dismissSaoAtOutsidePoint(float x, float y) {
        return !saoOverlay.isPointInside(x, y) && closeSaoIfOpen();
    }

    /**
     * Bloquea toques accidentales durante una ventana corta justo al cerrar un menú o diálogo,
     * evitando que el toque exterior que cerró la ventana pinte puntos o rayas en la hoja.
     */
    public void suppressTouchBriefly(long durationMs) {
        suppressCanvasTouchUntilMs = Math.max(suppressCanvasTouchUntilMs,
                SystemClock.uptimeMillis() + Math.max(80L, durationMs));
    }

    public boolean isFingerLockEnabled() {
        return arbiter.isFingerLockEnabled();
    }

    public void setFingerLockEnabled(boolean enabled) {
        arbiter.setFingerLockEnabled(enabled);
        profile.setFingerLockEnabled(enabled);
        notifyHud();
    }

    public boolean isTwoFingerSaoEnabled() {
        return arbiter.isTwoFingerSaoEnabled();
    }

    public void setTwoFingerSaoEnabled(boolean enabled) {
        arbiter.setTwoFingerSaoEnabled(enabled);
        profile.setTwoFingerSaoEnabled(enabled);
    }

    // ---- Acciones de Relleno, Lazo y Cajas de Texto ----

    private void executeFillAtScreenPoint(ColorToken token, float screenX, float screenY) {
        if (page == null || token == null) return;
        double wx = camera.screenToWorldX(screenX);
        double wy = camera.screenToWorldY(screenY);
        Rect2D vis = camera.getVisibleWorldRect(Math.max(1, getWidth()), Math.max(1, getHeight()));
        double searchR = Math.hypot(vis.width(), vis.height()) * 0.65;
        float opacity = (activeTool == Enums.ToolType.HIGHLIGHTER) ? Math.max(0.42f, highlighterOpacity) : 0.92f;

        ContourFillDetector.Result res = ContourFillDetector.detectAtPoint(
                page.getStrokes(), wx, wy, searchR, token, opacity);
        if (res.kind == ContourFillDetector.Kind.CLOSED_POLYGON && res.fillRegion != null) {
            page.history.execute(page, new CommandHistory.AddFillCommand(res.fillRegion));
            strokeRenderer.startFillRevealAnimation(res.fillRegion, wx, wy);
            performHapticFeedback(HapticFeedbackConstants.CONFIRM,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
            notifyMessage(R.string.notice_fill_applied);
        } else {
            int tintArgb = token.resolveArgb(page.theme, false);
            page.history.execute(page, new CommandHistory.UpdatePageBackgroundTintCommand(
                    page.backgroundTintArgb, tintArgb));
            performHapticFeedback(HapticFeedbackConstants.CONFIRM,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
            notifyMessage(R.string.notice_bg_tinted);
        }
        scheduleAutosave(true);
        notifyHud();
        postInvalidateOnAnimation();
    }

    /**
     * Evalúa en vivo si la gota de ColorDrop está dentro de una figura completamente sellada
     * (Smart Shape o contorno hecho a mano) para mostrar un resaltado previo antes de soltar.
     */
    private void updateColorDropHover(ColorToken token, float screenX, float screenY) {
        if (page == null || token == null) {
            clearColorDropHover();
            return;
        }
        long now = SystemClock.uptimeMillis();
        float moved = (float) Math.hypot(screenX - lastColorDropProbeX, screenY - lastColorDropProbeY);
        if (now - lastColorDropProbeMs < 34L && moved < 10f * density) {
            postInvalidateOnAnimation();
            return;
        }
        lastColorDropProbeMs = now;
        lastColorDropProbeX = screenX;
        lastColorDropProbeY = screenY;

        double wx = camera.screenToWorldX(screenX);
        double wy = camera.screenToWorldY(screenY);
        Rect2D vis = camera.getVisibleWorldRect(Math.max(1, getWidth()), Math.max(1, getHeight()));
        double searchR = Math.hypot(vis.width(), vis.height()) * 0.65;
        float opacity = (activeTool == Enums.ToolType.HIGHLIGHTER) ? Math.max(0.42f, highlighterOpacity) : 0.92f;

        boolean hadTarget = (colorDropHoverRegion != null);
        ContourFillDetector.Result res = ContourFillDetector.detectAtPoint(
                page.getStrokes(), wx, wy, searchR, token, opacity);
        if (res.kind == ContourFillDetector.Kind.CLOSED_POLYGON && res.fillRegion != null) {
            colorDropHoverRegion = res.fillRegion;
            colorDropHoverToken = token;
            saoOverlay.setColorDropTargetLocked(true);
            if (!hadTarget) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK,
                        HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
            }
        } else {
            colorDropHoverRegion = null;
            colorDropHoverToken = token;
            saoOverlay.setColorDropTargetLocked(false);
        }
        postInvalidateOnAnimation();
    }

    private void clearColorDropHover() {
        colorDropHoverRegion = null;
        colorDropHoverToken = null;
        lastColorDropProbeMs = 0L;
        lastColorDropProbeX = -9999f;
        lastColorDropProbeY = -9999f;
        saoOverlay.setColorDropTargetLocked(false);
    }

    /**
     * Ejecuta ColorDrop animado al soltar una gota arrastrada desde SAO.
     * Solo rellena figuras cerradas (Smart Shapes o dibujos sellados) con onda progresiva
     * desde el punto de impacto; si el contorno está abierto avisa sin manchar la hoja.
     */
    private void executeColorDropFillAtScreenPoint(ColorToken token, float screenX, float screenY) {
        clearColorDropHover();
        if (page == null || token == null) return;
        double wx = camera.screenToWorldX(screenX);
        double wy = camera.screenToWorldY(screenY);
        Rect2D vis = camera.getVisibleWorldRect(Math.max(1, getWidth()), Math.max(1, getHeight()));
        double searchR = Math.hypot(vis.width(), vis.height()) * 0.65;
        float opacity = (activeTool == Enums.ToolType.HIGHLIGHTER) ? Math.max(0.42f, highlighterOpacity) : 0.92f;

        ContourFillDetector.Result res = ContourFillDetector.detectAtPoint(
                page.getStrokes(), wx, wy, searchR, token, opacity);
        if (res.kind == ContourFillDetector.Kind.CLOSED_POLYGON && res.fillRegion != null) {
            page.history.execute(page, new CommandHistory.AddFillCommand(res.fillRegion));
            strokeRenderer.startFillRevealAnimation(res.fillRegion, wx, wy);
            profile.recordRecentColor(token);
            syncSaoOverlay();
            performHapticFeedback(HapticFeedbackConstants.CONFIRM,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
            notifyMessage(R.string.notice_fill_applied);
            scheduleAutosave(true);
            notifyHud();
            postInvalidateOnAnimation();
        } else {
            notifyMessage(R.string.notice_fill_open_contour);
            invalidate();
        }
    }

    public void clearBackgroundTint() {
        if (page == null || page.backgroundTintArgb == 0) return;
        page.history.execute(page, new CommandHistory.UpdatePageBackgroundTintCommand(page.backgroundTintArgb, 0));
        notifyMessage(R.string.notice_fill_cleared);
        scheduleAutosave(true);
        notifyHud();
        invalidate();
    }

    public void clearSelection() {
        boolean had = (activeSelection != null);
        activeSelection = null;
        lassoInteraction = LASSO_IDLE;
        lassoPtsCount = 0;
        lassoMoveExceededSlop = false;
        rotateHandleScreenX = -9999f;
        rotateHandleScreenY = -9999f;
        Arrays.fill(cornerHandleScreenX, -9999f);
        Arrays.fill(cornerHandleScreenY, -9999f);
        resetLassoPreview();
        if (had) {
            if (canvasListener != null) {
                canvasListener.onLassoSelectionChanged(false, false);
            }
            invalidate();
        }
    }

    public boolean hasActiveSelection() {
        return activeSelection != null && !activeSelection.isEmpty();
    }

    public boolean hasSelectedDrawing() {
        return activeSelection != null
                && (!activeSelection.strokeIds.isEmpty() || !activeSelection.fillIds.isEmpty());
    }

    public void mirrorActiveDrawing() {
        if (page == null || !hasSelectedDrawing()) return;
        abortLiveLassoInteraction();
        Rect2D drawingBounds = activeSelection.bounds;
        if (!activeSelection.textBoxIds.isEmpty()) {
            drawingBounds = Rect2D.empty();
            for (int i = 0; i < page.strokeCount(); i++) {
                Stroke stroke = page.getStrokeAt(i);
                if (activeSelection.strokeIds.contains(stroke.id)) drawingBounds.unionInPlace(stroke.worldBounds);
            }
            for (int i = 0; i < page.fillCount(); i++) {
                FillRegion fill = page.getFillAt(i);
                if (activeSelection.fillIds.contains(fill.id)) drawingBounds.unionInPlace(fill.worldBounds);
            }
        }
        if (drawingBounds.isEmpty()) return;
        double axisX = drawingBounds.centerX();
        List<CommandHistory.ReplacedStroke> strokes = new ArrayList<>();
        List<CommandHistory.ReplacedFill> fills = new ArrayList<>();
        Set<UUID> strokeIds = new HashSet<>();
        Set<UUID> fillIds = new HashSet<>();
        Rect2D bounds = Rect2D.empty();
        for (int i = 0; i < page.strokeCount(); i++) {
            Stroke original = page.getStrokeAt(i);
            if (activeSelection.strokeIds.contains(original.id)) {
                Stroke mirrored = SelectionTransform.mirrorStrokeHorizontally(original, axisX);
                strokes.add(new CommandHistory.ReplacedStroke(i, original, mirrored));
                strokeIds.add(mirrored.id);
                bounds.unionInPlace(mirrored.worldBounds);
            }
        }
        for (int i = 0; i < page.fillCount(); i++) {
            FillRegion original = page.getFillAt(i);
            if (activeSelection.fillIds.contains(original.id)) {
                FillRegion mirrored = SelectionTransform.mirrorFillHorizontally(original, axisX);
                fills.add(new CommandHistory.ReplacedFill(i, original, mirrored));
                fillIds.add(mirrored.id);
                bounds.unionInPlace(mirrored.worldBounds);
            }
        }
        if (strokes.isEmpty() && fills.isEmpty()) return;
        for (int i = 0; i < page.textBoxCount(); i++) {
            TextBox text = page.getTextBoxAt(i);
            if (activeSelection.textBoxIds.contains(text.id)) bounds.unionInPlace(text.worldBounds);
        }
        page.history.execute(page, new CommandHistory.TransformSelectionCommand(strokes, fills, List.of()));
        activeSelection = new LassoSelector.Selection(strokeIds, fillIds, activeSelection.textBoxIds, bounds);
        scheduleAutosave(true);
        notifyHud();
        invalidate();
    }

    public boolean copyActiveSelection() {
        SelectionClipboard copy = captureActiveSelection();
        if (copy == null) return false;
        selectionClipboard = copy;
        return true;
    }

    public boolean canPasteSelection() {
        return page != null && selectionClipboard != null;
    }

    public void pasteSelection() {
        if (!canPasteSelection()) return;
        Rect2D view = getCurrentViewWorldRect();
        insertSelection(selectionClipboard, view.centerX(), view.centerY());
    }

    public void duplicateActiveSelection() {
        SelectionClipboard copy = captureActiveSelection();
        if (copy == null) return;
        Rect2D view = getCurrentViewWorldRect();
        double offset = 28f * density / camera.getPxPerPt();
        double x = activeSelection.bounds.centerX();
        double y = activeSelection.bounds.centerY();
        insertSelection(copy, x + (x + 2 * offset <= view.maxX ? offset : -offset),
                y + (y + 2 * offset <= view.maxY ? offset : -offset));
    }

    private SelectionClipboard captureActiveSelection() {
        return page != null && hasActiveSelection() ? SelectionClipboard.capture(page, activeSelection) : null;
    }

    private void insertSelection(SelectionClipboard copy, double centerX, double centerY) {
        clearSelection();
        setActiveTool(Enums.ToolType.LASSO, false);
        activeSelection = copy.paste(page, centerX, centerY);
        lassoPreviewAnchorX = activeSelection.bounds.centerX();
        lassoPreviewAnchorY = activeSelection.bounds.centerY();
        if (canvasListener != null) {
            canvasListener.onLassoSelectionChanged(true, activeSelection.textBoxIds.size() == 1);
        }
        scheduleAutosave(true);
        notifyHud();
        invalidate();
    }

    /** Devuelve la caja de texto si la selección Lazo actual contiene exactamente 1 TextBox. */
    public TextBox getSingleSelectedTextBox() {
        if (page == null || activeSelection == null || activeSelection.textBoxIds.size() != 1) {
            return null;
        }
        UUID target = activeSelection.textBoxIds.iterator().next();
        for (int i = 0, n = page.textBoxCount(); i < n; i++) {
            TextBox tb = page.getTextBoxAt(i);
            if (tb.id.equals(target)) return tb;
        }
        return null;
    }

    public void deleteActiveSelection() {
        if (page == null || activeSelection == null || activeSelection.isEmpty()) return;
        List<CommandHistory.IndexedStroke> sDel = new ArrayList<>();
        for (int i = 0, n = page.strokeCount(); i < n; i++) {
            Stroke s = page.getStrokeAt(i);
            if (activeSelection.strokeIds.contains(s.id)) sDel.add(new CommandHistory.IndexedStroke(i, s));
        }
        List<CommandHistory.IndexedFill> fDel = new ArrayList<>();
        for (int i = 0, n = page.fillCount(); i < n; i++) {
            FillRegion f = page.getFillAt(i);
            if (activeSelection.fillIds.contains(f.id)) fDel.add(new CommandHistory.IndexedFill(i, f));
        }
        List<CommandHistory.IndexedTextBox> tDel = new ArrayList<>();
        for (int i = 0, n = page.textBoxCount(); i < n; i++) {
            TextBox tb = page.getTextBoxAt(i);
            if (activeSelection.textBoxIds.contains(tb.id)) tDel.add(new CommandHistory.IndexedTextBox(i, tb));
        }
        if (!sDel.isEmpty() || !fDel.isEmpty() || !tDel.isEmpty()) {
            page.history.execute(page, new CommandHistory.DeleteSelectionCommand(sDel, fDel, tDel));
            scheduleAutosave(true);
            notifyHud();
        }
        clearSelection();
        invalidate();
    }

    /** Coloca una nueva caja de texto (dictada o escrita) en la posición reciente del lápiz o centro de vista. */
    public void placeNewTextBox(String text, float fontSizePt, boolean fromVoice) {
        if (page == null || text == null || text.trim().isEmpty()) return;
        float sx = (lastStylusScreenX >= 0f && (SystemClock.uptimeMillis() - lastStylusSeenMs) <= 15000L)
                ? lastStylusScreenX : (getWidth() * 0.35f);
        float sy = (lastStylusScreenY >= 0f && (SystemClock.uptimeMillis() - lastStylusSeenMs) <= 15000L)
                ? lastStylusScreenY : (getHeight() * 0.35f);
        double wx = camera.screenToWorldX(sx);
        double wy = camera.screenToWorldY(sy);

        float maxW = 280f;
        int flags = fromVoice ? TextBox.FLAG_FROM_VOICE : 0;
        float h = StrokeCanvasRenderer.measureTextBoxHeightPt(text.trim(), maxW, fontSizePt, flags);
        TextBox box = new TextBox(UUID.randomUUID(), wx, wy, maxW, h, fontSizePt,
                penColor, 1.0f, flags, text.trim(), System.currentTimeMillis());
        page.history.execute(page, new CommandHistory.AddTextBoxCommand(box));
        scheduleAutosave(true);
        notifyHud();
        invalidate();
    }

    public void updateExistingTextBox(TextBox original, String newText, float newFontSizePt) {
        if (page == null || original == null) return;
        String clean = (newText != null) ? newText.trim() : "";
        if (clean.isEmpty()) {
            deleteExistingTextBox(original);
            return;
        }
        for (int i = 0, n = page.textBoxCount(); i < n; i++) {
            if (page.getTextBoxAt(i).id.equals(original.id)) {
                float h = StrokeCanvasRenderer.measureTextBoxHeightPt(clean, original.maxWidthPt, newFontSizePt, original.flags);
                TextBox updated = original.withContent(clean, h, newFontSizePt, original.color, original.flags);
                page.history.execute(page, new CommandHistory.UpdateTextBoxCommand(i, original, updated));
                clearSelection();
                scheduleAutosave(true);
                notifyHud();
                invalidate();
                return;
            }
        }
    }

    public void deleteExistingTextBox(TextBox target) {
        if (page == null || target == null) return;
        for (int i = 0, n = page.textBoxCount(); i < n; i++) {
            if (page.getTextBoxAt(i).id.equals(target.id)) {
                page.history.execute(page, new CommandHistory.DeleteSelectionCommand(
                        Collections.emptyList(), Collections.emptyList(),
                        Collections.singletonList(new CommandHistory.IndexedTextBox(i, target))));
                clearSelection();
                scheduleAutosave(true);
                notifyHud();
                invalidate();
                return;
            }
        }
    }

    public void undo() {
        if (page == null) return;
        clearSelection();
        Enums.ThemeId prevTheme = page.theme;
        if (page.history.undo(page)) {
            syncSaoOverlay();
            if (page.theme != prevTheme && canvasListener != null) {
                canvasListener.onThemeSyncNeeded(page.theme);
            }
            scheduleAutosave(true);
            notifyHud();
            invalidate();
        }
    }

    public void redo() {
        if (page == null) return;
        clearSelection();
        Enums.ThemeId prevTheme = page.theme;
        if (page.history.redo(page)) {
            syncSaoOverlay();
            if (page.theme != prevTheme && canvasListener != null) {
                canvasListener.onThemeSyncNeeded(page.theme);
            }
            scheduleAutosave(true);
            notifyHud();
            invalidate();
        }
    }

    public void applyPageStyle(Enums.TemplateType template, Enums.CellSizePreset cellSize, Enums.ThemeId theme) {
        if (page == null) return;
        if (page.template == template && page.cellSize == cellSize && page.theme == theme) return;
        boolean switchedToKanji = (template == Enums.TemplateType.KANJI_GRID && page.template != Enums.TemplateType.KANJI_GRID);
        boolean leftKanji = (template != Enums.TemplateType.KANJI_GRID && page.template == Enums.TemplateType.KANJI_GRID);
        page.history.execute(page, new CommandHistory.UpdatePageStyleCommand(
                page.template, page.cellSize, page.theme, template, cellSize, theme));
        if (switchedToKanji) {
            smartShapesEnabled = false;
        } else if (leftKanji) {
            smartShapesEnabled = profile.isSmartShapesPreferred();
        }
        syncSaoOverlay();
        scheduleAutosave(true);
        notifyHud();
        invalidate();
    }

    public void fitAllNotesOrReset() {
        if (page == null) return;
        Rect2D bounds = page.computeContentBounds();
        if (bounds.isEmpty()) {
            camera.resetHome();
        } else {
            camera.fitBounds(bounds, getWidth(), getHeight(), 40.0);
        }
        syncCameraToPage();
        notifyHud();
        invalidate();
    }

    public void resetViewHome() {
        camera.resetHome();
        syncCameraToPage();
        notifyHud();
        invalidate();
    }

    public void clearRenderCache() {
        strokeRenderer.clearCache();
    }

    public void flushPendingAutosaveCallback() {
        uiHandler.removeCallbacks(autosaveRunnable);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        int stripH = Math.min(h, Math.round(200f * density));
        int top = Math.max(0, (h - stripH) / 2);
        int stripW = Math.round(36f * density);
        List<Rect> rects = new ArrayList<>(2);
        rects.add(new Rect(0, top, stripW, top + stripH));
        rects.add(new Rect(Math.max(0, w - stripW), top, w, top + stripH));
        setSystemGestureExclusionRects(rects);
    }

    @Override
    public boolean onHoverEvent(MotionEvent event) {
        stylusBridge.observeMotionButtons(event);
        int toolType = event.getToolType(0);
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
            lastStylusScreenX = event.getX(0);
            lastStylusScreenY = event.getY(0);
            lastStylusSeenMs = SystemClock.uptimeMillis();
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_HOVER_ENTER) {
                arbiter.onHover(GestureArbiter.ActionKind.HOVER_ENTER, event.getEventTime());
            } else if (action == MotionEvent.ACTION_HOVER_MOVE) {
                arbiter.onHover(GestureArbiter.ActionKind.HOVER_MOVE, event.getEventTime());
            } else if (action == MotionEvent.ACTION_HOVER_EXIT) {
                arbiter.onHover(GestureArbiter.ActionKind.HOVER_EXIT, event.getEventTime());
            }
        }
        return super.onHoverEvent(event);
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        stylusBridge.observeMotionButtons(event);
        return super.onGenericMotionEvent(event);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        stylusBridge.observeMotionButtons(event);

        int actionMasked = event.getActionMasked();
        int actionIndex = event.getActionIndex();
        int actionPointerId = event.getPointerId(actionIndex);
        int stylusIndex = findStylusPointerIndex(event);
        boolean hasStylus = (stylusIndex >= 0);

        // 0. Bloquear gestos residuales justo al cerrar menús/diálogos (nunca pintar al cerrar).
        if (actionMasked == MotionEvent.ACTION_DOWN && SystemClock.uptimeMillis() < suppressCanvasTouchUntilMs) {
            suppressingResidualGesture = true;
            return true;
        }
        if (suppressingResidualGesture) {
            if (actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL) {
                suppressingResidualGesture = false;
            }
            return true;
        }

        if ((actionMasked == MotionEvent.ACTION_DOWN || actionMasked == MotionEvent.ACTION_POINTER_DOWN)
                && isStylusTool(event.getToolType(actionIndex))) {
            requestUnbufferedDispatch(event);
        }

        // 1. PRIORIDAD ABSOLUTA M3b: consumir el resto del toque si ya disparó SAO o abortó tras vibración.
        // Un ACTION_DOWN completamente nuevo jamás pertenece a la pulsación anterior: limpiar el candado siempre.
        if (actionMasked == MotionEvent.ACTION_DOWN) {
            consumeRestOfStylusPress = false;
            penHoldPointerId = -1;
        }
        if (consumeRestOfStylusPress) {
            if (actionMasked == MotionEvent.ACTION_UP
                    || actionMasked == MotionEvent.ACTION_CANCEL
                    || (actionMasked == MotionEvent.ACTION_POINTER_UP && actionPointerId == penHoldPointerId)) {
                consumeRestOfStylusPress = false;
                penHoldPointerId = -1;
            }
            return true;
        }

        // 1b. Modo Gotero (Fase 4): muestrea el color visible exacto (tinta, resaltador, relleno o papel).
        if (eyedropperActive) {
            float ex = event.getX(actionIndex);
            float ey = event.getY(actionIndex);
            if (actionMasked == MotionEvent.ACTION_DOWN || actionMasked == MotionEvent.ACTION_MOVE) {
                eyedropperTouching = true;
                eyedropperX = ex;
                eyedropperY = ey;
                eyedropperSampledArgb = sampleSnapshotPixel(ex, ey);
                invalidate();
            } else if (actionMasked == MotionEvent.ACTION_UP) {
                int picked = sampleSnapshotPixel(ex, ey);
                finishEyedropperWithColor(picked);
            } else if (actionMasked == MotionEvent.ACTION_CANCEL) {
                cancelEyedropperMode();
            }
            return true;
        }

        // 2. Menú SAO visible: enrutar ciclo táctil completo (arcos continuos + nodos + ColorDrop).
        if (saoOverlay.isVisible()) {
            // Si el lápiz está activo arrastrando un color o arco, ignorar levantamientos secundarios de palma/dedo.
            if (hasStylus && saoOverlay.isCapturingDrag()
                    && (actionMasked == MotionEvent.ACTION_POINTER_DOWN || actionMasked == MotionEvent.ACTION_POINTER_UP)
                    && actionIndex != stylusIndex) {
                return true;
            }
            int saoIdx = hasStylus ? stylusIndex : actionIndex;
            float tx = event.getX(saoIdx);
            float ty = event.getY(saoIdx);
            if (saoOverlay.isCapturingDrag() || saoOverlay.isPointInside(tx, ty)) {
                saoOverlay.onTouchEvent(actionMasked, tx, ty);
                invalidate();
                return true;
            }
        }

        // 3. Seguimiento del lápiz real (incluye palma apoyada en índice 0) y Pen-Hold SAO / Relleno 2.0 s.
        // Se evalúa ANTES del Lazo para que mantener la punta quieta también despliegue SAO cuando Lazo está activo.
        if (hasStylus) {
            int stylusPtrId = event.getPointerId(stylusIndex);
            float sx = event.getX(stylusIndex);
            float sy = event.getY(stylusIndex);
            lastStylusScreenX = sx;
            lastStylusScreenY = sy;
            lastStylusSeenMs = SystemClock.uptimeMillis();
            if (motionPredictor != null) {
                motionPredictor.record(event);
            }

            boolean stylusLanding = (actionMasked == MotionEvent.ACTION_DOWN || actionMasked == MotionEvent.ACTION_POINTER_DOWN)
                    && isStylusTool(event.getToolType(actionIndex));
            boolean stylusLifting = (actionMasked == MotionEvent.ACTION_UP || actionMasked == MotionEvent.ACTION_CANCEL)
                    || (actionMasked == MotionEvent.ACTION_POINTER_UP && actionPointerId == penHoldPointerId);

            if (stylusLanding && !saoOverlay.isVisible()) {
                boolean touchingLassoHandle = false;
                if (activeTool == Enums.ToolType.LASSO && activeSelection != null && !activeSelection.isEmpty()) {
                    touchingLassoHandle = Math.hypot(sx - rotateHandleScreenX, sy - rotateHandleScreenY) <= 22f * density
                            || hitTestCornerHandleScreen(sx, sy) != SelectionTransform.HANDLE_NONE;
                }
                cancelPenHoldTimers();
                if (!touchingLassoHandle) {
                    penHoldArmed = true;
                    penHoldBuzzed = false;
                    penHoldPointerId = stylusPtrId;
                    penHoldX = sx;
                    penHoldY = sy;
                    penHoldFilteredX = sx;
                    penHoldFilteredY = sy;
                    penHoldFilteredPathDp = 0f;
                    penHoldMinX = penHoldMaxX = sx;
                    penHoldMinY = penHoldMaxY = sy;
                    penHoldDownMs = SystemClock.uptimeMillis();
                    if (penHoldSaoEnabled) {
                        uiHandler.postDelayed(penHoldBuzzRunnable, PEN_HOLD_BUZZ_MS);
                    } else if (activeTool != Enums.ToolType.LASSO) {
                        // Sin Pen-Hold SAO: mantener quieto 2.0 s dispara Relleno vectorial / tinte de fondo.
                        uiHandler.postDelayed(stationaryFillWarnRunnable, FILL_WARN_MS);
                    }
                }
            } else if (actionMasked == MotionEvent.ACTION_MOVE && penHoldArmed && stylusPtrId == penHoldPointerId) {
                // Alimentar también muestras históricas de 240 Hz para detectar letras diminutas y rápidas (ej. "o", "e").
                boolean brokeStillness = false;
                int hCount = event.getHistorySize();
                for (int h = 0; h < hCount; h++) {
                    if (recordPenHoldSampleAndCheckBreak(
                            event.getHistoricalX(stylusIndex, h),
                            event.getHistoricalY(stylusIndex, h))) {
                        brokeStillness = true;
                        break;
                    }
                }
                if (!brokeStillness && recordPenHoldSampleAndCheckBreak(sx, sy)) {
                    brokeStillness = true;
                }
                if (brokeStillness) {
                    boolean wasBuzzedOrFillRing = penHoldBuzzed || (fillRingVisible && fillRingForStationary);
                    cancelPenHoldTimers();
                    if (wasBuzzedOrFillRing) {
                        arbiter.onInput(new GestureArbiter.InputSample(
                                GestureArbiter.ActionKind.CANCEL, stylusPtrId, event.getEventTime(), true,
                                new GestureArbiter.PointerData[0]));
                        consumeRestOfStylusPress = true;
                        return true;
                    }
                }
            } else if (stylusLifting && penHoldArmed) {
                boolean wasBuzzedOrFillRing = penHoldBuzzed || (fillRingVisible && fillRingForStationary);
                cancelPenHoldTimers();
                if (wasBuzzedOrFillRing) {
                    arbiter.onInput(new GestureArbiter.InputSample(
                            GestureArbiter.ActionKind.CANCEL, stylusPtrId, event.getEventTime(), true,
                            new GestureArbiter.PointerData[0]));
                    penHoldPointerId = -1;
                    return true;
                }
                penHoldPointerId = -1;
            }
        }

        if (penHoldBuzzed || (fillRingVisible && fillRingForStationary)) {
            return true;
        }

        // 4. Herramienta Lazo activa (1 puntero de lápiz o 1 dedo si Finger-Lock está desactivado).
        // Si hay 2+ dedos, delegar directamente a GestureArbiter para conservar Pan/Zoom en todo momento.
        if (activeTool == Enums.ToolType.LASSO && page != null) {
            boolean twoOrMoreFingers = (event.getPointerCount() >= 2 && !hasStylus);
            if (twoOrMoreFingers) {
                abortLiveLassoInteraction();
            } else if (hasStylus || (!isFingerLockEnabled() && event.getPointerCount() == 1)) {
                int idx = hasStylus ? stylusIndex : 0;
                float lx = event.getX(idx);
                float ly = event.getY(idx);
                if (handleLassoTouch(actionMasked, lx, ly)) {
                    invalidate();
                    return true;
                }
            }
        }

        // 5. Drenar muestras históricas 240 Hz usando stylusIndex real.
        if (actionMasked == MotionEvent.ACTION_MOVE && hasStylus && arbiter.getState() == GestureArbiter.State.STYLUS_DRAWING) {
            int histSize = event.getHistorySize();
            for (int h = 0; h < histSize; h++) {
                float hx = event.getHistoricalX(stylusIndex, h);
                float hy = event.getHistoricalY(stylusIndex, h);
                float hp = event.getHistoricalPressure(stylusIndex, h);
                long ht = event.getHistoricalEventTime(h);
                if (erasingNow) {
                    double wx = camera.screenToWorldX(hx);
                    double wy = camera.screenToWorldY(hy);
                    applyEraseSegment(lastEraseWorldX, lastEraseWorldY, wx, wy, hx, hy, hp, ht);
                } else if (liveBuffer.isActive() && !shapeSnappedThisStroke) {
                    liveBuffer.appendSample(camera.screenToWorldX(hx), camera.screenToWorldY(hy), hp, ht);
                }
            }
        }

        // 6. Despachar muestra normalizada a GestureArbiter.
        GestureArbiter.ActionKind mappedAction = mapAction(actionMasked);
        if (mappedAction != null) {
            int count = event.getPointerCount();
            GestureArbiter.PointerData[] ptrs = new GestureArbiter.PointerData[count];
            for (int i = 0; i < count; i++) {
                float majorMm = (event.getTouchMajor(i) / xdpi) * 25.4f;
                ptrs[i] = new GestureArbiter.PointerData(
                        event.getPointerId(i),
                        event.getX(i),
                        event.getY(i),
                        event.getPressure(i),
                        majorMm,
                        mapToolType(event.getToolType(i)));
            }
            boolean canceledFlag = (event.getFlags() & MotionEvent.FLAG_CANCELED) != 0;
            arbiter.onInput(new GestureArbiter.InputSample(
                    mappedAction, actionPointerId, event.getEventTime(), canceledFlag, ptrs));
        }

        // 7. Punta predictiva API 34+ en double (desactivada limpiamente en API 31–33 sin crashear).
        if (actionMasked == MotionEvent.ACTION_MOVE && hasStylus && liveBuffer.isActive()
                && !shapeSnappedThisStroke && motionPredictor != null
                && (activeTool == Enums.ToolType.PEN || activeTool == Enums.ToolType.PENCIL)
                && motionPredictor.isAvailable(event.getDeviceId(), event.getSource())) {
            int stylusId = event.getPointerId(stylusIndex);
            MotionEvent predicted = motionPredictor.predictAhead(event, 7_000_000L);
            if (predicted != null) {
                try {
                    int pIdx = predicted.findPointerIndex(stylusId);
                    if (pIdx < 0 && predicted.getPointerCount() > 0) pIdx = 0;
                    if (pIdx >= 0) {
                        predictedWorldX = camera.screenToWorldX(predicted.getX(pIdx));
                        predictedWorldY = camera.screenToWorldY(predicted.getY(pIdx));
                        hasPredictedTip = true;
                    }
                } finally {
                    predicted.recycle();
                }
            } else {
                hasPredictedTip = false;
            }
        } else if (actionMasked != MotionEvent.ACTION_MOVE) {
            hasPredictedTip = false;
        }

        return true;
    }

    // ---- Lógica interactiva del Lazo (144 Hz GPU preview + horneado atómico en UP) ----

    private boolean handleLassoTouch(int actionMasked, float sx, float sy) {
        double wx = camera.screenToWorldX(sx);
        double wy = camera.screenToWorldY(sy);

        switch (actionMasked) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (activeSelection != null && !activeSelection.isEmpty()) {
                    // 1. Probar primero el handle circular superior de rotación (girar selección).
                    if (Math.hypot(sx - rotateHandleScreenX, sy - rotateHandleScreenY) <= 22f * density) {
                        lassoPreviewAnchorX = activeSelection.bounds.centerX();
                        lassoPreviewAnchorY = activeSelection.bounds.centerY();
                        lassoPreviewScale = 1.0;
                        lassoPreviewTx = 0.0;
                        lassoPreviewTy = 0.0;
                        lassoPreviewRotationRad = 0.0;
                        lassoRotateStartAngleRad = Math.atan2(wy - lassoPreviewAnchorY, wx - lassoPreviewAnchorX);
                        lassoRotateSnappedPrev = false;
                        lassoInteraction = LASSO_ROTATING;
                        return true;
                    }
                    // 2. Probar las 4 esquinas de escala usando sus coordenadas reales en pantalla
                    //    (con prioridad para mover cuando el toque cae cerca del centro de una figura chica).
                    int handle = hitTestCornerHandleScreen(sx, sy);
                    if (handle != SelectionTransform.HANDLE_NONE) {
                        double[] anchor = SelectionTransform.getOppositeAnchor(activeSelection.bounds, handle);
                        double[] corner = SelectionTransform.getHandleCorner(activeSelection.bounds, handle);
                        lassoPreviewAnchorX = anchor[0];
                        lassoPreviewAnchorY = anchor[1];
                        lassoPreviewCorner0X = corner[0];
                        lassoPreviewCorner0Y = corner[1];
                        lassoPreviewScale = 1.0;
                        lassoPreviewTx = 0.0;
                        lassoPreviewTy = 0.0;
                        lassoPreviewRotationRad = 0.0;
                        lassoInteraction = LASSO_SCALING;
                        return true;
                    }
                    // 3. Opción A: arrastrar desde CUALQUIER zona libre de la pantalla (incluso lejos de la figura)
                    //    mueve la selección sin taparla; un toque corto sin arrastrar afuera deselecciona.
                    lassoDownScreenX = sx;
                    lassoDownScreenY = sy;
                    lassoDownInsideBox = selectionScreenRect.contains(sx, sy);
                    lassoMoveExceededSlop = false;
                    lassoDragStartWorldX = wx;
                    lassoDragStartWorldY = wy;
                    lassoPreviewAnchorX = activeSelection.bounds.centerX();
                    lassoPreviewAnchorY = activeSelection.bounds.centerY();
                    lassoPreviewScale = 1.0;
                    lassoPreviewTx = 0.0;
                    lassoPreviewTy = 0.0;
                    lassoPreviewRotationRad = 0.0;
                    lassoInteraction = LASSO_MOVING;
                    return true;
                }

                lassoInteraction = LASSO_DRAWING;
                lassoPtsCount = 0;
                appendLassoWorldPoint(wx, wy);
                return true;
            }

            case MotionEvent.ACTION_MOVE: {
                if (lassoInteraction == LASSO_DRAWING) {
                    appendLassoWorldPoint(wx, wy);
                    return true;
                } else if (lassoInteraction == LASSO_MOVING) {
                    if (!lassoMoveExceededSlop) {
                        if (Math.hypot(sx - lassoDownScreenX, sy - lassoDownScreenY) >= 6.5f * density) {
                            lassoMoveExceededSlop = true;
                            // Re-anclar el inicio para que el movimiento empiece sedoso sin salto inicial.
                            lassoDragStartWorldX = wx;
                            lassoDragStartWorldY = wy;
                        }
                    }
                    if (lassoMoveExceededSlop) {
                        lassoPreviewTx = wx - lassoDragStartWorldX;
                        lassoPreviewTy = wy - lassoDragStartWorldY;
                    }
                    return true;
                } else if (lassoInteraction == LASSO_SCALING) {
                    lassoPreviewScale = SelectionTransform.computeUniformScale(
                            lassoPreviewAnchorX, lassoPreviewAnchorY,
                            lassoPreviewCorner0X, lassoPreviewCorner0Y,
                            wx, wy);
                    return true;
                } else if (lassoInteraction == LASSO_ROTATING) {
                    double curAngle = Math.atan2(wy - lassoPreviewAnchorY, wx - lassoPreviewAnchorX);
                    double rawDelta = curAngle - lassoRotateStartAngleRad;
                    double snapped = SelectionTransform.snapRightAngle(rawDelta, Math.toRadians(4.0));
                    boolean isSnapped = (snapped != rawDelta);
                    if (isSnapped && !lassoRotateSnappedPrev) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK,
                                HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
                    }
                    lassoRotateSnappedPrev = isSnapped;
                    lassoPreviewRotationRad = snapped;
                    return true;
                }
                return false;
            }

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                if (lassoInteraction == LASSO_DRAWING) {
                    lassoInteraction = LASSO_IDLE;
                    LassoSelector.Selection sel = LassoSelector.select(page, lassoPtsX, lassoPtsY, lassoPtsCount);
                    lassoPtsCount = 0;
                    if (!sel.isEmpty()) {
                        activeSelection = sel;
                        if (canvasListener != null) {
                            canvasListener.onLassoSelectionChanged(true, sel.textBoxIds.size() == 1);
                        }
                    } else {
                        clearSelection();
                    }
                    return true;
                } else if (lassoInteraction == LASSO_MOVING) {
                    if (lassoMoveExceededSlop) {
                        bakeLassoTransformToPage();
                    } else if (!lassoDownInsideBox) {
                        // Toque corto fuera de la figura sin arrastrar -> deseleccionar limpiamente.
                        clearSelection();
                    }
                    lassoInteraction = LASSO_IDLE;
                    resetLassoPreview();
                    return true;
                } else if (lassoInteraction == LASSO_SCALING
                        || lassoInteraction == LASSO_ROTATING) {
                    bakeLassoTransformToPage();
                    lassoInteraction = LASSO_IDLE;
                    resetLassoPreview();
                    return true;
                }
                return false;
            }

            case MotionEvent.ACTION_CANCEL:
                abortLiveLassoInteraction();
                return true;

            default:
                return false;
        }
    }

    private void abortLiveLassoInteraction() {
        lassoInteraction = LASSO_IDLE;
        lassoPtsCount = 0;
        resetLassoPreview();
    }

    private void resetLassoPreview() {
        lassoPreviewScale = 1.0;
        lassoPreviewTx = 0.0;
        lassoPreviewTy = 0.0;
        lassoPreviewRotationRad = 0.0;
        lassoRotateSnappedPrev = false;
    }

    private void appendLassoWorldPoint(double wx, double wy) {
        if (lassoPtsCount > 0) {
            double dx = wx - lassoPtsX[lassoPtsCount - 1];
            double dy = wy - lassoPtsY[lassoPtsCount - 1];
            if (dx * dx + dy * dy < 4.0) return;
        }
        if (lassoPtsCount >= lassoPtsX.length) {
            int cap = lassoPtsX.length * 2;
            lassoPtsX = Arrays.copyOf(lassoPtsX, cap);
            lassoPtsY = Arrays.copyOf(lassoPtsY, cap);
        }
        lassoPtsX[lassoPtsCount] = wx;
        lassoPtsY[lassoPtsCount] = wy;
        lassoPtsCount++;
    }

    /** Hornea una transformación de Lazo (mover, escalar o rotar) en 1 solo TransformSelectionCommand. */
    private void bakeLassoTransformToPage() {
        if (page == null || activeSelection == null || activeSelection.isEmpty()) return;
        boolean hasRot = Math.abs(lassoPreviewRotationRad) > 1e-3;
        boolean changed = hasRot
                || Math.abs(lassoPreviewScale - 1.0) > 1e-3
                || Math.abs(lassoPreviewTx) > 0.25
                || Math.abs(lassoPreviewTy) > 0.25;
        if (!changed) return;

        List<CommandHistory.ReplacedStroke> rStrokes = new ArrayList<>();
        List<CommandHistory.ReplacedFill> rFills = new ArrayList<>();
        List<CommandHistory.ReplacedTextBox> rTexts = new ArrayList<>();

        Set<UUID> newStrokeIds = new HashSet<>();
        Set<UUID> newFillIds = new HashSet<>();
        Set<UUID> newTextIds = new HashSet<>();
        Rect2D newBounds = Rect2D.empty();

        for (int i = 0, n = page.strokeCount(); i < n; i++) {
            Stroke s = page.getStrokeAt(i);
            if (activeSelection.strokeIds.contains(s.id)) {
                Stroke ns = hasRot
                        ? SelectionTransform.rotateStroke(s, lassoPreviewAnchorX, lassoPreviewAnchorY, lassoPreviewRotationRad)
                        : SelectionTransform.transformStroke(s, lassoPreviewAnchorX, lassoPreviewAnchorY,
                                lassoPreviewScale, lassoPreviewTx, lassoPreviewTy);
                rStrokes.add(new CommandHistory.ReplacedStroke(i, s, ns));
                newStrokeIds.add(ns.id);
                newBounds.unionInPlace(ns.worldBounds);
            }
        }
        for (int i = 0, n = page.fillCount(); i < n; i++) {
            FillRegion f = page.getFillAt(i);
            if (activeSelection.fillIds.contains(f.id)) {
                FillRegion nf = hasRot
                        ? SelectionTransform.rotateFill(f, lassoPreviewAnchorX, lassoPreviewAnchorY, lassoPreviewRotationRad)
                        : f.transformed(lassoPreviewAnchorX, lassoPreviewAnchorY,
                                lassoPreviewScale, lassoPreviewTx, lassoPreviewTy);
                rFills.add(new CommandHistory.ReplacedFill(i, f, nf));
                newFillIds.add(nf.id);
                newBounds.unionInPlace(nf.worldBounds);
            }
        }
        for (int i = 0, n = page.textBoxCount(); i < n; i++) {
            TextBox tb = page.getTextBoxAt(i);
            if (activeSelection.textBoxIds.contains(tb.id)) {
                TextBox ntb;
                if (hasRot) {
                    // Orbitar el centro de la caja de texto alrededor del pivote conservando legibilidad horizontal.
                    double cx = tb.worldBounds.centerX() - lassoPreviewAnchorX;
                    double cy = tb.worldBounds.centerY() - lassoPreviewAnchorY;
                    double cos = Math.cos(lassoPreviewRotationRad);
                    double sin = Math.sin(lassoPreviewRotationRad);
                    double newCx = lassoPreviewAnchorX + (cx * cos - cy * sin);
                    double newCy = lassoPreviewAnchorY + (cx * sin + cy * cos);
                    double tx = newCx - tb.worldBounds.centerX();
                    double ty = newCy - tb.worldBounds.centerY();
                    ntb = tb.transformed(lassoPreviewAnchorX, lassoPreviewAnchorY, 1.0, tx, ty);
                } else {
                    ntb = tb.transformed(lassoPreviewAnchorX, lassoPreviewAnchorY,
                            lassoPreviewScale, lassoPreviewTx, lassoPreviewTy);
                }
                rTexts.add(new CommandHistory.ReplacedTextBox(i, tb, ntb));
                newTextIds.add(ntb.id);
                newBounds.unionInPlace(ntb.worldBounds);
            }
        }

        if (!rStrokes.isEmpty() || !rFills.isEmpty() || !rTexts.isEmpty()) {
            page.history.execute(page, new CommandHistory.TransformSelectionCommand(rStrokes, rFills, rTexts));
            activeSelection = new LassoSelector.Selection(newStrokeIds, newFillIds, newTextIds, newBounds);
            scheduleAutosave(true);
            notifyHud();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (page == null) {
            canvas.drawColor(Enums.ThemeId.CHARCOAL_DARK.backgroundArgb);
            return;
        }

        StrokeCanvasRenderer.SelectionPreview preview = null;
        if (activeSelection != null && (lassoInteraction == LASSO_MOVING
                || lassoInteraction == LASSO_SCALING || lassoInteraction == LASSO_ROTATING)) {
            preview = new StrokeCanvasRenderer.SelectionPreview(
                    activeSelection.strokeIds, activeSelection.fillIds, activeSelection.textBoxIds,
                    lassoPreviewAnchorX, lassoPreviewAnchorY, lassoPreviewScale, lassoPreviewTx, lassoPreviewTy,
                    (float) Math.toDegrees(lassoPreviewRotationRad));
        }

        strokeRenderer.renderPage(
                canvas, page, camera, templateRenderer,
                getWidth(), getHeight(), true, false,
                liveBuffer, predictedWorldX, predictedWorldY, hasPredictedTip, preview);

        // Z6: Lazo libre dibujándose o caja seleccionada + 4 handles de esquina.
        if (lassoInteraction == LASSO_DRAWING && lassoPtsCount >= 2) {
            lassoLoopPath.reset();
            lassoLoopPath.moveTo(camera.worldToScreenX(lassoPtsX[0]), camera.worldToScreenY(lassoPtsY[0]));
            for (int i = 1; i < lassoPtsCount; i++) {
                lassoLoopPath.lineTo(camera.worldToScreenX(lassoPtsX[i]), camera.worldToScreenY(lassoPtsY[i]));
            }
            canvas.drawPath(lassoLoopPath, lassoLinePaint);
        } else if (activeSelection != null && !activeSelection.isEmpty()) {
            drawSelectionBoxAndHandles(canvas, activeSelection.bounds);
        }

        // Z6: Anillo guía dinámico del Borrador.
        if (erasingNow) {
            double displayPt = eraserDynamics.computeDisplayRadiusPt(eraserRadiusPt);
            float visualR = Math.max(8f * density, (float) (displayPt * (xdpi / 72.0)));
            canvas.drawCircle(eraserCursorScreenX, eraserCursorScreenY, visualR,
                    erasingPrecisionNow ? eraserPrecisionCursorPaint : eraserStrokeCursorPaint);
        }

        // Z6: Anillo de carga SAO (450 ms -> 720 ms).
        if (penHoldBuzzed && penHoldArmed) {
            float span = Math.max(1f, (float) (PEN_HOLD_OPEN_MS - PEN_HOLD_BUZZ_MS));
            float prog = Math.min(1f, (SystemClock.uptimeMillis() - penHoldBuzzStartMs) / span);
            float r = 22f * density;
            holdRingRect.set(penHoldX - r, penHoldY - r, penHoldX + r, penHoldY + r);
            canvas.drawCircle(penHoldX, penHoldY, r, holdRingBgPaint);
            canvas.drawArc(holdRingRect, -90f, 360f * prog, false, holdRingArcPaint);
            postInvalidateOnAnimation();
        }

        // Z6: Anillo de aviso progresivo para Relleno 2.0 s (1200 ms -> 2000 ms).
        if (fillRingVisible) {
            float span = Math.max(1f, (float) (FILL_COMMIT_MS - FILL_WARN_MS));
            float prog = Math.min(1f, (SystemClock.uptimeMillis() - fillRingStartMs) / span);
            float r = 26f * density;
            holdRingRect.set(fillRingX - r, fillRingY - r, fillRingX + r, fillRingY + r);
            canvas.drawCircle(fillRingX, fillRingY, r, holdRingBgPaint);
            canvas.drawArc(holdRingRect, -90f, 360f * prog, false, fillRingArcPaint);
            postInvalidateOnAnimation();
        }

        // Z6b: Previsualización en vivo de la figura sellada objetivo mientras arrastras ColorDrop.
        if (colorDropHoverRegion != null && colorDropHoverToken != null && colorDropHoverRegion.vertexCount() >= 3) {
            int argb = colorDropHoverToken.resolveArgb(page.theme, false);
            float pulse = 0.5f + 0.5f * (float) Math.sin(SystemClock.uptimeMillis() * 0.011);
            colorDropHoverPath.reset();
            colorDropHoverPath.moveTo(
                    camera.worldToScreenX(colorDropHoverRegion.originX + colorDropHoverRegion.dx[0]),
                    camera.worldToScreenY(colorDropHoverRegion.originY + colorDropHoverRegion.dy[0]));
            for (int i = 1, n = colorDropHoverRegion.vertexCount(); i < n; i++) {
                colorDropHoverPath.lineTo(
                        camera.worldToScreenX(colorDropHoverRegion.originX + colorDropHoverRegion.dx[i]),
                        camera.worldToScreenY(colorDropHoverRegion.originY + colorDropHoverRegion.dy[i]));
            }
            colorDropHoverPath.close();
            int fillA = Math.round(32f + 22f * pulse);
            int strokeA = Math.round(165f + 70f * pulse);
            colorDropHoverFillPaint.setColor((fillA << 24) | (argb & 0x00FFFFFF));
            colorDropHoverStrokePaint.setColor((strokeA << 24) | (argb & 0x00FFFFFF));
            canvas.drawPath(colorDropHoverPath, colorDropHoverFillPaint);
            canvas.drawPath(colorDropHoverPath, colorDropHoverStrokePaint);
            postInvalidateOnAnimation();
        }

        // Mantener 144 Hz mientras haya ondas progresivas de coloreado activas.
        if (strokeRenderer.hasActiveFillAnimations()) {
            postInvalidateOnAnimation();
        }

        // Z7: Menú radial SAO.
        if (saoOverlay.isVisible()) {
            saoOverlay.draw(canvas);
            if (saoOverlay.isAnimating()) {
                postInvalidateOnAnimation();
            }
        }

        // Z8: Lupa flotante del Gotero (Fase 4) arriba de la punta para no tapar el color muestreado.
        if (eyedropperActive && eyedropperTouching) {
            float loupeR = 26f * density;
            float ly = Math.max(safeTop + loupeR + 12f * density, eyedropperY - 62f * density);
            float lx = Math.max(loupeR + 8f * density, Math.min(getWidth() - loupeR - 8f * density, eyedropperX));
            eyedropperFillPaint.setStyle(Paint.Style.FILL);
            eyedropperFillPaint.setColor(eyedropperSampledArgb);
            canvas.drawCircle(lx, ly, loupeR, eyedropperFillPaint);
            eyedropperRingPaint.setStyle(Paint.Style.STROKE);
            eyedropperRingPaint.setStrokeWidth(3.0f * density);
            eyedropperRingPaint.setColor(0xFFFFFBF6);
            canvas.drawCircle(lx, ly, loupeR, eyedropperRingPaint);
            eyedropperRingPaint.setStrokeWidth(1.5f * density);
            eyedropperRingPaint.setColor(0xFF171717);
            canvas.drawCircle(lx, ly, loupeR + 2.2f * density, eyedropperRingPaint);
            // Cruz pequeña exacta en el punto muestreado.
            canvas.drawCircle(eyedropperX, eyedropperY, 4.5f * density, eyedropperRingPaint);
        }
    }

    // ---- API de Color personalizado y Gotero (Fase 4) ----

    public boolean isEyedropperActive() {
        return eyedropperActive;
    }

    public int getActiveColorResolvedArgb() {
        Enums.ThemeId th = (page != null && page.theme != null) ? page.theme : Enums.ThemeId.CHARCOAL_DARK;
        ColorToken tok = (activeTool == Enums.ToolType.HIGHLIGHTER) ? highlighterColor : penColor;
        return tok.resolveArgb(th, false);
    }

    public void selectColorFromExternal(ColorToken token) {
        if (token == null) return;
        if (activeTool == Enums.ToolType.HIGHLIGHTER) {
            highlighterColor = token;
        } else {
            penColor = token;
            if (activeTool.isEraserTool()) {
                activeTool = lastWritingTool.isWritingTool() ? lastWritingTool : Enums.ToolType.PEN;
            }
        }
        profile.recordRecentColor(token);
        syncSaoOverlay();
        notifyHud();
        invalidate();
    }

    public void startEyedropperMode() {
        if (page == null || getWidth() <= 0 || getHeight() <= 0) return;
        saoOverlay.close();
        clearColorDropHover();
        arbiter.closeSaoExternally();
        cancelPenHoldTimers();
        cancelShapeAndFillTimers();
        releaseEyedropperSnapshot();

        this.eyedropperPreviousColor = (activeTool == Enums.ToolType.HIGHLIGHTER) ? highlighterColor : penColor;
        int vw = getWidth();
        int vh = getHeight();
        float scale = Math.min(1.0f, 1280f / Math.max(vw, vh));
        int bw = Math.max(64, Math.round(vw * scale));
        int bh = Math.max(64, Math.round(vh * scale));
        this.eyedropperScale = scale;

        try {
            Bitmap bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            c.scale(scale, scale);
            strokeRenderer.renderPage(c, page, camera, templateRenderer, vw, vh,
                    true, false, null, 0.0, 0.0, false, null);
            this.eyedropperSnapshot = bmp;
        } catch (OutOfMemoryError ignored) {
            this.eyedropperSnapshot = null;
        }

        this.eyedropperSampledArgb = getActiveColorResolvedArgb();
        this.eyedropperTouching = false;
        this.eyedropperActive = true;
        if (canvasListener != null) {
            canvasListener.onEyedropperStateChanged(true);
        }
        invalidate();
    }

    public void cancelEyedropperMode() {
        if (!eyedropperActive) return;
        if (eyedropperPreviousColor != null) {
            if (activeTool == Enums.ToolType.HIGHLIGHTER) {
                highlighterColor = eyedropperPreviousColor;
            } else {
                penColor = eyedropperPreviousColor;
            }
        }
        eyedropperActive = false;
        eyedropperTouching = false;
        eyedropperPreviousColor = null;
        releaseEyedropperSnapshot();
        if (canvasListener != null) {
            canvasListener.onEyedropperStateChanged(false);
        }
        invalidate();
    }

    private void finishEyedropperWithColor(int argb) {
        eyedropperActive = false;
        eyedropperTouching = false;
        eyedropperPreviousColor = null;
        releaseEyedropperSnapshot();
        if (canvasListener != null) {
            canvasListener.onEyedropperStateChanged(false);
        }
        selectColorFromExternal(ColorToken.literal(argb | 0xFF000000));
        performHapticFeedback(HapticFeedbackConstants.CONFIRM,
                HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        notifyMessage(R.string.notice_color_picked);
    }

    private int sampleSnapshotPixel(float screenX, float screenY) {
        if (eyedropperSnapshot == null || eyedropperSnapshot.isRecycled()) {
            return getActiveColorResolvedArgb();
        }
        int px = Math.max(0, Math.min(eyedropperSnapshot.getWidth() - 1, Math.round(screenX * eyedropperScale)));
        int py = Math.max(0, Math.min(eyedropperSnapshot.getHeight() - 1, Math.round(screenY * eyedropperScale)));
        return eyedropperSnapshot.getPixel(px, py) | 0xFF000000;
    }

    private void releaseEyedropperSnapshot() {
        if (eyedropperSnapshot != null) {
            if (!eyedropperSnapshot.isRecycled()) {
                eyedropperSnapshot.recycle();
            }
            eyedropperSnapshot = null;
        }
    }

    private void drawSelectionBoxAndHandles(Canvas canvas, Rect2D bounds) {
        double minX = lassoPreviewAnchorX + (bounds.minX - lassoPreviewAnchorX) * lassoPreviewScale + lassoPreviewTx;
        double maxX = lassoPreviewAnchorX + (bounds.maxX - lassoPreviewAnchorX) * lassoPreviewScale + lassoPreviewTx;
        double minY = lassoPreviewAnchorY + (bounds.minY - lassoPreviewAnchorY) * lassoPreviewScale + lassoPreviewTy;
        double maxY = lassoPreviewAnchorY + (bounds.maxY - lassoPreviewAnchorY) * lassoPreviewScale + lassoPreviewTy;

        float l = camera.worldToScreenX(Math.min(minX, maxX));
        float r = camera.worldToScreenX(Math.max(minX, maxX));
        float t = camera.worldToScreenY(Math.min(minY, maxY));
        float b = camera.worldToScreenY(Math.max(minY, maxY));

        float rawW = r - l;
        float rawH = b - t;
        // En figuras pequeñas, despejar visualmente las 4 esquinas hacia afuera para no invadir el centro.
        float pad = (Math.min(rawW, rawH) < 56f * density) ? (11f * density) : (6f * density);
        selectionScreenRect.set(l - pad, t - pad, r + pad, b + pad);
        float pivX = camera.worldToScreenX(lassoPreviewAnchorX);
        float pivY = camera.worldToScreenY(lassoPreviewAnchorY);
        float rotDeg = (lassoInteraction == LASSO_ROTATING) ? (float) Math.toDegrees(lassoPreviewRotationRad) : 0f;

        float stemLen = 28f * density;
        boolean placeBelow = (selectionScreenRect.top - stemLen) < (safeTop + 58f * density);
        float localRotX = selectionScreenRect.centerX();
        float localRotY = placeBelow ? (selectionScreenRect.bottom + stemLen) : (selectionScreenRect.top - stemLen);
        float localStemY0 = placeBelow ? selectionScreenRect.bottom : selectionScreenRect.top;

        // Guardar coordenadas reales en pantalla de los 4 handles de esquina (NW, NE, SE, SW).
        cornerHandleScreenX[0] = selectionScreenRect.left;
        cornerHandleScreenY[0] = selectionScreenRect.top;
        cornerHandleScreenX[1] = selectionScreenRect.right;
        cornerHandleScreenY[1] = selectionScreenRect.top;
        cornerHandleScreenX[2] = selectionScreenRect.right;
        cornerHandleScreenY[2] = selectionScreenRect.bottom;
        cornerHandleScreenX[3] = selectionScreenRect.left;
        cornerHandleScreenY[3] = selectionScreenRect.bottom;

        // Actualizar posición real en pantalla del handle de rotación (para hit-test en ACTION_DOWN).
        if (Math.abs(rotDeg) < 0.01f) {
            rotateHandleScreenX = localRotX;
            rotateHandleScreenY = localRotY;
        } else {
            double rad = lassoPreviewRotationRad;
            double dx = localRotX - pivX;
            double dy = localRotY - pivY;
            rotateHandleScreenX = (float) (pivX + dx * Math.cos(rad) - dy * Math.sin(rad));
            rotateHandleScreenY = (float) (pivY + dx * Math.sin(rad) + dy * Math.cos(rad));
        }

        canvas.save();
        if (Math.abs(rotDeg) > 0.01f) {
            canvas.rotate(rotDeg, pivX, pivY);
        }
        canvas.drawRect(selectionScreenRect, lassoBoxPaint);

        float hr = 7.5f * density;
        float[] cx = { selectionScreenRect.left, selectionScreenRect.right, selectionScreenRect.right, selectionScreenRect.left };
        float[] cy = { selectionScreenRect.top, selectionScreenRect.top, selectionScreenRect.bottom, selectionScreenRect.bottom };
        for (int i = 0; i < 4; i++) {
            canvas.drawCircle(cx[i], cy[i], hr, lassoHandleFillPaint);
            canvas.drawCircle(cx[i], cy[i], hr, eraserPrecisionCursorPaint);
        }

        // Tallo + handle circular de rotación (girar selección).
        canvas.drawLine(localRotX, localStemY0, localRotX, localRotY, eraserPrecisionCursorPaint);
        float rotR = 11.0f * density;
        canvas.drawCircle(localRotX, localRotY, rotR, lassoHandleFillPaint);
        canvas.drawCircle(localRotX, localRotY, rotR, eraserPrecisionCursorPaint);
        float arcR = 5.2f * density;
        rotateArcScratch.set(localRotX - arcR, localRotY - arcR, localRotX + arcR, localRotY + arcR);
        canvas.drawArc(rotateArcScratch, -40f, 275f, false, rotateHandleIconPaint);
        canvas.restore();

        // Píldora de ángulo exacto en grados mientras el usuario gira la selección.
        if (lassoInteraction == LASSO_ROTATING) {
            int degNorm = Math.round(rotDeg) % 360;
            if (degNorm > 180) degNorm -= 360;
            if (degNorm < -180) degNorm += 360;
            String degText = degNorm + "°";
            float bx = Math.max(44f * density, Math.min(getWidth() - 44f * density, rotateHandleScreenX));
            float by = Math.max(safeTop + 62f * density, rotateHandleScreenY - 26f * density);
            float bw = 24f * density;
            float bh = 12f * density;
            rotateArcScratch.set(bx - bw, by - bh, bx + bw, by + bh);
            canvas.drawRoundRect(rotateArcScratch, bh, bh, rotateBadgeBgPaint);
            canvas.drawRoundRect(rotateArcScratch, bh, bh, eraserPrecisionCursorPaint);
            canvas.drawText(degText, bx, by + 4f * density, rotateBadgeTextPaint);
        }
    }

    private void applyEraseSegment(
            double ax, double ay, double bx, double by,
            float screenX, float screenY, float pressure, long timeMs) {
        if (page == null) return;
        double distDp = Math.hypot(screenX - lastEraseScreenX, screenY - lastEraseScreenY) / Math.max(0.5f, density);
        long dtMs = Math.max(1L, timeMs - lastEraseTimeMs);
        eraserDynamics.update(distDp, dtMs, pressure);

        double worldR = eraserDynamics.computeWorldRadiusPt(eraserRadiusPt, camera.getZoom());
        boolean hitStroke;
        if (erasingPrecisionNow) {
            hitStroke = eraseSession.erasePrecisionAlongSegment(page, ax, ay, bx, by, worldR);
        } else {
            hitStroke = eraseSession.eraseWholeAlongSegment(page, ax, ay, bx, by, worldR);
        }

        // Si el borrador pasa sobre una región de relleno vectorial Z2, eliminarla atómicamente.
        if (!hitStroke && page.fillCount() > 0) {
            for (int i = page.fillCount() - 1; i >= 0; i--) {
                FillRegion f = page.getFillAt(i);
                if (f.worldBounds.contains(bx, by)
                        && PolygonGeometry.pointInRelativePolygon(bx, by, f.originX, f.originY, f.dx, f.dy, f.vertexCount())) {
                    pendingErasedFills.add(new CommandHistory.IndexedFill(i, f));
                    page.removeFillAtRaw(i);
                    break;
                }
            }
        }

        lastEraseWorldX = bx;
        lastEraseWorldY = by;
        lastEraseScreenX = screenX;
        lastEraseScreenY = screenY;
        lastEraseTimeMs = timeMs;
    }

    private void scheduleDrawPauseTimers(float sx, float sy) {
        cancelShapeAndFillTimers();
        if (smartShapesEnabled && !shapeSnappedThisStroke) {
            uiHandler.postDelayed(shapeHoldRunnable, SHAPE_HOLD_MS);
        }
        uiHandler.postDelayed(drawFillWarnRunnable, FILL_WARN_MS);
    }

    private void cancelShapeAndFillTimers() {
        uiHandler.removeCallbacks(shapeHoldRunnable);
        cancelFillOnlyTimers();
    }

    private void cancelFillOnlyTimers() {
        uiHandler.removeCallbacks(drawFillWarnRunnable);
        uiHandler.removeCallbacks(drawFillCommitRunnable);
        if (fillRingVisible && !fillRingForStationary) {
            fillRingVisible = false;
            invalidate();
        }
    }

    /**
     * Evalúa en coordenadas de pantalla si (sx, sy) tocó una de las 4 esquinas de escala.
     * Acota el radio de esquina cuando la figura es pequeña y prioriza mover si se tocó el centro.
     */
    private int hitTestCornerHandleScreen(float sx, float sy) {
        if (activeSelection == null || activeSelection.isEmpty()) return SelectionTransform.HANDLE_NONE;
        float boxW = Math.max(1f, selectionScreenRect.width());
        float boxH = Math.max(1f, selectionScreenRect.height());
        float hitR = Math.min(18f * density, Math.max(10f * density, Math.min(boxW, boxH) * 0.28f));

        int bestIdx = SelectionTransform.HANDLE_NONE;
        float bestDist = Float.POSITIVE_INFINITY;
        for (int i = 0; i < 4; i++) {
            float d = (float) Math.hypot(sx - cornerHandleScreenX[i], sy - cornerHandleScreenY[i]);
            if (d <= hitR && d < bestDist) {
                bestDist = d;
                bestIdx = i;
            }
        }
        if (bestIdx != SelectionTransform.HANDLE_NONE && selectionScreenRect.contains(sx, sy)) {
            float centerDist = (float) Math.hypot(sx - selectionScreenRect.centerX(), sy - selectionScreenRect.centerY());
            // Si el toque está más cerca del centro que de la esquina, priorizar siempre MOVER.
            if (centerDist < bestDist * 0.85f) {
                return SelectionTransform.HANDLE_NONE;
            }
        }
        return bestIdx;
    }

    /**
     * Registra un punto del lápiz en pantalla (incluyendo historial 240 Hz) y devuelve true
     * si el movimiento corresponde a escritura/trazo real (por ejemplo una letra pequeña rápida),
     * cancelando Pen-Hold SAO antes de que borre la letra.
     */
    private boolean recordPenHoldSampleAndCheckBreak(float sx, float sy) {
        if (sx < penHoldMinX) penHoldMinX = sx;
        if (sx > penHoldMaxX) penHoldMaxX = sx;
        if (sy < penHoldMinY) penHoldMinY = sy;
        if (sy > penHoldMaxY) penHoldMaxY = sy;

        float invD = 1f / Math.max(0.5f, density);
        float stepDp = (float) Math.hypot(sx - penHoldFilteredX, sy - penHoldFilteredY) * invD;
        // Ignorar micro-jitter < 1.4 dp al apoyar la punta quieta, pero acumular cualquier trazo real.
        if (stepDp >= 1.4f) {
            penHoldFilteredPathDp += stepDp;
            penHoldFilteredX = sx;
            penHoldFilteredY = sy;
        }
        float netDistDp = (float) Math.hypot(sx - penHoldX, sy - penHoldY) * invD;
        float spanDp = Math.max(penHoldMaxX - penHoldMinX, penHoldMaxY - penHoldMinY) * invD;

        if (activeTool.isWritingTool()) {
            return netDistDp > 6.5f || spanDp > 5.5f || penHoldFilteredPathDp > 9.0f;
        }
        return netDistDp > 9.5f || penHoldFilteredPathDp > 15.0f;
    }

    private void removeImmediateBounceStrokeIfPresent() {
        if (page == null || lastCommittedStrokeId == null || lastCommittedStrokeBounds == null) return;
        long gapMs = penHoldDownMs - lastCommittedStrokeMs;
        if (gapMs < 0L || gapMs > BOUNCE_CLEANUP_WINDOW_MS) return;
        int n = page.strokeCount();
        if (n == 0) return;
        Stroke top = page.getStrokeAt(n - 1);
        if (!top.id.equals(lastCommittedStrokeId)) return;

        // Solo limpiar puntitos accidentales diminutos de rebote (<= 4 muestras y <= 3.5 dp en pantalla);
        // nunca borrar letras reales pequeñas que el usuario acaba de escribir antes de pensar.
        if (top.pointCount() > 4) return;
        double maxSpanWorld = Math.max(lastCommittedStrokeBounds.width(), lastCommittedStrokeBounds.height());
        double screenSpanDp = (maxSpanWorld * camera.getPxPerPt()) / Math.max(0.5f, density);
        double holdWx = camera.screenToWorldX(penHoldX);
        double holdWy = camera.screenToWorldY(penHoldY);
        double distWorld = Math.hypot(
                lastCommittedStrokeBounds.centerX() - holdWx,
                lastCommittedStrokeBounds.centerY() - holdWy);
        double maxProximity = Math.max(12.0, (14.0 * density) / Math.max(0.1, camera.getPxPerPt()));

        if (maxSpanWorld <= 4.5 && screenSpanDp <= 3.5 && distWorld <= maxProximity) {
            page.history.undo(page);
            lastCommittedStrokeId = null;
            lastCommittedStrokeBounds = null;
            notifyHud();
        }
    }

    private void cancelPenHoldTimers() {
        boolean redraw = penHoldBuzzed || (fillRingVisible && fillRingForStationary);
        penHoldArmed = false;
        penHoldBuzzed = false;
        if (fillRingForStationary) {
            fillRingVisible = false;
            fillRingForStationary = false;
        }
        uiHandler.removeCallbacks(penHoldBuzzRunnable);
        uiHandler.removeCallbacks(penHoldOpenRunnable);
        uiHandler.removeCallbacks(stationaryFillWarnRunnable);
        uiHandler.removeCallbacks(stationaryFillCommitRunnable);
        if (redraw) {
            invalidate();
        }
    }

    private void abortProvisionalInk() {
        hasPredictedTip = false;
        if (erasingNow) {
            erasingNow = false;
            eraserDynamics.reset();
            eraseSession.cancelAndRevert(page);
            if (!pendingErasedFills.isEmpty() && page != null) {
                new CommandHistory.DeleteSelectionCommand(
                        Collections.emptyList(), pendingErasedFills, Collections.emptyList()).revert(page);
                pendingErasedFills.clear();
            }
        } else {
            liveBuffer.cancel();
        }
    }

    private int findStylusPointerIndex(MotionEvent event) {
        int actionIdx = event.getActionIndex();
        if (actionIdx >= 0 && actionIdx < event.getPointerCount() && isStylusTool(event.getToolType(actionIdx))) {
            return actionIdx;
        }
        int count = event.getPointerCount();
        for (int i = 0; i < count; i++) {
            if (isStylusTool(event.getToolType(i))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isStylusTool(int toolType) {
        return toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER;
    }

    private void syncCameraToPage() {
        if (page != null) {
            page.camX = camera.getCamX();
            page.camY = camera.getCamY();
            page.zoom = camera.getZoom();
            page.metaDirty = true;
            scheduleAutosave(false);
        }
    }

    private void scheduleAutosave(boolean countsAsCommand) {
        if (countsAsCommand) {
            commandsSinceSave++;
        }
        uiHandler.removeCallbacks(autosaveRunnable);
        if (commandsSinceSave >= AUTOSAVE_COMMAND_BATCH) {
            autosaveRunnable.run();
        } else {
            uiHandler.postDelayed(autosaveRunnable, AUTOSAVE_DEBOUNCE_MS);
        }
    }

    private void syncSaoOverlay() {
        Enums.ThemeId theme = (page != null) ? page.theme : Enums.ThemeId.CHARCOAL_DARK;
        float writeW = getWritingWidthForTool(lastWritingTool);
        saoOverlay.syncState(activeTool, lastWritingTool, theme, getActiveColor(), writeW,
                eraserRadiusPt, highlighterOpacity, precisionEraserMode, profile.getRecentColors());
    }

    private void notifyHud() {
        if (canvasListener != null) {
            canvasListener.onHudStateChanged();
        }
    }

    private void notifyMessage(int resId) {
        if (canvasListener != null) {
            canvasListener.onFeedbackMessage(resId);
        }
    }

    private static GestureArbiter.ActionKind mapAction(int actionMasked) {
        switch (actionMasked) {
            case MotionEvent.ACTION_DOWN: return GestureArbiter.ActionKind.DOWN;
            case MotionEvent.ACTION_POINTER_DOWN: return GestureArbiter.ActionKind.POINTER_DOWN;
            case MotionEvent.ACTION_MOVE: return GestureArbiter.ActionKind.MOVE;
            case MotionEvent.ACTION_POINTER_UP: return GestureArbiter.ActionKind.POINTER_UP;
            case MotionEvent.ACTION_UP: return GestureArbiter.ActionKind.UP;
            case MotionEvent.ACTION_CANCEL: return GestureArbiter.ActionKind.CANCEL;
            default: return null;
        }
    }

    private static GestureArbiter.PointerKind mapToolType(int toolType) {
        if (toolType == MotionEvent.TOOL_TYPE_ERASER) return GestureArbiter.PointerKind.ERASER_TIP;
        if (toolType == MotionEvent.TOOL_TYPE_STYLUS) return GestureArbiter.PointerKind.STYLUS;
        return GestureArbiter.PointerKind.FINGER;
    }

    /** Envoltorio perezoso de MotionPredictor (API 34+) seguro al cargar la clase en API 31–33. */
    private static final class Api34Predictor {
        private final MotionPredictor delegate;

        Api34Predictor(Context context) {
            this.delegate = new MotionPredictor(context);
        }

        void record(MotionEvent event) {
            delegate.record(event);
        }

        boolean isAvailable(int deviceId, int source) {
            return delegate.isPredictionAvailable(deviceId, source);
        }

        MotionEvent predictAhead(MotionEvent event, long leadNanos) {
            return delegate.predict(event.getEventTimeNanos() + leadNanos);
        }
    }
}
