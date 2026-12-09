package com.z2846852.mykit

/**
 * Offline, read-only presentation for already aligned old/new lines. The host
 * owns alignment, repository access, file scope and any restore operation.
 */
object GitDiffView {
    data class Line(val oldNumber:Int?,val old:String?,val newNumber:Int?,val new:String?,val changed:Boolean)

    fun escape(text:String)=buildString{
        for(c in text)when(c){
            '&'->append("&amp;");'<'->append("&lt;");'>'->append("&gt;");'"'->append("&quot;")
            '\''->append("&#39;");else->append(c)
        }
    }

    /** Start indices of contiguous changed blocks, zero-based. */
    fun changeStarts(lines:List<Line>):List<Int> =
        lines.indices.filter{lines[it].changed&&(it==0||!lines[it-1].changed)}

    fun html(title:String,lines:List<Line>):String=buildString {
        val starts=changeStarts(lines)
        append("<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=5,user-scalable=yes'>")
        append("<meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; style-src 'unsafe-inline'\">")
        append("<style>html,body{margin:0;background:#141619;color:#d4d7db;font-family:monospace;font-size:12px}")
        append("header,nav,summary{padding:6px 8px;color:#a6aab0;overflow-wrap:anywhere;font:12px sans-serif}")
        append("nav{background:#262a30;border-top:1px solid #424750}.row{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr)}")
        append(".cell{display:grid;grid-template-columns:auto minmax(0,1fr);align-content:start;min-width:0;padding:2px 3px;white-space:pre-wrap;overflow-wrap:anywhere;tab-size:4;line-height:1.55}")
        append(".cell:first-child{border-right:1px solid #444}.num{color:#969ba3;padding-right:6px;min-width:2ch;user-select:none;text-align:right}")
        append(".old{background:#50282c;color:#ffd2d2}.new{background:#214932;color:#c5f5cf}.gap{background:#23262a}a{color:#a9caff;display:inline-block;padding:7px 9px}")
        append(":target{outline:2px solid #a9caff;outline-offset:-2px}</style></head><body><header>")
        append(escape(title));append("</header><div class='row'><div class='cell'>修改前</div><div class='cell'>修改后</div></div>")
        fun render(row:Line){
            append("<div class='row'>")
            fun cell(number:Int?,value:String?,tint:String){
                val style=if(number==null)" gap" else if(row.changed)" "+tint else ""
                append("<div class='cell").append(style).append("'><span class='num'>")
                append(number?.toString().orEmpty()).append("</span><span>")
                append(escape(value.orEmpty())).append("</span></div>")
            }
            cell(row.oldNumber,row.old,"old");cell(row.newNumber,row.new,"new")
            append("</div>")
        }
        if(starts.isEmpty())append("<header>没有差异</header>")
        var next=0
        // Keep the first difference in view without JS, scrolling races, or consuming the
        // unchanged prefix: readers can open it when they need full context.
        val fold=(starts.firstOrNull()?.minus(2)?:0).coerceAtLeast(0)
        if(fold>0){
            append("<details><summary>展开前 ").append(fold).append(" 行未改正文</summary>")
            for(i in 0 until fold)render(lines[i])
            append("</details>")
        }
        for(i in fold until lines.size){
            if(next<starts.size&&i==starts[next]){
                val position=next+1
                append("<nav id='change-").append(position).append("' aria-label='差异导航'>第 ")
                append(position).append(" / ").append(starts.size).append(" 处")
                if(position>1)append(" <a href='#change-").append(position-1).append("'>上一处</a>")
                if(position<starts.size)append(" <a href='#change-").append(position+1).append("'>下一处</a>")
                append("</nav>")
                next++
            }
            render(lines[i])
        }
        append("</body></html>")
    }
}
