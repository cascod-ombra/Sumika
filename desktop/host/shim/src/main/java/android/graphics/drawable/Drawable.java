package android.graphics.drawable;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Rect;

public abstract class Drawable {
    private final Rect bounds = new Rect();

    public abstract void draw(Canvas canvas);
    public abstract void setAlpha(int alpha);
    public abstract void setColorFilter(ColorFilter filter);
    public abstract int getOpacity();

    public final Rect getBounds() { return bounds; }
    public void setBounds(int left, int top, int right, int bottom) { bounds.set(left, top, right, bottom); }
    public void setBounds(Rect r) { bounds.set(r); }
    public int getIntrinsicWidth() { return -1; }
    public int getIntrinsicHeight() { return -1; }
    public void invalidateSelf() {}
}
