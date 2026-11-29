# LienzoApp (v1.1 — Full Productivity Milestone)

* **Author:** Olvera12
* **Status:** Implemented & Installed on `TB710FU` (`LienzoApp-v1.1.0.apk` — 160.6 KB, 15/15 pruebas JVM, 123 cadenas ES/EN)
* **Date:** 2026-11-28
* **Baseline:** [lienzoapp-mvp-v1.md](./lienzoapp-mvp-v1.md) (`v1.0` / `v1.0.1` verificado en `TB710FU`)
* **Phases:** `v1.1-A` · `v1.1-B` · `v1.1-C`

---

## Overview

**LienzoApp v1.1** evoluciona el cuaderno nativo Android 14/15 (`minSdk=34`, `targetSdk=35`, sin Gradle ni AndroidX) hacia un entorno completo de productividad manuscrita a **144 Hz (`≤ 6.94 ms/frame`)** sobre la **Lenovo Yoga Tab (`TB710FU`)**, conservando compatibilidad binaria total con las libretas `.lienzo` (`LNZ1`) de v1.0 y la portabilidad directa a iOS.

### Fundamentos heredados de v1.0 (Solo referencia)

| Dominio | Contrato vigente en `lienzoapp-mvp-v1.md` |
| --- | --- |
| **Compilación 2 etapas** | `lienzo-core.jar` (Java 11 puro, `0` `import android.*`, `CoreTestRunner`) + `lienzo-android` vía `build-apk.ps1` (`aapt2`, `d8 --min-api 34`, `zipalign`, `apksigner` v3). |
| **Motor 144 Hz** | `LruCache<UUID, CachedGeometry>` + culling AABB lineal + `requestUnbufferedDispatch` + `MotionPredictor` API 34+ (`recycle()` obligatorio). |
| **Persistencia y LNZ1** | `AtomicFile` + `JsonReader/JsonWriter` + `elements.bin` (`"LNZ1"`, `SCHEMA_VERSION = 1`, `CRC32`, bloques TLV con salto forward-compatible por `length`). |
| **Entrada y Palma** | `GestureArbiter` en `core/`, `Finger-Lock` ("Solo lápiz"), doble toque de Lenovo Tab Pen Pro (`StylusBridge` verificado en `TB710FU`), píldora anclable a 4 esquinas o barra superior. |
| **Cuotas y Localización** | PNG `≤ 20 MP` (`≤ 8192 px`), PDF `≤ 14,400 pt`, ZIP `.lienzo` `≤ 50 MB` anti Zip-Slip, paridad estricta ES/EN en `strings.xml`. |

---

## The Problem

Las pruebas reales de `v1.0.1` en `TB710FU` y el salto hacia uso diario intensivo expusieron tres grupos de brechas:

1. **Ajustes empíricos pendientes de v1.0.1:** la curva de presión (`0.30×–1.68×`) resultó ligeramente exagerada para escritura cotidiana; el gesto de mantener la pluma para abrir SAO dejaba una raya o disparaba un toque fantasma al soltar (y fallaba cuando la palma apoyaba antes que el lápiz); y faltan controles rápidos simultáneos de grosor para Pluma y Borrador.
2. **Limitaciones del borrado y herramientas creativas:** el borrador actual solo elimina trazos completos y tiene tamaño fijo (a diferencia del borrador dinámico por velocidad y presión de Lenovo Notepad), y aún faltan relleno de figuras/fondo, formas geométricas limpias, lápiz grafito texturizado, selección Lazo y dictado por voz.
3. **Deudas técnicas latentes detectadas en auditoría de código:** desorden Z al deshacer borrado multi-segmento, clamp oculto en `WorldCamera` al exportar con `scale < 1`, carrera entre `savePageAsync` y `addPage` en `manifest.json`, y validación de cuotas faltante en `LienzoBinaryCodec.encode()`.

---

## Goals

