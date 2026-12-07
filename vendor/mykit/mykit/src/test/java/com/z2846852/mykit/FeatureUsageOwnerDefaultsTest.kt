package com.z2846852.mykit

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class FeatureUsageOwnerDefaultsTest {
    private val axes = FeatureUsageOwnerDefaults
    private val unset = FeatureUsageOwnerDefaults.Choice.UNSET
    private val off = FeatureUsageOwnerDefaults.Choice.OFF
    private val on = FeatureUsageOwnerDefaults.Choice.ON
    private val fresh = FeatureUsageOwnerDefaults.Axis(false, unset, false)
    private val enabled = FeatureUsageOwnerDefaults.Axis(true, unset, true)
    private val legacyOff = FeatureUsageOwnerDefaults.Axis(false, unset, true)

    private fun marker() = JSONObject().put("schema", 1).put("owner", "z2846852")
        .put("apps", JSONArray(listOf("myplan", "mythink", "mywork", "replay")))
        .put("collection", true).put("upload", true)

    @Test fun onlyFourApprovedHostsPassExactMarker() {
        val allowed = FeatureUsageSync.App.values().filter { axes.markerAllows(marker(), it) }
        assertEquals(setOf("myplan", "mythink", "mywork", "replay"), allowed.map { it.key }.toSet())
        assertFalse(axes.markerAllows(marker().put("owner", "someone_else"), FeatureUsageSync.App.PLAN))
        assertFalse(axes.markerAllows(marker().put("upload", false), FeatureUsageSync.App.PLAN))
        assertFalse(axes.markerAllows(marker().put("collection", "true"), FeatureUsageSync.App.PLAN))
        assertFalse(axes.markerAllows(marker().put("schema", 2), FeatureUsageSync.App.PLAN))
        assertFalse(axes.markerAllows(marker().put("apps", JSONArray(listOf("myplan", "mythink", "mywork", "myplan"))),
            FeatureUsageSync.App.PLAN))
    }

    @Test fun ownerProofNeedsMatchingNumericIdAndLogin() {
        val info = JSONObject().put("owner", JSONObject().put("login", "z2846852").put("id", 125L))
        assertTrue(axes.sameAuthenticatedOwner(info, JSONObject().put("login", "z2846852").put("id", 125)))
        assertFalse(axes.sameAuthenticatedOwner(info, JSONObject().put("login", "collaborator").put("id", 125)))
        assertFalse(axes.sameAuthenticatedOwner(info, JSONObject().put("login", "z2846852").put("id", 126)))
        assertFalse(axes.sameAuthenticatedOwner(info, JSONObject().put("login", "z2846852").put("id", "125")))
        assertFalse(axes.sameAuthenticatedOwner(JSONObject(), JSONObject().put("login", "z2846852").put("id", 125)))
    }

    @Test fun freshOwnerEnablesBothAndAlreadyEnabledStays() {
        assertEquals(FeatureUsageOwnerDefaults.Decision(true, true), axes.decide(fresh, fresh))
        assertEquals(FeatureUsageOwnerDefaults.Decision(false, false), axes.decide(enabled, enabled))
        assertEquals(FeatureUsageOwnerDefaults.Decision(false, true), axes.decide(enabled, fresh))
    }

    @Test fun legacyOffRemainsOffIndependently() {
        assertEquals(FeatureUsageOwnerDefaults.Decision(false, false), axes.decide(legacyOff, fresh))
        assertEquals(FeatureUsageOwnerDefaults.Decision(false, false), axes.decide(enabled, legacyOff))
        assertEquals(FeatureUsageOwnerDefaults.Decision(true, false), axes.decide(fresh, legacyOff))
    }

    @Test fun explicitOptOutWinsAgainstDefaultsAndStaleLegacyFlag() {
        val explicitOff = FeatureUsageOwnerDefaults.Axis(false, off, false)
        val staleOn = FeatureUsageOwnerDefaults.Axis(true, off, true)
        val manualOn = FeatureUsageOwnerDefaults.Axis(false, on, true)
        assertEquals(FeatureUsageOwnerDefaults.Decision(false, false), axes.decide(explicitOff, fresh))
        assertEquals(FeatureUsageOwnerDefaults.Decision(false, false), axes.decide(staleOn, fresh))
        assertEquals(FeatureUsageOwnerDefaults.Decision(false, false), axes.decide(enabled, explicitOff))
        assertEquals(FeatureUsageOwnerDefaults.Decision(false, false), axes.decide(enabled, staleOn))
        assertEquals(FeatureUsageOwnerDefaults.Decision(true, true), axes.decide(manualOn, fresh))
    }

    @Test fun newCredentialRetriesSameDayWithoutStoringToken() {
        val today = LocalDate.of(2026, 12, 7)
        val salt = "f93d904b-ed38-44b1-bd18-4dfc83070f98"
        val first = axes.retryKey(salt, "test_credential_a")
        val second = axes.retryKey(salt, "test_credential_b")
        assertEquals(first, axes.retryKey(salt, "test_credential_a"))
        assertNotEquals(first, second)
        assertFalse(first.contains("test_credential_a"))
        assertNotEquals(axes.rejectionStamp(today, first), axes.rejectionStamp(today, second))
        assertNotEquals(axes.rejectionStamp(today, first), axes.rejectionStamp(today.plusDays(1), first))
    }
}
