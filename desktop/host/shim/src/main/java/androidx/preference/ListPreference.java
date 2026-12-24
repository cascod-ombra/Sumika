package androidx.preference;

import android.content.Context;

public class ListPreference extends DialogPreference {
    private CharSequence[] entries = {};
    private CharSequence[] entryValues = {};
    private String value;

    public ListPreference(Context context) { super(context); }

    public CharSequence[] getEntries() { return entries; }
    public void setEntries(CharSequence[] e) { entries = e; }
    public CharSequence[] getEntryValues() { return entryValues; }
    public void setEntryValues(CharSequence[] v) { entryValues = v; }
    public String getValue() { return value; }

    public void setValue(String v) {
        value = v;
        keep((e, k) -> e.putString(k, v));
    }

    public void setValueIndex(int i) { setValue(entryValues[i].toString()); }

    @Override
    void restore(Object v) { value = (String) v; }

    /** "%s" in the summary stands for what is chosen. */
    @Override
    public CharSequence getSummary() {
        CharSequence s = super.getSummary();
        if (s == null || !s.toString().contains("%s")) return s;
        CharSequence chosen = getEntry();
        return s.toString().replace("%s", chosen == null ? "" : chosen);
    }

    public CharSequence getEntry() {
        int i = findIndexOfValue(value);
        return i < 0 || i >= entries.length ? null : entries[i];
    }

    public int findIndexOfValue(String v) {
        for (int i = entryValues.length - 1; i >= 0; i--) if (entryValues[i].toString().equals(v)) return i;
        return -1;
    }
}
