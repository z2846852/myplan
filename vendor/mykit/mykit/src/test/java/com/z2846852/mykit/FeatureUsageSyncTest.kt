package com.z2846852.mykit

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class FeatureUsageSyncTest {
    private val today = LocalDate.of(2026, 12, 7)
    private val yesterday = today.minusDays(1)
    private val app = FeatureUsageSync.App.PLAN
    private val a = "00000000-0000-4000-8000-000000000001"
    private val b = "00000000-0000-4000-8000-000000000002"
    private val zero: Map<String, Int> = emptyMap()

    private open class Diary : FeatureUsageSync.PrivateDiary {
        var file: FeatureUsageSync.File? = null
        var writes = 0
        override fun read(app: FeatureUsageSync.App) = file
        override fun compareAndSet(app: FeatureUsageSync.App, expectedSha: String?, content: String) {
            if (expectedSha != file?.sha) throw FeatureUsageSync.Conflict()
            writes++
            file = FeatureUsageSync.File("rev-$writes", content)
        }
    }

    @Test fun completedOnlyWithObservedZero() {
        val d = Diary()
        assertEquals(FeatureUsageSync.WriteResult.NO_COMPLETED_DAYS,
            FeatureUsageSync.reconcile(d, app, a, mapOf(today to mapOf("board" to 2)), today))
        assertEquals(0, d.writes)
        assertEquals(FeatureUsageSync.WriteResult.UPLOADED,
            FeatureUsageSync.reconcile(d, app, a, mapOf(yesterday to zero, today to mapOf("board" to 2)), today))
        assertEquals(mapOf(yesterday to zero), FeatureUsageSync.readDayTotals(d, app))
    }

    @Test fun onlyPresentZeroKeysAreCovered() {
        val d = Diary()
        FeatureUsageSync.reconcile(d, app, a, mapOf(yesterday to mapOf("board" to 2, "kit" to 0)), today)
        FeatureUsageSync.reconcile(d, app, b, mapOf(yesterday to mapOf("board" to 0)), today)
        val data = FeatureUsageSync.readDayTotals(d, app).getValue(yesterday)
        assertEquals(mapOf("board" to 2, "kit" to 0), data)
        assertFalse(data.containsKey("watch"))
    }

    @Test fun duplicateUploadsAndLowerStaleCountersAreIdempotent() {
        val d = Diary()
        FeatureUsageSync.reconcile(d, app, a, mapOf(yesterday to mapOf("board" to 3)), today)
        assertEquals(FeatureUsageSync.WriteResult.UNCHANGED,
            FeatureUsageSync.reconcile(d, app, a, mapOf(yesterday to mapOf("board" to 2)), today))
        assertEquals(FeatureUsageSync.WriteResult.UNCHANGED,
            FeatureUsageSync.reconcile(d, app, a, mapOf(yesterday to mapOf("board" to 3)), today))
        assertEquals(1, d.writes)
    }

    @Test fun concurrentInstallationsAndIncrementalFeatureMerge() {
        val d = object : Diary() {
            var inject = true
            override fun compareAndSet(app: FeatureUsageSync.App, expectedSha: String?, content: String) {
                if (inject) {
                    inject = false
                    super.compareAndSet(app, expectedSha,
                        FeatureUsageSync.encode(app, mapOf(b to mapOf(yesterday to mapOf("board" to 2)))))
                    throw FeatureUsageSync.Conflict()
                }
                super.compareAndSet(app, expectedSha, content)
            }
        }
        FeatureUsageSync.reconcile(d, app, a, mapOf(yesterday to mapOf("board" to 3)), today)
        FeatureUsageSync.reconcile(d, app, a, mapOf(yesterday to mapOf("kit" to 1)), today)
        assertEquals(mapOf(yesterday to mapOf("board" to 5, "kit" to 1)), FeatureUsageSync.readDayTotals(d, app))
        assertEquals(3, d.writes)
    }

    @Test fun newerWritePrunesOldInstallationsAndPreservesActiveOnes() {
        val d = Diary()
        val old = today.minusDays(366)
        d.compareAndSet(app, null, FeatureUsageSync.encode(app,
            mapOf(a to mapOf(old to mapOf("board" to 1)), b to mapOf(yesterday to zero))))
        val new = "00000000-0000-4000-8000-000000000003"
        FeatureUsageSync.reconcile(d, app, new, mapOf(yesterday to mapOf("watch" to 1)), today)
        assertEquals(setOf(b, new), FeatureUsageSync.decode(app, d.file!!.content).keys)
    }

    @Test fun gamePathsAndSchemasDoNotAliasOtherHosts() {
        val better = FeatureUsageSync.App.BETTER_GAME
        val table = FeatureUsageSync.App.TABLE_GAME
        assertEquals("data/feature-usage/v1/bettergame.json", better.path)
        assertEquals("data/feature-usage/v1/tablegame.json", table.path)
        val data = mapOf(a to mapOf(yesterday to mapOf("open_virus" to 1)))
        val file = FeatureUsageSync.encode(better, data)
        assertEquals(data, FeatureUsageSync.decode(better, file))
        assertThrows(IllegalArgumentException::class.java) { FeatureUsageSync.decode(table, file) }
    }

    @Test fun malformedPayloadCannotBeSilentlyReplaced() {
        val d = Diary().apply { file = FeatureUsageSync.File("rev-0", """{"schema":2}""") }
        assertThrows(IllegalArgumentException::class.java) {
            FeatureUsageSync.reconcile(d, app, a, mapOf(yesterday to zero), today)
        }
        assertEquals(0, d.writes)
    }

    @Test fun privacyCheckRejectsPublicAndMismatchedIdentity() {
        val repo = JSONObject().put("private", true).put("visibility", "private")
            .put("full_name", "z2846852/mydiary").put("default_branch", "master")
        assertEquals("master", FeatureUsageSync.checkedBranch(repo))
        assertThrows(IllegalArgumentException::class.java) { FeatureUsageSync.checkedBranch(repo.put("visibility", "public")) }
        assertThrows(IllegalArgumentException::class.java) {
            FeatureUsageSync.checkedBranch(repo.put("visibility", "private").put("full_name", "other/mydiary"))
        }
    }
}
