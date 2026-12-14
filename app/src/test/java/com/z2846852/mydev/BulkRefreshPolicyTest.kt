package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class BulkRefreshPolicyTest {
    @Test fun myThinkReplacesLegacySoulWithoutChangingOtherAccounts(){
        val soul=BulkRefreshPolicy.LEGACY_SOUL
        val think=BulkRefreshPolicy.ACTIVE_THINK
        val hidden=BulkRefreshPolicy.migrationExclusions("z2846852",setOf(think,"z2846852/old"),true)
        assertEquals(listOf(think),BulkRefreshPolicy.visible(listOf(soul,think,"z2846852/old"),hidden))
        assertEquals(think,BulkRefreshPolicy.currentProject("Z2846852/MySoul"))
        assertEquals("someone/mysoul",BulkRefreshPolicy.currentProject("someone/mysoul"))
        assertEquals(setOf(soul,think,BulkRefreshPolicy.LEGACY_DEV),BulkRefreshPolicy.migrationExclusions("z2846852",setOf(think),false))
    }

    @Test fun exclusionsPreserveOrderAndKeepNewReposByDefault(){
        val discovered=listOf("u/B","u/A","u/C")
        assertEquals(listOf("u/B","u/C"),BulkRefreshPolicy.targets(discovered,setOf("u/a")))
        assertEquals(discovered,BulkRefreshPolicy.targets(discovered,emptySet()))
        assertEquals(emptyList<String>(),BulkRefreshPolicy.targets(discovered,setOf("u/a","u/b","u/c")))
    }
    @Test fun removedRepoCanStillBeReincludedAndCaseDoesNotDuplicate(){
        assertEquals(listOf("u/A","u/b"),BulkRefreshPolicy.choices(listOf("u/A"),setOf("u/a","u/b")))
        assertEquals(listOf("u/A"),BulkRefreshPolicy.targets(listOf("u/A"),emptySet()))
    }
    @Test fun hiddenReposAreAbsentFromDashboardAndEveryRefreshButRemainInSettings(){
        val discovered=listOf("u/B","u/A","u/C")
        val hidden=setOf("u/a","u/c")
        val visible=BulkRefreshPolicy.visible(discovered,hidden)
        assertEquals(listOf("u/B"),visible)
        assertEquals(visible,BulkRefreshPolicy.targets(discovered,hidden))
        assertEquals(listOf("u/A","u/B","u/C"),BulkRefreshPolicy.choices(discovered,hidden))
        assertEquals(listOf("u/B","u/A"),BulkRefreshPolicy.visible(discovered,setOf("u/c")))
    }
    @Test fun myBodyIsOnlyADisplayAlias(){
        val repo="Z2846852/MyWork"
        assertEquals("My Body",BulkRefreshPolicy.displayName(repo))
        assertEquals(repo,BulkRefreshPolicy.currentProject(repo))
        assertEquals(listOf(repo),BulkRefreshPolicy.targets(listOf(repo),emptySet()))
        assertEquals("MyWork",BulkRefreshPolicy.displayName("someone/MyWork"))
    }

    @Test fun preferencesAreOwnerScoped(){
        assertEquals(BulkRefreshPolicy.preferenceKey("Owner"),BulkRefreshPolicy.preferenceKey("owner"))
        assertNotEquals(BulkRefreshPolicy.preferenceKey("one"),BulkRefreshPolicy.preferenceKey("two"))
    }

    @Test fun retiredDevAndSoulNeverAppearInActiveRoster(){
        val old=BulkRefreshPolicy.LEGACY_DEV
        val plan=BulkRefreshPolicy.ACTIVE_PLAN
        assertEquals(plan,BulkRefreshPolicy.currentProject(old))
        assertEquals(listOf(plan),BulkRefreshPolicy.visible(listOf(old,plan,BulkRefreshPolicy.LEGACY_SOUL),emptySet()))
        assertEquals(listOf(plan),BulkRefreshPolicy.choices(listOf(old,plan),setOf(old)))
    }
}
