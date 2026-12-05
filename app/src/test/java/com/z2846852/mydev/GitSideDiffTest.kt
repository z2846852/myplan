package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class GitSideDiffTest {
    @Test fun replacementAndInsertionKeepBothFullFiles(){
        val before="head\nold\nend";val after="head\nnew\nadded\nend"
        val rows=GitSideDiff.align(before,after)
        assertEquals(before,rows.mapNotNull{it.old}.joinToString("\n"))
        assertEquals(after,rows.mapNotNull{it.new}.joinToString("\n"))
        assertFalse(rows.first().changed);assertFalse(rows.last().changed)
        assertEquals(2,rows.count{it.changed})
        assertEquals(3,rows.last().oldNo);assertEquals(4,rows.last().newNo)
    }
    @Test fun addedDeletedEmptyAndTrailingNewline(){
        assertTrue(GitSideDiff.align("","中文\n").all{it.oldNo==null&&it.changed})
        assertTrue(GitSideDiff.align("中文\n","").all{it.newNo==null&&it.changed})
        assertTrue(GitSideDiff.align("","").isEmpty())
        assertTrue(GitSideDiff.align("a\n","a").any{it.changed})
    }
    @Test fun htmlEscapesDiaryAndCode(){
        val html=GitSideDiff.html("<name>","<script>alert(1)</script>","&正文")
        assertFalse(html.contains("<script>"));assertTrue(html.contains("&lt;script&gt;"))
        assertTrue(html.contains("&amp;正文"));assertTrue(html.contains("grid-template-columns"))
    }
    @Test fun mergeTracksRealParents(){
        val graph=GitHistoryLanes()
        val merge=graph.next("merge",listOf("a","b"))
        assertEquals(listOf(0,1),merge.parents)
        val left=graph.next("a",listOf("root"))
        assertTrue(left.incoming);assertEquals(2,left.after)
        val right=graph.next("b",listOf("root"))
        assertEquals(listOf(0),right.parents);assertEquals(1,right.after)
        assertEquals(0,graph.next("root",emptyList()).after)
    }
}
