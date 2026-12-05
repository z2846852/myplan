package com.z2846852.mydev

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek
import java.util.concurrent.ExecutorService

internal class DeliveryArchiveView(
    private val activity:Activity,private val controls:LinearLayout,private val body:LinearLayout,
    private val owner:String,private val token:String,private val excluded:Set<String>,private val initialRepo:String?,
    private val completedOnly:Boolean,private val currentFeedback:List<ArchiveEntry>,private val worker:ExecutorService,
    private val active:()->Boolean,private val back:()->Unit,private val openUrl:(String)->Unit,
    private val liveCards:Map<String,BoardCard> = emptyMap(),private val reopen:(BoardCard)->Unit = {}
){
    private val palette=DevColors
    private val cache=DeliveryArchiveCache(activity.applicationContext,owner.lowercase(java.util.Locale.ROOT)+"\n"+token)
    private val remote=DeliveryArchiveRemote(activity.applicationContext,token)
    private val list=column()
    private val months=column()
    private val notice=label("",12f)
    private val tabs=horizontal()
    private val search=EditText(activity)
    private var cachedRepos=emptyList<String>()
    private var archive=emptyList<ArchiveEntry>()
    private var days=emptyList<CalendarDay>()
    private var local=JSONObject()
    private var repo=initialRepo
    private var kind=ArchiveKind.FEATURE
    private var day:String?=null
    private var query=""
    private var limit=40
    private var progress:String?=null
    private var scanNote=""
    private val selected=linkedSetOf<String>()
    private val refresh=tap("刷新"){refresh()}
    private val project=tap("全部项目"){pick()}
    private val dateFilter=tap("日期"){pickDay()}
    private val info=tap("覆盖···"){coverage()}
    private val localTags=listOf("待清洗","已复盘","可复用","建议合并")
    private fun dp(n:Int)=(n*activity.resources.displayMetrics.density).toInt()
    private fun shape(color:Int,radius:Int=8)=GradientDrawable().apply{setColor(color);cornerRadius=dp(radius).toFloat()}
    private fun label(s:String,size:Float=14f)=TextView(activity).apply{
        text=s;textSize=size;setTextColor(palette.text);setPadding(dp(8),dp(5),dp(8),dp(5));gravity=Gravity.CENTER_VERTICAL
    }
    private fun tap(s:String,run:()->Unit)=label(s,13f).apply{
        gravity=Gravity.CENTER;minHeight=dp(48);setTextColor(palette.blue)
        isFocusable=true;setOnClickListener{run()}
    }
    private fun column()=LinearLayout(activity).apply{orientation=LinearLayout.VERTICAL}
    private fun horizontal()=LinearLayout(activity).apply{gravity=Gravity.CENTER_VERTICAL}
    private fun item(parent:LinearLayout,view:View,weighted:Boolean=false){
        parent.addView(view,LinearLayout.LayoutParams(if(weighted)0 else -1,-2,if(weighted)1f else 0f))
    }
    private fun ui(run:()->Unit)=activity.runOnUiThread{if(active()&&!activity.isDestroyed)run()}

    fun show(){
        cachedRepos=loadRepos()
        if(repo!=null&&cachedRepos.isNotEmpty()&&cachedRepos.none{it.equals(repo,true)})repo=null
        local=cache.read("labels")?:JSONObject()
        val row=horizontal()
        row.addView(tap("‹ 看板",back),LinearLayout.LayoutParams(dp(65),dp(48)))
        item(row,project,true);row.addView(refresh,LinearLayout.LayoutParams(dp(57),dp(48)))
        controls.addView(row)
        controls.addView(tabs)
        val tools=horizontal();item(tools,dateFilter,true);item(tools,info,true)
        search.apply{
            hint="搜索标题、编号或标签";isSingleLine=true;textSize=13f;setHintTextColor(palette.muted);setTextColor(palette.text)
            addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){query=s?.toString().orEmpty().trim();reset()}
                override fun afterTextChanged(s:Editable?){}
            })
        }
        item(tools,search,true)
        body.addView(months);body.addView(tools);body.addView(notice);body.addView(list)
        body.isFocusableInTouchMode=true;body.requestFocus()
        refresh.isEnabled=false
        worker.execute{
            val acc=runCatching{readArchive(cachedRepos)}
            val cal=runCatching{readCalendar()}.getOrDefault(emptyList())
            ui{
                acc.onSuccess{archive=it}.onFailure{scanNote="本机缓存读取失败，可以刷新"}
                days=cal;renderCalendar();render()
            }
        }
    }

    private fun loadRepos():List<String>{
        val a=cache.read("projects")?.optJSONArray("repos")?:return emptyList()
        return (0 until a.length()).map{a.getString(it)}.filter{DeliveryArchive.forAccount(it,owner,excluded)}
    }
    private fun sourceKey(repo:String,name:String)=DeliveryArchive.key(repo)+"/"+name
    private fun readArchive(repos:List<String>):List<ArchiveEntry>{
        val central=cache.source("central")?.rows.orEmpty().filter{
            it.repo=="unassigned"||DeliveryArchive.forAccount(it.repo,owner,excluded)
        }
        val rest=repos.flatMap { repo ->
            listOf("issues","commits","formal","legacy","legacy-requirements").flatMap{cache.source(sourceKey(repo,it))?.rows.orEmpty()}
        }
        val cachedByKey=central.associateBy{it.key}
        val overlay=currentFeedback.map{row->row.copy(day=row.day.ifBlank{cachedByKey[row.key]?.day.orEmpty()})}
        return DeliveryArchive.reconcile(overlay+central+rest)
    }
    private fun readCalendar()=cache.read("calendar")?.optJSONArray("days")?.let{
        (0 until it.length()).map{n->it.getJSONObject(n).let{j->CalendarDay(j.getString("day"),j.getInt("count"),j.getInt("level"))}}
    }.orEmpty()
    private fun refresh(){
        if(progress!=null)return
        progress="正在读取 GitHub 仓库…";render()
        val prior=cachedRepos
        worker.execute{
          try {
            val notes=mutableListOf<String>()
            val projectList=runCatching{remote.projects(owner,excluded)}.fold({rs->
                cache.put("projects",JSONObject().put("repos",JSONArray(rs)));rs
            },{notes.add("项目列表读取失败，保留旧范围");prior})
            val scanning=mutableListOf<String>()
            fun attempt(key:String,name:String,load:()->ArchiveSource){
                try{
                    val s=load();cache.put(key,s)
                    if(s.note.isNotBlank())scanning.add("$name：${s.note}")
                }catch(e:Exception){
                    val http=e as? com.z2846852.mykit.GitHubClient.HttpError
                    scanning.add("$name：读取失败"+(http?.let{"（HTTP ${it.status}）"}?:"")+"，保留旧缓存")
                }
            }
            val central="$owner/mydev"
            if(DeliveryArchive.forAccount(central,owner,excluded))attempt("central","中央反馈"){remote.feedback(central,excluded,true)}
            runCatching{remote.calendar(owner)}.onSuccess{result->
                cache.put("calendar",JSONObject().put("days",JSONArray(result.map{
                    JSONObject().put("day",it.day).put("count",it.count).put("level",it.level)
                })))
            }.onFailure{notes.add("官方日历未更新，检查 PAT；若有旧数据则保留")}
            for((i,p) in projectList.withIndex()){
                ui{progress="读取 ${i+1}/${projectList.size} · "+p.substringAfter('/');status()}
                val a=sourceKey(p,"issues");val b=sourceKey(p,"commits")
                attempt(a,"$p · Issue / PR"){remote.issues(p)}
                attempt(b,"$p · Git"){remote.commits(p,cache.source(a)?.rows.orEmpty(),cache.source(b))}
                attempt(sourceKey(p,"formal"),"$p · 正式需求"){remote.formal(p)}
                if(p.substringAfter('/').equals("Window",true))attempt(sourceKey(p,"legacy-requirements"),"$p · 旧需求表"){remote.legacyRequirements(p)}
                if(!p.equals(central,true))attempt(sourceKey(p,"legacy"),"$p · 旧反馈"){remote.feedback(p,excluded,false)}
            }
            val allNotes=notes+scanning
            cache.put("coverage",JSONObject().put("stamp",java.time.Instant.now().toString()).put("count",projectList.size)
                .put("notes",JSONArray(allNotes)))
            val updated=readArchive(projectList); val cal=readCalendar()
            ui{
                archive=updated;days=cal;cachedRepos=projectList;progress=null;scanNote=""
                if(repo!=null&&projectList.none{it.equals(repo,true)})repo=null
                renderCalendar();reset()
            }
          } catch(e:Exception) {
            ui{progress=null;scanNote="归档刷新未完成，已保存的来源仍在本机";render()}
          }
        }
    }
    private fun coverage(){
        val c=cache.read("coverage")
        val n=c?.optJSONArray("notes")
        val out=if(n==null)"还没有刷新记录。" else (0 until n.length()).joinToString("\n"){n.getString(it)}
            .ifBlank{"已扫描的来源未报告错误。"}
        AlertDialog.Builder(activity).setTitle("覆盖与来源")
            .setMessage((c?.let{"扫描了 ${it.optInt("count")} 个项目 · "+it.optString("stamp")+"\n\n"}?:"")+out+
                "\n\n项目仅限当前账号、未排除的仓库；不扫描日记或健康数据。Git 读取默认分支，按明确关联去重。点子和需求状态不会被历史归档改写。")
            .setPositiveButton("关闭",null).show()
    }
    private fun pick(){
        val options=listOf("全部项目")+cachedRepos.map{it.substringAfter('/')}
        AlertDialog.Builder(activity).setTitle("历史所属仓库").setItems(options.toTypedArray()){_,i->
            repo=cachedRepos.getOrNull(i-1);reset()
        }.show()
    }
    private fun pickDay(){
        if(day!=null){day=null;renderCalendar();reset();return}
        if(days.isEmpty())return
        val now=LocalDate.now(ZoneOffset.UTC)
        val dialog=DatePickerDialogCompat(now){value->
            day=value.toString();renderCalendar();reset()
        }
        dialog.show()
    }
    private fun DatePickerDialogCompat(now:LocalDate,select:(LocalDate)->Unit)=android.app.DatePickerDialog(activity,{_,y,m,d->
        select(LocalDate.of(y,m+1,d))
    },now.year,now.monthValue-1,now.dayOfMonth)
    private fun renderCalendar(){
        months.removeAllViews()
        val title=label("GitHub 贡献日历",16f).apply{setTypeface(typeface,Typeface.BOLD)}
        months.addView(title)
        val selectedDate=days.firstOrNull{it.day==day}
        months.addView(label(if(days.isEmpty())"点「刷新」读取 GitHub 官方日历" else if(day!=null)
            "${day} · ${selectedDate?.let{"${it.count} 次贡献"}?:"不在日历范围"} · 下面按此日筛选"
            else "最近一年 · 点日期看当天贡献与归档 · 左滑可看较新月份",12f).apply{setTextColor(palette.muted)})
        if(days.isEmpty())return
        val dayMap=days.associateBy{it.day}
        val last=LocalDate.parse(days.last().day)
        val start=LocalDate.parse(days.first().day).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val layout=horizontal();layout.gravity=Gravity.TOP
        val scroll=HorizontalScrollView(activity).apply{isHorizontalScrollBarEnabled=true;addView(layout)}
        val tones=intArrayOf(0xff253244.toInt(),0xff285046.toInt(),0xff267158.toInt(),0xff2a966e.toInt(),0xff57c995.toInt())
        var week=start;var focused:View?=null
        while(!week.isAfter(last)){
            val col=column()
            val month=(0L..6L).map{week.plusDays(it)}.firstOrNull{it.dayOfMonth==1}
            col.addView(label(month?.let{"${it.monthValue}月"}.orEmpty(),10f).apply{setPadding(0,0,0,0);maxLines=1},
                LinearLayout.LayoutParams(dp(23),dp(18)))
            for(offset in 0L..6L){
                val d=dayMap[week.plusDays(offset).toString()]
                val view=View(activity)
                if(d!=null){
                    view.background=shape(tones[d.level.coerceIn(0,4)],3).apply{if(d.day==day)setStroke(dp(2),palette.text)}
                    view.contentDescription="${d.day}，${d.count} 次贡献";view.isFocusable=true
                    view.setOnClickListener{day=if(day==d.day)null else d.day;renderCalendar();reset()}
                    if(d.day==day)focused=col
                }
                col.addView(view,LinearLayout.LayoutParams(dp(19),dp(18)).apply{setMargins(dp(2),0,dp(2),dp(3))})
            }
            layout.addView(col);week=week.plusWeeks(1)
        }
        months.addView(scroll)
        val position=focused
        scroll.post{if(position==null)scroll.fullScroll(View.FOCUS_RIGHT) else scroll.scrollTo((position.left-scroll.width/2).coerceAtLeast(0),0)}
    }
    private fun state(key:String)=local.optJSONObject(key)
    private fun effective(row:ArchiveEntry)=state(row.key)?.optString("kind")?.takeIf{it.isNotBlank()}
        ?.let{runCatching{ArchiveKind.valueOf(it)}.getOrNull()}?:row.kind
    private fun filtered()=archive.filter{r->
        (repo==null||r.repo.equals(repo,true))&&
            (day==null||r.day==day)&&(query.isBlank()||r.title.contains(query,true)||r.repo.contains(query,true)
                ||r.key.contains(query,true)||r.urls.any{it.contains(query,true)}||
                state(r.key)?.optString("tag").orEmpty().contains(query,true))
    }
    private fun reset(){selected.clear();limit=40;render()}
    private fun status(){
        refresh.isEnabled=progress==null
        project.text=(repo?.substringAfter('/')?:"全部项目")+" ▾"
        dateFilter.text=day?.let{it.takeLast(5)+" ×"}?:"选日期"
        val c=cache.read("coverage")
        val problemCount=c?.optJSONArray("notes")?.length()?:0
        notice.text=progress?:scanNote.ifBlank{
            if(c==null)"手动刷新一次，之后可离线看归档。"
            else "${cachedRepos.size} 个项目 · ${if(problemCount==0)"已缓存" else "$problemCount 条覆盖提示"} · 按月分批，标记仅本机"
        }
        notice.setTextColor(palette.muted)
    }
    private fun render(){
        status()
        val filtered=filtered()
        tabs.removeAllViews()
        val kinds=if(completedOnly)ArchiveKind.entries.take(2) else ArchiveKind.entries
        kinds.forEach{k->
            item(tabs,tap(k.caption+"\n"+filtered.count{effective(it)==k}){kind=k;reset()}.apply{
                textSize=12f;isSelected=k==kind;background=shape(if(isSelected)palette.selected else palette.panel)
            },true)
        }
        list.removeAllViews()
        val matched=filtered.filter{effective(it)==kind}
        if(matched.isEmpty()){list.addView(label(if(progress!=null)"读取中，已有缓存会保留" else "当前筛选没有记录",13f));return}
        val selectable=kind==ArchiveKind.BUG||kind==ArchiveKind.FEATURE
        if(selectable){
            val bar=horizontal()
            item(bar,tap(if(selected.size==matched.size)"取消全选" else "全选 ${matched.size}") {
                if(selected.size==matched.size)selected.clear() else selected.addAll(matched.map{it.key})
                render()
            },true)
            item(bar,tap("批量整理 ${selected.size}"){batchAction(matched.filter{it.key in selected})}.apply{
                isEnabled=selected.isNotEmpty();alpha=if(isEnabled)1f else .45f
            },true)
            list.addView(bar)
        }
        matched.take(limit).groupBy{it.day.take(7).ifBlank{"日期未记"}}.forEach{(m,part)->
            val full=matched.count{it.day.take(7).ifBlank{"日期未记"}==m}
            val header=horizontal()
            item(header,label("$m · $full 条",14f).apply{setTypeface(typeface,Typeface.BOLD)},true)
            if(selectable) item(header,tap("选择本月"){
                val keys=matched.filter{it.day.take(7).ifBlank{"日期未记"}==m}.map{it.key}
                if(keys.all{it in selected})selected.removeAll(keys.toSet()) else selected.addAll(keys)
                render()
            },true)
            list.addView(header)
            part.forEach{r->record(r,selectable,matched)}
        }
        if(matched.size>limit)list.addView(tap("再显示 ${minOf(40,matched.size-limit)} 条"){limit+=40;render()})
    }
    private fun record(r:ArchiveEntry,selectable:Boolean,matched:List<ArchiveEntry>){
        val line=horizontal();line.background=shape(palette.panel,7)
        val entry=column()
        val heading=label(r.title.ifBlank{"未命名"},14f).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
        entry.addView(heading)
        val meta=listOf(r.repo.substringAfter('/'),r.day,r.badge,state(r.key)?.optString("tag").orEmpty())
            .filter{it.isNotBlank()}.joinToString(" · ")
        entry.addView(label(meta,11f).apply{setTextColor(palette.muted)})
        entry.isFocusable=true;entry.setOnClickListener{
            val live=liveCards[r.key]
            val box=AlertDialog.Builder(activity).setTitle(r.title.take(94)).setMessage(meta+"\n\n"+(live?.detail ?: r.urls.joinToString("\n")))
                .setPositiveButton("关闭",null)
            val safe=r.urls.filter{it.matches(Regex("""https://github\.com/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+/(?:commit/[a-f0-9]{40}|issues/\d+|pull/\d+|releases/tag/[\w.-]+|blob/HEAD/(?:docs/(?:REQUIREMENTS\.md|requirements\.json)|TODO\.md|todo\.txt|%E9%9C%80%E6%B1%82\.txt))"""))}
            if(safe.isNotEmpty())box.setNeutralButton("查看证据"){_,_->
                AlertDialog.Builder(activity).setTitle("GitHub 证据").setItems(safe.toTypedArray()){_,x->openUrl(safe[x])}.show()
            }
            if(completedOnly&&live!=null&&PendingReview.canReopen(live)){
                box.setNegativeButton("打回到未开始"){_,_->reopen(live)}
            }else if(!selectable&&r.badge in setOf("Issue 按完成关闭","PR 已合并","默认分支提交，语义待核对")){
                box.setNegativeButton("更正类别"){_,_->reclassify(listOf(r))}
            }
            box.show()
        }
        item(line,entry,true)
        if(selectable){
            val check=CheckBox(activity).apply{
                contentDescription="选择 "+r.title;isChecked=r.key in selected
                setButtonTintList(android.content.res.ColorStateList.valueOf(palette.blue))
                setOnCheckedChangeListener{_,checked->
                    if(checked)selected.add(r.key) else selected.remove(r.key)
                    // Rebuild the batch controls so keyboard and touch see the same selection count.
                    updateBatch(matched)
                }
            }
            line.addView(check,LinearLayout.LayoutParams(dp(48),dp(48)))
        }
        list.addView(line,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(3)})
    }
    private fun updateBatch(matched:List<ArchiveEntry>){
        val bar=list.getChildAt(0) as? LinearLayout ?: return
        val a=bar.getChildAt(0) as? TextView
        a?.text=if(selected.size==matched.size)"取消全选" else "全选 ${matched.size}"
        val b=bar.getChildAt(1) as? TextView
        b?.apply{text="批量整理 ${selected.size}";isEnabled=selected.isNotEmpty();alpha=if(isEnabled)1f else .45f}
    }
    private fun modify(rows:List<ArchiveEntry>,field:String,value:String){
        rows.forEach{r->
            val entry=local.optJSONObject(r.key)?:JSONObject().also{local.put(r.key,it)}
            if(value.isEmpty())entry.remove(field) else entry.put(field,value)
        }
        try{cache.put("labels",local)}
        catch(e:Exception){local=cache.read("labels")?:JSONObject();Toast.makeText(activity,"本机标记未保存",Toast.LENGTH_SHORT).show()}
        reset()
    }
    private fun reclassify(rows:List<ArchiveEntry>){
        val choices=listOf(ArchiveKind.FEATURE,ArchiveKind.BUG,ArchiveKind.CHECK)
        AlertDialog.Builder(activity).setTitle("更正本机分类 · 不改 GitHub").setItems((choices.map{it.caption}+"恢复自动分类").toTypedArray()){_,i->
            modify(rows,"kind",choices.getOrNull(i)?.name.orEmpty())
        }.show()
    }
    private fun batchAction(rows:List<ArchiveEntry>){
        if(rows.isEmpty())return
        val actions=listOf("复制为复盘清单","更正已完成类别")+localTags.map{"标记为"+it}+listOf("清除本机标记")
        AlertDialog.Builder(activity).setTitle("整理所选 ${rows.size} 条").setItems(actions.toTypedArray()){_,i->
            when(i){
                0->{
                    val text=rows.joinToString("\n"){r->
                        "- ${r.day} · ${r.repo} · ${r.title} [${r.badge}] "+r.urls.joinToString(" ")
                    }
                    if(text.length>400_000){Toast.makeText(activity,"所选批次过大，请按月复制",Toast.LENGTH_LONG).show();return@setItems}
                    val clipboard=activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip=ClipData.newPlainText("myplan 复盘清单",text)
                    if(android.os.Build.VERSION.SDK_INT>=24)clip.description.extras=android.os.PersistableBundle().apply{
                        putBoolean("android.content.extra.IS_SENSITIVE",true)
                    }
                    clipboard.setPrimaryClip(clip)
                    Toast.makeText(activity,"已复制 ${rows.size} 条",Toast.LENGTH_SHORT).show()
                }
                1->reclassify(rows)
                else->modify(rows,"tag",localTags.getOrNull(i-2).orEmpty())
            }
        }.show()
    }
}
