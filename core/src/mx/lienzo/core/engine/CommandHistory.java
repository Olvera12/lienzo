package mx.lienzo.core.engine;

import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.FillRegion;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Stroke;
import mx.lienzo.core.model.TextBox;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;

/**
 * Historial acotado de Deshacer y Rehacer basado en comandos delta atómicos.
 * Conserva el índice Z exacto de los trazos borrados para restaurar la superposición fielmente.
 */
public final class CommandHistory {

    public static final int MAX_STEPS = 120;

    public interface Command {
        void apply(PageModel page);
        void revert(PageModel page);
    }

    /** Registro de un trazo junto a su posición Z original en la lista de la página. */
    public static final class IndexedStroke {
        public final int index;
        public final Stroke stroke;

        public IndexedStroke(int index, Stroke stroke) {
            this.index = index;
            this.stroke = stroke;
        }
    }

    /** Añade un único trazo al final de la pila de la página. */
    public static final class AddStrokeCommand implements Command {
        private final Stroke stroke;

        public AddStrokeCommand(Stroke stroke) {
            this.stroke = stroke;
        }

        @Override
        public void apply(PageModel page) {
            page.addStrokeRaw(stroke);
        }

        @Override
        public void revert(PageModel page) {
            page.removeStrokeRaw(stroke);
        }
    }

    /**
     * Elimina un lote completo de trazos tocados durante un arrastre del borrador
     * como una única acción atómica de Deshacer/Rehacer.
     */
    public static final class RemoveStrokesBatchCommand implements Command {
        private final List<IndexedStroke> removedAsc;

        public RemoveStrokesBatchCommand(List<IndexedStroke> items) {
            List<IndexedStroke> sorted = new ArrayList<>(items);
            sorted.sort(Comparator.comparingInt(a -> a.index));
            this.removedAsc = Collections.unmodifiableList(sorted);
        }

        @Override
        public void apply(PageModel page) {
            // Se eliminan en orden inverso para no desplazar índices inferiores.
            for (int i = removedAsc.size() - 1; i >= 0; i--) {
                page.removeStrokeRaw(removedAsc.get(i).stroke);
            }
        }

        @Override
        public void revert(PageModel page) {
            // Se reinsertan en orden ascendente para restaurar el índice Z exacto.
            for (int i = 0; i < removedAsc.size(); i++) {
                IndexedStroke item = removedAsc.get(i);
                page.insertStrokeAtRaw(item.index, item.stroke);
            }
        }
    }

    /**
     * Sustitución atómica biyectiva de trazos para Borrador de Precisión (multi-corte) y Borrador de Trazo.
     *
     * Invariante:
     * - removedOriginalsAsc contiene los trazos originales ordenados por su índice Z pre-arrastre.
     * - survivingReplacementsAsc contiene los fragmentos finales ordenados por su índice Z post-arrastre.
     * Al revertir (Undo/Cancel), se quitan primero los reemplazos en orden descendente (recuperando la
     * subsecuencia exacta de trazos intactos) y luego se reinsertan los originales en orden ascendente.
     */
    public static final class ReplaceStrokesBatchCommand implements Command {
        private final List<IndexedStroke> removedOriginalsAsc;
        private final List<IndexedStroke> survivingReplacementsAsc;

        public ReplaceStrokesBatchCommand(
                List<IndexedStroke> removedOriginals,
                List<IndexedStroke> survivingReplacements) {
            List<IndexedStroke> remSorted = new ArrayList<>(removedOriginals);
            remSorted.sort(Comparator.comparingInt(a -> a.index));
            this.removedOriginalsAsc = Collections.unmodifiableList(remSorted);

            List<IndexedStroke> repSorted = new ArrayList<>(survivingReplacements);
            repSorted.sort(Comparator.comparingInt(a -> a.index));
            this.survivingReplacementsAsc = Collections.unmodifiableList(repSorted);
        }

