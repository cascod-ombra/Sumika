package android.app;

import android.content.ContextWrapper;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

/** Extensions carry one to open links on Android. Nothing starts it here. */
public class Activity extends ContextWrapper {
    private Intent intent = new Intent();

    public Activity() { super(null); }

    protected void onCreate(Bundle state) {}

    public Intent getIntent() { return intent; }

    public void setIntent(Intent intent) { this.intent = intent; }

    public Application getApplication() { return null; }

    public boolean isFinishing() { return true; }

    public boolean isDestroyed() { return true; }

    public void finish() {}

    public void runOnUiThread(Runnable r) { new Handler(Looper.getMainLooper()).post(r); }
}
