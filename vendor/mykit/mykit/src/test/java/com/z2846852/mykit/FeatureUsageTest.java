package com.z2846852.mykit;

import static org.junit.Assert.*;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

public class FeatureUsageTest {
    private enum Event implements FeatureUsage.Feature {
        BOARD, KIT;
        @Override public String key() { return name().toLowerCase(java.util.Locale.ROOT); }
    }

    private static class Memory implements FeatureUsage.Store {
        boolean enabled;
        final Map<LocalDate, Map<String, Integer>> counts = new HashMap<>();
        @Override public boolean isEnabled() { return enabled; }
        @Override public void setEnabled(boolean value) { enabled = value; }
        @Override public Set<LocalDate> days() { return Set.copyOf(counts.keySet()); }
        @Override public Map<String, Integer> read(LocalDate day) { return counts.getOrDefault(day, Collections.emptyMap()); }
        @Override public void write(LocalDate day, Map<String, Integer> values) { counts.put(day, Map.copyOf(values)); }
        @Override public void remove(LocalDate day) { counts.remove(day); }
    }

    private FeatureUsage<Event> usage(Memory store, String instant) {
        return new FeatureUsage<>(Event.class, store, Clock.fixed(Instant.parse(instant), ZoneId.of("Asia/Shanghai")));
    }

    @Test public void optInAndObservedZeroDifferFromNoData() throws Exception {
        Memory store = new Memory();
        FeatureUsage<Event> usage = usage(store, "2026-12-07T01:00:00Z");
        usage.record(Event.BOARD);
        usage.markObserved();
        assertTrue(usage.snapshot().isEmpty());
        usage.setEnabled(true);
        LocalDate day = LocalDate.of(2026, 12, 7);
        assertTrue(usage.snapshot().containsKey(day));
        assertEquals(Map.of("board", 0, "kit", 0), usage.snapshot().get(day));
        assertFalse(usage.snapshot().containsKey(day.minusDays(1)));
    }

    @Test public void countsOnlySelectedFeaturesAndDoesNotResetOnResume() throws Exception {
        Memory store = new Memory();
        FeatureUsage<Event> usage = usage(store, "2026-12-07T01:00:00Z");
        usage.setEnabled(true);
        usage.record(Event.BOARD);
        usage.record(Event.BOARD);
        usage.markObserved();
        usage.record(Event.KIT);
        assertEquals(Map.of("board", 2, "kit", 1), usage.snapshot().get(LocalDate.of(2026, 12, 7)));
    }

    @Test public void changesDayAtLocalMidnightKeepsGapsUnknown() throws Exception {
        Memory store = new Memory();
        FeatureUsage<Event> before = usage(store, "2026-12-07T15:59:00Z");
        before.setEnabled(true);
        before.record(Event.BOARD);
        FeatureUsage<Event> after = usage(store, "2026-12-07T16:00:00Z");
        after.record(Event.KIT);
        FeatureUsage<Event> twoDaysLater = usage(store, "2026-12-09T16:00:00Z");
        twoDaysLater.markObserved();
        Map<LocalDate, Map<String, Integer>> snapshot = twoDaysLater.snapshot();
        assertEquals(Map.of("board", 1, "kit", 0), snapshot.get(LocalDate.of(2026, 12, 7)));
        assertEquals(Map.of("board", 0, "kit", 1), snapshot.get(LocalDate.of(2026, 12, 8)));
        assertFalse(snapshot.containsKey(LocalDate.of(2026, 12, 9)));
        assertEquals(Map.of("board", 0, "kit", 0), snapshot.get(LocalDate.of(2026, 12, 10)));
    }

    @Test public void disablePreservesPastAndClearDoesNotEnable() throws Exception {
        Memory store = new Memory();
        FeatureUsage<Event> usage = usage(store, "2026-12-07T01:00:00Z");
        usage.setEnabled(true);
        usage.record(Event.BOARD);
        usage.setEnabled(false);
        usage.record(Event.BOARD);
        assertEquals(Map.of("board", 1, "kit", 0), usage.snapshot().get(LocalDate.of(2026, 12, 7)));
        usage.clear();
        assertFalse(usage.isEnabled());
        assertTrue(usage.snapshot().isEmpty());
    }

    @Test public void expiresOldDailyCountsAndKeepsBoundary() throws Exception {
        Memory store = new Memory();
        LocalDate today = LocalDate.of(2026, 12, 7);
        store.write(today.minusDays(366), Map.of("board", 1));
        store.write(today.minusDays(365), Map.of("board", 2));
        store.write(today.plusDays(1), Map.of("board", 3));
        FeatureUsage<Event> usage = usage(store, "2026-12-07T01:00:00Z");
        assertEquals(Map.of(today.minusDays(365), Map.of("board", 2)), usage.snapshot());
        assertFalse(store.days().contains(today.minusDays(366)));
        assertTrue(store.days().contains(today.plusDays(1)));
    }
}
