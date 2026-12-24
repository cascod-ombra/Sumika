package android.view;

import android.graphics.drawable.Drawable;

public class Window {
    private WindowManager.LayoutParams attributes = new WindowManager.LayoutParams();

    public final WindowManager.LayoutParams getAttributes() { return attributes; }
    public void setAttributes(WindowManager.LayoutParams a) { attributes = a; }
    public void setBackgroundDrawable(Drawable d) {}
    public void addFlags(int flags) {}
    public void clearFlags(int flags) {}
    public void setLayout(int width, int height) {}
    public void setDimAmount(float amount) {}
}
