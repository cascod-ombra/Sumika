package android.graphics.drawable;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;

public class ColorDrawable extends Drawable {
    private final Paint paint = new Paint();

    public ColorDrawable() { this(0); }

    public ColorDrawable(int color) { paint.setColor(color); }

    public int getColor() { return paint.getColor(); }

    @Override
    public void draw(Canvas canvas) { canvas.drawRect(getBounds(), paint); }

    @Override
    public void setAlpha(int alpha) { paint.setAlpha(alpha); }

    @Override
    public void setColorFilter(ColorFilter filter) {}

    @Override
    public int getOpacity() { return -3; }
}