| ID | Capacidad | Fase | Elemento / TLV | Objetivo verificable |
| --- | --- | --- | --- | --- |
| **G9** | Calibración de presión **M1b** | `v1.1-A` | `0x01` (`Stroke`) | Rango controlado `0.38×–1.46×` sin gotas falsas en `p == 0` y `worldBounds` sincronizado. |
| **G10** | Gesto SAO **M3b Cero-Raya** + fixes palma/estabilidad | `v1.1-A` | `GestureArbiter` | `0` rayas residuales al abrir SAO, `0` toques fantasma al soltar, soporte palma-primero (`ACTION_POINTER_DOWN`). |
| **G11** | **2 arcos deslizables continuos** en SAO | `v1.1-A` | `SaoRadialOverlay` | Dos arcos arrastrables alrededor del anillo: uno para grosor de escritura y otro para tamaño base del borrador. |
| **G12** | **Borrador de precisión** (default) + toggle Trazo + **dinámica velocidad/presión** | `v1.1-A` | `0x01` (`Stroke`) | Corte geométrico exacto de polilíneas con 1 Undo atómico, toggle rápido a Trazo completo y expansión suave hasta `3.5×` al frotar rápido+firme. |
| **G13** | **Lápiz texturizado** (grafito) | `v1.1-B` | `0x01` (`ToolType.PENCIL=3`) | Grano procedural determinista anclado al espacio de mundo, idéntico en 144 Hz, PNG y PDF. |
| **G14** | **Figuras automáticas (*Smart Shapes*)** | `v1.1-B` | `0x01` (`Stroke`) | Reconoce línea, flecha, círculo/elipse, rectángulo/cuadrado y triángulo al pausar al final del trazo; toggle explícito (OFF por defecto en Kanji); 1.er Undo revierte al trazo crudo. |
| **G15** | **Relleno `2.0 s`** (contorno cerrado o fondo) | `v1.1-B` | `0x02` (`FillRegion`) + `meta.json` | Relleno vectorial en capa Z2 o tinte de fondo reversible sin colisionar con Pen-Hold SAO (`720 ms`) ni flood-fill raster. |
| **G16** | **Herramienta de Lazo** | `v1.1-C` | `0x01` + `0x02` + `0x03` | Selección libre poligonal, mover, escalar proporcional uniforme (preview GPU 144 Hz) y eliminar en 1 Undo atómico. |
| **G17** | **Dictado por voz a caja de texto movible** | `v1.1-C` | `0x03` (`TextBox`) | `SpeechRecognizer` offline-first sincronizado a ES/EN, fallback automático a teclado nativo y render vectorial `StaticLayout` en Z5. |

---

## Non-Goals

* **Diferidos a v2:** importación/anotación de PDFs externos (`FIXED_PAGE`), vista de doble hoja, audio sincronizado con trazos y port nativo a iOS.
* **Diferido a fase final de pulido (post-v1.1):** pantalla de *slides* de onboarding enseñando todos los atajos construidos.
* **Fuera de alcance:** flood-fill raster sobre bitmaps, texto enriquecido multi-fuente, rotación libre en Lazo, permiso `INTERNET` en LienzoApp, Gradle o AndroidX.

---

## Glosario y Reglas de Comprensión

* **SAO:** Menú radial concéntrico de acceso rápido (`SaoRadialOverlay`) con núcleo de Color, colores recientes, herramientas y 2 arcos continuos de grosor.
* **M1b:** Recalibración moderada de la curva de presión de Pluma (`0.38×–1.46×`) para escritura diaria y Kanji.
* **M3b (Cero-Raya):** Corrección del gesto de mantener la punta quieta (`450 ms` vibración → `720 ms` apertura SAO) garantizando que cualquier trazo provisional o rebote se borra al desplegarse SAO y jamás entra al historial Undo.
* **Borrador Dinámico:** Modulación del radio del borrador mediante compuerta multiplicativa de velocidad y presión (quirúrgico `~1.0×` en borrado normal; expansión hasta `3.5×` solo al frotar muy rápido y firme).

---

## Critical User Journeys (CUJs)

### CUJ-A (`v1.1-A`): Escritura estable, ajuste continuo en SAO y borrado quirúrgico o rápido
* **Given:** El usuario escribe en modo oscuro con **Pluma**, palma apoyada y `Solo lápiz` activo.
* **When:** Mantiene la punta quieta `0.72 s` para abrir SAO, desliza el arco de Pluma y el arco de Borrador, cambia a Borrador (Precisión por defecto), borra una esquina de un Kanji despacio y luego frota rápido y firme para limpiar un párrafo, y pulsa Deshacer.
* **Then:** Abrir SAO no deja ninguna raya ni abre la paleta por accidente; el grosor responde con variación controlada (`0.38×–1.46×`); el borrador corta solo los segmentos tocados (creciendo visualmente solo al frotar rápido+firme); y 1 toque de Deshacer restaura intactos los trazos cortados en su orden Z exacto.

