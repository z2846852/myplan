package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class KitCacheTest {
    private val cached=CachedKit(KitSnapshot("abc",listOf(
        KitRepo("z2846852/MID",listOf(KitGroup("updater",KitState.MANUAL,"old"))),
        KitRepo("z2846852/mydev",listOf(KitGroup("updater",KitState.CURRENT,"current")))
    )),123L)
    @Test fun cachedVisitNeverRequestsAgainUnlessExplicitlyRefreshed(){
        assertFalse(KitCachePolicy.shouldFetch(cached,false,false))
        assertTrue(KitCachePolicy.shouldFetch(null,false,false))
        assertTrue(KitCachePolicy.shouldFetch(cached,true,false))
        assertFalse(KitCachePolicy.shouldFetch(null,true,true))
        assertFalse(KitCachePolicy.shouldFetch(cached,true,true))
    }
    @Test fun localFilterUsesSharedExclusionsAndDoesNotMutateSnapshot(){
        val visible=cached.snapshot.visible(setOf("z2846852/mid"))
        assertEquals(listOf("z2846852/mydev"),visible.rows.map{it.repo})
        assertEquals(2,cached.snapshot.visible(emptySet()).rows.size)
        assertTrue(cached.snapshot.visible(setOf("Z2846852/MID","z2846852/mydev")).rows.isEmpty())
    }
    @Test fun persistentRoundTripRetainsTimestampAndDetails(){
        assertEquals(cached,KitCachePolicy.decode(KitCachePolicy.encode(cached)))
    }
}
