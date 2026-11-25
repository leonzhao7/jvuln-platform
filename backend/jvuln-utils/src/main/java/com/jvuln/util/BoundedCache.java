package com.jvuln.util;

import java.util.LinkedHashMap;
import java.util.Map;

/** A small cache for lazy disk reads. Authoritative data stays in the backing store. */
public final class BoundedCache<K, V> {
    private final int capacity;
    private final Map<K, V> entries = new LinkedHashMap<>(16, 0.75f, true);

    public BoundedCache(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("Cache capacity must be positive");
        this.capacity = capacity;
    }

    public synchronized V get(K key) { return entries.get(key); }

    public synchronized void put(K key, V value) {
        entries.put(key, value);
        if (entries.size() > capacity) entries.remove(entries.keySet().iterator().next());
    }
}
