package mx.lienzo.core;

import mx.lienzo.core.engine.CommandHistory;
import mx.lienzo.core.engine.GestureArbiter;
import mx.lienzo.core.engine.PrecisionEraseSession;
import mx.lienzo.core.engine.SaoArcController;
import mx.lienzo.core.engine.SelectionClipboard;
import mx.lienzo.core.engine.SelectionTransform;
import mx.lienzo.core.engine.WorldCamera;
import mx.lienzo.core.geometry.ContourFillDetector;
import mx.lienzo.core.geometry.EraserDynamics;
import mx.lienzo.core.geometry.LassoSelector;
import mx.lienzo.core.geometry.LiveStrokeBuffer;
import mx.lienzo.core.geometry.SmartShapeRecognizer;
import mx.lienzo.core.geometry.StrokeHitTest;
import mx.lienzo.core.geometry.StrokeMesher;
import mx.lienzo.core.geometry.StrokeSplitter;
import mx.lienzo.core.model.ColorToken;
import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.FillRegion;
import mx.lienzo.core.model.NotebookMeta;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;
import mx.lienzo.core.model.TextBox;
import mx.lienzo.core.storage.LienzoBinaryCodec;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;

/**
 * Suite de pruebas unitarias pura en JVM de escritorio (cero dependencias externas).
 * Se ejecuta obligatoriamente en la Etapa 1 de build-apk.ps1 antes de empaquetar el APK.
 */
public final class CoreTestRunner {

    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        testColorTokenThemesAndPrint();
        testStrokeMesherRibbonAndSingleDot();
        testStrokeHitTestPolylineAndSingleDot();
        testWorldCameraPrecisionAndBounds();
        testWorldCameraExactExportScale();
        testCommandHistoryAtomicBatchAndLimit();
        testGestureArbiterPalmFingerLockAndSao();
        testBinaryCodecRoundTripCrcAndForwardCompat();
        testSaoArcControllerDragAndAntiWrap();
        testEraserDynamicsDeadzoneAndFastFirmBoost();
        testPrecisionEraserSplitterAndMultiCutAtomicUndo();
        testSmartShapeRecognizerAllFiveShapes();
        testContourFillSingleMultiAndBackgroundFallback();
        testLassoSelectionAffineTransformAndAtomicUndo();
        testDuplicateSelectionWithAtomicUndo();
        testCopySelectionAcrossPagesAndReopen();
        testBinaryCodecV11PayloadFillsTextBoxAndUnknownPreservation();
        testNotebookMetaCoverModesAndDefaults();
        testThickStrokeRoundJoinsAndStraightLineCollinearity();
        testOvershotSquareSmartShapeAndTemplateSpacing();
        testColorDropSealedSmartShapesOvershootAndOpenShapeRejection();
        testOpenPolylineSmartShapesAndLassoRotation();

