package mx.lienzo.core.geometry;

import mx.lienzo.core.model.Enums;
import mx.lienzo.core.model.Stroke;

/**
 * Generador de cinta poligonal cerrada de ancho variable estilo Lenovo Notepad.
 * Produce vértices en coordenadas locales al origen del trazo (originX, originY)
 * para ser renderizados con Paint.Style.FILL y Path.FillType.WINDING (evitando
 * huecos en auto-intersecciones y eliminando la necesidad de saveLayerAlpha por trazo).
 */
public final class StrokeMesher {

    /** Contenedor reutilizable de contorno cerrado (sin asignaciones en estado estacionario). */
    public static final class RibbonMesh {
        public float[] x = new float[512];
        public float[] y = new float[512];
        public int count = 0;
        public boolean isSingleDot = false;
        public float dotX = 0f;
        public float dotY = 0f;
        public float dotRadius = 1f;

        public void reset() {
            count = 0;
            isSingleDot = false;
        }

        void ensureCapacity(int needed) {
            if (needed <= x.length) return;
            int cap = x.length;
            while (cap < needed) {
                cap *= 2;
            }
            float[] nx = new float[cap];
            float[] ny = new float[cap];
            System.arraycopy(x, 0, nx, 0, count);
            System.arraycopy(y, 0, ny, 0, count);
            x = nx;
            y = ny;
        }

        void add(float px, float py) {
            if (!Float.isFinite(px) || !Float.isFinite(py)) return;
            ensureCapacity(count + 1);
            x[count] = px;
            y[count] = py;
            count++;
        }
    }

    // Constantes geométricas calibradas para escritura manuscrita general y Kanji a 144 Hz (M1b).
    private static final float FILTER_ALPHA_POS = 0.48f;
    private static final float FILTER_ALPHA_PRESSURE = 0.48f;
    private static final float VEL_MIN_PT_PER_SEC = 240.0f;
    private static final float VEL_MAX_PT_PER_SEC = 2800.0f;
    private static final float VEL_MIN_FACTOR = 0.86f;
    private static final float MAX_RADIUS_SLOPE = 0.72f;
    // 14 segmentos por tapa semicircular eliminan facetas poligonales en trazos gruesos (>= 10 pt).
    private static final int CAP_SEGMENTS = 14;

    // Arreglos de trabajo reutilizables por instancia (cero asignaciones por frame en estado estacionario).
    private float[] sx = new float[512];
    private float[] sy = new float[512];
    private float[] sr = new float[512];
    private float[] cxScratch = new float[1024];
    private float[] cyScratch = new float[1024];
    private float[] crScratch = new float[1024];
    private float[] segTx = new float[512];
    private float[] segTy = new float[512];

    /**
     * Genera la malla local para un trazo sellado completo.
     */
    public void buildMesh(Stroke stroke, RibbonMesh out) {
        buildMesh(stroke.dx, stroke.dy, stroke.pressure, stroke.dtMs, stroke.pointCount(),
                stroke.baseWidthPt, stroke.tool, out);
    }

