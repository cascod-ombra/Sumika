package androidx.preference;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * One line of an extension's settings. Extensions describe their settings with these classes; the app
 * draws them itself. Inside a screen, a value is kept in the preferences of the source.
 */
public class Preference {
    private final Context context;
    private String key;
    private CharSequence title;
    private CharSequence summary;
    private Object defaultValue;
    private boolean enabled = true;
    private boolean visible = true;
    private boolean persistent = true;
    private SharedPreferences store;
    private OnPreferenceChangeListener onChange;
    private OnPreferenceClickListener onClick;

    public Preference(Context context) { this.context = context; }

    public Context getContext() { return context; }
    public String getKey() { return key; }
    public void setKey(String k) { key = k; }
    public CharSequence getTitle() { return title; }
    public void setTitle(CharSequence t) { title = t; }
    public CharSequence getSummary() { return summary; }
    public void setSummary(CharSequence s) { summary = s; }
    public Object getDefaultValue() { return defaultValue; }
    public void setDefaultValue(Object v) { defaultValue = v; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean yes) { enabled = yes; }
    public final boolean isVisible() { return visible; }
    public final void setVisible(boolean yes) { visible = yes; }
    public void setPersistent(boolean yes) { persistent = yes; }
    public void setIconSpaceReserved(boolean yes) {}
    public void setSingleLineTitle(boolean yes) {}
    public void setDependency(String key) {}
    public SharedPreferences getSharedPreferences() { return store; }
    public OnPreferenceChangeListener getOnPreferenceChangeListener() { return onChange; }
    public void setOnPreferenceChangeListener(OnPreferenceChangeListener l) { onChange = l; }
    public OnPreferenceClickListener getOnPreferenceClickListener() { return onClick; }
    public void setOnPreferenceClickListener(OnPreferenceClickListener l) { onClick = l; }

    /** Whether the extension accepts the new value. */
    public boolean callChangeListener(Object v) { return onChange == null || onChange.onPreferenceChange(this, v); }

    /** Enters a screen: from now on the value is the one kept, or else the default. */
    void attach(SharedPreferences store) {
        this.store = store;
        if (store == null) return;
        Object kept = key == null ? null : store.getAll().get(key);
        if (kept == null && defaultValue == null) return; // what the extension set by itself stays
        try {
            restore(kept != null ? kept : defaultValue);
        } catch (ClassCastException e) {
            // Kept by an older version of the extension with another kind of value.
            restore(defaultValue);
        }
    }

    /** Takes a value without keeping it again. */
    void restore(Object v) {}

    void keep(java.util.function.BiConsumer<SharedPreferences.Editor, String> how) {
        if (store == null || key == null || !persistent) return;
        SharedPreferences.Editor e = store.edit();
        how.accept(e, key);
        e.apply();
    }

    public interface OnPreferenceChangeListener { boolean onPreferenceChange(Preference preference, Object newValue); }

    public interface OnPreferenceClickListener { boolean onPreferenceClick(Preference preference); }
}
