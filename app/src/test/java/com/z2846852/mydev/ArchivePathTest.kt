package com.z2846852.mydev
import org.junit.Test
import org.junit.Assert.*
class ArchivePathTest {
    @Test fun pathIsScoped(){
        val id="12345678-1234-1234-1234-123456789abc"
        assertTrue(ArchivePath.validPath("data/events/belief/2026-12-01/$id.json"))
        assertFalse(ArchivePath.validPath("data/events/../2026-12-01/$id.json"))
        assertFalse(ArchivePath.validPath(".github/workflows/$id.json"))
        assertFalse(ArchivePath.validRepo("owner/.."))
        assertFalse(ArchivePath.validRepo("owner/repo?x=y"))
        assertTrue(ArchivePath.validRepo("owner/my-soul"))
    }

    @Test fun onlyUsefulRecordsAreUploadable(){
        val id="12345678-1234-1234-1234-123456789abc"
        for(kind in listOf("belief")){
            assertTrue(ArchivePath.syncablePath("data/events/$kind/2026-12-02/$id.json"))
        }
        for(kind in listOf("repositories","development","releases","diary","downloads")){
            val path="data/events/$kind/2026-12-02/$id.json"
            assertTrue(ArchivePath.validPath(path))
            assertFalse(ArchivePath.syncablePath(path))
        }
        assertFalse(ArchivePath.syncablePath("data/events/downloads/../$id.json"))
        assertTrue(ArchivePath.disposableKind("repositories"))
        assertTrue(ArchivePath.disposableKind("diary"))
        assertFalse(ArchivePath.disposableKind("belief"))
        assertFalse(ArchivePath.disposableKind("downloads"))
    }
}
