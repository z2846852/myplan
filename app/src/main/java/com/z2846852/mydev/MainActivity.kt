package com.z2846852.mydev

import android.app.Activity
import com.z2846852.mykit.RequirementPreview
import android.app.AlertDialog
import android.os.Bundle
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.WindowInsets
import android.os.Build
import com.z2846852.mykit.UpdateConfig
import com.z2846852.mykit.UpdateManager
import com.z2846852.mykit.UploadActionBar
import android.net.Uri
import android.text.InputType
import android.view.View
import android.widget.*
import com.z2846852.mykit.SecureStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity:Activity() {
    private val executor=Executors.newSingleThreadExecutor()
    private val dashboardBulk=Executors.newSingleThreadExecutor()
    private val autoHandler=android.os.Handler(android.os.Looper.getMainLooper())
    private var autoTask:Runnable?=null
    private val uploadDelay=ReviewUploadDelay()
    private fun uploadQuietMinutes()=BoardSyncTiming.upload(prefs.getInt("board_upload_quiet_minutes",2))
    private fun refreshAgeMinutes()=BoardSyncTiming.refresh(prefs.getInt("board_refresh_age_minutes",10))
    private fun uploadQuietMs()=uploadQuietMinutes()*60_000L
    private fun rearmAutoUpload(){
        val task=autoTask?:return
        autoHandler.removeCallbacks(task)
        val remaining=uploadDelay.remaining(android.os.SystemClock.elapsedRealtime(),uploadQuietMs())?:return
        autoHandler.postDelayed(task,remaining)
    }
    private var boardRefreshing=false
    private var boardRefreshObserver:((String)->Unit)?=null
    private var lastBoardAutoAttempt:Long?=null
    private var reopenCard:BoardCard?=null
    private fun cancelAutoUpload(){
        autoTask?.let{autoHandler.removeCallbacks(it)}
        autoTask=null;uploadDelay.cancel()
    }
    private val boardUploadGate=PlanUploadGate()
    private var boardUploadPhase=""
    private var boardUploadStep=0
    private var boardUploadObserver:(()->Unit)?=null
    private var editorUploadBar:ProgressBar?=null
    private var editorUploadMessage:TextView?=null
    private fun showEditorUpload(parent:LinearLayout){
        editorUploadMessage=label(parent,"",12f)
        editorUploadBar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=4}
        parent.addView(editorUploadBar,LinearLayout.LayoutParams(-1,dp(5)))
        renderEditorUpload()
    }
    private fun renderEditorUpload(){
        val running=boardUploadGate.get()
        editorUploadBar?.apply{visibility=if(running)View.VISIBLE else View.GONE;progress=boardUploadStep}
        editorUploadMessage?.apply{visibility=if(running)View.VISIBLE else View.GONE;text=boardUploadPhase}
    }
    private fun beginGitUpload():Boolean{
        if(!boardUploadGate.acquire()){toast("已有 Git 上传进行中");return false}
        boardUploadStep=1;boardUploadPhase=PlanUploadStage.message(1)
        renderEditorUpload()
        return true
    }
    private fun gitUploadPhase(step:Int){
        runOnUiThread{
            if(boardUploadGate.get()&&step>=boardUploadStep){
                boardUploadStep=step;boardUploadPhase=PlanUploadStage.message(step)
                renderEditorUpload();boardUploadObserver?.invoke()
            }
        }
    }
    private fun endGitUpload(){
        boardUploadGate.finish();boardUploadStep=0;boardUploadPhase=""
        renderEditorUpload()
        boardUploadObserver?.invoke()
    }
    private fun logBoardUpload(message:String){
        val key="board-upload-log/"+owner.lowercase(java.util.Locale.ROOT)
        val old=runCatching{JSONArray(prefs.getString(key,"[]")?:"[]")}.getOrElse{JSONArray()}
        val next=JSONArray()
        for(i in maxOf(0,old.length()-9) until old.length())next.put(old.getString(i))
        next.put(android.text.format.DateFormat.format("MM-dd HH:mm:ss",System.currentTimeMillis()).toString()+" "+message.take(240))
        prefs.edit().putString(key,next.toString()).apply()
    }
    private val dashboardSingle=Executors.newFixedThreadPool(2)
    private val dashboardCache by lazy{DashboardCache(this)}
    private val kitCache by lazy{KitCache(this)}
    private val boardCache by lazy{BoardCache(this)}
    private var boardFilter: String? = null
    private var boardLane:BoardLane? = null
    private var boardHistory=false
    private var reviewSlice=ReviewSlice.ALL
    private var archiveCompleted=false
    private val historyWorker=Executors.newSingleThreadExecutor()
    private var kitLoading=false
    private var kitInspection:KitInspectionProgress?=null
    private var kitInspectionDetails=false
    private var kitProgressObserver:(()->Unit)?=null
    private val kitSyncExecutor=Executors.newSingleThreadExecutor()
    private val assetExecutor=Executors.newSingleThreadExecutor()
    private var kitSection=0
    private var kitSyncBusy=false
    private var kitSyncMessage=""
    private var kitSyncLink=KitWorkflow.PAGE
    private var kitEpoch=0
    private var kitObserver:((CachedKit?,String?)->Unit)?=null
    private lateinit var body:LinearLayout
    private var dashboardChrome:LinearLayout?=null
    private var boardUploadSlot:LinearLayout?=null
    private val prefs by lazy{getSharedPreferences("dev",MODE_PRIVATE)}
    private val vault by lazy{SecureStore(this,"dev_vault","dev_token_v1")}
    private val updater by lazy{UpdateManager(this,UpdateConfig(repository="z2846852/myplan",tagPrefix="v0.1.",apkAsset="MyDev-release.apk",manifestAsset="MyDev-updates.json",requiresToken=false))}
    private val colors=DevColors
    private var screen=1
    @Volatile private var generation=0
    private var chosenRepo=""
    private var token=""
    private var vaultError=""
    private var owner="z2846852"
    override fun onCreate(state:Bundle?){super.onCreate(state)
        val oldVersionPrefs=getSharedPreferences("mykit-update-z2846852:mydev",MODE_PRIVATE)
        val nextVersionPrefs=getSharedPreferences("mykit-update-z2846852:myplan",MODE_PRIVATE)
        if(!nextVersionPrefs.contains("observed_version")){
            oldVersionPrefs.getString("observed_version",null)
                ?.takeIf{it.matches(Regex("""0[.]1[.]\d+"""))}
                ?.let{nextVersionPrefs.edit().putString("observed_version",it).commit()}
        }
        updater.recordInstalledVersion()
        owner=prefs.getString("owner","z2846852")?:"z2846852"
        try{token=vault.read("pat")?:""}catch(e:Exception){vaultError="凭据无法解密，请重新配置 PAT"}
        show(1)
        RepoWatch.ensureScheduled(this)
        openWatchFromIntent(intent)
    }
    private val kitReceiptObserver=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,key ->
        if(key=="receipts"||key=="summary"||key=="enabled")runOnUiThread{
            if(!isDestroyed)kitObserver?.invoke(kitCache.get(owner),null)
        }
    }
    override fun onResume(){
        super.onResume()
        PlanUsage.observed(this,token)
        KitAuto.prefs(this).registerOnSharedPreferenceChangeListener(kitReceiptObserver)
        KitAuto.ensure(this)
    }
    override fun onPause(){
        KitAuto.prefs(this).unregisterOnSharedPreferenceChangeListener(kitReceiptObserver)
        super.onPause()
    }
    override fun onNewIntent(intent:android.content.Intent){
        super.onNewIntent(intent)
        setIntent(intent)
        openWatchFromIntent(intent)
    }
    private fun openWatchFromIntent(intent:android.content.Intent?){
        if(intent?.getBooleanExtra(RepoWatch.OPEN_REPORT,false)==true){
            intent.removeExtra(RepoWatch.OPEN_REPORT)
            showWatch()
        }
    }
    private fun showWatch(){
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(4),dp(16),dp(16))}
        val scroll=ScrollView(this).apply{addView(panel)}
        val alert=AlertDialog.Builder(this).setTitle("仓库巡检").setView(scroll).setPositiveButton("关闭",null).create()
        val options=RepoWatch.options
        val interval=Spinner(this).apply{
            adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,
                listOf("关闭自动巡检","每 30 分钟","每 60 分钟","每 120 分钟"))
            setSelection(options.indexOf(RepoWatch.minutes(this@MainActivity)).coerceAtLeast(0))
            contentDescription="后台巡检间隔"
        }
        panel.addView(interval,LinearLayout.LayoutParams(-1,dp(48)))
        val commits=CheckBox(this).apply{
            text="新提交也通知";isChecked=RepoWatch.notifyCommits(this@MainActivity)
        }
        panel.addView(commits)
        button(panel,"保存巡检设置"){
            val minutes=options[interval.selectedItemPosition]
            val ok=RepoWatch.configure(this,minutes,commits.isChecked)
            if(minutes>0&&Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                !=android.content.pm.PackageManager.PERMISSION_GRANTED){
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),920)
            }
            toast(if(!ok)"系统未能安排巡检" else if(minutes==0)"已关闭自动巡检" else "已保存巡检设置")
        }
        val reportBox=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        val reportCaption=TextView(this).apply{setTextColor(colors.muted);textSize=13f}
        fun renderReport(){
            reportBox.removeAllViews()
            val report=RepoWatch.report(this,owner)
            val checked=report.optLong("checkedAt")
            if(checked==0L){label(reportBox,"还没有巡检报告。可点「现在检查」。");return}
            val time=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT)
            label(reportBox,"上次检查：${time.format(java.util.Date(checked))} · ${report.optString("summary")}")
            val rows=report.optJSONArray("repositories")?:org.json.JSONArray()
            for(i in 0 until rows.length()){
                val record=rows.getJSONObject(i)
                val repo=record.getString("repo")
                val block=card(reportBox)
                label(block,BulkRefreshPolicy.displayName(repo),17f)
                val note=record.optString("status")
                if(note.isNotBlank())label(block,note,13f)
                val list=record.optJSONArray("commits")?:org.json.JSONArray()
                val detail=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;visibility=View.GONE}
                button(block,"展开最近 ${list.length()} 条提交"){
                    detail.visibility=if(detail.visibility==View.VISIBLE)View.GONE else View.VISIBLE
                }
                block.addView(detail)
                for(j in 0 until list.length()){
                    val c=list.getJSONObject(j)
                    label(detail,c.optString("id").take(7)+"  "+c.optString("subject"),12f)
                }
                val bad=record.optJSONArray("problems")?:org.json.JSONArray()
                for(j in 0 until bad.length()){
                    val row=bad.getJSONObject(j)
                    button(block,row.optString("name")+" · "+row.optString("state")){
                        val run=row.optLong("id")
                        if(run>0)runCatching{startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://github.com/$repo/actions/runs/$run")))}
                    }
                }
                button(block,"查看 Git 历史与文件大小"){alert.dismiss();gitHistory(repo)}
            }
        }
        var generation=0
        button(panel,"现在检查"){
            val before=RepoWatch.report(this,owner).optLong("checkedAt")
            val request=++generation
            if(!RepoWatch.manual(this)){reportCaption.text="系统未能安排检查";return@button}
            reportCaption.text="等待 Android 联网检查…"
            fun waitForReport(attempt:Int){
                if(!alert.isShowing||request!=generation)return
                if(RepoWatch.report(this,owner).optLong("checkedAt")!=before){
                    reportCaption.text="检查完成"
                    renderReport()
                }else if(attempt<45)reportCaption.postDelayed({waitForReport(attempt+1)},2000)
                else reportCaption.text="尚未收到新结果，可以稍后查看。"
            }
            reportCaption.postDelayed({waitForReport(0)},2000)
        }
        panel.addView(reportCaption)
        label(panel,"首次只建基线。默认通知新失败；可以另外打开新提交提醒。这里最多显示每仓库最近十条提交。后台间隔受 Android 省电策略影响，不保证准点。",13f)
        panel.addView(reportBox)
        renderReport()
        alert.show()
    }
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun shape(color:Int,radius:Int=16,border:Int?=null)=GradientDrawable().apply{
        setColor(color);cornerRadius=dp(radius).toFloat();if(border!=null)setStroke(dp(1),border)
    }
    private fun label(parent:LinearLayout,s:String,size:Float=15f):TextView=TextView(this).apply{
        text=s;textSize=size;setTextColor(if(size>=19)colors.text else colors.muted)
        if(size>=19)setTypeface(typeface,Typeface.BOLD)
        setPadding(0,dp(6),0,dp(6));setTextIsSelectable(true);parent.addView(this)
    }
    private fun button(parent:LinearLayout,s:String,act:()->Unit)=Button(this).apply{
        text=s;isAllCaps=false;setTextColor(colors.text);textSize=14f;minHeight=dp(48)
        background=shape(colors.panel,14,colors.line)
        setPadding(dp(12),dp(9),dp(12),dp(9));setOnClickListener{act()}
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6);bottomMargin=dp(6)})
    }
    private fun card(parent:LinearLayout,accent:Int=colors.line):LinearLayout=LinearLayout(this).apply{
        orientation=LinearLayout.VERTICAL;setPadding(dp(14),dp(10),dp(14),dp(10));background=shape(colors.panel,16,accent)
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(6);bottomMargin=dp(6)})
    }
    private fun actionCard(parent:LinearLayout,title:String,desc:String,accent:Int,action:()->Unit){
        val c=card(parent,accent);label(c,title,19f).setTextColor(accent);label(c,desc)
        c.isClickable=true;c.isFocusable=true;c.contentDescription=title+" "+desc;c.setOnClickListener{action()}
        // The card is the accessible touch target.
        for(i in 0 until c.childCount)(c.getChildAt(i) as? TextView)?.setTextIsSelectable(false)
    }
    private var dashboardEpoch=0L
    private var dashboardAttach:((LinearLayout,LinearLayout)->Unit)?=null
    private var dashboardDetach:(()->Unit)?=null
    private var scrollSurface:ScrollView?=null
    private val offsets=mutableMapOf<String,Int>()
    private var currentLocation:String?=null
    private fun rememberLocation(){
        val key=currentLocation?:return
        offsets[key]=scrollSurface?.scrollY?:0
        currentLocation=null
    }
    private fun location(key:String){
        if(currentLocation==key)return
        rememberLocation()
        currentLocation=key
        val view=scrollSurface?:return
        val y=offsets[key]?:0
        view.post{if(scrollSurface===view&&currentLocation==key)view.scrollTo(0,y)}
    }
    private fun invalidateDashboard(){
        dashboardEpoch++;dashboardDetach?.invoke();dashboardAttach=null;dashboardDetach=null
    }
    private fun show(n:Int){
        rememberLocation()
        dashboardDetach?.invoke()
        screen=n;generation++;kitObserver=null;kitProgressObserver=null;boardUploadObserver=null;boardRefreshObserver=null;editorUploadBar=null;editorUploadMessage=null
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(colors.bg)}
        root.setOnApplyWindowInsetsListener{v,insets->
            if(Build.VERSION.SDK_INT>=30){
                val bars=insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(dp(8)+bars.left,dp(4)+bars.top,dp(8)+bars.right,dp(4)+bars.bottom)
            }else{
                @Suppress("DEPRECATION")
                v.setPadding(dp(8)+insets.systemWindowInsetLeft,dp(4)+insets.systemWindowInsetTop,dp(8)+insets.systemWindowInsetRight,dp(4)+insets.systemWindowInsetBottom)
            };insets
        }
        val header=LinearLayout(this).apply{
            gravity=Gravity.CENTER_VERTICAL;setPadding(dp(4),dp(4),dp(2),0)
        }
        val title=diaryText(when(n){6->"需求看板";7->if(archiveCompleted)"已完成" else "GitHub 历史";8->"Kit";9->"用量";else->"myplan"},19f,colors.text,true).apply{
            gravity=Gravity.CENTER_VERTICAL;maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
        }
        header.addView(title,LinearLayout.LayoutParams(0,dp(48),1f))
        if(n==1)header.addView(diaryTap("巡检","查看仓库巡检报告",13f){PlanUsage.record(this,PlanUsage.Event.WATCH);showWatch()},LinearLayout.LayoutParams(dp(49),dp(48)))
        header.addView(diaryTap("设置","设置",13f){settings()},LinearLayout.LayoutParams(dp(48),dp(48)))
        header.addView(diaryTap("更新","检查并更新 My Plan",13f){updater.checkAndUpdate()},LinearLayout.LayoutParams(dp(48),dp(48)))
        boardUploadSlot=if(n==6)LinearLayout(this).apply{
            gravity=Gravity.CENTER_VERTICAL;header.addView(this,LinearLayout.LayoutParams(-2,dp(48)))
        }else null
        root.addView(header)
        val releaseLine=updater.versionSummary().replace("（尚无本机记录）","").replace("版本："," ")
        root.addView(diaryText(releaseLine,11f,colors.muted).apply{
            setPadding(dp(6),dp(1),dp(6),dp(6));maxLines=2
        },LinearLayout.LayoutParams(-1,-2))
        dashboardChrome=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};root.addView(dashboardChrome)
        val scroll=ScrollView(this).apply{isFillViewport=true;isVerticalScrollBarEnabled=false}
        body=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(0,0,0,dp(4))}
        scrollSurface=scroll
        scroll.addView(body);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val tabs=LinearLayout(this).apply{background=shape(colors.panel,12,colors.line)}
        listOf(1 to "仓库",8 to "Kit",9 to "用量",6 to "需求").forEach{(target,name)->
            val activeTab=n==target||(n==7&&target==6)
            val tab=diaryTap(name,name,14f,if(activeTab)colors.blue else colors.muted){if(screen!=target||dashboardChrome?.visibility==View.GONE){if(screen!=target){when(target){6->PlanUsage.record(this,PlanUsage.Event.BOARD);8->PlanUsage.record(this,PlanUsage.Event.KIT)}};show(target)}}
            tab.isSelected=activeTab
            if(activeTab)tab.background=shape(colors.selected,10)
            tabs.addView(tab,LinearLayout.LayoutParams(0,dp(48),1f))
        }
        root.addView(tabs)
        setContentView(root);root.requestApplyInsets();when(n){6->board();7->historyScreen();8->kitScreen();9->body.addView(PlanUsage.panel(this,token));else->{dev();location("repos")}}
    }
    @Suppress("DEPRECATION")
    override fun onBackPressed(){
        when{
            dashboardChrome?.visibility==View.GONE->show(screen)
            screen==7->show(6)
            screen==6&&(boardLane!=null||boardHistory)->{boardLane=null;boardHistory=false;show(6)}
            screen==8&&kitSection!=0->{kitSection=0;kitScreen()}
            screen==6||screen==8||screen==9->show(1)
            else->super.onBackPressed()
        }
    }
    private fun cognitionRunSummary(){
        if(token.isBlank()){toast("请先配置 GitHub PAT");return}
        val credential=token
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(8))}
        val content=label(panel,"读取认知运行统计…",15f)
        val dialog=AlertDialog.Builder(this).setTitle("认知问卷更新").setView(ScrollView(this).apply{addView(panel)})
            .setNegativeButton("关闭",null).setNeutralButton("Git 历史"){_,_->link("https://github.com/z2846852/mydiary/commits/master/data/cognition/run-summary.json")}.create()
        dialog.show()
        historyWorker.execute{
            val result=runCatching{
                val client=com.z2846852.mykit.GitHubClient(applicationContext,CognitionRunSummary.REPO)
                val branch=CognitionRunSummary.privateBranch(client.repositoryInfo(credential))
                val file=client.getJson("/contents/"+CognitionRunSummary.PATH+"?ref="+java.net.URLEncoder.encode(branch,"UTF-8"),credential,100_000)
                require(file.optString("encoding")=="base64"&&file.optString("type")=="file")
                CognitionRunSummary.parse(String(android.util.Base64.decode(file.getString("content"),android.util.Base64.DEFAULT),Charsets.UTF_8))
            }
            runOnUiThread{
                if(!isDestroyed&&dialog.isShowing){
                    content.text=result.fold({it.display()},{"读取或校验失败；本次无有效统计。请检查 PAT 对私有 mydiary 的读取权限。"})
                }
            }
        }
    }
    private fun board(){
        val g=generation
        val account=owner
        val credential=token
        val chrome=dashboardChrome?:body
        val toolbar=LinearLayout(this).apply{
            gravity=Gravity.CENTER_VERTICAL;setPadding(dp(4),0,dp(4),0);background=shape(colors.panel,12)
        }
        chrome.addView(toolbar,LinearLayout.LayoutParams(-1,dp(48)).apply{bottomMargin=dp(4)})
        val picker=diaryTap("全部项目","按项目筛选需求",13f){}.apply{
            gravity=Gravity.START or Gravity.CENTER_VERTICAL;setPadding(dp(10),0,dp(4),0)
            maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
        }
        val delivered=diaryTap("已完成","查看需求及 Bug 历史交付",13f){}
        val refresh=diaryTap("刷新","刷新需求看板",14f){}
        toolbar.addView(picker,LinearLayout.LayoutParams(0,dp(48),1f))
        toolbar.addView(delivered,LinearLayout.LayoutParams(dp(82),dp(48)))
        toolbar.addView(diaryTap("历史","查看 GitHub 日历、遗留需求与历史交付",13f){archiveCompleted=false;show(7)},LinearLayout.LayoutParams(dp(48),dp(48)))
        toolbar.addView(refresh,LinearLayout.LayoutParams(dp(48),dp(48)))
        val info=label(chrome,"",12f)
        var attentionAction:(()->Unit)?=null
        val nextRow=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        val attention=diaryTap("待你处理","打开待审核",14f,colors.amber){
            boardHistory=false;boardLane=BoardLane.DECISION;reviewSlice=ReviewSlice.ALL;attentionAction?.invoke()
        }
        nextRow.addView(attention,LinearLayout.LayoutParams(0,dp(44),1f))
        nextRow.addView(diaryTap("流程","查看状态流转说明",13f){
            AlertDialog.Builder(this).setTitle("一条需求怎么走").setMessage(BoardWorkflow.explanation).setPositiveButton("知道了",null).show()
        },LinearLayout.LayoutParams(dp(52),dp(44)))
        nextRow.addView(diaryTap("认知","查看AI问卷更新统计",13f){cognitionRunSummary()},LinearLayout.LayoutParams(dp(52),dp(44)))
        chrome.addView(nextRow)
        val history=diaryTap("","查看状态未标记和已搁置的条目",12f){}
        chrome.addView(history,LinearLayout.LayoutParams(-1,dp(48)))
        var busy=false
        var note=""
        val excludedIdeas=linkedSetOf<Pair<String,String>>()
        val captureRepo="$account/myplan"
        val captureKey="idea-capture/"+account.lowercase(java.util.Locale.ROOT)
        val reviewKey="board-review-outbox/"+account.lowercase(java.util.Locale.ROOT)
        val reviewSelected=linkedSetOf<Pair<String,String>>()
        var uploadRunning=boardUploadGate.get()
        val uploadProgress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=4;visibility=View.GONE}
        chrome.addView(uploadProgress,LinearLayout.LayoutParams(-1,dp(5)))
        val autoKey="board-auto-upload/"+account.lowercase(java.util.Locale.ROOT)
        var uploadFailed=false
        var captureOpen=false
        fun draftKey()=PlanBrowse.draftKey(account,boardFilter)
        var draftTarget:String?=null
        fun visibleRepos():List<RepoMeta>{
            val repos=withActiveThink(account,dashboardCache.repos(account).orEmpty())
            val names=BulkRefreshPolicy.visible(repos.map{it.name},bulkExcluded(account)).toSet()
            return repos.filter{it.name in names}
        }
        fun pending():JSONObject=JSONObject(prefs.getString(captureKey,"{}")?:"{}")
        fun savePending(value:JSONObject){
            require(prefs.edit().putString(captureKey,value.toString()).commit()){"本地保存失败"}
        }
        fun reconcileCaptures(remote:List<BoardCard>){
            val local=pending()
            val remoteIds=remote.map{it.id}.toSet()
            val confirmed=local.keys().asSequence().filter{it in remoteIds}.toList()
            if(confirmed.isNotEmpty()){
                // A stable capture ID existing on the server is the receipt, even if subsequently classified or edited.
                confirmed.forEach{local.remove(it)}
                savePending(local)
            }
        }
        lateinit var render:()->Unit
        attentionAction={render()}
        fun assign(repo:String,item:BoardCard,target:String){
            if(busy||boardUploadGate.get()||credential.isBlank())return
            if(!beginGitUpload())return
            busy=true;refresh.isEnabled=false;note="正在保存项目归属…";render()
            dashboardBulk.execute{
                val result=runCatching{
                    val source=Source(applicationContext,credential)
                    val remote=source.feedbackDocument(repo)
                    gitUploadPhase(2)
                    val edited=FeedbackInbox.assignProject(remote.text,item,target)
                    source.syncFeedback(repo,RequirementDraft(remote.branch,remote.sha,remote.text,edited),knownRemote=remote,phase=::gitUploadPhase)
                }
                runOnUiThread{
                    endGitUpload()
                    if(g!=generation)boardUploadObserver?.invoke()
                    if(g==generation&&!isDestroyed){
                        result.onSuccess{remote->
                            val cards=RequirementBoard.feedback(remote.text)
                            boardCache.put(repo,CachedBoard(cards,System.currentTimeMillis()))
                            runCatching{reconcileCaptures(cards)}
                        }
                        busy=false;refresh.isEnabled=true
                        note=result.fold({"已归属 "+target.substringAfter('/')},{it.message?:"保存失败"})
                        render()
                    }
                }
            }
        }
        fun outbox():List<PendingReview>{
            val json=JSONArray(prefs.getString(reviewKey,"[]")?:"[]")
            return (0 until json.length()).map{PendingReview.parse(json.getJSONObject(it))}.map{entry->
                if(entry.repo.equals(captureRepo,true))entry else entry.copy(repo=captureRepo,item=entry.item.copy(targetRepo=entry.item.targetRepo.ifBlank{entry.repo}))
            }.distinctBy{it.item.id}
        }
        fun saveOutbox(items:List<PendingReview>){
            val a=JSONArray()
            items.forEach{a.put(it.json())}
            require(prefs.edit().putString(reviewKey,a.toString()).commit()){"验收结果未能保存到本机"}
        }
        var autoSend:((Set<String>)->Unit)?=null
        var scheduleAuto:(()->Unit)?=null
        fun stage(items:List<PendingReview>){
            if(boardUploadGate.get()||uploadRunning||items.isEmpty())return
            runCatching{
                require(items.all{it.valid})
                val next=(outbox()+items).associateBy{it.repo to it.item.id}.values.toList()
                saveOutbox(next)
                next
            }.onSuccess{saved->
                reviewSelected.removeAll(items.map{it.repo to it.item.id}.toSet())
                excludedIdeas.removeAll(items.map{it.repo to it.item.id}.toSet())
                note="已存本机 "+items.size+" 条，待上传";render()
                val immediate=PendingReview.automaticScope(items,saved,false)
                if(immediate.isNotEmpty())autoSend?.invoke(immediate)
                if(items.any{!it.queued}&&prefs.getBoolean(autoKey,false))scheduleAuto?.invoke()
            }.onFailure{toast(it.message?:"保存失败")}
        }
        fun review(repo:String,item:BoardCard,reply:String?=null)=stage(listOf(PendingReview(repo,item,reply)))
        fun uploadReviews(onlyIds:Set<String>?=null){
            if(boardUploadGate.get()||uploadRunning)return
            if(g==generation&&busy){toast("等当前操作结束后再上传");return}
            val saved=runCatching{outbox()}.getOrElse{toast("待上传记录无法读取，未发送");return}
            val snapshot=PendingReview.scoped(saved,onlyIds)
            if(snapshot.isEmpty())return
            if(credential.isBlank()){
                uploadFailed=true
                note="未上传：请配置 GitHub PAT，待上传记录仍在本机"
                if(g==generation){render();toast(note)};return
            }
            if(!beginGitUpload())return
            if(onlyIds==null)cancelAutoUpload()
            uploadRunning=true;uploadFailed=false;boardUploadStep=1;boardUploadPhase="1/4 读取远端";note=boardUploadPhase;logBoardUpload("开始上传 "+snapshot.size+" 条")
            if(g==generation)render() else boardUploadObserver?.invoke()
            dashboardBulk.execute{
                val source=Source(applicationContext,credential)
                val sent=mutableListOf<PendingReview>()
                val errors=mutableListOf<String>()
                val results=mutableMapOf<String,RequirementDocument>()
                snapshot.groupBy{it.repo}.forEach{(repo,items)->
                    runCatching{
                        fun publish():RequirementDocument{
                            val remote=source.feedbackDocument(repo,"main")
                            gitUploadPhase(2)
                            val edited=items.fold(remote.text){body,item->item.apply(body)}
                            gitUploadPhase(3)
                            val receipt=source.syncFeedback(repo,RequirementDraft(remote.branch,remote.sha,remote.text,edited),knownRemote=remote)
                            gitUploadPhase(4)
                            return receipt
                        }
                        try{publish()}catch(e:IllegalArgumentException){
                            if(items.all{it.queued}&&e.message?.startsWith("同步 HTTP 409")==true)publish() else throw e
                        }
                    }.onSuccess{results[repo]=it;sent+=items}
                        .onFailure{errors+=repo.substringAfter('/')+"："+(it.message?:"上传失败")}
                }
                runOnUiThread{
                    if(account==owner&&credential==token)runCatching{
                        results.forEach{(repo,doc)->
                            val cards=RequirementBoard.feedback(doc.text)
                            boardCache.put(repo,CachedBoard(cards,System.currentTimeMillis()))
                            reconcileCaptures(cards)
                        }
                        saveOutbox(outbox().filterNot{it in sent})
                    }.onFailure{errors+="本机回执保存失败，下次可重试"}
                    endGitUpload()
                    val outcome="已确认 "+sent.size+" 条"+if(errors.isEmpty())"" else "；"+errors.joinToString("；")
                    if(account==owner&&credential==token)logBoardUpload(outcome)
                    if(g==generation&&!isDestroyed){
                        uploadRunning=false;uploadFailed=errors.isNotEmpty();note=outcome;render()
                    }else boardUploadObserver?.invoke()
                }
            }
        }
        autoSend={scope->uploadReviews(scope)}
        scheduleAuto={
            cancelAutoUpload()
            uploadDelay.changed(android.os.SystemClock.elapsedRealtime())
            val job=object:Runnable{
                override fun run(){
                    if(isDestroyed||account!=owner||credential!=token||!prefs.getBoolean(autoKey,false)){cancelAutoUpload();return}
                    val remaining=uploadDelay.remaining(android.os.SystemClock.elapsedRealtime(),uploadQuietMs())?:return
                    if(remaining>0){autoHandler.postDelayed(this,remaining);return}
                    if(boardUploadGate.get()||(g==generation&&busy)){autoHandler.postDelayed(this,1000);return}
                    cancelAutoUpload()
                    uploadReviews()
                }
            }
            autoTask=job
            rearmAutoUpload()
        }
        fun editBacklog(item:BoardCard,forceReopen:Boolean=false){
            if(busy||boardUploadGate.get()){toast("等当前操作结束后再编辑");return}
            val waiting=runCatching{outbox().firstOrNull{it.item.id==item.id}}.getOrNull()
            val replacing=waiting?.takeIf{it.rejected}
            if(waiting!=null&&replacing==null&&!waiting.editBacklog){toast("请先上传此条的待同步操作");return}
            val input=EditText(this).apply{
                hint="补充问题或复现步骤";minLines=2;maxLines=6
                setText(waiting?.reply ?: item.followUp)
            }
            val dialog=AlertDialog.Builder(this).setTitle(if(forceReopen||replacing!=null)"打回到「未开始」" else "编辑补充说明")
                .setView(input).setNegativeButton("取消",null).setPositiveButton("保存",null).create()
            dialog.show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                val value=input.text.toString().trim()
                if(value.isBlank()||value.length>60000){input.error="请填写 1–60000 字的说明";return@setOnClickListener}
                if(busy||boardUploadGate.get()){input.error="同步中，结束后可保存";return@setOnClickListener}
                val change=replacing?.copy(reply=value) ?: if(forceReopen)PendingReview(captureRepo,item,value,rejected=true)
                    else PendingReview(captureRepo,waiting?.item ?: item,value,editBacklog=true)
                if(forceReopen)boardLane=BoardLane.BACKLOG
                stage(listOf(change));dialog.dismiss()
            }
        }
        val uploadBar=UploadActionBar(this,colors.blue,colors.panel,colors.text,colors.muted,
            upload={uploadReviews()},details={
                val queue=runCatching{outbox()}.getOrDefault(emptyList())
                val preview=queue.joinToString("\n\n"){it.repo+" · "+it.label+"\n"+it.item.title.take(240)+
                    (it.reply?.let{reply->"\n回复："+reply.take(240)}?:"")}
                val log=runCatching{JSONArray(prefs.getString("board-upload-log/"+account.lowercase(java.util.Locale.ROOT),"[]")?:"[]")}.getOrElse{JSONArray()}
                val history=(log.length()-1 downTo 0).joinToString("\n"){log.getString(it)}
                val stats=runCatching{com.z2846852.mykit.GitHubRequestStats.snapshot(this)}.getOrNull()
                val quota=stats?.let{"本机近期请求：1小时 "+it.optInt("hour")+" / 24小时 "+it.optInt("day")+"（最近200条样本，非账户剩余额度）"}.orEmpty()
                val auto=prefs.getBoolean(autoKey,false)
                val pendingText=preview.ifBlank{"没有待上传的变更"}
                val localText="\n\n本机上传日志（最多10条）\n"+history.ifBlank{"暂无"}+"\n\n"+quota+"\n常规自动上传："+(if(auto)"开启" else "关闭")+"\n常规改动停止 ${uploadQuietMinutes()} 分钟后自动上传；点子显式入队仍单独同步。"
                val summaryTitle="\n\n最近 Git 提交 · "+captureRepo
                var recent:List<com.z2846852.mykit.RecentGitHistory.Commit>?=null
                val dialog=AlertDialog.Builder(this).setTitle("待上传变更 · "+queue.size)
                    .setMessage(pendingText+summaryTitle+"\n读取中…"+localText)
                    .setNegativeButton("提交详情"){_,_->GitHistoryViewer(this,credential,historyWorker).open(captureRepo,recentOnly=true,loadedRecent=recent)}
                    .setNeutralButton(if(auto)"关闭自动" else "开启自动"){_,_->prefs.edit().putBoolean(autoKey,!auto).apply();if(auto)cancelAutoUpload() else if(queue.isNotEmpty())scheduleAuto?.invoke()}
                    .setPositiveButton("关闭",null).show()
                historyWorker.execute{
                    val result=runCatching{com.z2846852.mykit.RecentGitHistory(applicationContext,captureRepo,credential).recent("main")}
                    runOnUiThread{
                        if(!isDestroyed&&dialog.isShowing&&account==owner&&credential==token){
                            recent=result.getOrNull()
                            dialog.setMessage(pendingText+summaryTitle+"\n"+result.fold({commits->
                                commits.joinToString("\n"){c->c.sha.take(8)+" · "+c.message.lineSequence().firstOrNull().orEmpty().take(96)}
                                    .ifBlank{"没有提交"}
                            },{"读取失败，可点「提交详情」重试"})+localText)
                        }
                    }
                }
            })
        boardUploadSlot?.addView(uploadBar)
        fun queueSelected(items:List<Pair<String,BoardCard>>){
            if(busy||uploadRunning||items.isEmpty())return
            runCatching{
                val local=pending()
                items.map{(repo,item)->
                    val captured=local.optJSONObject(item.id)?.let{row->
                        FeedbackInbox.withProject(row.getString("text"),row.getString("repo"),captureRepo)
                    }
                    PendingReview(repo,item,queued=true,localCapture=captured)
                }
            }.onSuccess(::stage).onFailure{toast(it.message?:"无法读取本地点子，未上传")}
        }
        render={
            val repos=visibleRepos()
            if(boardFilter!=null&&repos.none{it.name==boardFilter})boardFilter=null
            if(draftTarget!=draftKey()){
                draftTarget=draftKey()
                captureOpen=!prefs.getString(draftKey(),"").isNullOrBlank()
            }
            location("board/"+draftKey()+"/"+boardLane+"/"+boardHistory+"/"+reviewSlice)
            val wanted=listOf(captureRepo)
            picker.text=(boardFilter?.let(BulkRefreshPolicy::displayName)?:"全部项目")+" ▾"
            val saved=boardCache.get(captureRepo)?.let{listOf(captureRepo to it)}.orEmpty()
            val central=saved.flatMap{it.second.cards}.filter{it.id.startsWith("FB-")}
            fun matches(card:BoardCard):Boolean {
                val target=BulkRefreshPolicy.currentProject(card.targetRepo.ifBlank{captureRepo})
                return if(card.unassigned)boardFilter==null else (boardFilter==null||target.equals(boardFilter,true))&&target.lowercase(java.util.Locale.ROOT) !in bulkExcluded(account)
            }
            val local=runCatching{pending()}.getOrElse{JSONObject()}
            val remoteIds=central.map{it.id}.toSet()
            val localIds=local.keys().asSequence().filterNot{it in remoteIds}.toSet()
            val drafts=localIds.flatMap{id->
                val row=local.getJSONObject(id);val repo=row.getString("repo")
                RequirementBoard.feedback(FeedbackInbox.withProject(row.getString("text"),repo,captureRepo)).filter(::matches).map{captureRepo to it}
            }
            val additional=central.filter(::matches).map{captureRepo to it}
            val reviewQueue=runCatching{outbox()}.getOrDefault(emptyList())
            val pendingIds=reviewQueue.map{it.repo to it.item.id}.toSet()
            val optimistic=reviewQueue.mapNotNull{entry->
                val original=central.firstOrNull{it.id==entry.item.id}?:drafts.firstOrNull{it.second.id==entry.item.id}?.second
                // Do not replace a newer remote lifecycle or assignment with an old pending action.
                if(original==null||original.state!=entry.item.state||original.title!=entry.item.title)return@mapNotNull null
                val card=entry.card().copy(targetRepo=original.targetRepo,unassigned=original.unassigned)
                captureRepo to card
            }
            val optimisticIds=optimistic.map{it.second.id}.toSet()
            val cards=(optimistic+drafts.filterNot{it.second.id in optimisticIds}+additional.filterNot{it.second.id in optimisticIds}).distinctBy{it.second.id}.filter{matches(it.second)}
            uploadRunning=boardUploadGate.get()
            uploadBar.render(reviewQueue.size,uploadRunning,uploadFailed,alwaysDetails=true)
            uploadProgress.visibility=if(uploadRunning)View.VISIBLE else View.GONE
            uploadProgress.progress=boardUploadStep.coerceAtLeast(1)
            refresh.isEnabled=!busy&&!uploadRunning&&!boardRefreshing
            if(uploadRunning)note=boardUploadPhase
            val complete=saved.filter{it.second.checkedAt>0L}
            val oldest=complete.minOfOrNull{it.second.checkedAt}?.let{android.text.format.DateFormat.format("MM-dd HH:mm",it).toString()}
            fun projectLabel(repo:String,item:BoardCard)=if(item.unassigned)"未归类" else BulkRefreshPolicy.displayName(item.targetRepo.ifBlank{repo})
            val summary=when{
                complete.isEmpty()->"中央看板尚未读取，点「刷新」"
                else->"myplan 中央看板 · "+(oldest?:"未记录刷新时间")
            }
            info.text=listOf(summary,note).filter{it.isNotBlank()}.joinToString(" · ")
            val accepts=cards.count{BoardWorkflow.inReview(it.second,ReviewSlice.ACCEPTANCE)}
            val assists=cards.count{BoardWorkflow.inReview(it.second,ReviewSlice.INTERVENTION)}
            attention.text=if(accepts+assists==0)if(complete.isEmpty())"审核未读取" else "当前无待处理审核" else "待你处理  "+(accepts+assists)+"  ·  验收 "+accepts+"  /  介入 "+assists
            attention.isEnabled=accepts+assists>0
            val done=cards.count{it.second.lane==BoardLane.DELIVERY}
            delivered.text=if(done>0)"已完成（"+done+"）" else "已完成"
            delivered.contentDescription="本看板已验收 "+done+" 条，打开全部历史交付"
            delivered.setOnClickListener{archiveCompleted=true;show(7)}
            val historic=cards.count{it.second.lane==null}
            history.text="历史／未标记  "+historic
            history.visibility=if(historic>0&&!boardHistory&&boardLane==null)View.VISIBLE else View.GONE
            history.setOnClickListener{boardHistory=true;boardLane=null;render()}
            body.removeAllViews()
            val activeLane=boardLane
            if(activeLane==null&&!boardHistory){
                val grid=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
                BoardLane.values().filter{it!=BoardLane.DELIVERY}.chunked(2).forEach{lanes->
                    val row=LinearLayout(this)
                    lanes.forEach{lane->
                        val items=cards.filter{it.second.lane==lane}
                        val display=if(lane==BoardLane.DECISION)"待审核" else lane.title
                        val preview=items
                        val tile=LinearLayout(this).apply{
                            orientation=LinearLayout.VERTICAL
                            setPadding(dp(10),dp(8),dp(10),dp(8))
                            background=shape(colors.panel,16)
                            minimumHeight=dp(88)
                            isClickable=true;isFocusable=true
                            setOnClickListener{boardLane=lane;reviewSlice=ReviewSlice.ALL;render()}
                            if(lane==BoardLane.BACKLOG)setOnDragListener{view,event->
                                when(event.action){
                                    android.view.DragEvent.ACTION_DRAG_STARTED->event.localState is BoardCard
                                    android.view.DragEvent.ACTION_DRAG_ENTERED->{view.alpha=.7f;true}
                                    android.view.DragEvent.ACTION_DRAG_EXITED,android.view.DragEvent.ACTION_DRAG_ENDED->{view.alpha=1f;true}
                                    android.view.DragEvent.ACTION_DROP->{
                                        view.alpha=1f
                                        val card=event.localState as? BoardCard
                                        if(card!=null&&!busy&&!boardUploadGate.get()){
                                            when{
                                                card.lane==BoardLane.IDEAS->queueSelected(listOf(captureRepo to card))
                                                PendingReview.canAccept(card)->editBacklog(card,forceReopen=true)
                                                PendingReview.canAnswer(card)->stage(listOf(PendingReview(captureRepo,card,"用户拖回未开始，要求重新处理")))
                                            }
                                        }
                                        true
                                    }
                                    else->true
                                }
                            }
                        }
                        val tone=when(lane){BoardLane.IDEAS->colors.purple;BoardLane.BACKLOG->colors.blue;BoardLane.ACTIVE->colors.green;else->colors.amber}
                        val heading=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                        heading.addView(View(this).apply{background=shape(tone,3)},LinearLayout.LayoutParams(dp(4),dp(16)).apply{marginEnd=dp(7)})
                        heading.addView(diaryText(display,14f,colors.text,true),LinearLayout.LayoutParams(0,-2,1f))
                        val counter=diaryText(if(cards.isEmpty()&&complete.size<wanted.size)"—" else items.size.toString(),21f,tone,true)
                        heading.addView(counter,LinearLayout.LayoutParams(-2,-2))
                        tile.addView(heading,LinearLayout.LayoutParams(-1,dp(43)))
                        if(preview.isEmpty()&&complete.size==wanted.size&&wanted.isNotEmpty()){
                            label(tile,"暂无",12f).setTextIsSelectable(false)
                        }
                        val next=when(lane){
                            BoardLane.IDEAS->"已同步点子可由开发窗口直接领取"
                            BoardLane.BACKLOG->"等开发窗口领取"
                            BoardLane.ACTIVE->"开发端在处理"
                            BoardLane.DECISION->"待验收 "+accepts+" · 待介入 "+assists
                            else->""
                        }
                        label(tile,next,11f).setTextIsSelectable(false)
                        preview.take(2).forEach{(repo,item)->
                            label(tile,projectLabel(repo,item)+" · "+item.title,13f).apply{
                                setPadding(dp(2),dp(4),dp(2),dp(4))
                                maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END;setTextIsSelectable(false)
                                if(item.id !in localIds&&(item.lane==BoardLane.IDEAS||PendingReview.canAccept(item)||PendingReview.canAnswer(item)))setOnLongClickListener{v->
                                    if(busy||boardUploadGate.get())false else v.startDragAndDrop(android.content.ClipData.newPlainText("feedback",item.id),View.DragShadowBuilder(v),item,0)
                                }
                            }
                        }
                        row.addView(tile,LinearLayout.LayoutParams(0,-1,1f).apply{setMargins(dp(3),dp(3),dp(3),dp(3))})
                    }
                    grid.addView(row,LinearLayout.LayoutParams(-1,-2,1f))
                }
                body.addView(grid,LinearLayout.LayoutParams(-1,-2,1f))
                val direct=LinearLayout(this)
                direct.addView(diaryTap("＋ 记点子","直接写点子",14f,colors.blue){
                    boardLane=BoardLane.IDEAS;captureOpen=true;render()
                    scrollSurface?.post{scrollSurface?.scrollTo(0,0)}
                },LinearLayout.LayoutParams(0,dp(48),1f))
                val key="board_stream_v1"
                val stream=prefs.getBoolean(key,false)
                direct.addView(diaryTap(if(stream)"收起列表" else "展开未完成列表","切换连续列表",13f){
                    prefs.edit().putBoolean(key,!stream).apply();render()
                },LinearLayout.LayoutParams(0,dp(48),1f))
                body.addView(direct)
            }else{
                val top=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                top.addView(diaryTap("‹ 看板","返回需求四宫格",14f){boardLane=null;boardHistory=false;render()},LinearLayout.LayoutParams(dp(72),dp(48)))
                label(top,if(boardHistory)"历史／未标记" else if(activeLane==BoardLane.DECISION)"待审核" else activeLane?.title.orEmpty(),19f)
                body.addView(top)
            }
            if(activeLane==BoardLane.DECISION){
                val bar=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                ReviewSlice.visible.forEach{slice->
                    val number=cards.count{BoardWorkflow.inReview(it.second,slice)}
                    val action=diaryTap(slice.title+" "+number,slice.title,13f,if(reviewSlice==slice)colors.blue else colors.muted){reviewSlice=slice;render()}
                    action.background=shape(if(reviewSlice==slice)colors.selected else colors.panel,9)
                    action.isSelected=reviewSlice==slice
                    bar.addView(action,LinearLayout.LayoutParams(0,dp(44),1f).apply{setMargins(dp(2),dp(2),dp(2),dp(4))})
                }
                body.addView(bar)
            }
            val rows=when{
                boardHistory->cards.filter{it.second.lane==null}
                activeLane==BoardLane.DECISION->cards.filter{BoardWorkflow.inReview(it.second,reviewSlice)}
                activeLane!=null->cards.filter{it.second.lane==activeLane}
                prefs.getBoolean("board_stream_v1",false)->cards.filter{it.second.lane!=null&&it.second.lane!=BoardLane.DELIVERY}
                else->emptyList()
            }
            if(activeLane==BoardLane.IDEAS){
                val actions=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                body.addView(actions)
                val add=diaryTap(if(captureOpen)"收起" else "＋ 记点子","直接在看板记录点子",14f){
                    captureOpen=!captureOpen;render()
                }
                actions.addView(add,LinearLayout.LayoutParams(0,dp(48),1f))
                val eligible=rows.filter{(_,card)->card.id.startsWith("FB-")}
                val keys=eligible.map{it.first to it.second.id}.toSet()
                val all=keys.isNotEmpty()&&keys.none{it in excludedIdeas}
                val selectAll=diaryTap(if(all)"取消全选" else "全选","选择当前筛选下所有点子，包括本机草稿",13f){
                    if(all)excludedIdeas.addAll(keys) else excludedIdeas.removeAll(keys)
                    render()
                }.apply{isEnabled=!busy&&keys.isNotEmpty()}
                actions.addView(selectAll,LinearLayout.LayoutParams(0,dp(48),1f))
                val chosen=eligible.filter{(repo,card)->(repo to card.id) !in excludedIdeas}
                val queue=diaryTap("批量开始 "+chosen.size,"批量授权入队，由 AI 逐条认领",13f){
                    AlertDialog.Builder(this).setTitle("加入未开始？")
                        .setMessage("将 "+chosen.size+" 条一次上传到「未开始」；不上传其他待传变更，也不会自动启动 AI。同步失败会保留在本机，可手动重试。")
                        .setNegativeButton("取消",null).setPositiveButton("确认"){_,_->queueSelected(chosen)}.show()
                }.apply{isEnabled=!busy&&!uploadRunning&&chosen.isNotEmpty();alpha=if(isEnabled)1f else .5f}
                actions.addView(queue,LinearLayout.LayoutParams(0,dp(48),1f))
                if(captureOpen){
                    val composer=LinearLayout(this).apply{
                        orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(8),dp(12),dp(8));background=shape(colors.panel,16)
                    }
                    body.addView(composer,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(8)})
                    val target=boardFilter
                    val draftId=PlanBrowse.draftKey(account,target)
                    label(composer,if(target==null)"先记下来，项目晚点再定" else BulkRefreshPolicy.displayName(target),13f)
                    val input=EditText(this).apply{
                        hint="想到什么，就先写下来";contentDescription="点子原话"
                        setText(prefs.getString(draftId,""));setSelection(text.length)
                        addTextChangedListener(object:android.text.TextWatcher{
                            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){prefs.edit().putString(draftId,s?.toString().orEmpty()).apply()}
                            override fun afterTextChanged(s:android.text.Editable?){}
                        })
                        minLines=2;maxLines=5;setTextColor(colors.text);setHintTextColor(colors.muted)
                        setPadding(dp(10),dp(8),dp(10),dp(8));background=shape(colors.bg,10)
                    }
                    composer.addView(input,LinearLayout.LayoutParams(-1,-2))
                    val save=diaryTap("保存本机","先存本机，批量开始时才上传",14f){
                        val typed=input.text.toString().trim()
                        if(typed.isBlank())input.error="先写一点内容" else runCatching{
                            val doc=FeedbackInbox.withProject(FeedbackInbox.add(FeedbackInbox.empty,typed,unassigned=target==null),target?:captureRepo,captureRepo)
                            val id=FeedbackInbox.rows(doc).single().getString("id")
                            savePending(pending().put(id,JSONObject().put("repo",captureRepo).put("text",doc)))
                            captureOpen=false;prefs.edit().remove(draftId).apply();note="点子已存本机，选中后点「批量开始」";render()
                        }.onFailure{input.error=it.message?:"无法保存"}
                    }.apply{isEnabled=!busy}
                    composer.addView(save,LinearLayout.LayoutParams(-1,dp(48)))
                }
            }
            if(activeLane==BoardLane.DECISION&&reviewSlice!=ReviewSlice.INTERVENTION){
                val eligible=rows.filter{(repo,item)->PendingReview.canAccept(item)&&(repo to item.id) !in pendingIds}
                val keys=eligible.map{it.first to it.second.id}
                val chosen=eligible.filter{(repo,item)->(repo to item.id) in reviewSelected}
                val controls=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                val all=keys.isNotEmpty()&&keys.all{it in reviewSelected}
                val select=diaryTap(if(all)"取消全选" else "全选待验收","只选择当前范围可验收的记录",14f){
                    if(all)reviewSelected.removeAll(keys.toSet()) else reviewSelected.addAll(keys)
                    render()
                }.apply{isEnabled=keys.isNotEmpty()&&!uploadRunning}
                val ok=diaryTap("批量 OK  "+chosen.size,"确认选中项通过验收，先存本机",14f){
                    stage(chosen.map{(repo,item)->PendingReview(repo,item)})
                }.apply{isEnabled=chosen.isNotEmpty()&&!uploadRunning}
                controls.addView(select,LinearLayout.LayoutParams(0,dp(48),1f))
                controls.addView(ok,LinearLayout.LayoutParams(0,dp(48),1f))
                body.addView(controls)
            }
            if((activeLane!=null||boardHistory)&&rows.isEmpty())label(body,if(saved.size<wanted.size||wanted.isEmpty())"没有已读取的卡片" else "暂无",12f)
            rows.forEach{(repo,item)->
                val tile=LinearLayout(this).apply{
                    orientation=LinearLayout.VERTICAL;minimumHeight=dp(48)
                    setPadding(dp(8),dp(4),dp(8),dp(4))
                    isFocusable=true;isClickable=true
                    background=shape(colors.panel,10,colors.line)
                    setOnClickListener{
                        val dialog=AlertDialog.Builder(this@MainActivity).setTitle(projectLabel(repo,item)+" · "+item.id)
                            .setMessage(item.statusText+"\n下一步："+BoardWorkflow.step(item).hint+"\n\n"+item.detail)
                            .setNegativeButton("关闭",null)
                            .setPositiveButton(if(item.lane==BoardLane.IDEAS)"编辑点子／草案" else "查看项目"){_,_->
                                val target=BulkRefreshPolicy.currentProject(item.targetRepo.ifBlank{repo})
                                if(item.lane==BoardLane.IDEAS)requirementScreen(target,dashboardCache.get(target)?.overview,ideaId=item.id) else project(target)
                            }
                        if(item.id in localIds){
                            if(item.lane==BoardLane.IDEAS)dialog.setPositiveButton("开始这条"){_,_->
                                AlertDialog.Builder(this@MainActivity).setTitle("上传到「未开始」？")
                                    .setNegativeButton("取消",null).setPositiveButton("确认"){_,_->queueSelected(listOf(repo to item))}.show()
                            }else dialog.setPositiveButton("重试批量上传"){_,_->uploadReviews(setOf(item.id))}
                        }else if(PendingReview.canEditBacklog(item)){
                             dialog.setPositiveButton("编辑补充说明"){_,_->editBacklog(item)}
                         }
                         if(item.id !in localIds&&item.unassigned&&item.lane in setOf(BoardLane.IDEAS,BoardLane.BACKLOG)&&credential.isNotBlank()){
                            dialog.setNeutralButton("选择项目"){_,_->
                                val repos=visibleRepos()
                                AlertDialog.Builder(this@MainActivity).setTitle("把点子归到项目")
                                    .setItems(repos.map{BulkRefreshPolicy.displayName(it.name)}.toTypedArray()){_,i->assign(repo,item,repos[i].name)}.show()
                            }
                        }else if(PendingReview.canAccept(item)){
                            dialog.setPositiveButton("打回"){_,_->
                                val why=EditText(this@MainActivity).apply{hint="哪一步没通过？";minLines=2;maxLines=6}
                                val answer=AlertDialog.Builder(this@MainActivity).setTitle("打回到「未开始」")
                                    .setView(why).setNegativeButton("取消",null).setPositiveButton("保存",null).create()
                                answer.show()
                                answer.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                                    val value=why.text.toString().trim()
                                    if(value.isBlank())why.error="请写下原因"
                                    else {answer.dismiss();stage(listOf(PendingReview(repo,item,value,rejected=true)))}
                                }
                            }
                            dialog.setNeutralButton("OK／验收通过"){_,_->
                                AlertDialog.Builder(this@MainActivity).setTitle("确认验收通过？")
                                    .setMessage("先在本机标记验收，等你点「上传」再同步到 GitHub。")
                                    .setNegativeButton("取消",null).setPositiveButton("确认"){_,_->review(repo,item)}.show()
                            }
                        }else if(PendingReview.canAnswer(item)){
                            dialog.setNeutralButton("回复并退回"){_,_->
                                val answer=EditText(this@MainActivity).apply{hint="补充所需信息或说明处理结果";minLines=2;maxLines=6}
                                val response=AlertDialog.Builder(this@MainActivity).setTitle("介入处理后移回「未开始」")
                                    .setView(answer).setNegativeButton("取消",null).setPositiveButton("保存",null).create()
                                response.show()
                                response.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                                    val value=answer.text.toString().trim()
                                    if(value.isBlank())answer.error="请写下回复" else {response.dismiss();review(repo,item,value)}
                                }
                            }
                        }
                        dialog.show()
                    }
                }
                label(tile,projectLabel(repo,item)+" · "+(if(item.id in localIds||(repo to item.id) in pendingIds)"本机待上传" else item.statusText),11f).setTextIsSelectable(false)
                if(item.claimOwner.isNotBlank()&&item.state=="IN_PROGRESS")label(tile,"已认领 · "+item.claimedAt.take(16).replace('T',' '),11f).setTextIsSelectable(false)
                label(tile,item.title.take(200),14f).apply{maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END;setTextIsSelectable(false)}
                if(activeLane==BoardLane.DECISION&&PendingReview.canAccept(item)){
                    val line=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                    val key=repo to item.id
                    val check=CheckBox(this).apply{
                        contentDescription="选择验收："+item.title;isEnabled=!uploadRunning
                        isChecked=key in reviewSelected
                        setOnCheckedChangeListener{_,selected->if(selected)reviewSelected.add(key) else reviewSelected.remove(key);render()}
                    }
                    line.addView(check,LinearLayout.LayoutParams(dp(48),dp(48)))
                    line.addView(tile,LinearLayout.LayoutParams(0,-2,1f));body.addView(line)
                }else if(activeLane==BoardLane.IDEAS&&item.id.startsWith("FB-")){
                    val line=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                    val key=repo to item.id
                    val check=CheckBox(this).apply{
                        minimumWidth=dp(48);minimumHeight=dp(48)
                        contentDescription="选择："+item.title+" · "+item.statusText
                        isEnabled=!busy&&!uploadRunning
                        isChecked=isEnabled&&key !in excludedIdeas
                        setOnCheckedChangeListener{_,checked->if(checked)excludedIdeas.remove(key) else excludedIdeas.add(key);render()}
                    }
                    line.addView(check,LinearLayout.LayoutParams(dp(48),dp(48)))
                    line.addView(tile,LinearLayout.LayoutParams(0,-2,1f))
                    body.addView(line,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(4)})
                }else body.addView(tile,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(4)})
            }
        }
        picker.setOnClickListener{
            val repos=visibleRepos()
            val names=(listOf("全部项目")+repos.map{BulkRefreshPolicy.displayName(it.name)}).toTypedArray()
            AlertDialog.Builder(this).setTitle("筛选项目").setItems(names){_,i->
                boardFilter=if(i==0)null else repos[i-1].name
                render()
            }.show()
        }
        fun refreshBoard(automatic:Boolean){
            if(busy||boardRefreshing||boardUploadGate.get())return
            if(credential.isBlank()){if(!automatic)toast("请先配置 GitHub PAT");return}
            if(automatic){
                val elapsed=android.os.SystemClock.elapsedRealtime()
                if(!BoardSyncTiming.shouldAutoRefresh(boardCache.lastRefresh(captureRepo),System.currentTimeMillis(),
                    refreshAgeMinutes(),lastBoardAutoAttempt,elapsed))return
                lastBoardAutoAttempt=elapsed
            }
            boardRefreshing=true
            note=if(automatic)"后台刷新需求…" else "正在读取需求…"
            render()
            val previous=dashboardCache.repos(account)
            dashboardBulk.execute{
                val source=Source(applicationContext,credential)
                val result=runCatching{
                    val doc=source.feedbackDocument(captureRepo,"main")
                    require(doc.sha.isNotBlank()){"看板不可读"}
                    val cards=RequirementBoard.feedback(doc.text)
                    // Read the project list only if its separate cache has never been populated.
                    val projects=if(previous==null)runCatching{
                        source.repos(account).map{RepoMeta(it,source.repoPushedAt[it].orEmpty(),source.repoBranches[it].orEmpty())}
                    }.getOrNull() else null
                    cards to projects
                }
                runOnUiThread{
                    boardRefreshing=false
                    if(!isDestroyed&&account==owner&&credential==token){
                        val message=result.fold({(cards,projects)->
                            boardCache.saveRefresh(captureRepo,cards,System.currentTimeMillis())
                            runCatching{reconcileCaptures(cards)}
                            projects?.let{dashboardCache.saveRepos(account,it)}
                            "中央看板刷新完成 · "+cards.size+" 条"
                        },{error->SyncDiagnostic.boardRefreshMessage(error)})
                        boardRefreshObserver?.invoke(message)
                    }else boardRefreshObserver?.invoke("")
                }
            }
        }
        refresh.setOnClickListener{PlanUsage.record(this,PlanUsage.Event.REFRESH_BOARD);refreshBoard(false)}
        boardRefreshObserver={message->if(g==generation&&!isDestroyed){if(message.isNotBlank())note=message;render()}}
        boardUploadObserver={if(g==generation&&!isDestroyed){uploadRunning=boardUploadGate.get();if(!uploadRunning)note="上传结束，详见日志";render()}}
        render()
        reopenCard?.let{card->reopenCard=null;editBacklog(card,forceReopen=true)}
        refreshBoard(true)
    }

    private fun historyScreen(){
        val current=generation
        val captureRepo="$owner/myplan"
        val excluded=bulkExcluded(owner)
        val localRows=runCatching{JSONArray(prefs.getString("board-review-outbox/"+owner.lowercase(java.util.Locale.ROOT),"[]")?:"[]")}.getOrDefault(JSONArray())
        val staged=(0 until localRows.length()).mapNotNull{i->runCatching{PendingReview.parse(localRows.getJSONObject(i))}.getOrNull()}.associateBy{it.item.id}
        val live=boardCache.get(captureRepo)?.cards.orEmpty().filter{it.id.startsWith("FB-")}.map{card->
            val pending=staged[card.id]
            if(pending!=null&&pending.item.state==card.state&&pending.item.title==card.title)pending.card().copy(targetRepo=card.targetRepo,unassigned=card.unassigned) else card
        }
        val existing=live.mapNotNull{
            val repo=if(it.unassigned)"unassigned" else BulkRefreshPolicy.currentProject(it.targetRepo.ifBlank{captureRepo})
            if(repo!="unassigned"&&!DeliveryArchive.forAccount(repo,owner,excluded))return@mapNotNull null
            val record=JSONObject().put("id",it.id).put("status",it.state).put("text",it.title)
                .put("refs",JSONArray(it.detail.lineSequence().filter{l->l.startsWith("https://github.com/")}.toList()))
            DeliveryArchive.feedback(repo,record,false)
        }
        DeliveryArchiveView(this,dashboardChrome?:body,body,owner,token,excluded,boardFilter,archiveCompleted,
            existing,historyWorker,{current==generation&&!isDestroyed},{show(6)},::link,
            live.associateBy{"fb:"+it.id},{card->reopenCard=card;boardLane=BoardLane.BACKLOG;boardHistory=false;show(6)}).show()
    }

    private fun kitScreen(force:Boolean=false){
        generation++;val g=generation
        kitObserver=null
        kitProgressObserver=null
        body.removeAllViews()
        dashboardChrome?.visibility=View.VISIBLE
        dashboardChrome?.removeAllViews()
        val sections=LinearLayout(this).apply{
            gravity=Gravity.CENTER_VERTICAL
            background=shape(colors.panel,11,colors.line)
        }
        listOf(0 to "依赖状态",1 to "资产库",2 to "AI 建议合并").forEach{(section,name)->
            val selected=kitSection==section
            sections.addView(diaryTap(name,name,14f,if(selected)colors.blue else colors.muted){
                if(kitSection!=section){kitSection=section;kitScreen()}
            }.apply{isSelected=selected;if(selected)background=shape(colors.selected,9)},
                LinearLayout.LayoutParams(0,dp(44),1f))
        }
        dashboardChrome?.addView(sections,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=dp(6)})
        if(kitSection==2){
            body.addView(KitReviewPanel(this,token,prefs,
                "kit-review/"+owner.lowercase(java.util.Locale.ROOT),assetExecutor,{ action->runOnUiThread{action()} },::link,
                ::beginGitUpload,::gitUploadPhase,::endGitUpload))
            return
        }
        if(kitSection==1){
            body.addView(KitAssetsView(this,KitAssetRepository(applicationContext,owner,token),prefs,
                "kit-asset-picks/"+owner.lowercase(java.util.Locale.ROOT),assetExecutor,::link),
                LinearLayout.LayoutParams(-1,-2))
            return
        }
        val top=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        top.addView(diaryText("仓库依赖",16f,colors.text,true),LinearLayout.LayoutParams(0,dp(48),1f))
        val refresh=diaryTap("刷新依赖","只读检查各仓库的 Kit 组件版本",13f){kitScreen(true)}
        top.addView(refresh,LinearLayout.LayoutParams(0,dp(48),1f))
        val approvals=runCatching{
            assets.open("kit-distribution-allowlist.json").bufferedReader().use{JSONObject(it.readText())}
        }.getOrDefault(JSONObject())
        val sync=diaryTap("一键分发","一次分发全部已审核并且没有冲突的组件",13f){
            if(!kitSyncBusy&&!kitLoading){
                val snapshot=kitCache.get(owner)?.snapshot?.visible(bulkExcluded(owner))
                val distributable=snapshot?.let{KitAutoPolicy.manualTargets(it,approvals)}.orEmpty()
                if(snapshot==null)toast("尚未检查依赖，请先刷新")
                else if(distributable.isEmpty())toast("没有可分发项；需审核或专用的组件不会分发")
                else{
                    val targets=distributable.entries.joinToString("\n"){(repo,groups)->
                        val name=when(val key=repo.substringAfter('/')){
                            "dual-sub-replay"->"Replay"
                            "mythink"->"My Think"
                            "mywork"->BulkRefreshPolicy.displayName(repo)
                            "myplan"->"My Plan"
                            else->key
                        }
                        val labels=mapOf("updater" to "更新","calendar" to "日历","requirements" to "需求",
                            "storage" to "本地存储","upload" to "Git 上传","git-diff" to "Git Diff","feature-usage" to "用量")
                        name+"："+groups.joinToString("、"){labels[it]?:it}
                    }
                    AlertDialog.Builder(this).setTitle("一键分发 ${distributable.values.sumOf{it.size}} 项")
                        .setMessage(targets+"\n\n只同步已审核的代码。各仓库自行出包；不会安装 APK 或修改用量设置。")
                        .setNegativeButton("取消",null)
                        .setPositiveButton("分发"){_,_->startKitSync(distributable.keys.toList(),snapshot.sha,distributable)}.show()
                }
            }
        }
        top.addView(sync,LinearLayout.LayoutParams(0,dp(48),1f))
        body.addView(top)
        label(body,"源码状态只代表仓库文件；APK 发布和这部手机的安装版本单独显示。",12f)
        val autoPanel=diaryTap("自动分发","设置基础组件自动分发",13f){
            val text=KitAuto.summary(this)+"\n\nMyKit 只存源码。My Plan 用本机 PAT 分发有变化、已登记且无冲突的基础组件；宿主现有工作流负责出包。Android 后台约每 30 分钟核对，不保证准点。"
            val b=AlertDialog.Builder(this).setTitle("My Plan 自动分发").setMessage(text)
                .setPositiveButton(if(KitAuto.enabled(this))"关闭自动分发" else "开启自动分发"){_,_->
                    KitAuto.setEnabled(this,!KitAuto.enabled(this))
                }.setNegativeButton("关闭",null)
            if(KitAuto.enabled(this))b.setNeutralButton("现在核对"){_,_->KitAuto.requestNow(this);toast("已安排后台核对")}
            b.show()
        }
        body.addView(autoPanel,LinearLayout.LayoutParams(-1,-2))
        val syncStatus=diaryTap("","查看目标仓库构建",12f){link(kitSyncLink)}
        body.addView(syncStatus,LinearLayout.LayoutParams(-1,-2))
        val progressCard=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(8),dp(2),dp(8),dp(4))}
        body.addView(progressCard,LinearLayout.LayoutParams(-1,-2))
        val statusText=label(progressCard,"",13f)
        val progressBar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal)
        progressCard.addView(progressBar,LinearLayout.LayoutParams(-1,dp(6)))
        val details=diaryTap("展开刷新详情","查看每个仓库的检查结果",13f){}
        progressCard.addView(details,LinearLayout.LayoutParams(-1,dp(44)))
        val logs=label(progressCard,"",12f)
        fun renderProgress(){
            if(g!=generation||isDestroyed)return
            val v=kitInspection
            progressCard.visibility=if(v==null)View.GONE else View.VISIBLE
            if(v==null)return
            statusText.text=v.summary()
            progressBar.visibility=if(v.active)View.VISIBLE else View.GONE
            progressBar.isIndeterminate=v.total==0
            if(v.total>0){progressBar.max=v.total;progressBar.progress=v.completed}
            details.visibility=if(v.results.isEmpty())View.GONE else View.VISIBLE
            details.text=if(kitInspectionDetails)"收起刷新详情" else "展开刷新详情"
            logs.visibility=if(kitInspectionDetails&&v.results.isNotEmpty())View.VISIBLE else View.GONE
            logs.text=v.results.joinToString("\n")
        }
        details.setOnClickListener{kitInspectionDetails=!kitInspectionDetails;renderProgress()}
        kitProgressObserver=::renderProgress
        val info=label(body,"读取本地缓存…",13f)
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        body.addView(panel)
        val account=owner
        fun render(cached:CachedKit?,error:String?){
                    if(g!=generation||isDestroyed)return
                    renderProgress()
                    autoPanel.text=KitAuto.summary(this)
                    panel.removeAllViews()
                    refresh.isEnabled=!kitLoading&&!kitSyncBusy
                    refresh.text=if(kitLoading)"检查中…" else "刷新依赖"
                    sync.isEnabled=!kitSyncBusy&&!kitLoading
                    sync.text=if(kitSyncBusy)"处理中…" else "一键分发"
                    syncStatus.text=kitSyncMessage+" · 查看构建"
                    syncStatus.visibility=if(kitSyncMessage.isBlank())View.GONE else View.VISIBLE
                    if(cached==null){
                        info.text=error?.let{"读取失败："+it}?:if(kitLoading)"首次读取组件…" else "暂无缓存"
                        return
                    }
                    val snapshot=cached.snapshot.visible(bulkExcluded(account))
                    val groups=snapshot.rows.flatMap{it.groups}
                    val checked=java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.getDefault()).format(java.util.Date(cached.checkedAt))
                    val distribution=KitAutoPolicy.manualTargets(snapshot,approvals)
                    val canDistribute=distribution.values.sumOf{it.size}
                    val separate=groups.count{it.state==KitState.OUTDATED}-canDistribute
                    info.text="MyKit "+snapshot.sha.take(8)+" · "+canDistribute+" 项可分发 · "+separate+" 项需单独处理 · "+groups.count{it.state==KitState.CONFLICT}+" 项冲突\n"+
                        "缓存 "+checked+(if(kitLoading)" · 正在刷新" else "")+(error?.let{" · 刷新失败："+it}?:"")
                    val legend=label(panel,"源码：✓ 一致   ↑ 可分发   ! 未登记改动/缺失   ◇ 需审核/专用   ? 未知   — 未登记",11f)
                    legend.setTextColor(colors.muted)
                    val titles=linkedMapOf(KitGitColumn.KEY to "Git","calendar" to "日历","requirements" to "需求",
                        "storage" to "存储","feature-usage" to "用量")
                    val keys=(titles.keys+groups.map{it.name}.filterNot{it in KitGitColumn.children}).distinct()
                    val columns=keys.map{titles[it]?:it}
                    fun addRow(rawName:String,values:List<KitGroup>,repo:String?){
                        val name=when(rawName){
                            "dual-sub-replay"->"Replay"
                            "myplan"->"My Plan"
                            "mythink"->"My Think"
                            "mywork"->repo?.let(BulkRefreshPolicy::displayName)?:rawName
                            else->rawName
                        }
                        val row=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=dp(42)}
                        val nameView=diaryText(name,13f,colors.text,repo==null)
                        row.addView(nameView,LinearLayout.LayoutParams(0,dp(42),2.2f))
                        for(i in keys.indices){
                            val group=values.firstOrNull{it.name==keys[i]}
                            val allowed=repo?.let{distribution[it]}.orEmpty()
                            val git=if(repo!=null&&keys[i]==KitGitColumn.KEY)KitGitColumn.of(values,allowed) else null
                            val needsReview=repo!=null&&group?.state==KitState.OUTDATED&&keys[i] !in distribution[repo].orEmpty()
                            val text=if(repo==null)columns[i] else git?.symbol?:if(needsReview)"◇" else group?.state?.symbol?:"—"
                            val tint=if(repo==null)colors.muted else if(needsReview)colors.blue else when(git?.state?:group?.state){
                                KitState.CURRENT->colors.green;KitState.OUTDATED->colors.amber
                                KitState.CONFLICT->colors.red;KitState.MANUAL->colors.blue;else->colors.muted
                            }
                            val cell=diaryText(text,if(repo==null)11f else 14f,tint,true).apply{gravity=Gravity.CENTER;maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END}
                            row.addView(cell,LinearLayout.LayoutParams(0,dp(42),1f))
                            if(repo!=null)cell.setOnClickListener{
                                AlertDialog.Builder(this).setTitle(name+" · "+columns[i])
                                    .setMessage(when{
                                        git!=null->KitGitColumn.details(values,allowed)
                                        group==null->"该组件未登记；不代表未使用。"
                                        needsReview->
                                            "有新版，但还未审核或不在分发范围。\n\n"+group.detail
                                        else->group.detail
                                    })
                                    .setPositiveButton("关闭",null).show()
                            }
                            cell.contentDescription=name+" "+columns[i]+" "+(git?.label?:if(needsReview)"需审核" else group?.state?.label?:"未登记")
                        }
                        if(repo!=null)nameView.apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END;setOnClickListener{link("https://github.com/"+repo)}}
                        panel.addView(row)
                        if(repo!=null&&KitDistributionPolicy.eligible(repo.substringAfter('/')))
                            label(panel,KitAuto.status(this,repo),11f).apply{setTextColor(colors.muted);setPadding(0,0,0,dp(5))}
                        panel.addView(View(this).apply{setBackgroundColor(colors.line)},LinearLayout.LayoutParams(-1,dp(1)))
                    }
                    addRow("仓库",emptyList(),null)
                    val registered=snapshot.rows.map{it.repo.lowercase(java.util.Locale.ROOT)}.toSet()
                    val others=withActiveThink(account,dashboardCache.repos(account).orEmpty()).map{it.name}
                        .filter{it.lowercase(java.util.Locale.ROOT) !in registered&&it.lowercase(java.util.Locale.ROOT) !in bulkExcluded(account)}
                    snapshot.rows.forEach{r->addRow(r.repo.substringAfter('/'),r.groups,r.repo)}
                    others.distinct().sorted().forEach{r->addRow(r.substringAfter('/'),emptyList(),r)}
                    label(panel,"自动分发仅覆盖已登记的基础组件；冲突、专用实现和隐藏仓库不会被覆盖。",12f)
        }
        kitObserver=::render
        val cached=kitCache.get(account)
        if(!kitSyncBusy&&KitCachePolicy.shouldFetch(cached,force,kitLoading)){
            kitLoading=true
            kitInspection=KitInspectionProgress("等待开始检查")
            kitInspectionDetails=false
            val epoch=kitEpoch
            val credential=token
            val excluded=bulkExcluded(account)
            executor.execute{
                val result=runCatching{KitDependencies(applicationContext,credential).inspect(excluded){p->publishKitInspection(p,epoch,account)}}
                runOnUiThread{
                    // Cache completion survives navigation, but never a credential/account change.
                    if(isDestroyed||epoch!=kitEpoch||owner!=account)return@runOnUiThread
                    kitLoading=false
                    val error=result.fold({snapshot->
                        kitCache.put(account,CachedKit(snapshot,System.currentTimeMillis()));null
                    },{it.message?:"未知错误"})
                    kitObserver?.invoke(kitCache.get(account),error)
                }
            }
        }
        render(cached,null)
    }

    private fun publishKitInspection(p:KitInspectionProgress,epoch:Int,account:String){
        runOnUiThread{
            if(isDestroyed||epoch!=kitEpoch||owner!=account)return@runOnUiThread
            kitInspection=p
            kitProgressObserver?.invoke()
        }
    }

    private fun startKitSync(targets:List<String>,expectedSha:String,groups:Map<String,Set<String>>){
        if(kitSyncBusy||kitLoading)return
        val account=owner;val credential=token;val epoch=kitEpoch
        val excluded=bulkExcluded(account)
        kitSyncBusy=true;kitSyncMessage="正在通过本机 PAT 分发…";kitSyncLink=KitWorkflow.PAGE
        kitObserver?.invoke(kitCache.get(account),null)
        kitSyncExecutor.execute{
            val workflow=KitWorkflow(applicationContext,credential)
            val result=runCatching{
                synchronized(KitAuto.writeLock) {
                workflow.syncOwners(targets,expectedSha,groups,allowReviewedUsage=true,
                    receipt={repo,result->result.getOrNull()?.let{KitAuto.record(applicationContext,repo,it,expectedSha)}},
                    mayPublish={!isDestroyed&&epoch==kitEpoch&&owner==account},
                    progress={message,url ->
                    runOnUiThread{
                        if(!isDestroyed&&epoch==kitEpoch&&owner==account){
                            kitSyncMessage=message;kitSyncLink=url
                            kitObserver?.invoke(kitCache.get(account),null)
                        }
                    }
                })
                }
            }
            // A failed request can still have published an earlier selected host; always recheck.
            val refreshed=runCatching{
                KitDependencies(applicationContext,credential).inspect(excluded){p->publishKitInspection(p,epoch,account)}
            }
            runOnUiThread{
                if(isDestroyed||epoch!=kitEpoch||owner!=account)return@runOnUiThread
                kitSyncBusy=false
                kitSyncMessage=result.getOrElse{"分发请求或查询失败："+(it.message?:"未知错误")+"；请刷新核对，勿盲目重试"}
                refreshed.onSuccess{kitCache.put(account,CachedKit(it,System.currentTimeMillis()))}
                if(refreshed.isFailure)kitSyncMessage+="；依赖检查失败，请点「刷新依赖」"
                kitObserver?.invoke(kitCache.get(account),null)
            }
        }
    }

    private fun settings(){
        val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(4),dp(16),dp(12))}
        val scroll=ScrollView(this).apply{addView(panel)}
        label(panel,updater.versionSummary(),15f)
        val dialog=AlertDialog.Builder(this).setTitle("设置").setView(scroll)
            .setPositiveButton("保存",null).setNegativeButton("关闭",null).create()
        button(panel,"检查并更新"){dialog.dismiss();updater.menu()}
        button(panel,"My Todo 签名生成器"){dialog.dismiss();startActivity(Intent(this,TodoSigningActivity::class.java))}
        button(panel,"仓库巡检与通知"){dialog.dismiss();PlanUsage.record(this,PlanUsage.Event.WATCH);showWatch()}
        button(panel,"功能使用统计"){dialog.dismiss();show(9)}
        val exclusionButton=button(panel,"隐藏仓库（${bulkExcluded(owner).size}）"){}
        exclusionButton.setOnClickListener{bulkExclusionSettings(owner){exclusionButton.text="隐藏仓库（${bulkExcluded(owner).size}）"}}
        button(panel,"导入 Soul 开发配置与草稿"){dialog.dismiss();importMigration()}
        label(panel,"下载勾选阈值（单个附件）",12f)
        val threshold=EditText(this).apply{
            inputType=InputType.TYPE_CLASS_NUMBER;isSingleLine=true
            setText(prefs.getInt("download_threshold",2).coerceIn(1,100).toString())
        }
        panel.addView(threshold)
        label(panel,"需求看板同步",19f)
        fun timingSpinner(title:String, choices:List<Int>, current:Int):Spinner {
            label(panel,title,12f)
            val spinner=Spinner(this).apply{
                adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,
                    choices.map{if(it==0)"关闭（只手动刷新）" else "$it 分钟"})
                setSelection(choices.indexOf(current).coerceAtLeast(0))
                contentDescription=title
            }
            panel.addView(spinner,LinearLayout.LayoutParams(-1,dp(48)))
            return spinner
        }
        val uploadTime=timingSpinner("自动上传等待",BoardSyncTiming.uploadOptions,uploadQuietMinutes())
        label(panel,"开启自动上传后，从最后一次改动起计时。手动上传不等待。",12f)
        val refreshTime=timingSpinner("进入看板时自动刷新间隔",BoardSyncTiming.refreshOptions,refreshAgeMinutes())
        label(panel,"先显示缓存。超过设定间隔才刷新，不会上传。",12f)
        label(panel,"GitHub 账号",19f)
        label(panel,"用户名",12f)
        val name=EditText(this).apply{setText(owner);hint="GitHub 用户名";isSingleLine=true}
        panel.addView(name)
        label(panel,"PAT",12f)
        val secret=EditText(this).apply{
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine=true
            transformationMethod=null
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            hint="GitHub PAT"
            setText(token)
        }
        panel.addView(secret)
        if(vaultError.isNotBlank())label(panel,vaultError,12f)
        label(panel,"清空 PAT 后保存即可删除凭据。",12f)
        dialog.show()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
            val o=name.text.toString().trim()
            val t=secret.text.toString().trim()
            val limit=threshold.text.toString().toIntOrNull()
            if(limit==null||limit !in 1..100){threshold.error="请输入 1–100";return@setOnClickListener}
            if(!o.matches(Regex("[A-Za-z0-9-]{1,39}"))){name.error="用户名无效";return@setOnClickListener}
            try{

                if(t.isBlank()){
                    vault.delete("pat")
                }else{
                    vault.write("pat",t)
                }
                if(token!=t||owner!=o){offsets.clear();currentLocation=null;boardLane=null;boardHistory=false;cancelAutoUpload();lastBoardAutoAttempt=null;dashboardCache.clear();kitCache.clear();boardCache.clear();boardFilter=null;kitEpoch++;kitLoading=false;kitInspection=null;kitInspectionDetails=false;kitSyncBusy=false;kitSyncMessage="";kitSyncLink=KitWorkflow.PAGE;kitObserver=null}
                token=t;owner=o;vaultError=""
                PlanUsage.observed(this, token)
                prefs.edit().putString("owner",owner).putInt("download_threshold",limit)
                    .putInt("board_upload_quiet_minutes",BoardSyncTiming.uploadOptions[uploadTime.selectedItemPosition])
                    .putInt("board_refresh_age_minutes",BoardSyncTiming.refreshOptions[refreshTime.selectedItemPosition]).apply()
                KitAuto.ensure(this)
                rearmAutoUpload()
                dialog.dismiss();invalidateDashboard();show(screen)
            }catch(e:Exception){toast("无法保存凭据")}
        }
    }
    private fun withActiveThink(account:String,repos:List<RepoMeta>):List<RepoMeta>{
        if(!BulkRefreshPolicy.includeSuccessor(account))return repos
        val active=repos.filterNot{BulkRefreshPolicy.isRetired(it.name)}
        return active+listOf(BulkRefreshPolicy.ACTIVE_THINK,BulkRefreshPolicy.ACTIVE_PLAN)
            .filter{repo->active.none{it.name.equals(repo,true)}}.map{RepoMeta(it,"","main")}
    }
    private fun bulkExcluded(account:String):Set<String>{
        val key=BulkRefreshPolicy.preferenceKey(account)
        val old=prefs.getStringSet(key,emptySet()).orEmpty().toSet()
        val first=BulkRefreshPolicy.includeSuccessor(account)&&!prefs.getBoolean("successor_roster_v2",false)
        val normalized=BulkRefreshPolicy.migrationExclusions(account,old,first)
        if(first)prefs.edit().putStringSet(key,normalized).putBoolean("successor_roster_v2",true).apply()
        return normalized
    }
    private fun bulkExclusionSettings(account:String,done:()->Unit){
        val saved=bulkExcluded(account)
        val repos=BulkRefreshPolicy.choices(withActiveThink(account,dashboardCache.repos(account).orEmpty()).map{it.name},saved)
            .filterNot{BulkRefreshPolicy.includeSuccessor(account)&&it.equals(BulkRefreshPolicy.LEGACY_SOUL,true)}
        if(repos.isEmpty()){toast("请先在开发页读取仓库列表，再配置排除项");return}
        val selected=BooleanArray(repos.size){BulkRefreshPolicy.key(repos[it]) in saved}
        AlertDialog.Builder(this).setTitle("隐藏仓库（勾选后不再显示或刷新）")
            .setMultiChoiceItems(repos.toTypedArray(),selected){_,i,checked->selected[i]=checked}
            .setPositiveButton("保存"){_,_->
                val excluded=repos.filterIndexed{i,_->selected[i]}.map{BulkRefreshPolicy.key(it)}.toSet()
                prefs.edit().putStringSet(BulkRefreshPolicy.preferenceKey(account),BulkRefreshPolicy.migrationExclusions(account,excluded,false)).apply()
                done()
                invalidateDashboard()
            if(screen==0||screen==1||screen==6)show(screen)
            }.setNegativeButton("取消",null).show()
    }
    private fun toast(s:String)=Toast.makeText(this,s,Toast.LENGTH_LONG).show()
    private fun <T> work(status:String,task:(Source)->T,done:(T)->Unit){
        val g=++generation;val msg=label(body,status);val currentToken=token
        executor.execute{
            try{val value=task(Source(applicationContext,currentToken));runOnUiThread{if(g==generation&&!isDestroyed){msg.text="读取完成";done(value)}}}
            catch(e:Exception){runOnUiThread{if(g==generation&&!isDestroyed)msg.text="读取失败："+(e.message?:"未知错误")}}
        }
    }
    private fun link(url:String){val u=Uri.parse(url);if(u.scheme=="https"&&u.host=="github.com")startActivity(Intent(Intent.ACTION_VIEW,u))}
    private fun repoOrder(repo:String)=prefs.getInt("$repo/order",0)
    private fun repoOrderMenu(repo:String,done:()->Unit){
        val labels=arrayOf("置顶","普通排序","置底")
        val values=intArrayOf(-1,0,1)
        AlertDialog.Builder(this).setTitle(BulkRefreshPolicy.displayName(repo))
            .setSingleChoiceItems(labels,values.indexOf(repoOrder(repo)).coerceAtLeast(0)){d,i->
                prefs.edit().putInt("$repo/order",values[i]).apply();d.dismiss();done()
            }.setNegativeButton("取消",null).show()
    }
    private fun loadOverview(source:Source,repo:String,branch:String):RepoOverview{
        val release=runCatching{source.latestRelease(repo)}
        val flows=runCatching{source.workflows(repo)}
        fun load(test:Boolean):Pair<Run?,String>{
            if(flows.isFailure)return null to "读取失败"
            val choice=DashboardStatus.choose(flows.getOrThrow(),prefs.getString("$repo/"+if(test)"test" else "build",null),test)
            val id=choice.id?:return null to choice.reason
            val other=DashboardStatus.choose(flows.getOrThrow(),prefs.getString("$repo/"+if(test)"build" else "test",null),!test)
            if(id==other.id)return null to "待配置"
            val result=runCatching{source.run(repo,id,branch=branch)}
            return if(result.isFailure)null to "读取失败" else result.getOrNull() to ""
        }
        val (build,bNote)=load(false);val (test,tNote)=load(true)
        val req=runCatching{source.requirementPreview(repo,branch,build,test)}
        return RepoOverview(release.getOrNull(),if(release.isFailure)"读取失败" else null,build,bNote,test,tNote,req.getOrNull(),
            if(req.isFailure)"读取失败" else if(req.getOrNull()==null)"未接入或无读取权限" else "")
    }
    private fun dev(){
        val currentOwner=owner
        val slot=dashboardChrome?:body
        dashboardAttach?.let{it(slot,body);return}
        val chrome=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        slot.addView(chrome)
        val toolbar=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(0,0,0,0)}
        val progress=TextView(this).apply{text="本地缓存";textSize=11f;setTextColor(colors.muted);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END}
        toolbar.addView(progress,LinearLayout.LayoutParams(0,-2,1f))
        val sort=TextView(this).apply{textSize=12f;setTextColor(colors.blue);gravity=Gravity.CENTER;setPadding(dp(6),dp(10),dp(6),dp(10))}
        toolbar.addView(sort)
        val versionRefresh=TextView(this).apply{
            text="刷新已发布";textSize=12f;setTypeface(typeface,Typeface.BOLD);setTextColor(colors.blue);gravity=Gravity.CENTER
            setPadding(dp(8),0,dp(8),0);background=shape(colors.panel,6,colors.line)
        }
        toolbar.addView(versionRefresh,LinearLayout.LayoutParams(-2,dp(48)))
        val more=TextView(this).apply{text="⋮";textSize=23f;gravity=Gravity.CENTER;setTextColor(colors.muted);contentDescription="更多刷新操作"}
        toolbar.addView(more,LinearLayout.LayoutParams(dp(40),dp(48)))
        chrome.addView(toolbar)
        val progressPanel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(4),0,dp(4),dp(4));visibility=View.GONE}
        val current=TextView(this).apply{textSize=12f;setTextColor(colors.text);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END}
        val bar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{
            max=100;this.progress=0;progressTintList=android.content.res.ColorStateList.valueOf(colors.blue)
            progressBackgroundTintList=android.content.res.ColorStateList.valueOf(colors.line)
        }
        val result=TextView(this).apply{textSize=11f;setTextColor(colors.muted);maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END}
        val stop=diaryTap("停止","停止批量刷新",12f){}
        stop.visibility=View.GONE
        progressPanel.addView(stop,LinearLayout.LayoutParams(-1,dp(36)))
        progressPanel.addView(current);progressPanel.addView(bar,LinearLayout.LayoutParams(-1,dp(4)).apply{topMargin=dp(2);bottomMargin=dp(2)});progressPanel.addView(result)
        chrome.addView(progressPanel)
        val table=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        body.addView(table)
        val weights=floatArrayOf(1.95f,0f,1.55f,.78f,.65f,.83f,1.08f)
        fun row():LinearLayout=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;orientation=LinearLayout.HORIZONTAL}
        fun cell(parent:LinearLayout,s:String,i:Int,header:Boolean=false):TextView=TextView(this).apply{
            text=s;textSize=if(header)10f else 12f;setTextColor(if(header)colors.muted else colors.text)
            isSingleLine=true;maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
            gravity=if(i==0)Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
            setPadding(dp(2),0,dp(2),0);if(header)setTypeface(typeface,Typeface.BOLD)
            if(!header&&i!=0&&i!=1)setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP)
            if(i==1){setPadding(0,0,0,0);parent.addView(this,LinearLayout.LayoutParams(dp(40),dp(if(header)26 else 42)))}
            else parent.addView(this,LinearLayout.LayoutParams(0,dp(if(header)26 else 42),weights[i]))
        }
        val header=row().apply{background=shape(colors.panel,6)}
        listOf("仓库","刷新","版本","构建","测","验收","更新").forEachIndexed{i,s->cell(header,s,i,true)}
        table.addView(header)
        val rows=linkedMapOf<String,LinearLayout>()
        val names=mutableMapOf<String,TextView>()
        val fields=mutableMapOf<String,List<TextView>>()
        val buildFields=mutableMapOf<String,TextView>()
        val requirementFields=mutableMapOf<String,TextView>()
        val pushed=mutableMapOf<String,String>()
        val metadata=linkedMapOf<String,RepoMeta>()
        val refreshButtons=mutableMapOf<String,TextView>()
        val cached=mutableMapOf<String,CachedRepo>()
        val busy=mutableSetOf<String>()
        var batchRunning=false
        var batchEpoch=0L
        var discovering=false
        var focusRepo:String?=null
        val changedCells=mutableMapOf<String,Set<String>>()
        val baseColors=mutableMapOf<String,Int>()
        var byRecent=prefs.getBoolean("dev_sort_recent",false)
        fun paintRow(repo:String){
            val row=rows[repo]?:return
            val base=baseColors[repo]?:colors.bg
            row.background=shape(if(repo==focusRepo)colors.selected else base,0)
            val columns=fields[repo]?:return
            val cells=mapOf("版本" to columns[0],"出包" to buildFields.getValue(repo),
                "测试" to columns[1],"需求" to requirementFields.getValue(repo),"更新" to columns[2])
            val changes=changedCells[repo].orEmpty()
            cells.forEach{(key,cell)->
                val changed=key in changes || (key=="出包" && ("整包" in changes || "差分" in changes || "整包单附件" in changes || "差分单附件" in changes))
                cell.background=if(changed)shape(colors.selected,0) else null
            }
        }
        fun focus(repo:String?){
            val old=focusRepo;focusRepo=repo
            old?.let{paintRow(it)};repo?.let{paintRow(it)}
        }
        val modes=listOf("表格","详情","异常")
        var mode=prefs.getInt("repo_layout_v1",0).coerceIn(0,2)
        val filters=row()
        val counts=diaryText("",12f,colors.muted)
        filters.addView(counts,LinearLayout.LayoutParams(0,-2,1f))
        chrome.addView(filters)
        filters.addView(diaryTap("待审","全部项目待审核",13f,colors.amber){
            boardFilter=null;boardLane=BoardLane.DECISION;boardHistory=false;reviewSlice=ReviewSlice.ALL
            PlanUsage.record(this,PlanUsage.Event.BOARD);show(6)
        },LinearLayout.LayoutParams(dp(46),dp(44)))
        fun problem(repo:String):Boolean{
            val o=cached[repo]?.overview?:return false
            val labels=listOf(DashboardStatus.runLabel(o.build,o.buildNote),DashboardStatus.runLabel(o.test,o.testNote))
            return labels.any{it=="失败"||it=="读取失败"}||o.releaseError!=null||o.requirementsNote=="读取失败"||PlanBrowse.differentCommits(o.build,o.test)
        }
        fun summary(){
            counts.text="仓库 "+rows.size+" · 异常 "+rows.keys.count(::problem)
        }
        fun reorder(){
            summary()
            sort.text=if(byRecent)"最近更新 ▾" else "名称 ▾"
            val base=compareBy<String>{repoOrder(it)}
            val comparator=if(byRecent)base.thenByDescending{pushed[it].orEmpty()}.thenBy{it.lowercase(java.util.Locale.ROOT)}
                else base.thenBy{it.lowercase(java.util.Locale.ROOT)}
            table.removeAllViews()
            if(mode==0)table.addView(header)
            val visible=rows.keys.sortedWith(comparator).filter{mode!=2||problem(it)}
            if(mode==2&&visible.isEmpty())label(table,"已读取的仓库里暂无异常 · 未查询 "+rows.keys.count{it !in cached},14f)
            visible.forEachIndexed{i,repo->
                val r=rows.getValue(repo)
                baseColors[repo]=if(i%2==0)colors.panel else colors.bg
                paintRow(repo)
                val marker=when(repoOrder(repo)){-1->"↑ ";1->"↓ ";else->""}
                names.getValue(repo).text=marker+BulkRefreshPolicy.displayName(repo)
                names.getValue(repo).contentDescription=marker+BulkRefreshPolicy.displayName(repo)+"，长按设置排序"
                if(mode!=0){
                    val o=cached[repo]?.overview
                    val entry=card(table,if(problem(repo))colors.amber else colors.line)
                    val line=row()
                    line.addView(diaryTap(names[repo]?.text.toString(),"查看项目需求",16f,colors.text){names[repo]?.performClick()},LinearLayout.LayoutParams(0,dp(46),1f))
                    line.addView(diaryTap("刷新","刷新单仓库"){refreshButtons[repo]?.performClick()})
                    entry.addView(line)
                    if(o==null)label(entry,"尚未查询",13f) else{
                        val rel=o.release
                        label(entry,"构建 "+DashboardStatus.runLabel(o.build,o.buildNote)+"    测试 "+DashboardStatus.runLabel(o.test,o.testNote),14f)
                        if(PlanBrowse.differentCommits(o.build,o.test))label(entry,"构建和测试提交不同",13f).setTextColor(colors.amber)
                        if(o.requirementsNote=="读取失败")label(entry,"验收表读取失败",13f)
                        label(entry,(rel?.tag?:"暂无版本")+(if(o.releaseError!=null)" · 读取失败" else "")+"   整包下载 "+(rel?.full?:"—")+"   差分 "+(rel?.delta?:"—"),13f)
                        val actions=row();entry.addView(actions)
                        val buttons=listOf("版本" to fields.getValue(repo)[0],"构建" to buildFields.getValue(repo),"测试" to fields.getValue(repo)[1],"验收" to requirementFields.getValue(repo))
                        buttons.forEach{(title,target)->actions.addView(diaryTap(title,title){target.performClick()},LinearLayout.LayoutParams(0,dp(44),1f))}
                    }
                    return@forEachIndexed
                }
                table.addView(r)
                table.addView(View(this).apply{setBackgroundColor(colors.line)},LinearLayout.LayoutParams(-1,dp(1)))
            }
        }
        val selectors=mutableListOf<TextView>()
        fun highlight(){selectors.forEachIndexed{i,v->v.isSelected=(i==mode);v.background=if(i==mode)shape(colors.selected,10) else null}}
        modes.forEachIndexed{i,name->
            val select=diaryTap(name,"仓库视图 "+name,13f){
                mode=i;prefs.edit().putInt("repo_layout_v1",i).apply()
                highlight();reorder();scrollSurface?.scrollTo(0,0)
            }
            selectors.add(select);filters.addView(select,LinearLayout.LayoutParams(dp(50),dp(44)))
        }
        highlight()
        sort.setOnClickListener{
            AlertDialog.Builder(this).setTitle("仓库排序").setSingleChoiceItems(arrayOf("按名称 A-Z","按最近更新时间"),if(byRecent)1 else 0){d,i->
                byRecent=i==1;prefs.edit().putBoolean("dev_sort_recent",byRecent).apply();d.dismiss();reorder()
            }.setNegativeButton("取消",null).show()
        }
        reorder()
        fun tint(view:TextView,status:String){
            view.setTextColor(when(status){
                "通过","已下载"->colors.green;"失败","读取失败"->colors.red
                "运行中","排队中","未下载"->colors.amber;else->colors.muted
            })
        }
        fun render(repo:String,o:RepoOverview){
            val c=fields.getValue(repo);val rel=o.release
            val build=DashboardStatus.runLabel(o.build,o.buildNote)
            val test=DashboardStatus.runLabel(o.test,o.testNote)
            val releaseUrl=rel?.url?.takeIf{it.isNotBlank()} ?: "https://github.com/$repo/releases"
            c[0].text=if(rel!=null)rel.tag else if(o.releaseError!=null)"?" else "—"
            c[0].setTextColor(if(o.releaseError!=null)colors.red else colors.blue)
            c[0].setOnClickListener{link(releaseUrl)}
            c[0].contentDescription=(rel?.tag?:if(o.releaseError!=null)"读取失败" else "尚未发布")+(if(rel!=null&&o.releaseError!=null)"，旧数据" else "")+"，打开 GitHub 发布页"
            val buildView=buildFields.getValue(repo)
            buildView.text=DashboardStatus.compactRun(build);tint(buildView,build)
            buildView.contentDescription="构建："+build
            buildView.setOnClickListener{if(o.build!=null)link(o.build.url) else project(repo)}
            val mismatch=PlanBrowse.differentCommits(o.build,o.test)
            c[1].text=if(mismatch)"≠" else DashboardStatus.compactRun(test)
            if(mismatch)c[1].setTextColor(colors.amber) else tint(c[1],test)
            c[1].contentDescription=if(mismatch)"最近测试与构建来自不同提交" else "测试："+test
            c[1].setOnClickListener{
                if(mismatch)AlertDialog.Builder(this).setTitle("构建与测试提交不同")
                    .setMessage("构建 "+o.build?.sha?.take(8)+" · "+build+"\n测试 "+o.test?.sha?.take(8)+" · "+test)
                    .setPositiveButton("看测试"){_,_->o.test?.let{link(it.url)}}.setNegativeButton("关闭",null).show()
                else if(o.test!=null)link(o.test.url) else project(repo)
            }
            c[0].setOnLongClickListener{
                val limit=prefs.getInt("download_threshold",2)
                AlertDialog.Builder(this).setTitle(rel?.tag?:"暂无发布")
                    .setMessage("下载次数 · 整包 "+(rel?.full?:"—")+" / 差分 "+(rel?.delta?:"—")+
                        "\n单附件最高 · 整包 "+(rel?.fullMax?:"—")+" / 差分 "+(rel?.deltaMax?:"—")+"\n推定阈值 "+limit+"，无法据此确认已安装。")
                    .setPositiveButton("发布页"){_,_->link(releaseUrl)}.setNegativeButton("关闭",null).show()
                true
            }
            val req=o.requirements
            requirementFields.getValue(repo).apply{
                text=if(req==null)"?" else if(req.rows.isEmpty())"—" else req.pending.toString()
                contentDescription=if(req==null)"待完成需求："+o.requirementsNote else if(req.rows.isEmpty())"待完成需求：无标准表格" else "待完成需求 "+req.pending+" / "+req.rows.size+"，打开需求测试表"
                setTextColor(if(req!=null&&req.pending>0)colors.amber else colors.blue)
                setOnClickListener{requirementScreen(repo,cached[repo]?.overview,formal=true)}
            }

        }
        val epochAtStart=++dashboardEpoch;val credential=token
        fun alive()=PlanBrowse.canRefresh(dashboardEpoch,epochAtStart,isDestroyed||isFinishing)&&currentOwner==owner&&credential==token
        fun showUpdated(repo:String){
            val view=fields[repo]?.get(2)?:return
            val value=pushed[repo].orEmpty()
            val fullTime=DashboardStatus.pushedTime(value,true)
            view.text=DashboardStatus.pushedTime(value)
            view.setTextColor(colors.muted)
            view.contentDescription="仓库最后推送时间："+fullTime
            view.setOnClickListener{toast("最后推送："+fullTime)}
        }
        fun showCached(repo:String){
            val value=cached[repo]?:return
            render(repo,value.overview)
            val time=java.text.SimpleDateFormat("MM-dd HH:mm",java.util.Locale.getDefault()).format(java.util.Date(value.checkedAt))
            refreshButtons[repo]?.contentDescription="刷新 "+BulkRefreshPolicy.displayName(repo)+"；上次查询 "+time
        }
        fun updateRow(repo:String,value:RepoOverview,meta:RepoMeta?):RefreshOutcome{
            val oldPushed=pushed[repo]
            if(meta!=null){metadata[repo]=meta;pushed[repo]=meta.pushedAt}
            val previous=cached[repo]?.overview
            val old=previous?.release
            val merged=if(value.releaseError!=null&&old!=null)value.copy(release=old) else value
            val outcome=RefreshOutcome.compare(previous,merged)
            val item=CachedRepo(merged,System.currentTimeMillis())
            cached[repo]=item;dashboardCache.put(repo,item)
            showCached(repo)
            showUpdated(repo)
            changedCells[repo]=outcome.changed.keys+if(oldPushed!=pushed[repo])setOf("更新") else emptySet<String>()
            paintRow(repo);summary()
            if(mode!=0&&!batchRunning&&!byRecent)reorder()
            return outcome
        }
        fun showOutcome(repo:String,outcome:RefreshOutcome){
            result.text=BulkRefreshPolicy.displayName(repo)+" · "+outcome.summary()
            result.setTextColor(if(outcome.errors.isNotEmpty())colors.amber else if(outcome.changed.isNotEmpty())colors.blue else colors.muted)
        }
        fun single(repo:String){
            if(!alive()||discovering||refreshButtons[repo]==null||!busy.add(repo))return
            val control=refreshButtons[repo]?:return
            control.text="…";control.isEnabled=false
            val oldMeta=metadata[repo]
            dashboardSingle.execute{
                val source=Source(applicationContext,credential)
                val meta=runCatching{source.repoMeta(repo)}.getOrNull()
                val value=loadOverview(source,repo,meta?.branch?:oldMeta?.branch.orEmpty())
                runOnUiThread{
                    if(alive()){
                        busy.remove(repo);control.text="刷";control.isEnabled=true
                        val outcome=updateRow(repo,value,meta)
                        dashboardCache.saveRepos(currentOwner,metadata.values.toList())
                        if(!batchRunning){
                            progressPanel.visibility=View.VISIBLE;bar.isIndeterminate=false;bar.max=1;bar.progress=1
                            current.text="单仓库刷新完成";showOutcome(repo,outcome);focus(repo)
                            if(byRecent)reorder()
                        }
                    }
                }
            }
        }
        fun install(list:List<RepoMeta>){
            metadata.clear();pushed.clear();rows.clear();names.clear();fields.clear();buildFields.clear();requirementFields.clear();refreshButtons.clear();cached.clear()
            val currentList=withActiveThink(currentOwner,list)
            val shown=BulkRefreshPolicy.visible(currentList.map{it.name},bulkExcluded(currentOwner)).toSet()
            currentList.forEach{meta->
                val repo=meta.name;metadata[repo]=meta;pushed[repo]=meta.pushedAt
                if(repo !in shown)return@forEach
                val r=row()
                val name=cell(r,"",0).apply{
                    setOnClickListener{chosenRepo=repo;boardFilter=repo;boardLane=null;boardHistory=false;show(6)}
                    setOnLongClickListener{PopupMenu(this@MainActivity,this).apply{
                        menu.add("刷新此仓库");menu.add("设置排序")
                        setOnMenuItemClickListener{if(it.title=="刷新此仓库")single(repo) else repoOrderMenu(repo){reorder()};true};show()
                    };true}
                }
                val control=cell(r,"刷",1).apply{
                    setTextColor(colors.blue);textSize=14f
                    setTypeface(typeface,Typeface.BOLD)
                    isFocusable=true
                    background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(colors.selected),null,shape(android.graphics.Color.WHITE,4))
                    contentDescription="刷新 "+BulkRefreshPolicy.displayName(repo)
                    setOnClickListener{single(repo)}
                }
                refreshButtons[repo]=control
                r.setOnLongClickListener{repoOrderMenu(repo){reorder()};true}
                names[repo]=name;rows[repo]=r
                val version=cell(r,"—",2)
                buildFields[repo]=cell(r,"—",3)
                val test=cell(r,"—",4)
                val requirement=cell(r,"?",5)
                fields[repo]=listOf(version,test,cell(r,"—",6))
                showUpdated(repo)
                requirementFields[repo]=requirement.apply{
                    setTextColor(colors.blue)
                    contentDescription="待完成需求：未查询"
                    setOnClickListener{requirementScreen(repo,cached[repo]?.overview,formal=true)}
                }
                dashboardCache.get(repo)?.let{cached[repo]=it;showCached(repo)}
            }
            reorder()
            prefs.edit().putInt("last_repo_count",rows.size).apply()
        }
        fun setBatch(running:Boolean){
            batchRunning=running;stop.visibility=if(running)View.VISIBLE else View.GONE;more.isEnabled=!running;versionRefresh.isEnabled=!running;sort.isEnabled=!running
            more.alpha=if(running).4f else 1f
            versionRefresh.text=if(running)"刷新中…" else "刷新已发布"
        }
        stop.setOnClickListener{if(batchRunning){batchEpoch++;discovering=false;setBatch(false);bar.isIndeterminate=false;progress.text="已停止";current.text="保留已刷新结果，正在返回的请求不再应用";focus(null);reorder()}}
        fun batch(targets:List<String>,reloadMeta:Boolean,skipped:Int=0){
            val epoch=++batchEpoch
            val skipNote=if(skipped>0)" · 跳过 $skipped 个" else ""
            if(targets.isEmpty()){
                setBatch(false);progress.text="无符合仓库"+skipNote
                bar.isIndeterminate=false;progressPanel.visibility=View.GONE;return
            }
            setBatch(true);changedCells.clear();rows.keys.forEach{paintRow(it)}
            progressPanel.visibility=View.VISIBLE;bar.isIndeterminate=false;bar.max=targets.size;bar.progress=0
            result.text="";result.setTextColor(colors.muted)
            var done=0;var changed=0;var errors=0
            fun next(){
                if(!alive()||epoch!=batchEpoch)return
                if(done==targets.size){
                    setBatch(false);progress.text="已刷新 "+done+" 个"+skipNote
                    current.text="完成 "+done+"/"+targets.size+" · 变化 "+changed+" · 异常 "+errors+skipNote
                    focus(null);if(byRecent||mode!=0)reorder();return
                }
                val repo=targets[done]
                if(!busy.add(repo)){autoHandler.postDelayed({next()},200);return}
                val control=refreshButtons.getValue(repo);control.text="…";control.isEnabled=false
                focus(repo)
                progress.text="已完成 "+done+"/"+targets.size
                current.text=(done+1).toString()+"/"+targets.size+" · "+BulkRefreshPolicy.displayName(repo)
                val oldMeta=metadata[repo]
                dashboardBulk.execute{
                    val source=Source(applicationContext,credential)
                    val meta=if(reloadMeta)runCatching{source.repoMeta(repo)}.getOrNull() else oldMeta
                    val value=loadOverview(source,repo,meta?.branch?:oldMeta?.branch.orEmpty())
                    runOnUiThread{
                        if(alive()){
                            busy.remove(repo);control.text="刷";control.isEnabled=true
                            if(epoch!=batchEpoch)return@runOnUiThread
                            val outcome=updateRow(repo,value,meta)
                            dashboardCache.saveRepos(currentOwner,metadata.values.toList())
                            done++;if(outcome.changed.isNotEmpty())changed++;if(outcome.errors.isNotEmpty())errors++
                            bar.setProgress(done,true);progress.text="已完成 "+done+"/"+targets.size
                            current.text="已刷新 "+BulkRefreshPolicy.displayName(repo)+" · "+done+"/"+targets.size
                            showOutcome(repo,outcome)
                            autoHandler.post{next()}
                        }
                    }
                }
            }
            next()
        }
        fun ordered(list:List<String>):List<String>{
            val base=compareBy<String>{repoOrder(it)}
            return list.sortedWith(if(byRecent)base.thenByDescending{pushed[it].orEmpty()}.thenBy{it.lowercase(java.util.Locale.ROOT)} else base.thenBy{it.lowercase(java.util.Locale.ROOT)})
        }
        fun all(){
            if(batchRunning||busy.isNotEmpty()){toast("已有刷新任务");return}
            val epoch=++batchEpoch
            setBatch(true);discovering=true;progress.text="读取列表…"
            progressPanel.visibility=View.VISIBLE;current.text="正在发现全部仓库";bar.isIndeterminate=true;result.text=""
            dashboardBulk.execute{
                val source=Source(applicationContext,credential)
                val result=runCatching{source.repos(currentOwner).map{RepoMeta(it,source.repoPushedAt[it].orEmpty(),source.repoBranches[it].orEmpty())}}
                runOnUiThread{
                    if(alive()){
                        if(epoch!=batchEpoch)return@runOnUiThread
                        discovering=false
                        result.onSuccess{list->
                            dashboardCache.saveRepos(currentOwner,list);install(list)
                            val targets=ordered(rows.keys.toList())
                            batch(targets,false,list.size-targets.size)
                        }.onFailure{setBatch(false);bar.isIndeterminate=false;progress.text="列表读取失败";current.text="仓库列表读取失败";toast("仓库列表读取失败")}
                    }
                }
            }
        }
        more.setOnClickListener{
            PopupMenu(this,more).apply{menu.add("全部刷新（可见仓库，含未发布）");setOnMenuItemClickListener{all();true};show()}
        }
        versionRefresh.setOnClickListener{
            if(!batchRunning){
                val targets=ordered(rows.keys.filter{cached[it]?.overview?.release!=null})
                if(targets.isEmpty()&&rows.isNotEmpty())toast("没有已发布缓存，点更多可刷新全部仓库") else if(targets.isEmpty())all() else batch(targets,true)
            }
        }
        dashboardDetach={
            (chrome.parent as? android.view.ViewGroup)?.removeView(chrome)
            (table.parent as? android.view.ViewGroup)?.removeView(table)
        }
        dashboardAttach={target,container->
            target.addView(chrome);container.addView(table)
            rows.keys.forEach{repo->dashboardCache.get(repo)?.let{cached[repo]=it;showCached(repo)}}
            reorder()
        }
        val saved=dashboardCache.repos(currentOwner)
        if(saved.isNullOrEmpty()){progress.text="未读取";versionRefresh.text="全部刷新"} else {
            install(saved)
            progress.text="缓存 ${rows.size} 个"
        }
    }
    private fun requirementEditor(repo:String){
        dashboardChrome?.visibility=View.GONE
        generation++;body.removeAllViews()
        val key="requirement-draft/"+repo.lowercase(java.util.Locale.ROOT)
        var draft=runCatching{prefs.getString(key,null)?.let{raw->
            val j=JSONObject(raw);RequirementDraft(j.getString("branch"),j.getString("sha"),j.getString("original"),j.getString("edited"))
        }}.getOrNull()
        var remote:RequirementDocument?=null
        var busy=false
        var note=""
        var activeGroup:String?=null
        fun persist(value:RequirementDraft?){
            val edit=prefs.edit()
            if(value==null)edit.remove(key)else edit.putString(key,JSONObject().put("branch",value.branch).put("sha",value.sha)
                .put("original",value.original).put("edited",value.edited).toString())
            require(edit.commit()){"本地草稿保存失败"}
            draft=value
        }
        val header=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        body.addView(header)
        fun small(parent:LinearLayout,title:String,act:()->Unit){
            val b=TextView(this).apply{text=title;textSize=12f;gravity=Gravity.CENTER;setTextColor(colors.text)
                setPadding(dp(6),dp(8),dp(6),dp(8));background=shape(colors.panel,8,colors.line);setOnClickListener{act()}}
            parent.addView(b,LinearLayout.LayoutParams(0,dp(38),1f).apply{marginEnd=dp(4)})
        }
        small(header,"返回"){requirementScreen(repo,null)}
        label(body,BulkRefreshPolicy.displayName(repo)+" · 需求表",19f)
        showEditorUpload(body)
        val status=label(body,"读取中…",12f)
        val toolbar=LinearLayout(this);body.addView(toolbar)
        val rows=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};body.addView(rows)
        lateinit var render:()->Unit
        fun saveEdited(text:String){
            val value=draft?:error("尚未读取原始表")
            persist(value.copy(edited=text));note="已保存本地草稿";render()
        }
        fun form(old:EditableRequirement?){
            if(busy)return
            val value=draft?:return
            val panel=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(4),dp(16),dp(12))}
            fun field(title:String,initial:String,enabled:Boolean=true):EditText{
                label(panel,title,12f)
                return EditText(this).apply{setText(initial);isEnabled=enabled;maxLines=5;setTextColor(colors.text);panel.addView(this)}
            }
            val group=field("分组",old?.group?:activeGroup.orEmpty().ifBlank{RequirementEditor.rows(value.edited).firstOrNull()?.group.orEmpty()},old==null)
            val id=field("稳定 ID",old?.id?:RequirementEditor.suggestId(value.edited,group.text.toString()),old==null)
            val requirement=field("需求",old?.requirement.orEmpty())
            val acceptance=field("验收条件",old?.acceptance.orEmpty())
            val coverage=field("测试覆盖（原始 Markdown 链接 / 待自动化 / 真机）",old?.coverage?:"待自动化")
            val dlg=AlertDialog.Builder(this).setTitle(if(old==null)"新增需求" else "编辑 "+old.id)
                .setView(ScrollView(this).apply{addView(panel)}).setPositiveButton("保存草稿",null).setNegativeButton("取消",null).create()
            dlg.show()
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                runCatching{
                    val r=EditableRequirement(id.text.toString().trim(),group.text.toString().trim(),requirement.text.toString().trim(),acceptance.text.toString().trim(),coverage.text.toString().trim())
                    val edited=RequirementEditor.edit(value.edited,old?.id,r);activeGroup=r.group;saveEdited(edited)
                }.onSuccess{dlg.dismiss()}.onFailure{toast(it.message?:"无法保存")}
            }
        }
        fun refresh(){
            if(busy)return
            busy=true;note="读取 GitHub…";render()
            work("读取正式需求表…",{s->runCatching{s.requirementDocument(repo)}}){result->
                busy=false
                result.onSuccess{doc->
                    remote=doc
                    val local=draft
                    runCatching{
                        if(local==null||local.edited==local.original||local.edited==doc.text){
                            persist(RequirementDraft(doc.branch,doc.sha,doc.text,doc.text))
                            note="已刷新 · "+doc.sha.take(8)
                        }else if(local.sha!=doc.sha||local.branch!=doc.branch){
                            note="远端有更新 · 保留草稿，上传被阻止"
                        }else note="已刷新 · 本地草稿保留"
                    }.onFailure{note=it.message?:"草稿保存失败"}
                }.onFailure{note="刷新失败："+(it.message?:"未知错误")+"；保留草稿"}
                render()
            }
        }
        fun preview(upload:Boolean){
            val d=draft?:return
            val diff=runCatching{RequirementEditor.diff(d.original,d.edited)}.getOrElse{toast(it.message?:"格式异常");return}
            if(d.edited==d.original){toast("没有待上传变更");return}
            val msg=diff.ifEmpty{listOf("Markdown 结构或退役 ID 发生变化")}.joinToString("\n\n")
            val dialog=AlertDialog.Builder(this).setTitle(if(upload)"确认上传到 "+d.branch else "本地变更").setMessage(msg).setNegativeButton("关闭",null)
            if(upload)dialog.setPositiveButton("上传"){_,_->
                if(busy||!beginGitUpload())return@setPositiveButton
                busy=true;note="上传中…";render()
                val g=generation;val credential=token
                executor.execute{
                    val result=runCatching{
                        val source=Source(applicationContext,credential)
                        source.uploadRequirementDocument(repo,d,::gitUploadPhase)
                        val verified=source.requirementDocument(repo)
                        check(verified.branch==d.branch&&verified.text==d.edited){"未读取到已提交的版本"}
                        verified
                    }
                    runOnUiThread{
                        endGitUpload()
                        if(g!=generation||isDestroyed){boardUploadObserver?.invoke();return@runOnUiThread}
                        busy=false
                        result.mapCatching{doc->
                            persist(RequirementDraft(doc.branch,doc.sha,doc.text,doc.text))
                            remote=doc
                            doc
                        }.onSuccess{note="上传并核对成功 · "+it.sha.take(8)}
                            .onFailure{note="上传未确认："+(it.message?:"未知错误")+"；草稿保留"}
                        render()
                    }
                }
            }
            dialog.show()
        }
        small(toolbar,"新增"){form(null)}
        small(toolbar,"变更"){preview(false)}
        small(toolbar,"上传"){if(!busy)preview(true)}
        small(toolbar,"刷新"){refresh()}
        render={
            rows.removeAllViews()
            val d=draft
            val changed=d!=null&&d.edited!=d.original
            val r=remote
            val conflict=d!=null&&changed&&r!=null&&(r.sha!=d.sha||r.branch!=d.branch)&&r.text!=d.edited
            val all=runCatching{d?.let{RequirementEditor.rows(it.edited)}?:emptyList()}.getOrElse{note=it.message?:"格式异常";emptyList()}
            val diff=if(changed)runCatching{RequirementEditor.diff(d!!.original,d.edited).size}.getOrDefault(0) else 0
            status.text=all.size.toString()+" 条 · 本地变更 "+diff+" · "+note
            if(changed&&!busy){
                val tools=LinearLayout(this);rows.addView(tools)
                small(tools,"撤销全部草稿"){
                    AlertDialog.Builder(this).setTitle("放弃本地变更？").setMessage("不修改 GitHub，只丢弃本机未上传的编辑。")
                        .setNegativeButton("取消",null).setPositiveButton("放弃"){_,_->
                            runCatching{val r=remote;persist(if(r!=null)RequirementDraft(r.branch,r.sha,r.text,r.text)else d!!.copy(edited=d.original));note="已撤销";render()}
                                .onFailure{toast(it.message?:"保存失败")}
                        }.show()
                }
                if(conflict)small(tools,"查看远端差异"){
                    AlertDialog.Builder(this).setTitle("远端相对编辑基线的变化")
                        .setMessage(runCatching{RequirementEditor.diff(d!!.original,remote!!.text).joinToString("\n\n")}.getOrDefault("远端格式变化，请到 GitHub 核对"))
                        .setPositiveButton("关闭",null).show()
                }
            }
            val groups=all.groupBy{it.group}
            if(activeGroup==null)activeGroup=groups.keys.firstOrNull()
            groups.forEach{(group,entries)->
                val heading=label(rows,(if(group==activeGroup)"▾ " else "▸ ")+group.ifBlank{"未分组"}+" · "+entries.size,15f)
                heading.setTextColor(colors.blue);heading.setOnClickListener{activeGroup=if(activeGroup==group)"" else group;render()}
                if(group==activeGroup)entries.forEach{r->
                    val line=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(3),0,dp(3))}
                    val txt=TextView(this).apply{text=r.id+"\n"+r.requirement;textSize=12f;setTextColor(colors.text);setPadding(dp(4),dp(5),dp(4),dp(5));setOnClickListener{form(r)}}
                    line.addView(txt,LinearLayout.LayoutParams(0,-2,1f))
                    val remove=TextView(this).apply{text="删除";textSize=12f;setTextColor(colors.red);gravity=Gravity.CENTER
                        setOnClickListener{if(!busy)AlertDialog.Builder(this@MainActivity).setTitle("删除 "+r.id+"？").setMessage("先记入本地草稿，上传后才修改正式表；Git 历史可恢复。")
                            .setNegativeButton("取消",null).setPositiveButton("删除"){_,_->runCatching{saveEdited(RequirementEditor.delete(draft!!.edited,r.id))}.onFailure{toast(it.message?:"删除失败")}}.show()}}
                    line.addView(remove,LinearLayout.LayoutParams(dp(42),dp(40)));rows.addView(line)
                    rows.addView(View(this).apply{setBackgroundColor(colors.line)},LinearLayout.LayoutParams(-1,dp(1)))
                }
            }
            if(all.isEmpty())label(rows,"没有可编辑需求。请先刷新已建立的标准四列表。",13f)
        }
        render()
        refresh()
    }
    private fun feedbackPanel(repo:String,parent:LinearLayout,newIdea:Boolean=false,ideaId:String?=null){
        var pendingIdeaId=ideaId
        val storageRepo="$owner/myplan"
        val suffix=repo.lowercase(java.util.Locale.ROOT)
        val key="central-feedback-inbox/"+suffix
        var draft=try{
            val centralRaw=prefs.getString(key,null)
            val oldRaw=if(centralRaw==null)prefs.getString("feedback-inbox/"+suffix,null) else null
            (centralRaw?:oldRaw)?.let{raw->
                val j=JSONObject(raw)
                val original=j.getString("original");val edited=j.getString("edited")
                if(oldRaw!=null)RequirementDraft("","",FeedbackInbox.withProject(original,repo,storageRepo),FeedbackInbox.withProject(edited,repo,storageRepo))
                else RequirementDraft(j.getString("branch"),j.getString("sha"),original,edited)
            }?:RequirementDraft("","",FeedbackInbox.empty,FeedbackInbox.empty)
        }catch(e:Exception){label(parent,"本地反馈草稿损坏，请勿覆盖："+(e.message?:"未知"),12f);return}
        var busy=false
        var note="本地草稿"
        var showAll=false
        fun save(d:RequirementDraft){
            require(prefs.edit().putString(key,JSONObject().put("branch",d.branch).put("sha",d.sha)
                .put("original",d.original).put("edited",d.edited).toString()).commit()){"本地保存失败"}
            draft=d
        }
        val controls=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        parent.addView(controls)
        fun action(title:String,act:()->Unit):TextView=TextView(this).apply{
            text=title;textSize=12f;gravity=Gravity.CENTER;setTextColor(colors.text);background=shape(colors.panel,8,colors.line)
            setOnClickListener{if(!busy)act()}
            controls.addView(this,LinearLayout.LayoutParams(0,dp(38),1f).apply{marginEnd=dp(4)})
        }
        val status=label(parent,"",12f)
        showEditorUpload(parent)
        val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL};parent.addView(list)
        lateinit var render:()->Unit
        fun change(text:String){
            save(draft.copy(edited=text));note="已保存本地";render()
        }
        fun form(row:JSONObject?){
            val fields=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),0,dp(16),0)}
            val scroll=ScrollView(this).apply{addView(fields)}
            label(fields,"点子原话",13f)
            val input=EditText(this).apply{setText(row?.getString("text").orEmpty());hint="先写下你想到的东西";minLines=2;maxLines=5}
            fields.addView(input)
            label(fields,"可编辑草案",13f)
            val proposal=EditText(this).apply{setText(row?.optString("proposal").orEmpty());hint="建议怎么做、待对齐的问题、怎么验";minLines=2;maxLines=8}
            fields.addView(proposal)
            val dlg=AlertDialog.Builder(this).setTitle(if(row==null)"新建点子" else "编辑点子").setView(scroll)
                .setPositiveButton("保存本地",null).setNegativeButton("取消",null).create()
            dlg.show()
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                runCatching{
                    val previous=draft.edited
                    val text=if(row==null)FeedbackInbox.addForProject(previous,input.text.toString(),repo,storageRepo)
                        else FeedbackInbox.edit(previous,row.getString("id"),input.text.toString())
                    val id=row?.getString("id")?:FeedbackInbox.rows(text).last().getString("id")
                    change(FeedbackInbox.reviseProposal(text,id,proposal.text.toString()))
                }.onSuccess{dlg.dismiss()}.onFailure{toast(it.message?:"保存失败")}
            }
        }
        fun refresh(sync:Boolean){
            if(busy||(sync&&!beginGitUpload()))return
            busy=true;note=if(sync)"同步中…" else "刷新中…";render()
            val snapshot=draft;val g=generation;val credential=token
            executor.execute{
                val result=runCatching{
                    val s=Source(applicationContext,credential)
                    if(sync)s.syncFeedback(storageRepo,snapshot,phase=::gitUploadPhase) else s.feedbackDocument(storageRepo,"main")
                }
                runOnUiThread{
                    if(sync)endGitUpload()
                    // Avoid overwriting a newer screen's draft; retry remains idempotent.
                    if(g!=generation||isDestroyed){if(sync)boardUploadObserver?.invoke();return@runOnUiThread}
                    busy=false
                    result.onSuccess{remote->
                        runCatching{
                            val merged=if(sync)remote.text else FeedbackInbox.merge(snapshot.original,snapshot.edited,remote.text)
                            save(RequirementDraft(remote.branch,remote.sha,remote.text,merged))
                            note=if(sync)"已同步" else "已刷新，保留本地修改"
                            boardCache.put(storageRepo,CachedBoard(RequirementBoard.feedback(remote.text),System.currentTimeMillis()))
                        }.onFailure{note=it.message?:"反馈冲突"}
                    }.onFailure{note=(if(sync)"同步失败：" else "刷新失败：")+(it.message?:"未知")+"；草稿保留"}
                    render()
                    pendingIdeaId?.let{id->
                        pendingIdeaId=null
                        if(result.isSuccess&&note.startsWith("已刷新")){
                            FeedbackInbox.rows(draft.edited).firstOrNull{it.getString("id")==id&&it.getString("status") in setOf("IDEA","NEW")}
                                ?.let{form(it)}?:toast("该点子已进入其他状态，请返回看板")
                        }else toast("刷新未成功，未打开旧点子")
                    }
                }
            }
        }
        action("新建点子"){form(null)}
        val diffButton=action("Diff"){
            val diff=FeedbackInbox.diff(draft.original,draft.edited)
            AlertDialog.Builder(this).setTitle("本地累计变更").setMessage(diff.joinToString("\n\n").ifBlank{"没有待同步变更"})
                .setPositiveButton("关闭",null).show()
        }
        action("同步"){refresh(true)}
        action("刷新"){refresh(false)}
        render={
            list.removeAllViews()
            val all=FeedbackInbox.rows(draft.edited).filter{FeedbackInbox.belongsTo(it,repo,storageRepo)||it.getString("id")==ideaId}
            val changes=FeedbackInbox.diff(draft.original,draft.edited).size
            diffButton.text="Diff "+changes
            status.text=all.size.toString()+" 条点子／反馈 · 待同步 "+changes+" · "+note
            button(list,if(showAll)"仅显示未处理" else "显示全部反馈"){if(!busy){showAll=!showAll;render()}}
            val visible=all.filter{showAll||it.getString("status") in listOf("IDEA","NEW")}
            if(visible.isEmpty())label(list,"暂无待处理点子",12f)
            visible.asReversed().forEach{row->
                val line=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
                val txt=TextView(this).apply{text=row.getString("text")+"\n"+row.getString("status");textSize=13f;setTextColor(colors.text);setPadding(dp(4),dp(8),dp(4),dp(8));setOnClickListener{if(!busy)form(row)}}
                line.addView(txt,LinearLayout.LayoutParams(0,-2,1f))
                val remove=TextView(this).apply{text="删除";textSize=12f;gravity=Gravity.CENTER;setTextColor(colors.red)
                    setOnClickListener{if(!busy)AlertDialog.Builder(this@MainActivity).setTitle("删除此反馈？").setMessage("仅记录本地修改，下次同步才上传。")
                        .setNegativeButton("取消",null).setPositiveButton("删除"){_,_->runCatching{change(FeedbackInbox.delete(draft.edited,row.getString("id")))}.onFailure{toast(it.message?:"删除失败")}}.show()}}
                line.addView(remove,LinearLayout.LayoutParams(dp(42),dp(44)));list.addView(line)
                list.addView(View(this).apply{setBackgroundColor(colors.line)},LinearLayout.LayoutParams(-1,dp(1)))
            }
            button(list,"历史 GitHub Issues"){link("https://github.com/$repo/issues")}
        }
        render()
        if(newIdea)form(null) else if(ideaId!=null)refresh(false)
    }
    private fun requirementScreen(repo:String, overview:RepoOverview?,newIdea:Boolean=false,ideaId:String?=null,formal:Boolean=false){
        rememberLocation()
        scrollSurface?.scrollTo(0,0)
        boardUploadSlot?.visibility=View.GONE
        dashboardChrome?.visibility=View.GONE
        generation++;body.removeAllViews()
        val nav=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        body.addView(nav)
        fun compact(parent:LinearLayout,title:String,action:()->Unit){
            val b=TextView(this).apply{text=title;textSize=12f;gravity=Gravity.CENTER;setTextColor(colors.text);background=shape(colors.panel,8,colors.line);setOnClickListener{action()}}
            parent.addView(b,LinearLayout.LayoutParams(0,dp(36),1f).apply{marginEnd=dp(4)})
        }
        compact(nav,"返回"){show(if(screen==6)6 else 1)}
        compact(nav,"Git"){gitHistory(repo)}
        compact(nav,"下载"){link("https://github.com/$repo/releases")}
        compact(nav,"CI/CD"){projectCi(repo)}
        label(body,BulkRefreshPolicy.displayName(repo),23f)
        val summary=label(body,"正式需求与测试",15f)
        val refreshed=label(body,"",12f)
        val bar=LinearLayout(this).apply{orientation=LinearLayout.HORIZONTAL}
        body.addView(bar)
        val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        body.addView(content)
        var currentOverview=overview
        var fresh=false
        var tab=if(formal)1 else 0
        var openGroup:String?=null
        fun render(){
            content.removeAllViews()
            val req=currentOverview?.requirements
            summary.text="点子 · 正式 AR · 测试证据"
            val evidence=if(req==null)"测试报告：未知" else "需求关联测试：通过 "+req.rows.count{it.result=="关联通过"}+" · 失败 "+req.rows.count{it.result=="关联失败"}+" · 其余 "+req.rows.count{it.result!="关联通过"&&it.result!="关联失败"}
            refreshed.text=(if(fresh)"本次刷新" else "缓存/加载中")+" · "+evidence
            when(tab){
                0->{feedbackPanel(repo,content,newIdea,ideaId)}
                1->{
                    button(content,"编辑需求表 · 新增 / 删除 / 上传"){requirementEditor(repo)}
                    if(req==null)label(content,currentOverview?.requirementsNote?:"未建立需求验收表或读取失败",13f)
                    else{
                        label(content,"待完成 "+req.pending+" / "+req.rows.size+" · "+req.note,12f)
                        if(req.rows.isEmpty())label(content,"需求验收表为空")
                        val groups=req.rows.groupBy{it.group}
                        if(openGroup==null)openGroup=groups.keys.firstOrNull()
                        groups.forEach{(group,entries)->
                            val heading=label(content,(if(openGroup==group)"▾ " else "▸ ")+group.ifBlank{"未分组"}+" · "+entries.size,14f)
                            heading.setTextColor(colors.blue);heading.setOnClickListener{openGroup=if(openGroup==group)"" else group;render()}
                            if(openGroup==group)entries.forEach{r->
                                val accent=when(r.result){"关联通过"->colors.green;"关联失败"->colors.red;else->colors.muted}
                                val line=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL;setPadding(0,dp(3),0,dp(3))}
                                val txt=TextView(this).apply{text=r.id+" · "+r.requirement;textSize=12f;setTextColor(colors.text);setPadding(dp(4),dp(5),dp(4),dp(5))}
                                line.addView(txt,LinearLayout.LayoutParams(0,-2,1f))
                                val state=TextView(this).apply{text=r.result;textSize=10f;gravity=Gravity.END;setTextColor(accent)}
                                line.addView(state,LinearLayout.LayoutParams(dp(65),-2))
                                line.setOnClickListener{AlertDialog.Builder(this).setTitle(r.id+" · "+r.result).setMessage(r.requirement+"\n\n验收："+r.acceptance+"\n覆盖："+r.coverage).setPositiveButton("关闭",null).show()}
                                content.addView(line);content.addView(View(this).apply{setBackgroundColor(colors.line)},LinearLayout.LayoutParams(-1,dp(1)))
                            }
                        }
                    }
                    button(content,"原始需求验收表"){link("https://github.com/$repo/blob/HEAD/docs/REQUIREMENTS.md")}
                }
                2->{
                    if(req==null||req.suites.isEmpty())label(content,"暂无可读取的测试套件报告；不等于全部失败或通过",13f)
                    else{
                        label(content,req.note,12f);label(content,"报告提交 "+req.sha.take(12),12f)
                        val scroll=HorizontalScrollView(this)
                        val table=TableLayout(this)
                        fun line(values:List<String>,header:Boolean=false,click:(()->Unit)?=null){
                            val row=TableRow(this)
                            values.forEachIndexed{i,v->
                                val cell=TextView(this@MainActivity).apply{
                                    text=v;textSize=12f;setPadding(dp(8),dp(9),dp(8),dp(9));minWidth=dp(if(i==0)160 else 78)
                                    setTextColor(when{header->colors.text;v.contains("失败")->colors.red;v.contains("通过")->colors.green;else->colors.muted})
                                    if(header)setTypeface(typeface,Typeface.BOLD)
                                    if(i==0&&click!=null)setOnClickListener{click()}
                                };row.addView(cell)
                            };table.addView(row)
                        }
                        line(listOf("测试套件")+req.columns,true)
                        req.suites.forEach{r->line(listOf(r.name)+r.results,click=r.link.takeIf{it.startsWith("https://github.com/$repo/")}?.let{url->{link(url)}})}
                        scroll.addView(table);content.addView(scroll)
                    }
                    currentOverview?.test?.let{r->button(content,"查看 CI 日志"){link(r.url)}}
                }
            }
        }
        compact(bar,"点子"){if(tab!=0){generation++;tab=0;render()}}
        compact(bar,"验收表"){if(tab!=1){generation++;tab=1;render()}}
        compact(bar,"测试表"){if(tab!=2){generation++;tab=2;render()}}
        render()
        button(body,"刷新正式需求与测试"){
            val g=generation;val credential=token
            executor.execute{
                val latest=runCatching{val source=Source(applicationContext,credential);val meta=source.repoMeta(repo);loadOverview(source,repo,meta.branch)}
                runOnUiThread{
                    if(g==generation&&!isDestroyed){
                        currentOverview=latest.getOrNull()?:currentOverview;fresh=latest.isSuccess
                        latest.onSuccess{dashboardCache.put(repo,CachedRepo(it,System.currentTimeMillis()))}
                        if(tab!=0)render() else refreshed.text=if(fresh)"正式需求与测试已刷新" else "正式需求与测试读取失败"
                    }
                }
            }
        }
    }
    private fun project(repo:String){requirementScreen(repo,dashboardCache.get(repo)?.overview)}
    private fun projectCi(repo:String){
        dashboardChrome?.visibility=View.GONE
        generation++;body.removeAllViews()
        button(body,"返回开发面板"){project(repo)};label(body,repo,20f)
        button(body,"Git 历史"){gitHistory(repo)}
        button(body,"GitHub 版本下载"){link("https://github.com/$repo/releases")}
        work("读取 Workflow…",{it.workflows(repo)}){flows->
            if(flows.isEmpty()){label(body,"未发现工作流");return@work}
            fun picker(title:String,key:String):Spinner{
                label(body,title)
                val ids=listOf("")+flows.map{it.first}
                val spinner=Spinner(this);spinner.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,listOf("未配置")+flows.map{it.second})
                val configured=prefs.getString("$repo/$key",null)
                val suggested=DashboardStatus.choose(flows,configured,key=="test").id
                spinner.setSelection(ids.indexOf(suggested).coerceAtLeast(0));body.addView(spinner);return spinner
            }
            val build=picker("出包","build");val test=picker("测试","test")
            val report=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
            button(body,"查询状态"){report.removeAllViews()
                val b=flows.getOrNull(build.selectedItemPosition-1)?.first
                val t=flows.getOrNull(test.selectedItemPosition-1)?.first
                if(b!=null&&b==t){toast("出包与测试不能配置同一个 Workflow");return@button}
                prefs.edit().putString("$repo/build",b?:"").putString("$repo/test",t?:"").apply()
                work("查询构建、测试和 Release…",{source->
                    val br=b?.let{source.run(repo,it)};val tr=t?.let{source.run(repo,it)}
                    val pair=if(br!=null&&br.sha.isNotBlank()&&t!=null)source.run(repo,t,br.sha) else null
                    val stats=runCatching{source.releaseStats(repo)}.getOrElse{"下载统计失败："+it.message}
                    arrayOf(br,tr,pair,stats)
                }){a->
                    val br=a[0] as Run?;val tr=a[1] as Run?;val pair=a[2] as Run?
                    fun render(title:String,r:Run?){
                        val accent=when(r?.label()){"success"->colors.green;"failure","cancelled","timed_out"->colors.red;"in_progress","queued"->colors.amber;else->colors.line}
                        val c=card(report,accent);label(c,title,19f)
                        label(c,r?.label()?:"无记录或未配置",19f).setTextColor(if(accent==colors.line)colors.muted else accent)
                        if(r!=null){label(c,"SHA "+r.sha.take(12));button(c,"查看日志"){link(r.url)}}
                    }
                    render("最近出包",br);render("最近测试",tr)
                    label(report,"出包同提交测试："+Status.paired(br,pair));if(pair!=null)button(report,"查看同提交测试"){link(pair.url)}
                    label(report,a[3].toString())
                }
            }
            body.addView(report)
        }
    }
    private fun diaryText(value:String,size:Float,color:Int,bold:Boolean=false)=TextView(this).apply{
        text=value;textSize=size;setTextColor(color)
        if(bold)setTypeface(typeface,Typeface.BOLD)
    }
    private fun diaryTap(value:String,description:String,size:Float=14f,accent:Int=colors.blue,action:()->Unit)=
        diaryText(value,size,accent).apply{
            gravity=Gravity.CENTER;minHeight=dp(44);contentDescription=description
            isClickable=true;isFocusable=true
            val v=android.util.TypedValue()
            if(theme.resolveAttribute(android.R.attr.selectableItemBackground,v,true)&&v.resourceId!=0)setBackgroundResource(v.resourceId)
            setOnClickListener{action()}
        }
    @Suppress("DEPRECATION")
    private fun importMigration(){
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
            addCategory(Intent.CATEGORY_OPENABLE);type="application/json"
        },7101)
    }
    @Deprecated("Android activity result API")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode!=7101||resultCode!=RESULT_OK)return
        val uri=data?.data?:return
        val g=generation
        val account=owner
        executor.execute{
            val result=runCatching{
                val raw=contentResolver.openInputStream(uri)?.use{input->
                    val out=java.io.ByteArrayOutputStream();val buf=ByteArray(8192)
                    while(true){val n=input.read(buf);if(n<0)break;require(out.size()+n<=16*1024*1024){"迁移文件过大"};out.write(buf,0,n)}
                    out.toString("UTF-8")
                }?:error("无法打开迁移文件")
                DevMigration.decode(raw,account)
            }
            runOnUiThread{
                if(isDestroyed||g!=generation||owner!=account)return@runOnUiThread
                result.fold({entries->
                    AlertDialog.Builder(this).setTitle("导入开发配置")
                        .setMessage("导入 "+entries.size+" 项本地配置与草稿；不包含 PAT，不会覆盖不同的已有草稿。")
                        .setNegativeButton("取消",null).setPositiveButton("导入"){_,_->
                            runCatching{
                                check(owner==account&&g==generation){"账号或页面已改变，请重新导入"}
                                DevMigration.apply(prefs,entries)
                            }.onSuccess{toast("导入完成 "+it+" 项");show(1)}.onFailure{toast(it.message?:"导入失败")}
                        }.show()
                },{toast(it.message?:"读取迁移文件失败")})
            }
        }
    }
    private fun gitHistory(repo:String){GitHistoryViewer(this,token,executor).open(repo)}
    override fun onDestroy(){cancelAutoUpload();generation++;executor.shutdownNow();dashboardBulk.shutdownNow();dashboardSingle.shutdownNow();kitSyncExecutor.shutdownNow();assetExecutor.shutdownNow();super.onDestroy()}
}
