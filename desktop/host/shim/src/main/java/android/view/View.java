package android.view;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

/** There is no Android screen here: views keep nothing and show nothing. */
public class View {
    public static final int VISIBLE = 0;
    public static final int INVISIBLE = 4;
    public static final int GONE = 8;

    private final Context context;
    private boolean enabled = true;
    private int width;
    private int height;

    public View(Context context) { this.context = context; }

    public final Context getContext() { return context; }
    public <T extends View> T findViewById(int id) { return null; }
    public View getRootView() { return this; }
    public final ViewParent getParent() { return null; }
    public boolean post(Runnable r) { return new Handler(Looper.getMainLooper()).post(r); }
    public boolean postDelayed(Runnable r, long delay) { return new Handler(Looper.getMainLooper()).postDelayed(r, delay); }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean yes) { enabled = yes; }
    public void setVisibility(int v) {}
    public void setLayoutParams(ViewGroup.LayoutParams p) {}
    public void setBackgroundColor(int color) {}
    public void setImportantForAccessibility(int mode) {}
    public void setContentDescription(CharSequence text) {}
    public void setOnClickListener(OnClickListener l) {}
    public void setTranslationX(float x) {}
    public void setTranslationY(float y) {}
    public void setPadding(int left, int top, int right, int bottom) {}
    public void setPaddingRelative(int start, int top, int end, int bottom) {}
    public int getPaddingTop() { return 0; }
    public int getPaddingBottom() { return 0; }
    public int getPaddingStart() { return 0; }
    public int getPaddingEnd() { return 0; }
    public final int getWidth() { return width; }
    public final int getHeight() { return height; }
    public final void measure(int width, int height) {}
    public void layout(int left, int top, int right, int bottom) {
        width = right - left;
        height = bottom - top;
    }
    public void invalidate() {}

    public interface OnClickListener { void onClick(View v); }

    public static class MeasureSpec {
        public static final int UNSPECIFIED = 0;
        public static final int EXACTLY = 1 << 30;
        public static final int AT_MOST = 2 << 30;

        public static int makeMeasureSpec(int size, int mode) { return size & 0x3FFFFFFF | mode; }
    }
}