### CUJ-B (`v1.1-B`): Diagrama limpio con Smart Shapes, Relleno y boceto con Lápiz
* **Given:** El usuario activa **Smart Shapes** en la barra superior (en plantilla Cuadrícula), dibuja un rectángulo y mantiene la punta `0.5 s` al cerrarlo; luego rellena su interior y sombrea con **Lápiz**.
* **When:** Exporta la página a PNG y PDF vía SAF.
* **Then:** El rectángulo encaja con esquinas limpias (sin afectar trazos rápidos ni activarse en Kanji por defecto), el relleno queda en capa Z2 detrás de la tinta, el grano del lápiz se ve idéntico en pantalla, PNG y PDF sin "nadar" al hacer zoom.

### CUJ-C (`v1.1-C`): Reorganización con Lazo y nota dictada por voz
* **Given:** Una página con tinta, un relleno y una nota dictada en español o inglés.
* **When:** Rodea el conjunto con **Lazo**, lo mueve y escala proporcionalmente desde una esquina, y dicta una nueva caja de texto (o usa teclado si no hay paquete offline de voz).
* **Then:** El arrastre/escalado corre a 144 Hz sin tirones, 1 Undo revierte toda la transformación, anotar con lápiz encima de la caja de texto no la arrastra accidentalmente, y el respaldo `.lienzo` conserva todos los bloques `0x01/0x02/0x03`.

---

## Technical Plan (Architecture)

### 1. Phased Delivery Map (`v1.1-A` / `v1.1-B` / `v1.1-C`)

| Fase | Capacidades | Módulos `lienzo-core` (Java 11 puro) | Módulos `lienzo-android` | TLV |
| --- | --- | --- | --- | --- |
| **`v1.1-A`** | M1b presión, M3b Cero-Raya + fixes palma/export/storage, 2 arcos SAO continuos, Borrador Precisión + toggle Trazo + Dinámica vel/presión | `StrokeMesher`, `Stroke.worldBounds`, `GestureArbiter`, `SaoArcController`, `StrokeSplitter`, `EraserDynamics`, `CommandHistory.ReplaceStrokesBatchCommand`, `WorldCamera.setExactExportScale` | `InfiniteCanvasView`, `SaoRadialOverlay`, `HardwareProfile`, `CanvasWorkspaceView`, `CanvasExporter`, `NotebookRepository`, `MainActivity` | Sin cambios (`0x01`) |
| **`v1.1-B`** | Lápiz texturizado (`PENCIL=3`), Smart Shapes (5 formas + toggle barra), Relleno `2.0 s` (`FillRegion` Z2 + tint fondo) | `Enums.ToolType.PENCIL`, `SmartShapeRecognizer`, `ContourFillDetector`, `FillRegion`, `LienzoBinaryCodec` (`0x02`), `PageModel` | `StrokeCanvasRenderer` (Z2 + `BitmapShader` grafito), `CanvasWorkspaceView` (toggle Smart Shapes), `InfiniteCanvasView` | `0x01` + `0x02` |
| **`v1.1-C`** | Lazo (mover/escalar/eliminar), Dictado por voz a `TextBox` movible (`SpeechRecognizer` offline-first + teclado) | `LassoSelector`, `SelectionTransform`, `TextBox`, `LienzoBinaryCodec` (`0x03`), `TransformSelectionCommand`, `DeleteSelectionCommand` | `InfiniteCanvasView` (Z6 handles + `StaticLayout` Z5), `VoiceDictationController`, `AndroidManifest.xml` (`RECORD_AUDIO` + `<queries>`), `MainActivity` (IME insets) | `0x01` + `0x02` + `0x03` |

---

### 2. Gesture Arbitration Matrix (`GestureArbiter` v1.1)

Regla de precedencia estricta para eliminar cualquier colisión entre los 3 gestos de mantención (`SAO 720 ms`, `Smart Shapes 500 ms`, `Relleno 2.0 s`):

