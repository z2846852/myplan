package com.z2846852.mydev;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Executors owned by one MainActivity. Register each lane at creation, not separately at disposal. */
final class PlanWorkers implements AutoCloseable {
    private final List<ExecutorService> owned = new ArrayList<>();

    final ExecutorService general = lane(1);
    final ExecutorService dashboardBulk = lane(1);
    final ExecutorService dashboardSingle = lane(2);
    final ExecutorService history = lane(1);
    final ExecutorService kitSync = lane(1);
    final ExecutorService assets = lane(1);

    private ExecutorService lane(int workers) {
        ExecutorService pool = workers == 1
                ? Executors.newSingleThreadExecutor() : Executors.newFixedThreadPool(workers);
        owned.add(pool);
        return pool;
    }

    @Override public void close() {
        for (ExecutorService pool : owned) {
            pool.shutdownNow();
        }
    }
}