    /**
     * Genera la malla local a partir de arreglos primitivos (compartido con LiveStrokeBuffer).
     */
    public void buildMesh(
            float[] dx,
            float[] dy,
            float[] pressure,
            int[] dtMs,
            int pointCount,
            float baseWidthPt,
            Enums.ToolType tool,
            RibbonMesh out) {
        out.reset();
        if (pointCount <= 0) {
            return;
        }

        float baseRadius = Math.max(0.25f, baseWidthPt * 0.5f);
        boolean isHighlighter = (tool == Enums.ToolType.HIGHLIGHTER);
        boolean isPencil = (tool == Enums.ToolType.PENCIL);

        if (pointCount == 1) {
            float p0 = clampPressure(pressure[0]);
            float r0 = isHighlighter ? baseRadius
                    : (isPencil ? computePencilRadius(baseRadius, p0, 0f) : computePenRadius(baseRadius, p0, 0f));
            out.isSingleDot = true;
            out.dotX = dx[0];
            out.dotY = dy[0];
            out.dotRadius = Math.max(0.35f, r0);
            return;
        }

        // Paso 1: Filtrado exponencial de temblor + remuestreo fino (evita facetas en curvas gruesas).
        float minStep = Math.max(0.35f, Math.min(1.40f, baseWidthPt * 0.10f));
        float minStepSq = minStep * minStep;

        ensureWorkCapacity(pointCount * 2 + 16);

        float fx = dx[0];
        float fy = dy[0];
        float fp = clampPressure(pressure[0]);
        float smoothVel = 0f;

        int n = 0;
        sx[n] = fx;
        sy[n] = fy;
        sr[n] = isHighlighter ? baseRadius
                : (isPencil ? computePencilRadius(baseRadius, fp, 0f) : computePenRadius(baseRadius, fp, 0f));
        n++;

        for (int i = 1; i < pointCount; i++) {
            float rawX = dx[i];
            float rawY = dy[i];
            float rawP = clampPressure(pressure[i]);

            // Preservar esquinas geométricas y cierres exactos (evita redondear cuadrados/triángulos
            // y elimina el hueco al cerrar polígonos de Smart Shapes).
            float alphaPos = FILTER_ALPHA_POS;
            if (i == pointCount - 1) {
                alphaPos = 1.0f;
            } else {
                float p1x = rawX - dx[i - 1];
                float p1y = rawY - dy[i - 1];
                float p2x = dx[i + 1] - rawX;
                float p2y = dy[i + 1] - rawY;
                float l1 = (float) Math.hypot(p1x, p1y);
                float l2 = (float) Math.hypot(p2x, p2y);
                if (l1 > 1e-3f && l2 > 1e-3f) {
                    float rawDot = (p1x * p2x + p1y * p2y) / (l1 * l2);
                    if (rawDot < 0.55f || l1 > Math.max(8.0f, baseWidthPt * 3.5f)) {
                        alphaPos = 1.0f;
                    }
                }
            }
            float nextX = fx + alphaPos * (rawX - fx);
            float nextY = fy + alphaPos * (rawY - fy);
            float nextP = fp + FILTER_ALPHA_PRESSURE * (rawP - fp);

            float ddx = nextX - sx[n - 1];
            float ddy = nextY - sy[n - 1];
            float distSq = ddx * ddx + ddy * ddy;

            if (distSq < minStepSq && i < pointCount - 1) {
                fx = nextX;
                fy = nextY;
                fp = nextP;
                continue;
            }

            float dist = (float) Math.sqrt(distSq);
            float dtSec = Math.max(0.002f, Math.min(0.25f, dtMs[i] / 1000.0f));
            float instVel = dist / dtSec;
            smoothVel = smoothVel * 0.70f + instVel * 0.30f;

            float targetR = isHighlighter ? baseRadius
                    : (isPencil ? computePencilRadius(baseRadius, nextP, smoothVel) : computePenRadius(baseRadius, nextP, smoothVel));

            // Límite de derivada de radio para impedir que la envolvente forme lazos invertidos ("moños").
            float prevR = sr[n - 1];
            float maxDeltaR = Math.max(0.15f, MAX_RADIUS_SLOPE * dist);
            if (targetR > prevR + maxDeltaR) targetR = prevR + maxDeltaR;
            if (targetR < prevR - maxDeltaR) targetR = prevR - maxDeltaR;

            ensureWorkCapacity(n + 2);
            sx[n] = nextX;
            sy[n] = nextY;
            sr[n] = targetR;
            n++;

            fx = nextX;
            fy = nextY;
            fp = nextP;
        }

        if (n < 2) {
            out.isSingleDot = true;
            out.dotX = sx[0];
            out.dotY = sy[0];
            out.dotRadius = Math.max(0.35f, sr[0]);
            return;
        }

        // Paso 2: Afinado sutil en entradas y salidas (caligráfico en Pluma, más suave en Lápiz grafito).
        if (!isHighlighter && n >= 4) {
            if (isPencil) {
                sr[0] = Math.max(baseRadius * 0.42f, sr[0] * 0.82f);
                sr[n - 1] = Math.max(baseRadius * 0.38f, sr[n - 1] * 0.76f);
            } else {
                sr[0] = Math.max(baseRadius * 0.28f, sr[0] * 0.68f);
                sr[1] = Math.max(baseRadius * 0.32f, sr[1] * 0.88f);
                sr[n - 1] = Math.max(baseRadius * 0.22f, sr[n - 1] * 0.55f);
                sr[n - 2] = Math.max(baseRadius * 0.30f, sr[n - 2] * 0.82f);
            }
        }

        // Paso 3: Subdivisión Chaikin preservando esquinas agudas (Smart Shapes y ángulos ore/hane en Kanji).
        int sn = n;
        if (n >= 3) {
            int neededChaikin = n * 2 + 4;
            ensureWorkCapacity(neededChaikin);
            float[] cx = cxScratch;
            float[] cy = cyScratch;
            float[] cr = crScratch;
            int k = 0;
            cx[k] = sx[0];
            cy[k] = sy[0];
            cr[k] = sr[0];
            k++;
            for (int i = 1; i < n - 1; i++) {
                float u1x = sx[i] - sx[i - 1];
                float u1y = sy[i] - sy[i - 1];
                float u2x = sx[i + 1] - sx[i];
                float u2y = sy[i + 1] - sy[i];
                float l1 = (float) Math.hypot(u1x, u1y);
                float l2 = (float) Math.hypot(u2x, u2y);
                boolean sharpCorner = false;
                if (l1 > 1e-3f && l2 > 1e-3f) {
                    float dot = (u1x * u2x + u1y * u2y) / (l1 * l2);
                    sharpCorner = (dot < 0.28f); // Ángulo > ~74°: conservar esquina viva sin redondear.
                }
                if (sharpCorner) {
                    cx[k] = sx[i];
                    cy[k] = sy[i];
                    cr[k] = sr[i];
                    k++;
                } else {
                    cx[k] = 0.25f * sx[i - 1] + 0.75f * sx[i];
                    cy[k] = 0.25f * sy[i - 1] + 0.75f * sy[i];
                    cr[k] = 0.25f * sr[i - 1] + 0.75f * sr[i];
                    k++;
                    cx[k] = 0.75f * sx[i] + 0.25f * sx[i + 1];
                    cy[k] = 0.75f * sy[i] + 0.25f * sy[i + 1];
                    cr[k] = 0.75f * sr[i] + 0.25f * sr[i + 1];
                    k++;
                }
            }
            cx[k] = sx[n - 1];
            cy[k] = sy[n - 1];
            cr[k] = sr[n - 1];
            k++;
            ensureWorkCapacity(k + 4);
            System.arraycopy(cx, 0, sx, 0, k);
            System.arraycopy(cy, 0, sy, 0, k);
            System.arraycopy(cr, 0, sr, 0, k);
            sn = k;
        }

        // Paso 4: Calcular tangentes unitarias por segmento (i -> i+1) para uniones circulares limpias.
        int segCount = sn - 1;
        ensureWorkCapacity(sn + 4);
        float fallbackTx = 1f;
        float fallbackTy = 0f;
        for (int i = 0; i < segCount; i++) {
            float ddx = sx[i + 1] - sx[i];
            float ddy = sy[i + 1] - sy[i];
            float len = (float) Math.hypot(ddx, ddy);
            if (len > 1e-4f) {
                fallbackTx = ddx / len;
                fallbackTy = ddy / len;
            }
            segTx[i] = fallbackTx;
            segTy[i] = fallbackTy;
        }

        // Paso 5: Ensamble del contorno cerrado con uniones circulares reales en curvas y esquinas gruesas
        // (elimina bordes cuadrados, pellizcos y saltos toscos en trazos gruesos).
        out.ensureCapacity(sn * 4 + CAP_SEGMENTS * 2 + 16);

        // 5a. Borde izquierdo (normal positiva n = (-ty, tx)) avanzando de 0 a sn-1.
        out.add(sx[0] - segTy[0] * sr[0], sy[0] + segTx[0] * sr[0]);
        for (int i = 1; i < sn - 1; i++) {
            float t1x = segTx[i - 1], t1y = segTy[i - 1];
            float t2x = segTx[i], t2y = segTy[i];
            float n1x = -t1y, n1y = t1x;
            float n2x = -t2y, n2y = t2x;
            float r = sr[i];
            float dot = Math.max(-1f, Math.min(1f, t1x * t2x + t1y * t2y));
            float cross = t1x * t2y - t1y * t2x;

            if (cross < -0.02f && dot < 0.985f) {
                // Giro hacia la izquierda (en pantalla +Y abajo): el borde +n es el lado EXTERIOR -> arco circular suave.
                float theta = (float) Math.acos(dot);
                int steps = Math.max(2, Math.min(CAP_SEGMENTS, (int) Math.ceil(theta / (Math.PI / CAP_SEGMENTS))));
                float startAng = (float) Math.atan2(n1y, n1x);
                for (int k = 0; k <= steps; k++) {
                    float a = startAng - theta * (k / (float) steps);
                    out.add(sx[i] + (float) Math.cos(a) * r, sy[i] + (float) Math.sin(a) * r);
                }
            } else {
                // Lado interior o segmento casi colineal: bisectriz normalizada sin picos ni aplastamiento.
                float bx = n1x + n2x;
                float by = n1y + n2y;
                float bl = (float) Math.hypot(bx, by);
                if (bl > 1e-3f) {
                    bx /= bl;
                    by /= bl;
                    out.add(sx[i] + bx * r, sy[i] + by * r);
                } else {
                    out.add(sx[i] + n1x * r, sy[i] + n1y * r);
                }
            }
        }
        float endNx = -segTy[segCount - 1];
        float endNy = segTx[segCount - 1];
        float endR = sr[sn - 1];
        out.add(sx[sn - 1] + endNx * endR, sy[sn - 1] + endNy * endR);

        // 5b. Tapa semicircular suave (14 segmentos) al final del trazo.
        float endAngle = (float) Math.atan2(endNy, endNx);
        for (int c = 1; c < CAP_SEGMENTS; c++) {
            float a = endAngle - (float) (Math.PI * c / CAP_SEGMENTS);
            out.add(sx[sn - 1] + (float) Math.cos(a) * endR, sy[sn - 1] + (float) Math.sin(a) * endR);
        }

        // 5c. Borde derecho (normal negativa -n = (ty, -tx)) regresando de sn-1 a 0.
        out.add(sx[sn - 1] - endNx * endR, sy[sn - 1] - endNy * endR);
        for (int i = sn - 2; i >= 1; i--) {
            float t1x = segTx[i - 1], t1y = segTy[i - 1];
            float t2x = segTx[i], t2y = segTy[i];
            float rn1x = t1y, rn1y = -t1x;
            float rn2x = t2y, rn2y = -t2x;
            float r = sr[i];
            float dot = Math.max(-1f, Math.min(1f, t1x * t2x + t1y * t2y));
            float cross = t1x * t2y - t1y * t2x;

            if (cross > 0.02f && dot < 0.985f) {
                // Giro hacia la derecha (en pantalla +Y abajo): el borde -n es el lado EXTERIOR -> arco circular suave.
                float theta = (float) Math.acos(dot);
                int steps = Math.max(2, Math.min(CAP_SEGMENTS, (int) Math.ceil(theta / (Math.PI / CAP_SEGMENTS))));
                float startAng = (float) Math.atan2(rn2y, rn2x);
                for (int k = 0; k <= steps; k++) {
                    float a = startAng - theta * (k / (float) steps);
                    out.add(sx[i] + (float) Math.cos(a) * r, sy[i] + (float) Math.sin(a) * r);
                }
            } else {
                float bx = rn1x + rn2x;
                float by = rn1y + rn2y;
                float bl = (float) Math.hypot(bx, by);
                if (bl > 1e-3f) {
                    bx /= bl;
                    by /= bl;
                    out.add(sx[i] + bx * r, sy[i] + by * r);
                } else {
                    out.add(sx[i] + rn2x * r, sy[i] + rn2y * r);
                }
            }
        }
        float startRNx = segTy[0];
        float startRNy = -segTx[0];
        float startR = sr[0];
        out.add(sx[0] + startRNx * startR, sy[0] + startRNy * startR);

        // 5d. Tapa semicircular suave (14 segmentos) al inicio del trazo.
        float startAngle = (float) Math.atan2(startRNy, startRNx);
        for (int c = 1; c < CAP_SEGMENTS; c++) {
            float a = startAngle - (float) (Math.PI * c / CAP_SEGMENTS);
            out.add(sx[0] + (float) Math.cos(a) * startR, sy[0] + (float) Math.sin(a) * startR);
        }
    }