| Prioridad | Gesto / Entrada | Precondición | Umbral tiempo & viaje | Feedback | Acción ganadora / Anti-colisión |
| --- | --- | --- | --- | --- | --- |
| **1** | Palma / `FLAG_CANCELED` | Cualquiera | Hover + `350 ms` cooldown | Ninguno | Descarte inmediato. En `STYLUS_DRAWING`, `POINTER_DOWN` de dedo solo suprime ese `pointerId` (jamás reinicia `onStrokeBegin`). |
| **2** | Pan / Zoom 2 dedos | 2 dedos válidos | `slop >= 14 dp` | Fluido 144 Hz | Activo incluso con `Solo lápiz` y con selección Lazo activa. |
| **3** | Doble toque Lenovo Pen Pro | `StylusBridge` | Evento hardware | Toast breve | Alterna Borrador ↔ última herramienta de escritura (`PEN`, `PENCIL`, `HIGHLIGHTER`). |
| **4** | **Pen-Hold SAO (M3b)** | `DOWN` o `POINTER_DOWN` del lápiz, `penHoldSaoEnabled == true` | Viaje `<= 8 dp`: `450 ms` buzz → `720 ms` abre | Vibración + anillo terracota | **Cero-Raya:** invoca `GestureArbiter.cancelAndOpenSaoExternally()` (`onStrokeCancel`, nunca `onStrokeEnd`), borra tinta/borrado provisional y consume `MOVE/UP` del `saoHoldPointerId` **antes** de `saoOverlay.isVisible()`. |
| **5** | **Smart Shapes (Draw-and-Hold)** | Toggle Smart Shapes ON (OFF por defecto en Kanji), trazo ya recorrido `arcLength >= 24 pt` | Pausa al final `500 ms` (`<= 6 dp`) | Pulso háptico suave | Encaja figura limpia. Al exigir `arcLength >= 24 pt`, **nunca colisiona** con Pen-Hold SAO. 1.er Undo revierte al trazo crudo. |
| **6** | **Relleno `2.0 s`** | (a) Seguir quieto tras cerrar figura en Draw-and-Hold, **o** (b) Arrastrar Color Core de SAO (ColorDrop), **o** (c) Mantener `2.0 s` en modo Relleno / si Pen-Hold SAO está OFF | Anillo aviso `1.2 s → 2.0 s` | Anillo progresivo + preview translúcido | Rellena cara cerrada vectorial (Z2) o aplica tinte reversible de fondo (`meta.json`). **Cero colisión** con SAO `720 ms`. |

---

### 3. SAO Radial Menu Anatomy (`SaoRadialOverlay` v1.1)

* **Radio acotado:** `OUTER_RADIUS_DP = 160 dp` (auto-escalado a `min(viewW, viewH) * 0.42f` en pantalla dividida, con *clamping* estricto a `WindowInsets` y seguimiento a última posición reciente del lápiz `<= 5 s`).
* **Captura táctil completa (`SaoArcController`):** `InfiniteCanvasView` enruta `DOWN/MOVE/UP/CANCEL` a SAO cuando `saoOverlay.isVisible() && (saoOverlay.isCapturingDrag() || saoOverlay.isPointInside(x, y))`. Al iniciar arrastre en un arco, el `pointerId` queda capturado aunque la punta salga del radio, usando proyección angular sin wrap-around (`atan2` centrado en la mitad del arco) y persistiendo a `SharedPreferences` **una sola vez en `ACTION_UP`**.
* **Distribución de anillos:**
  1. **Núcleo Central (`r = 30 dp`):** Color activo + vista previa 1:1 del grosor al arrastrar un arco. Toque = expande paleta completa; arrastre hacia el lienzo (`v1.1-B`) = ColorDrop Fill.
  2. **Anillo Interior Izquierdo (`r = 82 dp`):** Últimos **5–6 colores guardados** globales.
  3. **Anillo Interior Derecho (`r = 84 dp`):** Herramientas principales con presupuesto fijo de slots: `Pluma`, `Lápiz` (`v1.1-B`), `Resaltador`, `Borrador` (con pill/toggle contextual **`Precisión | Trazo`** al estar activo), `Lazo` (`v1.1-C`). *(Toggle `Smart Shapes` y botón `Voz/Texto` viven en la barra superior para no saturar el anillo).*
  4. **Dos Arcos Deslizables Continuos Perimetrales (`r = 136 dp`, banda táctil `114–166 dp`):**
     * **Arco 1 (Superior, `-145°` a `-35°`):** Grosor continuo de herramienta de escritura activa (`PEN: 0.8–11.0 pt`, `PENCIL: 1.0–10.0 pt`, `HIGHLIGHTER: 6.0–34.0 pt` con curva perceptual no lineal). Si el usuario tenía el Borrador o Lazo activo y desliza este arco, **activa automáticamente la última herramienta de escritura** para hacerlo inmediato e intuitivo.
     * **Arco 2 (Inferior, `+145°` a `+35°`, izq→der):** Tamaño base continuo del **Borrador** (`4.0–40.0 pt`, `pow(u, 1.50)`). Si el usuario tenía la Pluma/Lápiz/Resaltador activo y desliza este arco, **activa automáticamente el Borrador** (respetando el modo Precisión/Trazo vigente). *(Cuando Resaltador está activo, la bahía contextual derecha muestra sus 3 niveles de opacidad).*
