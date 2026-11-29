package mx.lienzo.core.model;

import mx.lienzo.core.engine.CommandHistory;
import mx.lienzo.core.storage.LienzoBinaryCodec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Estado completo de una página del cuaderno (v1.1: Trazos 0x01, Rellenos 0x02 y Cajas de Texto 0x03).
 * Separa el estado sucio de metadatos (meta.json: cámara, plantilla, tema, tinte de fondo)
 * del estado sucio de geometría (elements.bin) para evitar reescribir elementos al hacer pan/zoom.
 */
public final class PageModel {

    public final UUID pageId;
    public Enums.PageGeometryMode geometryMode;
    public Enums.TemplateType template;
    public Enums.CellSizePreset cellSize;
    public Enums.ThemeId theme;
    /** Tinte opcional de fondo (0 = sin tinte personalizado, usa theme.backgroundArgb). */
    public int backgroundTintArgb = 0;

    // Estado persistente de cámara en unidades de mundo (pt).
    public double camX;
    public double camY;
    public double zoom;

    public long updatedAtMs;

    /** Bandera que indica cambios pendientes en meta.json. */
    public boolean metaDirty;
    /** Bandera que indica cambios pendientes en elements.bin. */
    public boolean elementsDirty;

    private final ArrayList<Stroke> strokes = new ArrayList<>();
    private final ArrayList<FillRegion> fills = new ArrayList<>();
    private final ArrayList<TextBox> textBoxes = new ArrayList<>();
    private final ArrayList<LienzoBinaryCodec.RawTlv> preservedUnknownTlvs = new ArrayList<>();
    public final CommandHistory history = new CommandHistory();

    public PageModel(UUID pageId) {
        this.pageId = Objects.requireNonNull(pageId, "pageId");
        this.geometryMode = Enums.PageGeometryMode.INFINITE_UNBOUNDED;
        this.template = Enums.TemplateType.KANJI_GRID;
        this.cellSize = Enums.CellSizePreset.MEDIUM;
        this.theme = Enums.ThemeId.CHARCOAL_DARK;
        this.camX = 0.0;
        this.camY = 0.0;
        this.zoom = 1.0;
        this.updatedAtMs = System.currentTimeMillis();
    }

    // ---- Trazos (TLV 0x01) ----

    public List<Stroke> getStrokes() {
        return Collections.unmodifiableList(strokes);
    }

    public List<Stroke> snapshotStrokes() {
        return new ArrayList<>(strokes);
    }

    public int strokeCount() {
        return strokes.size();
    }

    public Stroke getStrokeAt(int index) {
        return strokes.get(index);
    }

    public void addStrokeRaw(Stroke stroke) {
        strokes.add(Objects.requireNonNull(stroke, "stroke"));
        markElementsDirty();
    }

    public void insertStrokeAtRaw(int index, Stroke stroke) {
        int clamped = Math.max(0, Math.min(index, strokes.size()));
        strokes.add(clamped, Objects.requireNonNull(stroke, "stroke"));
        markElementsDirty();
    }

    public void setStrokeAtRaw(int index, Stroke stroke) {
        if (index >= 0 && index < strokes.size()) {
            strokes.set(index, Objects.requireNonNull(stroke, "stroke"));
            markElementsDirty();
        }
    }

    public boolean removeStrokeRaw(Stroke stroke) {
        boolean removed = strokes.remove(stroke);
        if (removed) markElementsDirty();
        return removed;
    }

    public Stroke removeStrokeAtRaw(int index) {
        if (index < 0 || index >= strokes.size()) return null;
        Stroke removed = strokes.remove(index);
        markElementsDirty();
        return removed;
    }

    public int indexOfStroke(Stroke stroke) {
        return strokes.indexOf(stroke);
    }

    // ---- Regiones de relleno (TLV 0x02, capa Z2) ----

    public List<FillRegion> getFills() {
        return Collections.unmodifiableList(fills);
    }

    public List<FillRegion> snapshotFills() {
        return new ArrayList<>(fills);
    }

    public int fillCount() {
        return fills.size();
    }

    public FillRegion getFillAt(int index) {
        return fills.get(index);
    }

    public void addFillRaw(FillRegion fill) {
        fills.add(Objects.requireNonNull(fill, "fill"));
        markElementsDirty();
    }

    public void insertFillAtRaw(int index, FillRegion fill) {
        int clamped = Math.max(0, Math.min(index, fills.size()));
        fills.add(clamped, Objects.requireNonNull(fill, "fill"));
        markElementsDirty();
    }

    public void setFillAtRaw(int index, FillRegion fill) {
        if (index >= 0 && index < fills.size()) {
            fills.set(index, Objects.requireNonNull(fill, "fill"));
            markElementsDirty();
        }
    }

    public boolean removeFillRaw(FillRegion fill) {
        boolean removed = fills.remove(fill);
        if (removed) markElementsDirty();
        return removed;
    }

