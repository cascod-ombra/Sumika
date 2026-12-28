package androidx.preference;

import android.content.Context;
import java.util.HashSet;
import java.util.Set;

public class MultiSelectListPreference extends DialogPreference {
    private CharSequence[] entries = {};
    private CharSequence[] entryValues = {};
    private Set<String> values = new HashSet<>();

    public MultiSelectListPreference(Context context) { super(context); }

    public CharSequence[] getEntries() { return entries; }
    public void setEntries(CharSequence[] e) { entries = e; }
    public CharSequence[] getEntryValues() { return entryValues; }
    public void setEntryValues(CharSequence[] v) { entryValues = v; }
    public Set<String> getValues() { return values; }

    public void setValues(Set<String> v) {
        values = new HashSet<>(v);
        keep((e, k) -> e.putStringSet(k, new HashSet<>(v)));
    }

    @Override
    @SuppressWarnings("unchecked")
    void restore(Object v) { values = v == null ? new HashSet<>() : new HashSet<>((Set<String>) v); }

    public int findIndexOfValue(String v) {
        for (int i = entryValues.length - 1; i >= 0; i--) if (entryValues[i].toString().equals(v)) return i;
        return -1;
    }
}
