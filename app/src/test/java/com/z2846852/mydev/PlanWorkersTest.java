package com.z2846852.mydev;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import static org.junit.Assert.*;

public class PlanWorkersTest {
    @Test public void destroyingActivityScopeStopsEveryLaneIncludingArchiveHistory() throws Exception {
        PlanWorkers scope = new PlanWorkers();
        List<ExecutorService> pools = Arrays.asList(scope.general, scope.dashboardBulk,
                scope.dashboardSingle, scope.history, scope.kitSync, scope.assets);
        CountDownLatch started = new CountDownLatch(pools.size());
        CountDownLatch parked = new CountDownLatch(1);
        AtomicBoolean ranQueuedHistory = new AtomicBoolean(false);
        try {
            for (ExecutorService pool : pools) {
                pool.execute(() -> {
                    started.countDown();
                    try { parked.await(); }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); }
                });
            }
            assertTrue(started.await(5, TimeUnit.SECONDS));
            scope.history.execute(() -> ranQueuedHistory.set(true));
            scope.close();
            scope.close();
            for (ExecutorService pool : pools) {
                assertTrue(pool.isShutdown());
                assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
                try { pool.execute(() -> {}); fail("Closed lane accepted new work"); }
                catch (RejectedExecutionException expected) { /* closed */ }
            }
            assertFalse(ranQueuedHistory.get());
        } finally {
            parked.countDown();
            scope.close();
        }
    }
}
