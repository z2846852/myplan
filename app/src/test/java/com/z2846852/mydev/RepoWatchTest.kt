package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class RepoWatchTest {
    private fun run(workflow: Long, sequence: Long, state: String, attempt: Int = 1) =
        RepoWatch.Run(workflow, sequence, attempt, "quality", state, 8, "")

    @Test fun usesLatestDecisiveRunAndLatestRerun() {
        val actual = RepoWatch.latestOutcomes(listOf(run(8, 300, "cancelled"), run(8, 280, "failure"),
            run(8, 280, "success", 2), run(8, 279, "failure"), run(9, 270, "timed_out")))
        assertEquals(listOf("success", "timed_out"), actual.map { it.state })
    }

    @Test fun firstSnapshotAndRepeatedFailureStayQuiet() {
        val failed = run(8, 300, "failure")
        assertFalse(RepoWatch.shouldNotify(null, failed, false))
        assertFalse(RepoWatch.shouldNotify("failure", failed, true))
        assertTrue(RepoWatch.shouldNotify("success", failed, true))
        assertTrue(RepoWatch.shouldNotify(null, failed, true))
        assertFalse(RepoWatch.shouldNotify("failure", run(8, 299, "success"), true))
        assertEquals(listOf(0,30,60,120), RepoWatch.options)
    }
}
