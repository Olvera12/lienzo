package mx.lienzo.core.engine;

import mx.lienzo.core.geometry.LassoSelector;
import mx.lienzo.core.model.FillRegion;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Rect2D;
import mx.lienzo.core.model.Stroke;
import mx.lienzo.core.model.TextBox;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Contenido vectorial de una selección, independiente de la página que lo contiene. */
public final class SelectionClipboard {
    private final List<Stroke> strokes = new ArrayList<>();
    private final List<FillRegion> fills = new ArrayList<>();
    private final List<TextBox> textBoxes = new ArrayList<>();
    private final Rect2D bounds = Rect2D.empty();

    private SelectionClipboard() {}

    public static SelectionClipboard capture(PageModel page, LassoSelector.Selection selection) {
        SelectionClipboard clipboard = new SelectionClipboard();
        for (int i = 0; i < page.strokeCount(); i++) {
            Stroke stroke = page.getStrokeAt(i);
            if (selection.strokeIds.contains(stroke.id)) {
                clipboard.strokes.add(copyStroke(stroke, 0, 0));
                clipboard.bounds.unionInPlace(stroke.worldBounds);
            }
        }
        for (int i = 0; i < page.fillCount(); i++) {
            FillRegion fill = page.getFillAt(i);
            if (selection.fillIds.contains(fill.id)) {
                clipboard.fills.add(fill.transformed(0, 0, 1, 0, 0));
                clipboard.bounds.unionInPlace(fill.worldBounds);
            }
        }
        for (int i = 0; i < page.textBoxCount(); i++) {
            TextBox textBox = page.getTextBoxAt(i);
            if (selection.textBoxIds.contains(textBox.id)) {
                clipboard.textBoxes.add(textBox);
                clipboard.bounds.unionInPlace(textBox.worldBounds);
            }
        }
        return clipboard.bounds.isEmpty() ? null : clipboard;
    }

    /** Inserta una copia centrada en (centerX, centerY) en una sola entrada de historial. */
    public LassoSelector.Selection paste(PageModel page, double centerX, double centerY) {
        double dx = centerX - bounds.centerX();
        double dy = centerY - bounds.centerY();
        List<Stroke> pastedStrokes = new ArrayList<>(strokes.size());
        List<FillRegion> pastedFills = new ArrayList<>(fills.size());
        List<TextBox> pastedTexts = new ArrayList<>(textBoxes.size());
        Set<UUID> strokeIds = new HashSet<>();
        Set<UUID> fillIds = new HashSet<>();
        Set<UUID> textIds = new HashSet<>();
        Rect2D pastedBounds = Rect2D.empty();

        for (Stroke source : strokes) {
            Stroke stroke = copyStroke(source, dx, dy);
            pastedStrokes.add(stroke);
            strokeIds.add(stroke.id);
            pastedBounds.unionInPlace(stroke.worldBounds);
        }
        for (FillRegion source : fills) {
            FillRegion fill = source.transformed(0, 0, 1, dx, dy);
            pastedFills.add(fill);
            fillIds.add(fill.id);
            pastedBounds.unionInPlace(fill.worldBounds);
        }
        for (TextBox source : textBoxes) {
            TextBox text = new TextBox(UUID.randomUUID(), source.x + dx, source.y + dy, source.maxWidthPt,
                    source.cachedHeightPt, source.fontSizePt, source.color, source.opacity,
                    source.flags, source.text, source.createdAtMs);
            pastedTexts.add(text);
            textIds.add(text.id);
            pastedBounds.unionInPlace(text.worldBounds);
        }
        page.history.execute(page, new CommandHistory.InsertSelectionCommand(pastedStrokes, pastedFills, pastedTexts));
        return new LassoSelector.Selection(strokeIds, fillIds, textIds, pastedBounds);
    }

    private static Stroke copyStroke(Stroke source, double dx, double dy) {
        return new Stroke(UUID.randomUUID(), source.tool, source.color, source.baseWidthPt, source.opacity,
                source.originX + dx, source.originY + dy, source.dx.clone(), source.dy.clone(),
                source.pressure.clone(), source.dtMs.clone(), source.createdAtMs);
    }
}