* **Etiquetas bilingües ES/EN:** íconos vectoriales + lector breve contextual (tooltip en el borde superior/central del anillo) para evitar truncamientos en español o con `fontScale > 1.0`.

---

### 4. Algoritmos Clave de `lienzo-core` (Java 11 Puro)

#### A. Curva de Presión M1b (`StrokeMesher.java`)
* `pNorm = clamp01((pressure - 0.03f) / 0.97f)` (sin reemplazar `pressure == 0.0` del stylus por `0.55f`; dedo sin sensor sigue enviando `0.55f` desde `GestureArbiter`).
* `pFactor = 0.38f + 1.08f * pow(pNorm, 1.05)` → rango **`0.38× – 1.46× baseRadius`** (`VEL_MIN_FACTOR = 0.86`, `FILTER_ALPHA_PRESSURE = 0.48f`).
* Búferes Chaikin pre-alojados en `StrokeMesher` (`0` asignaciones por frame) y `Stroke.worldBounds` inflado a `baseWidthPt * 0.95`.

#### B. Borrador de Precisión + Dinámica Velocidad/Presión (`StrokeSplitter` + `EraserDynamics`)
* **Radio Dinámico (`EraserDynamics`):** compuerta suave con zona muerta para que borrar despacio o con presión media mantenga el tamaño base (`1.0×`), y frotar **muy rápido + firme** expanda progresivamente hasta **`3.5×` del radio base** (tope `96 pt` en mundo):
  * `eVel = smoothstep(550 dp/s, 1900 dp/s, smoothSpeedDpPerSec)` (EMA `α = 0.25`)
  * `ePress = smoothstep(0.45, 0.92, smoothPressure)` (EMA `α = 0.30`)
  * `mult = 1.0 + 2.5 * (0.25 * eVel + 0.75 * eVel * ePress)` → `1.0×` en uso normal, hasta `3.5×` al frotar rápido+firme; decaimiento suave al frenar y reset instantáneo en `UP`. El cursor circular en pantalla refleja el radio dinámico en vivo.
* **Corte Geométrico (`StrokeSplitter`):** intersección analítica exacta segmento-cápsula barrida `[t0, t1]` con interpolación de `(x, y, pressure)`, poda de fragmentos `< max(1.5 pt, 0.5 * baseWidthPt)`, re-anclaje de `originX/Y` en `double` y nuevos `UUID`.
* **Matriz de Borrado:**
  * `Precision Eraser` (default): corta `Stroke` (`PEN`/`PENCIL`/`HIGHLIGHTER`/Smart Shapes) por donde pasa; borra `FillRegion` al tocar su interior; **no borra `TextBox`** accidentalmente (se elimina desde Lazo o su menú).
  * `Whole-Stroke Eraser` (toggle 1-toque en SAO): elimina el `Stroke` o `FillRegion` completo tocado.
* **Undo Atómico (`ReplaceStrokesBatchCommand`):** sesión `PrecisionEraseSession` que rastrea los índices Z originales pre-arrastre y consolida múltiples cortes del mismo trazo durante un arrastre en 1 solo comando reversible bit-a-bit.

