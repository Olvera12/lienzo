package mx.lienzo.core.model;

/**
 * Rectángulo delimitador en coordenadas de mundo de doble precisión (unidades: pt).
 * Permite operar sin degradación numérica lejos del origen en un lienzo infinito.
 */
public final class Rect2D {

    public double minX;
    public double minY;
    public double maxX;
    public double maxY;

    public Rect2D(double minX, double minY, double maxX, double maxY) {
        this.minX = minX;
        this.minY = minY;
        this.maxX = maxX;
        this.maxY = maxY;
    }

    public static Rect2D empty() {
        return new Rect2D(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY);
    }

    public boolean isEmpty() {
        return minX > maxX || minY > maxY;
    }

    public double width() {
        return isEmpty() ? 0.0 : (maxX - minX);
    }

    public double height() {
        return isEmpty() ? 0.0 : (maxY - minY);
    }

    public double centerX() {
        return (minX + maxX) * 0.5;
    }

    public double centerY() {
        return (minY + maxY) * 0.5;
    }

    public boolean intersects(Rect2D other) {
        if (isEmpty() || other == null || other.isEmpty()) {
            return false;
        }
        return this.minX <= other.maxX && this.maxX >= other.minX
                && this.minY <= other.maxY && this.maxY >= other.minY;
    }

    public boolean contains(double x, double y) {
        return !isEmpty() && x >= minX && x <= maxX && y >= minY && y <= maxY;
    }

    public void unionInPlace(Rect2D other) {
        if (other == null || other.isEmpty()) {
            return;
        }
        if (other.minX < minX) minX = other.minX;
        if (other.minY < minY) minY = other.minY;
        if (other.maxX > maxX) maxX = other.maxX;
        if (other.maxY > maxY) maxY = other.maxY;
    }

    public void includePoint(double x, double y) {
        if (x < minX) minX = x;
        if (y < minY) minY = y;
        if (x > maxX) maxX = x;
        if (y > maxY) maxY = y;
    }

    public Rect2D inflated(double margin) {
        if (isEmpty()) {
            return empty();
        }
        return new Rect2D(minX - margin, minY - margin, maxX + margin, maxY + margin);
    }

    public Rect2D copy() {
        return new Rect2D(minX, minY, maxX, maxY);
    }
}