        System.out.println("CoreTestRunner OK: " + passed + " pruebas aprobadas sin fallos.");
    }

    private static void testColorTokenThemesAndPrint() {
        ColorToken primary = ColorToken.adaptivePrimary();
        assertEq(ColorToken.INK_LIGHT_CHALK, primary.resolveArgb(Enums.ThemeId.CHARCOAL_DARK, false), "Tinta clara en tema oscuro");
        assertEq(ColorToken.INK_DARK_GRAPHITE, primary.resolveArgb(Enums.ThemeId.WARM_PAPER, false), "Tinta oscura en papel cálido");
        assertEq(ColorToken.INK_DARK_GRAPHITE, primary.resolveArgb(Enums.ThemeId.CHARCOAL_DARK, true), "Impresión clara fuerza tinta oscura");

        ColorToken whiteLiteral = ColorToken.literal(0xFFFAFAFA);
        assertEq(ColorToken.INK_DARK_GRAPHITE, whiteLiteral.resolveArgb(Enums.ThemeId.CHARCOAL_DARK, true), "Blanco literal oscurecido al imprimir");
        ColorToken terracotta = ColorToken.literal(ColorToken.ACCENT_TERRACOTTA);
        assertEq(ColorToken.ACCENT_TERRACOTTA, terracotta.resolveArgb(Enums.ThemeId.CHARCOAL_DARK, true), "Color acento preservado al imprimir");
        passed++;
    }

    private static void testStrokeMesherRibbonAndSingleDot() {
        StrokeMesher mesher = new StrokeMesher();
        StrokeMesher.RibbonMesh mesh = new StrokeMesher.RibbonMesh();

        // 1. Trazo de punto único.
        LiveStrokeBuffer buf = new LiveStrokeBuffer();
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f, 10.0, 20.0, 0.7f, 100L);
        Stroke dotStroke = buf.sealToStroke();
        mesher.buildMesh(dotStroke, mesh);
        assertTrue(mesh.isSingleDot, "Un punto único debe generar modo isSingleDot");
        assertTrue(mesh.dotRadius > 0.3f && Float.isFinite(mesh.dotRadius), "Radio finito en punto único");

        // 2. Trazo con quiebre agudo estilo Kanji (ore/hane) y variaciones de presión.
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.2f, 1.0f, 100.0, 100.0, 0.2f, 1000L);
        for (int i = 1; i <= 10; i++) {
            buf.appendSample(100.0 + i * 4.0, 100.0, 0.2f + 0.08f * i, 1000L + i * 7L);
        }
        // Giro de ~150 grados hacia abajo-izquierda.
        for (int i = 1; i <= 10; i++) {
            buf.appendSample(140.0 - i * 1.5, 100.0 + i * 4.0, 1.0f - 0.07f * i, 1070L + i * 7L);
        }
        Stroke kanjiStroke = buf.sealToStroke();
        mesher.buildMesh(kanjiStroke, mesh);
        assertTrue(!mesh.isSingleDot, "Trazo largo genera cinta poligonal");
        assertTrue(mesh.count >= 20, "Cinta debe contener suficientes vértices de envolvente y tapas");
        for (int i = 0; i < mesh.count; i++) {
            assertTrue(Float.isFinite(mesh.x[i]) && Float.isFinite(mesh.y[i]), "Todos los vértices deben ser finitos");
        }

        // 3. Verificar curva de presión M1b moderada (contraste claro sin exagerar y p=0.0 fino sin gota).
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 4.0f, 1.0f, 0.0, 0.0, 0.0f, 100L);
        Stroke zeroDot = buf.sealToStroke();
        mesher.buildMesh(zeroDot, mesh);
        float zeroR = mesh.dotRadius;

        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 4.0f, 1.0f, 0.0, 0.0, 0.25f, 100L);
        Stroke lightDot = buf.sealToStroke();
        mesher.buildMesh(lightDot, mesh);
        float lightR = mesh.dotRadius;

        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 4.0f, 1.0f, 0.0, 0.0, 0.95f, 100L);
        Stroke firmDot = buf.sealToStroke();
        mesher.buildMesh(firmDot, mesh);
        float firmR = mesh.dotRadius;
        assertTrue(zeroR < lightR, "p=0.0 del lápiz debe ser más fino que p=0.25 (sin gota falsa)");
        assertTrue(firmR >= lightR * 1.9f && firmR <= 4.0f * 0.5f * 1.48f,
                "Curva de presión M1b controlada y acotada: lightR=" + lightR + " firmR=" + firmR);
        passed++;
    }

    private static void testStrokeHitTestPolylineAndSingleDot() {
        double r = StrokeHitTest.computeWorldRadius(12.0, 1.0);
        assertTrue(r >= 2.0 && r <= 48.0, "Radio de borrador acotado");
        assertEq(48.0, StrokeHitTest.computeWorldRadius(12.0, 0.1), 1e-6, "Tope superior de radio en zoom alejado");
        assertEq(2.0, StrokeHitTest.computeWorldRadius(12.0, 10.0), 1e-6, "Tope inferior de radio en zoom cercano");

        Stroke line = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1.0f,
                0.0, 0.0, new float[] { 0f, 100f }, new float[] { 0f, 0f }, new float[] { 0.5f, 0.5f }, new int[] { 0, 10 }, 1L);
        assertTrue(StrokeHitTest.intersectsStroke(line, 50, -10, 50, 10, 4.0), "Cruce perpendicular debe borrar");
        assertTrue(!StrokeHitTest.intersectsStroke(line, 50, 30, 80, 30, 4.0), "Segmento lejano no debe borrar");

        Stroke dot = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f,
                25.0, 25.0, new float[] { 0f }, new float[] { 0f }, new float[] { 0.8f }, new int[] { 0 }, 1L);
        assertTrue(StrokeHitTest.intersectsStroke(dot, 20, 25, 30, 25, 3.0), "Borrador debe tocar trazo de 1 punto");
        passed++;
    }

    private static void testWorldCameraPrecisionAndBounds() {
        WorldCamera cam = new WorldCamera();
        cam.setDisplayDensityDpi(340f);
        cam.setState(400_000.0, -400_000.0, 2.5);
        double wx = cam.screenToWorldX(320.0);
        double wy = cam.screenToWorldY(180.0);
        assertEq(320.0, cam.worldToScreenX(wx), 0.02, "Ida y vuelta X precisa lejos del origen");
        assertEq(180.0, cam.worldToScreenY(wy), 0.02, "Ida y vuelta Y precisa lejos del origen");

        // Clamping duro de zoom y mundo.
        cam.setState(999_999.0, -999_999.0, 50.0);
        assertEq(WorldCamera.MAX_WORLD_COORD, cam.getCamX(), 1e-6, "Clamping +500k pt");
        assertEq(-WorldCamera.MAX_WORLD_COORD, cam.getCamY(), 1e-6, "Clamping -500k pt");
        assertEq(WorldCamera.MAX_ZOOM, cam.getZoom(), 1e-6, "Clamping zoom máximo");

        cam.zoomAroundScreenPoint(0.001, 500.0, 500.0);
        assertEq(WorldCamera.MIN_ZOOM, cam.getZoom(), 1e-6, "Clamping zoom mínimo");

        // Fit bounds.
        cam.fitBounds(new Rect2D(100, 100, 300, 200), 1600, 1000, 20);
        assertTrue(cam.getZoom() >= WorldCamera.MIN_ZOOM && cam.getZoom() <= WorldCamera.MAX_ZOOM, "fitBounds válido");
        passed++;
    }

    private static void testCommandHistoryAtomicBatchAndLimit() {
        PageModel page = new PageModel(UUID.randomUUID());
        Stroke s0 = makeSampleStroke(0);
        Stroke s1 = makeSampleStroke(10);
        Stroke s2 = makeSampleStroke(20);
        page.history.execute(page, new CommandHistory.AddStrokeCommand(s0));
        page.history.execute(page, new CommandHistory.AddStrokeCommand(s1));
        page.history.execute(page, new CommandHistory.AddStrokeCommand(s2));
        assertEq(3, page.strokeCount(), "Tres trazos añadidos");

        // Borrado en lote atómico de s0 y s2 preservando índices Z originales.
        List<CommandHistory.IndexedStroke> batch = List.of(
                new CommandHistory.IndexedStroke(0, s0),
                new CommandHistory.IndexedStroke(2, s2));
        page.history.execute(page, new CommandHistory.RemoveStrokesBatchCommand(batch));
        assertEq(1, page.strokeCount(), "Solo queda s1 tras lote de borrado");
        assertTrue(page.getStrokeAt(0) == s1, "s1 permanece intacto");

        assertTrue(page.history.undo(page), "Undo restaura lote completo");
        assertEq(3, page.strokeCount(), "Los 3 trazos restaurados");
        assertTrue(page.getStrokeAt(0) == s0 && page.getStrokeAt(1) == s1 && page.getStrokeAt(2) == s2,
                "Orden Z original restaurado exactamente");

        // Verificar tope estricto de 120 comandos.
        for (int i = 0; i < 150; i++) {
            page.history.execute(page, new CommandHistory.AddStrokeCommand(makeSampleStroke(i)));
        }
        assertEq(CommandHistory.MAX_STEPS, page.history.undoCount(), "Historial acotado a MAX_STEPS");
        passed++;
    }

    private static void testGestureArbiterPalmFingerLockAndSao() {
        List<String> events = new ArrayList<>();
        GestureArbiter arbiter = new GestureArbiter(new GestureArbiter.Listener() {
            @Override public boolean isPointInsideSao(float x, float y) { return Math.hypot(x - 500, y - 500) < 120; }
            @Override public void onOpenSao(float cx, float cy) { events.add("OPEN_SAO"); }
            @Override public void onCloseSao() { events.add("CLOSE_SAO"); }
            @Override public void onStrokeBegin(float x, float y, float p, long t, boolean eraser) { events.add(eraser ? "ERASE_BEGIN" : "STROKE_BEGIN"); }
            @Override public void onStrokeMove(float x, float y, float p, long t) {}
            @Override public void onStrokeEnd() { events.add("STROKE_END"); }
            @Override public void onStrokeCancel() { events.add("STROKE_CANCEL"); }
            @Override public void onPanZoomBegin() { events.add("PAN_BEGIN"); }
            @Override public void onPanZoomDelta(float dx, float dy, float sc, float fx, float fy) { events.add("PAN_DELTA"); }
            @Override public void onPanZoomRollback() { events.add("PAN_ROLLBACK"); }
            @Override public void onPalmRejected(String reason) { events.add("PALM:" + reason); }
        });
        arbiter.setDensity(2.0f);
        arbiter.setFingerLockEnabled(true);
        arbiter.setTwoFingerSaoEnabled(true);

        // 1. Finger-Lock bloquea dibujo con 1 dedo.
        GestureArbiter.PointerData f1 = new GestureArbiter.PointerData(1, 200, 200, 0.5f, 8f, GestureArbiter.PointerKind.FINGER);
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.DOWN, 1, 100, false, new GestureArbiter.PointerData[] { f1 }));
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.UP, 1, 140, false, new GestureArbiter.PointerData[] { f1 }));
        assertTrue(!events.contains("STROKE_BEGIN"), "Finger-Lock debe impedir trazo con 1 dedo");

        // 2. Toque rápido de 2 dedos abre SAO (<= 220 ms, < 14 dp).
        GestureArbiter.PointerData f2 = new GestureArbiter.PointerData(2, 520, 500, 0.5f, 8f, GestureArbiter.PointerKind.FINGER);
        GestureArbiter.PointerData f1b = new GestureArbiter.PointerData(1, 480, 500, 0.5f, 8f, GestureArbiter.PointerKind.FINGER);
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.DOWN, 1, 500, false, new GestureArbiter.PointerData[] { f1b }));
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.POINTER_DOWN, 2, 520, false, new GestureArbiter.PointerData[] { f1b, f2 }));
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.POINTER_UP, 2, 620, false, new GestureArbiter.PointerData[] { f1b, f2 }));
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.UP, 1, 635, false, new GestureArbiter.PointerData[] { f1b }));
        assertTrue(events.contains("OPEN_SAO"), "Toque rápido de 2 dedos abre el menú SAO");
        assertTrue(arbiter.getState() == GestureArbiter.State.SAO_OPEN, "Estado debe quedar en SAO_OPEN");

        // 3. Descarte productivo: lápiz fuera del anillo cierra SAO e inicia trazo en el mismo toque.
        GestureArbiter.PointerData pen = new GestureArbiter.PointerData(9, 100, 100, 0.6f, 2f, GestureArbiter.PointerKind.STYLUS);
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.DOWN, 9, 700, false, new GestureArbiter.PointerData[] { pen }));
        assertTrue(events.contains("CLOSE_SAO") && events.contains("STROKE_BEGIN"), "Descarte productivo cierra SAO y traza");
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.UP, 9, 750, false, new GestureArbiter.PointerData[] { pen }));

        // 4. Palma con FLAG_CANCELED no abre SAO.
        events.clear();
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.DOWN, 1, 2000, false, new GestureArbiter.PointerData[] { f1b }));
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.POINTER_DOWN, 2, 2010, false, new GestureArbiter.PointerData[] { f1b, f2 }));
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.POINTER_UP, 2, 2050, true, new GestureArbiter.PointerData[] { f1b, f2 }));
        assertTrue(!events.contains("OPEN_SAO"), "FLAG_CANCELED jamás debe disparar SAO");

        // 5. M3b: palma apoyándose durante STYLUS_DRAWING NO reinicia onStrokeBegin; cancelAndOpenSao emite STROKE_CANCEL.
        events.clear();
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.DOWN, 9, 3000, false, new GestureArbiter.PointerData[] { pen }));
        assertEq(1, countEvent(events, "STROKE_BEGIN"), "Un solo inicio de trazo");
        arbiter.onInput(new GestureArbiter.InputSample(GestureArbiter.ActionKind.POINTER_DOWN, 1, 3020, false, new GestureArbiter.PointerData[] { pen, f1 }));
        assertEq(1, countEvent(events, "STROKE_BEGIN"), "Palma apoyándose no debe reiniciar el trazo del lápiz");
        arbiter.cancelAndOpenSaoExternally(100, 100);
        assertTrue(events.contains("STROKE_CANCEL") && !events.contains("STROKE_END"),
                "cancelAndOpenSaoExternally debe cancelar sin sellar rayas");
        assertTrue(arbiter.getState() == GestureArbiter.State.SAO_OPEN, "SAO abierto tras cancelación limpia");
        passed++;
    }

    private static int countEvent(List<String> events, String name) {
        int c = 0;
        for (String e : events) {
            if (name.equals(e)) c++;
        }
        return c;
    }

    private static void testWorldCameraExactExportScale() {
        WorldCamera cam = new WorldCamera();
        cam.setExactExportScale(0.35);
        assertEq(0.35, cam.getPxPerPt(), 1e-6, "Escala de exportación < 1.0 debe respetarse sin caer a 320 DPI");
        cam.setState(100.0, 200.0, 1.0);
        assertEq(0.35, cam.getPxPerPt(), 1e-6, "setState conserva exact export scale");
        passed++;
    }

    private static void testSaoArcControllerDragAndAntiWrap() {
        SaoArcController ctrl = new SaoArcController();
        float cx = 500f, cy = 500f, d = 2.0f;
        float sliderR = SaoArcController.SLIDER_RING_DP * d;

        // Tocar centro del arco superior (-90°) captura WRITING_WIDTH con u = 0.5.
        SaoArcController.ArcId hitTop = ctrl.tryBeginDrag(cx, cy - sliderR, cx, cy, d);
        assertTrue(hitTop == SaoArcController.ArcId.WRITING_WIDTH, "Arco superior capturado");
        assertEq(0.5, ctrl.evaluateCapturedNormalized(cx, cy - sliderR, cx, cy, d), 0.02, "Centro superior = 0.5");

        // Anti-wraparound: arrastrar más allá del extremo izquierdo (-170°, lejos del radio) satura en 0.0 sin saltar a 1.0.
        double farLeftRad = Math.toRadians(-170.0);
        float uFarLeft = ctrl.evaluateCapturedNormalized(
                cx + (float) Math.cos(farLeftRad) * 450f,
                cy + (float) Math.sin(farLeftRad) * 450f, cx, cy, d);
        assertEq(0.0, uFarLeft, 0.01, "Extremo izquierdo satura en 0.0 sin wraparound");

        // Guardia de singularidad central.
        assertTrue(Float.isNaN(ctrl.evaluateCapturedNormalized(cx + 5f, cy + 5f, cx, cy, d)),
                "Zona muerta central devuelve NaN");
        ctrl.resetCapture();

        // Arco inferior (+145° izquierda = 0.0 -> +35° derecha = 1.0).
        double botLeftRad = Math.toRadians(145.0);
        double botRightRad = Math.toRadians(35.0);
        SaoArcController.ArcId hitBot = ctrl.tryBeginDrag(
                cx + (float) Math.cos(botLeftRad) * sliderR,
                cy + (float) Math.sin(botLeftRad) * sliderR, cx, cy, d);
        assertTrue(hitBot == SaoArcController.ArcId.ERASER_SIZE, "Arco inferior capturado");
        assertEq(0.0, ctrl.evaluateCapturedNormalized(
                cx + (float) Math.cos(botLeftRad) * sliderR,
                cy + (float) Math.sin(botLeftRad) * sliderR, cx, cy, d), 0.02, "Arco borrador izquierda = 0.0");
        assertEq(1.0, ctrl.evaluateCapturedNormalized(
                cx + (float) Math.cos(botRightRad) * sliderR,
                cy + (float) Math.sin(botRightRad) * sliderR, cx, cy, d), 0.02, "Arco borrador derecha = 1.0");

        // Ida y vuelta exacta de curva perceptual.
        float penW = SaoArcController.normalizedToWidthPt(Enums.ToolType.PEN, 0.42f);
        assertEq(0.42, SaoArcController.widthPtToNormalized(Enums.ToolType.PEN, penW), 0.01, "Round-trip curva Pluma");
        float erR = SaoArcController.normalizedToWidthPt(Enums.ToolType.PRECISION_ERASER, 0.73f);
        assertEq(0.73, SaoArcController.widthPtToNormalized(Enums.ToolType.PRECISION_ERASER, erR), 0.01, "Round-trip curva Borrador");
        passed++;
    }

    private static void testEraserDynamicsDeadzoneAndFastFirmBoost() {
        EraserDynamics dyn = new EraserDynamics();
        dyn.reset();
        // Borrado lento con presión firme: permanece quirúrgico en 1.0× (zona muerta de velocidad).
        dyn.update(0.0, 10L, 0.90);
        for (int i = 0; i < 20; i++) {
            dyn.update(2.0, 10L, 0.90); // 200 dp/s < 520 dp/s deadzone
        }
        assertEq(1.0, dyn.getCurrentMultiplier(), 0.02, "Borrado lento+firme mantiene radio base 1.0×");

        // Borrado muy rápido + suave: expansión moderada (< 1.65×).
        dyn.reset();
        dyn.update(0.0, 10L, 0.25);
        for (int i = 0; i < 30; i++) {
            dyn.update(22.0, 10L, 0.25); // 2200 dp/s con presión baja
        }
        assertTrue(dyn.getCurrentMultiplier() > 1.2 && dyn.getCurrentMultiplier() < 1.65,
                "Rápido+suave crece moderadamente: " + dyn.getCurrentMultiplier());

        // Borrado muy rápido + presión firme: crece hasta radio final grande (>= 3.0×).
        dyn.reset();
        dyn.update(0.0, 10L, 0.95);
        for (int i = 0; i < 40; i++) {
            dyn.update(24.0, 10L, 0.95); // 2400 dp/s + presión 0.95
        }
        assertTrue(dyn.getCurrentMultiplier() >= 3.0 && dyn.getCurrentMultiplier() <= 3.61,
                "Rápido+firme alcanza tamaño final grande: " + dyn.getCurrentMultiplier());
        assertTrue(dyn.computeWorldRadiusPt(20.0, 1.0) >= 60.0, "Radio de mundo supera viejo tope de 48 pt");
        passed++;
    }

    private static void testPrecisionEraserSplitterAndMultiCutAtomicUndo() {
        // 1. Perforación media de segmento horizontal (0,0)->(100,0) por cápsula perpendicular en x=50, R=10.
        Stroke hLine = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.0f, 1.0f,
                0.0, 0.0, new float[] { 0f, 100f }, new float[] { 0f, 0f },
                new float[] { 0.5f, 0.9f }, new int[] { 0, 40 }, 100L);
        StrokeSplitter.SplitOutcome split = StrokeSplitter.splitByCapsule(hLine, 50.0, -20.0, 50.0, 20.0, 10.0);
        assertTrue(split.modified && split.fragments.size() == 2, "Perforación media debe producir 2 fragmentos");
        Stroke left = split.fragments.get(0);
        Stroke right = split.fragments.get(1);
        assertEq(0.0, left.dx[0], 1e-4, "Fragmento izquierdo re-anclado en dx[0]=0");
        assertEq(0.0, right.dx[0], 1e-4, "Fragmento derecho re-anclado en dx[0]=0");
        assertTrue(left.originX + left.dx[left.pointCount() - 1] < 40.5, "Corte izquierdo antes de x=40.5");
        assertTrue(right.originX > 59.5, "Corte derecho después de x=59.5");
        assertTrue(!left.id.equals(hLine.id) && !right.id.equals(hLine.id), "Nuevos UUID para invalidar pathCache");

        // 2. Multi-recorte dentro de una misma sesión atómica (PrecisionEraseSession) + Undo/Redo exacto.
        PageModel page = new PageModel(UUID.randomUUID());
        Stroke s0 = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.0f, 1.0f,
                0.0, 0.0, new float[] { 0f, 100f }, new float[] { 0f, 0f },
                new float[] { 0.5f, 0.5f }, new int[] { 0, 20 }, 1L);
        Stroke s1 = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.0f, 1.0f,
                0.0, 40.0, new float[] { 0f, 120f }, new float[] { 0f, 0f },
                new float[] { 0.5f, 0.5f }, new int[] { 0, 20 }, 2L);
        Stroke s2 = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.0f, 1.0f,
                0.0, 80.0, new float[] { 0f, 100f }, new float[] { 0f, 0f },
                new float[] { 0.5f, 0.5f }, new int[] { 0, 20 }, 3L);
        page.addStrokeRaw(s0);
        page.addStrokeRaw(s1);
        page.addStrokeRaw(s2);

        PrecisionEraseSession session = new PrecisionEraseSession();
        session.begin(page);
        // Paso 1: cortar s1 en x=40 -> 2 fragmentos [f1, f2].
        assertTrue(session.erasePrecisionAlongSegment(page, 40, 25, 40, 55, 8.0), "Paso 1 corta s1");
        assertEq(4, page.strokeCount(), "Ahora hay [s0, f1, f2, s2]");
        // Paso 2: volver a cortar el fragmento f2 en x=85 -> [f2a, f2b].
        assertTrue(session.erasePrecisionAlongSegment(page, 85, 25, 85, 55, 8.0), "Paso 2 vuelve a cortar f2");
        assertEq(5, page.strokeCount(), "Ahora hay [s0, f1, f2a, f2b, s2]");
        // Paso 3: borrar entero el fragmento medio f2a.
        assertTrue(session.erasePrecisionAlongSegment(page, 50, 40, 75, 40, 12.0), "Paso 3 elimina fragmento f2a");
        assertEq(4, page.strokeCount(), "Quedan [s0, f1, f2b, s2]");
        // Paso 4: borrar entero s0 en el mismo gesto.
        assertTrue(session.erasePrecisionAlongSegment(page, -5, 0, 105, 0, 10.0), "Paso 4 elimina s0");
        assertEq(3, page.strokeCount(), "Quedan [f1, f2b, s2]");

        CommandHistory.ReplaceStrokesBatchCommand cmd = session.finishAndBuildCommand(page);
        assertTrue(cmd != null, "Comando atómico generado");
        page.history.pushApplied(cmd);

        Stroke post0 = page.getStrokeAt(0);
        Stroke post1 = page.getStrokeAt(1);
        assertTrue(page.getStrokeAt(2) == s2, "s2 intacto en el tope Z");

        // 1 Undo debe restaurar exactamente [s0, s1, s2] en orden Z idéntico.
        assertTrue(page.history.undo(page), "Undo atómico aplicado");
        assertEq(3, page.strokeCount(), "3 trazos originales restaurados");
        assertTrue(page.getStrokeAt(0) == s0 && page.getStrokeAt(1) == s1 && page.getStrokeAt(2) == s2,
                "Orden Z original restaurado bit-a-bit");

        // 1 Redo debe restaurar exactamente [post0, post1, s2].
        assertTrue(page.history.redo(page), "Redo atómico aplicado");
        assertEq(3, page.strokeCount(), "3 trazos post-corte restaurados");
        assertTrue(page.getStrokeAt(0) == post0 && page.getStrokeAt(1) == post1 && page.getStrokeAt(2) == s2,
                "Orden Z post-corte restaurado bit-a-bit");
        passed++;
    }

    private static void testSmartShapeRecognizerAllFiveShapes() {
        // 1. Línea casi horizontal (3°) -> snap a 0°.
        LiveStrokeBuffer buf = new LiveStrokeBuffer();
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1.0f, 0, 0, 0.55f, 0L);
        for (int i = 1; i <= 20; i++) {
            buf.appendSample(i * 6.0, i * 0.3, 0.55f, i * 10L);
        }
        SmartShapeRecognizer.Result lineRes = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(lineRes.kind == SmartShapeRecognizer.ShapeKind.LINE && lineRes.strokes.size() == 1,
                "Línea recta reconocida: " + lineRes.kind);
        Stroke lineOut = lineRes.strokes.get(0);
        assertTrue(Math.abs(lineOut.dy[lineOut.pointCount() - 1]) < 0.5f, "Snap horizontal <= 6° aplicado");

        // 2. Flecha de 1 trazo -> 2 trazos [asta, chevron].
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1.0f, 0, 0, 0.55f, 0L);
        for (int i = 1; i <= 16; i++) buf.appendSample(i * 6.0, 0.0, 0.55f, i * 10L);
        for (int i = 1; i <= 6; i++) buf.appendSample(96.0 - i * 3.5, -i * 2.2, 0.55f, 160L + i * 10L);
        SmartShapeRecognizer.Result arrowRes = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(arrowRes.kind == SmartShapeRecognizer.ShapeKind.ARROW && arrowRes.strokes.size() == 2,
                "Flecha reconocida en 2 trazos: " + arrowRes.kind);

        // 3. Círculo cerrado.
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1.0f, 50, 0, 0.55f, 0L);
        for (int i = 1; i <= 40; i++) {
            double a = 2.0 * Math.PI * i / 40.0;
            buf.appendSample(Math.cos(a) * 50.0, Math.sin(a) * 48.0, 0.55f, i * 10L);
        }
        SmartShapeRecognizer.Result circRes = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(circRes.kind == SmartShapeRecognizer.ShapeKind.ELLIPSE && circRes.isClosed,
                "Círculo/Elipse reconocido: " + circRes.kind);

        // 4. Rectángulo rotado 30°.
        double ang = Math.toRadians(30.0);
        double[] rx = { -50, 50, 50, -50, -50 };
        double[] ry = { -30, -30, 30, 30, -30 };
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1.0f,
                rx[0] * Math.cos(ang) - ry[0] * Math.sin(ang),
                rx[0] * Math.sin(ang) + ry[0] * Math.cos(ang), 0.55f, 0L);
        long t = 0;
        for (int e = 0; e < 4; e++) {
            for (int s = 1; s <= 8; s++) {
                double f = s / 8.0;
                double lx = rx[e] + f * (rx[e + 1] - rx[e]);
                double ly = ry[e] + f * (ry[e + 1] - ry[e]);
                t += 10;
                buf.appendSample(lx * Math.cos(ang) - ly * Math.sin(ang),
                        lx * Math.sin(ang) + ly * Math.cos(ang), 0.55f, t);
            }
        }
        SmartShapeRecognizer.Result rectRes = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(rectRes.kind == SmartShapeRecognizer.ShapeKind.RECTANGLE && rectRes.isClosed,
                "Rectángulo rotado reconocido: " + rectRes.kind);

        // 5. Triángulo cerrado.
        double[] tx = { 0, 100, 50, 0 };
        double[] ty = { 80, 82, 0, 80 };
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1.0f, tx[0], ty[0], 0.55f, 0L);
        t = 0;
        for (int e = 0; e < 3; e++) {
            for (int s = 1; s <= 10; s++) {
                double f = s / 10.0;
                t += 10;
                buf.appendSample(tx[e] + f * (tx[e + 1] - tx[e]), ty[e] + f * (ty[e + 1] - ty[e]), 0.55f, t);
            }
        }
        SmartShapeRecognizer.Result triRes = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(triRes.kind == SmartShapeRecognizer.ShapeKind.TRIANGLE && triRes.isClosed,
                "Triángulo reconocido: " + triRes.kind);

        // 6. Garabato / escritura en zigzag -> debe rechazarse (NONE).
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1.0f, 0, 0, 0.55f, 0L);
        for (int i = 1; i <= 24; i++) {
            buf.appendSample(i * 4.0, (i % 2 == 0) ? 20.0 : -20.0, 0.55f, i * 10L);
        }
        SmartShapeRecognizer.Result scribbleRes = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(!scribbleRes.recognized(), "Escritura libre/zigzag no debe encajar como figura");
        passed++;
    }

    private static void testContourFillSingleMultiAndBackgroundFallback() {
        // 1. Círculo único con brecha pequeña -> relleno vectorial cerrado.
        LiveStrokeBuffer buf = new LiveStrokeBuffer();
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1.0f, 50, 0, 0.55f, 0L);
        for (int i = 1; i <= 38; i++) { // deja ~10 pt de brecha
            double a = 2.0 * Math.PI * i / 40.0;
            buf.appendSample(Math.cos(a) * 50.0, Math.sin(a) * 50.0, 0.55f, i * 10L);
        }
        Stroke circle = buf.sealToStroke();
        FillRegion fromSingle = ContourFillDetector.buildFillFromClosedStroke(circle, ColorToken.literal(ColorToken.ACCENT_AMBER), 0.30f);
        assertTrue(fromSingle != null && fromSingle.vertexCount() >= 8, "Círculo con brecha 10pt detectado");

        // 2. Cuadrado formado por 4 trazos independientes con brechas de 3 pt.
        Stroke top = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1f,
                0, 0, new float[] { 0f, 100f }, new float[] { 0f, 0f }, new float[] { 0.5f, 0.5f }, new int[] { 0, 10 }, 1L);
        Stroke right = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1f,
                101, 2, new float[] { 0f, 0f }, new float[] { 0f, 96f }, new float[] { 0.5f, 0.5f }, new int[] { 0, 10 }, 2L);
        Stroke bottom = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1f,
                100, 100, new float[] { 0f, -100f }, new float[] { 0f, 0f }, new float[] { 0.5f, 0.5f }, new int[] { 0, 10 }, 3L);
        Stroke left = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.5f, 1f,
                -1, 98, new float[] { 0f, 0f }, new float[] { 0f, -96f }, new float[] { 0.5f, 0.5f }, new int[] { 0, 10 }, 4L);

        List<Stroke> fourSides = List.of(top, right, bottom, left);
        ContourFillDetector.Result insideRes = ContourFillDetector.detectAtPoint(
                fourSides, 50.0, 50.0, 400.0, ColorToken.literal(ColorToken.ACCENT_MOSS), 0.30f);
        assertTrue(insideRes.kind == ContourFillDetector.Kind.CLOSED_POLYGON && insideRes.fillRegion != null,
                "Cara cerrada multi-trazo detectada en el centro del cuadrado");

        ContourFillDetector.Result outsideRes = ContourFillDetector.detectAtPoint(
                fourSides, 250.0, 250.0, 400.0, ColorToken.literal(ColorToken.ACCENT_MOSS), 0.30f);
        assertTrue(outsideRes.kind == ContourFillDetector.Kind.BACKGROUND_TINT,
                "Sonda fuera del cuadrado devuelve BACKGROUND_TINT");
        passed++;
    }

    private static void testLassoSelectionAffineTransformAndAtomicUndo() {
        PageModel page = new PageModel(UUID.randomUUID());
        Stroke insideStroke = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f,
                50, 50, new float[] { 0f, 30f }, new float[] { 0f, 20f }, new float[] { 0.5f, 0.5f }, new int[] { 0, 10 }, 1L);
        Stroke outsideStroke = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f,
                500, 500, new float[] { 0f, 30f }, new float[] { 0f, 20f }, new float[] { 0.5f, 0.5f }, new int[] { 0, 10 }, 2L);
        FillRegion insideFill = new FillRegion(UUID.randomUUID(), ColorToken.literal(ColorToken.ACCENT_AMBER), 0.3f, 3L,
                40, 40, new float[] { 0f, 40f, 40f, 0f }, new float[] { 0f, 0f, 40f, 40f });
        TextBox insideText = new TextBox(UUID.randomUUID(), 45, 45, 100f, 30f, 16f,
                ColorToken.adaptivePrimary(), 1.0f, TextBox.FLAG_FROM_VOICE, "Hola 漢字", 4L);

        page.addStrokeRaw(insideStroke);
        page.addStrokeRaw(outsideStroke);
        page.addFillRaw(insideFill);
        page.addTextBoxRaw(insideText);

        // Lazo rodeando [0..200, 0..200].
        double[] lx = { 0, 200, 200, 0 };
        double[] ly = { 0, 0, 200, 200 };
        LassoSelector.Selection sel = LassoSelector.select(page, lx, ly, 4);
        assertEq(1, sel.strokeIds.size(), "1 trazo seleccionado");
        assertTrue(sel.strokeIds.contains(insideStroke.id), "Trazo interior seleccionado");
        assertEq(1, sel.fillIds.size(), "1 relleno seleccionado");
        assertEq(1, sel.textBoxIds.size(), "1 caja de texto seleccionada");

        // Verificar clamp de escala invertida (>= 0.15).
        double clamped = SelectionTransform.computeUniformScale(0, 0, 100, 100, -50, -50);
        assertEq(SelectionTransform.MIN_SCALE, clamped, 1e-6, "Escala invertida acotada a 0.15");

        // Transformación 2.0× + (+30, -15) en 1 comando Undo atómico.
        Stroke sNew = SelectionTransform.transformStroke(insideStroke, 0, 0, 2.0, 30, -15);
        FillRegion fNew = insideFill.transformed(0, 0, 2.0, 30, -15);
        TextBox tNew = insideText.transformed(0, 0, 2.0, 30, -15);
        assertEq(6.0, sNew.baseWidthPt, 1e-4, "Grosor escalado 2×");
        assertEq(32.0, tNew.fontSizePt, 1e-4, "Fuente escalada 2×");
        assertTrue(!sNew.id.equals(insideStroke.id), "Nuevo UUID tras escalar");

        page.history.execute(page, new CommandHistory.TransformSelectionCommand(
                List.of(new CommandHistory.ReplacedStroke(0, insideStroke, sNew)),
                List.of(new CommandHistory.ReplacedFill(0, insideFill, fNew)),
                List.of(new CommandHistory.ReplacedTextBox(0, insideText, tNew))));
        assertTrue(page.getStrokeAt(0) == sNew && page.getTextBoxAt(0) == tNew, "Transformación aplicada");
        assertTrue(page.history.undo(page), "Undo restaura transformación mixta");
        assertTrue(page.getStrokeAt(0) == insideStroke && page.getFillAt(0) == insideFill && page.getTextBoxAt(0) == insideText,
                "Elementos originales restaurados en orden Z exacto");
        passed++;
    }

    private static void testBinaryCodecV11PayloadFillsTextBoxAndUnknownPreservation() throws IOException {
        Stroke pencil = new Stroke(UUID.randomUUID(), Enums.ToolType.PENCIL,
                ColorToken.adaptivePrimary(), 3.2f, 0.90f,
                -350_000.25, 410_000.5,
                new float[] { 0f, 15f, 30f }, new float[] { 0f, 8f, 16f },
                new float[] { 0.3f, 0.6f, 0.8f }, new int[] { 0, 10, 10 }, 1700000001000L);
        FillRegion fill = new FillRegion(UUID.randomUUID(), ColorToken.literal(ColorToken.ACCENT_TERRACOTTA), 0.28f,
                1700000002000L, 120.5, -240.25,
                new float[] { 0f, 80f, 40f }, new float[] { 0f, 0f, 70f });
        TextBox tb = new TextBox(UUID.randomUUID(), -399_000.0, 399_000.0, 260f, 64f, 18f,
                ColorToken.adaptivePrimary(), 1.0f, TextBox.FLAG_BOLD | TextBox.FLAG_FROM_VOICE,
                "Apunte español ñ/á\n日本語 漢字", 1700000003000L);
        LienzoBinaryCodec.RawTlv unknown = new LienzoBinaryCodec.RawTlv(0x77, new byte[] { 1, 2, 3, 4, 5 });

        byte[] bytes = LienzoBinaryCodec.encodePage(new LienzoBinaryCodec.PagePayload(
                List.of(pencil), List.of(fill), List.of(tb), List.of(unknown)));

        // 1. Decodificación completa v1.1.
        LienzoBinaryCodec.PagePayload dec = LienzoBinaryCodec.decodePage(bytes);
        assertEq(1, dec.strokes.size(), "1 trazo PENCIL preservado");
        assertTrue(dec.strokes.get(0).tool == Enums.ToolType.PENCIL, "ToolType.PENCIL preservado en 0x01");
        assertEq(1, dec.fills.size(), "1 FillRegion 0x02 preservado");
        assertEq(3, dec.fills.get(0).vertexCount(), "Vértices de FillRegion preservados");
        assertEq(1, dec.textBoxes.size(), "1 TextBox 0x03 preservado");
        assertTrue("Apunte español ñ/á\n日本語 漢字".equals(dec.textBoxes.get(0).text), "UTF-8 ES + Kanji preservado");
        assertEq(tb.x, dec.textBoxes.get(0).x, 1e-6, "TextBox double x preservado lejos del origen");
        assertEq(1, dec.preservedUnknownTlvs.size(), "Bloque futuro 0x77 preservado intacto");
        assertEq(0x77, dec.preservedUnknownTlvs.get(0).type, "Tipo TLV futuro preservado");

        // 2. Decodificador legado v1.0 sigue leyendo los trazos sin error.
        List<Stroke> legacyStrokes = LienzoBinaryCodec.decode(bytes);
        assertEq(1, legacyStrokes.size(), "Lector legado v1.0 salta 0x02/0x03/0x77 limpiamente");

        // 3. computeContentBounds abarca trazos + rellenos + cajas de texto.
        PageModel pm = new PageModel(UUID.randomUUID());
        pm.loadInitialPayload(dec);
        Rect2D bounds = pm.computeContentBounds();
        assertTrue(bounds.contains(-399_000.0, 399_000.0) && bounds.contains(160.0, -210.0),
                "computeContentBounds cubre trazos, rellenos y cajas de texto");
        passed++;
    }

    private static void testBinaryCodecRoundTripCrcAndForwardCompat() throws IOException {
        Stroke pen = makeSampleStroke(42);
        Stroke hl = new Stroke(UUID.randomUUID(), Enums.ToolType.HIGHLIGHTER,
                ColorToken.literal(ColorToken.HL_GOLD), 14.0f, 0.36f,
                -1234.5, 9876.25,
                new float[] { 0f, 20f, 40f }, new float[] { 0f, 5f, 10f },
                new float[] { 0.5f, 0.5f, 0.5f }, new int[] { 0, 12, 15 }, 1700000000000L);

        byte[] encoded = LienzoBinaryCodec.encode(List.of(pen, hl));
        List<Stroke> decoded = LienzoBinaryCodec.decode(encoded);
        assertEq(2, decoded.size(), "Round-trip conserva ambos trazos");
        assertEq(hl.opacity, decoded.get(1).opacity, 1e-5, "Opacidad del resaltador preservada");
        assertEq(hl.createdAtMs, decoded.get(1).createdAtMs, "createdAtMs preservado");
        assertEq(hl.originX, decoded.get(1).originX, 1e-6, "originX double preservado");

        // Corrupción de CRC32 debe lanzar IOException.
        byte[] corrupted = encoded.clone();
        corrupted[corrupted.length - 1] ^= 0x55;
        boolean failed = false;
        try {
            LienzoBinaryCodec.decode(corrupted);
        } catch (IOException expected) {
            failed = true;
        }
        assertTrue(failed, "CRC32 debe detectar corrupción de bytes");

        // Compatibilidad hacia adelante: agregar un bloque TLV futuro (tipo 0x55) y recalcular CRC32.
        ByteArrayOutputStream extendedBody = new ByteArrayOutputStream();
        extendedBody.write(encoded, 10, encoded.length - 10);
        ByteBuffer futureBlock = ByteBuffer.allocate(5 + 4).order(ByteOrder.LITTLE_ENDIAN);
        futureBlock.put((byte) 0x55);
        futureBlock.putInt(4);
        futureBlock.putInt(0xCAFEBABE);
        extendedBody.write(futureBlock.array());
        byte[] bodyBytes = extendedBody.toByteArray();
        CRC32 crc = new CRC32();
        crc.update(bodyBytes);
        ByteArrayOutputStream rebuilt = new ByteArrayOutputStream();
        rebuilt.write(LienzoBinaryCodec.MAGIC);
        ByteBuffer hdr = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putShort((short) LienzoBinaryCodec.SCHEMA_VERSION);
        hdr.putInt((int) crc.getValue());
        rebuilt.write(hdr.array());
        rebuilt.write(bodyBytes);

        List<Stroke> forwardDecoded = LienzoBinaryCodec.decode(rebuilt.toByteArray());
        assertEq(2, forwardDecoded.size(), "Bloque TLV futuro omitido limpiamente por longitud");
        passed++;
    }

    private static void testDuplicateSelectionWithAtomicUndo() {
        PageModel page = new PageModel(UUID.randomUUID());
        Stroke first = makeSampleStroke(10);
        Stroke second = makeSampleStroke(40);
        page.addStrokeRaw(first);
        page.addStrokeRaw(second);
        Rect2D bounds = page.computeContentBounds();
        LassoSelector.Selection selected = new LassoSelector.Selection(
                Set.of(first.id, second.id), Set.of(), Set.of(), bounds);
        SelectionClipboard copy = SelectionClipboard.capture(page, selected);
        LassoSelector.Selection duplicated = copy.paste(page, bounds.centerX() + 12, bounds.centerY() + 16);
        assertEq(4, page.strokeCount(), "Duplicar añade dos trazos");
        assertEq(2, duplicated.totalCount(), "Solo se seleccionan los duplicados");
        Stroke firstCopy = page.getStrokeAt(2);
        assertTrue(duplicated.strokeIds.contains(firstCopy.id) && !firstCopy.id.equals(first.id),
                "El duplicado tiene un identificador propio");
        assertEq(first.originX + 12, firstCopy.originX, 1e-6, "Desplazamiento horizontal del duplicado");
        assertEq(first.originY + 16, firstCopy.originY, 1e-6, "Desplazamiento vertical del duplicado");
        assertTrue(page.history.undo(page), "Deshacer duplicación");
        assertEq(2, page.strokeCount(), "Deshacer retira el grupo completo");
        assertTrue(page.getStrokeAt(0) == first && page.getStrokeAt(1) == second, "Se conservan los originales");
        assertTrue(page.history.redo(page), "Rehacer duplicación");
        assertTrue(page.getStrokeAt(2).id.equals(firstCopy.id), "Rehacer restaura la identidad de la copia");
        passed++;
    }

    private static void testCopySelectionAcrossPagesAndReopen() throws IOException {
        PageModel source = new PageModel(UUID.randomUUID());
        ColorToken ink = ColorToken.literal(0xFF4C5A92);
        Stroke stroke = new Stroke(UUID.randomUUID(), Enums.ToolType.HIGHLIGHTER, ink, 12f, 0.4f,
                20, 30, new float[] { 0, 15 }, new float[] { 0, 12 },
                new float[] { 0.4f, 0.8f }, new int[] { 0, 20 }, 100L);
        FillRegion fill = new FillRegion(UUID.randomUUID(), ink, 0.5f, 100L,
                25, 30, new float[] { 0, 16, 0 }, new float[] { 0, 0, 16 });
        TextBox text = new TextBox(UUID.randomUUID(), 23, 28, 70f, 36f, 16f, ink, 1f,
                TextBox.FLAG_BOLD, "Tinta vectorial", 100L);
        source.addStrokeRaw(stroke);
        source.addFillRaw(fill);
        source.addTextBoxRaw(text);
        SelectionClipboard clipboard = SelectionClipboard.capture(source, new LassoSelector.Selection(
                Set.of(stroke.id), Set.of(fill.id), Set.of(text.id), source.computeContentBounds()));

        PageModel destination = new PageModel(UUID.randomUUID());
        Stroke existing = makeSampleStroke(-90);
        destination.addStrokeRaw(existing);
        LassoSelector.Selection pasted = clipboard.paste(destination, 250, -130);
        assertEq(3, pasted.totalCount(), "Se pegan trazo, relleno y texto");
        assertEq(250, pasted.bounds.centerX(), 1e-6, "Se centra en el destino");
        assertEq(-130, pasted.bounds.centerY(), 1e-6, "Se centra en el destino vertical");
        Stroke pastedStroke = destination.getStrokeAt(1);
        assertTrue(pastedStroke.color.equals(ink) && pastedStroke.tool == stroke.tool, "Se conserva el estilo");
        assertEq(stroke.baseWidthPt, pastedStroke.baseWidthPt, 1e-6, "Se conserva el grosor");
        assertEq(stroke.opacity, pastedStroke.opacity, 1e-6, "Se conserva la opacidad");
        assertEq(stroke.pressure[1], pastedStroke.pressure[1], 1e-6, "Se conserva la presión");
        assertTrue(!stroke.id.equals(pastedStroke.id) && stroke.dx != pastedStroke.dx, "Copia independiente");
        assertTrue(pasted.fillIds.contains(destination.getFillAt(0).id) && !pasted.fillIds.contains(fill.id),
                "El relleno recibe otro identificador");
        assertTrue(pasted.textBoxIds.contains(destination.getTextBoxAt(0).id) && !pasted.textBoxIds.contains(text.id),
                "El texto recibe otro identificador");
        byte[] saved = LienzoBinaryCodec.encodePage(destination.snapshotPayload());
        PageModel reopened = new PageModel(destination.pageId);
        reopened.loadInitialPayload(LienzoBinaryCodec.decodePage(saved));
        assertEq(2, reopened.strokeCount(), "Se conservan ambos trazos al reabrir");
        assertEq(1, reopened.fillCount(), "Se conserva el relleno al reabrir");
        assertTrue(reopened.getTextBoxAt(0).text.equals(text.text), "Se conserva el texto al reabrir");
        assertTrue(destination.history.undo(destination), "Deshacer pegado en destino");
        assertEq(1, destination.strokeCount(), "El trazo previo del destino permanece");
        assertTrue(destination.getStrokeAt(0) == existing, "El trazo previo del destino es el original");
        assertEq(0, destination.fillCount(), "Se retira el relleno pegado");
        assertEq(0, destination.textBoxCount(), "Se retira el texto pegado");
        assertEq(1, source.strokeCount(), "Deshacer en destino no modifica el origen");
        assertEq(1, source.fillCount(), "El relleno original permanece");
        assertEq(1, source.textBoxCount(), "El texto original permanece");
        assertTrue(destination.history.redo(destination), "Rehacer recupera ambos tipos del grupo");
        assertEq(2, destination.strokeCount(), "Rehacer recupera el trazo");
        assertEq(1, destination.fillCount(), "Rehacer recupera el relleno");
        assertEq(1, destination.textBoxCount(), "Rehacer recupera el texto");
        passed++;
    }

    private static void testNotebookMetaCoverModesAndDefaults() {
        // Verificar códigos persistentes de CoverMode y respaldo seguro ante códigos desconocidos.
        assertTrue(Enums.CoverMode.fromCode(0) == Enums.CoverMode.NONE, "Código 0 -> NONE");
        assertTrue(Enums.CoverMode.fromCode(1) == Enums.CoverMode.PHOTO, "Código 1 -> PHOTO");
        assertTrue(Enums.CoverMode.fromCode(2) == Enums.CoverMode.DRAWN, "Código 2 -> DRAWN");
        assertTrue(Enums.CoverMode.fromCode(99) == Enums.CoverMode.NONE, "Código desconocido -> NONE seguro");

        NotebookMeta meta = new NotebookMeta(UUID.randomUUID(), "Kanji N3", 1000L, 1000L, List.of(UUID.randomUUID()));
        assertTrue(meta.coverMode == Enums.CoverMode.NONE, "Portada por defecto en modo carpeta limpia NONE");
        assertTrue(!meta.dedicatedCoverPage, "dedicatedCoverPage en false por defecto");
        passed++;
    }

    private static void testThickStrokeRoundJoinsAndStraightLineCollinearity() {
        // 1. Trazo grueso (14 pt) con curva de 90° debe generar unión circular suave y tapas de 14 segmentos.
        StrokeMesher mesher = new StrokeMesher();
        StrokeMesher.RibbonMesh mesh = new StrokeMesher.RibbonMesh();
        LiveStrokeBuffer buf = new LiveStrokeBuffer();
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 14.0f, 1.0f, 0.0, 0.0, 0.8f, 0L);
        for (int i = 1; i <= 10; i++) buf.appendSample(i * 10.0, 0.0, 0.8f, i * 8L);
        for (int i = 1; i <= 10; i++) buf.appendSample(100.0, i * 10.0, 0.8f, 80L + i * 8L);
        mesher.buildMesh(buf.sealToStroke(), mesh);
        assertTrue(!mesh.isSingleDot, "Trazo grueso en L debe generar malla cerrada");
        assertTrue(mesh.count >= 60, "Malla gruesa debe incluir arco de unión circular y tapas suaves: count=" + mesh.count);
        for (int i = 0; i < mesh.count; i++) {
            assertTrue(Float.isFinite(mesh.x[i]) && Float.isFinite(mesh.y[i]), "Vértice finito en malla gruesa");
        }

        // 2. Línea a mano con leve temblor al final -> segmento 100 % colineal sin curva residual.
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 4.0f, 1.0f, 10.0, 50.0, 0.6f, 0L);
        for (int i = 1; i <= 18; i++) {
            double jitterY = (i == 18) ? 3.5 : Math.sin(i * 0.4) * 1.8;
            buf.appendSample(10.0 + i * 10.0, 50.0 + jitterY, 0.6f, i * 10L);
        }
        SmartShapeRecognizer.Result res = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(res.kind == SmartShapeRecognizer.ShapeKind.LINE && res.strokes.size() == 1,
                "Línea con temblor final debe reconocerse como LINE");
        Stroke line = res.strokes.get(0);
        int n = line.pointCount();
        double ax = line.originX + line.dx[0], ay = line.originY + line.dy[0];
        double bx = line.originX + line.dx[n - 1], by = line.originY + line.dy[n - 1];
        for (int i = 0; i < n; i++) {
            double px = line.originX + line.dx[i], py = line.originY + line.dy[i];
            double err = Math.sqrt(StrokeHitTest.pointToSegmentDistSq(px, py, ax, ay, bx, by));
            assertTrue(err < 0.01, "Todos los puntos de la línea ajustada deben ser colineales (err=" + err + ")");
        }
        passed++;
    }

    private static void testOvershotSquareSmartShapeAndTemplateSpacing() {
        // 1. Cuadrado dibujado a mano que se pasa ~26 pt de la esquina inicial al cerrar:
        //    SmartShapeRecognizer debe recortar la cola sobrante y reconocerlo como RECTANGLE.
        LiveStrokeBuffer buf = new LiveStrokeBuffer();
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.2f, 1.0f, 0.0, 0.0, 0.7f, 0L);
        long t = 10L;
        for (int i = 1; i <= 10; i++) {
            buf.appendSample(i * 10.0, Math.sin(i * 0.5) * 1.5, 0.7f, t += 10L);
        }
        for (int i = 1; i <= 10; i++) {
            buf.appendSample(100.0 + Math.cos(i * 0.4) * 1.5, i * 10.0, 0.7f, t += 10L);
        }
        for (int i = 1; i <= 10; i++) {
            buf.appendSample(100.0 - i * 10.0, 100.0 + Math.sin(i * 0.5) * 1.5, 0.7f, t += 10L);
        }
        for (int i = 1; i <= 10; i++) {
            buf.appendSample(Math.cos(i * 0.5) * 1.5, 100.0 - i * 10.0, 0.7f, t += 10L);
        }
        // Cola sobrante de ~26 pt cruzando el inicio (0,0) hacia la derecha-arriba.
        for (int i = 1; i <= 4; i++) {
            buf.appendSample(i * 6.5, -i * 1.2, 0.65f, t += 10L);
        }
        SmartShapeRecognizer.Result res = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(res.kind == SmartShapeRecognizer.ShapeKind.RECTANGLE && res.strokes.size() == 1,
                "Cuadrado con cola sobrante debe reconocerse como RECTANGLE (obtenido=" + res.kind + ")");

        // 2. Verificar que los presets de interlineado y cuadrícula crecen de SMALL < MEDIUM < LARGE.
        assertTrue(Enums.CellSizePreset.SMALL.ruledSpacingPt < Enums.CellSizePreset.MEDIUM.ruledSpacingPt
                && Enums.CellSizePreset.MEDIUM.ruledSpacingPt < Enums.CellSizePreset.LARGE.ruledSpacingPt,
                "Interlineado rayado debe crecer SMALL < MEDIUM < LARGE");
        assertTrue(Enums.CellSizePreset.SMALL.gridSpacingPt < Enums.CellSizePreset.MEDIUM.gridSpacingPt
                && Enums.CellSizePreset.MEDIUM.gridSpacingPt < Enums.CellSizePreset.LARGE.gridSpacingPt,
                "Tamaño de cuadrícula/puntos debe crecer SMALL < MEDIUM < LARGE");
        passed++;
    }

    private static void testColorDropSealedSmartShapesOvershootAndOpenShapeRejection() {
        ColorToken red = ColorToken.literal(0xFFC84B35);

        // 1. Smart Shape rectángulo (cuadrado) -> detectado para ColorDrop en su interior.
        LiveStrokeBuffer buf = new LiveStrokeBuffer();
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f, 0, 0, 0.7f, 0L);
        long t = 0L;
        for (int i = 1; i <= 10; i++) buf.appendSample(i * 12.0, 0, 0.7f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(120.0, i * 12.0, 0.7f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(120.0 - i * 12.0, 120.0, 0.7f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(0, 120.0 - i * 12.0, 0.7f, t += 10L);
        SmartShapeRecognizer.Result rectSnap = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(rectSnap.kind == SmartShapeRecognizer.ShapeKind.RECTANGLE, "Cuadrado Smart Shape previo a ColorDrop");

        ContourFillDetector.Result rectFill = ContourFillDetector.detectAtPoint(
                rectSnap.strokes, 60.0, 60.0, 400.0, red, 0.92f);
        assertTrue(rectFill.kind == ContourFillDetector.Kind.CLOSED_POLYGON && rectFill.fillRegion != null,
                "ColorDrop debe detectar cuadrado Smart Shape");

        // 2. Figura a mano sellada con cruce/cola sobrante (overshoot) -> detectada sin cola.
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f, 0, 0, 0.7f, 0L);
        t = 0L;
        for (int i = 1; i <= 10; i++) buf.appendSample(i * 10.0, 0, 0.7f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(100.0, i * 10.0, 0.7f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(100.0 - i * 10.0, 100.0, 0.7f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(0.0, 100.0 - i * 10.0, 0.7f, t += 10L);
        // Cruza el origen y sigue 35 pt de cola sobrante.
        for (int i = 1; i <= 5; i++) buf.appendSample(i * 7.0, -i * 2.0, 0.7f, t += 10L);
        Stroke overshotHand = buf.sealToStroke();
        ContourFillDetector.Result handFill = ContourFillDetector.detectAtPoint(
                List.of(overshotHand), 50.0, 50.0, 400.0, red, 0.92f);
        assertTrue(handFill.kind == ContourFillDetector.Kind.CLOSED_POLYGON && handFill.fillRegion != null,
                "ColorDrop debe rellenar figura a mano sellada con cola sobrante");

        // 3. Figura abierta en forma de 'C' grande (brecha 80 pt) -> NO debe rellenarse como cerrada.
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f, 80, 0, 0.7f, 0L);
        t = 0L;
        for (int i = 1; i <= 10; i++) buf.appendSample(80.0 - i * 8.0, 0, 0.7f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(0.0, i * 8.0, 0.7f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(i * 8.0, 80.0, 0.7f, t += 10L);
        Stroke openC = buf.sealToStroke();
        ContourFillDetector.Result openFill = ContourFillDetector.detectAtPoint(
                List.of(openC), 40.0, 40.0, 400.0, red, 0.92f);
        assertTrue(openFill.kind == ContourFillDetector.Kind.BACKGROUND_TINT,
                "Figura abierta con brecha grande no debe considerarse sellada");

        // 4. Figura multi-trazo cerrada con unión en T (línea vertical apoyada a mitad de dos horizontales).
        Stroke hTop = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1f,
                0, 0, new float[] { 0f, 140f }, new float[] { 0f, 0f }, new float[] { 0.6f, 0.6f }, new int[] { 0, 10 }, 1L);
        Stroke hBot = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1f,
                0, 80, new float[] { 0f, 140f }, new float[] { 0f, 0f }, new float[] { 0.6f, 0.6f }, new int[] { 0, 10 }, 2L);
        Stroke vLeft = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1f,
                20, 2, new float[] { 0f, 0f }, new float[] { 0f, 76f }, new float[] { 0.6f, 0.6f }, new int[] { 0, 10 }, 3L);
        Stroke vRight = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1f,
                110, 2, new float[] { 0f, 0f }, new float[] { 0f, 76f }, new float[] { 0.6f, 0.6f }, new int[] { 0, 10 }, 4L);
        ContourFillDetector.Result tJointFill = ContourFillDetector.detectAtPoint(
                List.of(hTop, hBot, vLeft, vRight), 65.0, 40.0, 400.0, red, 0.92f);
        assertTrue(tJointFill.kind == ContourFillDetector.Kind.CLOSED_POLYGON && tJointFill.fillRegion != null,
                "Figura multi-trazo sellada con uniones en T debe rellenarse correctamente");
        passed++;
    }

    private static void testOpenPolylineSmartShapesAndLassoRotation() {
        // 1. Trazo abierto en esquina '┐' (horizontal a la derecha + vertical hacia abajo) -> POLYLINE recta.
        LiveStrokeBuffer buf = new LiveStrokeBuffer();
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f, 0, 0, 0.65f, 0L);
        long t = 0L;
        for (int i = 1; i <= 12; i++) {
            buf.appendSample(i * 10.0, Math.sin(i * 0.4) * 1.4, 0.65f, t += 10L);
        }
        for (int i = 1; i <= 12; i++) {
            buf.appendSample(120.0 + Math.cos(i * 0.4) * 1.4, i * 10.0, 0.65f, t += 10L);
        }
        SmartShapeRecognizer.Result cornerRes = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(cornerRes.kind == SmartShapeRecognizer.ShapeKind.POLYLINE && !cornerRes.isClosed,
                "Esquina abierta '┐' debe enderezarse como POLYLINE (obtenido=" + cornerRes.kind + ")");

        // 2. Forma abierta '┘' con escalón (3 segmentos) -> POLYLINE recta.
        buf.begin(Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f, 0, 100, 0.65f, 0L);
        t = 0L;
        for (int i = 1; i <= 10; i++) buf.appendSample(i * 10.0, 100.0, 0.65f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(100.0, 100.0 - i * 8.0, 0.65f, t += 10L);
        for (int i = 1; i <= 10; i++) buf.appendSample(100.0 + i * 10.0, 20.0, 0.65f, t += 10L);
        SmartShapeRecognizer.Result stepRes = SmartShapeRecognizer.recognize(buf.sealToStroke());
        assertTrue(stepRes.kind == SmartShapeRecognizer.ShapeKind.POLYLINE && !stepRes.isClosed,
                "Escalón abierto de 3 segmentos debe reconocerse como POLYLINE (obtenido=" + stepRes.kind + ")");

        // 3. Rotación de Stroke y FillRegion 90° horarios alrededor del origen (0,0): (100,0) -> (0,100).
        Stroke horiz = new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 3.0f, 1.0f,
                0, 0, new float[] { 0f, 100f }, new float[] { 0f, 0f }, new float[] { 0.6f, 0.6f }, new int[] { 0, 10 }, 1L);
        Stroke rot90 = SelectionTransform.rotateStroke(horiz, 0.0, 0.0, Math.PI * 0.5);
        assertEq(0.0, rot90.originX + rot90.dx[1], 1e-2, "Rotación 90° X");
        assertEq(100.0, rot90.originY + rot90.dy[1], 1e-2, "Rotación 90° Y");
        assertTrue(!rot90.id.equals(horiz.id), "Rotación genera nuevo UUID");

        FillRegion tri = new FillRegion(UUID.randomUUID(), ColorToken.literal(0xFFC84B35), 0.9f, 2L,
                0, 0, new float[] { 0f, 60f, 0f }, new float[] { 0f, 0f, 30f });
        FillRegion rotFill = SelectionTransform.rotateFill(tri, 0.0, 0.0, Math.PI * 0.5);
        assertEq(0.0, rotFill.originX + rotFill.dx[1], 1e-2, "Rotación 90° de relleno X");
        assertEq(60.0, rotFill.originY + rotFill.dy[1], 1e-2, "Rotación 90° de relleno Y");
        assertEq(-30.0, rotFill.originX + rotFill.dx[2], 1e-2, "Rotación 90° vértice 2 X");
        passed++;
    }

    private static Stroke makeSampleStroke(double offset) {
        return new Stroke(UUID.randomUUID(), Enums.ToolType.PEN, ColorToken.adaptivePrimary(), 2.8f, 1.0f,
                offset, offset, new float[] { 0f, 10f, 20f }, new float[] { 0f, 4f, 8f },
                new float[] { 0.4f, 0.8f, 0.3f }, new int[] { 0, 8, 8 }, 1700000000000L);
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FALLO: " + msg);
    }

    private static void assertEq(int expected, int actual, String msg) {
        if (expected != actual) throw new AssertionError("FALLO (" + msg + "): esperado=" + expected + " actual=" + actual);
    }

    private static void assertEq(long expected, long actual, String msg) {
        if (expected != actual) throw new AssertionError("FALLO (" + msg + "): esperado=" + expected + " actual=" + actual);
    }

    private static void assertEq(double expected, double actual, double eps, String msg) {
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError("FALLO (" + msg + "): esperado=" + expected + " actual=" + actual);
        }
    }
}
