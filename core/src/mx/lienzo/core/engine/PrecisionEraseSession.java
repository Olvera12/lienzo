package mx.lienzo.core.engine;

import mx.lienzo.core.geometry.StrokeHitTest;
import mx.lienzo.core.geometry.StrokeSplitter;
import mx.lienzo.core.model.PageModel;
import mx.lienzo.core.model.Stroke;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Sesión atómica de borrado (Java 11 puro) compartida por Borrador de Precisión y Borrador de Trazo.
 *
 * Resuelve dos problemas críticos a la vez:
 * 1. Multi-recorte en un mismo arrastre: si un trazo original S0 se divide en [F1, F2] y en un
 *    movimiento posterior del mismo arrastre F2 se vuelve a dividir o se elimina por completo,
 *    la sesión solo conserva S0 (con su índice Z pre-gesto exacto) y los fragmentos que sobreviven
 *    al terminar el gesto, generando un único comando Undo/Redo compacto y biyectivo.
 * 2. Orden Z en borrado multi-segmento: captura el índice original de cada trazo antes de iniciar
 *    el arrastre, evitando desplazamientos de índice cuando varios segmentos borran trazos distintos.
 */
public final class PrecisionEraseSession {

    private boolean active = false;
    private final Map<UUID, Integer> preDragIndexById = new HashMap<>();
    private final Map<UUID, CommandHistory.IndexedStroke> originallyRemoved = new HashMap<>();
    private final Set<UUID> sessionCreatedIds = new HashSet<>();

    /** Inicia una nueva sesión de borrado capturando los índices Z originales de la página. */
    public void begin(PageModel page) {
        clear();
        if (page == null) return;
        active = true;
        int n = page.strokeCount();
        for (int i = 0; i < n; i++) {
            preDragIndexById.put(page.getStrokeAt(i).id, i);
        }
    }

    public boolean isActive() {
        return active;
    }

    /**
     * Aplica un segmento de Borrador de Precisión (corte geométrico exacto por donde pasa la cápsula).
     * Devuelve true si al menos un trazo fue cortado o eliminado.
     */
    public boolean erasePrecisionAlongSegment(
            PageModel page,
            double ax,
            double ay,
            double bx,
            double by,
            double worldRadiusPt) {
        if (!active || page == null) return false;
        boolean anyChanged = false;

        // Recorrer en orden descendente para que insertar/quitar en índice i no afecte índices < i.
        for (int i = page.strokeCount() - 1; i >= 0; i--) {
            Stroke s = page.getStrokeAt(i);
            StrokeSplitter.SplitOutcome out = StrokeSplitter.splitByCapsule(s, ax, ay, bx, by, worldRadiusPt);
            if (!out.modified) {
                continue;
            }
            anyChanged = true;
            recordOriginalIfPreexisting(s);
            page.removeStrokeAtRaw(i);

            List<Stroke> frags = out.fragments;
            for (int k = 0, m = frags.size(); k < m; k++) {
                Stroke frag = frags.get(k);
                page.insertStrokeAtRaw(i + k, frag);
                sessionCreatedIds.add(frag.id);
            }
        }
        return anyChanged;
    }

    /**
     * Aplica un segmento de Borrador de Trazo Completo (elimina cada trazo tocado entero).
     * Devuelve true si al menos un trazo fue eliminado.
     */
    public boolean eraseWholeAlongSegment(
            PageModel page,
            double ax,
            double ay,
            double bx,
            double by,
            double worldRadiusPt) {
        if (!active || page == null) return false;
        boolean anyChanged = false;

        for (int i = page.strokeCount() - 1; i >= 0; i--) {
            Stroke s = page.getStrokeAt(i);
            if (StrokeHitTest.intersectsStroke(s, ax, ay, bx, by, worldRadiusPt)) {
                anyChanged = true;
                recordOriginalIfPreexisting(s);
                page.removeStrokeAtRaw(i);
            }
        }
        return anyChanged;
    }

    /**
     * Cierra la sesión y empaqueta todos los cortes/eliminaciones del arrastre en un único
     * ReplaceStrokesBatchCommand (o null si no se modificó ningún trazo).
     */
    public CommandHistory.ReplaceStrokesBatchCommand finishAndBuildCommand(PageModel page) {
        if (!active) return null;
        if (originallyRemoved.isEmpty() || page == null) {
            clear();
            return null;
        }

        List<CommandHistory.IndexedStroke> removedList = new ArrayList<>(originallyRemoved.values());
        List<CommandHistory.IndexedStroke> survivingList = new ArrayList<>();
        if (!sessionCreatedIds.isEmpty()) {
            for (int i = 0, n = page.strokeCount(); i < n; i++) {
                Stroke s = page.getStrokeAt(i);
                if (sessionCreatedIds.contains(s.id)) {
                    survivingList.add(new CommandHistory.IndexedStroke(i, s));
                }
            }
        }
        clear();
        return new CommandHistory.ReplaceStrokesBatchCommand(removedList, survivingList);
    }

    /**
     * Cancela una sesión provisional (por ejemplo, al abrir SAO por mantención o palma)
     * restaurando bit-a-bit la página a su estado exacto anterior al arrastre.
     */
    public void cancelAndRevert(PageModel page) {
        CommandHistory.ReplaceStrokesBatchCommand cmd = finishAndBuildCommand(page);
        if (cmd != null && page != null) {
            cmd.revert(page);
        }
    }

    public void clear() {
        active = false;
        preDragIndexById.clear();
        originallyRemoved.clear();
        sessionCreatedIds.clear();
    }

    private void recordOriginalIfPreexisting(Stroke s) {
        if (sessionCreatedIds.contains(s.id)) {
            // Era un fragmento intermedio creado dentro de este mismo arrastre; ya no es un original.
            sessionCreatedIds.remove(s.id);
            return;
        }
        Integer origIdx = preDragIndexById.get(s.id);
        if (origIdx != null && !originallyRemoved.containsKey(s.id)) {
            originallyRemoved.put(s.id, new CommandHistory.IndexedStroke(origIdx, s));
        }
    }
}