        @Override
        public void apply(PageModel page) {
            // 1. Quitar originales en orden descendente para preservar los índices inferiores.
            for (int i = removedOriginalsAsc.size() - 1; i >= 0; i--) {
                page.removeStrokeAtRaw(removedOriginalsAsc.get(i).index);
            }
            // 2. Insertar reemplazos en orden ascendente en su índice Z final exacto.
            for (int i = 0; i < survivingReplacementsAsc.size(); i++) {
                IndexedStroke item = survivingReplacementsAsc.get(i);
                page.insertStrokeAtRaw(item.index, item.stroke);
            }
        }

        @Override
        public void revert(PageModel page) {
            // 1. Quitar fragmentos sobrevivientes en orden descendente.
            for (int i = survivingReplacementsAsc.size() - 1; i >= 0; i--) {
                page.removeStrokeAtRaw(survivingReplacementsAsc.get(i).index);
            }
            // 2. Reinsertar originales en orden ascendente recuperando el orden Z exacto previo al gesto.
            for (int i = 0; i < removedOriginalsAsc.size(); i++) {
                IndexedStroke item = removedOriginalsAsc.get(i);
                page.insertStrokeAtRaw(item.index, item.stroke);
            }
        }
    }

    /** Cambia plantilla, tamaño de celda o tema de la página de manera reversible. */
    public static final class UpdatePageStyleCommand implements Command {
        private final Enums.TemplateType oldTemplate;
        private final Enums.CellSizePreset oldCellSize;
        private final Enums.ThemeId oldTheme;
        private final Enums.TemplateType newTemplate;
        private final Enums.CellSizePreset newCellSize;
        private final Enums.ThemeId newTheme;

        public UpdatePageStyleCommand(
                Enums.TemplateType oldTemplate,
                Enums.CellSizePreset oldCellSize,
                Enums.ThemeId oldTheme,
                Enums.TemplateType newTemplate,
                Enums.CellSizePreset newCellSize,
                Enums.ThemeId newTheme) {
            this.oldTemplate = oldTemplate;
            this.oldCellSize = oldCellSize;
            this.oldTheme = oldTheme;
            this.newTemplate = newTemplate;
            this.newCellSize = newCellSize;
            this.newTheme = newTheme;
        }

        @Override
        public void apply(PageModel page) {
            page.template = newTemplate;
            page.cellSize = newCellSize;
            page.theme = newTheme;
            page.metaDirty = true;
            page.updatedAtMs = System.currentTimeMillis();
        }

        @Override
        public void revert(PageModel page) {
            page.template = oldTemplate;
            page.cellSize = oldCellSize;
            page.theme = oldTheme;
            page.metaDirty = true;
            page.updatedAtMs = System.currentTimeMillis();
        }
    }

    /** Añade una región de relleno vectorial en capa Z2 (v1.1-B). */
    public static final class AddFillCommand implements Command {
        private final FillRegion fill;

        public AddFillCommand(FillRegion fill) {
            this.fill = fill;
        }

        @Override
        public void apply(PageModel page) {
            page.addFillRaw(fill);
        }

        @Override
        public void revert(PageModel page) {
            page.removeFillRaw(fill);
        }
    }

    /** Registro de relleno junto a su índice Z original. */
    public static final class IndexedFill {
        public final int index;
        public final FillRegion fill;

        public IndexedFill(int index, FillRegion fill) {
            this.index = index;
            this.fill = fill;
        }
    }

    /** Registro de caja de texto junto a su índice Z original. */
    public static final class IndexedTextBox {
        public final int index;
        public final TextBox textBox;

        public IndexedTextBox(int index, TextBox textBox) {
            this.index = index;
            this.textBox = textBox;
        }
    }

    /** Cambia o limpia el tinte de fondo de la página de forma 100% reversible (v1.1-B). */
    public static final class UpdatePageBackgroundTintCommand implements Command {
        private final int oldTintArgb;
        private final int newTintArgb;

        public UpdatePageBackgroundTintCommand(int oldTintArgb, int newTintArgb) {
            this.oldTintArgb = oldTintArgb;
            this.newTintArgb = newTintArgb;
        }

        @Override
        public void apply(PageModel page) {
            page.backgroundTintArgb = newTintArgb;
            page.metaDirty = true;
            page.updatedAtMs = System.currentTimeMillis();
        }

