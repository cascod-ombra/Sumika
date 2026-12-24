package android.util;

import java.util.LinkedHashMap;
import java.util.Map;

/** Keeps the entries used last. */
public class LruCache<K, V> {
    private final LinkedHashMap<K, V> map = new LinkedHashMap<>(0, 0.75f, true);
    private final int maxSize;
    private int size;

    public LruCache(int maxSize) {
        if (maxSize <= 0) throw new IllegalArgumentException("maxSize <= 0");
        this.maxSize = maxSize;
    }

    protected int sizeOf(K key, V value) { return 1; }

    protected V create(K key) { return null; }

    protected void entryRemoved(boolean evicted, K key, V oldValue, V newValue) {}

    public final synchronized V get(K key) {
        V v = map.get(key);
        if (v != null) return v;
        v = create(key);
        if (v != null) put(key, v);
        return v;
    }

    public final synchronized V put(K key, V value) {
        size += sizeOf(key, value);
        V old = map.put(key, value);
        if (old != null) {
            size -= sizeOf(key, old);
            entryRemoved(false, key, old, value);
        }
        trimToSize(maxSize);
        return old;
    }

    public final synchronized V remove(K key) {
        V old = map.remove(key);
        if (old != null) {
            size -= sizeOf(key, old);
            entryRemoved(false, key, old, null);
        }
        return old;
    }

    public synchronized void trimToSize(int max) {
        while (size > max && !map.isEmpty()) {
            Map.Entry<K, V> eldest = map.entrySet().iterator().next();
            K k = eldest.getKey();
            V v = eldest.getValue();
            map.remove(k);
            size -= sizeOf(k, v);
            entryRemoved(true, k, v, null);
        }
    }

    public final void evictAll() { trimToSize(-1); }

    public final synchronized int size() { return size; }

    public final int maxSize() { return maxSize; }

    public final synchronized Map<K, V> snapshot() { return new LinkedHashMap<>(map); }
}