    public FillRegion removeFillAtRaw(int index) {
        if (index < 0 || index >= fills.size()) return null;
        FillRegion removed = fills.remove(index);
        markElementsDirty();
        return removed;
    }

    // ---- Cajas de texto (TLV 0x03, capa Z5) ----

    public List<TextBox> getTextBoxes() {
        return Collections.unmodifiableList(textBoxes);
    }

    public List<TextBox> snapshotTextBoxes() {
        return new ArrayList<>(textBoxes);
    }

    public int textBoxCount() {
        return textBoxes.size();
    }

    public TextBox getTextBoxAt(int index) {
        return textBoxes.get(index);
    }

    public void addTextBoxRaw(TextBox tb) {
        textBoxes.add(Objects.requireNonNull(tb, "textBox"));
        markElementsDirty();
    }

    public void insertTextBoxAtRaw(int index, TextBox tb) {
        int clamped = Math.max(0, Math.min(index, textBoxes.size()));
        textBoxes.add(clamped, Objects.requireNonNull(tb, "textBox"));
        markElementsDirty();
    }

    public void setTextBoxAtRaw(int index, TextBox tb) {
        if (index >= 0 && index < textBoxes.size()) {
            textBoxes.set(index, Objects.requireNonNull(tb, "textBox"));
            markElementsDirty();
        }
    }

    public boolean removeTextBoxRaw(TextBox tb) {
        boolean removed = textBoxes.remove(tb);
        if (removed) markElementsDirty();
        return removed;
    }

    public TextBox removeTextBoxAtRaw(int index) {
        if (index < 0 || index >= textBoxes.size()) return null;
        TextBox removed = textBoxes.remove(index);
        markElementsDirty();
        return removed;
    }

    public List<LienzoBinaryCodec.RawTlv> snapshotPreservedUnknownTlvs() {
        return new ArrayList<>(preservedUnknownTlvs);
    }

    // ---- Carga y consultas espaciales ----

    public void loadInitialStrokes(List<Stroke> loaded) {
        strokes.clear();
        fills.clear();
        textBoxes.clear();
        preservedUnknownTlvs.clear();
        if (loaded != null) {
            strokes.addAll(loaded);
        }
        elementsDirty = false;
    }

    public void loadInitialPayload(LienzoBinaryCodec.PagePayload payload) {
        strokes.clear();
        fills.clear();
        textBoxes.clear();
        preservedUnknownTlvs.clear();
        if (payload != null) {
            if (payload.strokes != null) strokes.addAll(payload.strokes);
            if (payload.fills != null) fills.addAll(payload.fills);
            if (payload.textBoxes != null) textBoxes.addAll(payload.textBoxes);
            if (payload.preservedUnknownTlvs != null) preservedUnknownTlvs.addAll(payload.preservedUnknownTlvs);
        }
        elementsDirty = false;
    }

    /** Crea un paquete inmutable listo para serialización binaria en hilo de fondo. */
    public LienzoBinaryCodec.PagePayload snapshotPayload() {
        return new LienzoBinaryCodec.PagePayload(
                snapshotStrokes(), snapshotFills(), snapshotTextBoxes(), snapshotPreservedUnknownTlvs());
    }

    public boolean isEmpty() {
        return strokes.isEmpty() && fills.isEmpty() && textBoxes.isEmpty();
    }

    public void queryVisibleStrokes(Rect2D viewportWorld, List<Stroke> out) {
        out.clear();
        for (int i = 0, n = strokes.size(); i < n; i++) {
            Stroke s = strokes.get(i);
            if (s.worldBounds.intersects(viewportWorld)) {
                out.add(s);
            }
        }
    }

    public void queryVisibleFills(Rect2D viewportWorld, List<FillRegion> out) {
        out.clear();
        for (int i = 0, n = fills.size(); i < n; i++) {
            FillRegion f = fills.get(i);
            if (f.worldBounds.intersects(viewportWorld)) {
                out.add(f);
            }
        }
    }

    public void queryVisibleTextBoxes(Rect2D viewportWorld, List<TextBox> out) {
        out.clear();
        for (int i = 0, n = textBoxes.size(); i < n; i++) {
            TextBox tb = textBoxes.get(i);
            if (tb.worldBounds.intersects(viewportWorld)) {
                out.add(tb);
            }
        }
    }

    /** Calcula la envolvente unificada de trazos, rellenos y cajas de texto. */
    public Rect2D computeContentBounds() {
        Rect2D bounds = Rect2D.empty();
        for (int i = 0, n = strokes.size(); i < n; i++) {
            bounds.unionInPlace(strokes.get(i).worldBounds);
        }
        for (int i = 0, n = fills.size(); i < n; i++) {
            bounds.unionInPlace(fills.get(i).worldBounds);
        }
        for (int i = 0, n = textBoxes.size(); i < n; i++) {
            bounds.unionInPlace(textBoxes.get(i).worldBounds);
        }
        return bounds;
    }

    private void markElementsDirty() {
        elementsDirty = true;
        updatedAtMs = System.currentTimeMillis();
    }
}
