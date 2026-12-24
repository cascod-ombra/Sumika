package android.app;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Bundle;

public class Application extends ContextWrapper {
    public Application() { super(null); }

    /** Desktop only: the host gives the application its real context. */
    public void attach(Context base) { attachBaseContext(base); }

    @Override
    public Context getApplicationContext() { return this; }

    /** There are no activities on the desktop, so nobody is ever called. */
    public void registerActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {}

    public void unregisterActivityLifecycleCallbacks(ActivityLifecycleCallbacks callback) {}

    public interface ActivityLifecycleCallbacks {
        void onActivityCreated(Activity activity, Bundle state);
        void onActivityStarted(Activity activity);
        void onActivityResumed(Activity activity);
        void onActivityPaused(Activity activity);
        void onActivityStopped(Activity activity);
        void onActivitySaveInstanceState(Activity activity, Bundle state);
        void onActivityDestroyed(Activity activity);
    }
}
