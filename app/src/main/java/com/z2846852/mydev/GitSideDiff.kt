package com.z2846852.mydev

import com.z2846852.mykit.GitDiffView

import com.github.difflib.DiffUtils
import com.github.difflib.algorithm.myers.MeyersDiffWithLinearSpace

/** Independent read-only implementation; no Gitling code or repository checkout. */
internal object GitSideDiff {
    data class Row(val oldNo:Int?,val old:String?,val newNo:Int?,val new:String?,val changed:Boolean)
    private fun lines(text:String):List<String> = if(text.isEmpty()) emptyList() else text.split('\n')
    fun align(before:String,after:String):List<Row>{
        val a=lines(before);val b=lines(after)
        require(a.size+b.size<=100_000){"文件行数过大，无法在手机安全展示"}
        val out=ArrayList<Row>(maxOf(a.size,b.size))
        var i=0;var j=0
        fun same(until:Int,untilNew:Int){
            check(until-i==untilNew-j){"差异对齐失败"}
            while(i<until){
                check(a[i]==b[j]){"差异对齐失败"}
                out.add(Row(i+1,a[i],j+1,b[j],false));i++;j++
            }
        }
        // Linear-space Myers limits memory even for a complete diary reformat.
        val deltas=DiffUtils.diff(a,b,MeyersDiffWithLinearSpace<String>()).deltas
            .sortedWith(compareBy({it.source.position},{it.target.position}))
        var at=0
        while(at<deltas.size){
            val first=deltas[at++]
            val p=first.source.position;val q=first.target.position
            same(p,q)
            var ac=first.source.lines.size;var bc=first.target.lines.size
            // Some Myers implementations emit a replacement as adjacent delete and insert.
            // Align one contiguous changed block, not two independent red/green rows.
            while(at<deltas.size){
                val next=deltas[at]
                if(next.source.position!=p+ac||next.target.position!=q+bc)break
                ac+=next.source.lines.size;bc+=next.target.lines.size;at++
            }
            for(k in 0 until maxOf(ac,bc)){
                out.add(Row(if(k<ac)i+k+1 else null,if(k<ac)a[i+k] else null,
                    if(k<bc)j+k+1 else null,if(k<bc)b[j+k] else null,true))
            }
            i+=ac;j+=bc
        }
        same(a.size,b.size)
        return out
    }
    fun escape(s:String)=GitDiffView.escape(s)
    fun html(name:String,before:String,after:String):String=
        GitDiffView.html(name,align(before,after).map{r->GitDiffView.Line(r.oldNo,r.old,r.newNo,r.new,r.changed)})
}

/** Lanes follow real parent SHAs, not invented branch names. */
internal class GitHistoryLanes {
    data class Edge(val from:Int,val to:Int)
    data class Row(val node:Int,val before:Int,val after:Int,val incoming:Boolean,val edges:List<Edge>,val parents:List<Int>)
    private val lanes=mutableListOf<String>()
    fun next(sha:String,parents:List<String>):Row{
        val before=lanes.toList()
        val found=lanes.indexOf(sha)
        val node=if(found>=0)found else lanes.size
        if(found<0)lanes.add(sha)
        lanes.removeAt(node)
        var at=node
        for(p in parents.distinct())if(p !in lanes){lanes.add(at.coerceAtMost(lanes.size),p);at++}
        val edges=before.mapIndexedNotNull{i,id->if(id==sha)null else Edge(i,lanes.indexOf(id))}
        return Row(node,before.size,lanes.size,found>=0,edges,parents.distinct().map{lanes.indexOf(it)})
    }
}