    /**
     * Modula el radio de la Pluma combinando presión normalizada y velocidad suavizada (M1b).
     * Calibrado para escritura diaria y Kanji: consistente en presión media (~0.90×–0.96×) con
     * engrosamiento claro pero menos exagerado que v1.0.1 (techo 1.46× en lugar de 1.68×).
     */
    private static float computePenRadius(float baseRadius, float pressure, float speedPtPerSec) {
        float pNorm = Math.max(0f, Math.min(1f, (pressure - 0.03f) / 0.97f));
        float pFactor = 0.38f + 1.08f * (float) Math.pow(pNorm, 1.05);
        float tVel = (speedPtPerSec - VEL_MIN_PT_PER_SEC) / (VEL_MAX_PT_PER_SEC - VEL_MIN_PT_PER_SEC);
        float clampedVel = Math.max(0f, Math.min(1f, tVel));
        float velFactor = 1.0f - clampedVel * (1.0f - VEL_MIN_FACTOR);
        float r = baseRadius * pFactor * velFactor;
        float rMin = Math.max(0.25f, baseRadius * 0.36f);
        float rMax = baseRadius * 1.46f;
        return Math.max(rMin, Math.min(rMax, r));
    }

    /**
     * Modula el radio del Lápiz grafito (v1.1-B): respuesta más lineal y controlada que la Pluma
     * para sombreado y boceto, manteniendo el grano estable.
     */
    private static float computePencilRadius(float baseRadius, float pressure, float speedPtPerSec) {
        float pNorm = Math.max(0f, Math.min(1f, (pressure - 0.03f) / 0.97f));
        float pFactor = 0.50f + 0.78f * (float) Math.pow(pNorm, 0.90);
        float tVel = (speedPtPerSec - VEL_MIN_PT_PER_SEC) / (VEL_MAX_PT_PER_SEC - VEL_MIN_PT_PER_SEC);
        float clampedVel = Math.max(0f, Math.min(1f, tVel));
        float velFactor = 1.0f - clampedVel * 0.12f; // [0.88 .. 1.00]
        float r = baseRadius * pFactor * velFactor;
        return Math.max(Math.max(0.35f, baseRadius * 0.45f), Math.min(baseRadius * 1.28f, r));
    }

