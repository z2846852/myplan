package com.z2846852.mydev

import android.app.Activity
import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebView
import android.widget.*
import java.util.concurrent.ExecutorService

/** Native navigation with a local, script-free two-column document. */
internal class GitHistoryViewer(private val activity:Activity,private val token:String,private val worker:ExecutorService){
    private fun dp(n:Int)=(n*activity.resources.displayMetrics.density).toInt()
    private val bg=Color.rgb(20,22,25)
    private val fg=Color.rgb(219,222,228)
    private val muted=Color.rgb(158,164,173)
    private fun text(s:String,size:Float=14f,color:Int=fg)=TextView(activity).apply{
        text=s;textSize=size;setTextColor(color);gravity=Gravity.CENTER_VERTICAL;setPadding(dp(8),dp(8),dp(8),dp(8))
    }
    private fun tap(s:String,action:()->Unit)=text(s).apply{
        minimumHeight=dp(48);isClickable=true;isFocusable=true;setOnClickListener{action()}
    }
    private fun line(parent:LinearLayout){parent.addView(View(activity).apply{setBackgroundColor(0xff33363c.toInt())},LinearLayout.LayoutParams(-1,dp(1)))}
    private fun column()=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(bg)}
    private fun dialog(view:View,immersive:Boolean=false)=Dialog(activity,android.R.style.Theme_Material_NoActionBar).apply{
        setContentView(view);setCanceledOnTouchOutside(false)
        if(immersive)window?.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        show();window?.setLayout(-1,-1)
    }
    private fun <T> load(d:Dialog,task:()->T,done:(Result<T>)->Unit){
        worker.execute{val result=runCatching(task);activity.runOnUiThread{if(d.isShowing&&!activity.isDestroyed)done(result)}}
    }
    fun open(repo:String,recentOnly:Boolean=false,loadedRecent:List<com.z2846852.mykit.RecentGitHistory.Commit>?=null,restore:((String)->Unit)?=null){
        val remote=GitHistoryRemote(activity.applicationContext,repo,token)
        val root=column();val header=tap("‹  "+repo+" · Git 历史"){};root.addView(header)
        val list=column();val scroll=ScrollView(activity).apply{addView(list)}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val d=dialog(root);header.setOnClickListener{d.dismiss()}
        val lanes=GitHistoryLanes()
        val shared=com.z2846852.mykit.RecentGitHistory(activity.applicationContext,repo,token)
        var pinned="";var page=1
        val more=tap("读取中…"){};root.addView(more)
        var busy=false
        fun fetch(){
            if(busy)return
            busy=true;more.text="读取中…";more.isEnabled=false
            load(d,{
                if(recentOnly) "" to (loadedRecent ?: shared.recent()).map{c->GitHistoryRemote.Commit(c.sha,c.message,c.author,c.date,c.parents)}
                else {val id=pinned.ifBlank{remote.head()};id to remote.history(id,page)}
            }){result->
                busy=false
                result.fold({(id,commits)->
                    pinned=id
                    for(c in commits){
                        val row=LinearLayout(activity).apply{gravity=Gravity.CENTER_VERTICAL}
                        val graph=GraphView(lanes.next(c.sha,c.parents))
                        row.addView(graph,LinearLayout.LayoutParams(graph.desiredWidth(),-1))
                        val details=column()
                        details.addView(text(c.message.lineSequence().firstOrNull().orEmpty(),15f))
                        details.addView(text(c.sha.take(8)+" · "+c.date.replace("T"," ").removeSuffix("Z")+" UTC · "+c.author,11f,muted).apply{setPadding(dp(8),0,dp(8),dp(8))})
                        row.addView(details,LinearLayout.LayoutParams(0,-2,1f))
                        row.minimumHeight=dp(64);row.isClickable=true;row.isFocusable=true
                        row.setOnClickListener{files(remote,c,restore,if(recentOnly)shared else null)}
                        list.addView(row);line(list)
                    }
                    page++
                    more.text=if(recentOnly) "最近 ${commits.size} 条 Git 提交" else if(commits.size==30)"加载更早的提交" else if(page==2&&commits.isEmpty())"没有提交" else "已到最早提交"
                    more.isEnabled=!recentOnly&&commits.size==30
                },{more.text="读取失败，点击重试："+(it.message?:"未知错误");more.isEnabled=true})
            }
        }
        more.setOnClickListener{fetch()};fetch()
    }
    private fun files(remote:GitHistoryRemote,c:GitHistoryRemote.Commit,restore:((String)->Unit)?,shared:com.z2846852.mykit.RecentGitHistory?){
        val root=column()
        val title=tap("‹  "+c.sha.take(8)+" · "+c.message.lineSequence().firstOrNull().orEmpty()){}
        root.addView(title)
        val list=column();root.addView(ScrollView(activity).apply{addView(list)},LinearLayout.LayoutParams(-1,0,1f))
        val d=dialog(root);title.setOnClickListener{d.dismiss()}
        if(restore!=null)root.addView(tap("从此提交恢复章节"){d.dismiss();restore(c.sha)})
        list.addView(text("读取变更文件…"))
        fun fetch(){
            load(d,{if(shared==null)remote.detail(c.sha) else shared.detail(c.sha).let{d->
                GitHistoryRemote.Detail(d.sha,d.parent,d.files.map{f->GitHistoryRemote.Changed(f.name,f.previous,f.status,f.additions,f.deletions,f.bytes)},d.capped)
            }}){result->
                list.removeAllViews()
                result.fold({detail->
                    if(c.parents.size>1)list.addView(text("合并提交：与第一个父提交对比",12f,muted))
                    if(detail.capped)list.addView(text("GitHub 最多返回 3000 个文件，可能不完整",12f,muted))
                    if(detail.files.isEmpty())list.addView(text("没有变更文件"))
                    detail.files.forEachIndexed{i,f->
                        val row=LinearLayout(activity).apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(50)}
                        row.addView(text(if(shared==null) f.name else f.name+"\n"+f.status+" · "+(f.bytes?.let{"$it B"}?:"大小未知"),14f),LinearLayout.LayoutParams(0,-2,1f))
                        row.addView(text("+${f.additions}",12f,0xff85d9a0.toInt()))
                        row.addView(text("−${f.deletions}",12f,0xfff39a9a.toInt()))
                        row.isClickable=true;row.isFocusable=true;row.setOnClickListener{diff(remote,detail,i)}
                        list.addView(row);line(list)
                    }
                },{list.addView(tap("读取失败，点击重试："+(it.message?:"未知错误")){list.removeAllViews();list.addView(text("读取中…"));fetch()})})
            }
        }
        fetch()
    }
    private fun diff(remote:GitHistoryRemote,detail:GitHistoryRemote.Detail,initial:Int){
        val frame=FrameLayout(activity).apply{setBackgroundColor(bg)}
        val web=WebView(activity).apply{
            setBackgroundColor(bg)
            settings.javaScriptEnabled=false;settings.allowFileAccess=false;settings.allowContentAccess=false
            settings.blockNetworkLoads=true;settings.setSupportZoom(true);settings.builtInZoomControls=true
            settings.displayZoomControls=false;settings.useWideViewPort=true;settings.loadWithOverviewMode=false
        }
        frame.addView(web,FrameLayout.LayoutParams(-1,-1))
        val floating=column().apply{gravity=Gravity.CENTER;background=GradientDrawable().apply{
            setColor(0x885d626a.toInt());cornerRadius=dp(24).toFloat()
        }}
        var index=initial;var request=0
        val up=tap("↑"){}.apply{gravity=Gravity.CENTER;contentDescription="上一个文件";textSize=22f}
        val progress=text("",10f).apply{gravity=Gravity.CENTER;setPadding(0,0,0,0)}
        val down=tap("↓"){}.apply{gravity=Gravity.CENTER;contentDescription="下一个文件";textSize=22f}
        floating.addView(up,LinearLayout.LayoutParams(dp(46),dp(44)))
        floating.addView(progress,LinearLayout.LayoutParams(dp(46),dp(18)))
        floating.addView(down,LinearLayout.LayoutParams(dp(46),dp(44)))
        frame.addView(floating,FrameLayout.LayoutParams(dp(46),-2,Gravity.END or Gravity.CENTER_VERTICAL).apply{rightMargin=dp(8)})
        val d=dialog(frame,true)
        val cache=object:LinkedHashMap<Int,String>(4,0.75f,true){
            override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Int,String>?)=size>2
        }
        fun display(html:String){web.loadDataWithBaseURL("https://diff.invalid/",html,"text/html","UTF-8","https://diff.invalid/");web.scrollTo(0,0)}
        fun message(s:String)= "<html><meta charset='utf-8'><body style='background:#141619;color:#ddd;padding:12px;overflow-wrap:anywhere'>"+GitSideDiff.escape(s)+"</body></html>"
        fun select(i:Int){
            if(i !in detail.files.indices)return
            index=i;val serial=++request
            up.isEnabled=i>0;up.alpha=if(up.isEnabled)1f else .3f
            down.isEnabled=i<detail.files.lastIndex;down.alpha=if(down.isEnabled)1f else .3f
            progress.text="${i+1}/${detail.files.size}"
            val f=detail.files[i]
            cache[i]?.let{display(it);return}
            display(message(f.name+"\n读取完整文件…"))
            load(d,{remote.compare(detail,f)}){result->
                if(serial!=request)return@load
                result.fold({html->cache[i]=html;display(html)},
                    {display(message(f.name+"：无法显示完整差异："+(it.message?:"未知错误")))})
            }
        }
        up.setOnClickListener{select(index-1)};down.setOnClickListener{select(index+1)}
        d.setOnDismissListener{request++;cache.clear();frame.removeView(web);web.destroy()}
        select(initial)
    }
    private inner class GraphView(private val row:GitHistoryLanes.Row):View(activity){
        private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
        private val palette=intArrayOf(0xff83aaff.toInt(),0xffc49aff.toInt(),0xff69cbb1.toInt(),0xffedb86c.toInt(),0xfff18b9d.toInt())
        private val widthLanes=maxOf(row.before,row.after,row.node+1).coerceAtLeast(1)
        fun desiredWidth()=dp(12+minOf(widthLanes,8)*12)
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            val step=(width-dp(10)).toFloat()/widthLanes
            fun x(i:Int)=dp(5)+step*(i+.5f)
            fun edge(from:Int,to:Int,y1:Float,y2:Float,color:Int){
                paint.color=color;paint.strokeWidth=dp(2).toFloat()
                canvas.drawLine(x(from),y1,x(to),y2,paint)
            }
            val mid=height/2f
            row.edges.forEach{edge(it.from,it.to,0f,height.toFloat(),palette[it.from%palette.size])}
            val col=palette[row.node%palette.size]
            if(row.incoming)edge(row.node,row.node,0f,mid,col)
            row.parents.forEach{edge(row.node,it,mid,height.toFloat(),palette[it%palette.size])}
            paint.color=col;canvas.drawCircle(x(row.node),mid,dp(4).toFloat(),paint)
        }
    }
}
