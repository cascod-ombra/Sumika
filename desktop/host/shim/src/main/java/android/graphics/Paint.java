package android.graphics;

import java.awt.BasicStroke;
import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.font.LineMetrics;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;

public class Paint {
    public static final int ANTI_ALIAS_FLAG = 1;
    public static final int FILTER_BITMAP_FLAG = 2;

    static final FontRenderContext TEXT = new FontRenderContext(null, true, true);

    public enum Style { FILL, STROKE, FILL_AND_STROKE }

    /** In the order of BasicStroke's constants. */
    public enum Cap { BUTT, ROUND, SQUARE }

    public enum Join {
        MITER(BasicStroke.JOIN_MITER), ROUND(BasicStroke.JOIN_ROUND), BEVEL(BasicStroke.JOIN_BEVEL);

        final int awt;

        Join(int awt) { this.awt = awt; }
    }

    public enum Align { LEFT, CENTER, RIGHT }

    private int color = 0xFF000000;
    private int flags;
    private Style style = Style.FILL;
    private Cap cap = Cap.BUTT;
    private Join join = Join.MITER;
    private Align align = Align.LEFT;
    private float strokeWidth;
    private float textSize = 12f;
    private float textScaleX = 1f;
    private Typeface typeface = Typeface.DEFAULT;
    private ColorFilter colorFilter;

    public Paint() {}

    public Paint(int flags) { this.flags = flags; }

    public Paint(Paint p) { set(p); }

    public void set(Paint p) {
        color = p.color;
        flags = p.flags;
        style = p.style;
        cap = p.cap;
        join = p.join;
        align = p.align;
        strokeWidth = p.strokeWidth;
        textSize = p.textSize;
        textScaleX = p.textScaleX;
        typeface = p.typeface;
        colorFilter = p.colorFilter;
    }

    private void flag(int f, boolean on) { flags = on ? flags | f : flags & ~f; }

    public int getColor() { return color; }
    public void setColor(int c) { color = c; }
    public int getAlpha() { return color >>> 24; }
    public void setAlpha(int a) { color = (color & 0xFFFFFF) | (a & 0xFF) << 24; }
    public boolean isAntiAlias() { return (flags & ANTI_ALIAS_FLAG) != 0; }
    public void setAntiAlias(boolean on) { flag(ANTI_ALIAS_FLAG, on); }
    public boolean isFilterBitmap() { return (flags & FILTER_BITMAP_FLAG) != 0; }
    public void setFilterBitmap(boolean on) { flag(FILTER_BITMAP_FLAG, on); }
    public void setDither(boolean on) {}
    public Style getStyle() { return style; }
    public void setStyle(Style s) { style = s; }
    public Cap getStrokeCap() { return cap; }
    public void setStrokeCap(Cap c) { cap = c; }
    public Join getStrokeJoin() { return join; }
    public void setStrokeJoin(Join j) { join = j; }
    public float getStrokeWidth() { return strokeWidth; }
    public void setStrokeWidth(float w) { strokeWidth = Math.max(0, w); }
    public Align getTextAlign() { return align; }
    public void setTextAlign(Align a) { align = a; }
    public float getTextSize() { return textSize; }
    public void setTextSize(float s) { textSize = s; }
    public float getTextScaleX() { return textScaleX; }
    public void setTextScaleX(float s) { textScaleX = s; }
    public Typeface getTypeface() { return typeface; }
    public Typeface setTypeface(Typeface t) { typeface = t == null ? Typeface.DEFAULT : t; return t; }
    public ColorFilter getColorFilter() { return colorFilter; }

    /** Kept but not applied: no filter exists here. */
    public ColorFilter setColorFilter(ColorFilter f) { colorFilter = f; return f; }

    Font font() {
        Font f = typeface.font.deriveFont(textSize);
        return textScaleX == 1f ? f : f.deriveFont(AffineTransform.getScaleInstance(textScaleX, 1));
    }

    public float measureText(String text) {
        return text.isEmpty() ? 0f : new TextLayout(text, font(), TEXT).getAdvance();
    }

    public float measureText(CharSequence text, int start, int end) {
        return measureText(text.subSequence(start, end).toString());
    }

    public boolean hasGlyph(String text) { return font().canDisplayUpTo(text) == -1; }

    private LineMetrics line() { return font().getLineMetrics("Ag", TEXT); }

    /** Negative, as on Android: up from the baseline. */
    public float ascent() { return -line().getAscent(); }

    public float descent() { return line().getDescent(); }

    public void getTextBounds(String text, int start, int end, Rect bounds) {
        String s = text.substring(start, end);
        if (s.isEmpty()) {
            bounds.set(0, 0, 0, 0);
            return;
        }
        java.awt.geom.Rectangle2D r = new TextLayout(s, font(), TEXT).getBounds();
        bounds.set((int) Math.floor(r.getMinX()), (int) Math.floor(r.getMinY()), (int) Math.ceil(r.getMaxX()), (int) Math.ceil(r.getMaxY()));
    }
}
