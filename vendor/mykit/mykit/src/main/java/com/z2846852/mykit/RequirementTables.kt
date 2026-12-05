package com.z2846852.mykit

/** Human-readable requirement registry and actual CI report; no inference from a green workflow. */
data class RequirementRow(val id:String,val requirement:String,val acceptance:String,val coverage:String,val group:String,val result:String="待验证")
data class RequirementSuite(val name:String,val results:List<String>,val link:String="")
data class RequirementReport(val sha:String,val rows:List<RequirementRow>,val columns:List<String>,val suites:List<RequirementSuite>)
data class RequirementPreview(val rows:List<RequirementRow>,val columns:List<String> = emptyList(),val suites:List<RequirementSuite> = emptyList(),val sha:String="",val note:String=""){
    // Suite success is evidence, not a user's acceptance or independent requirement result.
    val pending:Int get()=rows.count{!it.result.contains("关联通过") && it.result!="已搁置"}
}
object RequirementTables {
    private val id=Regex("[A-Z][A-Z0-9_-]*-[0-9]+")
    private val link=Regex("""\[([^\]]+)\]\(([^)]+)\)""")
    private fun plain(s:String)=link.replace(s){it.groupValues[1]}.replace("**","").trim()
    private fun cells(line:String):List<String> = line.trim().removePrefix("|").removeSuffix("|").split(Regex("""(?<!\\)\|""")).map{it.trim().replace("\\|","|")}
    private fun entries(text:String, report:Boolean):List<RequirementRow>{
        var group=""
        val found=linkedMapOf<String,RequirementRow>()
        text.lineSequence().forEach{raw->
            val line=raw.trim()
            if(line.startsWith("## "))group=line.removePrefix("## ")
            if(line.startsWith("### "))group=line.removePrefix("### ")
            if(!line.startsWith("|"))return@forEach
            val c=cells(line)
            if(c.isEmpty()||!id.matches(c[0]))return@forEach
            require(c.size==if(report)5 else 4){"需求表列数错误："+c[0]}
            require(c[1].isNotBlank()&&c[2].isNotBlank()&&!found.containsKey(c[0])){"重复或不完整需求："+c[0]}
            val status=if(report)when{
                c[4].contains("失败")->"关联失败"
                c[4].contains("通过")->"关联通过"
                c[4].contains("待自动化")->"待自动化"
                c[4].contains("真机")->"真机待验"
                else->"待验证"
            }else when(c[3]){"待自动化"->"待自动化";"真机"->"真机待验";"已搁置"->"已搁置";else->"待验证"}
            found[c[0]]=RequirementRow(c[0],plain(c[1]),plain(c[2]),plain(c[3]),group,status)
        }
        return found.values.toList()
    }
    fun registry(text:String)=entries(text,false)
    fun report(text:String):RequirementReport{
        val sha=Regex("""(?m)^测试源提交[：:]\s*([a-f0-9]{40})\s*$""").find(text)?.groupValues?.get(1)?:error("验收报告缺少源提交")
        var inTests=false
        var columns=emptyList<String>()
        val suites=mutableListOf<RequirementSuite>()
        text.lineSequence().forEach{raw->
            val line=raw.trim()
            if(line.startsWith("## "))inTests=line=="## 实际测试套件"
            if(!inTests||!line.startsWith("|"))return@forEach
            val c=cells(line)
            if(c.firstOrNull()=="套件"){columns=c.drop(1);return@forEach}
            if(c.firstOrNull()?.matches(Regex("[-: ]+"))!=false)return@forEach
            require(columns.isNotEmpty()&&c.size==columns.size+1){"测试表列数错误"}
            suites+=RequirementSuite(plain(c[0]),c.drop(1).map(::plain),link.find(c[0])?.groupValues?.get(2).orEmpty())
        }
        val rows=entries(text,true)
        require(rows.isNotEmpty()&&columns.isNotEmpty()&&suites.isNotEmpty()){"验收报告不完整"}
        return RequirementReport(sha,rows,columns,suites)
    }
    fun combine(registry:List<RequirementRow>, report:RequirementReport?, expectedSha:String?, note:String=""):RequirementPreview{
        if(report==null)return RequirementPreview(registry,note=note.ifBlank{"无验收报告"})
        val matches=expectedSha!=null&&expectedSha==report.sha
        val byId=report.rows.associateBy{it.id}
        val rows=registry.map{r->
            val evidence=byId[r.id]
            if(matches&&evidence!=null&&r.requirement==evidence.requirement&&r.acceptance==evidence.acceptance&&r.coverage==evidence.coverage)r.copy(result=evidence.result) else r
        }
        return RequirementPreview(rows,report.columns,report.suites,report.sha,
            if(!matches)"历史报告：源提交不匹配或未知；不计为当前通过" else "按关联测试套件统计，非独立用例或个人验收")
    }
}
