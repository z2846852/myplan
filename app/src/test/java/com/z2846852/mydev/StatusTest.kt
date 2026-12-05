package com.z2846852.mydev
import org.junit.Test
import org.junit.Assert.*
class StatusTest {
    @Test fun oldSuccessNeverMarksNewBuild() {
        assertEquals("提交不匹配",Status.paired(Run("new","completed","success",""),Run("old","completed","success","")))
    }
    @Test fun missingIsNotSuccess(){assertEquals("该提交尚无测试记录",Status.paired(Run("a","completed","success",""),null))}
    @Test fun matchedFailure(){val r=Run("a","completed","failure","");assertEquals("failure",Status.paired(r,r))}
    @Test fun running(){val r=Run("a","in_progress","","");assertEquals("in_progress",Status.paired(r,r))}
    @Test fun assets(){assertEquals("APK",Status.asset("a.APK"));assertEquals("差分",Status.asset("a.btpatch"));assertEquals("其他",Status.asset("a.json"))}

    @Test fun dashboardDownloadsArePerAssetType(){
        assertEquals(4L to 0L,DashboardStatus.counts(listOf("a.apk" to 3L,"b.APK" to 1L,"a.btpatch" to 0L,"manifest.json" to 99L)))
        assertEquals(0L to null,DashboardStatus.counts(listOf("a.apk" to 0L)))
        assertEquals(null to null,DashboardStatus.counts(listOf("a.apk" to -1L)))
        assertEquals("未下载",DashboardStatus.downloads(0L))
        assertEquals("—",DashboardStatus.downloads(null))
    }
    @Test fun dashboardSeparatesBuildAndTests(){
        val flows=listOf("1" to "APK build (.github/workflows/build.yml)","2" to "Independent quality (.github/workflows/quality.yml)")
        assertEquals("1",DashboardStatus.choose(flows,null,false).id)
        assertEquals("2",DashboardStatus.choose(flows,null,true).id)
        assertEquals("配置失效",DashboardStatus.choose(flows,"9",true).reason)
        assertEquals("待配置",DashboardStatus.choose(flows+("3" to "Tests (.github/workflows/test.yml)"),null,true).reason)
        assertNull(DashboardStatus.choose(listOf("4" to "Build and test (.github/workflows/ci.yml)"),null,true).id)
    }
    @Test fun dashboardPrefersActualBuildOverReleasePreparation(){
        val flows=listOf("1" to "Build personal APK (.github/workflows/build.yml)",
            "2" to "Release (.github/workflows/release.yml)", "3" to "Rollout (.github/workflows/rollout.yml)")
        assertEquals("1",DashboardStatus.choose(flows,null,false).id)
        assertEquals("2",DashboardStatus.choose(flows,"2",false).id)
        assertEquals("未识别",DashboardStatus.choose(flows,null,true).reason)
        assertEquals("待配置",DashboardStatus.choose(flows+("4" to "APK (.github/workflows/apk.yml)"),null,false).reason)
        assertEquals("2",DashboardStatus.choose(listOf(flows[1]),null,false).id)
    }
    @Test fun dashboardNeverTreatsMissingOrRunningAsSuccess(){
        assertEquals("读取失败",DashboardStatus.runLabel(null,"读取失败"))
        assertEquals("无记录",DashboardStatus.runLabel(null))
        assertEquals("运行中",DashboardStatus.runLabel(Run("a","in_progress","","")))
        assertEquals("失败",DashboardStatus.runLabel(Run("a","completed","failure","")))
        assertEquals("通过",DashboardStatus.runLabel(Run("a","completed","success","")))
    }

    @Test fun compactDashboardKeepsDistinctDownloadAndRunStates(){
        assertEquals("0",DashboardStatus.compactDownloads(0L))
        assertEquals("11",DashboardStatus.compactDownloads(11L))
        assertEquals("—",DashboardStatus.compactDownloads(null))
        assertEquals("✓",DashboardStatus.compactRun("通过"))
        assertEquals("×",DashboardStatus.compactRun("失败"))
        assertEquals("?",DashboardStatus.compactRun("运行中"))
        assertEquals("?",DashboardStatus.compactRun("排队中"))
        assertEquals("—",DashboardStatus.compactRun("待配置"))
        assertEquals("—",DashboardStatus.compactRun("配置失效"))
        assertEquals("—",DashboardStatus.compactRun("未识别"))
        assertEquals("—",DashboardStatus.compactRun("无记录"))
    }

