package com.z2846852.mydev
import org.junit.Assert.*
import org.junit.Test
class KitReviewProposalTest {
    @Test fun solutionFieldsAreOptionalAndDoNotChangeRevisionKey() {
        val raw = """{"schema_version":1,"items":[{"id":"a","revision":1,"title":"标题","summary":"原因","test":"验证","evidence":"https://github.com/z2846852/myplan","targets":"Plan、Think","plan":"先提取公共模块"}]}"""
        val enriched=KitReviewFormat.ideas(raw).single()
        val legacy=KitReviewFormat.ideas(raw.substringBefore(",\"targets\"")+"}]}")).single()
        assertEquals("Plan、Think",enriched.targets)
        assertEquals("先提取公共模块",enriched.plan)
        assertEquals("",legacy.targets)
        assertEquals(enriched.key,legacy.key)
    }
}
