package com.z2846852.mydev
import org.junit.Assert.*
import org.junit.Test
class KitGitColumnTest {
    @Test fun approvedArrowDoesNotHideConflictAndOthersAreIndependent(){
        val g=listOf(KitGroup("updater",KitState.CONFLICT,"changed locally"),
            KitGroup("git-diff",KitState.OUTDATED,"new"),KitGroup("calendar",KitState.OUTDATED,"unrelated"))
        assertEquals("! ↑",KitGitColumn.of(g,setOf("git-diff","calendar")).symbol)
        assertEquals("!",KitGitColumn.of(g,setOf("calendar")).symbol)
        val detail=KitGitColumn.details(g,setOf("git-diff"))
        assertTrue(detail.contains("上传 · —"))
        assertTrue(detail.contains("Diff · ↑"))
        assertFalse(detail.contains("unrelated"))
    }
    @Test fun onlyRegisteredGitSubitemsContribute(){
        assertEquals("—",KitGitColumn.of(listOf(KitGroup("calendar",KitState.CURRENT,"")),emptySet()).symbol)
        assertEquals("✓",KitGitColumn.of(listOf(KitGroup("updater",KitState.CURRENT,"")),emptySet()).symbol)
        assertEquals("◇",KitGitColumn.of(listOf(KitGroup("git-diff",KitState.OUTDATED,"")),emptySet()).symbol)
    }
    @Test fun planViewerUsesSharedDiffRenderer(){
        val html=GitSideDiff.html("demo","\na\nkeep\nold","\nb\nkeep\nnew")
        assertTrue(html.contains("id='change-1'"))
        assertTrue(html.contains("href='#change-2'"))
    }
}