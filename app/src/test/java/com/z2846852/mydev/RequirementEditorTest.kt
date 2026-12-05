package com.z2846852.mydev

import org.junit.Assert.*
import org.junit.Test

class RequirementEditorTest {
    private val source="# Intro\n保留原文\n\n## 游戏\n| ID | 需求 | 验收 | 覆盖 |\n|---|---|---|---|\n| TG-UI-001 | 原始 | 验收 | [suite](../tests/suite.cjs) |\n\n## 其他说明\n尾部原样\n"
    @Test fun editPreservesUnrelatedMarkdownAndId(){
        val old=RequirementEditor.rows(source).single()
        val edited=RequirementEditor.edit(source,old.id,old.copy(requirement="新需求"))
        assertEquals(source.replace(" | 原始 | "," | 新需求 | "),edited)
        assertEquals(1,RequirementEditor.diff(source,edited).size)
        assertEquals(old.coverage,RequirementEditor.rows(edited).single().coverage)
    }
    @Test fun addDeleteAndRetiredIds(){
        val next=RequirementEditor.suggestId(source,"游戏")
        assertEquals("TG-UI-002",next)
        val added=RequirementEditor.edit(source,null,EditableRequirement(next,"游戏","新","验证","待自动化"))
        assertEquals(2,RequirementEditor.rows(added).size)
        val deleted=RequirementEditor.delete(added,next)
        assertEquals(1,RequirementEditor.rows(deleted).size)
        assertEquals("TG-UI-003",RequirementEditor.suggestId(deleted,"游戏"))
        assertTrue(RequirementEditor.diff(added,deleted).single().startsWith("- "))
        assertTrue(runCatching{RequirementEditor.edit(deleted,null,EditableRequirement(next,"游戏","新","验收","真机"))}.isFailure)
    }
    @Test fun rejectsDuplicateAndUnsafeCell(){
        val r=RequirementEditor.rows(source).single()
        assertTrue(runCatching{RequirementEditor.edit(source,null,r)}.isFailure)
        assertTrue(runCatching{RequirementEditor.edit(source,r.id,r.copy(requirement="a|b"))}.isFailure)
        assertTrue(runCatching{RequirementEditor.edit(source,r.id,r.copy(id="TG-UI-002"))}.isFailure)
    }
}