        @Override
        public void revert(PageModel page) {
            page.backgroundTintArgb = oldTintArgb;
            page.metaDirty = true;
            page.updatedAtMs = System.currentTimeMillis();
        }
    }

    /** Añade una caja de texto dictada o escrita (v1.1-C). */
    public static final class AddTextBoxCommand implements Command {
        private final TextBox textBox;

        public AddTextBoxCommand(TextBox textBox) {
            this.textBox = textBox;
        }

        @Override
        public void apply(PageModel page) {
            page.addTextBoxRaw(textBox);
        }

        @Override
        public void revert(PageModel page) {
            page.removeTextBoxRaw(textBox);
        }
    }

    /** Actualiza el texto/estilo de una caja existente preservando su índice Z exacto. */
    public static final class UpdateTextBoxCommand implements Command {
        private final int index;
        private final TextBox oldBox;
        private final TextBox newBox;

        public UpdateTextBoxCommand(int index, TextBox oldBox, TextBox newBox) {
            this.index = index;
            this.oldBox = oldBox;
            this.newBox = newBox;
        }

        @Override
        public void apply(PageModel page) {
            page.setTextBoxAtRaw(index, newBox);
        }

        @Override
        public void revert(PageModel page) {
            page.setTextBoxAtRaw(index, oldBox);
        }
    }

    /** Registro de sustitución en sitio (índice Z intacto) para transformaciones de Lazo. */
    public static final class ReplacedStroke {
        public final int index;
        public final Stroke oldItem;
        public final Stroke newItem;

        public ReplacedStroke(int index, Stroke oldItem, Stroke newItem) {
            this.index = index;
            this.oldItem = oldItem;
            this.newItem = newItem;
        }
    }

    public static final class ReplacedFill {
        public final int index;
        public final FillRegion oldItem;
        public final FillRegion newItem;

        public ReplacedFill(int index, FillRegion oldItem, FillRegion newItem) {
            this.index = index;
            this.oldItem = oldItem;
            this.newItem = newItem;
        }
    }

    public static final class ReplacedTextBox {
        public final int index;
        public final TextBox oldItem;
        public final TextBox newItem;

        public ReplacedTextBox(int index, TextBox oldItem, TextBox newItem) {
            this.index = index;
            this.oldItem = oldItem;
            this.newItem = newItem;
        }
    }

    /** Transformación atómica (mover/escalar) de una selección mixta de Lazo preservando orden Z. */
    public static final class TransformSelectionCommand implements Command {
        private final List<ReplacedStroke> strokes;
        private final List<ReplacedFill> fills;
        private final List<ReplacedTextBox> textBoxes;

        public TransformSelectionCommand(
                List<ReplacedStroke> strokes,
                List<ReplacedFill> fills,
                List<ReplacedTextBox> textBoxes) {
            this.strokes = Collections.unmodifiableList(new ArrayList<>(strokes));
            this.fills = Collections.unmodifiableList(new ArrayList<>(fills));
            this.textBoxes = Collections.unmodifiableList(new ArrayList<>(textBoxes));
        }

        @Override
        public void apply(PageModel page) {
            for (ReplacedStroke r : strokes) page.setStrokeAtRaw(r.index, r.newItem);
            for (ReplacedFill r : fills) page.setFillAtRaw(r.index, r.newItem);
            for (ReplacedTextBox r : textBoxes) page.setTextBoxAtRaw(r.index, r.newItem);
        }

        @Override
        public void revert(PageModel page) {
            for (ReplacedStroke r : strokes) page.setStrokeAtRaw(r.index, r.oldItem);
            for (ReplacedFill r : fills) page.setFillAtRaw(r.index, r.oldItem);
            for (ReplacedTextBox r : textBoxes) page.setTextBoxAtRaw(r.index, r.oldItem);
        }
    }

    /** Eliminación atómica de una selección mixta de Lazo (o borrado de rellenos/cajas) preservando orden Z. */
    public static final class DeleteSelectionCommand implements Command {
        private final List<IndexedStroke> strokesAsc;
        private final List<IndexedFill> fillsAsc;
        private final List<IndexedTextBox> textBoxesAsc;