    @Test fun compactBuildPrioritizesActiveAndFailedRuns() {
        val downloaded=LatestRelease("v1",3L,11L)
        assertEquals("✓ ✓",DashboardStatus.compactBuild("通过",downloaded,null))
        assertEquals("✓ ✓",DashboardStatus.compactBuild("待配置",downloaded,null))
        assertEquals("?",DashboardStatus.compactBuild("运行中",downloaded,null))
        assertEquals("?",DashboardStatus.compactBuild("排队中",downloaded,null))
        assertEquals("×",DashboardStatus.compactBuild("失败",downloaded,null))
        assertEquals("✓ ✓",DashboardStatus.compactBuild("通过",LatestRelease("v1",0L,null),null))
        assertEquals("?",DashboardStatus.compactBuild("通过",downloaded,"读取失败"))
        assertEquals("—",DashboardStatus.compactBuild("待配置",null,null))
        assertEquals("✓ ✓",DashboardStatus.compactBuild("通过",LatestRelease("v1",4L,null),null))
    }

    @Test fun downloadChecksNeverSumDifferentPatchesOrTrustOldCache(){
        val assets=listOf("release.apk" to 1L)+(1..10).map{"from-$it.btpatch" to 1L}
        val (full,delta)=DashboardStatus.counts(assets)
        val (fm,dm)=DashboardStatus.maximums(assets)
        assertEquals(1L to 10L,full to delta)
        val r=LatestRelease("v449",full,delta,"",fm,dm)
        assertEquals(false to false,DashboardStatus.downloadChecks(r))
        assertEquals(true to false,DashboardStatus.downloadChecks(r.copy(fullMax=2L)))
        assertEquals(false to true,DashboardStatus.downloadChecks(r.copy(deltaMax=2L)))
        assertEquals(true to true,DashboardStatus.downloadChecks(r.copy(fullMax=2L,deltaMax=2L)))
        assertEquals(false to false,DashboardStatus.downloadChecks(LatestRelease("old",100L,100L)))
        assertEquals(true to true,DashboardStatus.downloadChecks(r,1))
        assertEquals(1L to 2L,DashboardStatus.maximums(assets+("new.btpatch" to 2L)))
    }

    @Test fun compactPushedTimeUsesDeviceZoneAndKeepsFullDetail() {
        val zone=java.util.TimeZone.getTimeZone("Asia/Shanghai")
        assertEquals("03日09",DashboardStatus.pushedTime("2026-12-03T01:41:10Z",false,zone))
        assertEquals("2026-12-03 09:41:10",DashboardStatus.pushedTime("2026-12-03T01:41:10Z",true,zone))
        assertEquals("—",DashboardStatus.pushedTime("",false,zone))
        assertEquals("—",DashboardStatus.pushedTime("bad",false,zone))
    }

    @Test fun refreshOutcomeReportsOnlyVisibleChangesAndReadErrors(){
        val old=RepoOverview(LatestRelease("v1",0L,null),null,Run("a","completed","success",""),"",null,"无记录")
        val next=old.copy(release=LatestRelease("v2",1L,null),build=Run("b","completed","failure",""))
        assertEquals(setOf("版本","整包","出包"),RefreshOutcome.compare(old,next).changed.keys)
        assertEquals("无变化",RefreshOutcome.compare(old,old).summary())
        assertTrue(RefreshOutcome.compare(null,old).first)
        val failed=RefreshOutcome.compare(old,old.copy(releaseError="读取失败",testNote="读取失败"))
        assertEquals(listOf("版本","测试"),failed.errors)
        assertTrue(failed.changed.isEmpty())
    }
}
