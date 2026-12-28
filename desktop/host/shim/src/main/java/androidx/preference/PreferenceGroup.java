package androidx.preference;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;

public abstract class PreferenceGroup extends Preference {
    private final List<Preference> children = new ArrayList<>();

    PreferenceGroup(Context context) { super(context); }

    public boolean addPreference(Preference p) {
        if (children.contains(p)) return true;
        p.attach(getSharedPreferences());
        return children.add(p);
    }

    @Override
    void attach(SharedPreferences store) {
        super.attach(store);
        children.forEach(c -> c.attach(store));
    }

    public boolean removePreference(Preference p) { return children.remove(p); }
    public void removeAll() { children.clear(); }
    public int getPreferenceCount() { return children.size(); }
    public Preference getPreference(int i) { return children.get(i); }

    @SuppressWarnings("unchecked")
    public <T extends Preference> T findPreference(CharSequence key) {
        for (Preference p : children) {
            if (key.toString().equals(p.getKey())) return (T) p;
            if (p instanceof PreferenceGroup g) {
                T inside = g.findPreference(key);
                if (inside != null) return inside;
            }
        }
        return null;
    }
}
