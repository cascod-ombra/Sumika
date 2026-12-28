package android.app;

import android.content.Context;
import android.content.DialogInterface;
import android.view.View;
import android.view.Window;

public class Dialog implements DialogInterface {
    private final Context context;
    private final Window window = new Window();

    public Dialog(Context context) { this(context, 0); }

    public Dialog(Context context, int theme) { this.context = context; }

    public final Context getContext() { return context; }
    public Window getWindow() { return window; }
    public void setContentView(View view) {}
    public void setTitle(CharSequence title) {}
    public void setCancelable(boolean yes) {}
    public void setOnDismissListener(OnDismissListener listener) {}
    public void setOnCancelListener(OnCancelListener listener) {}
    public boolean isShowing() { return false; }

    public void show() {
        throw new UnsupportedOperationException("This extension wants to open a window of its own, which does not work on Windows yet.");
    }

    @Override
    public void cancel() {}

    @Override
    public void dismiss() {}
}
