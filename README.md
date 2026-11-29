# LienzoApp (MVP v1.0)

Aplicación 100 % nativa en Android (API 34–35, sin Gradle, sin WebView y sin dependencias externas) diseñada inicialmente para la **Lenovo Yoga Tab (FIFA World Cup 26 Edition)** (`3200×2000 @ 144 Hz`, Android 15, **Lenovo Tab Pen Pro**).

## Arquitectura en 2 etapas

1. **`core/` (`lienzo-core.jar`)**: Java 11 puro **sin `android.jar`**. Contiene el modelo de datos, el motor de cinta caligráfica (`StrokeMesher`), `LiveStrokeBuffer`, `StrokeHitTest`, cámara en doble precisión (`WorldCamera`), historial delta (`CommandHistory`), máquina de estados de palma/gestos (`GestureArbiter`) y el códec binario portable `LienzoBinaryCodec` (`LNZ1` + `CRC32` + bloques TLV).
2. **`android/` (`lienzo-android`)**: Cascarón nativo Android 14/15 con `InfiniteCanvasView` a 144 Hz (`REQUESTED_FRAME_RATE_CATEGORY_HIGH` + `requestUnbufferedDispatch` + `MotionPredictor`), `SaoRadialOverlay`, `StylusBridge`, `NotebookRepository` basado en `android.util.AtomicFile`, `CanvasExporter` (PNG ≤ 20 MP / PDF ≤ 14,400 pt vía SAF) y recursos bilingües ES/EN (`strings.xml`).

## Compilación directa (sin Gradle)

Ejecutar desde esta carpeta en Windows PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1
```

Esto ejecuta automáticamente:
- Verificación de cero importaciones `android.*` en `core/src`.
- Compilación de `lienzo-core.jar` + ejecución de `CoreTestRunner` en JVM de escritorio.
- Verificación de paridad de claves entre `android/res/values/strings.xml` y `android/res/values-es/strings.xml`.
- Compilación de recursos (`aapt2`), generación de `R.java`, empaquetado de clases, `d8.jar --min-api 34`, `zipalign`, firma con `apksigner` y validación del APK final (`LienzoApp-v1.0.0.apk`).

Para pruebas solo del núcleo portable:

```powershell
powershell -ExecutionPolicy Bypass -File .\build-apk.ps1 -CoreOnly
```

## Instalación y Spike ADB en Lenovo Yoga Tab (USB)

1. Activar **Depuración USB** en la tablet y conectarla por cable USB.
2. Verificar conexión e instalar el APK:

```powershell
$adb = "C:\Users\PC WHITE WOLF\Documents\ChatGPT\project\.app-japones-work\android-sdk\adb\platform-tools\adb.exe"
& $adb devices
& $adb install -r .\LienzoApp-v1.0.0.apk
```

3. Capturar eventos crudos del doble toque de la Lenovo Tab Pen Pro (Spike ADB):

```powershell
& $adb shell getevent -lt
```

También puedes abrir **Ajustar pluma / Calibrar doble toque** dentro de LienzoApp para capturar automáticamente el `keyCode`/`scanCode` real y consultar el registro en vivo.

## Formato binario portable `.lienzo` (iOS-ready)

Cada paquete `.lienzo` es un contenedor ZIP estándar con:
- `manifest.json`: metadatos de libreta (`formatMajor`, `formatMinor`, `notebookId`, `title`, `pageOrder[]`, `coverTheme`, `coverTemplate`).
- `pages/<pageUuid>/meta.json`: plantilla, tamaño Kanji, tema y estado de cámara (`camX`, `camY`, `zoom` en `pt`).
- `pages/<pageUuid>/elements.bin`: binario *little-endian* IEEE-754 sin doble compresión:
  - Bytes `0..3`: magia ASCII `"LNZ1"`
  - Bytes `4..5`: `schemaVersion` (`uint16 = 1`)
  - Bytes `6..9`: `crc32` (`uint32` sobre todo el cuerpo TLV posterior)
  - Bloques TLV: `type (uint8)` + `length (uint32)` + `payload[length]`. Tipo `0x01` = `Stroke` (`UUID 16B`, `tool`, `colorMode`, `colorArgb`, `baseWidthPt`, `opacity`, `createdAtMs`, `originX/Y float64`, `pointCount uint32`, muestras `[dx float32, dy float32, pressure uint16, dtMs uint16]`). Bloques futuros desconocidos se omiten por `length`.