        public DeleteSelectionCommand(
                List<IndexedStroke> strokes,
                List<IndexedFill> fills,
                List<IndexedTextBox> textBoxes) {
            List<IndexedStroke> s = new ArrayList<>(strokes);
            s.sort(Comparator.comparingInt(a -> a.index));
            this.strokesAsc = Collections.unmodifiableList(s);

            List<IndexedFill> f = new ArrayList<>(fills);
            f.sort(Comparator.comparingInt(a -> a.index));
            this.fillsAsc = Collections.unmodifiableList(f);

            List<IndexedTextBox> t = new ArrayList<>(textBoxes);
            t.sort(Comparator.comparingInt(a -> a.index));
            this.textBoxesAsc = Collections.unmodifiableList(t);
        }

        @Override
        public void apply(PageModel page) {
            for (int i = strokesAsc.size() - 1; i >= 0; i--) page.removeStrokeAtRaw(strokesAsc.get(i).index);
            for (int i = fillsAsc.size() - 1; i >= 0; i--) page.removeFillAtRaw(fillsAsc.get(i).index);
            for (int i = textBoxesAsc.size() - 1; i >= 0; i--) page.removeTextBoxAtRaw(textBoxesAsc.get(i).index);
        }

        @Override
        public void revert(PageModel page) {
            for (int i = 0; i < strokesAsc.size(); i++) page.insertStrokeAtRaw(strokesAsc.get(i).index, strokesAsc.get(i).stroke);
            for (int i = 0; i < fillsAsc.size(); i++) page.insertFillAtRaw(fillsAsc.get(i).index, fillsAsc.get(i).fill);
            for (int i = 0; i < textBoxesAsc.size(); i++) page.insertTextBoxAtRaw(textBoxesAsc.get(i).index, textBoxesAsc.get(i).textBox);
        }
    }

    static final class InsertSelectionCommand implements Command {
        private final List<Stroke> strokes;
        private final List<FillRegion> fills;
        private final List<TextBox> textBoxes;

        InsertSelectionCommand(List<Stroke> strokes, List<FillRegion> fills, List<TextBox> textBoxes) {
            this.strokes = List.copyOf(strokes);
            this.fills = List.copyOf(fills);
            this.textBoxes = List.copyOf(textBoxes);
        }

        @Override
        public void apply(PageModel page) {
            for (Stroke stroke : strokes) page.addStrokeRaw(stroke);
            for (FillRegion fill : fills) page.addFillRaw(fill);
            for (TextBox textBox : textBoxes) page.addTextBoxRaw(textBox);
        }

        @Override
        public void revert(PageModel page) {
            for (Stroke stroke : strokes) page.removeStrokeRaw(stroke);
            for (FillRegion fill : fills) page.removeFillRaw(fill);
            for (TextBox textBox : textBoxes) page.removeTextBoxRaw(textBox);
        }
    }

    private final Deque<Command> undoStack = new ArrayDeque<>();
    private final Deque<Command> redoStack = new ArrayDeque<>();

    /** Ejecuta un comando nuevo, lo apila y limpia la rama de Rehacer. */
    public void execute(PageModel page, Command command) {
        command.apply(page);
        pushApplied(command);
    }

    /** Registra un comando ya aplicado en vivo (por ejemplo al finalizar un arrastre de borrador). */
    public void pushApplied(Command command) {
        undoStack.addLast(command);
        while (undoStack.size() > MAX_STEPS) {
            undoStack.removeFirst();
        }
        redoStack.clear();
    }

    public boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public boolean canRedo() {
        return !redoStack.isEmpty();
    }

    public boolean undo(PageModel page) {
        if (undoStack.isEmpty()) return false;
        Command cmd = undoStack.removeLast();
        cmd.revert(page);
        redoStack.addLast(cmd);
        return true;
    }

    public boolean redo(PageModel page) {
        if (redoStack.isEmpty()) return false;
        Command cmd = redoStack.removeLast();
        cmd.apply(page);
        undoStack.addLast(cmd);
        return true;
    }

    public int undoCount() {
        return undoStack.size();
    }

    public int redoCount() {
        return redoStack.size();
    }

    public void clear() {
        undoStack.clear();
        redoStack.clear();
    }
}
