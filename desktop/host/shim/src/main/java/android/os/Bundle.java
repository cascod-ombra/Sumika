package android.os;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public class Bundle {
    private final Map<String, Object> values = new HashMap<>();

    private <T> T typed(String k, Class<T> c, T other) {
        Object v = values.get(k);
        return c.isInstance(v) ? c.cast(v) : other;
    }

    public void putString(String k, String v) { values.put(k, v); }
    public void putInt(String k, int v) { values.put(k, v); }
    public void putLong(String k, long v) { values.put(k, v); }
    public void putBoolean(String k, boolean v) { values.put(k, v); }
    public void putBundle(String k, Bundle v) { values.put(k, v); }
    public String getString(String k) { return typed(k, String.class, null); }
    public String getString(String k, String other) { return typed(k, String.class, other); }
    public int getInt(String k) { return typed(k, Integer.class, 0); }
    public int getInt(String k, int other) { return typed(k, Integer.class, other); }
    public long getLong(String k) { return typed(k, Long.class, 0L); }
    public boolean getBoolean(String k) { return typed(k, Boolean.class, false); }
    public Bundle getBundle(String k) { return typed(k, Bundle.class, null); }
    public boolean containsKey(String k) { return values.containsKey(k); }
    public Set<String> keySet() { return values.keySet(); }
    public boolean isEmpty() { return values.isEmpty(); }
}
