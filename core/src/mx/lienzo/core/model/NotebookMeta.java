package mx.lienzo.core.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Metadatos de una libreta (cuaderno) persistidos en manifest.json.
 * Usa UUIDv4 como identificador de directorio en disco para prevenir colisiones y path traversal.
 */
public final class NotebookMeta {

    public final UUID notebookId;
    public String title;
    public long createdAtMs;
    public long updatedAtMs;
    /** Orden secuencial de las páginas de la libreta (base para la vista doble hoja en v2). */
    public final List<UUID> pageOrder;
    /** Tema y plantilla de la primera página para renderizar miniatura limpia en Biblioteca sin decodificar trazos. */
    public Enums.ThemeId coverTheme;
    public Enums.TemplateType coverTemplate;
    /** Modo de portada estilo Panels (NONE = carpeta limpia, PHOTO = foto, DRAWN = portada dibujada). */
    public Enums.CoverMode coverMode;
    /** Indica si la página 1 fue creada como hoja libre dedicada para dibujar la portada. */
    public boolean dedicatedCoverPage;

    public NotebookMeta(UUID notebookId, String title, long createdAtMs, long updatedAtMs, List<UUID> pageOrder) {
        this.notebookId = Objects.requireNonNull(notebookId, "notebookId");
        this.title = title == null ? "" : title;
        this.createdAtMs = createdAtMs;
        this.updatedAtMs = updatedAtMs;
        this.pageOrder = new ArrayList<>(pageOrder != null ? pageOrder : List.of());
        this.coverTheme = Enums.ThemeId.CHARCOAL_DARK;
        this.coverTemplate = Enums.TemplateType.KANJI_GRID;
        this.coverMode = Enums.CoverMode.NONE;
        this.dedicatedCoverPage = false;
    }
}
