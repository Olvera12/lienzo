# LienzoApp (MVP v1.0)

* **Author:** Olvera12
* **Status:** Approved (v1.0 verificado en hardware `TB710FU`; ajustes empíricos v1.0.1 registrados)
* **Date:** 2026-11-28

--------------------------------------------------------------------------------

## Overview

**LienzoApp** es una aplicación nativa y sin conexión de toma de notas manuscritas para Android 14/15 (`minSdk=34`, `targetSdk=35`), diseñada inicialmente para la **Lenovo Yoga Tab (FIFA World Cup 26 Edition)** (`TB710FU`, pantalla de 11.1", `3200×2000` a 144 Hz y **Lenovo Tab Pen Pro** sin botones físicos laterales).

El MVP v1.0 entrega un cuaderno de tinta de grosor variable con expansión libre en las cuatro direcciones (ejes X e Y), zoom continuo (`0.2×` a `10×`), plantillas vectoriales escalables (incluyendo cuadrícula de Kanji), rechazo nativo de palma, alternancia directa borrador ↔ última herramienta de escritura mediante el doble toque de la pluma, y un menú radial concéntrico estilo SAO con acceso directo al color y a los últimos colores guardados. El proyecto se compila mediante un pipeline directo sin Gradle sobre el SDK Android 35 local, separando un núcleo Java 11 puro (`lienzo-core.jar`) y un formato de cuaderno documentado (`.lienzo`) preparado para una futura migración nativa a iOS.

## The Problem

En la Lenovo Yoga Tab, **Lenovo Notepad** (la app preinstalada del sistema) ofrece baja latencia de lápiz y trazos suavizados, pero presenta cuatro limitaciones concretas para el uso diario de apuntes y libretas de japonés/Kanji:

1. **Espacio restringido:** las páginas tienen dimensiones fijas en lugar de permitir expansión libre horizontal y vertical con zoom continuo.
2. **Plantillas insuficientes:** carece de fondos configurables por página para escritura estructurada (renglones, cuadrícula, puntos y cuadrícula guía de Kanji).
3. **Cambio de herramientas lento:** obliga a desplazar la pluma hasta una barra fija para cambiar colores recientes, grosor y herramientas.
4. **Encierro de datos:** las notas quedan atadas a la aplicación preinstalada sin un formato vectorial propio y documentado transferible a iOS.

Envolver una app web en `WebView` (como en la app previa Hanshi) tampoco resuelve el problema: la capa DOM/JS no recibe los eventos de hardware del lápiz ni accede a `requestUnbufferedDispatch` o `MotionPredictor` API 34+, y penaliza el presupuesto de `6.94 ms` por frame a 144 Hz en `3200×2000`.

## Goals

* **G1 — Hojas infinitas y organización en libretas:** Crear, renombrar y eliminar (con confirmación) libretas con múltiples páginas infinitas, zoom continuo (`0.2×–10×`), indicador interactivo de zoom (`100%`) que alterna encuadre de notas / origen en un toque, y rail colapsable de páginas sin abandonar el lienzo.
* **G2 — Plantillas vectoriales con guía de Kanji y temas legibles:** Soportar 5 plantillas escalables con LOD (**Liso, Renglones, Cuadrícula, Puntos y Cuadrícula de Kanji** con cruz interior 2×2 punteada y tamaños Chico/Mediano/Grande) sobre 3 temas (**Oscuro Carbón, Papel Cálido y Claro**) con tinta primaria adaptativa que mantiene contraste mínimo WCAG AA (`≥ 4.5:1`).
* **G3 — Tinta de grosor variable a 144 Hz:** Ofrecer **Pluma** (cinta poligonal `FILL + WINDING` modulada por presión y velocidad), **Resaltador** (renderizado siempre detrás de la tinta y legible en tema carbón oscuro) y **Borrador de trazos** atómico, solicitando explícitamente 144 Hz en Android 15 dentro del presupuesto de `6.94 ms/frame`.
* **G4 — Rechazo nativo de palma y política `Finger-Lock`:** Priorizar el lápiz mediante `TOOL_TYPE_STYLUS`, supresión durante hover + enfriamiento (`350 ms`) y descarte por `FLAG_CANCELED`, junto con el botón **"Solo lápiz"** que bloquea el trazado con 1 dedo manteniendo activos pan/zoom con 2 dedos y la interfaz.
* **G5 — Menú radial concéntrico estilo SAO:** Desplegar un menú radial compacto con **Color** en el centro, **últimos 4–6 colores guardados** globales entre páginas, modos y grosor/opacidad en arco, cierre productivo al empezar a trazar fuera del anillo y *clamping* estricto dentro de `WindowInsets`.
* **G6 — Doble toque de la Lenovo Tab Pen Pro:** Alternar entre **Borrador** y la **última herramienta de escritura usada** (verificado en hardware real `TB710FU`), acompañado de calibrador guiado de 1 paso y respaldo táctil por *flick* en la píldora flotante.
* **G7 — Controles esenciales, exportación segura e idioma ES/EN:** Botones visibles de **Deshacer/Rehacer** (pila delta acotada a 120 comandos), exportación nativa a **PNG** (`≤ 20 MP`, lado máx. `8192 px`) y **PDF** (`≤ 14,400 × 14,400 pt`) vía SAF, y localización completa ES/EN con `strings.xml` y `LocaleManager`.
* **G8 — Durabilidad y portabilidad de datos:** Guardado automático atómico mediante `android.util.AtomicFile` en formato binario compacto versionado (`.lienzo`, cabecera `"LNZ1"` + `CRC32` + bloques TLV) con respaldo/importación manual vía SAF y núcleo matemático Java 11 puro (`lienzo-core.jar`) compilado sin `android.jar`.

## Non-Goals

* **Diferidos a v1.1:**
  * Relleno por pulsación larga de `2.0 s` (interior de figura cerrada o fondo del lienzo con anillo visual de aviso, reversible con Undo).
  * Borrador de precisión por división geométrica de polilíneas.
  * Figuras automáticas (*Smart Shapes*) con interruptor propio (desactivado por defecto en plantilla Kanji).
  * Herramienta de Lazo (selección, mover, escalar proporcional y eliminar).
  * Pincel de Lápiz con textura de grano.
  * Dictado por voz a caja de texto movible (`SpeechRecognizer`).
* **Diferidos a v2:**
  * Importación y anotación de PDFs externos (`PageGeometryMode.FIXED_PAGE`).
  * Vista de doble hoja.
  * Grabación de audio sincronizada con marcas de tiempo de trazos.
* **Fuera de alcance / No planificados:**
  * OCR / conversión de escritura manuscrita a texto tipográfico.
  * Capas múltiples arbitrarias, tienda de stickers y sincronización en la nube.
  * Envolver una app web en `WebView`, usar Gradle/AndroidX o depender de triple toque en la pluma.

## Open Questions & Empirical Validation (`TB710FU`)

* **Q1 — Doble toque de la Lenovo Tab Pen Pro en Android 15 / ZUI:** **RESUELTA Y VERIFICADA** en la Lenovo Yoga Tab (`TB710FU`) con `LienzoApp-v1.0.0.apk`: `StylusBridge` alterna directamente Borrador ↔ última herramienta de escritura sin intervención manual.
* **Q2 — `MotionPredictor` API 34+ en el digitalizador Lenovo:** Integrado con `isPredictionAvailable(deviceId, source)` y `predicted.recycle()` obligatorio; pendiente medir telemetría de latencia con `adb shell dumpsys gfxinfo mx.lienzo.app framestats`.
* **Hallazgos empíricos de prueba real en `TB710FU` (cerrados para v1.0.1):**
  * **M1 — Curva de presión de la Pluma:** Rango recalibrado (`pFactor = 0.30 + 1.38 * p^1.05`, `rMax = 1.68×`, `VEL_MIN_FACTOR = 0.84`) para engrosamiento pronunciado y controlado en escritura general y Kanji.
  * **M2 — Contraste de la barra superior en modo oscuro:** Chips con fondo carbón opaco elevado (`#2E2A27`, borde `#756B63`), botón `Hoja` en carmesí/terracota opaco (`#6B2D22`, borde `#D9644A`) y `Solo lápiz` activo en rojo terracota sólido (`#C84B35`).
  * **M3 — Disparador y ergonomía del Menú Radial SAO (1 sola mano):**
    1. **Punta quieta + vibración háptica:** mantener la punta de la pluma quieta (`travel ≤ 10 dp`) dispara pulso háptico + anillo de carga visual a los `450 ms` y abre el menú SAO a los `720 ms` justo bajo la punta (cancelando el punto temporal para no manchar el lienzo), con confirmación háptica y toggle en el menú `⋯`.
    2. **Píldora anclable en las 4 esquinas o incrustada arriba:** arrastrar la píldora muestra zonas guía en las 4 esquinas y en la barra superior (`TOP_DOCKED`); cuando está incrustada arriba, arrastrar hacia abajo la desacopla a la esquina deseada.
    3. **SAO siguiendo la pluma:** al abrir SAO desde la píldora (esquina o barra), el menú aparece en la última posición reciente (`≤ 5 s`) del lápiz en *hover* o escritura.

## Critical User Journeys (CUJs)

### CUJ 1: Escritura continua y Kanji en hoja infinita sin marcas de palma
* **Given:** El usuario abre una libreta en LienzoApp sobre su Lenovo Yoga Tab (`TB710FU`), con plantilla **Cuadrícula de Kanji**, tema **Oscuro Carbón**, herramienta **Pluma** y **Solo lápiz** activo.
* **When:** Apoya la palma para escribir con variación de presión, desplaza y acerca el lienzo con 2 dedos y pulsa el indicador `100%` para reencuadrar.
* **Then:** El lienzo registra solo los trazos de la pluma, los trazos muestran curvas suavizadas sin huecos en auto-intersecciones, las líneas Kanji aplican LOD al alejar y al cerrar y reabrir la app todo permanece guardado.

### CUJ 2: Cambio rápido de herramienta y colores recientes con Menú Radial SAO y Doble Toque
* **Given:** El usuario escribe con **Pluma** y ha usado 4 o más colores guardados.
* **When:** Abre el menú radial SAO, elige un color reciente, empieza a trazar fuera del anillo, realiza doble toque en el cuerpo de la Lenovo Tab Pen Pro para borrar un error y vuelve a dar doble toque.
* **Then:** Empezar a trazar fuera cierra el menú y dibuja en el mismo gesto; el primer doble toque cambia a **Borrador** con aviso visual; el segundo doble toque restaura la **Pluma** previa; y pulsar **Deshacer** recupera el trazo borrado.

### CUJ 3: Cambio de tema y exportación segura a PNG/PDF
* **Given:** Una página con tinta primaria adaptativa y subrayados con **Resaltador** sobre **Oscuro Carbón**.
* **When:** Cambia a **Papel Cálido** y exporta a **PDF** y **PNG** vía SAF eligiendo fondo claro imprimible.
* **Then:** La tinta primaria mantiene contraste alto, el resaltador permanece detrás de la tinta, el PDF respeta `≤ 14,400 pt` y el PNG respeta `≤ 20 MP` (`≤ 8192 px`).

### CUJ 4: Calibración de pluma y respaldo portable `.lienzo`
* **Given:** El usuario respalda una libreta para conservarla o migrarla en el futuro a iOS.
* **When:** Exporta el archivo `.lienzo` vía SAF y lo reimporta.
* **Then:** La libreta se importa en staging validando Zip-Slip, límite de `50 MB` y `CRC32`, creando una copia con nuevo UUID si colisiona con una libreta local.

--------------------------------------------------------------------------------

## Technical Plan (Architecture)

### 1. Arquitectura en 2 artefactos sin Gradle
* **Etapa 1 — `lienzo-core.jar` (Java 11 puro, sin `android.jar`):** `core.model` (`Enums`, `ColorToken`, `Rect2D`, `Stroke`, `PageModel`, `NotebookMeta`), `core.geometry` (`StrokeMesher`, `LiveStrokeBuffer`, `StrokeHitTest`), `core.engine` (`WorldCamera`, `CommandHistory`, `GestureArbiter`) y `core.storage` (`LienzoBinaryCodec`). Probado en JVM de escritorio mediante `CoreTestRunner`.
* **Etapa 2 — `lienzo-android` (Android 14/15 `minSdk=34`, `targetSdk=35`, sin AndroidX):** `MainActivity` única (alternando `LibraryView` y `CanvasWorkspaceView`), `InfiniteCanvasView`, `TemplateRenderer`, `StrokeCanvasRenderer`, `SaoRadialOverlay`, `StylusBridge`, `HardwareProfile`, `NotebookRepository` y `CanvasExporter`.

### 2. Renderizado a 144 Hz sin teselas bitmap ni `SpatialGrid`
* **Caché de `Path` local por `Stroke` + culling AABB lineal:** Cada `Stroke` inmutable cachea su `android.graphics.Path` local (relativo a `originX/Y`, `Paint.Style.FILL` + `Path.FillType.WINDING`) en un `LruCache<UUID, CachedGeometry>`. El descarte visible recorre linealmente `Rect2D.intersects` sin asignaciones ni mutación de `Stroke`.
* **Orden Z canónico sin Z-pop:** `Z0` (`drawColor`) → `Z1` (`TemplateRenderer` vectorial GPU con LOD) → `Z3` (Resaltador seco + húmedo) → `Z4` (Pluma seca + húmeda) → `Z6` (HUD y `SaoRadialOverlay`). Al ser cinta `FILL + WINDING`, un único `drawPath` no duplica alfa en auto-cruces (eliminando `saveLayerAlpha` por trazo).
* **Baja latencia Android 14/15:** `View.setRequestedFrameRate(REQUESTED_FRAME_RATE_CATEGORY_HIGH)` (API 35), selección del `Display.Mode` de mayor Hz a resolución física nativa (`3200×2000`), `requestUnbufferedDispatch(event)`, drenado de `getHistorical*`, `setAutoHandwritingEnabled(false)` y `MotionPredictor` API 34+ (`isPredictionAvailable(deviceId, source)` + `predicted.recycle()`).

### 3. Persistencia atómica nativa y formato `.lienzo`
* **`android.util.AtomicFile` + `android.util.JsonReader`/`JsonWriter`:** Protege `manifest.json`, `meta.json` y `elements.bin` contra escrituras parciales, con banderas de suciedad separadas (`metaDirty` vs `elementsDirty`) y drenado acotado (`flushBlocking(1500 ms)`) en `onStop()`.
* **Formato binario `elements.bin` (`LNZ1`):** Little-endian IEEE-754 sin doble compresión (`"LNZ1"` 4 B + `schemaVersion` uint16 + `crc32` uint32 sobre cuerpo TLV + bloques TLV `0x01 = Stroke` incluyendo `opacity` y `createdAtMs`). La compresión ocurre una sola vez en el ZIP `.lienzo` (evitando Deflate Bombs anidadas).
* **`recentColors` global:** Almacenado en `SharedPreferences` (`HardwareProfile`, 4–6 colores) para persistir entre páginas y libretas.

### 4. Pipeline de compilación directa (`build-apk.ps1`)
* Etapa 1 compila `core/src` con `javac --release 11 -encoding UTF-8` verificando cero `import android.*` y corre `CoreTestRunner`.
* Etapa 2 valida paridad XML de las cadenas ES/EN, genera `R.java` con `aapt2 link --java`, compila `android/src` con `javac --release 11 -encoding UTF-8 -classpath "$AndroidJar;$coreJar"`, empaqueta `all-classes.jar` con `jar.exe cf`, invoca `d8.jar --min-api 34`, inyecta `classes*.dex` (con `Add-Type` para `System.IO.Compression` y `FileSystem`), alinea y verifica `zipalign -c 4` (`resources.arsc` `STORED`) y firma con `apksigner` (debug local fuera del repo; `-Release` exige keystore explícito y `env:LIENZO_APK_SIGNING_PASSWORD`).

--------------------------------------------------------------------------------

## Alternatives Considered

### Alternative A: Envolver una PWA en `WebView` (arquitectura de Hanshi)
* **Pros:** Reutiliza código web y el script original de Hanshi con cambios mínimos.
* **Cons:** La capa DOM/JS pierde eventos nativos de hardware del lápiz y `MotionPredictor`, y dificulta sostener `6.94 ms/frame` a 144 Hz en `3200×2000`.
* **Reason for Rejection:** Rechazada por el objetivo nativo Android 15 de baja latencia y futura migración nativa a iOS.

### Alternative B: Gradle + Kotlin con `CanvasFrontBufferedRenderer` / `androidx.ink`
* **Pros:** Habilita *front-buffered rendering* y reduce código de vistas.
* **Cons:** Introduce toolchain Gradle y dependencias externas AndroidX, aumentando peso y acoplamiento.
* **Reason for Rejection:** Rechazada por prioridad de compilación local ligera sin Gradle ni dependencias externas sobre el SDK 35 ya instalado.

### Alternative C: `TileCacheManager` (48 MB) + `SpatialGrid` + `MiniJson` + `minSdk=29`
* **Pros:** Diseño teórico para decenas de miles de trazos y compatibilidad con Android 10–13.
* **Cons:** En `3200×2000`, 48 MB de teselas produce thrashing LRU dentro del mismo frame y Z-pop en resaltador; `MiniJson` reinventa `JsonReader/JsonWriter`; `minSdk=29` fuerza shims API 29–33 y riesgo de `NoSuchMethodError` con Java 11.
* **Reason for Rejection:** Rechazada por simplicidad y rendimiento verificado: sustituida por caché LRU de `Path` locales, barrido AABB lineal, `AtomicFile` + `JsonReader` y `minSdk=34`.

--------------------------------------------------------------------------------

## Risks & Mitigations

| Riesgo | Límite / Modo de fallo | Mitigación en v1.0 |
| --- | --- | --- |
| **Intercepción ZUI del doble toque** | Firmware OEM cambia código o bloquea el evento | Verificado operativo en `TB710FU`; calibrador de 1 paso + *flick* rápido en `HudPill` como respaldo inmediato. |
| **OOM / PDF corrupto en exportación** | Bounding box gigante por punto lejano o zoom extremo | Cuotas duras: PNG `≤ 20 MP` (`≤ 8192 px`) y PDF `≤ 14,400 pt` con auto-escala y aviso al usuario. |
| **Zip-Slip / Zip Bomb en `.lienzo`** | Archivo externo manipulado vía SAF | Validación `canonicalTarget.startsWith(canonicalRoot + File.separator)`, `≤ 256` entradas, `≤ 50 MB` en streaming, `≤ 20,000` trazos/página y compresión en una sola capa. |
| **Pérdida de datos por cierre inesperado** | Apagón o muerte de proceso durante guardado | `android.util.AtomicFile` en `manifest.json`, `meta.json` y `elements.bin` + `flushBlocking(1500 ms)` en `onStop()` + respaldos `.lienzo` vía SAF. |
| **Fallo de ergonomía en gesto de 2 dedos (M3)** | Toque rápido de 2 dedos no dispara SAO en `TB710FU` | Registrado para v1.0.1: diseñar disparador alternativo confiable + píldora libre + SAO siguiendo la pluma antes de modificar código. |

--------------------------------------------------------------------------------

## Non-Functional Requirements

* **Rendimiento:** Presupuesto objetivo `≤ 6.94 ms/frame` @ 144 Hz en `3200×2000`, 0 asignaciones en estado estacionario en `LiveStrokeBuffer`, pila Undo/Redo acotada a 120 comandos delta y purga de `LruCache` en `onTrimMemory(level >= TRIM_MEMORY_UI_HIDDEN)`.
* **Seguridad y privacidad:** Operación sin conexión (`usesCleartextTraffic="false"`, sin permiso `INTERNET`), nombres en disco estrictamente por UUIDv4 y custodia del keystore fuera del repositorio.
* **Observabilidad:** Registro en vivo de eventos del lápiz en el Calibrador, y diagnóstico de frames/crashes con herramientas nativas de Android 15 (`adb shell dumpsys gfxinfo mx.lienzo.app framestats`, `ApplicationExitInfo`).

--------------------------------------------------------------------------------

## Additional Resources

* [README.md](file:///C:/Users/PC%20WHITE%20WOLF/Downloads/LienzoApp/README.md) — Instrucciones de compilación, instalación por ADB y esquema binario `.lienzo`.
* [build-apk.ps1](file:///C:/Users/PC%20WHITE%20WOLF/Downloads/LienzoApp/build-apk.ps1) — Script de compilación directa en 2 etapas.

## Future Improvements

* **Hito v1.0.1 (Ajustes empíricos de prueba real en `TB710FU`):** M1 (curva de presión más pronunciada), M2 (contraste opaco/rojo en barra superior en modo oscuro) y M3 (gesto SAO con 1 sola mano vía pluma + vibración háptica, píldora anclable en las 4 esquinas o incrustada arriba en la barra, y menú SAO siguiendo la posición reciente de la pluma).
* **Hito v1.1 (Productividad):** Relleno tras mantener quieto `2.0 s` con anillo visual de aviso, Borrador de precisión por división geométrica de polilíneas, *Smart Shapes* con interruptor, Lazo (mover/escalar/eliminar), Lápiz texturizado y Dictado por voz a caja de texto.
* **Hito v2 (Documentos complejos e iOS):** Importación/anotación de PDFs externos, vista de doble hoja, audio sincronizado con trazos y port nativo a iOS leyendo directamente el formato `.lienzo`.
* **Fase final de pulido (Onboarding):** Pantalla de *slides* interactivos al iniciar la app por primera vez (reabrible desde ajustes) que enseña los atajos reales construidos (doble toque de pluma, gesto SAO con vibración, anclaje de píldora, rechazo de palma y plantillas Kanji), implementada únicamente cuando todo el núcleo funcional esté terminado.

--------------------------------------------------------------------------------

## Detailed Implementation Plan

*(Implementado y verificado en `LienzoApp-v1.0.0.apk` — 100.6 KB — siguiendo el plan de fases incrementales: Fase 1 `lienzo-core` + `CoreTestRunner` en verde; Fase 2 manifiesto/recursos ES-EN + `build-apk.ps1`; Fase 3 `HardwareProfile`, `StylusBridge`, `NotebookRepository`, `TemplateRenderer`, `StrokeCanvasRenderer`, `CanvasExporter`; Fase 4 `SaoRadialOverlay`, `InfiniteCanvasView`, `CanvasWorkspaceView`, `LibraryView`, `MainActivity`; Fase 5 compilación, verificación `apksigner`/`zipalign` y prueba real en `TB710FU`.)*

### Verification Plan

* **Compilación y Pruebas JVM:** `powershell -ExecutionPolicy Bypass -File .\build-apk.ps1` → 7/7 pruebas en `CoreTestRunner`, 0 importaciones `android.*` en `core/src`, paridad de 93 cadenas ES/EN, `zipalign -c 4`, `apksigner verify` (v3).
* **Validación en dispositivo (`TB710FU`):** Instalación vía ADB inalámbrico, verificación del doble toque de la Lenovo Tab Pen Pro (aprobado), y evaluación de los 3 ajustes v1.0.1 (`M1`, `M2`, `M3`) antes de la siguiente compilación.

--------------------------------------------------------------------------------

*Drafted & Resolved with EGM*
