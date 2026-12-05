package com.z2846852.mydev

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DeliveryArchiveTest {
    private val repo="z2846852/Window"
    private val day="2026-12-03"
    private val sha="a".repeat(40)

    @Test fun categorizesTaggedAndPlainTitlesWithoutTreatingDocsOrRevertsAsDelivery(){
        assertEquals(ArchiveKind.BUG,DeliveryArchive.classify("[P0][TASK-001] 修复缓存统计 Qt 信号映射"))
        assertEquals(ArchiveKind.BUG,DeliveryArchive.classify("Picker disappears",setOf("bug")))
        assertEquals(ArchiveKind.FEATURE,DeliveryArchive.classify("feat(camera): add date filtering"))
        assertEquals(ArchiveKind.CHECK,DeliveryArchive.classify("docs: fix typo"))
        assertNull(DeliveryArchive.commit(repo,sha,"revert: accidental change",day,1,emptySet()))
        assertNull(DeliveryArchive.commit(repo,sha,"Merge branch",day,2,emptySet()))
    }

    @Test fun openAndNotPlannedIssuesNeverTurnIntoCompletedFixes(){
        val issue=JSONObject().put("number",18).put("title","Fix transparency").put("state","open")
        val pr=JSONObject().put("number",48).put("title","fix: transparency").put("state","closed")
            .put("body","Fixes #18").put("pull_request",JSONObject().put("merged_at",day))
        val open=DeliveryArchive.issue(repo,issue)!!
        val fix=DeliveryArchive.issue(repo,pr)!!
        assertEquals(ArchiveKind.OPEN,open.kind)
        assertEquals(2,DeliveryArchive.reconcile(listOf(open,fix)).size)
        issue.put("state","closed").put("state_reason","not_planned")
        assertEquals(ArchiveKind.CHECK,DeliveryArchive.issue(repo,issue)!!.kind)
        assertEquals(2,DeliveryArchive.reconcile(listOf(DeliveryArchive.issue(repo,issue)!!,fix)).size)
    }

    @Test fun explicitlyLinkedIssuePrAndCommitCollapseIntoOneWithAllEvidence(){
        val issue=JSONObject().put("number",18).put("title","Cache statistics").put("state","closed")
            .put("state_reason","completed").put("closed_at",day)
        val pr=JSONObject().put("number",48).put("title","fix: cache statistics").put("state","closed")
            .put("body","Fixes #18").put("pull_request",JSONObject().put("merged_at",day))
        val c=DeliveryArchive.commit(repo,sha,"fix: cache statistics (#48)",day,1,setOf(48))!!
        val archive=DeliveryArchive.reconcile(listOf(DeliveryArchive.issue(repo,issue)!!,DeliveryArchive.issue(repo,pr)!!,c)).single()
        assertEquals(ArchiveKind.BUG,archive.kind)
        assertEquals(3,archive.urls.size)
        assertEquals(archive,ArchiveEntry.read(archive.json()))
    }

    @Test fun feedbackAcceptanceIsIndependentFromGitHubEvidence(){
        val j=JSONObject().put("id","FB-x").put("text","新增相册日历").put("status","PENDING_ACCEPTANCE")
        assertEquals("已交付 · 未验收",DeliveryArchive.feedback(repo,j,false).badge)
        j.put("status","ACCEPTED")
        assertEquals("myplan 已验收",DeliveryArchive.feedback(repo,j,false).badge)
        val row=EditableRequirement("WK-001","测试","相册日历","能点日期","已有测试")
        assertEquals(ArchiveKind.CHECK,DeliveryArchive.formal(repo,row).kind)
    }

    @Test fun legacyStatusIsPreservedAndSyntheticPassIsNotPersonalAcceptance(){
        val j=JSONObject().put("id","TEST-001").put("requirement","合成基准").put("status","Windows本机合成验收通过")
            .put("issues","41").put("evidence","PR #48")
        val row=DeliveryArchive.windowFormal(repo,j)
        assertEquals(ArchiveKind.FEATURE,row.kind)
        assertEquals("合成测试通过 · 非用户验收",row.badge)
        assertEquals(3,row.urls.size)
        j.put("status","待实机")
        assertEquals(ArchiveKind.CHECK,DeliveryArchive.windowFormal(repo,j).kind)
    }

    @Test fun validatesOfficialCalendarAndKeepsDateCountAndLevel(){
        val response=JSONObject("""{"data":{"user":{"contributionsCollection":{"contributionCalendar":{"weeks":[{"contributionDays":[{"date":"2026-12-03","contributionCount":12,"contributionLevel":"FOURTH_QUARTILE"},{"date":"bad","contributionCount":99}]}]}}}}}""")
        assertEquals(listOf(CalendarDay(day,12,4)),DeliveryArchive.calendar(response))
        val errors=JSONObject("""{"errors":[{"message":"forbidden"}]}""")
        assertThrows(IllegalArgumentException::class.java){DeliveryArchive.calendar(errors)}
    }

    @Test fun excludesConfiguredAndNonDevelopmentRepositoriesBeforeReading(){
        assertTrue(DeliveryArchive.forAccount(repo,"z2846852",emptySet()))
        assertFalse(DeliveryArchive.forAccount(repo,"z2846852",setOf("z2846852/window")))
        assertFalse(DeliveryArchive.forAccount("z2846852/MyDiary","z2846852",emptySet()))
        assertFalse(DeliveryArchive.forAccount("other/project","z2846852",emptySet()))
    }
}