    /** Presión media del trazo (usada para elegir el nivel de grano de grafito del Lápiz). */
    public static float computeMeanPressure(Stroke stroke) {
        if (stroke == null || stroke.pointCount() == 0) return 0.55f;
        double sum = 0.0;
        int n = stroke.pointCount();
        for (int i = 0; i < n; i++) {
            sum += stroke.pressure[i];
        }
        return (float) (sum / n);
    }

    private static float clampPressure(float p) {
        // Solo sustituir valores no finitos o negativos; conservar p == 0.0 real del lápiz para evitar gotas gruesas.
        if (!Float.isFinite(p) || p < 0.0f) {
            return 0.55f;
        }
        return Math.min(1.0f, p);
    }

    private void ensureWorkCapacity(int needed) {
        if (needed <= sx.length && needed <= cxScratch.length) return;
        if (needed > sx.length) {
            int cap = sx.length;
            while (cap < needed) {
                cap *= 2;
            }
            sx = new float[cap];
            sy = new float[cap];
            sr = new float[cap];
            segTx = new float[cap];
            segTy = new float[cap];
        }
        if (needed > cxScratch.length) {
            int cap = cxScratch.length;
            while (cap < needed) {
                cap *= 2;
            }
            cxScratch = new float[cap];
            cyScratch = new float[cap];
            crScratch = new float[cap];
        }
    }
}
