package com.z2846852.mydev

/** Lossless editing of recognized four-column AR rows, retaining all unrelated Markdown. */
internal data class EditableRequirement(val id:String,val group:String,val requirement:String,val acceptance:String,val coverage:String){
    fun line()="| "+listOf(id,requirement,acceptance,coverage).joinToString(" | ")+" |"
}
internal data class RequirementDocument(val branch:String,val sha:String,val text:String,val diaryBranch:String?=null)
internal data class RequirementDraft(val branch:String,val sha:String,val original:String,val edited:String)

internal object RequirementEditor {
    private val idPattern=Regex("[A-Z][A-Z0-9_-]*-[0-9]+")
    private val retired=Regex("<!-- retired-requirement-id: ([A-Z][A-Z0-9_-]*-[0-9]+) -->")
    private data class Located(val index:Int,val row:EditableRequirement)
    private fun locations(text:String):List<Located>{
        var group=""
        val seen=hashSetOf<String>()
        val out=mutableListOf<Located>()
        text.split('\n').forEachIndexed{i,raw->
            val line=raw.trim()
            if(line.startsWith("## "))group=line.removePrefix("## ").trim()
            if(line.startsWith("### "))group=line.removePrefix("### ").trim()
            if(!line.startsWith("|"))return@forEachIndexed
            val c=line.removePrefix("|").removeSuffix("|").split(Regex("(?<!\\\\)\\|")).map{it.trim()}
            if(c.isEmpty()||!idPattern.matches(c[0]))return@forEachIndexed
            require(c.size==4&&c[1].isNotBlank()&&c[2].isNotBlank()&&seen.add(c[0])){"需求表格式或 ID 异常："+c[0]}
            out+=Located(i,EditableRequirement(c[0],group,c[1],c[2],c[3]))
        }
        return out
    }
    fun rows(text:String)=locations(text).map{it.row}
    private fun reserved(text:String)=rows(text).map{it.id}.toSet()+retired.findAll(text).map{it.groupValues[1]}.toSet()
    private fun validField(s:String)=s.isNotBlank()&&s.none{it=='|'||it=='\n'||it=='\r'}
    private fun validate(r:EditableRequirement){
        require(idPattern.matches(r.id)&&validField(r.requirement)&&validField(r.acceptance)&&validField(r.coverage)){"ID/需求/验收/覆盖不能为空；字段不支持竖线或换行"}
        require(r.group.isNotBlank()&&r.group.none{it=='\n'||it=='\r'||it=='|'||it=='#'}){"分组无效"}
    }
    fun suggestId(text:String,group:String):String{
        val groupRows=rows(text).filter{it.group==group}
        val example=groupRows.lastOrNull()?.id?:rows(text).lastOrNull()?.id?:return "AR-001"
        val prefix=example.substringBeforeLast("-")+"-"
        val width=example.substringAfterLast("-").length
        val last=reserved(text).filter{it.startsWith(prefix)}.mapNotNull{it.removePrefix(prefix).toIntOrNull()}.maxOrNull()?:0
        return prefix+(last+1).toString().padStart(width,'0')
    }
    fun edit(text:String,oldId:String?,row:EditableRequirement):String{
        validate(row)
        val loc=locations(text);val old=loc.firstOrNull{it.row.id==oldId}
        if(oldId!=null){
            require(old!=null&&row.id==oldId&&row.group==old.row.group){"现有 ID 和分组不可改"}
            val lines=text.split('\n').toMutableList()
            lines[old.index]=row.line()
            return lines.joinToString("\n").also{rows(it)}
        }
        require(row.id !in reserved(text)){"ID 已存在或已退役，请使用新 ID"}
        val group=loc.filter{it.row.group==row.group}
        if(group.isNotEmpty()){
            val lines=text.split('\n').toMutableList()
            lines.add(group.last().index+1,row.line())
            return lines.joinToString("\n").also{rows(it)}
        }
        // New groups are appended; never rewrite existing sections.
        return (text.trimEnd()+"\n\n## "+row.group+"\n\n| ID | 自然语言需求 | 可观察验收条件 | 验收测试 / 覆盖 |\n|---|---|---|---|\n"+row.line()+"\n").also{rows(it)}
    }
    fun delete(text:String,id:String):String{
        val loc=locations(text).firstOrNull{it.row.id==id}?:error("需求不存在")
        val lines=text.split('\n').toMutableList();lines.removeAt(loc.index)
        // Keep a tombstone so deleted stable IDs are not reused.
        return (lines.joinToString("\n").trimEnd()+"\n\n<!-- retired-requirement-id: "+id+" -->\n").also{rows(it)}
    }
    fun diff(before:String,after:String):List<String>{
        val a=rows(before).associateBy{it.id};val b=rows(after).associateBy{it.id}
        return (a.keys+b.keys).mapNotNull{id->
            val old=a[id];val new=b[id]
            when{old==new->null;old==null->"+ "+new!!.id+" · "+new.requirement+"\n验收："+new.acceptance+"\n覆盖："+new.coverage
                new==null->"- "+old.id+" · "+old.requirement+"\n验收："+old.acceptance+"\n覆盖："+old.coverage
                else->"~ "+id+"\n旧："+old.requirement+"\n验收："+old.acceptance+"\n覆盖："+old.coverage+"\n新："+new.requirement+"\n验收："+new.acceptance+"\n覆盖："+new.coverage}
        }
    }
}