#### C. Lápiz Texturizado (`PENCIL = 3`), Smart Shapes y Relleno (`v1.1-B`)
* **Lápiz (`StrokeCanvasRenderer`):** 3 tiles procedurales deterministas `128×128` (`SplitMix64`, niveles suave/medio/firme) pre-tintados al color activo en `LruCache<Long, BitmapShader>` (`<= 24` entradas, `< 1.5 MB`), con `localMatrix` anclada al espacio de mundo (`51.2 pt/tile`) → 1 solo `drawPath`, idéntico en 144 Hz, PNG y `PdfDocument` (`/PatternType 1`).
* **Smart Shapes (`SmartShapeRecognizer`):** remuestreo a 64 puntos, ramas Abierta (`LINE` con snap H/V `±6°`, `ARROW` como 2 trazos asta+chevron) y Cerrada (`TRIANGLE`, `RECTANGLE`/`SQUARE` vía OBB invariante a rotación, `ELLIPSE`/`CIRCLE` vía PCA).
* **Relleno Vectorial (`ContourFillDetector`):** primero busca trazo cerrado único (o auto-intersección) de menor área; si no hay, grafo planar local acotado (`<= 128` trazos, RDP, snapping de brechas `<= 10 pt`, poda grado-1, cara interior acotada con área `> 0`); si no existe área cerrada, aplica tinte reversible de fondo (`backgroundTintArgb` en `meta.json`).

#### D. Lazo y Dictado por Voz (`v1.1-C`)
* **Lazo (`LassoSelector` + `SelectionTransform`):** polígono auto-cerrado (RDP) seleccionando `Stroke` (`>= 50%` muestras), `FillRegion` (centroide/`>= 50%`) y `TextBox` (centroide/`>= 2` esquinas). Durante arrastre/escala uniforme (`[0.15× .. 8.0×]` desde 4 esquinas), dibuja con matriz de `Canvas` a 144 Hz (`0` re-mallado); en `ACTION_UP` hornea nuevos `UUID` en 1 solo `TransformSelectionCommand`.
* **Voz a Texto (`VoiceDictationController`):** declara `RECORD_AUDIO` y `<queries>` de `RecognitionService` en `AndroidManifest.xml` (sin `INTERNET`). Usa `createOnDeviceSpeechRecognizer` offline-first sincronizado a ES/EN (`LocaleManager`); si falta permiso o paquete offline, abre automáticamente el editor con teclado nativo (`EditText` + soporte `WindowInsets.Type.ime()` en `MainActivity`). Las cajas de texto se renderizan con `StaticLayout` cacheado en **Z5**; anotar con lápiz encima no las arrastra (se mueven/editan con su asa dedicada o con Lazo).

---

### 5. Render Stack (Z-Order) & LNZ1 Binary TLV Extensions

* **Orden Z canónico (Pantalla 144 Hz, PNG y PDF):**
  `Z0 Fondo/Tint → Z1 Plantilla LOD → Z2 FillRegion (0x02) → Z3 Resaltador → Z4 Pluma + Lápiz → Z5 TextBox (0x03) → Z6 Lazo/Cursor/Hold → Z7 Menú SAO`
* **Formato `LNZ1` (`SCHEMA_VERSION = 1`, `FORMAT_MINOR = 1`, 100 % retrocompatible con v1.0.1):**

| Tag TLV | Elemento | Fase | Layout (Little-Endian IEEE-754) | Cuota máx./página |
| --- | --- | --- | --- | --- |
| `0x01` | `Stroke` | v1.0 / `v1.1-A/B` | Intacto (`58 B` + `12 B × n`). `toolCode = 3` para `PENCIL` (degrada a `PEN` en v1.0.1). | `40,000` (validado en `encode` y `decode`) |
| `0x02` | `FillRegion` | `v1.1-B` | `UUID(16) + colorMode(1) + argb(4) + opacity(4) + createdAt(8) + originX/Y(16) + count(4) + count×(dx,dy f32)` | `2,000` (`<= 2,048` vértices c/u) |
| `0x03` | `TextBox` | `v1.1-C` | `UUID(16) + colorMode(1) + argb(4) + fontSize(4) + opacity(4) + createdAt(8) + x/y(16) + maxW/cachedH(8) + flags(2) + utf8Len(4) + utf8` | `500` (`<= 16 KB` UTF-8 c/u) |

Bloques desconocidos se preservan en `PagePayload.preservedUnknownTlvs` durante `decodePage → encodePage` para rollbacks sin pérdida.

---

## Risks & Mitigations

