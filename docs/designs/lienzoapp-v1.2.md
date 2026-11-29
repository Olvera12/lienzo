# LienzoApp (v1.2 — Pulido Visual, Biblioteca Panels, Onboarding y Soporte Huawei MatePad Pro 12.x)

* **Author:** Olvera12
* **Status:** Implemented & Installed on TB710FU (`LienzoApp-v1.2.0.apk`, `180.6 KB`, `minSdk=31`/`targetSdk=35`, `16/16` pruebas JVM, `153` cadenas ES/EN, arranque frío `180 ms`, `PID 19935`, `0` errores)
* **Date:** 2026-11-29
* **Baseline:** [lienzoapp-mvp-v1.md](./lienzoapp-mvp-v1.md) (`v1.0`) y [lienzoapp-v1.1.md](./lienzoapp-v1.1.md) (`v1.1.0` verificado en `TB710FU`)

---

## Overview

**LienzoApp v1.2** cierra la app completa para uso diario puliendo la experiencia visual, la biblioteca de libretas estilo **Panels** con portadas personalizables (foto del dispositivo o portada dibujada), el tour visual inicial de atajos (no interactivo, estilo fotos/diagramas con texto mínimo) y la compatibilidad nativa multi-tablet para **Lenovo Yoga Tab (`TB710FU`)** y **Huawei MatePad Pro 12.x (HarmonyOS 4.x + M-Pencil 3.ª gen)**.

---

## Goals (Delta v1.2)

1. **G18 — Compatibilidad Huawei MatePad Pro 12.x + M-Pencil (`minSdk=31`, `targetSdk=35`):**
   - Bajar `minSdkVersion` de `34` a **`31`** (compatible con HarmonyOS 4.x sobre Android 12) manteniendo `targetSdk=35` y compilación directa sin Gradle ni AndroidX.
   - Proteger con `Build.VERSION.SDK_INT` las APIs nuevas: `MotionPredictor` (`>= 34`), `LocaleManager` (`>= 33`), `OnBackInvokedDispatcher` (`>= 33`, fallback `onBackPressed()`), `setAutoHandwritingEnabled` (`>= 34`), `setRequestedFrameRate` (`>= 35`) y `createOnDeviceSpeechRecognizer` (`>= 31`).
   - Ampliar `StylusBridge` para reconocer señales de doble toque del **HUAWEI M-Pencil** junto con la Lenovo Tab Pen Pro y el Calibrador de 1 paso.
2. **G19 — Idioma ES/EN automático y oculto en Ajustes / `⋯`:**
   - El idioma sigue automáticamente el del dispositivo (`values/` y `values-es/`).
   - Quitar el botón suelto `ES/EN` de la pantalla de inicio y mover el selector manual al menú `⋯` / Ajustes (tanto en Biblioteca como en Lienzo).
3. **G20 — Iconografía vectorial limpia (dibujitos en lugar de puro texto):**
   - **Píldora SAO (`HudPillView`):** eliminar el texto `"SAO"`; dibujar siempre el **ícono vectorial de la herramienta activa** (Pluma, Lápiz, Resaltador, Lazo o **dibujo de Borrador** con micro-punto/badge discreto para Precisión vs Trazo, no solo `"Prec."`).
   - **Barra superior dentro de libretas:** sustituir texto redundante por **iconos vectoriales nítidos** (micrófono para Voz, figuras geométricas para Formas, candado/pluma para Solo lápiz, hoja para Plantilla, etc.).
   - **Biblioteca (menú de inicio):** añadir iconos vectoriales a los botones de acción (nueva libreta, importar `.lienzo`, menú `⋯` con Idioma, Calibrador y Ver Tour).
4. **G21 — Biblioteca estilo *Panels* (iOS) + Portadas de Libreta:**
   - Cuadrícula visual de portadas verticales (proporción `3:4`, sombra/borde cálido sutil, título limpio debajo, cero saturación de texto).
   - **3 estados de portada por libreta** (persistidos en `cover.jpg` dentro de la carpeta de la libreta + metadato `"coverMode"` en `manifest.json`, incluido en respaldos `.lienzo`):
     1. **Foto del dispositivo:** elegida vía Photo Picker / SAF (`Intent.ACTION_OPEN_DOCUMENT` `image/*`, cero permisos de almacenamiento, redimensionada a máx. `720 px` para bajo consumo de RAM).
     2. **Portada dibujada:** al crear una libreta nueva, la página 1 puede usarse como hoja libre de portada y capturarse automáticamente como miniatura de portada al volver a Biblioteca (o desde el menú de la libreta).
     3. **Sin portada (estilo carpeta limpia Panels):** si el usuario se brinca directo a escribir sin foto ni dibujo de portada, se muestra una carpeta/portada minimalista limpia (color de tema + patrón sutil, sin OCR).
5. **G22 — Tour guiado visual (Slides no interactivos al primer inicio):**
   - Pantalla de *slides* sin blur al abrir la app por primera vez (persistido en `HardwareProfile.KEY_ONBOARDING_SEEN`, reabrible desde `⋯ → Ver guía`).
   - **5–6 tarjetas visuales tipo foto/ilustración vectorial** (no interactivas, navegación por botones `Anterior / Siguiente / Empezar` + puntos indicadores) con explicación **breve y concisa** (1 título + 1–2 líneas máximo) en ES/EN cubriendo:
     1. Doble toque de pluma (Lenovo / Huawei) y Borrador de precisión dinámico.
     2. Menú SAO con punta quieta + vibración y 2 arcos continuos (auto-cambio).
     3. Píldora anclable a 4 esquinas o barra superior.
     4. Lápiz grafito, Smart Shapes (`Formas`) y Relleno (`2.0 s` / ColorDrop).
     5. Lazo, Dictado por voz y Biblioteca con portadas.

---

## Technical Plan (Delta v1.2)

| Área | Cambios exactos |
| --- | --- |
| **Compatibilidad API 31–35** | `AndroidManifest.xml` (`minSdkVersion="31"`, `versionCode="120"`, `versionName="1.2.0"`), `build-apk.ps1` (`d8 --min-api 31`), guards `Build.VERSION.SDK_INT` en `MainActivity` e `InfiniteCanvasView`. |
| **Iconografía vectorial** | Nueva utilidad ligera `VectorIcons.java` (dibujo puro en `Canvas`/`Drawable` sin PNGs externos ni dependencias) usada por `HudPillView`, `CanvasWorkspaceView` y `LibraryView`. |
| **Biblioteca Panels + Portadas** | `NotebookMeta.coverMode` (`NONE`, `PHOTO`, `DRAWN`), `cover.jpg` (máx. `720 px` JPEG 85 %) en `NotebookRepository` + empaquetado seguro en `.lienzo` ZIP, y rediseño de tarjetas `3:4` en `LibraryView`. |
| **Onboarding visual** | Nueva vista `OnboardingView.java` (sin blur, 5 slides con ilustraciones vectoriales dibujadas en `Canvas` mostrando cada interfaz y gesto + texto breve ES/EN). |
| **Verificación** | `CoreTestRunner` (15+ pruebas en verde), paridad ES/EN en `strings.xml`, `build-apk.ps1` (`d8 --min-api 31`, `zipalign`, `apksigner` v3) e instalación/prueba en `TB710FU`. |

---

*Drafted with EGM*
