package com.z2846852.mydev
import org.junit.Assert.*
import org.junit.Test
class SyncDiagnosticTest {
    @Test fun boardRefreshReportsStatusWithoutExposingPrivatePayload(){
        val error=com.z2846852.mykit.GitHubClient.HttpError(404,null)
        assertTrue(SyncDiagnostic.boardRefreshMessage(error).contains("HTTP 404"))
        assertTrue(SyncDiagnostic.boardRefreshMessage(error).contains("My Diary"))
        val message=SyncDiagnostic.boardRefreshMessage(IllegalArgumentException("private payload"))
        assertTrue(message.contains("保留旧缓存"))
        assertFalse(message.contains("private payload"))
    }

 @Test fun authAndLimitStopButIndividualConflictDoesNot(){
    assertTrue(SyncDiagnostic.shouldStop(401));assertTrue(SyncDiagnostic.shouldStop(403))
    assertTrue(SyncDiagnostic.shouldStop(429));assertFalse(SyncDiagnostic.shouldStop(422));assertFalse(SyncDiagnostic.shouldStop(409))
    assertTrue(SyncDiagnostic.shouldStop(422,true))
 }
 @Test fun preservesActualError(){
    val message=SyncDiagnostic.message(422,"Invalid request","20",false,"ABC")
    assertTrue(message.contains("Invalid request"));assertTrue(message.contains("ABC"));assertTrue(message.contains("20"))
 }
}
