package com.z2846852.mykit;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Local daily counts. Call on a single background worker, only from deliberate feature entry points. */
public final class FeatureUsage<E extends Enum<E> & FeatureUsage.Feature> {
    public static final int RETAIN_DAYS = 366;
    private static final int MAX_DAILY_COUNT = 1_000_000;

    public interface Feature { String key(); }

    public interface Store {
        boolean isEnabled() throws IOException;
        void setEnabled(boolean value) throws IOException;
        Set<LocalDate> days() throws IOException;
        Map<String, Integer> read(LocalDate day) throws IOException;
        void write(LocalDate day, Map<String, Integer> counts) throws IOException;
        void remove(LocalDate day) throws IOException;
    }

    private final Store store;
    private final Clock clock;
    private final Map<E, String> keys = new HashMap<>();
    private LocalDate prunedOn;

    public FeatureUsage(Class<E> type, Store store, Clock clock) {
        this.store = store;
        this.clock = clock;
        for (E feature : type.getEnumConstants()) {
            String key = feature.key();
            if (!isKey(key) || keys.containsValue(key)) throw new IllegalArgumentException("Invalid feature key");
            keys.put(feature, key);
        }
    }

    static boolean isKey(String key) {
        return key != null && key.matches("[a-z][a-z0-9_]{0,39}");
    }

    public boolean isEnabled() throws IOException { return store.isEnabled(); }

    /** Disabling stops future counting; existing days remain readable until cleared. */
    public void setEnabled(boolean value) throws IOException {
        store.setEnabled(value);
        if (value) markObserved();
    }

    /** Write a zero-count day only when the enabled app actually opened. */
    public void markObserved() throws IOException {
        if (!isEnabled()) return;
        LocalDate day = LocalDate.now(clock);
        pruneOnce(day);
        Map<String, Integer> counts = new TreeMap<>(store.read(day));
        if (cover(counts)) store.write(day, counts);
    }

    public void record(E feature) throws IOException {
        String id = keys.get(feature);
        if (id == null || !isEnabled()) return;
        LocalDate day = LocalDate.now(clock);
        pruneOnce(day);
        Map<String, Integer> counts = new TreeMap<>(store.read(day));
        cover(counts);
        int previous = counts.get(id);
        if (previous >= MAX_DAILY_COUNT) return;
        counts.put(id, previous + 1);
        store.write(day, counts);
    }

    public Map<LocalDate, Map<String, Integer>> snapshot() throws IOException {
        LocalDate today = LocalDate.now(clock);
        pruneOnce(today);
        LocalDate start = today.minusDays(RETAIN_DAYS - 1L);
        Map<LocalDate, Map<String, Integer>> result = new TreeMap<>();
        for (LocalDate day : store.days()) {
            if (day.isBefore(start) || day.isAfter(today)) continue;
            Map<String, Integer> counts = new TreeMap<>(store.read(day));
            result.put(day, Collections.unmodifiableMap(counts));
        }
        return Collections.unmodifiableMap(result);
    }

    /** Persist which feature keys were actually instrumented, including verified zeros. */
    private boolean cover(Map<String, Integer> counts) {
        boolean changed = false;
        for (String key : keys.values()) if (counts.putIfAbsent(key, 0) == null) changed = true;
        return changed;
    }

    public void clear() throws IOException {
        for (LocalDate day : store.days()) store.remove(day);
    }

    private void pruneOnce(LocalDate today) throws IOException {
        if (today.equals(prunedOn)) return;
        LocalDate start = today.minusDays(RETAIN_DAYS - 1L);
        for (LocalDate day : store.days()) if (day.isBefore(start)) store.remove(day);
        prunedOn = today;
    }
}
