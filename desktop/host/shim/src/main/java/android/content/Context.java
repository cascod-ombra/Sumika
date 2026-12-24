package android.content;

import android.content.res.Resources;
import java.io.File;

/** Desktop stand-in for Android's Context: only what extensions use. */
public abstract class Context {
    public static final int MODE_PRIVATE = 0;

    public abstract SharedPreferences getSharedPreferences(String name, int mode);

    public abstract File getCacheDir();

    public abstract File getFilesDir();

    public abstract String getPackageName();

    public Context getApplicationContext() { return this; }

    public File getCodeCacheDir() { return getCacheDir(); }

    public Resources getResources() { return Resources.getSystem(); }

    public ClassLoader getClassLoader() { return getClass().getClassLoader(); }

    public String getString(int id) { return ""; }

    public Object getSystemService(String name) { return null; }

    public void startActivity(Intent intent) {
        throw new ActivityNotFoundException("Other apps cannot be opened from an extension on Windows.");
    }
}
