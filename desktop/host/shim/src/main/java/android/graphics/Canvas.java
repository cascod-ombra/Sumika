package android.graphics;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayDeque;
import java.util.Deque;

public class Canvas {
    private final Bitmap bitmap;
    private final Graphics2D g;
    private final Deque<Object[]> saved = new ArrayDeque<>();

    public Canvas(Bitmap bitmap) {
        this.bitmap = bitmap;
        g = bitmap.image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
    }

    public int getWidth() { return bitmap.getWidth(); }
    public int getHeight() { return bitmap.getHeight(); }

    public int save() {
        saved.push(new Object[] {g.getTransform(), g.getClip()});
        return saved.size();
    }

    public void restore() {
        if (saved.isEmpty()) throw new IllegalStateException("restore without save");
        Object[] s = saved.pop();
        g.setTransform((AffineTransform) s[0]);
        g.setClip((Shape) s[1]);
    }

    public int getSaveCount() { return saved.size() + 1; }
    public void translate(float x, float y) { g.translate((double) x, (double) y); }
    public void scale(float x, float y) { g.scale(x, y); }
    public void rotate(float degrees) { g.rotate(Math.toRadians(degrees)); }
    public void rotate(float degrees, float x, float y) { g.rotate(Math.toRadians(degrees), x, y); }

    public boolean clipRect(int left, int top, int right, int bottom) {
        g.clip(new Rectangle2D.Float(left, top, right - left, bottom - top));
        return true;
    }

    public void drawColor(int color) {
        AffineTransform t = g.getTransform();
        g.setTransform(new AffineTransform());
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(new java.awt.Color(color, true));
        g.fillRect(0, 0, getWidth(), getHeight());
        g.setTransform(t);
    }

    public void drawBitmap(Bitmap b, float left, float top, Paint paint) {
        pictures(paint);
        g.drawImage(b.image, new AffineTransform(1, 0, 0, 1, left, top), null);
    }

    public void drawBitmap(Bitmap b, Rect src, Rect dst, Paint paint) {
        drawBitmap(b, src, new RectF(dst.left, dst.top, dst.right, dst.bottom), paint);
    }

    public void drawBitmap(Bitmap b, Rect src, RectF dst, Paint paint) {
        Rect whole = new Rect(0, 0, b.getWidth(), b.getHeight());
        Rect from = src == null ? whole : new Rect(src);
        if (from.isEmpty() || dst.isEmpty()) return;
        double sx = dst.width() / (double) from.width(), sy = dst.height() / (double) from.height();
        Rect inside = new Rect(from);
        // What falls outside the picture is not drawn, and the rest stays where it was.
        if (!inside.intersect(whole)) return;
        pictures(paint);
        AffineTransform t = new AffineTransform(sx, 0, 0, sy, dst.left + (inside.left - from.left) * sx, dst.top + (inside.top - from.top) * sy);
        g.drawImage(b.image.getSubimage(inside.left, inside.top, inside.width(), inside.height()), t, null);
    }

    private void pictures(Paint p) {
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, p == null ? 1f : p.getAlpha() / 255f));
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, p != null && p.isFilterBitmap()
            ? RenderingHints.VALUE_INTERPOLATION_BILINEAR : RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
    }

    private void shape(Shape s, Paint p) {
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(new java.awt.Color(p.getColor(), true));
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, p.isAntiAlias() ? RenderingHints.VALUE_ANTIALIAS_ON : RenderingHints.VALUE_ANTIALIAS_OFF);
        if (p.getStyle() != Paint.Style.STROKE) g.fill(s);
        if (p.getStyle() != Paint.Style.FILL) {
            g.setStroke(new BasicStroke(p.getStrokeWidth(), p.getStrokeCap().ordinal(), p.getStrokeJoin().awt));
            g.draw(s);
        }
    }

    public void drawRect(float left, float top, float right, float bottom, Paint p) {
        shape(new Rectangle2D.Float(left, top, right - left, bottom - top), p);
    }

    public void drawRect(Rect r, Paint p) { drawRect(r.left, r.top, r.right, r.bottom, p); }
    public void drawRect(RectF r, Paint p) { drawRect(r.left, r.top, r.right, r.bottom, p); }

    public void drawRoundRect(RectF r, float rx, float ry, Paint p) {
        shape(new RoundRectangle2D.Float(r.left, r.top, r.width(), r.height(), rx * 2, ry * 2), p);
    }

    public void drawCircle(float x, float y, float radius, Paint p) {
        shape(new Ellipse2D.Float(x - radius, y - radius, radius * 2, radius * 2), p);
    }

    public void drawLine(float x1, float y1, float x2, float y2, Paint p) {
        Paint line = new Paint(p);
        line.setStyle(Paint.Style.STROKE);
        shape(new Line2D.Float(x1, y1, x2, y2), line);
    }

    public void drawPath(Path path, Paint p) { shape(path.shape, p); }

    /** x and y are the left end of the baseline, as on Android. */
    public void drawText(String text, float x, float y, Paint p) {
        if (text.isEmpty()) return;
        TextLayout line = new TextLayout(text, p.font(), Paint.TEXT);
        float left = switch (p.getTextAlign()) {
            case LEFT -> x;
            case CENTER -> x - line.getAdvance() / 2;
            case RIGHT -> x - line.getAdvance();
        };
        shape(line.getOutline(AffineTransform.getTranslateInstance(left, y)), p);
    }
}