| Riesgo | Límite / Modo de fallo | Mitigación en v1.1 |
| --- | --- | --- |
| **Colisión de gestos Hold** | SAO `720 ms` bloquea Relleno `2.0 s` o dispara en escritura | Separación estricta: `arcLength >= 24 pt` para Smart Shapes; Relleno vía Draw-and-Hold extendido, ColorDrop o modo Relleno. |
| **Explosión de fragmentos en Borrador de Precisión** | Superar cuota de trazos causa `IOException` y borrado silencioso al reabrir | Poda de polvo `< 1.5 pt`, validación de cuotas también en `encode()`, y jamás vaciar una página corrupta sin respaldo. |
| **Fuga de audio / fallo de `SpeechRecognizer` en ZUI** | Sin `<queries>` falla siempre; servicio por defecto envía audio a la nube | `<queries>` explícito, `createOnDeviceSpeechRecognizer` por defecto, `destroy()` en `onPause/onStop`, fallback a teclado nativo. |
| **Caída bajo 144 Hz (`> 6.94 ms/frame`)** | Alloc por frame en Chaikin, `StaticLayout` o re-mallado en Lazo | Búferes scratch en `StrokeMesher`, caché `StaticLayout` y `BitmapShader`, preview GPU por matriz en Lazo, `SharedPreferences.apply()` solo en `UP`. |
| **Bugs latentes v1.0.1** | Export `scale < 1` roto, race `manifest.json`, Z-order en borrador | Resueltos en `v1.1-A`: `setExactExportScale`, snapshot UI antes de exportar/guardar, `fsync` correcto en `AtomicFile` y `ReplaceStrokesBatchCommand`. |

---

## Detailed Implementation Plan

### Phase `v1.1-A` (Sensación diaria, M3b Cero-Raya, 2 Arcos SAO y Borrador de Precisión Dinámico)
* **Alcance:** M1b presión, M3b Cero-Raya + fixes palma/export/storage, 2 arcos deslizables continuos en SAO, Borrador de Precisión (default) + toggle Trazo completo + dinámica velocidad/presión + `ReplaceStrokesBatchCommand`.
* **Checklist de salida:**
  - [ ] `CoreTestRunner` (JVM): pruebas M1b, M3b Cero-Raya, `SaoArcController` anti-wrap, `StrokeSplitter` multi-recorte + Undo Z-order exacto, `EraserDynamics`.
  - [ ] `build-apk.ps1`: `0` `import android.*` en `core/src`, paridad ES/EN, `zipalign -c 4`, `apksigner verify` (v3).
  - [ ] Hardware `TB710FU`: 0 rayas al abrir SAO (con y sin palma apoyada), 2 arcos suaves, borrado quirúrgico y expansión rápida+firme a 144 Hz.

### Phase `v1.1-B` (Lápiz Texturizado, Smart Shapes y Relleno Vectorial `2.0 s`)
* **Alcance:** `ToolType.PENCIL(3)` con `BitmapShader` world-space, `SmartShapeRecognizer` + toggle barra superior (OFF en Kanji), `ContourFillDetector` + `FillRegion` (`TLV 0x02`, capa Z2) + tinte de fondo en `meta.json`.
* **Checklist de salida:**
  - [ ] `CoreTestRunner`: pruebas de 5 formas + no-falsos-positivos Kanji, contorno simple/multi-trazo/fallback fondo, round-trip `TLV 0x02` y compatibilidad v1.0.
  - [ ] `build-apk.ps1`: paridad ES/EN y verificación completa de APK.
  - [ ] Hardware `TB710FU`: paridad visual Pantalla / PNG / PDF del Lápiz y Relleno Z2.

### Phase `v1.1-C` (Lazo Afín y Dictado por Voz a Caja de Texto)
* **Alcance:** `LassoSelector` + `SelectionTransform` (preview 144 Hz + Undo atómico), `TextBox` (`TLV 0x03`, `StaticLayout` Z5), `VoiceDictationController` (`RECORD_AUDIO`, `<queries>`, offline-first ES/EN + teclado + IME insets).
* **Checklist de salida:**
  - [ ] `CoreTestRunner`: pruebas de Lazo mixto (`0x01+0x02+0x03`), escala clamp `[0.15..8.0]`, round-trip `TLV 0x03` UTF-8/Kanji y preservación de TLV desconocidos.
  - [ ] `build-apk.ps1`: paridad ES/EN y verificación completa de APK.
  - [ ] Hardware `TB710FU`: Lazo a 144 Hz, dictado ES/EN + fallback teclado, exportación PNG/PDF con texto seleccionable.

---

*Drafted & Consolidated with EGM*
